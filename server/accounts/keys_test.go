package accounts

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"dotbook/store"
)

func someKeys() *Keys {
	lock := "1" + strings.Repeat("a", 80)
	return &Keys{Lock{login("1"), lock}, Recovery{strings.Repeat("2", 64), lock}, strings.Repeat("3", 64)}
}

func TestReplacedJournalsAreDeletedWithTheirCopies(t *testing.T) {
	dir := before(t)
	a, j := open(t, dir)
	acc, d, _ := a.ByToken("phone-token")
	accountCopy := must[string](t)(a.Backup())
	id := must[string](t)(a.StartMove(acc.ID))
	st, done, err := j.Use(id)
	if err != nil {
		t.Fatal(err)
	}
	if err := st.Seal(); err != nil {
		t.Fatal(err)
	}
	done()
	if err := a.FinishMove(acc.ID, id, d.ID, someKeys()); err != nil {
		t.Fatal(err)
	}
	if err := a.Sweep(j); err != nil {
		t.Fatal(err)
	}
	if copies, _ := filepath.Glob(filepath.Join(dir, "backups", "*.db*")); len(copies) != 0 {
		t.Fatal("copies of the plain journal are still there:", copies)
	}
	if _, err := os.Stat(filepath.Join(dir, "backups", "accounts", accountCopy)); err != nil {
		t.Fatal("the copy of the accounts is gone:", err)
	}
	for _, f := range []string{"dotbook.db", "dotbook.db-wal"} {
		if raw, _ := os.ReadFile(filepath.Join(dir, f)); strings.Contains(string(raw), "Kept") {
			t.Fatal("the words are still in", f)
		}
	}
	// The next start goes on with the encrypted one.
	j.Close()
	b, j := open(t, dir)
	acc, d, ok := b.ByToken("phone-token")
	if !ok || !acc.Sealed || acc.Journal != id || !d.Open {
		t.Fatal(acc, d, ok)
	}
	if _, d, _ := b.ByToken("laptop-token"); d.Open {
		t.Fatal("a device that never had the key has the journal")
	}

	// And back, by way of a try that was given up.
	id = must[string](t)(b.StartMove(acc.ID))
	if _, done, err := j.Use(id); err != nil {
		t.Fatal(err)
	} else {
		done()
	}
	b.now = func() time.Time { return start.Add(25 * time.Hour) }
	if err := b.Sweep(j); err != nil {
		t.Fatal(err)
	}
	if _, err := os.Stat(filepath.Join(dir, "journals", id)); !os.IsNotExist(err) || b.Moving(acc.ID, id) {
		t.Fatal("a move that was given up is still there:", err)
	}
	id = must[string](t)(b.StartMove(acc.ID))
	if err := b.FinishMove(acc.ID, id, d.ID, nil); err != nil {
		t.Fatal(err)
	}
	if acc, _, _ = b.ByToken("phone-token"); acc.Sealed || acc.Journal != id {
		t.Fatal(acc)
	}
}

func TestFreeze(t *testing.T) {
	st := must[*store.Store](t)(store.Open(t.TempDir()))
	defer st.Close()
	s := st.State()
	if st.Freeze(s.Epoch, s.Cursor+1) || st.Freeze("other", s.Cursor) || !st.Freeze(s.Epoch, s.Cursor) || st.Freeze(s.Epoch, s.Cursor) {
		t.Fatal("frozen at the wrong time")
	}
	ch := []store.Change{{ID: "a", Type: "item", Fields: map[string]store.FieldChange{"text": {V: []byte(`"Hi"`), TS: store.MakeStamp(time.Now().UnixMilli(), 0, "node1")}}}}
	if err := st.Push(ch); err != store.ErrMoved {
		t.Fatal(err)
	}
	st.Thaw()
	if err := st.Push(ch); err != nil {
		t.Fatal(err)
	}
}

func TestShelf(t *testing.T) {
	dir := before(t)
	a, j := open(t, dir)
	acc, d, _ := a.ByToken("phone-token")
	id := must[string](t)(a.StartMove(acc.ID))
	use := func(id string) {
		t.Helper()
		_, done, err := j.Use(id)
		if err != nil {
			t.Fatal(err)
		}
		done()
	}
	use(id)
	if err := a.FinishMove(acc.ID, id, d.ID, someKeys()); err != nil {
		t.Fatal(err)
	}
	if err := a.Shelve(acc.ID); err != nil {
		t.Fatal(err)
	}
	acc, d, _ = a.ByToken("phone-token")
	if acc.Sealed || acc.Shelved == 0 || acc.Journal == id || d.Open {
		t.Fatal(acc, d)
	}
	use(acc.Journal)
	there := func(id string) bool {
		_, err := os.Stat(filepath.Join(dir, "journals", id))
		return err == nil
	}
	sweep := func(days int) {
		t.Helper()
		a.now = func() time.Time { return start.AddDate(0, 0, days) }
		if err := a.Sweep(j); err != nil {
			t.Fatal(err)
		}
	}
	if sweep(29); !there(id) || !there(acc.Journal) {
		t.Fatal("a journal is gone too early")
	}
	if sweep(31); there(id) || !there(acc.Journal) {
		t.Fatal("the wrong journal is there after a month")
	}
	if acc, _, _ = a.ByToken("phone-token"); acc.Shelved != 0 {
		t.Fatal(acc)
	}
}
