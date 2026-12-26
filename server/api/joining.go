package api

import (
	"context"
	"log/slog"
	"net/http"
	"sync"
	"time"

	"dotbook/accounts"
	"dotbook/mail"
)

// ---- mail ----

const (
	mailsPerAddress = 5 // in an hour
	mailsPerClient  = 10
	mailsInAll      = 100 // that people who aren't signed in can cause
)

// quota counts mails, so that nobody can use the server to flood an inbox.
type quota struct {
	mu    sync.Mutex
	hour  time.Time
	count map[string]int
}

func (q *quota) take(now time.Time, limits map[string]int) bool {
	q.mu.Lock()
	defer q.mu.Unlock()
	if now.Sub(q.hour) >= time.Hour {
		q.hour, q.count = now, map[string]int{}
	}
	for k, most := range limits {
		if q.count[k] >= most {
			return false
		}
	}
	for k := range limits {
		q.count[k]++
	}
	return true
}

func (s *Server) mayMail(r *http.Request, to string) bool {
	return s.mails.take(time.Now(), map[string]int{"to " + to: mailsPerAddress, "from " + client(r): mailsPerClient, "": mailsInAll})
}

// post mails in the background, so that how long the answer takes doesn't tell who has an account.
func (s *Server) post(to, subject, body string) {
	go func() {
		if err := s.Mail.Send(context.Background(), to, subject, body); err != nil {
			slog.Error("could not send mail", "error", err)
		}
	}()
}

const notYou = "\n\nIf this wasn't you, you can ignore this message.\n"

// forgot mails a link that resets the password. It gives the same answer whether or not there is such an account.
func (s *Server) forgot(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Name string `json:"name"` // a username or an email address
	}
	if !read(w, r, &in) {
		return
	}
	if s.Mail == nil {
		fail(w, 409, "no_mail")
		return
	}
	// Counts what was typed, so that the limit doesn't tell whether that is anyone's either.
	if !s.mayMail(r, accounts.CleanUsername(in.Name)) {
		fail(w, 429, "too_many_tries")
		return
	}
	acc, ok := s.Accounts.Find(in.Name)
	if ok && !acc.Disabled && acc.Email != "" && s.mails.take(time.Now(), map[string]int{"reset " + acc.ID: mailsPerAddress}) {
		code, err := s.Accounts.ResetCode(acc.Username, accounts.CodeLasts)
		if err != nil {
			s.oops(w, err)
			return
		}
		s.post(acc.Email, "Choose a new Dotbook password", "Someone asked for a new password for the Dotbook account "+acc.Username+
			". To choose one, open this link within an hour:\n\n"+s.URL+"/reset#"+code+notYou)
	}
	reply(w, 200, map[string]any{"ok": true})
}

// setEmail mails a link to an address. The account gets the address when the link is opened.
func (s *Server) setEmail(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Email   string `json:"email"` // empty to remove it
		Current string `json:"current"`
	}
	if !read(w, r, &in) {
		return
	}
	acc := account(r)
	// Whoever reads mail at this address can set a new password, so being signed in isn't enough.
	if !s.guard(w, r, acc.Username, func() bool { _, ok := s.Accounts.Check(acc.Username, in.Current); return ok }) {
		return
	}
	if in.Email == "" {
		if err := s.Accounts.ForgetAddress(acc.ID); err != nil {
			s.oops(w, err)
			return
		}
		reply(w, 200, map[string]any{"ok": true})
		return
	}
	if s.Mail == nil {
		fail(w, 409, "no_mail")
		return
	}
	to, ok := mail.Clean(in.Email)
	if !ok {
		fail(w, 400, "bad_email")
		return
	}
	if !s.mayMail(r, to) {
		fail(w, 429, "too_many_tries")
		return
	}
	code, err := s.Accounts.AddressCode(acc.ID, to)
	if err != nil {
		s.oops(w, err)
		return
	}
	// This one waits for the mail server, so that a mistake in its settings shows.
	if err := s.Mail.Send(r.Context(), to, "Confirm your address for Dotbook", "To use this address for the Dotbook account "+acc.Username+
		", open this link within an hour:\n\n"+s.URL+"/email#"+code+notYou); err != nil {
		slog.Error("could not send mail", "error", err)
		fail(w, 502, "mail_failed")
		return
	}
	reply(w, 200, map[string]any{"ok": true})
}

func (s *Server) confirmEmail(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Code string `json:"code"`
	}
	if !read(w, r, &in) {
		return
	}
	email, err := s.Accounts.ConfirmAddress(in.Code)
	if err != nil {
		s.refuse(w, err)
		return
	}
	reply(w, 200, map[string]any{"email": email})
}

// ---- joining ----

func (s *Server) open() bool { return s.Mail != nil && s.Accounts.Open() }

// register mails a link that makes an account. It gives the same answer when the address already has one.
func (s *Server) register(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Email string `json:"email"`
	}
	if !read(w, r, &in) {
		return
	}
	if !s.open() {
		fail(w, 403, "registration_off")
		return
	}
	to, ok := mail.Clean(in.Email)
	if !ok {
		fail(w, 400, "bad_email")
		return
	}
	if !s.mayMail(r, to) {
		fail(w, 429, "too_many_tries")
		return
	}
	if acc, ok := s.Accounts.Find(to); ok {
		s.post(to, "You already have a Dotbook account", "Someone asked for a Dotbook account for this address, but it has one. The username is "+acc.Username+
			".\n\nSign in at "+s.URL+notYou)
	} else {
		_, code, err := s.Accounts.Invite("", to)
		if err != nil {
			s.oops(w, err)
			return
		}
		s.post(to, "Finish making your Dotbook account", "To make your Dotbook account, open this link within an hour:\n\n"+s.URL+"/join#"+code+notYou)
	}
	reply(w, 200, map[string]any{"ok": true})
}

func (s *Server) joinCheck(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Code string `json:"code"`
	}
	if !read(w, r, &in) {
		return
	}
	invite, err := s.Accounts.ByInvite(in.Code)
	if err != nil {
		s.refuse(w, err)
		return
	}
	reply(w, 200, map[string]any{"email": invite.Email})
}

func (s *Server) join(w http.ResponseWriter, r *http.Request) {
	var in struct {
		where
		accounts.Login
		Code     string `json:"code"`
		Username string `json:"username"`
	}
	if !read(w, r, &in) {
		return
	}
	// Registration may have been closed since the link was mailed.
	if invite, err := s.Accounts.ByInvite(in.Code); err == nil && invite.Email != "" && !s.open() {
		fail(w, 403, "registration_off")
		return
	}
	acc, err := s.Accounts.Join(in.Code, in.Username, in.Login)
	if err != nil {
		s.refuse(w, err)
		return
	}
	slog.Info("a new account", "username", acc.Username)
	s.signIn(w, r, acc, in.where)
}
