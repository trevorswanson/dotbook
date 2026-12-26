package accounts

import (
	"errors"
	"os"
	"path/filepath"
	"regexp"
	"sync"
	"time"

	"dotbook/store"
)

const idleFor = 10 * time.Minute

var journalRe = regexp.MustCompile(`^[0-9a-f]{16}$`)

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
		st, err := store.Open(j.folder(id))
		if err != nil {
			done()
			return nil, nil, err
		}
		e.store = st
	}
	return e.store, done, nil
}

func (j *Journals) folder(id string) string {
	if id == FirstJournal {
		return j.dir
	}
	return filepath.Join(j.dir, "journals", id)
}

// Size is how much room a journal takes on disk, with its copies.
func (j *Journals) Size(id string) (bytes int64) {
	for _, pattern := range []string{"dotbook.db*", "backups/*.db"} {
		files, _ := filepath.Glob(filepath.Join(j.folder(id), pattern))
		for _, f := range files {
			if info, err := os.Stat(f); err == nil {
				bytes += info.Size()
			}
		}
	}
	return bytes
}

// Remove deletes a journal and its copies for good. Nobody may own it any more, so that nobody opens it again.
func (j *Journals) Remove(id string) error {
	if id != FirstJournal && !journalRe.MatchString(id) {
		return errors.New("not a journal that can be deleted")
	}
	j.mu.Lock()
	e := j.open[id]
	delete(j.open, id)
	j.mu.Unlock()
	if e != nil {
		e.opening.Lock()
		if e.store != nil {
			e.store.Close() // whoever still waits for news gets an error
		}
		e.opening.Unlock()
	}
	if id != FirstJournal {
		return os.RemoveAll(j.folder(id))
	}
	// Its folder has everything else in it too.
	for _, pattern := range []string{"dotbook.db*", "backups/*.db*"} {
		files, _ := filepath.Glob(filepath.Join(j.dir, pattern))
		for _, f := range files {
			if err := os.Remove(f); err != nil {
				return err
			}
		}
	}
	// An empty one stays, so that a server from before accounts refuses it instead of starting a journal.
	_, done, err := j.Use(FirstJournal)
	if err == nil {
		done()
	}
	return err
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
