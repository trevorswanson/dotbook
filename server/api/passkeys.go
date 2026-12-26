package api

import (
	"encoding/hex"
	"log/slog"
	"net/http"
	"net/url"
	"slices"
	"time"

	"dotbook/accounts"
	"dotbook/passkey"
)

// Passkeys belong to a web address, so they are only used in the browser, at DOTBOOK_URL. The Android app opens a page
// there, and gets a ticket back as it does from a sign-in provider. It could use passkeys by itself only if Google could
// reach the server, which many aren't meant for.

func (s *Server) site(w http.ResponseWriter) (passkey.Site, bool) {
	site, ok := passkey.SiteOf(s.URL)
	if !ok {
		fail(w, 409, "no_address")
	}
	return site, ok
}

// challenge starts something that a passkey has to answer.
func (s *Server) challenge(fl flow) string {
	c := random()
	fl.started = time.Now()
	s.challenges.put(c, fl)
	return c
}

func (s *Server) passkeyStart(w http.ResponseWriter, r *http.Request) {
	var in struct {
		App       string `json:"app"`
		Challenge string `json:"challenge"` // SHA-256, as hex, of the proof that the Android app keeps
	}
	if !read(w, r, &in) {
		return
	}
	site, ok := s.site(w)
	if !ok {
		return
	}
	fl := flow{app: in.App}
	if in.App == "" {
		reply(w, 200, map[string]any{"challenge": s.challenge(fl), "site": site.ID})
		return
	}
	sum, err := hex.DecodeString(in.Challenge)
	if err != nil || len(sum) != len(fl.proof) || !slices.Contains(apps, in.App) {
		fail(w, 400, "bad_request")
		return
	}
	copy(fl.proof[:], sum)
	reply(w, 200, map[string]any{"url": s.URL + "/passkey#" + url.Values{"app": {in.App}, "challenge": {s.challenge(fl)}, "site": {site.ID}}.Encode()})
}

// passkeyFinish signs in with a passkey. For the Android app it gives a ticket instead.
func (s *Server) passkeyFinish(w http.ResponseWriter, r *http.Request) {
	var in struct {
		where
		passkey.Answer
		Challenge string `json:"challenge"`
		ID        string `json:"id"`
		Signature []byte `json:"signature"`
		Secret    string `json:"secret"` // that opens the journal, if the passkey can make one
	}
	if !read(w, r, &in) {
		return
	}
	site, ok := s.site(w)
	if !ok {
		return
	}
	fl, ok := s.challenges.take(in.Challenge)
	if !ok || fl.account != "" {
		fail(w, 401, "too_late")
		return
	}
	p, acc, err := s.Accounts.Passkey(in.ID)
	if err == nil {
		err = site.Used(in.Answer, in.Challenge, p.Key, in.Signature)
	}
	if err != nil {
		slog.Warn("signing in with a passkey failed", "from", client(r), "error", err)
		fail(w, 401, "wrong_passkey")
		return
	}
	lock := s.Accounts.OpenWithPasskey(p.ID, in.Secret)
	if fl.app == "" {
		s.signInWith(w, r, acc, in.where, map[string]any{"lock": lock})
		return
	}
	if acc.Disabled {
		fail(w, 403, "disabled")
		return
	}
	ticket := random()
	s.flows.put(ticket, flow{started: time.Now(), app: fl.app, proof: fl.proof, account: acc.ID})
	reply(w, 200, map[string]any{"ticket": ticket, "lock": lock, "app": fl.app})
}

// ---- for someone who is signed in ----

func (s *Server) passkeys(w http.ResponseWriter, r *http.Request) {
	list, err := s.Accounts.Passkeys(account(r).ID)
	if err != nil {
		s.oops(w, err)
		return
	}
	site, _ := passkey.SiteOf(s.URL)
	reply(w, 200, map[string]any{"passkeys": list, "origin": site.Origin})
}

// passkeyNew asks for the password, because a passkey lets someone in for good.
func (s *Server) passkeyNew(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Current string `json:"current"`
	}
	if !read(w, r, &in) {
		return
	}
	acc := account(r)
	if acc.Username == "" {
		fail(w, 409, "not_claimed")
		return
	}
	site, ok := s.site(w)
	if !ok || !s.guard(w, r, acc.Username, func() bool { return s.isOwn(acc, in.Current) }) {
		return
	}
	reply(w, 200, map[string]any{"challenge": s.challenge(flow{account: acc.ID, device: device(r).ID}), "site": site.ID})
}

func (s *Server) addPasskey(w http.ResponseWriter, r *http.Request) {
	var in struct {
		passkey.Answer
		Challenge string `json:"challenge"`
		ID        string `json:"id"`
		Name      string `json:"name"`
		Key       []byte `json:"key"`
	}
	if !read(w, r, &in) {
		return
	}
	site, ok := s.site(w)
	if !ok {
		return
	}
	acc := account(r)
	fl, ok := s.challenges.take(in.Challenge)
	if !ok || fl.account != acc.ID || fl.device != device(r).ID {
		fail(w, 401, "too_late")
		return
	}
	id, err := passkey.Code.DecodeString(in.ID)
	if err != nil || site.Made(in.Answer, in.Challenge, id, in.Key) != nil {
		fail(w, 400, "wrong_passkey")
		return
	}
	if err := s.Accounts.AddPasskey(acc.ID, in.ID, in.Name, in.Key); err != nil {
		s.refuse(w, err)
		return
	}
	slog.Info("a passkey was added", "username", acc.Username)
	reply(w, 200, map[string]any{"ok": true})
}

// setPasskeyLock lets a passkey open the encrypted journal, for whoever knows the password that does.
func (s *Server) setPasskeyLock(w http.ResponseWriter, r *http.Request) {
	var in struct {
		accounts.PasskeyLock
		Current string `json:"current"`
	}
	if !read(w, r, &in) {
		return
	}
	acc := account(r)
	if !s.guard(w, r, acc.ID, func() bool { _, ok := s.unlock(acc.ID, in.Current, ""); return ok }) {
		return
	}
	if err := s.Accounts.SetPasskeyLock(acc.ID, r.PathValue("id"), in.PasskeyLock); err != nil {
		s.refuse(w, err)
		return
	}
	reply(w, 200, map[string]any{"ok": true})
}

func (s *Server) removePasskey(w http.ResponseWriter, r *http.Request) {
	s.done(w, s.Accounts.RemovePasskey(account(r).ID, r.PathValue("id")))
}
