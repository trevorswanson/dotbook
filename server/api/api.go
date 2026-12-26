// Package api serves the sync protocol, sign-in and the browser app.
package api

import (
	"context"
	"crypto/pbkdf2"
	"crypto/rand"
	"crypto/sha256"
	"crypto/subtle"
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

	"dotbook/store"
)

const (
	Protocol  = 1
	cookie    = "dotbook"
	maxBody   = 16 << 20
	waitLimit = 25 * time.Second
)

type Server struct {
	store    *store.Store
	salt     []byte
	password []byte // hashed, and only kept in memory
	version  string
	changed  func()
	mux      *http.ServeMux
	limit    limiter
}

func New(st *store.Store, password, version string, web fs.FS, changed func()) *Server {
	s := &Server{store: st, salt: make([]byte, 16), version: version, changed: changed, mux: http.NewServeMux(),
		limit: limiter{from: map[string]*tries{}}}
	rand.Read(s.salt)
	s.password = s.hash(password)
	s.mux.HandleFunc("GET /healthz", s.health)
	s.mux.HandleFunc("POST /api/login", s.login)
	s.mux.HandleFunc("POST /api/logout", s.auth(s.logout))
	s.mux.HandleFunc("GET /api/me", s.auth(s.me))
	s.mux.HandleFunc("POST /api/sync", s.auth(s.sync))
	s.mux.HandleFunc("GET /api/wait", s.auth(s.wait))
	s.mux.HandleFunc("GET /api/devices", s.auth(s.devices))
	s.mux.HandleFunc("DELETE /api/devices/{id}", s.auth(s.removeDevice))
	s.mux.HandleFunc("GET /api/export", s.auth(s.export))
	s.mux.HandleFunc("/api/", func(w http.ResponseWriter, r *http.Request) { fail(w, 404, "not_found") })
	s.mux.Handle("/", static(web))
	return s
}

func (s *Server) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	h := w.Header()
	h.Set("Content-Security-Policy", "default-src 'self'; img-src 'self' data:; frame-ancestors 'none'; base-uri 'none'; form-action 'self'")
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
	if _, _, _, err := s.store.Since(s.store.State().Cursor); err != nil {
		fail(w, 503, "database")
		return
	}
	reply(w, 200, map[string]any{"ok": true, "version": s.version, "protocol": Protocol})
}

// ---- sign-in ----

// hash is slow on purpose. It takes a few hundredths of a second.
func (s *Server) hash(password string) []byte {
	key, err := pbkdf2.Key(sha256.New, password, s.salt, 200_000, 32)
	if err != nil {
		panic(err) // only for a key length that can't be made
	}
	return key
}

func (s *Server) login(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Password string `json:"password"`
		Device   string `json:"device"`
		Cookie   bool   `json:"cookie"`
	}
	// JSON only: a form on another site can't send it without a preflight request.
	if !strings.HasPrefix(r.Header.Get("Content-Type"), "application/json") {
		fail(w, 415, "json_only")
		return
	}
	if json.NewDecoder(http.MaxBytesReader(w, r.Body, 4096)).Decode(&in) != nil {
		fail(w, 400, "bad_request")
		return
	}
	from := client(r)
	ok, wait := s.limit.try(from, time.Now(), func() bool {
		return subtle.ConstantTimeCompare(s.hash(in.Password), s.password) == 1
	})
	if wait > 0 {
		w.Header().Set("Retry-After", strconv.Itoa(int(wait.Seconds())+1))
		fail(w, 429, "too_many_tries")
		return
	}
	if !ok {
		slog.Warn("sign-in failed", "from", from)
		fail(w, 401, "wrong_password")
		return
	}
	d, token, err := s.store.AddDevice(in.Device)
	if err != nil {
		s.oops(w, err)
		return
	}
	out := map[string]any{"device": d, "now": time.Now().UnixMilli()}
	if in.Cookie {
		setCookie(w, r, token, 400*24*3600)
	} else {
		out["token"] = token
	}
	reply(w, 200, out)
}

func setCookie(w http.ResponseWriter, r *http.Request, token string, maxAge int) {
	http.SetCookie(w, &http.Cookie{Name: cookie, Value: token, Path: "/", HttpOnly: true, SameSite: http.SameSiteStrictMode,
		Secure: r.TLS != nil || r.Header.Get("X-Forwarded-Proto") == "https", MaxAge: maxAge})
}

type deviceKey struct{}

func (s *Server) auth(next http.HandlerFunc) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		token, bearer := strings.CutPrefix(r.Header.Get("Authorization"), "Bearer ")
		if !bearer {
			c, err := r.Cookie(cookie)
			// A page on another site can't add this header, so a stray cookie alone does nothing.
			if err != nil || r.Header.Get("X-Dotbook") == "" {
				fail(w, 401, "sign_in")
				return
			}
			token = c.Value
		}
		d, ok := s.store.DeviceByToken(token)
		if !ok {
			fail(w, 401, "sign_in")
			return
		}
		next(w, r.WithContext(context.WithValue(r.Context(), deviceKey{}, d)))
	}
}

func device(r *http.Request) store.Device { return r.Context().Value(deviceKey{}).(store.Device) }

func (s *Server) logout(w http.ResponseWriter, r *http.Request) {
	if err := s.store.RemoveDevice(device(r).ID); err != nil {
		s.oops(w, err)
		return
	}
	setCookie(w, r, "", -1)
	reply(w, 200, map[string]any{"ok": true})
}

func (s *Server) me(w http.ResponseWriter, r *http.Request) {
	reply(w, 200, map[string]any{"device": device(r), "version": s.version, "protocol": Protocol, "now": time.Now().UnixMilli()})
}

func (s *Server) devices(w http.ResponseWriter, r *http.Request) {
	list, err := s.store.Devices()
	if err != nil {
		s.oops(w, err)
		return
	}
	reply(w, 200, map[string]any{"devices": list, "this": device(r).ID})
}

func (s *Server) removeDevice(w http.ResponseWriter, r *http.Request) {
	if err := s.store.RemoveDevice(r.PathValue("id")); err != nil {
		s.oops(w, err)
		return
	}
	reply(w, 200, map[string]any{"ok": true})
}

// ---- sync ----

type syncRequest struct {
	Protocol int            `json:"protocol"`
	Epoch    string         `json:"epoch"`
	Cursor   int64          `json:"cursor"`
	Changes  []store.Change `json:"changes"`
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
	st := s.store.State()
	out := syncResponse{Epoch: st.Epoch, Now: time.Now().UnixMilli(), Records: []wireRecord{}}
	if (in.Epoch != "" && in.Epoch != st.Epoch) || in.Cursor > st.Cursor {
		out.Reset = true // a restored or replaced database: the device starts again and sends everything
		reply(w, 200, out)
		return
	}
	if err := s.store.Push(in.Changes); err != nil {
		var bad store.BadChange
		switch {
		case errors.Is(err, store.ErrClock):
			fail(w, 409, "clock")
		case errors.As(err, &bad):
			slog.Warn("refused a push", "device", device(r).Name, "reason", bad.Reason)
			fail(w, 422, bad.Reason)
		default:
			s.oops(w, err)
		}
		return
	}
	recs, next, more, err := s.store.Since(in.Cursor)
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
		s.changed()
	}
	reply(w, 200, out)
}

func (s *Server) wait(w http.ResponseWriter, r *http.Request) {
	cursor, err := strconv.ParseInt(r.URL.Query().Get("cursor"), 10, 64)
	if err != nil {
		fail(w, 400, "bad_request")
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), waitLimit)
	defer cancel()
	reply(w, 200, map[string]any{"cursor": s.store.Wait(ctx, cursor)})
}

func (s *Server) export(w http.ResponseWriter, r *http.Request) {
	recs, err := s.store.All()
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
