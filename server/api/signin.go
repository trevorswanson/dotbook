package api

import (
	"context"
	"crypto/pbkdf2"
	"crypto/sha256"
	"crypto/subtle"
	"encoding/json"
	"errors"
	"log/slog"
	"net/http"
	"strconv"
	"strings"
	"time"

	"dotbook/accounts"
	"dotbook/passkey"
	"dotbook/store"
)

// hash is slow on purpose. It takes a few hundredths of a second.
func (s *Server) hash(password string) []byte {
	key, err := pbkdf2.Key(sha256.New, password, s.salt, 200_000, 32)
	if err != nil {
		panic(err) // only for a key length that can't be made
	}
	return key
}

func (s *Server) isServerPassword(p string) bool {
	return s.password != nil && subtle.ConstantTimeCompare(s.hash(p), s.password) == 1
}

// read takes JSON only: a form on another site can't send it without a preflight request.
func read(w http.ResponseWriter, r *http.Request, in any) bool {
	if !strings.HasPrefix(r.Header.Get("Content-Type"), "application/json") {
		fail(w, 415, "json_only")
		return false
	}
	if json.NewDecoder(http.MaxBytesReader(w, r.Body, 4096)).Decode(in) != nil {
		fail(w, 400, "bad_request")
		return false
	}
	return true
}

// guard runs check, which tells whether a password or code is right, and answers the request when it isn't.
func (s *Server) guard(w http.ResponseWriter, r *http.Request, account string, check func() bool) bool {
	from := client(r)
	ok, wait := s.limit.try(from, account, time.Now(), check)
	if wait > 0 {
		w.Header().Set("Retry-After", strconv.Itoa(int(wait.Seconds())+1))
		fail(w, 429, "too_many_tries")
		return false
	}
	if !ok {
		slog.Warn("sign-in failed", "from", from)
		fail(w, 401, "wrong_password")
	}
	return ok
}

// refuse answers for errors from the accounts package.
func (s *Server) refuse(w http.ResponseWriter, err error) {
	switch {
	case errors.Is(err, accounts.ErrTaken):
		fail(w, 409, "taken")
	case errors.Is(err, accounts.ErrInvalid):
		fail(w, 400, "bad_login")
	case errors.Is(err, accounts.ErrNone):
		fail(w, 401, "wrong_code")
	case errors.Is(err, accounts.ErrLockNeeded):
		fail(w, 409, "lock_needed")
	case errors.Is(err, accounts.ErrShelved):
		fail(w, 409, "shelved")
	default:
		s.oops(w, err)
	}
}

// about tells an app that isn't signed in what to ask for.
func (s *Server) about(w http.ResponseWriter, r *http.Request) {
	_, unclaimed := s.Accounts.Unclaimed()
	passkeys := "" // where they work, once someone has one
	if site, ok := passkey.SiteOf(s.URL); ok && s.Accounts.AnyPasskeys() {
		passkeys = site.Origin
	}
	reply(w, 200, map[string]any{"claimed": !unclaimed, "passkeys": passkeys, "open": s.open(), "mail": s.Mail != nil, "provider": s.ProviderName, "version": s.Version, "protocol": Protocol})
}

func (s *Server) kdf(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Username string `json:"username"`
	}
	if !read(w, r, &in) {
		return
	}
	k, err := s.Accounts.KDF(in.Username)
	if err != nil {
		s.oops(w, err)
		return
	}
	reply(w, 200, map[string]any{"kdf": k})
}

// where says which device signs in, and whether it is a browser.
type where struct {
	Device string `json:"device"`
	Cookie bool   `json:"cookie"`
}

func (s *Server) login(w http.ResponseWriter, r *http.Request) {
	var in struct {
		where
		Username string `json:"username"`
		Secret   string `json:"secret"`
		Password string `json:"password"` // from apps that don't know about accounts
	}
	if !read(w, r, &in) {
		return
	}
	var acc accounts.Account
	if in.Username == "" {
		// Until the first account is claimed, the server's password signs in to it, as it did before there were accounts.
		first, unclaimed := s.Accounts.Unclaimed()
		if !unclaimed {
			fail(w, 401, "username_needed")
			return
		}
		if !s.guard(w, r, "", func() bool { return s.isServerPassword(in.Password) }) {
			return
		}
		acc = first
	} else if !s.guard(w, r, accounts.CleanUsername(in.Username), func() (ok bool) {
		acc, ok = s.Accounts.Check(in.Username, in.Secret)
		return ok
	}) {
		return
	}
	s.signIn(w, r, acc, in.where)
}

func (s *Server) signIn(w http.ResponseWriter, r *http.Request, acc accounts.Account, on where) {
	s.signInWith(w, r, acc, on, map[string]any{})
}

// signInWith adds the usual answer to out.
func (s *Server) signInWith(w http.ResponseWriter, r *http.Request, acc accounts.Account, on where, out map[string]any) {
	if acc.Disabled {
		fail(w, 403, "disabled")
		return
	}
	if acc.Leaves > 0 {
		s.leaving(w, acc.ID, acc.Leaves)
		return
	}
	d, token, err := s.Accounts.AddDevice(acc.ID, on.Device)
	if err != nil {
		s.oops(w, err)
		return
	}
	out["account"], out["device"], out["now"] = acc, d, time.Now().UnixMilli()
	if on.Cookie {
		setCookie(w, r, token, 400*24*3600)
	} else {
		out["token"] = token
	}
	reply(w, 200, out)
}

// claim gives the first account a username and password. The server's password shows that this is the owner.
func (s *Server) claim(w http.ResponseWriter, r *http.Request) {
	var in struct {
		where
		accounts.Login
		Username string `json:"username"`
		Password string `json:"password"`
	}
	if !read(w, r, &in) {
		return
	}
	first, unclaimed := s.Accounts.Unclaimed()
	if !unclaimed {
		fail(w, 409, "claimed")
		return
	}
	if !s.guard(w, r, "", func() bool { return s.isServerPassword(in.Password) }) {
		return
	}
	acc, err := s.Accounts.Claim(in.Username, in.Login)
	if errors.Is(err, accounts.ErrTaken) {
		fail(w, 409, "claimed")
		return
	}
	if err != nil {
		s.refuse(w, err)
		return
	}
	slog.Info("the first account was claimed", "username", acc.Username)
	// A device that is signed in to it already doesn't need another token.
	if who, d, ok := s.session(r); ok && who.ID == first.ID {
		reply(w, 200, map[string]any{"account": acc, "device": d, "now": time.Now().UnixMilli()})
		return
	}
	s.signIn(w, r, acc, in.where)
}

func (s *Server) changePassword(w http.ResponseWriter, r *http.Request) {
	var in struct {
		accounts.Login
		Lock    string `json:"lock"` // the journal's key, when the password opens that too
		Current string `json:"current"`
		Keep    bool   `json:"keep"` // leaves other devices signed in
	}
	if !read(w, r, &in) {
		return
	}
	acc := account(r)
	if acc.Username == "" {
		fail(w, 409, "not_claimed")
		return
	}
	if !s.guard(w, r, acc.Username, func() bool { _, ok := s.Accounts.Check(acc.Username, in.Current); return ok }) {
		return
	}
	if err := s.Accounts.SetLogin(acc.ID, in.Login, in.Lock, device(r).ID, in.Keep); err != nil {
		s.refuse(w, err)
		return
	}
	reply(w, 200, map[string]any{"ok": true})
}

// checkPassword is for the app to know that a password is right before it goes on to something longer.
func (s *Server) checkPassword(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Current string `json:"current"`
	}
	if !read(w, r, &in) {
		return
	}
	acc := account(r)
	if s.guard(w, r, acc.Username, func() bool { _, ok := s.Accounts.Check(acc.Username, in.Current); return ok }) {
		reply(w, 200, map[string]any{"ok": true})
	}
}

func (s *Server) resetCheck(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Code string `json:"code"`
	}
	if !read(w, r, &in) {
		return
	}
	acc, err := s.Accounts.ByCode(in.Code)
	if err != nil {
		s.refuse(w, err)
		return
	}
	reply(w, 200, map[string]any{"username": acc.Username, "sealed": acc.Sealed})
}

func (s *Server) reset(w http.ResponseWriter, r *http.Request) {
	var in struct {
		where
		accounts.Login
		Code string `json:"code"`
	}
	if !read(w, r, &in) {
		return
	}
	acc, err := s.Accounts.Reset(in.Code, in.Login)
	if err != nil {
		s.refuse(w, err)
		return
	}
	s.signIn(w, r, acc, in.where)
}

func setCookie(w http.ResponseWriter, r *http.Request, token string, maxAge int) {
	http.SetCookie(w, &http.Cookie{Name: cookie, Value: token, Path: "/", HttpOnly: true, SameSite: http.SameSiteStrictMode,
		Secure: r.TLS != nil || r.Header.Get("X-Forwarded-Proto") == "https", MaxAge: maxAge})
}

// ---- who is asking ----

type (
	accountKey struct{}
	deviceKey  struct{}
	journalKey struct{}
)

func account(r *http.Request) accounts.Account {
	return r.Context().Value(accountKey{}).(accounts.Account)
}
func device(r *http.Request) accounts.Device {
	return r.Context().Value(deviceKey{}).(accounts.Device)
}
func journalOf(r *http.Request) *store.Store { return r.Context().Value(journalKey{}).(*store.Store) }

func (s *Server) session(r *http.Request) (accounts.Account, accounts.Device, bool) {
	token, bearer := strings.CutPrefix(r.Header.Get("Authorization"), "Bearer ")
	if !bearer {
		c, err := r.Cookie(cookie)
		// A page on another site can't add this header, so a stray cookie alone does nothing.
		if err != nil || r.Header.Get("X-Dotbook") == "" {
			return accounts.Account{}, accounts.Device{}, false
		}
		token = c.Value
	}
	return s.Accounts.ByToken(token)
}

func (s *Server) auth(next http.HandlerFunc) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		acc, d, ok := s.session(r)
		if !ok {
			fail(w, 401, "sign_in")
			return
		}
		ctx := context.WithValue(r.Context(), accountKey{}, acc)
		next(w, r.WithContext(context.WithValue(ctx, deviceKey{}, d)))
	}
}

// journal is auth for requests that need the account's journal.
func (s *Server) journal(next http.HandlerFunc) http.HandlerFunc {
	return s.auth(func(w http.ResponseWriter, r *http.Request) {
		acc := account(r)
		if acc.Sealed && !device(r).Open {
			fail(w, 422, "sealed") // until the device shows that it has the key. Older apps know the same answer
			return
		}
		s.withJournal(w, r, acc.Journal, next)
	})
}

func (s *Server) withJournal(w http.ResponseWriter, r *http.Request, id string, next http.HandlerFunc) {
	acc := account(r)
	if !s.busy.enter(acc.ID) {
		w.Header().Set("Retry-After", "5")
		fail(w, 429, "too_many_requests")
		return
	}
	defer s.busy.leave(acc.ID)
	st, done, err := s.Journals.Use(id)
	if err != nil {
		s.oops(w, err)
		return
	}
	defer done()
	// It may have been replaced since the request came in, and then this is an empty one.
	if now, _, ok := s.session(r); !ok || now.Journal != id && !s.Accounts.Moving(acc.ID, id) {
		fail(w, 409, "moved")
		return
	}
	next(w, r.WithContext(context.WithValue(r.Context(), journalKey{}, st)))
}

func (s *Server) logout(w http.ResponseWriter, r *http.Request) {
	if err := s.Accounts.RemoveDevice(account(r).ID, device(r).ID); err != nil {
		s.oops(w, err)
		return
	}
	setCookie(w, r, "", -1)
	reply(w, 200, map[string]any{"ok": true})
}

func (s *Server) me(w http.ResponseWriter, r *http.Request) {
	reply(w, 200, map[string]any{"account": account(r), "device": device(r), "version": s.Version, "protocol": Protocol, "now": time.Now().UnixMilli()})
}

func (s *Server) devices(w http.ResponseWriter, r *http.Request) {
	list, err := s.Accounts.Devices(account(r).ID)
	if err != nil {
		s.oops(w, err)
		return
	}
	reply(w, 200, map[string]any{"devices": list, "this": device(r).ID})
}

func (s *Server) removeDevice(w http.ResponseWriter, r *http.Request) {
	if err := s.Accounts.RemoveDevice(account(r).ID, r.PathValue("id")); err != nil {
		s.oops(w, err)
		return
	}
	reply(w, 200, map[string]any{"ok": true})
}
