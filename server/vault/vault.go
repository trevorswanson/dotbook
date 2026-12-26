// Package vault writes the journal as Markdown files that Obsidian can open. It never reads them back.
package vault

import (
	"cmp"
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io/fs"
	"log/slog"
	"maps"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"time"

	"dotbook/store"
)

const manifestName = ".dotbook-files.json"

type Vault struct {
	dir   string
	load  func() ([]store.Record, error)
	dirty chan struct{}
	delay time.Duration
}

func New(dir string, load func() ([]store.Record, error)) *Vault {
	return &Vault{dir: dir, load: load, dirty: make(chan struct{}, 1), delay: 3 * time.Second}
}

func (v *Vault) Changed() {
	select {
	case v.dirty <- struct{}{}:
	default:
	}
}

func (v *Vault) Run(ctx context.Context) {
	for {
		select {
		case <-ctx.Done():
			return
		case <-v.dirty:
		case <-time.After(untilTomorrow(time.Now())): // what is overdue or in the future log depends on the day
		}
		// A burst of logging becomes one write.
		select {
		case <-ctx.Done():
		case <-time.After(v.delay):
		}
		select {
		case <-v.dirty:
		default:
		}
		if err := v.Write(); err != nil {
			slog.Error("could not write the Markdown vault", "error", err)
		}
	}
}

func untilTomorrow(now time.Time) time.Duration {
	y, m, d := now.Date()
	return time.Date(y, m, d+1, 0, 0, 1, 0, now.Location()).Sub(now)
}

func sum(b []byte) string {
	h := sha256.Sum256(b)
	return hex.EncodeToString(h[:])
}

// Write brings the folder up to date. It only touches files listed in its manifest, and sets aside
// any of them that someone else changed.
func (v *Vault) Write() error {
	recs, err := v.load()
	if err != nil {
		return err
	}
	files := Render(recs, time.Now().Format(time.DateOnly))
	if err := os.MkdirAll(v.dir, 0o755); err != nil {
		return err
	}
	// Every path below goes through root, which refuses to leave the folder.
	root, err := os.OpenRoot(v.dir)
	if err != nil {
		return err
	}
	defer root.Close()
	manifest := map[string]string{}
	raw, err := root.ReadFile(manifestName)
	if err == nil {
		err = json.Unmarshal(raw, &manifest)
	}
	if err != nil && !errors.Is(err, fs.ErrNotExist) {
		return fmt.Errorf("read %s: %w", manifestName, err)
	}
	// Other programs write to this folder too, so the list may name files that were never ours.
	maps.DeleteFunc(manifest, func(name, _ string) bool { return !filepath.IsLocal(filepath.FromSlash(name)) })
	next := map[string]string{}
	changed := false
	for name, body := range files {
		next[name] = sum([]byte(body))
		if manifest[name] == next[name] {
			continue
		}
		changed = true
		if err := setAside(root, name, manifest[name]); err != nil {
			return err
		}
		path := filepath.FromSlash(name)
		if err := root.MkdirAll(filepath.Dir(path), 0o755); err != nil {
			return err
		}
		tmp := path + ".tmp"
		if err := root.WriteFile(tmp, []byte(body), 0o644); err != nil {
			return err
		}
		if err := root.Rename(tmp, path); err != nil {
			return err
		}
	}
	for name, old := range manifest {
		if _, keep := files[name]; keep {
			continue
		}
		changed = true
		if err := setAside(root, name, old); err != nil {
			return err
		}
		if err := root.Remove(filepath.FromSlash(name)); err != nil && !errors.Is(err, fs.ErrNotExist) {
			return err
		}
	}
	if !changed {
		return nil
	}
	raw, err = json.MarshalIndent(next, "", " ")
	if err != nil {
		return err
	}
	return root.WriteFile(manifestName, raw, 0o644)
}

// setAside renames a file that isn't as we left it, so nothing written in Obsidian is overwritten.
func setAside(root *os.Root, name, wrote string) error {
	path := filepath.FromSlash(name)
	b, err := root.ReadFile(path)
	if errors.Is(err, fs.ErrNotExist) {
		return nil
	}
	if err != nil {
		return err
	}
	if sum(b) == wrote {
		return nil
	}
	kept := strings.TrimSuffix(path, ".md") + " (your edit " + time.Now().Format("2006-01-02 150405") + ").md"
	slog.Warn("kept a vault file that was changed outside the journal", "file", filepath.Base(kept))
	return root.Rename(path, kept)
}

// ---- rendering ----

func get[T any](r store.Record, name string) T {
	var v T
	if f, ok := r.Fields[name]; ok {
		json.Unmarshal(f.V, &v)
	}
	return v
}

func truthy(r store.Record, name string) bool {
	f, ok := r.Fields[name]
	s := string(f.V)
	return ok && s != "null" && s != "false" && s != "0" && s != `""`
}

const header = "---\nsource: dotbook\n---\n\n"

// Render turns records into Markdown files, keyed by path. today is the day it is, as 2026-12-25.
func Render(recs []store.Record, today string) map[string]string {
	items := map[string]*item{}
	j := &book{today: today, pages: map[string][]line{}}
	titles := map[string]string{}
	collections := map[string]store.Record{}
	var reviews []store.Record
	habits := map[string]string{}
	ticks := map[string][]string{} // month -> "habit|day"
	for _, r := range recs {
		if truthy(r, "deleted") {
			continue
		}
		switch r.Type {
		case "item":
			it := &item{id: r.ID, kind: get[string](r, "kind"), text: get[string](r, "text"), body: get[string](r, "body"),
				log: get[string](r, "log"), date: get[string](r, "date"), clock: get[string](r, "time"), parent: get[string](r, "parent"),
				order: get[float64](r, "order"), by: truthy(r, "by"), done: truthy(r, "done"), dropped: truthy(r, "dropped"),
				star: truthy(r, "star"), idea: truthy(r, "idea")}
			if it.kind == "" {
				it.kind = "task"
			}
			if !isDay(it.date) {
				it.date = ""
			}
			items[r.ID] = it
			j.items = append(j.items, it)
			j.pages[it.log] = append(j.pages[it.log], line{it: it, order: it.order})
		case "collection":
			collections[r.ID] = r
		case "review":
			reviews = append(reviews, r)
		case "habit":
			habits[r.ID] = get[string](r, "name")
		case "tick":
			if d := get[string](r, "date"); truthy(r, "on") && isDay(d) {
				ticks[d[:7]] = append(ticks[d[:7]], get[string](r, "habit")+"|"+d[8:])
			}
		}
	}
	used := map[string]bool{}
	for _, id := range slices.Sorted(maps.Keys(collections)) {
		t := fileName(get[string](collections[id], "title"))
		for n, base := 2, t; used[strings.ToLower(t)]; n++ {
			t = fmt.Sprintf("%s %d", base, n)
		}
		used[strings.ToLower(t)] = true
		titles[id] = t
	}
	for _, r := range recs {
		if r.Type != "mark" || truthy(r, "deleted") {
			continue
		}
		it, log := items[get[string](r, "item")], get[string](r, "log")
		if it == nil || it.log == log {
			continue
		}
		sign := ">"
		if strings.HasPrefix(get[string](r, "to"), "f/") {
			sign = "<"
		}
		j.pages[log] = append(j.pages[log], line{it: it, order: get[float64](r, "order"), marker: sign})
	}

	link := func(it *item) string {
		kind, rest, _ := strings.Cut(it.log, "/")
		switch kind {
		case "d", "m":
			return "[[" + rest + "]]"
		case "f":
			if m := j.ahead(it); m != "" {
				return "[[Future log#" + monthTitle(m) + "|" + monthTitle(m) + "]]"
			}
			return "[[" + rest + "]]" // its month has come
		case "c":
			if t := titles[rest]; t != "" {
				return "[[" + t + "]]"
			}
		}
		return ""
	}
	out := map[string]string{}
	days, months := j.has()
	for day := range days {
		lines, also := j.day(day)
		if len(lines)+len(also) == 0 {
			continue
		}
		t, _ := time.Parse(time.DateOnly, day)
		b := header + "# " + t.Format("Monday, January 2, 2006") + "\n"
		if len(lines) > 0 {
			b += "\n" + renderLines(lines, day, link)
		}
		if len(also) > 0 {
			b += "\n## Dated\n\n" + renderLines(loose(also), day, link)
		}
		out["Daily/"+day+".md"] = b
	}
	for month := range months {
		list, calendar := j.month(month)
		if len(list)+len(calendar) == 0 {
			continue
		}
		b := header + "# " + monthTitle(month) + "\n"
		if len(list) > 0 {
			b += "\n" + renderLines(list, "", link)
		}
		if len(calendar) > 0 {
			b += "\n## Calendar\n\n"
			for _, it := range calendar { // one line each: the daily page has the details
				b += bullet(line{it: it}, "", link) + "\n"
			}
		}
		out["Monthly/"+month+".md"] = b
	}
	for id, t := range titles {
		out["Collections/"+t+".md"] = header + "# " + get[string](collections[id], "title") + "\n\n" + renderLines(j.page("c/"+id), "", link)
	}
	if future := j.future(); len(future) > 0 {
		b := header + "# Future log\n"
		for _, s := range future {
			b += "\n## " + monthTitle(s.month) + "\n\n" + renderLines(append(s.lines, loose(s.also)...), "", link)
		}
		out["Future log.md"] = b
	}
	for month, list := range ticks {
		if b := renderHabits(list, habits); b != "" {
			name := "Monthly/" + month + ".md"
			if out[name] == "" {
				out[name] = header + "# " + monthTitle(month) + "\n"
			}
			out[name] += "\n## Habits\n\n" + b
		}
	}
	for _, r := range reviews {
		if name, b := renderReview(r); b != "" {
			out["Reviews/"+name+".md"] = b
		}
	}
	return out
}

func monthTitle(m string) string {
	if t, err := time.Parse("2006-01", m); err == nil {
		return t.Format("January 2006")
	}
	return "Someday"
}

// loose is for entries outside their own page, where they stand without what is nested under them.
func loose(items []*item) []line {
	var out []line
	for _, it := range items {
		out = append(out, line{it: it, order: it.order})
	}
	return out
}

// renderLines writes the bullets of a page. day is set on a daily page, which already says which day it is.
func renderLines(lines []line, day string, link func(*item) string) string {
	var b strings.Builder
	write := func(l line, indent string) {
		b.WriteString(indent + bullet(l, day, link) + "\n")
		for _, s := range strings.Split(strings.TrimSpace(l.it.body), "\n") {
			if s != "" && l.marker == "" {
				b.WriteString(indent + "  " + s + "\n")
			}
		}
	}
	for _, l := range lines {
		write(l, "")
		for _, c := range l.children {
			write(c, "\t")
		}
	}
	return b.String()
}

func bullet(l line, day string, link func(*item) string) string {
	it := l.it
	text := strings.Join(strings.Fields(it.text), " ")
	if it.star {
		text = "**" + text + "**"
	}
	if it.idea {
		text = "💡 " + text
	}
	date := it.date
	if day == "" { // off a daily page, an undated event says which one it is on
		date = it.calendarDay()
	}
	if date != "" && date == day && !it.by && l.marker == "" {
		if it.clock != "" {
			text = it.clock + " " + text
		}
	} else if date != "" {
		when := "[[" + date + "]]"
		if it.clock != "" {
			when += " " + it.clock
		}
		if it.by {
			when = "due " + when
		}
		text += " (" + when + ")"
	}
	if l.marker != "" {
		if to := link(it); to != "" {
			text += " → " + to
		}
		return "- [" + l.marker + "] " + text
	}
	if it.dropped {
		return "- [-] ~~" + text + "~~"
	}
	switch it.kind {
	case "note":
		return "- " + text
	case "event":
		return "- [o] " + text
	}
	if it.done {
		return "- [x] " + text
	}
	return "- [ ] " + text
}

func renderHabits(list []string, names map[string]string) string {
	days := map[string][]string{}
	for _, t := range list {
		id, day, _ := strings.Cut(t, "|")
		if names[id] != "" {
			days[id] = append(days[id], strings.TrimPrefix(day, "0"))
		}
	}
	var rows []string
	for id, d := range days {
		slices.SortFunc(d, func(a, b string) int { return cmp.Or(cmp.Compare(len(a), len(b)), cmp.Compare(a, b)) })
		rows = append(rows, fmt.Sprintf("- %s: %d days (%s)\n", names[id], len(d), strings.Join(d, ", ")))
	}
	slices.Sort(rows)
	return strings.Join(rows, "")
}

var prompts = map[string][4]string{
	"w": {"What went well?", "What got in the way?", "What matters most next week?", "Anything else"},
	"m": {"What am I glad I did?", "What do I want to stop carrying?", "What matters most next month?", "Anything else"},
}

func renderReview(r store.Record) (string, string) {
	kind, period, _ := strings.Cut(r.ID, ":")
	qs, ok := prompts[kind]
	if !ok || fileName(period) != period {
		return "", ""
	}
	var b strings.Builder
	for i, q := range qs {
		if a := strings.TrimSpace(get[string](r, fmt.Sprintf("a%d", i+1))); a != "" {
			b.WriteString("\n## " + q + "\n\n" + a + "\n")
		}
	}
	if b.Len() == 0 {
		return "", ""
	}
	title, name := "Review of the week of "+period, "Week of "+period
	if kind == "m" {
		title, name = "Review of "+monthTitle(period), "Month of "+period
	}
	return name, header + "# " + title + "\n" + b.String()
}

func fileName(s string) string {
	s = strings.Map(func(r rune) rune {
		if r < 32 || strings.ContainsRune(`/\:*?"<>|#^[]`, r) {
			return ' '
		}
		return r
	}, s)
	s = strings.Trim(strings.Join(strings.Fields(s), " "), ". ")
	if r := []rune(s); len(r) > 80 {
		s = strings.TrimSpace(string(r[:80]))
	}
	if s == "" {
		return "Untitled"
	}
	return s
}
