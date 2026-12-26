// Package store keeps the journal in SQLite and merges what devices send.
package store

import (
	"context"
	"crypto/rand"
	"database/sql"
	"encoding/hex"
	"encoding/json"
	"errors"
	"regexp"
	"sync"
	"time"

	"dotbook/db"
)

// Each entry runs once, in order, in its own transaction. Never edit one that has shipped: add another.
var migrations = []string{
	`CREATE TABLE records (id TEXT PRIMARY KEY, type TEXT NOT NULL, fields TEXT NOT NULL, seq INTEGER NOT NULL);
	 CREATE INDEX records_seq ON records(seq);
	 CREATE TABLE meta (k TEXT PRIMARY KEY, v TEXT NOT NULL);
	 CREATE TABLE devices (id TEXT PRIMARY KEY, name TEXT NOT NULL, token TEXT NOT NULL UNIQUE,
	   created INTEGER NOT NULL, seen INTEGER NOT NULL);`,
	// Sign-ins moved to the accounts package. Their old list waits here until the server has copied it.
	`ALTER TABLE devices RENAME TO old_devices;`,
}

const (
	maxAhead = 5 * time.Minute
	pageSize = 1000
	MaxPush  = 1000
)

var (
	ErrClock = errors.New("a change is stamped in the future")
	// ErrNotSealed is for a device that expects an encrypted journal and meets one that isn't.
	ErrNotSealed = errors.New("the journal is not encrypted")
	// ErrMoved is for a journal that has just been replaced by an encrypted copy, or the other way round.
	ErrMoved = errors.New("the journal has moved")
	idRe     = regexp.MustCompile(`^[A-Za-z0-9:_-]{1,80}$`)
	sealedRe = regexp.MustCompile(`^"1[A-Za-z0-9_-]{40,}"$`)
	nameRe   = regexp.MustCompile(`^[A-Za-z][A-Za-z0-9_]{0,31}$`)
)

type BadChange struct{ Reason string }

func (e BadChange) Error() string { return e.Reason }

type Store struct {
	db     *db.DB
	clock  clock
	now    func() time.Time
	mu     sync.Mutex
	epoch  string
	sealed bool
	moved  bool
	closed bool
	seq    int64
	change chan struct{}
}

func Open(dir string) (*Store, error) {
	conn, err := db.Open(db.File{Dir: dir, Name: "dotbook.db", Backups: "backups", Migrations: migrations, Clean: newEpoch}, time.Now())
	if err != nil {
		return nil, err
	}
	s := &Store{db: conn, now: time.Now, change: make(chan struct{})}
	if err := s.load(); err != nil {
		conn.Close()
		return nil, err
	}
	return s, nil
}

// A copy gets an epoch of its own, which makes devices send everything again if it is ever restored.
func newEpoch(c *sql.DB) error {
	_, err := c.Exec(`UPDATE meta SET v=? WHERE k='epoch'`, randomID(12))
	return err
}

func (s *Store) load() error {
	if err := s.db.QueryRow(`SELECT v FROM meta WHERE k='epoch'`).Scan(&s.epoch); errors.Is(err, sql.ErrNoRows) {
		s.epoch = randomID(12)
		_, err = s.db.Exec(`INSERT INTO meta VALUES('epoch',?)`, s.epoch)
		if err != nil {
			return err
		}
	} else if err != nil {
		return err
	}
	if err := s.db.QueryRow(`SELECT EXISTS(SELECT 1 FROM meta WHERE k='sealed')`).Scan(&s.sealed); err != nil {
		return err
	}
	if err := s.db.QueryRow(`SELECT COALESCE(MAX(seq),0) FROM records`).Scan(&s.seq); err != nil {
		return err
	}
	return nil
}

// Seal makes an empty journal one that only takes encrypted values. The key stays on the devices.
func (s *Store) Seal() error {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.sealed {
		return nil
	}
	if s.seq > 0 {
		return ErrNotSealed
	}
	if _, err := s.db.Exec(`INSERT INTO meta VALUES('sealed','1')`); err != nil {
		return err
	}
	s.sealed = true
	return nil
}

// Freeze refuses every change from now on, if the journal is still as the caller knows it.
func (s *Store) Freeze(epoch string, cursor int64) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.moved || epoch != s.epoch || cursor != s.seq {
		return false
	}
	s.moved = true
	return true
}

// Thaw takes that back.
func (s *Store) Thaw() {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.moved = false
}

// Close sends whoever waits for news away. Asking again tells them what happened to the journal.
func (s *Store) Close() error {
	s.mu.Lock()
	if !s.closed {
		s.closed = true
		close(s.change)
	}
	s.mu.Unlock()
	return s.db.Close()
}

func randomID(n int) string {
	b := make([]byte, n)
	rand.Read(b)
	return hex.EncodeToString(b)
}

type State struct {
	Epoch  string
	Cursor int64
	Sealed bool // the values and names in it are encrypted
}

func (s *Store) State() State {
	s.mu.Lock()
	defer s.mu.Unlock()
	return State{s.epoch, s.seq, s.sealed}
}

// Wait returns once the journal is past cursor, or when ctx ends.
func (s *Store) Wait(ctx context.Context, cursor int64) int64 {
	for {
		s.mu.Lock()
		seq, ch, closed := s.seq, s.change, s.closed
		s.mu.Unlock()
		if seq != cursor || closed {
			return seq
		}
		select {
		case <-ch:
		case <-ctx.Done():
			return seq
		}
	}
}

// SealedType is the type of every encrypted record. What it really is, only the devices can read.
const SealedType = "x"

const maxValue = 256 << 10

func check(ch Change, limit int64, sealed, filling bool) error {
	if !idRe.MatchString(ch.ID) || !nameRe.MatchString(ch.Type) {
		return BadChange{"bad record id or type"}
	}
	if ch.Type == "conflict" && (sealed || !filling) {
		for f := range ch.Fields {
			if f != "resolved" {
				return BadChange{"only the server writes conflicts"}
			}
		}
	}
	longest := maxValue
	if sealed {
		longest = maxValue*4/3 + 1<<10
		if ch.Type != SealedType && ch.Type != "conflict" {
			return BadChange{"a record that is not encrypted"}
		}
	}
	for name, f := range ch.Fields {
		if !nameRe.MatchString(name) || !ValidStamp(f.TS) || !json.Valid(f.V) {
			return BadChange{"bad field " + name + " in " + ch.ID}
		}
		if sealed && !sealedRe.Match(f.V) && !(ch.Type == "conflict" && (string(f.V) == "true" || string(f.V) == "false")) {
			return BadChange{"a value that is not encrypted"}
		}
		if len(f.V) > longest {
			return BadChange{"field too long: " + name}
		}
		if StampMillis(f.TS) > limit {
			return ErrClock
		}
	}
	return nil
}

// Push merges a device's changes in one transaction. It either keeps all of them or none.
func (s *Store) Push(changes []Change) error { return s.push(changes, false) }

// Fill is Push for a new journal that takes the place of another. It gets the other's conflicts too.
func (s *Store) Fill(changes []Change) error { return s.push(changes, true) }

func (s *Store) push(changes []Change, filling bool) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	limit := s.now().Add(maxAhead).UnixMilli()
	for _, ch := range changes {
		if err := check(ch, limit, s.sealed, filling); err != nil {
			return err
		}
	}
	return s.write(changes)
}

func (s *Store) write(changes []Change) error {
	if s.moved || s.closed {
		return ErrMoved
	}
	tx, err := s.db.Begin()
	if err != nil {
		return err
	}
	defer tx.Rollback()
	seq := s.seq
	for _, ch := range changes {
		lost, err := apply(tx, ch, &seq, s.sealed)
		if err != nil {
			return err
		}
		for _, l := range lost {
			stamp := s.clock.next(s.now())
			f := map[string]FieldChange{}
			id := conflictID(l)
			about := map[string]any{"item": l.Item, "field": l.Field, "value": l.V, "at": StampMillis(l.TS), "resolved": false}
			if s.sealed {
				about["ts"] = l.TS // it takes the whole stamp to open the value
				id = "c" + id[1:]  // so that devices can tell it from a conflict they brought along, which is encrypted
			}
			for k, v := range about {
				raw, _ := json.Marshal(v)
				f[k] = FieldChange{V: raw, TS: stamp, Base: "*"}
			}
			if _, err := apply(tx, Change{ID: id, Type: "conflict", Fields: f}, &seq, s.sealed); err != nil {
				return err
			}
		}
	}
	if seq == s.seq {
		return tx.Commit()
	}
	if err := tx.Commit(); err != nil {
		return err
	}
	s.seq = seq
	close(s.change)
	s.change = make(chan struct{})
	return nil
}

func apply(tx *sql.Tx, ch Change, seq *int64, sealed bool) ([]Lost, error) {
	rec := Record{ID: ch.ID, Type: ch.Type}
	var fields string
	err := tx.QueryRow(`SELECT type, fields FROM records WHERE id=?`, ch.ID).Scan(&rec.Type, &fields)
	if err != nil && !errors.Is(err, sql.ErrNoRows) {
		return nil, err
	}
	if err == nil {
		if rec.Type != ch.Type {
			return nil, BadChange{"record " + ch.ID + " is a " + rec.Type}
		}
		if err := json.Unmarshal([]byte(fields), &rec.Fields); err != nil {
			return nil, err
		}
	}
	changed, lost := Merge(&rec, ch, sealed)
	raw, err := json.Marshal(rec.Fields)
	if err != nil {
		return nil, err
	}
	if !changed {
		if fields != string(raw) { // only the list of seen stamps changed
			_, err = tx.Exec(`UPDATE records SET fields=? WHERE id=?`, string(raw), rec.ID)
		}
		return lost, err
	}
	*seq++
	_, err = tx.Exec(`INSERT INTO records VALUES(?,?,?,?)
		ON CONFLICT(id) DO UPDATE SET fields=excluded.fields, seq=excluded.seq`, rec.ID, rec.Type, string(raw), *seq)
	return lost, err
}

// Since returns records changed after cursor, oldest change first.
func (s *Store) Since(cursor int64) (recs []Record, next int64, more bool, err error) {
	rows, err := s.db.Query(`SELECT id, type, fields, seq FROM records WHERE seq>? ORDER BY seq LIMIT ?`, cursor, pageSize+1)
	if err != nil {
		return nil, 0, false, err
	}
	defer rows.Close()
	next = cursor
	for rows.Next() {
		var r Record
		var f string
		if err := rows.Scan(&r.ID, &r.Type, &f, &r.Seq); err != nil {
			return nil, 0, false, err
		}
		if len(recs) == pageSize {
			return recs, next, true, nil
		}
		if err := json.Unmarshal([]byte(f), &r.Fields); err != nil {
			return nil, 0, false, err
		}
		recs = append(recs, r)
		next = r.Seq
	}
	return recs, next, false, rows.Err()
}

func (s *Store) All() ([]Record, error) {
	var all []Record
	for cursor := int64(0); ; {
		recs, next, more, err := s.Since(cursor)
		if err != nil {
			return nil, err
		}
		all = append(all, recs...)
		if cursor = next; !more {
			return all, nil
		}
	}
}

// Size is how much room the journal takes, without its copies.
func (s *Store) Size() (bytes int64, err error) {
	err = s.db.QueryRow(`SELECT (page_count-freelist_count)*page_size FROM pragma_page_count, pragma_freelist_count, pragma_page_size`).Scan(&bytes)
	return bytes, err
}

// words are the fields that hold what a person wrote. They are erased some time after a record was deleted.
var words = map[string][]string{
	"item": {"text", "body"}, "collection": {"title"}, "habit": {"name"}, "conflict": {"value"},
}

// Erase empties the words of what was deleted before a time, and of conflicts that were settled before it. Until then
// the words are only hidden, so that a deletion can be undone. Devices hear about it as about any other edit.
func (s *Store) Erase(before time.Time) (erased int, err error) {
	all, err := s.All()
	if err != nil {
		return 0, err
	}
	limit := before.UnixMilli()
	since := func(r Record, field string) bool { // whether the field has been set for that long
		f, ok := r.Fields[field]
		return ok && string(f.V) == "true" && StampMillis(f.TS) < limit
	}
	gone := map[string]bool{}
	for _, r := range all {
		gone[r.ID] = since(r, "deleted")
	}
	var changes []Change
	for _, r := range all {
		if !gone[r.ID] && !(r.Type == "conflict" && (since(r, "resolved") || gone[str(r.Fields["item"].V)])) {
			continue
		}
		ch := Change{ID: r.ID, Type: r.Type, Fields: map[string]FieldChange{}}
		for _, name := range words[r.Type] {
			// Words from a device that was offline may be newer than the deletion.
			if f, ok := r.Fields[name]; ok && str(f.V) != "" && StampMillis(f.TS) < limit {
				ch.Fields[name] = FieldChange{V: json.RawMessage(`""`), TS: s.clock.next(s.now()), Base: "*"}
			}
		}
		if len(ch.Fields) > 0 {
			changes = append(changes, ch)
		}
	}
	if len(changes) == 0 {
		return 0, nil
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	return len(changes), s.write(changes)
}

// Backup writes today's copy, once a day, and keeps the last two weeks.
func (s *Store) Backup() (string, error) { return s.db.Backup(s.now()) }

// OldDevice is a sign-in from before there were accounts.
type OldDevice struct {
	ID, Name, Token string
	Created, Seen   int64
}

func (s *Store) OldDevices() (list []OldDevice, err error) {
	rows, err := s.db.Query(`SELECT id,name,token,created,seen FROM old_devices`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	for rows.Next() {
		var d OldDevice
		if err := rows.Scan(&d.ID, &d.Name, &d.Token, &d.Created, &d.Seen); err != nil {
			return nil, err
		}
		list = append(list, d)
	}
	return list, rows.Err()
}

// ForgetOldDevices empties the old list, so that it can't bring back a device that is signed out later.
func (s *Store) ForgetOldDevices() error {
	_, err := s.db.Exec(`DELETE FROM old_devices`)
	return err
}
