// Package store keeps the journal in SQLite and merges what devices send.
package store

import (
	"context"
	"crypto/rand"
	"crypto/sha256"
	"database/sql"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"log/slog"
	"os"
	"path/filepath"
	"regexp"
	"slices"
	"strings"
	"sync"
	"time"

	_ "modernc.org/sqlite"
)

// Each entry runs once, in order, in its own transaction. Never edit one that has shipped: add another.
var migrations = []string{
	`CREATE TABLE records (id TEXT PRIMARY KEY, type TEXT NOT NULL, fields TEXT NOT NULL, seq INTEGER NOT NULL);
	 CREATE INDEX records_seq ON records(seq);
	 CREATE TABLE meta (k TEXT PRIMARY KEY, v TEXT NOT NULL);
	 CREATE TABLE devices (id TEXT PRIMARY KEY, name TEXT NOT NULL, token TEXT NOT NULL UNIQUE,
	   created INTEGER NOT NULL, seen INTEGER NOT NULL);`,
}

const (
	maxAhead  = 5 * time.Minute
	pageSize  = 1000
	MaxPush   = 1000
	keepDaily = 14
)

var (
	ErrClock = errors.New("a change is stamped in the future")
	idRe     = regexp.MustCompile(`^[A-Za-z0-9:_-]{1,80}$`)
	nameRe   = regexp.MustCompile(`^[A-Za-z][A-Za-z0-9_]{0,31}$`)
)

type BadChange struct{ Reason string }

func (e BadChange) Error() string { return e.Reason }

type Store struct {
	db     *sql.DB
	dir    string
	clock  clock
	now    func() time.Time
	mu     sync.Mutex
	epoch  string
	seq    int64
	change chan struct{}
}

func Open(dir string) (*Store, error) {
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return nil, err
	}
	path := filepath.Join(dir, "dotbook.db")
	db, err := sql.Open("sqlite", "file:"+path+"?_pragma=journal_mode(WAL)&_pragma=synchronous(FULL)&_pragma=busy_timeout(5000)&_txlock=immediate")
	if err != nil {
		return nil, err
	}
	db.SetMaxOpenConns(1)
	s := &Store{db: db, dir: dir, now: time.Now, change: make(chan struct{})}
	if err := s.migrate(); err != nil {
		db.Close()
		return nil, err
	}
	if err := db.QueryRow(`SELECT v FROM meta WHERE k='epoch'`).Scan(&s.epoch); errors.Is(err, sql.ErrNoRows) {
		s.epoch = randomID(12)
		_, err = db.Exec(`INSERT INTO meta VALUES('epoch',?)`, s.epoch)
		if err != nil {
			return nil, err
		}
	} else if err != nil {
		return nil, err
	}
	if err := db.QueryRow(`SELECT COALESCE(MAX(seq),0) FROM records`).Scan(&s.seq); err != nil {
		return nil, err
	}
	return s, nil
}

func (s *Store) Close() error { return s.db.Close() }

func (s *Store) migrate() error {
	var have int
	if err := s.db.QueryRow(`PRAGMA user_version`).Scan(&have); err != nil {
		return fmt.Errorf("open database: %w", err)
	}
	if have > len(migrations) {
		return fmt.Errorf("the database is version %d and this server only knows version %d: run a newer server", have, len(migrations))
	}
	if have > 0 && have < len(migrations) {
		name := fmt.Sprintf("before-v%d-%s.db", len(migrations), s.now().UTC().Format("20060102-150405"))
		if err := s.backupTo(name); err != nil {
			return fmt.Errorf("backup before upgrade: %w", err)
		}
		slog.Info("saved a copy before upgrading the database", "file", name)
	}
	for v := have; v < len(migrations); v++ {
		tx, err := s.db.Begin()
		if err != nil {
			return err
		}
		if _, err = tx.Exec(migrations[v]); err == nil {
			_, err = tx.Exec(fmt.Sprintf(`PRAGMA user_version=%d`, v+1))
		}
		if err != nil {
			tx.Rollback()
			return fmt.Errorf("upgrade to version %d: %w", v+1, err)
		}
		if err = tx.Commit(); err != nil {
			return err
		}
	}
	return nil
}

func randomID(n int) string {
	b := make([]byte, n)
	rand.Read(b)
	return hex.EncodeToString(b)
}

type State struct {
	Epoch  string
	Cursor int64
}

func (s *Store) State() State {
	s.mu.Lock()
	defer s.mu.Unlock()
	return State{s.epoch, s.seq}
}

// Wait returns once the journal is past cursor, or when ctx ends.
func (s *Store) Wait(ctx context.Context, cursor int64) int64 {
	for {
		s.mu.Lock()
		seq, ch := s.seq, s.change
		s.mu.Unlock()
		if seq != cursor {
			return seq
		}
		select {
		case <-ch:
		case <-ctx.Done():
			return seq
		}
	}
}

func check(ch Change, limit int64) error {
	if !idRe.MatchString(ch.ID) || !nameRe.MatchString(ch.Type) {
		return BadChange{"bad record id or type"}
	}
	if ch.Type == "conflict" {
		for f := range ch.Fields {
			if f != "resolved" {
				return BadChange{"only the server writes conflicts"}
			}
		}
	}
	for name, f := range ch.Fields {
		if !nameRe.MatchString(name) || !ValidStamp(f.TS) || !json.Valid(f.V) {
			return BadChange{"bad field " + name + " in " + ch.ID}
		}
		if len(f.V) > 256<<10 {
			return BadChange{"field too long: " + name}
		}
		if StampMillis(f.TS) > limit {
			return ErrClock
		}
	}
	return nil
}

// Push merges a device's changes in one transaction. It either keeps all of them or none.
func (s *Store) Push(changes []Change) error {
	limit := s.now().Add(maxAhead).UnixMilli()
	for _, ch := range changes {
		if err := check(ch, limit); err != nil {
			return err
		}
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	tx, err := s.db.Begin()
	if err != nil {
		return err
	}
	defer tx.Rollback()
	seq := s.seq
	for _, ch := range changes {
		lost, err := apply(tx, ch, &seq)
		if err != nil {
			return err
		}
		for _, l := range lost {
			stamp := s.clock.next(s.now())
			f := map[string]FieldChange{}
			for k, v := range map[string]any{"item": l.Item, "field": l.Field, "value": l.V, "at": StampMillis(l.TS), "resolved": false} {
				raw, _ := json.Marshal(v)
				f[k] = FieldChange{V: raw, TS: stamp, Base: "*"}
			}
			if _, err := apply(tx, Change{ID: conflictID(l), Type: "conflict", Fields: f}, &seq); err != nil {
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

func apply(tx *sql.Tx, ch Change, seq *int64) ([]Lost, error) {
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
	before := len(fields)
	changed, lost := Merge(&rec, ch)
	raw, err := json.Marshal(rec.Fields)
	if err != nil {
		return nil, err
	}
	if !changed {
		if before != len(raw) { // only the list of seen stamps grew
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

// ---- devices ----

type Device struct {
	ID      string `json:"id"`
	Name    string `json:"name"`
	Created int64  `json:"created"`
	Seen    int64  `json:"seen"`
}

func hashToken(t string) string {
	h := sha256.Sum256([]byte(t))
	return hex.EncodeToString(h[:])
}

func (s *Store) AddDevice(name string) (Device, string, error) {
	name = strings.TrimSpace(name)
	if r := []rune(name); len(r) > 60 {
		name = string(r[:60])
	}
	if name == "" {
		name = "Unnamed device"
	}
	now := s.now().UnixMilli()
	d, token := Device{randomID(4), name, now, now}, randomID(32)
	_, err := s.db.Exec(`INSERT INTO devices VALUES(?,?,?,?,?)`, d.ID, d.Name, hashToken(token), now, now)
	return d, token, err
}

func (s *Store) DeviceByToken(token string) (Device, bool) {
	var d Device
	err := s.db.QueryRow(`SELECT id,name,created,seen FROM devices WHERE token=?`, hashToken(token)).Scan(&d.ID, &d.Name, &d.Created, &d.Seen)
	if err != nil {
		return d, false
	}
	// Once an hour is enough for "last seen", and saves a disk write on every request.
	if now := s.now().UnixMilli(); now-d.Seen > time.Hour.Milliseconds() {
		s.db.Exec(`UPDATE devices SET seen=? WHERE id=?`, now, d.ID)
	}
	return d, true
}

func (s *Store) Devices() ([]Device, error) {
	rows, err := s.db.Query(`SELECT id,name,created,seen FROM devices ORDER BY seen DESC`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	list := []Device{}
	for rows.Next() {
		var d Device
		if err := rows.Scan(&d.ID, &d.Name, &d.Created, &d.Seen); err != nil {
			return nil, err
		}
		list = append(list, d)
	}
	return list, rows.Err()
}

func (s *Store) RemoveDevice(id string) error {
	_, err := s.db.Exec(`DELETE FROM devices WHERE id=?`, id)
	return err
}

// ---- backups ----

func (s *Store) backupTo(name string) error {
	dir := filepath.Join(s.dir, "backups")
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return err
	}
	path := filepath.Join(dir, name)
	tmp := path + ".tmp"
	os.Remove(tmp)
	if _, err := s.db.Exec(`VACUUM INTO ?`, tmp); err != nil {
		return err
	}
	// A new epoch in the copy makes devices send everything again if it is ever restored.
	c, err := sql.Open("sqlite", "file:"+tmp)
	if err != nil {
		return err
	}
	_, err = c.Exec(`UPDATE meta SET v=? WHERE k='epoch'`, randomID(12))
	if cerr := c.Close(); err == nil {
		err = cerr
	}
	if err != nil {
		return err
	}
	return os.Rename(tmp, path)
}

// Backup writes today's copy, once a day, and keeps the last two weeks.
func (s *Store) Backup() (string, error) {
	name := "daily-" + s.now().UTC().Format("2006-01-02") + ".db"
	dir := filepath.Join(s.dir, "backups")
	if _, err := os.Stat(filepath.Join(dir, name)); err == nil {
		return "", nil
	}
	if err := s.backupTo(name); err != nil {
		return "", err
	}
	old, err := filepath.Glob(filepath.Join(dir, "daily-*.db"))
	if err != nil {
		return name, err
	}
	slices.Sort(old)
	for len(old) > keepDaily {
		os.Remove(old[0])
		old = old[1:]
	}
	return name, nil
}
