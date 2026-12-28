package accounts

import (
	"database/sql"
	"errors"
	"strings"
)

// ---- joining ----

// Open tells whether anyone with an email address may make an account.
func (a *Accounts) Open() bool {
	var v string
	a.db.QueryRow(`SELECT v FROM meta WHERE k='registration'`).Scan(&v)
	return v == "open"
}

func (a *Accounts) SetOpen(open bool) error {
	_, err := a.db.Exec(`INSERT INTO meta VALUES('registration',?) ON CONFLICT(k) DO UPDATE SET v=excluded.v`, map[bool]string{true: "open", false: "off"}[open])
	return err
}

type Invite struct {
	ID      string `json:"id"`
	Note    string `json:"note"`
	Email   string `json:"email,omitempty"`
	Created int64  `json:"created"`
	Expires int64  `json:"expires"`
}

// Invite makes a code that makes one account. One for an email address, from open registration, lasts for an hour.
func (a *Accounts) Invite(note, email string) (Invite, string, error) {
	note = strings.TrimSpace(note)
	if r := []rune(note); len(r) > 60 {
		note = string(r[:60])
	}
	now, lasts := a.now(), inviteLasts
	if email != "" {
		lasts = CodeLasts
	}
	in, code := Invite{randomID(8), note, email, now.UnixMilli(), now.Add(lasts).UnixMilli()}, randomID(16)
	_, err := a.db.Exec(`INSERT INTO invites VALUES(?,?,?,NULLIF(?,''),?,?)`, in.ID, hash(code), in.Note, in.Email, in.Created, in.Expires)
	return in, code, err
}

// Invites lists the ones that an admin made and that nobody has used.
func (a *Accounts) Invites() ([]Invite, error) {
	rows, err := a.db.Query(`SELECT id, note, created, expires FROM invites WHERE expires>? AND email IS NULL ORDER BY created DESC`, a.now().UnixMilli())
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	list := []Invite{}
	for rows.Next() {
		var in Invite
		if err := rows.Scan(&in.ID, &in.Note, &in.Created, &in.Expires); err != nil {
			return nil, err
		}
		list = append(list, in)
	}
	return list, rows.Err()
}

func (a *Accounts) RemoveInvite(id string) error {
	_, err := a.db.Exec(`DELETE FROM invites WHERE id=?`, id)
	return err
}

func (a *Accounts) invite(q queryer, code string) (Invite, error) {
	var in Invite
	err := q.QueryRow(`SELECT id, note, COALESCE(email,''), created, expires FROM invites WHERE code=? AND expires>?`, hash(code), a.now().UnixMilli()).
		Scan(&in.ID, &in.Note, &in.Email, &in.Created, &in.Expires)
	if errors.Is(err, sql.ErrNoRows) {
		err = ErrNone
	}
	return in, err
}

// ByInvite looks a code up without using it.
func (a *Accounts) ByInvite(code string) (Invite, error) { return a.invite(a.db, code) }

// Join uses an invite to make an account.
func (a *Accounts) Join(code, username string, l Login) (Account, error) {
	tx, err := a.db.Begin()
	if err != nil {
		return Account{}, err
	}
	defer tx.Rollback()
	in, err := a.invite(tx, code)
	if err != nil {
		return Account{}, err
	}
	if in.Email != "" { // someone may have taken the address since the mail was sent
		var n int
		if err := tx.QueryRow(`SELECT COUNT(*) FROM accounts WHERE email=?`, in.Email).Scan(&n); err != nil {
			return Account{}, err
		}
		if n > 0 {
			return Account{}, ErrNone
		}
	}
	acc, err := a.add(tx, username, in.Email, l)
	if err != nil {
		return acc, err
	}
	if _, err := tx.Exec(`DELETE FROM invites WHERE id=?`, in.ID); err != nil {
		return acc, err
	}
	return acc, tx.Commit()
}

// ---- email ----

// Find looks an account up by username or email address.
func (a *Accounts) Find(name string) (Account, bool) {
	var acc Account
	err := a.db.QueryRow(`SELECT `+accountColumns+` FROM accounts a WHERE a.username=?1 OR a.email=?1`, CleanUsername(name)).Scan(acc.fields()...)
	return acc, err == nil
}

// AddressCode makes a code that shows that the owner of an account can read mail at an address.
func (a *Accounts) AddressCode(account, email string) (string, error) {
	code := randomID(16)
	_, err := a.db.Exec(`INSERT INTO addresses VALUES(?,?,?,?)`, hash(code), account, email, a.now().Add(CodeLasts).UnixMilli())
	return code, err
}

// ConfirmAddress uses such a code. The address is taken when another account has confirmed it.
func (a *Accounts) ConfirmAddress(code string) (string, error) {
	tx, err := a.db.Begin()
	if err != nil {
		return "", err
	}
	defer tx.Rollback()
	var account, email string
	err = tx.QueryRow(`DELETE FROM addresses WHERE code=? AND expires>? RETURNING account, email`, hash(code), a.now().UnixMilli()).Scan(&account, &email)
	if errors.Is(err, sql.ErrNoRows) {
		return "", ErrNone
	}
	if err != nil {
		return "", err
	}
	res, err := tx.Exec(`UPDATE OR IGNORE accounts SET email=? WHERE id=?`, email, account)
	if err != nil {
		return "", err
	}
	if n, _ := res.RowsAffected(); n == 0 {
		return "", ErrTaken
	}
	if _, err := tx.Exec(`DELETE FROM addresses WHERE account=?`, account); err != nil {
		return "", err
	}
	return email, tx.Commit()
}

// ForgetAddress also ends the links that were mailed there.
func (a *Accounts) ForgetAddress(account string) error {
	tx, err := a.db.Begin()
	if err != nil {
		return err
	}
	defer tx.Rollback()
	for _, q := range []string{`UPDATE accounts SET email=NULL WHERE id=?`, `DELETE FROM addresses WHERE account=?`, `DELETE FROM codes WHERE account=?`} {
		if _, err := tx.Exec(q, account); err != nil {
			return err
		}
	}
	return tx.Commit()
}

// ---- for the admin ----

// Listed is an account as the admin sees it.
type Listed struct {
	Account
	Created int64 `json:"created"`
	Seen    int64 `json:"seen"` // 0 when it isn't signed in anywhere
}

func (a *Accounts) List() ([]Listed, error) {
	rows, err := a.db.Query(`SELECT ` + accountColumns + `, a.created, COALESCE((SELECT MAX(seen) FROM devices d WHERE d.account=a.id),0)
		FROM accounts a ORDER BY a.created`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	list := []Listed{}
	for rows.Next() {
		var l Listed
		if err := rows.Scan(append(l.fields(), &l.Created, &l.Seen)...); err != nil {
			return nil, err
		}
		list = append(list, l)
	}
	return list, rows.Err()
}

// ByID finds an account that an admin may change, which is any that isn't an admin's.
func (a *Accounts) ByID(id string) (Account, error) {
	var acc Account
	err := a.db.QueryRow(`SELECT `+accountColumns+` FROM accounts a WHERE a.id=? AND a.admin=0`, id).Scan(acc.fields()...)
	if errors.Is(err, sql.ErrNoRows) {
		err = ErrNone
	}
	return acc, err
}

// SetDisabled keeps an account from signing in and syncing. Its devices go on where they were once it is enabled again.
func (a *Accounts) SetDisabled(id string, disabled bool) error {
	_, err := a.db.Exec(`UPDATE accounts SET disabled=? WHERE id=? AND admin=0`, disabled, id)
	return err
}

// SetRoom sets how large a journal may get, in bytes. 0 is no limit.
func (a *Accounts) SetRoom(id string, bytes int64) error {
	_, err := a.db.Exec(`UPDATE accounts SET room=? WHERE id=?`, bytes, id)
	return err
}

// Remove deletes an account. Its journal is left for Sweep.
func (a *Accounts) Remove(id string) error {
	tx, err := a.db.Begin()
	if err != nil {
		return err
	}
	defer tx.Rollback()
	if _, err := tx.Exec(`INSERT INTO leftovers SELECT m.journal FROM moves m JOIN accounts a ON a.id=m.account WHERE a.id=? AND a.admin=0`, id); err != nil {
		return err
	}
	if _, err := tx.Exec(`INSERT INTO leftovers SELECT s.journal FROM shelf s JOIN accounts a ON a.id=s.account WHERE a.id=? AND a.admin=0`, id); err != nil {
		return err
	}
	if _, err := tx.Exec(`INSERT INTO leftovers SELECT journal FROM accounts WHERE id=? AND admin=0`, id); err != nil {
		return err
	}
	res, err := tx.Exec(`DELETE FROM accounts WHERE id=? AND admin=0`, id)
	if err != nil {
		return err
	}
	if n, _ := res.RowsAffected(); n == 0 {
		return ErrNone
	}
	for _, table := range []string{"devices", "codes", "addresses", "identities", "keys", "moves", "shelf", "passkeys"} {
		if _, err := tx.Exec(`DELETE FROM `+table+` WHERE account=?`, id); err != nil {
			return err
		}
	}
	return tx.Commit()
}

// Tidy forgets codes that have expired.
func (a *Accounts) Tidy() error {
	now := a.now().UnixMilli()
	for _, table := range []string{"codes", "invites", "addresses"} {
		if _, err := a.db.Exec(`DELETE FROM `+table+` WHERE expires<=?`, now); err != nil {
			return err
		}
	}
	return nil
}
