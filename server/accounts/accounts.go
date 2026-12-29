// Package accounts knows who may sign in, on which devices, and which journal is theirs.
package accounts

import (
	"crypto/hmac"
	"crypto/rand"
	"crypto/sha256"
	"crypto/subtle"
	"database/sql"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"regexp"
	"strings"
	"time"

	"dotbook/db"
	"dotbook/store"
)

// Each entry runs once, in order, in its own transaction. Never edit one that has shipped: add another.
var migrations = []string{
	// The first account has no username until its owner has chosen one.
	`CREATE TABLE accounts (id TEXT PRIMARY KEY, username TEXT UNIQUE, admin INTEGER NOT NULL, journal TEXT NOT NULL UNIQUE,
	   kdf TEXT NOT NULL, secret TEXT NOT NULL, created INTEGER NOT NULL);
	 CREATE TABLE devices (id TEXT PRIMARY KEY, account TEXT NOT NULL REFERENCES accounts(id), name TEXT NOT NULL,
	   token TEXT NOT NULL UNIQUE, created INTEGER NOT NULL, seen INTEGER NOT NULL);
	 CREATE INDEX devices_account ON devices(account);
	 CREATE TABLE codes (code TEXT PRIMARY KEY, account TEXT NOT NULL REFERENCES accounts(id), expires INTEGER NOT NULL);
	 CREATE TABLE meta (k TEXT PRIMARY KEY, v TEXT NOT NULL);`,
	// An invite with an address came from open registration, and shows that whoever has it can read mail there.
	`ALTER TABLE accounts ADD COLUMN email TEXT;
	 ALTER TABLE accounts ADD COLUMN disabled INTEGER NOT NULL DEFAULT 0;
	 ALTER TABLE accounts ADD COLUMN room INTEGER;
	 CREATE UNIQUE INDEX accounts_email ON accounts(email);
	 CREATE TABLE invites (id TEXT PRIMARY KEY, code TEXT NOT NULL UNIQUE, note TEXT NOT NULL, email TEXT, created INTEGER NOT NULL, expires INTEGER NOT NULL);
	 CREATE TABLE addresses (code TEXT PRIMARY KEY, account TEXT NOT NULL REFERENCES accounts(id), email TEXT NOT NULL, expires INTEGER NOT NULL);`,
	// Who an account belongs to at an OpenID Connect provider. An account that started there has no password.
	`CREATE TABLE identities (issuer TEXT NOT NULL, subject TEXT NOT NULL, account TEXT NOT NULL UNIQUE REFERENCES accounts(id), PRIMARY KEY (issuer, subject));`,
	// The locked copies of the key of an encrypted journal, and journals that are being encrypted or decrypted.
	`CREATE TABLE keys (account TEXT PRIMARY KEY REFERENCES accounts(id), kdf TEXT NOT NULL, secret TEXT NOT NULL, lock TEXT NOT NULL,
	   recovery TEXT NOT NULL, recovery_lock TEXT NOT NULL, proof TEXT NOT NULL);
	 CREATE TABLE moves (account TEXT PRIMARY KEY REFERENCES accounts(id), journal TEXT NOT NULL UNIQUE, started INTEGER NOT NULL);
	 CREATE TABLE leftovers (journal TEXT PRIMARY KEY);
	 ALTER TABLE devices ADD COLUMN open INTEGER NOT NULL DEFAULT 0;`,
	// Encrypted journals that nobody could open, with their keys.
	`CREATE TABLE shelf (account TEXT PRIMARY KEY REFERENCES accounts(id), journal TEXT NOT NULL UNIQUE, until INTEGER NOT NULL,
	   recovery TEXT NOT NULL, recovery_lock TEXT NOT NULL, proof TEXT NOT NULL);`,
	`CREATE TABLE passkeys (id TEXT PRIMARY KEY, account TEXT NOT NULL REFERENCES accounts(id), name TEXT NOT NULL, key BLOB NOT NULL,
	   created INTEGER NOT NULL, seen INTEGER NOT NULL, secret TEXT NOT NULL, lock TEXT NOT NULL);`,
	// When an account that its owner has deleted is erased.
	`ALTER TABLE accounts ADD COLUMN leaves INTEGER NOT NULL DEFAULT 0;`,
}

const (
	unusedFor = 90 * 24 * time.Hour // a sign-in that isn't used for this long ends
	// CodeLasts is for a link that was mailed or printed, AdminCodeLasts for one that an admin passes on by hand.
	CodeLasts      = time.Hour
	AdminCodeLasts = 24 * time.Hour
	inviteLasts    = 7 * 24 * time.Hour
	// FirstJournal is the journal of the first account. It is where the only journal was before there were accounts.
	FirstJournal = ""
)

var (
	ErrTaken   = errors.New("taken")
	ErrInvalid = errors.New("invalid")
	ErrNone    = errors.New("no such account or code")

	usernameRe = regexp.MustCompile(`^[a-z0-9][a-z0-9._-]{0,31}$`)
	secretRe   = regexp.MustCompile(`^[0-9a-f]{64}$`)
	saltRe     = regexp.MustCompile(`^[0-9a-f]{32,128}$`)
)

// KDF says how a device turns the password into the secret that signs in. The server never sees the password.
type KDF struct {
	Alg    string `json:"alg"`
	Memory int    `json:"m"` // KiB
	Passes int    `json:"t"`
	Lanes  int    `json:"p"`
	Salt   string `json:"salt"`
}

func (k KDF) valid() bool {
	return k.Alg == "argon2id" && k.Memory >= 19456 && k.Memory <= 1<<20 && k.Passes >= 2 && k.Passes <= 100 &&
		k.Lanes >= 1 && k.Lanes <= 16 && saltRe.MatchString(k.Salt)
}

// Login is what the server keeps of a password. Secret is 32 bytes that the device made with KDF, as hex.
type Login struct {
	KDF    KDF    `json:"kdf"`
	Secret string `json:"secret"`
}

func (l Login) valid() bool { return l.KDF.valid() && secretRe.MatchString(l.Secret) }

type Account struct {
	ID       string `json:"id"`
	Username string `json:"username"`
	Admin    bool   `json:"admin"`
	Email    string `json:"email,omitempty"` // confirmed
	Disabled bool   `json:"disabled,omitempty"`
	Password bool   `json:"password"`          // whether it can sign in with one
	Linked   bool   `json:"linked"`            // whether it can sign in at the provider
	Sealed   bool   `json:"sealed"`            // whether the journal is encrypted
	Shelved  int64  `json:"shelved,omitempty"` // when the encrypted journal that this account couldn't open is deleted
	Leaves   int64  `json:"leaves,omitempty"`  // when it is erased, after its owner deleted it
	Room     int64  `json:"-"`                 // how large the journal may get, in bytes. 0 is no limit
	Journal  string `json:"-"`
}

type Accounts struct {
	db  *db.DB
	now func() time.Time
	key []byte
}

func Open(dir string) (*Accounts, error) {
	conn, err := db.Open(db.File{Dir: dir, Name: "accounts.db", Backups: "backups/accounts", Migrations: migrations, Clean: signOutAll}, time.Now())
	if err != nil {
		return nil, err
	}
	a := &Accounts{db: conn, now: time.Now}
	if err := a.load(); err != nil {
		conn.Close()
		return nil, err
	}
	return a, nil
}

// A copy holds no sign-ins and no links, so restoring one can't bring back what was ended since.
func signOutAll(c *sql.DB) error {
	_, err := c.Exec(`DELETE FROM devices; DELETE FROM codes; DELETE FROM invites; DELETE FROM addresses;`)
	return err
}

func (a *Accounts) load() error {
	if _, err := a.db.Exec(`INSERT INTO meta VALUES('key',?) ON CONFLICT DO NOTHING`, randomID(32)); err != nil {
		return err
	}
	var key string
	if err := a.db.QueryRow(`SELECT v FROM meta WHERE k='key'`).Scan(&key); err != nil {
		return err
	}
	a.key = []byte(key)
	return nil
}

func (a *Accounts) Close() error            { return a.db.Close() }
func (a *Accounts) Ping() error             { return a.db.QueryRow(`SELECT 1 FROM meta`).Scan(new(int)) }
func (a *Accounts) Backup() (string, error) { return a.db.Backup(a.now()) }

func randomID(n int) string {
	b := make([]byte, n)
	rand.Read(b)
	return hex.EncodeToString(b)
}

// Tokens, codes and secrets are 128 random bits or more, or were made slowly on the device. A fast hash is enough for them.
func hash(s string) string {
	h := sha256.Sum256([]byte(s))
	return hex.EncodeToString(h[:])
}

// ---- accounts ----

// A year of writing takes a few megabytes.
const defaultRoom = 100 << 20

var roomColumn = fmt.Sprintf(`COALESCE(room, CASE admin WHEN 1 THEN 0 ELSE %d END)`, defaultRoom)

var accountColumns = `a.id, COALESCE(a.username,''), a.admin, COALESCE(a.email,''), a.disabled, a.secret<>'', EXISTS(SELECT 1 FROM identities i WHERE i.account=a.id), EXISTS(SELECT 1 FROM keys k WHERE k.account=a.id), COALESCE((SELECT until FROM shelf s WHERE s.account=a.id),0), a.leaves, ` + roomColumn + `, a.journal`

func (a *Account) fields() []any {
	return []any{&a.ID, &a.Username, &a.Admin, &a.Email, &a.Disabled, &a.Password, &a.Linked, &a.Sealed, &a.Shelved, &a.Leaves, &a.Room, &a.Journal}
}

// Begin makes the first account, which owns the journal that is there. Devices that signed in before there were
// accounts stay signed in to it.
func (a *Accounts) Begin(first *store.Store) error {
	old, err := first.OldDevices()
	if err != nil {
		return err
	}
	tx, err := a.db.Begin()
	if err != nil {
		return err
	}
	defer tx.Rollback()
	var n int
	if err := tx.QueryRow(`SELECT COUNT(*) FROM accounts`).Scan(&n); err != nil {
		return err
	}
	if n == 0 {
		id := randomID(8)
		if _, err := tx.Exec(`INSERT INTO accounts(id,username,admin,journal,kdf,secret,created) VALUES(?,NULL,1,?,'','',?)`, id, FirstJournal, a.now().UnixMilli()); err != nil {
			return err
		}
		for _, d := range old {
			if _, err := tx.Exec(`INSERT INTO devices(id,account,name,token,created,seen) VALUES(?,?,?,?,?,?)`, d.ID, id, d.Name, d.Token, d.Created, d.Seen); err != nil {
				return err
			}
		}
	}
	if err := tx.Commit(); err != nil {
		return err
	}
	if len(old) == 0 {
		return nil
	}
	return first.ForgetOldDevices()
}

// Unclaimed returns the first account while it has no username yet.
func (a *Accounts) Unclaimed() (Account, bool) {
	var acc Account
	err := a.db.QueryRow(`SELECT ` + accountColumns + ` FROM accounts a WHERE a.username IS NULL`).Scan(acc.fields()...)
	return acc, err == nil
}

func CleanUsername(s string) string { return strings.ToLower(strings.TrimSpace(s)) }

// Claim gives the first account its username and password. It works once.
func (a *Accounts) Claim(username string, l Login) (Account, error) {
	username = CleanUsername(username)
	if !usernameRe.MatchString(username) || !l.valid() {
		return Account{}, ErrInvalid
	}
	kdf, _ := json.Marshal(l.KDF)
	var acc Account
	err := a.db.QueryRow(`UPDATE accounts AS a SET username=?, kdf=?, secret=? WHERE username IS NULL
		RETURNING id, username, admin, COALESCE(email,''), disabled, 1, 0, 0, 0, leaves, `+roomColumn+`, journal`, username, string(kdf), hash(l.Secret)).Scan(acc.fields()...)
	if errors.Is(err, sql.ErrNoRows) {
		return acc, ErrTaken
	}
	return acc, err
}

// Add makes an account with an empty journal.
func (a *Accounts) Add(username string, l Login) (Account, error) {
	return a.add(a.db, username, "", l)
}

type execer interface {
	Exec(string, ...any) (sql.Result, error)
}

func (a *Accounts) add(to execer, username, email string, l Login) (Account, error) {
	acc := Account{ID: randomID(8), Username: CleanUsername(username), Email: email, Password: true, Room: defaultRoom, Journal: randomID(8)}
	if !usernameRe.MatchString(acc.Username) || !l.valid() {
		return Account{}, ErrInvalid
	}
	kdf, _ := json.Marshal(l.KDF)
	return a.insert(to, acc, string(kdf), hash(l.Secret))
}

func (a *Accounts) insert(to execer, acc Account, kdf, secret string) (Account, error) {
	res, err := to.Exec(`INSERT INTO accounts(id,username,admin,journal,kdf,secret,created,email) VALUES(?,?,0,?,?,?,?,NULLIF(?,''))
		ON CONFLICT(username) DO NOTHING`, acc.ID, acc.Username, acc.Journal, kdf, secret, a.now().UnixMilli(), acc.Email)
	if err != nil {
		return Account{}, err
	}
	if n, _ := res.RowsAffected(); n == 0 {
		return Account{}, ErrTaken
	}
	return acc, nil
}

func (a *Accounts) Journals() (ids []string, err error) {
	return a.strings(`SELECT journal FROM accounts`)
}

func (a *Accounts) strings(query string, args ...any) (list []string, err error) {
	rows, err := a.db.Query(query, args...)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	for rows.Next() {
		var s string
		if err := rows.Scan(&s); err != nil {
			return nil, err
		}
		list = append(list, s)
	}
	return list, rows.Err()
}

// ---- passwords ----

// KDF returns how to make the secret for a username. A name that nobody has gets an answer too, and always the same
// one, so that asking doesn't tell who has an account here.
func (a *Accounts) KDF(username string) (KDF, error) {
	username = CleanUsername(username)
	var raw string
	err := a.db.QueryRow(`SELECT kdf FROM accounts WHERE username=? AND kdf<>''`, username).Scan(&raw)
	if errors.Is(err, sql.ErrNoRows) {
		m := hmac.New(sha256.New, a.key)
		m.Write([]byte(username))
		return KDF{"argon2id", 65536, 3, 1, hex.EncodeToString(m.Sum(nil)[:16])}, nil
	}
	if err != nil {
		return KDF{}, err
	}
	var k KDF
	return k, json.Unmarshal([]byte(raw), &k)
}

func (a *Accounts) Check(username, secret string) (Account, bool) {
	var acc Account
	var want string
	err := a.db.QueryRow(`SELECT `+accountColumns+`, a.secret FROM accounts a WHERE a.username=?`, CleanUsername(username)).
		Scan(append(acc.fields(), &want)...)
	if subtle.ConstantTimeCompare([]byte(hash(secret)), []byte(want)) != 1 || err != nil {
		return Account{}, false
	}
	return acc, true
}

// SetLogin changes the password. It signs out every device but this one, unless others may stay. If the same password
// opens an encrypted journal, lock is the journal's key locked with the new one.
func (a *Accounts) SetLogin(account string, l Login, lock, this string, others bool) error {
	if !l.valid() || lock != "" && !lockRe.MatchString(lock) {
		return ErrInvalid
	}
	tx, err := a.db.Begin()
	if err != nil {
		return err
	}
	defer tx.Rollback()
	var same int
	if err := tx.QueryRow(`SELECT COUNT(*) FROM keys k JOIN accounts a ON a.id=k.account WHERE a.id=? AND k.secret=a.secret`, account).Scan(&same); err != nil {
		return err
	}
	if same == 1 {
		if lock == "" {
			return ErrLockNeeded
		}
		if err := setLock(tx, account, Lock{l, lock}); err != nil {
			return err
		}
	}
	if err := setLogin(tx, account, l); err != nil {
		return err
	}
	if !others {
		if _, err := tx.Exec(`DELETE FROM devices WHERE account=? AND id<>?`, account, this); err != nil {
			return err
		}
	}
	return tx.Commit()
}

func setLogin(tx *sql.Tx, account string, l Login) error {
	kdf, _ := json.Marshal(l.KDF)
	if _, err := tx.Exec(`UPDATE accounts SET kdf=?, secret=? WHERE id=?`, string(kdf), hash(l.Secret), account); err != nil {
		return err
	}
	_, err := tx.Exec(`DELETE FROM codes WHERE account=?`, account)
	return err
}

// ResetCode makes a code that sets a new password for an account. It works once.
func (a *Accounts) ResetCode(username string, lasts time.Duration) (string, error) {
	code := randomID(16)
	res, err := a.db.Exec(`INSERT INTO codes SELECT ?, id, ? FROM accounts WHERE username=?`,
		hash(code), a.now().Add(lasts).UnixMilli(), CleanUsername(username))
	if err != nil {
		return "", err
	}
	if n, _ := res.RowsAffected(); n == 0 {
		return "", ErrNone
	}
	return code, nil
}

type queryer interface {
	QueryRow(string, ...any) *sql.Row
}

func (a *Accounts) byCode(q queryer, code string) (Account, error) {
	var acc Account
	err := q.QueryRow(`SELECT `+accountColumns+` FROM codes c JOIN accounts a ON a.id=c.account WHERE c.code=? AND c.expires>? AND a.disabled=0`,
		hash(code), a.now().UnixMilli()).Scan(acc.fields()...)
	if errors.Is(err, sql.ErrNoRows) {
		err = ErrNone
	}
	return acc, err
}

// ByCode tells whose password a code can reset.
func (a *Accounts) ByCode(code string) (Account, error) { return a.byCode(a.db, code) }

// Reset uses a code. Every device is signed out.
func (a *Accounts) Reset(code string, l Login) (Account, error) {
	if !l.valid() {
		return Account{}, ErrInvalid
	}
	tx, err := a.db.Begin()
	if err != nil {
		return Account{}, err
	}
	defer tx.Rollback()
	acc, err := a.byCode(tx, code)
	if err != nil {
		return acc, err
	}
	if err := setLogin(tx, acc.ID, l); err != nil {
		return acc, err
	}
	if _, err := tx.Exec(`DELETE FROM devices WHERE account=?`, acc.ID); err != nil {
		return acc, err
	}
	return acc, tx.Commit()
}

// ---- devices ----

type Device struct {
	ID      string `json:"id"`
	Name    string `json:"name"`
	Created int64  `json:"created"`
	Seen    int64  `json:"seen"`
	Open    bool   `json:"open"` // whether it has shown that it has the key of an encrypted journal
}

func (a *Accounts) AddDevice(account, name string) (Device, string, error) {
	name = strings.TrimSpace(name)
	if r := []rune(name); len(r) > 60 {
		name = string(r[:60])
	}
	if name == "" {
		name = "Unnamed device"
	}
	now := a.now().UnixMilli()
	d, token := Device{ID: randomID(4), Name: name, Created: now, Seen: now}, randomID(32)
	_, err := a.db.Exec(`INSERT INTO devices(id,account,name,token,created,seen) VALUES(?,?,?,?,?,?)`, d.ID, account, d.Name, hash(token), now, now)
	return d, token, err
}

func (a *Accounts) ByToken(token string) (Account, Device, bool) {
	var acc Account
	var d Device
	err := a.db.QueryRow(`SELECT `+accountColumns+`, d.id, d.name, d.created, d.seen, d.open FROM devices d JOIN accounts a ON a.id=d.account
		WHERE d.token=? AND a.disabled=0`, hash(token)).Scan(append(acc.fields(), &d.ID, &d.Name, &d.Created, &d.Seen, &d.Open)...)
	if err != nil {
		return acc, d, false
	}
	now := a.now().UnixMilli()
	if now-d.Seen > unusedFor.Milliseconds() {
		a.db.Exec(`DELETE FROM devices WHERE id=?`, d.ID)
		return Account{}, Device{}, false
	}
	// Once an hour is enough for "last seen", and saves a disk write on every request.
	if now-d.Seen > time.Hour.Milliseconds() {
		a.db.Exec(`UPDATE devices SET seen=? WHERE id=?`, now, d.ID)
	}
	return acc, d, true
}

func (a *Accounts) Devices(account string) ([]Device, error) {
	rows, err := a.db.Query(`SELECT id,name,created,seen,open FROM devices WHERE account=? AND seen>=? ORDER BY seen DESC`,
		account, a.now().Add(-unusedFor).UnixMilli())
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	list := []Device{}
	for rows.Next() {
		var d Device
		if err := rows.Scan(&d.ID, &d.Name, &d.Created, &d.Seen, &d.Open); err != nil {
			return nil, err
		}
		list = append(list, d)
	}
	return list, rows.Err()
}

func (a *Accounts) RemoveDevice(account, id string) error {
	_, err := a.db.Exec(`DELETE FROM devices WHERE account=? AND id=?`, account, id)
	return err
}
