package vault

import (
	"encoding/json"
	"os"
	"path/filepath"
	"reflect"
	"strings"
	"testing"
	"time"

	"dotbook/store"
)

func rec(id, typ string, f map[string]any) store.Record {
	r := store.Record{ID: id, Type: typ, Fields: map[string]store.Field{}}
	for k, v := range f {
		raw, _ := json.Marshal(v)
		r.Fields[k] = store.Field{V: raw}
	}
	return r
}

var journal = []store.Record{
	rec("p", "collection", map[string]any{"title": "Kitchen: phase 1/2"}),
	rec("a", "item", map[string]any{"kind": "task", "text": "Call plumber", "log": "d/2026-12-26", "order": 1, "star": true}),
	rec("a1", "mark", map[string]any{"item": "a", "log": "d/2026-12-25", "order": 1, "to": "d/2026-12-26"}),
	rec("b", "item", map[string]any{"kind": "event", "text": "Dentist", "log": "f/2027-01", "date": "2027-01-14", "time": "15:00", "order": 2}),
	rec("b1", "mark", map[string]any{"item": "b", "log": "d/2026-12-25", "order": 2, "to": "f/2027-01"}),
	rec("c", "item", map[string]any{"kind": "note", "text": "Sink is 60 cm", "log": "d/2026-12-25", "order": 3}),
	rec("d", "item", map[string]any{"kind": "task", "text": "Measure twice", "log": "d/2026-12-25", "order": 4, "parent": "c", "done": 17}),
	rec("e", "item", map[string]any{"kind": "task", "text": "Gone", "log": "d/2026-12-25", "deleted": true}),
	rec("g", "item", map[string]any{"kind": "task", "text": "Buy tap", "log": "c/p", "order": 5, "dropped": true}),
	rec("h", "habit", map[string]any{"name": "Read"}),
	rec("t1", "tick", map[string]any{"habit": "h", "date": "2026-12-02", "on": true}),
	rec("t2", "tick", map[string]any{"habit": "h", "date": "2026-12-11", "on": true}),
	rec("w:2026-12-21", "review", map[string]any{"a1": "Finished the quote"}),
}

func TestRender(t *testing.T) {
	out := Render(journal, "2026-12-25")
	want := map[string][]string{
		"Daily/2026-12-25.md": {"# Friday, December 25, 2026", "- [>] **Call plumber** → [[2026-12-26]]",
			"- [<] Dentist ([[2027-01-14]] 15:00) → [[Future log#January 2027|January 2027]]", "- Sink is 60 cm\n\t- [x] Measure twice"},
		"Daily/2026-12-26.md":              {"- [ ] **Call plumber**"},
		"Daily/2027-01-14.md":              {"## Dated\n\n- [o] 15:00 Dentist"},
		"Monthly/2027-01.md":               {"## Calendar\n\n- [o] Dentist ([[2027-01-14]] 15:00)"},
		"Future log.md":                    {"## January 2027\n\n- [o] Dentist"},
		"Collections/Kitchen phase 1 2.md": {"# Kitchen: phase 1/2", "- [-] ~~Buy tap~~"},
		"Monthly/2026-12.md":               {"- Read: 2 days (2, 11)"},
		"Reviews/Week of 2026-12-21.md":    {"## What went well?\n\nFinished the quote"},
	}
	if len(out) != len(want) {
		t.Errorf("files: %v", out)
	}
	for name, parts := range want {
		for _, p := range parts {
			if !strings.Contains(out[name], p) {
				t.Errorf("%s lacks %q:\n%s", name, p, out[name])
			}
		}
	}
	if strings.Contains(out["Daily/2026-12-25.md"], "Gone") {
		t.Error("deleted bullet written")
	}
}

func TestRenderWhenTheMonthHasCome(t *testing.T) {
	out := Render([]store.Record{
		rec("a", "item", map[string]any{"kind": "task", "text": "Skis", "log": "f/2027-01", "order": 1, "body": "Wax them"}),
		rec("a1", "mark", map[string]any{"item": "a", "log": "d/2026-12-25", "order": 1, "to": "f/2027-01"}),
		rec("b", "item", map[string]any{"kind": "task", "text": "Boots", "log": "f/2027-01", "order": 2, "parent": "a"}),
		rec("c", "item", map[string]any{"kind": "task", "text": "Laces", "log": "f/2027-01", "order": 3, "parent": "b"}),
		rec("d", "item", map[string]any{"kind": "event", "text": "Snow", "log": "d/2027-01-02", "order": 4}),
		rec("e", "item", map[string]any{"kind": "task", "text": "Odd", "log": "m/2027-01", "date": "../../x", "order": 5}),
	}, "2027-01-02")
	want := map[string]string{
		"Daily/2026-12-25.md": header + "# Friday, December 25, 2026\n\n- [<] Skis → [[2027-01]]\n",
		"Daily/2027-01-02.md": header + "# Saturday, January 2, 2027\n\n- [o] Snow\n",
		"Monthly/2027-01.md": header + "# January 2027\n\n- [ ] Odd\n- [ ] Skis\n  Wax them\n\t- [ ] Boots\n- [ ] Laces\n" +
			"\n## Calendar\n\n- [o] Snow ([[2027-01-02]])\n",
	}
	if !reflect.DeepEqual(out, want) {
		t.Errorf("got %q", out)
	}
}

func TestUntilTomorrow(t *testing.T) {
	if d := untilTomorrow(time.Date(2026, 12, 31, 23, 59, 0, 0, time.UTC)); d != 61*time.Second {
		t.Error(d)
	}
}

func TestWriteLeavesOtherFilesAlone(t *testing.T) {
	dir := t.TempDir()
	mine := filepath.Join(dir, "My note.md")
	os.WriteFile(mine, []byte("mine"), 0o644)
	now := journal
	v := New(dir, func() ([]store.Record, error) { return now, nil })
	if err := v.Write(); err != nil {
		t.Fatal(err)
	}
	day := filepath.Join(dir, "Daily", "2026-12-25.md")
	before, _ := os.Stat(day)
	if err := v.Write(); err != nil {
		t.Fatal(err)
	}
	if after, _ := os.Stat(day); !after.ModTime().Equal(before.ModTime()) {
		t.Error("rewrote a file that hadn't changed")
	}
	os.WriteFile(day, []byte("typed in Obsidian"), 0o644)
	now = nil // everything deleted
	if err := v.Write(); err != nil {
		t.Fatal(err)
	}
	left, _ := filepath.Glob(filepath.Join(dir, "Daily", "*"))
	if len(left) != 1 || !strings.Contains(left[0], "your edit") {
		t.Errorf("left %v", left)
	}
	if b, _ := os.ReadFile(mine); string(b) != "mine" {
		t.Error("touched someone else's file")
	}
}

func TestNothingIsWrittenOutsideTheFolder(t *testing.T) {
	above := t.TempDir()
	dir := filepath.Join(above, "vault")
	recs := []store.Record{
		rec("h", "habit", map[string]any{"name": "Walk"}),
		rec("t", "tick", map[string]any{"habit": "h", "date": "../../a-01", "on": true}),
	}
	v := New(dir, func() ([]store.Record, error) { return recs, nil })
	if err := v.Write(); err != nil {
		t.Fatal(err)
	}
	// The list of files sits in a folder that other programs write to.
	theirs := filepath.Join(above, "theirs.db")
	os.WriteFile(theirs, []byte("x"), 0o644)
	os.WriteFile(filepath.Join(dir, manifestName), []byte(`{"../theirs.db":"0"}`), 0o644)
	if err := v.Write(); err != nil {
		t.Error(err)
	}
	left, _ := filepath.Glob(filepath.Join(above, "*"))
	if len(left) != 2 {
		t.Errorf("left %v", left)
	}
}
