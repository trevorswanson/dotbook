// Package api serves the sync protocol, sign-in and the browser app.
package api

import (
	"context"
	"crypto/rand"
	"encoding/json"
	"errors"
	"fmt"
	"io/fs"
	"log/slog"
	"net/http"
	"path"
	"strconv"
	"strings"
	"time"

	"dotbook/accounts"
	"dotbook/store"
)

const (
	Protocol  = 1
	cookie    = "dotbook"
	maxBody   = 16 << 20
	waitLimit = 25 * time.Second
)

// Config is what the server is made of.
type Config struct {
	Accounts *accounts.Accounts
	Journals *accounts.Journals
	Password string // proves who may claim the first account. Empty once that is done
	Version  string
	Web      fs.FS
	Changed  func(journal string)
	Mail     Mailer   // nil without a mail server
	URL      string   // where people open the web app. Set when Mail or Provider is
	Provider Provider // nil without one
	// ProviderName is for the button.
	ProviderName string
	// ProviderGroup is the group whose members get an account by signing in there. Without one, the admin chooses whether
	// everyone at the provider does.
	ProviderGroup string
}

type Mailer interface {
	Send(ctx context.Context, to, subject, body string) error
}

type Server struct {
	Config
	salt       []byte
	password   []byte // hashed, and only kept in memory
	mux        *http.ServeMux
	limit      limiter
	mails      quota
	busy       busy
	flows      flows
	challenges flows // for passkeys
	left       flows // for accounts that were deleted
}

func New(c Config) *Server {
	s := &Server{Config: c, salt: make([]byte, 16), mux: http.NewServeMux(), limit: newLimiter(), busy: busy{open: map[string]int{}}, flows: flows{byID: map[string]flow{}}, challenges: flows{byID: map[string]flow{}}, left: flows{byID: map[string]flow{}}}
	rand.Read(s.salt)
	if c.Password != "" {
		s.password = s.hash(c.Password)
	}
	s.mux.HandleFunc("GET /healthz", s.health)
	s.mux.HandleFunc("GET /api/server", s.about)
	s.mux.HandleFunc("POST /api/kdf", s.kdf)
	s.mux.HandleFunc("POST /api/login", s.login)
	s.mux.HandleFunc("POST /api/claim", s.claim)
	s.mux.HandleFunc("POST /api/reset/check", s.resetCheck)
	s.mux.HandleFunc("POST /api/reset", s.reset)
	s.mux.HandleFunc("POST /api/provider/start", s.providerStart)
	s.mux.HandleFunc("GET /api/provider/callback", s.providerCallback)
	s.mux.HandleFunc("POST /api/provider/finish", s.providerFinish)
	s.mux.HandleFunc("DELETE /api/provider/link", s.auth(s.unlink))
	s.mux.HandleFunc("POST /api/passkey/start", s.passkeyStart)
	s.mux.HandleFunc("POST /api/passkey/finish", s.passkeyFinish)
	s.mux.HandleFunc("GET /api/passkeys", s.auth(s.passkeys))
	s.mux.HandleFunc("POST /api/passkeys/new", s.auth(s.passkeyNew))
	s.mux.HandleFunc("POST /api/passkeys", s.auth(s.addPasskey))
	s.mux.HandleFunc("POST /api/passkeys/{id}/lock", s.auth(s.setPasskeyLock))
	s.mux.HandleFunc("DELETE /api/passkeys/{id}", s.auth(s.removePasskey))
	s.mux.HandleFunc("POST /api/forgot", s.forgot)
	s.mux.HandleFunc("POST /api/register", s.register)
	s.mux.HandleFunc("POST /api/join/check", s.joinCheck)
	s.mux.HandleFunc("POST /api/join", s.join)
	s.mux.HandleFunc("POST /api/email/confirm", s.confirmEmail)
	s.mux.HandleFunc("POST /api/email", s.auth(s.setEmail))
	s.mux.HandleFunc("GET /api/admin", s.admin(s.overview))
	s.mux.HandleFunc("POST /api/admin/registration", s.admin(s.setOpen))
	s.mux.HandleFunc("POST /api/admin/provider", s.admin(s.setProviderJoins))
	s.mux.HandleFunc("POST /api/admin/invites", s.admin(s.invite))
	s.mux.HandleFunc("DELETE /api/admin/invites/{id}", s.admin(s.removeInvite))
	s.mux.HandleFunc("POST /api/admin/accounts/{id}/reset", s.other(s.resetOther))
	s.mux.HandleFunc("POST /api/admin/accounts/{id}/disabled", s.other(s.disable))
	s.mux.HandleFunc("POST /api/admin/accounts/{id}/room", s.other(s.setRoom))
	s.mux.HandleFunc("DELETE /api/admin/accounts/{id}", s.other(s.removeAccount))
	s.mux.HandleFunc("POST /api/password", s.auth(s.changePassword))
	s.mux.HandleFunc("POST /api/password/check", s.auth(s.checkPassword))
	s.mux.HandleFunc("POST /api/leave", s.auth(s.leave))
	s.mux.HandleFunc("POST /api/stay", s.stay)
	s.mux.HandleFunc("POST /api/logout", s.auth(s.logout))
	s.mux.HandleFunc("GET /api/me", s.auth(s.me))
	s.mux.HandleFunc("GET /api/key", s.auth(s.keyInfo))
	s.mux.HandleFunc("POST /api/key", s.auth(s.openKey))
	s.mux.HandleFunc("POST /api/key/proof", s.auth(s.proveKey))
	s.mux.HandleFunc("POST /api/key/lock", s.auth(s.setLock))
	s.mux.HandleFunc("POST /api/key/recovery", s.auth(s.setRecovery))
	s.mux.HandleFunc("POST /api/recover", s.recoverKey)
	s.mux.HandleFunc("POST /api/recover/finish", s.recoverAccount)
	s.mux.HandleFunc("POST /api/shelf", s.auth(s.shelve))
	s.mux.HandleFunc("POST /api/shelf/key", s.auth(s.openShelved))
	s.mux.HandleFunc("POST /api/shelf/restore", s.auth(s.unshelve))
	s.mux.HandleFunc("POST /api/move", s.auth(s.startMove))
	s.mux.HandleFunc("POST /api/move/{journal}/sync", s.auth(s.fillMove))
	s.mux.HandleFunc("POST /api/move/{journal}/finish", s.auth(s.finishMove))
	s.mux.HandleFunc("POST /api/sync", s.journal(s.sync))
	s.mux.HandleFunc("GET /api/wait", s.journal(s.wait))
	s.mux.HandleFunc("GET /api/devices", s.auth(s.devices))
	s.mux.HandleFunc("DELETE /api/devices/{id}", s.auth(s.removeDevice))
	s.mux.HandleFunc("GET /api/export", s.journal(s.export))
	s.mux.HandleFunc("/api/", func(w http.ResponseWriter, r *http.Request) { fail(w, 404, "not_found") })
	s.mux.Handle("/", static(c.Web))
	return s
}

func (s *Server) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	h := w.Header()
	// WebAssembly is for Argon2, which makes the sign-in secret from the password in the browser.
	h.Set("Content-Security-Policy", "default-src 'self'; script-src 'self' 'wasm-unsafe-eval'; img-src 'self' data:; frame-ancestors 'none'; base-uri 'none'; form-action 'self'")
	h.Set("X-Content-Type-Options", "nosniff")
	h.Set("Referrer-Policy", "no-referrer")
	s.mux.ServeHTTP(w, r)
}

func reply(w http.ResponseWriter, code int, v any) {
	w.Header().Set("Content-Type", "application/json")
	w.Header().Set("Cache-Control", "no-store")
	w.WriteHeader(code)
	json.NewEncoder(w).Encode(v)
}

func fail(w http.ResponseWriter, code int, reason string) {
	reply(w, code, map[string]any{"error": reason, "now": time.Now().UnixMilli()})
}

func (s *Server) health(w http.ResponseWriter, r *http.Request) {
	if err := s.Accounts.Ping(); err != nil {
		fail(w, 503, "database")
		return
	}
	reply(w, 200, map[string]any{"ok": true, "version": s.Version, "protocol": Protocol})
}

// ---- sync ----

type syncRequest struct {
	Protocol int            `json:"protocol"`
	Epoch    string         `json:"epoch"`
	Cursor   int64          `json:"cursor"`
	Changes  []store.Change `json:"changes"`
	Sealed   bool           `json:"sealed"` // the device encrypts, and takes nothing that isn't
	Proof    string         `json:"proof"`  // made from the key that it encrypts with. Older apps leave it out
}

type wireRecord struct {
	ID     string            `json:"id"`
	Type   string            `json:"type"`
	Fields map[string][2]any `json:"f"`
}

type syncResponse struct {
	Epoch   string       `json:"epoch"`
	Now     int64        `json:"now"`
	Cursor  int64        `json:"cursor"`
	More    bool         `json:"more"`
	Reset   bool         `json:"reset"`
	Proven  bool         `json:"proven"` // the device has the key that this journal has now
	Records []wireRecord `json:"records"`
}

func (s *Server) sync(w http.ResponseWriter, r *http.Request) {
	var in syncRequest
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, maxBody)).Decode(&in); err != nil {
		var big *http.MaxBytesError
		if errors.As(err, &big) {
			fail(w, 413, "too_large")
			return
		}
		fail(w, 400, "bad_request")
		return
	}
	if len(in.Changes) > store.MaxPush {
		fail(w, 413, "too_large")
		return
	}
	journal := journalOf(r)
	st := journal.State()
	// Only a new journal that is being filled becomes encrypted. A server that was set up from nothing has no copy of the key.
	if in.Sealed && !st.Sealed && st.Cursor == 0 && r.PathValue("journal") != "" {
		if err := journal.Seal(); err != nil && !errors.Is(err, store.ErrNotSealed) {
			s.oops(w, err)
			return
		}
		st = journal.State()
	}
	// Apps from before encryption keep what they have until they are updated.
	if in.Sealed != st.Sealed {
		fail(w, 422, map[bool]string{true: "sealed", false: "not_sealed"}[st.Sealed])
		return
	}
	// A device that has shown a key may still have an older one in another tab, or in a sync that was under way when the key
	// was replaced. What that sends could never be read again.
	proven := false
	if in.Sealed && in.Proof != "" && r.PathValue("journal") == "" {
		if proven = s.Accounts.IsKey(account(r).ID, in.Proof); !proven {
			fail(w, 422, "sealed")
			return
		}
	}
	out := syncResponse{Epoch: st.Epoch, Now: time.Now().UnixMilli(), Proven: proven, Records: []wireRecord{}}
	if (in.Epoch != "" && in.Epoch != st.Epoch) || in.Cursor > st.Cursor {
		out.Reset = true // a restored or replaced database: the device starts again and sends everything
		reply(w, 200, out)
		return
	}
	if room := account(r).Room; room > 0 && len(in.Changes) > 0 {
		size, err := journal.Size()
		if err != nil {
			s.oops(w, err)
			return
		}
		if size > room {
			fail(w, 413, "full")
			return
		}
	}
	push := journal.Push
	if r.PathValue("journal") != "" {
		push = journal.Fill
	}
	if err := push(in.Changes); err != nil {
		var bad store.BadChange
		switch {
		case errors.Is(err, store.ErrClock):
			fail(w, 409, "clock")
		case errors.Is(err, store.ErrMoved):
			fail(w, 409, "moved")
		case errors.As(err, &bad):
			slog.Warn("refused a push", "device", device(r).Name, "reason", bad.Reason)
			fail(w, 422, bad.Reason)
		default:
			s.oops(w, err)
		}
		return
	}
	recs, next, more, err := journal.Since(in.Cursor)
	if err != nil {
		s.oops(w, err)
		return
	}
	out.Cursor, out.More = next, more
	for _, rec := range recs {
		f := make(map[string][2]any, len(rec.Fields))
		for k, v := range rec.Fields {
			f[k] = [2]any{v.V, v.TS}
		}
		out.Records = append(out.Records, wireRecord{rec.ID, rec.Type, f})
	}
	if len(in.Changes) > 0 {
		s.Changed(account(r).Journal)
	}
	reply(w, 200, out)
}

func (s *Server) wait(w http.ResponseWriter, r *http.Request) {
	cursor, err := strconv.ParseInt(r.URL.Query().Get("cursor"), 10, 64)
	if err != nil {
		fail(w, 400, "bad_request")
		return
	}
	// Another journal in the place of the one that the device knows is news, whatever its cursor.
	if epoch := r.URL.Query().Get("epoch"); epoch != "" && epoch != journalOf(r).State().Epoch {
		reply(w, 200, map[string]any{"cursor": -1})
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), waitLimit)
	defer cancel()
	reply(w, 200, map[string]any{"cursor": journalOf(r).Wait(ctx, cursor)})
}

func (s *Server) export(w http.ResponseWriter, r *http.Request) {
	recs, err := journalOf(r).All()
	if err != nil {
		s.oops(w, err)
		return
	}
	w.Header().Set("Content-Disposition", fmt.Sprintf(`attachment; filename="dotbook-%s.json"`, time.Now().UTC().Format("2006-01-02")))
	reply(w, 200, map[string]any{"format": 1, "records": recs})
}

func (s *Server) oops(w http.ResponseWriter, err error) {
	slog.Error("request failed", "error", err)
	fail(w, 500, "server")
}

// ---- browser app ----

func static(web fs.FS) http.Handler {
	files := http.FileServerFS(web)
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Method != http.MethodGet && r.Method != http.MethodHead {
			fail(w, 405, "method")
			return
		}
		name := strings.TrimPrefix(path.Clean(r.URL.Path), "/")
		info, err := fs.Stat(web, name)
		if name == "" || err != nil || info.IsDir() {
			if path.Ext(name) != "" { // a missing file, not a page of the app
				http.NotFound(w, r)
				return
			}
			r.URL.Path = "/"
			name = "index.html"
		}
		if strings.HasPrefix(name, "assets/") {
			w.Header().Set("Cache-Control", "public, max-age=31536000, immutable")
		} else {
			w.Header().Set("Cache-Control", "no-cache")
		}
		files.ServeHTTP(w, r)
	})
}
