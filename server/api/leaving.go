package api

import (
	"log/slog"
	"net/http"
	"time"
)

// Someone who deletes their account has two weeks to take that back. Until then it can't be used: signing in gets a ticket
// that brings it back, or erases it at once.

// leave asks for the password. An account without one is safe enough with the time to take it back.
func (s *Server) leave(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Current string `json:"current"`
	}
	if !read(w, r, &in) {
		return
	}
	acc := account(r)
	if acc.Admin {
		fail(w, 409, "admin")
		return
	}
	if !s.guard(w, r, acc.Username, func() bool { return s.isOwn(acc, in.Current) }) {
		return
	}
	until, err := s.Accounts.Leave(acc.ID)
	if err != nil {
		s.oops(w, err)
		return
	}
	slog.Info("someone deleted their account", "username", acc.Username, "erased", time.UnixMilli(until).UTC())
	setCookie(w, r, "", -1)
	reply(w, 200, map[string]any{"until": until})
}

func (s *Server) leaving(w http.ResponseWriter, account string, until int64) {
	ticket := random()
	s.left.put(ticket, flow{started: time.Now(), account: account})
	reply(w, 403, map[string]any{"error": "leaving", "now": time.Now().UnixMilli(), "account": account, "until": until, "ticket": ticket})
}

func (s *Server) stay(w http.ResponseWriter, r *http.Request) {
	var in struct {
		where
		Ticket string `json:"ticket"`
		Erase  bool   `json:"erase"`
	}
	if !read(w, r, &in) {
		return
	}
	fl, ok := s.left.take(in.Ticket)
	if !ok {
		fail(w, 401, "too_late")
		return
	}
	acc, err := s.Accounts.Get(fl.account)
	if err != nil || acc.Leaves == 0 && in.Erase { // erased or taken back since
		fail(w, 401, "too_late")
		return
	}
	if in.Erase {
		if err := s.Accounts.Remove(acc.ID); err != nil {
			s.oops(w, err)
			return
		}
		slog.Info("a deleted account was erased early", "username", acc.Username)
		s.done(w, s.Accounts.Sweep(s.Journals))
		return
	}
	if acc.Disabled {
		fail(w, 403, "disabled")
		return
	}
	if acc, err = s.Accounts.Stay(acc.ID); err != nil {
		s.oops(w, err)
		return
	}
	slog.Info("someone took back deleting their account", "username", acc.Username)
	s.signIn(w, r, acc, in.where)
}
