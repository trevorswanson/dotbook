package api

import (
	"context"
	"crypto/rand"
	"crypto/sha256"
	"crypto/subtle"
	"encoding/base64"
	"encoding/hex"
	"errors"
	"fmt"
	"html"
	"log/slog"
	"net/http"
	"net/url"
	"slices"
	"strings"
	"sync"
	"time"

	"dotbook/accounts"
	"dotbook/sso"
)

// Signing in at the provider goes like this:
//  1. The app asks for the provider's page (start) and opens it. The browser app keeps a cookie, the Android app a proof.
//  2. The provider sends the browser back to us (callback). We ask the provider who it was, and send the browser on to
//     the app with a ticket.
//  3. The app hands in the ticket (finish), with the cookie or the proof that show that it is the one that asked. It
//     gets a sign-in like any other, or is asked for a username when the person is new.

const (
	flowLasts  = 10 * time.Minute
	mostFlows  = 2000 // at once; more push out the oldest
	flowCookie = "dotbook-provider"
)

// apps are the Android apps that a sign-in can go back to. Each opens links that start with its own name.
var apps = []string{"io.github.trevorswanson.dotbook", "io.github.trevorswanson.dotbook.debug"}

type Provider interface {
	Start(ctx context.Context, state, nonce, verifier string) (string, error)
	Finish(ctx context.Context, code, nonce, verifier string) (sso.Person, error)
}

type flow struct {
	started         time.Time
	nonce, verifier string
	proof           [32]byte // SHA-256 of the cookie or of what the Android app keeps
	app             string   // empty for a browser
	link            string   // the account to link, instead of signing in
	person          *sso.Person
	account         string // that a passkey signed in to, or that gets a new one
	device          string // that the new one is made on
}

// flows are kept in memory: a sign-in that a restart interrupts starts again.
type flows struct {
	mu   sync.Mutex
	byID map[string]flow // by state, and later by ticket
}

func (f *flows) put(id string, fl flow) {
	f.mu.Lock()
	defer f.mu.Unlock()
	oldest, at := "", time.Time{}
	for k, v := range f.byID {
		if time.Since(v.started) > flowLasts {
			delete(f.byID, k)
		} else if oldest == "" || v.started.Before(at) {
			oldest, at = k, v.started
		}
	}
	if len(f.byID) >= mostFlows {
		delete(f.byID, oldest)
	}
	f.byID[id] = fl
}

// take removes a flow, so that each step works once.
func (f *flows) take(id string) (flow, bool) {
	f.mu.Lock()
	defer f.mu.Unlock()
	fl, ok := f.byID[id]
	delete(f.byID, id)
	return fl, ok && time.Since(fl.started) <= flowLasts
}

func random() string {
	b := make([]byte, 32)
	rand.Read(b)
	return base64.RawURLEncoding.EncodeToString(b)
}

func (s *Server) providerStart(w http.ResponseWriter, r *http.Request) {
	var in struct {
		App       string `json:"app"`
		Challenge string `json:"challenge"` // SHA-256, as hex, of the proof that the Android app keeps
		Link      bool   `json:"link"`
		Current   string `json:"current"` // the password, to link
	}
	if !read(w, r, &in) {
		return
	}
	if s.Provider == nil {
		fail(w, 409, "no_provider")
		return
	}
	fl := flow{started: time.Now(), nonce: random(), verifier: random(), app: in.App}
	if in.Link {
		acc, _, ok := s.session(r)
		if !ok {
			fail(w, 401, "sign_in")
			return
		}
		// A link lets someone in for good, so being signed in isn't enough.
		if !s.guard(w, r, acc.Username, func() bool { _, ok := s.Accounts.Check(acc.Username, in.Current); return ok }) {
			return
		}
		fl.link = acc.ID
	}
	if in.App != "" {
		sum, err := hex.DecodeString(in.Challenge)
		if err != nil || len(sum) != len(fl.proof) || !slices.Contains(apps, in.App) {
			fail(w, 400, "bad_request")
			return
		}
		copy(fl.proof[:], sum)
	}
	state := random()
	page, err := s.Provider.Start(r.Context(), state, fl.nonce, fl.verifier)
	if err != nil {
		slog.Error("the sign-in provider is out of reach", "error", err)
		fail(w, 502, "provider_failed")
		return
	}
	if in.App == "" {
		proof := random()
		fl.proof = sha256.Sum256([]byte(proof))
		// Lax, because the browser comes back from another site.
		http.SetCookie(w, &http.Cookie{Name: flowCookie, Value: proof, Path: "/api/provider/", HttpOnly: true, SameSite: http.SameSiteLaxMode,
			Secure: strings.HasPrefix(s.URL, "https://"), MaxAge: int(flowLasts.Seconds())})
	}
	s.flows.put(state, fl)
	reply(w, 200, map[string]any{"url": page})
}

func (fl flow) proven(proof string) bool {
	sum := sha256.Sum256([]byte(proof))
	return subtle.ConstantTimeCompare(sum[:], fl.proof[:]) == 1
}

func flowProof(r *http.Request) string {
	if c, err := r.Cookie(flowCookie); err == nil {
		return c.Value
	}
	return ""
}

func (s *Server) providerCallback(w http.ResponseWriter, r *http.Request) {
	q := r.URL.Query()
	fl, ok := s.flows.take(q.Get("state"))
	// A browser that didn't start this must not end up signed in as whoever did.
	if !ok || s.Provider == nil || fl.person != nil || fl.account != "" || fl.app == "" && !fl.proven(flowProof(r)) {
		http.Redirect(w, r, s.URL+"/provider#error=expired", http.StatusFound)
		return
	}
	back := func(result string) {
		if fl.app == "" {
			http.Redirect(w, r, s.URL+"/provider#"+result, http.StatusFound)
			return
		}
		// Some browsers only open an app when something was pressed, so there is a link too.
		to := html.EscapeString(fl.app + ":/provider?" + result)
		w.Header().Set("Content-Type", "text/html; charset=utf-8")
		w.Header().Set("Cache-Control", "no-store")
		fmt.Fprintf(w, `<!doctype html><html lang="en"><meta charset="utf-8"><meta name="viewport" content="width=device-width"><meta http-equiv="refresh" content="0;url=%s"><title>Dotbook</title><p><a href="%s">Go back to Dotbook</a></p></html>`, to, to)
	}
	if q.Get("error") != "" {
		slog.Warn("the sign-in provider said no", "error", q.Get("error"), "description", q.Get("error_description"))
		back("error=denied")
		return
	}
	person, err := s.Provider.Finish(r.Context(), q.Get("code"), fl.nonce, fl.verifier)
	if errors.Is(err, sso.ErrNotMember) {
		slog.Warn("someone who isn't in the group tried to sign in at the provider")
		back("error=group")
		return
	}
	if err != nil {
		slog.Error("signing in at the provider failed", "error", err)
		back("error=failed")
		return
	}
	fl.person = &person
	ticket := random()
	s.flows.put(ticket, fl)
	back("ticket=" + url.QueryEscape(ticket))
}

func (s *Server) providerFinish(w http.ResponseWriter, r *http.Request) {
	var in struct {
		where
		Ticket   string `json:"ticket"`
		Proof    string `json:"proof"`    // from the Android app
		Username string `json:"username"` // for a new account
	}
	if !read(w, r, &in) {
		return
	}
	fl, ok := s.flows.take(in.Ticket)
	proof := in.Proof
	if fl.app == "" {
		proof = flowProof(r)
	}
	if !ok || fl.person == nil && fl.account == "" || !fl.proven(proof) {
		fail(w, 401, "wrong_code")
		return
	}
	if fl.account != "" {
		acc, err := s.Accounts.Get(fl.account)
		if err != nil {
			s.refuse(w, err)
			return
		}
		s.signIn(w, r, acc, in.where)
		return
	}
	who := *fl.person
	if fl.link != "" {
		acc, _, ok := s.session(r)
		if !ok || acc.ID != fl.link {
			fail(w, 401, "sign_in")
			return
		}
		if err := s.Accounts.Link(acc.ID, who.Issuer, who.Subject); err != nil {
			s.refuse(w, err)
			return
		}
		acc.Linked = true
		reply(w, 200, map[string]any{"linked": true, "account": acc})
		return
	}
	acc, err := s.Accounts.ByIdentity(who.Issuer, who.Subject)
	if errors.Is(err, accounts.ErrNone) {
		if s.ProviderGroup == "" && !s.Accounts.ProviderJoins() {
			fail(w, 403, "provider_no_account")
			return
		}
		if in.Username == "" {
			s.flows.put(in.Ticket, fl)
			reply(w, 200, map[string]any{"new": true, "username": accounts.CleanUsername(who.Username)})
			return
		}
		if acc, err = s.Accounts.JoinFromProvider(in.Username, who.Issuer, who.Subject); err != nil {
			s.flows.put(in.Ticket, fl) // to try another name
			s.refuse(w, err)
			return
		}
		slog.Info("a new account from the provider", "username", acc.Username)
	} else if err != nil {
		s.oops(w, err)
		return
	}
	s.signIn(w, r, acc, in.where)
}

func (s *Server) unlink(w http.ResponseWriter, r *http.Request) {
	acc := account(r)
	if !acc.Password {
		fail(w, 409, "no_password")
		return
	}
	s.done(w, s.Accounts.Unlink(acc.ID))
}

func (s *Server) setProviderJoins(w http.ResponseWriter, r *http.Request) {
	var in struct {
		On bool `json:"on"`
	}
	if !read(w, r, &in) {
		return
	}
	s.done(w, s.Accounts.SetProviderJoins(in.On))
}
