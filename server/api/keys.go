package api

import (
	"errors"
	"log/slog"
	"net/http"
	"time"

	"dotbook/accounts"
)

// An encrypted journal's key is made, locked and unlocked on devices. See accounts/keys.go for what is kept here.

// keyInfo says which password opens the journal.
func (s *Server) keyInfo(w http.ResponseWriter, r *http.Request) {
	k, own, err := s.Accounts.JournalKDF(account(r).ID)
	if errors.Is(err, accounts.ErrNone) {
		fail(w, 409, "not_sealed")
		return
	}
	if err != nil {
		s.oops(w, err)
		return
	}
	// own is for a password that isn't the one to sign in with.
	reply(w, 200, map[string]any{"kdf": k, "own": own})
}

// openKey hands out the copy that a password or the recovery code opens, for the secret that is made from it.
func (s *Server) openKey(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Secret   string `json:"secret"`
		Recovery string `json:"recovery"`
	}
	if !read(w, r, &in) {
		return
	}
	var lock string
	if !s.guard(w, r, account(r).ID, func() (ok bool) { lock, ok = s.unlock(account(r).ID, in.Secret, in.Recovery); return ok }) {
		return
	}
	reply(w, 200, map[string]any{"lock": lock})
}

func (s *Server) unlock(account, secret, recovery string) (lock string, ok bool) {
	if recovery != "" {
		return s.Accounts.OpenWithRecovery(account, recovery)
	}
	return s.Accounts.OpenWithPassword(account, secret)
}

func (s *Server) proveKey(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Proof string `json:"proof"`
	}
	if !read(w, r, &in) {
		return
	}
	if !s.guard(w, r, account(r).ID, func() bool { return s.Accounts.Prove(account(r).ID, device(r).ID, in.Proof) }) {
		return
	}
	reply(w, 200, map[string]any{"ok": true})
}

// setLock changes the password that opens the journal. That is the account's own, if it has one.
func (s *Server) setLock(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Current  string        `json:"current"`
		Recovery string        `json:"recovery"`
		New      accounts.Lock `json:"new"`
	}
	if !read(w, r, &in) {
		return
	}
	acc := account(r)
	if !s.guard(w, r, acc.ID, func() bool {
		_, ok := s.unlock(acc.ID, in.Current, in.Recovery)
		return ok && s.isOwn(acc, in.New.Secret)
	}) {
		return
	}
	if err := s.Accounts.SetLock(acc.ID, in.New); err != nil {
		s.refuse(w, err)
		return
	}
	reply(w, 200, map[string]any{"ok": true})
}

func (s *Server) isOwn(acc accounts.Account, secret string) bool {
	if !acc.Password {
		return true
	}
	_, ok := s.Accounts.Check(acc.Username, secret)
	return ok
}

func (s *Server) setRecovery(w http.ResponseWriter, r *http.Request) {
	var in struct {
		accounts.Recovery
		Current string `json:"current"`
	}
	if !read(w, r, &in) {
		return
	}
	if !s.guard(w, r, account(r).ID, func() bool { _, ok := s.unlock(account(r).ID, in.Current, ""); return ok }) {
		return
	}
	if err := s.Accounts.SetRecovery(account(r).ID, in.Recovery); err != nil {
		s.refuse(w, err)
		return
	}
	reply(w, 200, map[string]any{"ok": true})
}

// ---- for someone who can't sign in, but has the recovery code ----

func (s *Server) byRecovery(w http.ResponseWriter, r *http.Request, username, recovery string) (acc accounts.Account, lock string, ok bool) {
	ok = s.guard(w, r, accounts.CleanUsername(username), func() (ok bool) {
		acc, _ = s.Accounts.Find(username)
		lock, ok = s.Accounts.OpenWithRecovery(acc.ID, recovery)
		return ok
	})
	return acc, lock, ok
}

func (s *Server) recoverKey(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Username string `json:"username"`
		Recovery string `json:"recovery"`
	}
	if !read(w, r, &in) {
		return
	}
	if acc, lock, ok := s.byRecovery(w, r, in.Username, in.Recovery); ok {
		reply(w, 200, map[string]any{"lock": lock, "username": acc.Username})
	}
}

// recoverAccount sets a new password, with the key locked by it, and signs in.
func (s *Server) recoverAccount(w http.ResponseWriter, r *http.Request) {
	var in struct {
		where
		Username string        `json:"username"`
		Recovery string        `json:"recovery"`
		New      accounts.Lock `json:"new"`
	}
	if !read(w, r, &in) {
		return
	}
	acc, _, ok := s.byRecovery(w, r, in.Username, in.Recovery)
	if !ok {
		return
	}
	if acc.Disabled {
		fail(w, 403, "disabled")
		return
	}
	if err := s.Accounts.Recover(acc.ID, in.New); err != nil {
		s.refuse(w, err)
		return
	}
	slog.Info("a recovery code was used", "username", acc.Username)
	acc.Password = true
	s.signIn(w, r, acc, in.where)
}

// ---- for someone who can sign in, but has nothing left that opens the journal ----

// shelve goes on with an empty journal, and keeps the encrypted one for a month.
func (s *Server) shelve(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Current string `json:"current"` // from the account's password, if it has one
	}
	if !read(w, r, &in) {
		return
	}
	acc := account(r)
	if !s.guard(w, r, acc.ID, func() bool { return s.isOwn(acc, in.Current) }) {
		return
	}
	if err := s.Accounts.Shelve(acc.ID); err != nil {
		s.refuse(w, err)
		return
	}
	slog.Info("a journal that nobody could open was set aside", "username", acc.Username)
	s.replaced(r)
	reply(w, 200, map[string]any{"ok": true})
}

func (s *Server) openShelved(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Recovery string `json:"recovery"`
	}
	if !read(w, r, &in) {
		return
	}
	var lock string
	if !s.guard(w, r, account(r).ID, func() (ok bool) { lock, ok = s.Accounts.OpenShelved(account(r).ID, in.Recovery); return ok }) {
		return
	}
	reply(w, 200, map[string]any{"lock": lock})
}

// unshelve goes back to the encrypted journal. The device then adds what it has from the one in between, so that has to be
// everything.
func (s *Server) unshelve(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Epoch    string        `json:"epoch"`
		Cursor   int64         `json:"cursor"`
		Recovery string        `json:"recovery"`
		Proof    string        `json:"proof"`
		New      accounts.Lock `json:"new"`
	}
	if !read(w, r, &in) {
		return
	}
	acc := account(r)
	if acc.Sealed && !device(r).Open {
		fail(w, 422, "sealed")
		return
	}
	if !s.guard(w, r, acc.ID, func() bool {
		_, ok := s.Accounts.OpenShelved(acc.ID, in.Recovery)
		return ok && s.isOwn(acc, in.New.Secret)
	}) {
		return
	}
	s.swap(w, r, in.Epoch, in.Cursor, func() error { return s.Accounts.Unshelve(acc.ID, device(r).ID, in.Proof, in.New) })
}

// swap puts another journal in the place of the account's, if that is still as the device knows it.
func (s *Server) swap(w http.ResponseWriter, r *http.Request, epoch string, cursor int64, do func() error) {
	old, done, err := s.Journals.Use(account(r).Journal)
	if err != nil {
		s.oops(w, err)
		return
	}
	defer done()
	if !old.Freeze(epoch, cursor) {
		fail(w, 409, "behind")
		return
	}
	if err := do(); err != nil {
		old.Thaw()
		s.refuse(w, err)
		return
	}
	slog.Info("a journal was replaced", "username", account(r).Username)
	if err := s.Accounts.Sweep(s.Journals); err != nil {
		slog.Error("could not delete a replaced journal, trying again later", "error", err)
	}
	s.replaced(r)
	reply(w, 200, map[string]any{"ok": true, "now": time.Now().UnixMilli()})
}

// replaced is Changed for the journal that the account has from now on.
func (s *Server) replaced(r *http.Request) {
	if acc, _, ok := s.session(r); ok {
		s.Changed(acc.Journal)
	}
}

// ---- turning encryption on and off ----

func (s *Server) startMove(w http.ResponseWriter, r *http.Request) {
	acc := account(r)
	switch {
	case acc.Username == "":
		fail(w, 409, "not_claimed")
		return
	case acc.Sealed && !device(r).Open:
		fail(w, 422, "sealed")
		return
	}
	id, err := s.Accounts.StartMove(acc.ID)
	if err != nil {
		s.oops(w, err)
		return
	}
	reply(w, 200, map[string]any{"journal": id})
}

// fillMove is sync with the journal that isn't in use yet.
func (s *Server) fillMove(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("journal")
	if !s.Accounts.Moving(account(r).ID, id) {
		fail(w, 409, "moved")
		return
	}
	s.withJournal(w, r, id, s.sync)
}

// finishMove puts the new journal in the place of the old one, which is deleted with its copies. That only happens if
// the old one is still as the device knew it when it filled the new one.
func (s *Server) finishMove(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Epoch   string         `json:"epoch"`
		Cursor  int64          `json:"cursor"`
		Current string         `json:"current"` // from the password that opens the journal, or will
		Keys    *accounts.Keys `json:"keys"`    // none for a journal that isn't encrypted any more
	}
	if !read(w, r, &in) {
		return
	}
	acc, id := account(r), r.PathValue("journal")
	if !s.guard(w, r, acc.ID, func() bool {
		if !acc.Sealed {
			return s.isOwn(acc, in.Current)
		}
		if _, ok := s.unlock(acc.ID, in.Current, ""); ok {
			return true
		}
		// Someone who forgot the password can give the journal a new key from a device that has it open. The account's
		// password shows that it isn't whoever found the device.
		return in.Keys != nil && acc.Password && device(r).Open && s.isOwn(acc, in.Current)
	}) {
		return
	}
	if in.Keys != nil && !s.isOwn(acc, in.Keys.Login.Secret) {
		fail(w, 400, "bad_login")
		return
	}
	if !s.Accounts.Moving(acc.ID, id) {
		fail(w, 409, "moved")
		return
	}
	next, done, err := s.Journals.Use(id)
	if err != nil {
		s.oops(w, err)
		return
	}
	defer done()
	if next.State().Sealed != (in.Keys != nil) {
		fail(w, 422, "bad_request")
		return
	}
	s.swap(w, r, in.Epoch, in.Cursor, func() error { return s.Accounts.FinishMove(acc.ID, id, device(r).ID, in.Keys) })
}
