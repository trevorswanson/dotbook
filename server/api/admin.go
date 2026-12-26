package api

import (
	"log/slog"
	"net/http"

	"dotbook/accounts"
)

// The admin manages accounts. Nothing here reads a journal.

func (s *Server) admin(next http.HandlerFunc) http.HandlerFunc {
	return s.auth(func(w http.ResponseWriter, r *http.Request) {
		if !account(r).Admin {
			fail(w, 403, "not_admin")
			return
		}
		next(w, r)
	})
}

func (s *Server) overview(w http.ResponseWriter, r *http.Request) {
	list, err := s.Accounts.List()
	if err != nil {
		s.oops(w, err)
		return
	}
	invites, err := s.Accounts.Invites()
	if err != nil {
		s.oops(w, err)
		return
	}
	type row struct {
		accounts.Listed
		Size int64 `json:"size"` // on disk, with copies
		Room int64 `json:"room"`
	}
	rows := make([]row, len(list))
	for i, a := range list {
		rows[i] = row{a, s.Journals.Size(a.Journal), a.Room}
	}
	reply(w, 200, map[string]any{"open": s.Accounts.Open(), "mail": s.Mail != nil, "provider": s.ProviderName, "providerGroup": s.ProviderGroup, "providerJoins": s.Accounts.ProviderJoins(), "accounts": rows, "invites": invites})
}

func (s *Server) setOpen(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Open bool `json:"open"`
	}
	if !read(w, r, &in) {
		return
	}
	if in.Open && s.Mail == nil {
		fail(w, 409, "no_mail")
		return
	}
	s.done(w, s.Accounts.SetOpen(in.Open))
}

func (s *Server) done(w http.ResponseWriter, err error) {
	if err != nil {
		s.oops(w, err)
		return
	}
	reply(w, 200, map[string]any{"ok": true})
}

func (s *Server) invite(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Note string `json:"note"`
	}
	if !read(w, r, &in) {
		return
	}
	invite, code, err := s.Accounts.Invite(in.Note, "")
	if err != nil {
		s.oops(w, err)
		return
	}
	reply(w, 200, map[string]any{"invite": invite, "code": code})
}

func (s *Server) removeInvite(w http.ResponseWriter, r *http.Request) {
	s.done(w, s.Accounts.RemoveInvite(r.PathValue("id")))
}

// other is for changes to an account that isn't an admin's.
func (s *Server) other(next func(http.ResponseWriter, *http.Request, accounts.Account)) http.HandlerFunc {
	return s.admin(func(w http.ResponseWriter, r *http.Request) {
		acc, err := s.Accounts.ByID(r.PathValue("id"))
		if err != nil {
			fail(w, 404, "no_account")
			return
		}
		next(w, r, acc)
	})
}

func (s *Server) resetOther(w http.ResponseWriter, r *http.Request, acc accounts.Account) {
	code, err := s.Accounts.ResetCode(acc.Username, accounts.AdminCodeLasts)
	if err != nil {
		s.oops(w, err)
		return
	}
	slog.Info("the admin made a reset link", "username", acc.Username)
	reply(w, 200, map[string]any{"code": code})
}

func (s *Server) disable(w http.ResponseWriter, r *http.Request, acc accounts.Account) {
	var in struct {
		Disabled bool `json:"disabled"`
	}
	if !read(w, r, &in) {
		return
	}
	s.done(w, s.Accounts.SetDisabled(acc.ID, in.Disabled))
}

func (s *Server) setRoom(w http.ResponseWriter, r *http.Request, acc accounts.Account) {
	var in struct {
		Room int64 `json:"room"`
	}
	if !read(w, r, &in) {
		return
	}
	if in.Room < 0 {
		fail(w, 400, "bad_request")
		return
	}
	s.done(w, s.Accounts.SetRoom(acc.ID, in.Room))
}

func (s *Server) removeAccount(w http.ResponseWriter, r *http.Request, acc accounts.Account) {
	if err := s.Accounts.Remove(acc.ID); err != nil {
		s.oops(w, err)
		return
	}
	slog.Info("the admin deleted an account", "username", acc.Username)
	s.done(w, s.Journals.Remove(acc.Journal))
}
