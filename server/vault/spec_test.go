package vault

import (
	"encoding/json"
	"maps"
	"os"
	"reflect"
	"regexp"
	"slices"
	"strconv"
	"strings"
	"testing"
	"time"

	"dotbook/store"
)

var (
	bulletLine = regexp.MustCompile(`^(\t?)- (?:\[(.)\] )?(.*)$`)
	leadsTo    = regexp.MustCompile(` → \[\[.*\]\]$`)
	datedAs    = regexp.MustCompile(` \((?:due )?\[\[(\d{4}-\d\d-\d\d)\]\](?: \d\d:\d\d)?\)$`)
	startsAt   = regexp.MustCompile(`^\d\d:\d\d `)
)

// seen reads a bullet the way spec/journal.json writes it, and the day it names.
func seen(t *testing.T, s string) (words, day string) {
	m := bulletLine.FindStringSubmatch(s)
	if m == nil {
		t.Fatalf("not a bullet: %q", s)
	}
	text := leadsTo.ReplaceAllString(m[3], "")
	text = strings.TrimSuffix(strings.TrimPrefix(text, "~~"), "~~")
	if d := datedAs.FindStringSubmatch(text); d != nil {
		day = d[1]
	}
	text = startsAt.ReplaceAllString(datedAs.ReplaceAllString(text, ""), "")
	sign := map[string]string{">": "> ", "<": "< ", "x": "x ", "-": "~ "}[m[2]]
	return strings.ReplaceAll(m[1], "\t", "  ") + sign + text, day
}

// sections splits a file at its headings. What comes before the first one is under "".
func sections(file string) map[string][]string {
	out, at := map[string][]string{}, ""
	_, body, _ := strings.Cut(strings.TrimPrefix(file, header), "\n")
	for l := range strings.Lines(body) {
		l = strings.TrimSuffix(l, "\n")
		if h, ok := strings.CutPrefix(l, "## "); ok {
			at = h
		} else if l != "" {
			out[at] = append(out[at], l)
		}
	}
	return out
}

// asSeen gives a page of the vault in the words of the spec, or false for what the vault has no page for.
func asSeen(t *testing.T, out map[string]string, what string) (any, bool) {
	view, arg, _ := strings.Cut(what, " ")
	list := func(lines []string, prefix string) []any {
		l := []any{}
		for _, s := range lines {
			w, _ := seen(t, s)
			l = append(l, prefix+w)
		}
		return l
	}
	switch {
	case view == "day":
		s := sections(out["Daily/"+arg+".md"])
		return append(list(s["Dated"], "@ "), list(s[""], "")...), true
	case view == "month":
		s, got := sections(out["Monthly/"+arg+".md"]), map[string]any{}
		if len(s[""]) > 0 {
			got["list"] = list(s[""], "")
		}
		for _, l := range s["Calendar"] {
			w, day := seen(t, l)
			if !strings.HasPrefix(day, arg+"-") {
				t.Errorf("%q is in the calendar of %s", l, arg)
				continue
			}
			n, _ := strconv.Atoi(day[8:])
			on, _ := got[strconv.Itoa(n)].([]any)
			got[strconv.Itoa(n)] = append(on, w)
		}
		return got, true
	case view == "future":
		got := map[string]any{}
		for title, lines := range sections(out["Future log.md"]) {
			key := "someday"
			if m, err := time.Parse("January 2006", title); err == nil {
				key = m.Format("2006-01")
			}
			got[key] = list(lines, "")
		}
		return got, true
	case strings.HasPrefix(view, "c/"):
		return list(sections(out["Collections/"+strings.TrimPrefix(what, "c/")+".md"])[""], ""), true
	}
	return nil, false
}

// inVault is what the vault can say of what a case wants. A line that moved on has one box, so it doesn't also say
// that the task is done, and the future log doesn't tell apart what lives on another page.
func inVault(want any, future bool) any {
	switch w := want.(type) {
	case []any:
		l := []any{}
		for _, v := range w {
			s := strings.NewReplacer("> x ", "> ", "> ~ ", "> ", "< x ", "< ", "< ~ ", "< ").Replace(v.(string))
			if future {
				s = strings.TrimPrefix(s, "@ ")
			}
			l = append(l, s)
		}
		return l
	case map[string]any:
		m := map[string]any{}
		for k, v := range w {
			m[k] = inVault(v, future)
		}
		return m
	}
	return want
}

func readSpec(t *testing.T, name string, into any) {
	b, err := os.ReadFile("../../spec/" + name)
	if err == nil {
		err = json.Unmarshal(b, into)
	}
	if err != nil {
		t.Fatal(err)
	}
}

// The cases that both apps pass. records.json holds the journal each one ends with.
func TestWhereEntriesShow(t *testing.T) {
	var spec struct {
		Cases []struct {
			Name string
			See  map[string]any
		}
	}
	var left []struct {
		Name, Today string
		Records     []struct {
			ID, Type string
			F        map[string]any
		}
	}
	readSpec(t, "journal.json", &spec)
	readSpec(t, "records.json", &left)
	if len(spec.Cases) != len(left) {
		t.Fatal("spec/records.json is out of date: run npm test -- -u in web")
	}
	checked := 0
	for i, c := range spec.Cases {
		t.Run(c.Name, func(t *testing.T) {
			if left[i].Name != c.Name {
				t.Fatal("spec/records.json is out of date: run npm test -- -u in web")
			}
			var recs []store.Record
			for _, r := range left[i].Records {
				recs = append(recs, rec(r.ID, r.Type, r.F))
			}
			slices.Reverse(recs) // the order they arrive in must not matter
			out := Render(recs, left[i].Today)
			all := strings.Join(slices.Collect(maps.Values(out)), "")
			for _, r := range recs {
				if text := get[string](r, "text"); r.Type == "item" && !truthy(r, "deleted") && !strings.Contains(all, text) {
					t.Errorf("%q is in no file", text)
				}
			}
			for what, want := range c.See {
				got, ok := asSeen(t, out, what)
				if !ok {
					continue
				}
				checked++
				if want := inVault(want, what == "future"); !reflect.DeepEqual(got, want) {
					t.Errorf("%s\n got %v\nwant %v", what, got, want)
				}
			}
		})
	}
	if checked < 150 {
		t.Errorf("only %d pages were compared", checked)
	}
}
