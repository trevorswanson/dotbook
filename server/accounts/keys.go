package accounts

import (
	"crypto/subtle"
	"database/sql"
	"encoding/json"
	"errors"
	"regexp"
	"time"
)

// The key of an encrypted journal never comes here. What does are two copies of it that are locked: one that opens
// with the password and one that opens with the recovery code. A locked copy can be guessed at by whoever has it, so it
// is only handed out for the secret that goes with it, which is made on the device from the same password or code.

var lockRe = regexp.MustCompile(`^1[A-Za-z0-9_-]{80}$`)

// ErrLockNeeded is for a change of password that would leave the journal behind.
var ErrLockNeeded = errors.New("the journal's key has to be locked with the new password")

// Lock is the copy that a password opens. It is the account's own password, or another one for the journal alone.
type Lock struct {
	Login
	Lock string `json:"lock"`
}

func (l Lock) valid() bool { return l.Login.valid() && lockRe.MatchString(l.Lock) }

// Recovery is the copy that the recovery code opens.
type Recovery struct {
	Secret string `json:"recovery"`
	Lock   string `json:"recoveryLock"`
}

func (r Recovery) valid() bool { return secretRe.MatchString(r.Secret) && lockRe.MatchString(r.Lock) }

type Keys struct {
	Lock
	Recovery
	Proof string `json:"proof"` // made from the key: a device that has it can read the journal
}

func (k Keys) valid() bool {
	return k.Lock.valid() && k.Recovery.valid() && secretRe.MatchString(k.Proof)
}

// JournalKDF says how to make the secret that opens an account's journal, and whether that takes another password than
// signing in does.
func (a *Accounts) JournalKDF(account string) (k KDF, own bool, err error) {
	var raw string
	err = a.db.QueryRow(`SELECT k.kdf, k.secret<>a.secret FROM keys k JOIN accounts a ON a.id=k.account WHERE k.account=?`, account).Scan(&raw, &own)
	if errors.Is(err, sql.ErrNoRows) {
		return k, false, ErrNone
	}
	if err != nil {
		return k, false, err
	}
	return k, own, json.Unmarshal([]byte(raw), &k)
}

func (a *Accounts) keyColumn(table, want, column, account, secret string) (string, bool) {
	var right, value string
	err := a.db.QueryRow(`SELECT `+want+`, `+column+` FROM `+table+` WHERE account=?`, account).Scan(&right, &value)
	ok := subtle.ConstantTimeCompare([]byte(hash(secret)), []byte(right)) == 1 && err == nil
	if !ok {
		return "", false
	}
	return value, true
}

// OpenWithPassword returns the copy that the journal's password opens, if secret was made from that password.
func (a *Accounts) OpenWithPassword(account, secret string) (lock string, ok bool) {
	return a.keyColumn("keys", "secret", "lock", account, secret)
}

func (a *Accounts) OpenWithRecovery(account, secret string) (lock string, ok bool) {
	return a.keyColumn("keys", "recovery", "recovery_lock", account, secret)
}

// IsKey reports whether proof is made from the key that the account's journal has now.
func (a *Accounts) IsKey(account, proof string) bool {
	_, ok := a.keyColumn("keys", "proof", "proof", account, proof)
	return ok
}

// Prove lets a device have the encrypted journal, once it has shown that it has the key.
func (a *Accounts) Prove(account, device, proof string) bool {
	if !a.IsKey(account, proof) {
		return false
	}
	_, err := a.db.Exec(`UPDATE devices SET open=1 WHERE id=? AND account=?`, device, account)
	return err == nil
}

func setLock(tx execer, account string, l Lock) error {
	kdf, _ := json.Marshal(l.KDF)
	_, err := tx.Exec(`UPDATE keys SET kdf=?, secret=?, lock=? WHERE account=?`, string(kdf), hash(l.Secret), l.Lock, account)
	return err
}

// SetLock changes the password that opens the journal.
func (a *Accounts) SetLock(account string, l Lock) error {
	if !l.valid() {
		return ErrInvalid
	}
	return setLock(a.db, account, l)
}

func (a *Accounts) SetRecovery(account string, r Recovery) error {
	if !r.valid() {
		return ErrInvalid
	}
	_, err := a.db.Exec(`UPDATE keys SET recovery=?, recovery_lock=? WHERE account=?`, hash(r.Secret), r.Lock, account)
	return err
}

// Recover sets a new password for the account and the journal. The caller has checked the recovery code. Every device is
// signed out.
func (a *Accounts) Recover(account string, l Lock) error {
	if !l.valid() {
		return ErrInvalid
	}
	tx, err := a.db.Begin()
	if err != nil {
		return err
	}
	defer tx.Rollback()
	if err := setLogin(tx, account, l.Login); err != nil {
		return err
	}
	if err := setLock(tx, account, l); err != nil {
		return err
	}
	if _, err := tx.Exec(`DELETE FROM devices WHERE account=?`, account); err != nil {
		return err
	}
	return tx.Commit()
}

// ---- turning it on and off ----

// A device moves the journal by filling a new file, encrypted or not. The old one stays in use until that is done.

const moveLasts = 24 * time.Hour

// StartMove returns the journal to fill. One from an earlier try is left for Sweep.
func (a *Accounts) StartMove(account string) (journal string, err error) {
	tx, err := a.db.Begin()
	if err != nil {
		return "", err
	}
	defer tx.Rollback()
	journal = randomID(8)
	if _, err := tx.Exec(`INSERT INTO leftovers SELECT journal FROM moves WHERE account=?`, account); err != nil {
		return "", err
	}
	if _, err := tx.Exec(`INSERT OR REPLACE INTO moves VALUES(?,?,?)`, account, journal, a.now().UnixMilli()); err != nil {
		return "", err
	}
	return journal, tx.Commit()
}

// Moving tells whether a journal is being filled for an account.
func (a *Accounts) Moving(account, journal string) bool {
	var n int
	a.db.QueryRow(`SELECT COUNT(*) FROM moves WHERE account=? AND journal=?`, account, journal).Scan(&n)
	return n == 1
}

// FinishMove makes the new journal the account's. With keys it is encrypted, and only this device can have it until the
// others have shown that they have the key. The old one is left for Sweep.
func (a *Accounts) FinishMove(account, journal, device string, keys *Keys) error {
	if keys != nil && !keys.valid() {
		return ErrInvalid
	}
	tx, err := a.db.Begin()
	if err != nil {
		return err
	}
	defer tx.Rollback()
	res, err := tx.Exec(`DELETE FROM moves WHERE account=? AND journal=?`, account, journal)
	if err != nil {
		return err
	}
	if n, _ := res.RowsAffected(); n == 0 {
		return ErrNone
	}
	if _, err := tx.Exec(`INSERT INTO leftovers SELECT journal FROM accounts WHERE id=?`, account); err != nil {
		return err
	}
	if _, err := tx.Exec(`UPDATE accounts SET journal=? WHERE id=?`, journal, account); err != nil {
		return err
	}
	if _, err := tx.Exec(`DELETE FROM keys WHERE account=?`, account); err != nil {
		return err
	}
	if err := dropPasskeyLocks(tx, account); err != nil {
		return err
	}
	if keys != nil {
		kdf, _ := json.Marshal(keys.KDF)
		if _, err := tx.Exec(`INSERT INTO keys(account,kdf,secret,lock,recovery,recovery_lock,proof) VALUES(?,?,?,?,?,?,?)`,
			account, string(kdf), hash(keys.Login.Secret), keys.Lock.Lock, hash(keys.Recovery.Secret), keys.Recovery.Lock, hash(keys.Proof)); err != nil {
			return err
		}
	}
	if _, err := tx.Exec(`UPDATE devices SET open=(id=?) WHERE account=?`, device, account); err != nil {
		return err
	}
	return tx.Commit()
}

// ---- when nothing opens the journal any more ----

// shelfLasts is how long an encrypted journal is kept after its owner went on without it, in case the code turns up.
const shelfLasts = 30 * 24 * time.Hour

// ErrShelved means that there is a journal on the shelf already. A second one would push it out, and whoever is in
// someone's account could delete a journal that way.
var ErrShelved = errors.New("shelved")

// Shelve sets an encrypted journal aside, and gives the account a new one without encryption.
func (a *Accounts) Shelve(account string) error {
	tx, err := a.db.Begin()
	if err != nil {
		return err
	}
	defer tx.Rollback()
	var n int
	if err := tx.QueryRow(`SELECT COUNT(*) FROM shelf WHERE account=?`, account).Scan(&n); err != nil {
		return err
	}
	if n > 0 {
		return ErrShelved
	}
	res, err := tx.Exec(`INSERT INTO shelf SELECT a.id, a.journal, ?, k.recovery, k.recovery_lock, k.proof
		FROM accounts a JOIN keys k ON k.account=a.id WHERE a.id=?`, a.now().Add(shelfLasts).UnixMilli(), account)
	if err != nil {
		return err
	}
	if n, _ := res.RowsAffected(); n == 0 {
		return ErrNone
	}
	if _, err := tx.Exec(`UPDATE accounts SET journal=? WHERE id=?`, randomID(8), account); err != nil {
		return err
	}
	if _, err := tx.Exec(`DELETE FROM keys WHERE account=?`, account); err != nil {
		return err
	}
	if err := dropPasskeyLocks(tx, account); err != nil {
		return err
	}
	if _, err := tx.Exec(`UPDATE devices SET open=0 WHERE account=?`, account); err != nil {
		return err
	}
	return tx.Commit()
}

// OpenShelved returns the copy of the key that the recovery code of the journal on the shelf opens.
func (a *Accounts) OpenShelved(account, secret string) (lock string, ok bool) {
	return a.keyColumn("shelf", "recovery", "recovery_lock", account, secret)
}

// Unshelve gives the account its encrypted journal back, locked with a password that it knows. The one that it had since
// is left for Sweep, because the device has a copy of what is in it and adds that to the old one. The caller has checked
// the recovery code.
func (a *Accounts) Unshelve(account, device, proof string, l Lock) error {
	if !l.valid() {
		return ErrInvalid
	}
	if _, ok := a.keyColumn("shelf", "proof", "proof", account, proof); !ok {
		return ErrInvalid
	}
	tx, err := a.db.Begin()
	if err != nil {
		return err
	}
	defer tx.Rollback()
	if err := dropPasskeyLocks(tx, account); err != nil {
		return err
	}
	kdf, _ := json.Marshal(l.KDF)
	for _, q := range []struct {
		sql  string
		args []any
	}{
		{`INSERT INTO leftovers SELECT journal FROM accounts WHERE id=?`, []any{account}},
		{`DELETE FROM keys WHERE account=?`, []any{account}},
		{`INSERT INTO keys(account,kdf,secret,lock,recovery,recovery_lock,proof)
			SELECT account,?,?,?,recovery,recovery_lock,proof FROM shelf WHERE account=?`, []any{string(kdf), hash(l.Secret), l.Lock, account}},
		{`UPDATE accounts SET journal=(SELECT journal FROM shelf WHERE account=accounts.id) WHERE id=?`, []any{account}},
		{`DELETE FROM shelf WHERE account=?`, []any{account}},
		{`UPDATE devices SET open=(id=?) WHERE account=?`, []any{device, account}},
	} {
		if _, err := tx.Exec(q.sql, q.args...); err != nil {
			return err
		}
	}
	return tx.Commit()
}

// Sweep deletes the journals that were replaced, and new ones that nobody finished, with every copy of them. What can't
// be deleted now is tried again the next time.
func (a *Accounts) Sweep(journals *Journals) error {
	if err := a.removeLeft(); err != nil {
		return err
	}
	old := a.now().Add(-moveLasts).UnixMilli()
	tx, err := a.db.Begin()
	if err != nil {
		return err
	}
	defer tx.Rollback()
	if _, err := tx.Exec(`INSERT INTO leftovers SELECT journal FROM moves WHERE started<?`, old); err != nil {
		return err
	}
	if _, err := tx.Exec(`DELETE FROM moves WHERE started<?`, old); err != nil {
		return err
	}
	now := a.now().UnixMilli()
	if _, err := tx.Exec(`INSERT INTO leftovers SELECT journal FROM shelf WHERE until<?`, now); err != nil {
		return err
	}
	if _, err := tx.Exec(`DELETE FROM shelf WHERE until<?`, now); err != nil {
		return err
	}
	if err := tx.Commit(); err != nil {
		return err
	}
	ids, err := a.strings(`SELECT journal FROM leftovers`)
	if err != nil {
		return err
	}
	for _, id := range ids {
		if err := journals.Remove(id); err != nil {
			return err
		}
		if _, err := a.db.Exec(`DELETE FROM leftovers WHERE journal=?`, id); err != nil {
			return err
		}
	}
	return nil
}

// AdminJournal is the one that can be written as Markdown.
func (a *Accounts) AdminJournal() (id string, err error) {
	err = a.db.QueryRow(`SELECT journal FROM accounts WHERE admin=1`).Scan(&id)
	return id, err
}
