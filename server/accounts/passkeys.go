package accounts

import (
	"database/sql"
	"errors"
	"time"
)

// A passkey signs in without a password. Where it can also make a secret of its own (WebAuthn's PRF), it opens an encrypted
// journal too, with a copy of the key that is locked by that secret, as for the password and the recovery code.

const mostPasskeys = 20

type Passkey struct {
	ID      string `json:"id"`
	Name    string `json:"name"`
	Created int64  `json:"created"`
	Seen    int64  `json:"seen"`
	Opens   bool   `json:"opens"` // the encrypted journal
	Key     []byte `json:"-"`
	Account string `json:"-"`
}

// PasskeyLock is the copy of the journal's key that a passkey opens.
type PasskeyLock struct {
	Secret string `json:"secret"`
	Lock   string `json:"lock"`
}

func (l PasskeyLock) valid() bool {
	return secretRe.MatchString(l.Secret) && lockRe.MatchString(l.Lock)
}

func (a *Accounts) AddPasskey(account, id, name string, key []byte) error {
	if id == "" || len(id) > 1400 || name == "" || len(name) > 200 {
		return ErrInvalid
	}
	now := a.now().UnixMilli()
	res, err := a.db.Exec(`INSERT INTO passkeys SELECT ?1,?2,?3,?4,?5,?5,'','' WHERE (SELECT COUNT(*) FROM passkeys WHERE account=?2)<?6
		ON CONFLICT DO NOTHING`, id, account, name, key, now, mostPasskeys)
	if err != nil {
		return err
	}
	if n, _ := res.RowsAffected(); n == 0 {
		return ErrTaken
	}
	return nil
}

func (a *Accounts) Passkeys(account string) ([]Passkey, error) {
	rows, err := a.db.Query(`SELECT id, name, created, seen, lock<>'' FROM passkeys WHERE account=? ORDER BY created`, account)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	list := []Passkey{}
	for rows.Next() {
		p := Passkey{Account: account}
		if err := rows.Scan(&p.ID, &p.Name, &p.Created, &p.Seen, &p.Opens); err != nil {
			return nil, err
		}
		list = append(list, p)
	}
	return list, rows.Err()
}

// AnyPasskeys tells whether anyone has one, so that the apps only offer it where it makes sense.
func (a *Accounts) AnyPasskeys() bool {
	var n int
	a.db.QueryRow(`SELECT EXISTS(SELECT 1 FROM passkeys)`).Scan(&n)
	return n == 1
}

func (a *Accounts) Passkey(id string) (p Passkey, acc Account, err error) {
	err = a.db.QueryRow(`SELECT id, key, account FROM passkeys WHERE id=?`, id).Scan(&p.ID, &p.Key, &p.Account)
	if err == nil {
		err = a.db.QueryRow(`SELECT `+accountColumns+` FROM accounts a WHERE a.id=?`, p.Account).Scan(acc.fields()...)
	}
	if errors.Is(err, sql.ErrNoRows) {
		err = ErrNone
	}
	return p, acc, err
}

// Get finds an account that has just been signed in to.
func (a *Accounts) Get(id string) (acc Account, err error) {
	err = a.db.QueryRow(`SELECT `+accountColumns+` FROM accounts a WHERE a.id=?`, id).Scan(acc.fields()...)
	if errors.Is(err, sql.ErrNoRows) {
		err = ErrNone
	}
	return acc, err
}

// OpenWithPasskey notes that a passkey was used, and returns the copy that it opens, if there is one for this secret.
func (a *Accounts) OpenWithPasskey(id, secret string) string {
	a.db.Exec(`UPDATE passkeys SET seen=? WHERE id=?`, a.now().Truncate(time.Minute).UnixMilli(), id)
	var lock string
	a.db.QueryRow(`SELECT lock FROM passkeys WHERE id=? AND secret=?`, id, hash(secret)).Scan(&lock)
	return lock
}

// SetPasskeyLock lets a passkey open the journal.
func (a *Accounts) SetPasskeyLock(account, id string, l PasskeyLock) error {
	if !l.valid() {
		return ErrInvalid
	}
	res, err := a.db.Exec(`UPDATE passkeys SET secret=?, lock=? WHERE id=? AND account=? AND EXISTS(SELECT 1 FROM keys k WHERE k.account=passkeys.account)`,
		hash(l.Secret), l.Lock, id, account)
	if err != nil {
		return err
	}
	if n, _ := res.RowsAffected(); n == 0 {
		return ErrNone
	}
	return nil
}

func (a *Accounts) RemovePasskey(account, id string) error {
	_, err := a.db.Exec(`DELETE FROM passkeys WHERE account=? AND id=?`, account, id)
	return err
}

// The copies are of a key that the account's journal doesn't have any more.
func dropPasskeyLocks(tx execer, account string) error {
	_, err := tx.Exec(`UPDATE passkeys SET secret='', lock='' WHERE account=?`, account)
	return err
}
