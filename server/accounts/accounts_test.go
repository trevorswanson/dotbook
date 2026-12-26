package accounts

import (
	"database/sql"
	"errors"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"dotbook/store"
)

var start = time.Date(2026, 12, 25, 9, 0, 0, 0, time.UTC)

func login(c string) Login {
	return Login{KDF{"argon2id", 65536, 3, 1, strings.Repeat("ab", 16)}, strings.Repeat(c, 64)}
}

func must[T any](t *testing.T) func(T, error) T {
	return func(v T, err error) T {
		t.Helper()
		if err != nil {
			t.Fatal(err)
		}
		return v
	}
}

// open starts from a data folder, as the server does.
func open(t *testing.T, dir string) (*Accounts, *Journals) {
	t.Helper()
	a := must[*Accounts](t)(Open(dir))
	a.now = func() time.Time { return start }
	j := NewJournals(dir)
	t.Cleanup(func() { j.Close(); a.Close() })
	first, done, err := j.Use(FirstJournal)
	if err != nil {
		t.Fatal(err)
	}
	defer done()
	if err := a.Begin(first); err != nil {
		t.Fatal(err)
	}
	return a, j
}

// A data folder as version 1 of the database left it: one journal, one entry, two devices.
func before(t *testing.T) string {
	dir := t.TempDir()
	c := must[*sql.DB](t)(sql.Open("sqlite", filepath.Join(dir, "dotbook.db")))
	defer c.Close()
	seen := start.Add(-time.Hour).UnixMilli()
	if _, err := c.Exec(`CREATE TABLE records (id TEXT PRIMARY KEY, type TEXT NOT NULL, fields TEXT NOT NULL, seq INTEGER NOT NULL);
		CREATE INDEX records_seq ON records(seq);
		CREATE TABLE meta (k TEXT PRIMARY KEY, v TEXT NOT NULL);
		CREATE TABLE devices (id TEXT PRIMARY KEY, name TEXT NOT NULL, token TEXT NOT NULL UNIQUE, created INTEGER NOT NULL, seen INTEGER NOT NULL);
		INSERT INTO meta VALUES('epoch','the-epoch');
		INSERT INTO records VALUES('a','item','{"text":{"v":"Kept","ts":"0abcdefgh-000-phone"}}',7);
		INSERT INTO devices VALUES('d1','Phone',?,?,?),('d2','Laptop',?,?,?);
		PRAGMA user_version=1;`, hash("phone-token"), seen, seen, hash("laptop-token"), seen, seen); err != nil {
		t.Fatal(err)
	}
	return dir
}

func TestUpgradeKeepsTheJournalAndItsDevices(t *testing.T) {
	dir := before(t)
	a, j := open(t, dir)
	acc, d, ok := a.ByToken("phone-token")
	if !ok || d.Name != "Phone" || !acc.Admin || acc.Username != "" || acc.Journal != FirstJournal {
		t.Fatal(acc, d, ok)
	}
	st, done, _ := j.Use(acc.Journal)
	defer done()
	if s := st.State(); s.Epoch != "the-epoch" || s.Cursor != 7 {
		t.Fatal("devices would have to start over:", s)
	}
	if copies, _ := filepath.Glob(filepath.Join(dir, "backups", "before-v2-*.db")); len(copies) != 1 {
		t.Fatal("copies", copies)
	}
	// A device that is signed out stays out, also after the next start.
	if err := a.RemoveDevice(acc.ID, d.ID); err != nil {
		t.Fatal(err)
	}
	b, _ := open(t, dir)
	if _, _, ok := b.ByToken("phone-token"); ok {
		t.Fatal("the next start brought a device back")
	}
	if _, _, ok := b.ByToken("laptop-token"); !ok {
		t.Fatal("the other device is gone")
	}
	if n := must[[]string](t)(b.Journals()); len(n) != 1 {
		t.Fatal("accounts", n)
	}
}

func TestRestoringAnOldJournalBringsNoDevicesBack(t *testing.T) {
	dir := t.TempDir()
	open(t, dir)
	raw := must[[]byte](t)(os.ReadFile(filepath.Join(before(t), "dotbook.db")))
	fresh := t.TempDir()
	for name, b := range map[string][]byte{"dotbook.db": raw, "accounts.db": must[[]byte](t)(copyOf(t, dir))} {
		os.WriteFile(filepath.Join(fresh, name), b, 0o600)
	}
	a, _ := open(t, fresh)
	if _, _, ok := a.ByToken("phone-token"); ok {
		t.Fatal("signed in from an old copy")
	}
}

// copyOf returns today's backup of the accounts in dir.
func copyOf(t *testing.T, dir string) ([]byte, error) {
	a := must[*Accounts](t)(Open(dir))
	defer a.Close()
	a.now = func() time.Time { return start }
	name, err := a.Backup()
	if err != nil {
		return nil, err
	}
	return os.ReadFile(filepath.Join(dir, "backups", "accounts", name))
}

func TestARestoredBackupSignsEveryoneOut(t *testing.T) {
	dir := t.TempDir()
	a, _ := open(t, dir)
	acc := must[Account](t)(a.Claim("trevor", login("1")))
	_, token, _ := a.AddDevice(acc.ID, "Phone")
	code := must[string](t)(a.ResetCode("trevor", CodeLasts))
	fresh := t.TempDir()
	os.WriteFile(filepath.Join(fresh, "accounts.db"), must[[]byte](t)(copyOf(t, dir)), 0o600)
	b, _ := open(t, fresh)
	if _, _, ok := b.ByToken(token); ok {
		t.Fatal("a sign-in came back")
	}
	if _, err := b.ByCode(code); !errors.Is(err, ErrNone) {
		t.Fatal("a code came back:", err)
	}
	if _, ok := b.Check("trevor", login("1").Secret); !ok {
		t.Fatal("the account is gone")
	}
}

func TestClaimWorksOnce(t *testing.T) {
	a, _ := open(t, t.TempDir())
	for _, bad := range []string{"", "a b", "../x", "-x", strings.Repeat("a", 33)} {
		if _, err := a.Claim(bad, login("1")); !errors.Is(err, ErrInvalid) {
			t.Errorf("%q: %v", bad, err)
		}
	}
	weak := login("1")
	weak.KDF.Memory = 8
	if _, err := a.Claim("trevor", weak); !errors.Is(err, ErrInvalid) {
		t.Error("weak settings:", err)
	}
	if acc, err := a.Claim(" Trevor ", login("1")); err != nil || acc.Username != "trevor" || !acc.Admin {
		t.Fatal(acc, err)
	}
	if _, err := a.Claim("mallory", login("2")); !errors.Is(err, ErrTaken) {
		t.Fatal(err)
	}
	if _, ok := a.Unclaimed(); ok {
		t.Fatal("still unclaimed")
	}
	if _, ok := a.Check("mallory", login("2").Secret); ok {
		t.Fatal("mallory got in")
	}
	if _, ok := a.Check("", ""); ok {
		t.Fatal("no name got in")
	}
}

func TestAccountsAreSeparate(t *testing.T) {
	a, j := open(t, t.TempDir())
	trevor := must[Account](t)(a.Claim("trevor", login("1")))
	dana := must[Account](t)(a.Add("dana", login("2")))
	if _, err := a.Add("Dana", login("3")); !errors.Is(err, ErrTaken) {
		t.Fatal(err)
	}
	if dana.Admin || dana.Journal == trevor.Journal {
		t.Fatal(dana)
	}
	d, token, _ := a.AddDevice(trevor.ID, "Phone")
	a.RemoveDevice(dana.ID, d.ID)
	if _, _, ok := a.ByToken(token); !ok {
		t.Fatal("dana signed out trevor's phone")
	}
	if list := must[[]Device](t)(a.Devices(dana.ID)); len(list) != 0 {
		t.Fatal("dana sees", list)
	}
	one, done1, _ := j.Use(trevor.Journal)
	two, done2, _ := j.Use(dana.Journal)
	defer done1()
	defer done2()
	ts := store.MakeStamp(time.Now().UnixMilli(), 0, "phone")
	ch := store.Change{ID: "same-id", Type: "item", Fields: map[string]store.FieldChange{"text": {V: []byte(`"Hi"`), TS: ts}}}
	if err := one.Push([]store.Change{ch}); err != nil {
		t.Fatal(err)
	}
	ch.Type = "habit"
	if recs, _ := two.All(); len(recs) != 0 {
		t.Fatal("dana reads", recs)
	}
	if err := two.Push([]store.Change{ch}); err != nil {
		t.Fatal("an id in one journal is in the way in another:", err)
	}
}

func TestAskingForAKDFTellsNothing(t *testing.T) {
	a, _ := open(t, t.TempDir())
	must[Account](t)(a.Claim("trevor", login("1")))
	one, two := must[KDF](t)(a.KDF("nobody")), must[KDF](t)(a.KDF("Nobody "))
	if !one.valid() || one != two || one.Salt == must[KDF](t)(a.KDF("someone")).Salt {
		t.Fatal(one, two)
	}
	if must[KDF](t)(a.KDF("TREVOR")) != login("1").KDF {
		t.Fatal("not trevor's own")
	}
}

func TestPasswordsAndCodes(t *testing.T) {
	a, _ := open(t, t.TempDir())
	acc := must[Account](t)(a.Claim("trevor", login("1")))
	phone, phoneToken, _ := a.AddDevice(acc.ID, "Phone")
	_, laptopToken, _ := a.AddDevice(acc.ID, "Laptop")
	in := func(token string) bool { _, _, ok := a.ByToken(token); return ok }
	if err := a.SetLogin(acc.ID, login("2"), "", phone.ID, true); err != nil || !in(laptopToken) {
		t.Fatal("asked to keep the laptop:", err)
	}
	if err := a.SetLogin(acc.ID, login("3"), "", phone.ID, false); err != nil || !in(phoneToken) || in(laptopToken) {
		t.Fatal("only this device should stay:", err)
	}
	if _, err := a.ResetCode("nobody", CodeLasts); !errors.Is(err, ErrNone) {
		t.Fatal(err)
	}
	late := must[string](t)(a.ResetCode("trevor", CodeLasts))
	a.now = func() time.Time { return start.Add(2 * CodeLasts) }
	if _, err := a.Reset(late, login("4")); !errors.Is(err, ErrNone) {
		t.Fatal("an old code works:", err)
	}
	code := must[string](t)(a.ResetCode("trevor", CodeLasts))
	if _, err := a.Reset(code, login("4")); err != nil || in(phoneToken) {
		t.Fatal("a reset signs everything out:", err)
	}
	if _, err := a.Reset(code, login("5")); !errors.Is(err, ErrNone) {
		t.Fatal("a code works twice:", err)
	}
	if _, ok := a.Check("trevor", login("4").Secret); !ok {
		t.Fatal("the new password doesn't work")
	}
}

func TestUnusedSignInsEnd(t *testing.T) {
	a, _ := open(t, t.TempDir())
	acc, _ := a.Unclaimed()
	_, token, _ := a.AddDevice(acc.ID, "Phone")
	later := start
	for range 5 { // used every 80 days
		later = later.Add(80 * 24 * time.Hour)
		a.now = func() time.Time { return later }
		if _, _, ok := a.ByToken(token); !ok {
			t.Fatal("a device in use was signed out")
		}
	}
	later = later.Add(unusedFor + time.Hour)
	if _, _, ok := a.ByToken(token); ok {
		t.Fatal("still signed in")
	}
}

func TestIdleJournalsAreClosed(t *testing.T) {
	_, j := open(t, t.TempDir())
	st, done, _ := j.Use("abc")
	j.CloseIdle(time.Now().Add(time.Hour))
	if _, err := st.All(); err != nil {
		t.Fatal("closed while in use:", err)
	}
	done()
	j.CloseIdle(time.Now())
	if _, err := st.All(); err != nil {
		t.Fatal("closed too soon:", err)
	}
	j.CloseIdle(time.Now().Add(time.Hour))
	if _, err := st.All(); err == nil {
		t.Fatal("still open")
	}
	if _, done, err := j.Use("abc"); err != nil {
		t.Fatal(err)
	} else {
		done()
	}
}
