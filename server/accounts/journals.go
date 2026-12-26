package accounts

import (
	"path/filepath"
	"sync"
	"time"

	"dotbook/store"
)

const idleFor = 10 * time.Minute

// Journals opens each journal when it is needed and closes it when it hasn't been used for a while.
type Journals struct {
	dir  string
	mu   sync.Mutex
	open map[string]*journal
}

type journal struct {
	opening sync.Mutex
	store   *store.Store
	users   int
	last    time.Time
}

func NewJournals(dir string) *Journals { return &Journals{dir: dir, open: map[string]*journal{}} }

// Use returns a journal and a function to call when done with it.
func (j *Journals) Use(id string) (*store.Store, func(), error) {
	j.mu.Lock()
	e := j.open[id]
	if e == nil {
		e = &journal{}
		j.open[id] = e
	}
	e.users++
	j.mu.Unlock()
	done := func() {
		j.mu.Lock()
		e.users--
		e.last = time.Now()
		j.mu.Unlock()
	}

	// Opening can take a while when the database is upgraded, and must not hold up other journals.
	e.opening.Lock()
	defer e.opening.Unlock()
	if e.store == nil {
		dir := j.dir
		if id != FirstJournal {
			dir = filepath.Join(j.dir, "journals", id)
		}
		st, err := store.Open(dir)
		if err != nil {
			done()
			return nil, nil, err
		}
		e.store = st
	}
	return e.store, done, nil
}

// CloseIdle closes the journals that nobody has used for a while.
func (j *Journals) CloseIdle(now time.Time) {
	j.mu.Lock()
	defer j.mu.Unlock()
	for id, e := range j.open {
		if e.users == 0 && now.Sub(e.last) >= idleFor {
			if e.store != nil {
				e.store.Close()
			}
			delete(j.open, id)
		}
	}
}

func (j *Journals) Close() {
	j.mu.Lock()
	defer j.mu.Unlock()
	for id, e := range j.open {
		if e.store != nil {
			e.store.Close()
		}
		delete(j.open, id)
	}
}
