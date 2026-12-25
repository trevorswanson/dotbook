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
	files := Render(recs)
	if err := os.MkdirAll(v.dir, 0o755); err != nil {
		return err
	}
	manifest := map[string]string{}
	raw, err := os.ReadFile(filepath.Join(v.dir, manifestName))
	if err == nil {
		err = json.Unmarshal(raw, &manifest)
	}
	if err != nil && !errors.Is(err, fs.ErrNotExist) {
		return fmt.Errorf("read %s: %w", manifestName, err)
	}
	next := map[string]string{}
	changed := false
	for name, body := range files {
		next[name] = sum([]byte(body))
		if manifest[name] == next[name] {
			continue
		}
		changed = true
		if err := v.setAside(name, manifest[name]); err != nil {
			return err
		}
		path := filepath.Join(v.dir, filepath.FromSlash(name))
		if err := os.MkdirAll(filepath.Dir(path), 0o755); err != nil {
			return err
		}
		tmp := path + ".tmp"
		if err := os.WriteFile(tmp, []byte(body), 0o644); err != nil {
			return err
		}
		if err := os.Rename(tmp, path); err != nil {
			return err
		}
	}
	for name, old := range manifest {
		if _, keep := files[name]; keep {
			continue
		}
		changed = true
		if err := v.setAside(name, old); err != nil {
			return err
		}
		if err := os.Remove(filepath.Join(v.dir, filepath.FromSlash(name))); err != nil && !errors.Is(err, fs.ErrNotExist) {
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
	return os.WriteFile(filepath.Join(v.dir, manifestName), raw, 0o644)
}

// setAside renames a file that isn't as we left it, so nothing written in Obsidian is overwritten.
func (v *Vault) setAside(name, wrote string) error {
	path := filepath.Join(v.dir, filepath.FromSlash(name))
	b, err := os.ReadFile(path)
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
	return os.Rename(path, kept)
}

// ---- rendering ----

type item struct {
	id, kind, text, body, log, date, clock, parent string
	order                                          float64
	by, done, dropped, star, idea                  bool
}

type line struct {
	it     *item
	order  float64
	marker string // "" for the bullet's own page, or the sign it left behind
	to     string
}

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

// Render turns records into Markdown files, keyed by path.
func Render(recs []store.Record) map[string]string {
	items := map[string]*item{}
	pages := map[string][]line{}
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
			items[r.ID] = &item{id: r.ID, kind: get[string](r, "kind"), text: get[string](r, "text"), body: get[string](r, "body"),
				log: get[string](r, "log"), date: get[string](r, "date"), clock: get[string](r, "time"), parent: get[string](r, "parent"),
				order: get[float64](r, "order"), by: truthy(r, "by"), done: truthy(r, "done"), dropped: truthy(r, "dropped"),
				star: truthy(r, "star"), idea: truthy(r, "idea")}
		case "collection":
			collections[r.ID] = r
		case "review":
			reviews = append(reviews, r)
		case "habit":
			habits[r.ID] = get[string](r, "name")
		case "tick":
			if d := get[string](r, "date"); truthy(r, "on") && len(d) == 10 {
				ticks[d[:7]] = append(ticks[d[:7]], get[string](r, "habit")+"|"+d[8:])
			}
		}
	}
	used := map[string]bool{}
	ids := make([]string, 0, len(collections))
	for id := range collections {
		ids = append(ids, id)
	}
	slices.Sort(ids)
	for _, id := range ids {
		t := fileName(get[string](collections[id], "title"))
		for n, base := 2, t; used[strings.ToLower(t)]; n++ {
			t = fmt.Sprintf("%s %d", base, n)
		}
		used[strings.ToLower(t)] = true
		titles[id] = t
		pages["c/"+id] = nil
	}
	for _, it := range items {
		pages[it.log] = append(pages[it.log], line{it: it, order: it.order})
	}
	for _, r := range recs {
		if r.Type != "mark" || truthy(r, "deleted") {
			continue
		}
		it, log := items[get[string](r, "item")], get[string](r, "log")
		if it == nil || it.log == log {
			continue
		}
		to := get[string](r, "to")
		sign := ">"
		if strings.HasPrefix(to, "f/") {
			sign = "<"
		}
		pages[log] = append(pages[log], line{it: it, order: get[float64](r, "order"), marker: sign, to: it.log})
	}

	link := func(log string) string {
		kind, rest, _ := strings.Cut(log, "/")
		switch kind {
		case "d", "m":
			return "[[" + rest + "]]"
		case "f":
			return "[[Future log#" + monthTitle(rest) + "|" + monthTitle(rest) + "]]"
		case "c":
			if t := titles[rest]; t != "" {
				return "[[" + t + "]]"
			}
		}
		return ""
	}
	out := map[string]string{}
	var future []string
	for log, lines := range pages {
		kind, rest, _ := strings.Cut(log, "/")
		body := renderLines(lines, link)
		switch kind {
		case "d":
			if t, err := time.Parse("2006-01-02", rest); err == nil && body != "" {
				out["Daily/"+rest+".md"] = header + "# " + t.Format("Monday, January 2, 2006") + "\n\n" + body
			}
		case "m":
			if _, err := time.Parse("2006-01", rest); err == nil && body != "" {
				out["Monthly/"+rest+".md"] = header + "# " + monthTitle(rest) + "\n\n" + body
			}
		case "f":
			if body != "" {
				future = append(future, rest)
			}
		case "c":
			if t := titles[rest]; t != "" {
				out["Collections/"+t+".md"] = header + "# " + get[string](collections[rest], "title") + "\n\n" + body
			}
		}
	}
	if len(future) > 0 {
		slices.Sort(future) // months are digits, so "someday" sorts last
		b := header + "# Future log\n"
		for _, m := range future {
			b += "\n## " + monthTitle(m) + "\n\n" + renderLines(pages["f/"+m], link)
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

func renderLines(lines []line, link func(string) string) string {
	slices.SortFunc(lines, func(a, b line) int {
		return cmp.Or(cmp.Compare(a.order, b.order), cmp.Compare(a.it.id, b.it.id))
	})
	here := map[string]bool{}
	for _, l := range lines {
		here[l.it.id] = true
	}
	children := map[string][]line{}
	var top []line
	for _, l := range lines {
		if p := l.it.parent; p != "" && p != l.it.id && here[p] {
			children[p] = append(children[p], l)
		} else {
			top = append(top, l)
		}
	}
	var b strings.Builder
	write := func(l line, indent string) {
		b.WriteString(indent + bullet(l, link) + "\n")
		for _, s := range strings.Split(strings.TrimSpace(l.it.body), "\n") {
			if s != "" && l.marker == "" {
				b.WriteString(indent + "  " + s + "\n")
			}
		}
	}
	for _, l := range top {
		write(l, "")
		for _, c := range children[l.it.id] {
			write(c, "\t")
		}
	}
	return b.String()
}

func bullet(l line, link func(string) string) string {
	it := l.it
	text := strings.Join(strings.Fields(it.text), " ")
	if it.star {
		text = "**" + text + "**"
	}
	if it.idea {
		text = "💡 " + text
	}
	if it.date != "" && it.log == "d/"+it.date && !it.by && l.marker == "" { // the page already says which day
		if it.clock != "" {
			text = it.clock + " " + text
		}
	} else if it.date != "" {
		when := "[[" + it.date + "]]"
		if it.clock != "" {
			when += " " + it.clock
		}
		if it.by {
			when = "due " + when
		}
		text += " (" + when + ")"
	}
	if l.marker != "" {
		if to := link(l.to); to != "" {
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
