package api

import (
	"bytes"
	"context"
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"testing/fstest"
	"time"

	"dotbook/accounts"
	"dotbook/store"
)

const pass = "correct horse battery"

func start(t *testing.T) *httptest.Server {
	srv, _ := startWith(t)
	return srv
}

type letter struct{ to, subject, body string }

// letters are the mails that a test server sends.
type letters chan letter

func (l letters) Send(_ context.Context, to, subject, body string) error {
	l <- letter{to, subject, body}
	return nil
}

func startWith(t *testing.T) (*httptest.Server, *accounts.Accounts) {
	t.Helper()
	srv, acc, _ := startMailing(t)
	return srv, acc
}

func startMailing(t *testing.T) (*httptest.Server, *accounts.Accounts, letters) {
	t.Helper()
	outbox := make(letters, 20)
	dir := t.TempDir()
	acc, err := accounts.Open(dir)
	if err != nil {
		t.Fatal(err)
	}
	journals := accounts.NewJournals(dir)
	first, done, err := journals.Use(accounts.FirstJournal)
	if err != nil {
		t.Fatal(err)
	}
	if err := acc.Begin(first); err != nil {
		t.Fatal(err)
	}
	done()
	web := fstest.MapFS{"index.html": {Data: []byte("<app>")}, "assets/a.js": {Data: []byte("1")}}
	srv := httptest.NewServer(New(Config{Accounts: acc, Journals: journals, Password: pass, Version: "test", Web: web, Changed: func(string) {}, Mail: outbox, URL: "https://journal.example.com"}))
	t.Cleanup(func() { srv.Close(); journals.Close(); acc.Close() })
	return srv, acc, outbox
}

func call(t *testing.T, method, url, token string, body any) (int, map[string]any, *http.Response) {
	t.Helper()
	raw, _ := json.Marshal(body)
	req, _ := http.NewRequest(method, url, bytes.NewReader(raw))
	req.Header.Set("Content-Type", "application/json")
	if token != "" {
		req.Header.Set("Authorization", "Bearer "+token)
	}
	res, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	defer res.Body.Close()
	b, _ := io.ReadAll(res.Body)
	var out map[string]any
	json.Unmarshal(b, &out)
	return res.StatusCode, out, res
}

func signIn(t *testing.T, srv *httptest.Server) string {
	t.Helper()
	code, out, _ := call(t, "POST", srv.URL+"/api/login", "", map[string]any{"password": pass, "device": "Phone"})
	if code != 200 {
		t.Fatal(code, out)
	}
	return out["token"].(string)
}

func TestSignInAndRevoke(t *testing.T) {
	srv := start(t)
	if code, _, _ := call(t, "POST", srv.URL+"/api/sync", "", nil); code != 401 {
		t.Fatal("open without a token:", code)
	}
	a, b := signIn(t, srv), signIn(t, srv)
	_, me, _ := call(t, "GET", srv.URL+"/api/me", b, nil)
	id := me["device"].(map[string]any)["id"].(string)
	if code, _, _ := call(t, "DELETE", srv.URL+"/api/devices/"+id, a, nil); code != 200 {
		t.Fatal(code)
	}
	if code, _, _ := call(t, "GET", srv.URL+"/api/me", b, nil); code != 401 {
		t.Fatal("a removed device still gets in:", code)
	}
}

func TestGuessingIsSlowedDown(t *testing.T) {
	srv := start(t)
	last := 0
	for range 7 {
		last, _, _ = call(t, "POST", srv.URL+"/api/login", "", map[string]any{"password": "nope"})
	}
	if last != 429 {
		t.Fatal("got", last)
	}
}

func TestCookieNeedsTheHeader(t *testing.T) {
	srv := start(t)
	_, out, res := call(t, "POST", srv.URL+"/api/login", "", map[string]any{"password": pass, "cookie": true})
	if out["token"] != nil {
		t.Fatal("the browser shouldn't see the token")
	}
	c := res.Cookies()[0]
	if !c.HttpOnly || c.SameSite != http.SameSiteStrictMode {
		t.Fatal("weak cookie")
	}
	for header, want := range map[string]int{"": 401, "1": 200} {
		req, _ := http.NewRequest("GET", srv.URL+"/api/me", nil)
		req.AddCookie(c)
		if header != "" {
			req.Header.Set("X-Dotbook", header)
		}
		r, err := http.DefaultClient.Do(req)
		if err != nil || r.StatusCode != want {
			t.Fatal(header, r.StatusCode, err)
		}
	}
}

func TestSyncWaitAndReset(t *testing.T) {
	srv := start(t)
	token := signIn(t, srv)
	_, first, _ := call(t, "POST", srv.URL+"/api/sync", token, map[string]any{"protocol": 1, "cursor": 0})

	woke := make(chan float64)
	go func() {
		_, out, _ := call(t, "GET", srv.URL+"/api/wait?cursor=0", token, nil)
		woke <- out["cursor"].(float64)
	}()
	time.Sleep(50 * time.Millisecond)
	ts := store.MakeStamp(time.Now().UnixMilli(), 0, "phone")
	change := map[string]any{"id": "a", "type": "item", "f": map[string]any{"text": map[string]any{"v": "Hi", "ts": ts, "base": ""}, "from_the_future": map[string]any{"v": 1, "ts": ts}}}
	code, out, _ := call(t, "POST", srv.URL+"/api/sync", token, map[string]any{"protocol": 1, "epoch": first["epoch"], "cursor": 0, "changes": []any{change}})
	recs := out["records"].([]any)
	if code != 200 || len(recs) != 1 {
		t.Fatal(code, out)
	}
	if f := recs[0].(map[string]any)["f"].(map[string]any); f["from_the_future"] == nil {
		t.Fatal("fields the server doesn't know must be passed on")
	}
	select {
	case c := <-woke:
		if c != 1 {
			t.Fatal(c)
		}
	case <-time.After(2 * time.Second):
		t.Fatal("wait didn't wake")
	}
	for name, body := range map[string]map[string]any{
		"other epoch": {"epoch": "other", "cursor": 1}, "cursor from the future": {"epoch": out["epoch"], "cursor": 99}} {
		if _, r, _ := call(t, "POST", srv.URL+"/api/sync", token, body); r["reset"] != true {
			t.Fatal(name, r)
		}
	}
	late := map[string]any{"id": "b", "type": "item", "f": map[string]any{"text": map[string]any{"v": "x", "ts": store.MakeStamp(time.Now().Add(time.Hour).UnixMilli(), 0, "phone")}}}
	if code, r, _ := call(t, "POST", srv.URL+"/api/sync", token, map[string]any{"changes": []any{late}}); code != 409 || r["now"] == nil {
		t.Fatal(code, r)
	}
}

func TestStaticFiles(t *testing.T) {
	srv := start(t)
	for p, want := range map[string]int{"/": 200, "/month/2026-12": 200, "/assets/a.js": 200, "/assets/gone.js": 404, "/api/nothing": 404} {
		res, err := http.Get(srv.URL + p)
		if err != nil || res.StatusCode != want {
			t.Fatal(p, res.StatusCode, err)
		}
	}
}

func TestSealedSync(t *testing.T) {
	srv, _ := startWith(t)
	robin := claimed(t, srv)
	sync := func(sealed bool, changes ...any) (int, map[string]any) {
		code, out, _ := call(t, "POST", srv.URL+"/api/sync", robin, map[string]any{"sealed": sealed, "changes": changes})
		return code, out
	}
	ts := store.MakeStamp(time.Now().UnixMilli(), 0, "node1")
	item := map[string]any{"id": "r1", "type": "x", "f": map[string]any{"f1": map[string]any{"v": "1" + strings.Repeat("A", 60), "ts": ts}}}
	if code, out := sync(true, item); code != 200 || len(out["records"].([]any)) != 1 {
		t.Fatal(code, out)
	}
	code, out := sync(false)
	expect(t, "an app that doesn't know about encryption", code, 422, out, "sealed")

	srv, _ = startWith(t)
	robin = claimed(t, srv)
	if code, out := sync(false, map[string]any{"id": "a", "type": "item", "f": map[string]any{"text": map[string]any{"v": "Hi", "ts": ts}}}); code != 200 {
		t.Fatal(code, out)
	}
	code, out = sync(true, item)
	expect(t, "a journal that isn't encrypted", code, 422, out, "not_sealed")
}
