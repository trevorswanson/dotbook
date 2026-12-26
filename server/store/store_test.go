package store

import (
	"context"
	"encoding/json"
	"errors"
	"math/rand"
	"os"
	"path/filepath"
	"reflect"
	"strings"
	"testing"
	"time"
)

var base = time.Date(2026, 12, 25, 9, 0, 0, 0, time.UTC)

func open(t *testing.T, dir string) *Store {
	t.Helper()
	s, err := Open(dir)
	if err != nil {
		t.Fatal(err)
	}
	s.now = func() time.Time { return base }
	t.Cleanup(func() { s.Close() })
	return s
}

func at(sec int, node string) string {
	return MakeStamp(base.UnixMilli()-3600_000+int64(sec)*1000, 0, node)
}

func set(id, field string, v any, ts, on string) Change {
	raw, _ := json.Marshal(v)
	return Change{ID: id, Type: "item", Fields: map[string]FieldChange{field: {V: raw, TS: ts, Base: on}}}
}

func push(t *testing.T, s *Store, ch ...Change) {
	t.Helper()
	if err := s.Push(ch); err != nil {
		t.Fatal(err)
	}
}

func byType(t *testing.T, s *Store, typ string) []Record {
	t.Helper()
	all, err := s.All()
	if err != nil {
		t.Fatal(err)
	}
	var out []Record
	for _, r := range all {
		if r.Type == typ {
			out = append(out, r)
		}
	}
	return out
}

func value(r Record, f string) string { return string(r.Fields[f].V) }

func TestDifferentFieldsBothSurvive(t *testing.T) {
	s := open(t, t.TempDir())
	push(t, s, set("a", "text", "Call plumber", at(1, "phone"), ""))
	push(t, s, set("a", "log", "d/2026-12-26", at(5, "laptop"), ""))
	push(t, s, set("a", "done", true, at(3, "phone"), ""))
	it := byType(t, s, "item")[0]
	if value(it, "log") != `"d/2026-12-26"` || value(it, "done") != "true" {
		t.Fatalf("lost a change: %v", it.Fields)
	}
}

func TestSameTextKeepsTheLosingWording(t *testing.T) {
	first := set("a", "text", "Call plumber", at(1, "phone"), "")
	phone := set("a", "text", "Call plumber re boiler", at(10, "phone"), at(1, "phone"))
	laptop := set("a", "text", "Email plumber", at(20, "laptop"), at(1, "phone"))
	for name, order := range map[string][]Change{"phone first": {phone, laptop}, "laptop first": {laptop, phone}} {
		t.Run(name, func(t *testing.T) {
			s := open(t, t.TempDir())
			push(t, s, first)
			push(t, s, order[0])
			push(t, s, order[1])
			push(t, s, order[0]) // a retry after a lost reply
			push(t, s, order[1])
			if got := value(byType(t, s, "item")[0], "text"); got != `"Email plumber"` {
				t.Fatalf("text = %s", got)
			}
			c := byType(t, s, "conflict")
			if len(c) != 1 || value(c[0], "value") != `"Call plumber re boiler"` || value(c[0], "item") != `"a"` {
				t.Fatalf("conflicts = %+v", c)
			}
		})
	}
}

func TestNormalEditsAreNotConflicts(t *testing.T) {
	s := open(t, t.TempDir())
	one := set("a", "text", "One", at(1, "phone"), "")
	push(t, s, one)
	push(t, s, set("a", "text", "Two", at(2, "laptop"), at(1, "phone")))
	push(t, s, one) // the phone never heard that this arrived
	push(t, s, set("a", "text", "Three", at(3, "phone"), at(2, "laptop")))
	push(t, s, set("a", "text", "Four", at(4, "phone"), at(2, "laptop"))) // same device again before a reply
	if c := byType(t, s, "conflict"); len(c) != 0 {
		t.Fatalf("made up a conflict: %+v", c)
	}
	if got := value(byType(t, s, "item")[0], "text"); got != `"Four"` {
		t.Fatalf("text = %s", got)
	}
}

func TestARetryOnAMuchEditedRecordKeepsAConflictSettled(t *testing.T) {
	s := open(t, t.TempDir())
	for i := range maxSeen + 6 {
		push(t, s, set("a", "text", i, at(100+i, "node1"), "*"))
	}
	push(t, s, set("a", "text", "Newest", at(200, "node1"), "*"))
	late := set("a", "text", "Written offline", at(50, "node2"), at(1, "node1"))
	push(t, s, late)
	c := byType(t, s, "conflict")
	if len(c) != 1 {
		t.Fatalf("conflicts = %+v", c)
	}
	settled := set(c[0].ID, "resolved", true, MakeStamp(base.UnixMilli()+1000, 0, "node1"), "*")
	settled.Type = "conflict"
	push(t, s, settled)
	s.now = func() time.Time { return base.Add(time.Minute) }
	push(t, s, late) // the phone never heard that this arrived
	if got := value(byType(t, s, "conflict")[0], "resolved"); got != "true" {
		t.Fatal("the retry opened a settled conflict again")
	}
}

func TestAnyOrderGivesTheSameJournal(t *testing.T) {
	rng := rand.New(rand.NewSource(7))
	var changes []Change
	for i := range 120 {
		id := string(rune('a' + rng.Intn(4)))
		f := []string{"text", "log", "done"}[rng.Intn(3)]
		changes = append(changes, set(id, f, rng.Intn(1000), at(i, []string{"phone", "laptop", "tablet"}[rng.Intn(3)]), "*"))
	}
	var want map[string]string
	for range 20 {
		s := open(t, t.TempDir())
		rng.Shuffle(len(changes), func(i, j int) { changes[i], changes[j] = changes[j], changes[i] })
		push(t, s, changes[:70]...)
		push(t, s, changes[40:]...)
		got := map[string]string{}
		for _, r := range byType(t, s, "item") {
			for f := range r.Fields {
				got[r.ID+"."+f] = value(r, f) + r.Fields[f].TS
			}
		}
		if want == nil {
			want = got
		} else if !reflect.DeepEqual(want, got) {
			t.Fatal("the result depends on the order changes arrive in")
		}
	}
}

func TestRefusals(t *testing.T) {
	s := open(t, t.TempDir())
	good := set("a", "text", "x", at(1, "phone"), "")
	future := set("b", "text", "x", MakeStamp(base.Add(time.Hour).UnixMilli(), 0, "phone"), "")
	if err := s.Push([]Change{good, future}); !errors.Is(err, ErrClock) {
		t.Fatalf("future stamp: %v", err)
	}
	var bad BadChange
	if err := s.Push([]Change{good, set("../x", "text", "x", at(1, "phone"), "")}); !errors.As(err, &bad) {
		t.Fatalf("bad id: %v", err)
	}
	other := good
	other.Type = "habit"
	if err := s.Push([]Change{good, other}); !errors.As(err, &bad) {
		t.Fatalf("changed type: %v", err)
	}
	if all, _ := s.All(); len(all) != 0 || s.State().Cursor != 0 {
		t.Fatal("a refused push left something behind")
	}
}

func TestBackupRestoresWithNewEpoch(t *testing.T) {
	dir := t.TempDir()
	s := open(t, dir)
	push(t, s, set("a", "text", "Kept", at(1, "phone"), ""))
	name, err := s.Backup()
	if err != nil || name == "" {
		t.Fatal(name, err)
	}
	if again, _ := s.Backup(); again != "" {
		t.Fatal("second backup on the same day")
	}
	raw, err := os.ReadFile(filepath.Join(dir, "backups", name))
	if err != nil {
		t.Fatal(err)
	}
	dir2 := t.TempDir()
	os.WriteFile(filepath.Join(dir2, "dotbook.db"), raw, 0o600)
	r := open(t, dir2)
	if r.State().Epoch == s.State().Epoch || len(byType(t, r, "item")) != 1 {
		t.Fatal("a restored backup must hold the data and have its own epoch")
	}
}

func TestUpgradeSavesACopyAndRollsBack(t *testing.T) {
	dir := t.TempDir()
	s := open(t, dir)
	push(t, s, set("a", "text", "Kept", at(1, "phone"), ""))
	s.Close()
	shipped := migrations
	defer func() { migrations = shipped }()

	migrations = append(append([]string{}, shipped...), `CREATE TABLE extra (x); BROKEN SQL;`)
	if _, err := Open(dir); err == nil {
		t.Fatal("a broken upgrade must stop the server")
	}
	if copies, _ := filepath.Glob(filepath.Join(dir, "backups", "before-*.db")); len(copies) != 1 {
		t.Fatalf("copies = %v", copies)
	}
	migrations = shipped
	s = open(t, dir)
	if len(byType(t, s, "item")) != 1 {
		t.Fatal("the failed upgrade changed the data")
	}
	s.Close()

	migrations = append(append([]string{}, shipped...), `CREATE TABLE extra (x);`)
	s = open(t, dir)
	s.Close()
	migrations = shipped
	if _, err := Open(dir); err == nil {
		t.Fatal("an older server must refuse a newer database")
	}
}

func TestSinceIsPagedAndComplete(t *testing.T) {
	s := open(t, t.TempDir())
	for page := range 3 {
		var ch []Change
		for i := range 900 {
			ch = append(ch, set("i"+randomID(8), "text", i, at(page*1000+i, "phone"), ""))
		}
		push(t, s, ch...)
	}
	all, err := s.All()
	if err != nil || len(all) != 2700 {
		t.Fatal(len(all), err)
	}
}

func TestEraseWhatWasDeletedLongAgo(t *testing.T) {
	s := open(t, t.TempDir())
	now := base
	s.now = func() time.Time { return now }
	push(t, s, set("a", "text", "A secret", at(1, "phone"), ""), set("a", "body", "More of it", at(2, "phone"), ""), set("b", "text", "Stays", at(3, "phone"), ""),
		set("d", "text", "First wording", at(4, "phone"), ""))
	push(t, s, set("d", "text", "Second wording", at(5, "laptop"), "")) // a conflict, which keeps the first wording
	push(t, s, set("a", "deleted", true, at(6, "phone"), ""), set("d", "deleted", true, at(6, "phone"), ""), set("b", "deleted", false, at(6, "phone"), ""))
	month := 30 * 24 * time.Hour
	erase := func(want int) {
		t.Helper()
		if n, err := s.Erase(now.Add(-month)); err != nil || n != want {
			t.Fatalf("erased %d, want %d (%v)", n, want, err)
		}
	}
	erase(0)
	now = base.Add(29 * 24 * time.Hour)
	erase(0)
	now = base.Add(month + time.Minute)
	cursor := s.State().Cursor
	erase(3)
	erase(0)
	recs, _, _, err := s.Since(cursor)
	if err != nil || len(recs) != 3 {
		t.Fatal("devices have to hear about it:", recs, err)
	}
	raw, _ := json.Marshal(recs)
	all, _ := s.All()
	everything, _ := json.Marshal(all)
	for _, gone := range []string{"secret", "More of it", "wording"} {
		if strings.Contains(string(everything), gone) {
			t.Errorf("%q is still there: %s", gone, raw)
		}
	}
	if !strings.Contains(string(everything), "Stays") {
		t.Error("too much is gone")
	}

	// A device that was away wrote something newer, which is kept for a month, too.
	late := set("a", "text", "Written on a plane", MakeStamp(now.UnixMilli(), 0, "tablet"), at(1, "phone"))
	push(t, s, late)
	erase(0)
	now = now.Add(month + time.Hour)
	if n, _ := s.Erase(now.Add(-month)); n == 0 {
		t.Error("the late words stay for good")
	}
}

func sealed(id, field, v, ts, on string) Change {
	raw, _ := json.Marshal("1" + v + strings.Repeat("A", 40))
	return Change{ID: id, Type: SealedType, Fields: map[string]FieldChange{field: {V: raw, TS: ts, Base: on}}}
}

func TestSealedJournal(t *testing.T) {
	dir := t.TempDir()
	s := open(t, dir)
	if err := s.Seal(); err != nil {
		t.Fatal(err)
	}
	s.Close()
	s = open(t, dir)
	if !s.State().Sealed {
		t.Fatal("it forgot that it is sealed")
	}
	plain := set("r1", "f1", "Buy milk", at(1, "node1"), "")
	typed := sealed("r1", "f1", "a", at(1, "node1"), "")
	typed.Type = "item"
	disguised := plain
	disguised.Type = SealedType
	number := set("r1", "f1", 7, at(1, "node1"), "")
	number.Type = SealedType
	settled := set("c1", "resolved", "words", at(1, "node1"), "")
	settled.Type = "conflict"
	for _, ch := range []Change{plain, typed, disguised, number, settled} {
		if err := s.Push([]Change{ch}); err == nil {
			t.Errorf("%+v is not encrypted, and passes", ch)
		}
	}

	// Every value that loses is kept, because only the devices can tell which are words.
	push(t, s, sealed("r1", "f1", "first", at(1, "node1"), ""))
	push(t, s, sealed("r1", "f1", "phone", at(3, "node1"), at(1, "node1")))
	late := sealed("r1", "f1", "laptop", at(2, "node2"), at(1, "node1"))
	push(t, s, late, late)
	c := byType(t, s, "conflict")
	if len(c) != 1 || c[0].ID[0] != 'c' || value(c[0], "ts") != `"`+at(2, "node2")+`"` || !strings.HasPrefix(value(c[0], "value"), `"1laptop`) ||
		value(c[0], "item") != `"r1"` || value(c[0], "field") != `"f1"` {
		t.Fatalf("%+v", c)
	}
	settled = set(c[0].ID, "resolved", true, MakeStamp(base.UnixMilli()+1, 0, "node1"), "*")
	settled.Type = "conflict"
	push(t, s, settled)
	if _, err := s.Erase(base.Add(time.Hour)); err != nil {
		t.Fatal(err)
	}
	if got := value(byType(t, s, "conflict")[0], "value"); got != `""` {
		t.Fatal("a settled conflict is still there:", got)
	}
}

func TestOnlyAnEmptyJournalIsSealed(t *testing.T) {
	s := open(t, t.TempDir())
	push(t, s, set("a", "text", "Hi", at(1, "node1"), ""))
	if err := s.Seal(); !errors.Is(err, ErrNotSealed) || s.State().Sealed {
		t.Fatal(err)
	}
}

func TestCloseEndsWaiting(t *testing.T) {
	st, err := Open(t.TempDir())
	if err != nil {
		t.Fatal(err)
	}
	done := make(chan int64)
	go func() { done <- st.Wait(context.Background(), st.State().Cursor) }()
	time.Sleep(20 * time.Millisecond)
	st.Close()
	select {
	case <-done:
	case <-time.After(2 * time.Second):
		t.Fatal("still waiting")
	}
}
