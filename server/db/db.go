// Package db opens SQLite files: it upgrades them, after saving a copy, and backs them up.
package db

import (
	"database/sql"
	"errors"
	"fmt"
	"log/slog"
	"os"
	"path/filepath"
	"slices"
	"time"

	_ "modernc.org/sqlite"
)

const keepDaily = 14

// File describes one database.
type File struct {
	Dir     string
	Name    string
	Backups string // the folder for copies, inside Dir
	// Migrations run once each, in order, each in its own transaction. Never edit one that has shipped: add another.
	Migrations []string
	// Clean changes a copy before it is kept.
	Clean func(*sql.DB) error
}

type DB struct {
	*sql.DB
	file File
}

func Open(f File, now time.Time) (*DB, error) {
	if err := os.MkdirAll(f.Dir, 0o700); err != nil {
		return nil, err
	}
	path := filepath.Join(f.Dir, f.Name)
	conn, err := sql.Open("sqlite", "file:"+path+"?_pragma=journal_mode(WAL)&_pragma=synchronous(FULL)&_pragma=busy_timeout(5000)&_pragma=secure_delete(ON)&_txlock=immediate")
	if err != nil {
		return nil, err
	}
	conn.SetMaxOpenConns(1)
	d := &DB{conn, f}
	if err := d.migrate(now); err != nil {
		conn.Close()
		return nil, err
	}
	return d, nil
}

func (d *DB) migrate(now time.Time) error {
	var have int
	if err := d.QueryRow(`PRAGMA user_version`).Scan(&have); err != nil {
		return fmt.Errorf("open %s: %w", d.file.Name, err)
	}
	all := d.file.Migrations
	if have > len(all) {
		return fmt.Errorf("%s is version %d and this server only knows version %d: run a newer server", d.file.Name, have, len(all))
	}
	if have > 0 && have < len(all) {
		name := fmt.Sprintf("before-v%d-%s.db", len(all), now.UTC().Format("20060102-150405"))
		if err := d.backupTo(name); err != nil {
			return fmt.Errorf("backup before upgrade: %w", err)
		}
		slog.Info("saved a copy before upgrading the database", "of", d.file.Name, "file", name)
	}
	for v := have; v < len(all); v++ {
		tx, err := d.Begin()
		if err != nil {
			return err
		}
		if _, err = tx.Exec(all[v]); err == nil {
			_, err = tx.Exec(fmt.Sprintf(`PRAGMA user_version=%d`, v+1))
		}
		if err != nil {
			tx.Rollback()
			return fmt.Errorf("upgrade %s to version %d: %w", d.file.Name, v+1, err)
		}
		if err = tx.Commit(); err != nil {
			return err
		}
	}
	return nil
}

func (d *DB) backupTo(name string) error {
	dir := filepath.Join(d.file.Dir, d.file.Backups)
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return err
	}
	path := filepath.Join(dir, name)
	tmp := path + ".tmp"
	os.Remove(tmp)
	if _, err := d.Exec(`VACUUM INTO ?`, tmp); err != nil {
		return err
	}
	c, err := sql.Open("sqlite", "file:"+tmp)
	if err != nil {
		return err
	}
	err = d.file.Clean(c)
	if err = errors.Join(err, c.Close()); err != nil {
		return err
	}
	return os.Rename(tmp, path)
}

// Backup writes today's copy, once a day, and keeps the last two weeks. It returns the name of a copy it made.
func (d *DB) Backup(now time.Time) (string, error) {
	name := "daily-" + now.UTC().Format("2006-01-02") + ".db"
	dir := filepath.Join(d.file.Dir, d.file.Backups)
	if _, err := os.Stat(filepath.Join(dir, name)); err == nil {
		return "", nil
	}
	if err := d.backupTo(name); err != nil {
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
