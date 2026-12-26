package vault

import (
	"cmp"
	"slices"
	"strings"
	"time"
)

// Where each entry shows. The same rules as in web/src/core/journal.ts, held to spec/journal.json by the tests.

type item struct {
	id, kind, text, body, log, date, clock, parent string
	order                                          float64
	by, done, dropped, star, idea                  bool
}

type line struct {
	it       *item
	order    float64
	marker   string // "" for the bullet itself, or the sign it left behind
	children []line
}

type book struct {
	today string
	items []*item
	pages map[string][]line // what was written on each page, and the marks for what left it
}

type section struct {
	month string // or "someday"
	lines []line
	also  []*item
}

func isDay(s string) bool   { _, err := time.Parse(time.DateOnly, s); return err == nil }
func isMonth(s string) bool { _, err := time.Parse("2006-01", s); return err == nil }

func byOrder(a, b *item) int {
	return cmp.Or(cmp.Compare(a.order, b.order), cmp.Compare(a.id, b.id))
}
func byDate(a, b *item) int {
	return cmp.Or(cmp.Compare(a.date+a.clock, b.date+b.clock), byOrder(a, b))
}

func (i *item) open() bool { return i.kind == "task" && !i.done && !i.dropped }

// calendarDay is the day a month shows an entry on: its date, or the daily page of an event.
func (i *item) calendarDay() string {
	if day, ok := strings.CutPrefix(i.log, "d/"); ok && i.date == "" && i.kind == "event" {
		return day
	}
	return i.date
}

// page is what stands on a page itself, nested one level deep.
func (j *book) page(log string) []line {
	lines := slices.Clone(j.pages[log])
	slices.SortFunc(lines, func(a, b line) int {
		return cmp.Or(cmp.Compare(a.order, b.order), cmp.Compare(a.it.id, b.it.id))
	})
	here := map[string]*item{}
	for _, l := range lines {
		here[l.it.id] = l.it
	}
	children := map[string][]line{}
	var top []line
	for _, l := range lines {
		// A bullet whose parent is on another page, or is itself nested, stands on its own.
		if p := here[l.it.parent]; p != nil && p != l.it && here[p.parent] == nil {
			children[p.id] = append(children[p.id], l)
		} else {
			top = append(top, l)
		}
	}
	for n := range top {
		top[n].children = children[top[n].it.id]
	}
	return top
}

func flat(lines []line) []line {
	var out []line
	for _, l := range lines {
		out = append(append(out, l), l.children...)
	}
	return out
}

// keep leaves out the lines that fail the test, and moves up what was nested under them.
func keep(lines []line, ok func(line) bool) []line {
	var out []line
	for _, l := range lines {
		kept := ok(l)
		var children []line
		for _, c := range l.children {
			if ok(c) {
				children = append(children, c)
			}
		}
		if kept {
			l.children = children
			out = append(out, l)
		} else {
			out = append(out, children...)
		}
	}
	return out
}

func liveOnly(lines []line) []line {
	return keep(lines, func(l line) bool { return l.marker == "" })
}

// once shows every bullet once: none that the page shows elsewhere, and no mark next to the bullet itself.
func once(lines []line, elsewhere map[string]bool) []line {
	live, seen := map[string]bool{}, map[string]bool{}
	for _, l := range flat(lines) {
		live[l.it.id] = live[l.it.id] || l.marker == ""
	}
	return keep(lines, func(l line) bool {
		id := l.it.id
		if elsewhere[id] || seen[id] || l.marker != "" && live[id] {
			return false
		}
		seen[id] = true
		return true
	})
}

func ids(items []*item) map[string]bool {
	out := map[string]bool{}
	for _, i := range items {
		out[i.id] = true
	}
	return out
}

// day is what was written on a day, and what is dated that day but lives on another page. Today adds what is overdue.
func (j *book) day(day string) (lines []line, also []*item) {
	log := "d/" + day
	for _, i := range j.items {
		overdue := day == j.today && i.date < day && i.open() && !strings.HasPrefix(i.log, "d/")
		if i.date != "" && !i.dropped && i.log != log && (i.date == day || overdue) {
			also = append(also, i)
		}
	}
	slices.SortFunc(also, byDate)
	return once(j.page(log), ids(also)), also
}

// month is every dated entry in the order of its days, and the rest in a list. Nothing is in both.
func (j *book) month(month string) (list []line, calendar []*item) {
	for _, i := range j.items {
		if strings.HasPrefix(i.calendarDay(), month+"-") && !i.dropped {
			calendar = append(calendar, i)
		}
	}
	slices.SortFunc(calendar, func(a, b *item) int {
		return cmp.Or(cmp.Compare(a.calendarDay(), b.calendarDay()), cmp.Compare(a.clock, b.clock), byOrder(a, b))
	})
	return once(append(j.page("m/"+month), liveOnly(j.page("f/"+month))...), ids(calendar)), calendar
}

// ahead is the section of the future log that an entry shows in, or "" for none.
func (j *book) ahead(i *item) string {
	now := j.today[:7]
	if i.date != "" && i.date[:7] > now {
		return i.date[:7]
	}
	kind, rest, _ := strings.Cut(i.log, "/")
	if i.log == "f/someday" {
		return rest
	}
	if month := rest[:min(7, len(rest))]; kind != "c" && isMonth(month) && month > now {
		return month
	}
	return ""
}

// future is the months ahead that have something in them, then someday. also is what is dated in that month but lives
// elsewhere, like a deadline.
func (j *book) future() []section {
	in, all, months := map[string][]*item{}, map[string]bool{}, map[string]bool{}
	for _, i := range j.items {
		if m := j.ahead(i); m != "" && !i.dropped {
			in[m] = append(in[m], i)
			all[i.id], months[m] = true, true
		}
	}
	for log := range j.pages {
		kind, m, _ := strings.Cut(log, "/")
		if log == "f/someday" || (kind == "f" || kind == "m") && isMonth(m) && m > j.today[:7] {
			months[m] = true
		}
	}
	var out []section
	for m := range months {
		own := append(j.page("f/"+m), liveOnly(j.page("m/"+m))...)
		live, elsewhere := map[string]bool{}, map[string]bool{}
		for _, l := range flat(own) {
			live[l.it.id] = live[l.it.id] || l.marker == ""
		}
		for _, l := range flat(own) {
			id := l.it.id
			// A mark is only for what has left the future log.
			if l.marker != "" && all[id] && !live[id] || l.marker == "" && !l.it.dropped && j.ahead(l.it) != m {
				elsewhere[id] = true
			}
		}
		s := section{month: m, lines: once(own, elsewhere)}
		for _, i := range in[m] {
			if !live[i.id] {
				s.also = append(s.also, i)
			}
		}
		slices.SortFunc(s.also, byDate)
		if len(s.lines)+len(s.also) > 0 {
			out = append(out, s)
		}
	}
	slices.SortFunc(out, func(a, b section) int { return cmp.Compare(a.month, b.month) }) // digits, so "someday" is last
	return out
}

// has lists the days and months that something shows on.
func (j *book) has() (days, months map[string]bool) {
	days, months = map[string]bool{j.today: true}, map[string]bool{}
	for log := range j.pages {
		kind, rest, _ := strings.Cut(log, "/")
		if kind == "d" && isDay(rest) {
			days[rest] = true
		} else if (kind == "m" || kind == "f") && isMonth(rest) {
			months[rest] = true
		}
	}
	for _, i := range j.items {
		if i.date != "" {
			days[i.date] = true
		}
		if day := i.calendarDay(); isDay(day) {
			months[day[:7]] = true
		}
	}
	return days, months
}
