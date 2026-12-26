package api

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"io"
	"net/http"
	"net/http/httptest"
	"net/url"
	"strings"
	"testing"

	"dotbook/sso"
)

// someone is a provider where everybody who has a code is who the code says.
type someone struct{}

func (someone) Start(_ context.Context, state, _, _ string) (string, error) {
	return "https://id.example.com/?state=" + url.QueryEscape(state), nil
}
func (someone) Finish(_ context.Context, code, _, _ string) (sso.Person, error) {
	if code == "bad" {
		return sso.Person{}, errors.New("bad code")
	}
	if code == "outsider" {
		return sso.Person{}, sso.ErrNotMember
	}
	return sso.Person{Issuer: "https://id.example.com", Subject: code, Username: code}, nil
}

// browser keeps cookies by hand, and doesn't follow redirects.
type browser struct {
	t       *testing.T
	url     string
	cookies map[string]string
	token   string
}

func (b *browser) do(method, path string, body any) (int, map[string]any, *http.Response, string) {
	b.t.Helper()
	raw, _ := json.Marshal(body)
	req, _ := http.NewRequest(method, b.url+path, strings.NewReader(string(raw)))
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("X-Dotbook", "1")
	if b.token != "" {
		req.Header.Set("Authorization", "Bearer "+b.token)
	}
	for k, v := range b.cookies {
		req.AddCookie(&http.Cookie{Name: k, Value: v})
	}
	res, err := http.DefaultTransport.RoundTrip(req)
	if err != nil {
		b.t.Fatal(err)
	}
	defer res.Body.Close()
	for _, c := range res.Cookies() {
		b.cookies[c.Name] = c.Value
	}
	text, _ := io.ReadAll(res.Body)
	var out map[string]any
	json.Unmarshal(text, &out)
	return res.StatusCode, out, res, string(text)
}

func (b *browser) start(body map[string]any) string {
	b.t.Helper()
	code, out, _, _ := b.do("POST", "/api/provider/start", body)
	if code != 200 {
		b.t.Fatal(code, out)
	}
	u, _ := url.Parse(out["url"].(string))
	return u.Query().Get("state")
}

// back returns what the browser brings the app after signing in as who.
func (b *browser) back(state, who string) url.Values {
	b.t.Helper()
	_, _, res, _ := b.do("GET", "/api/provider/callback?code="+who+"&state="+url.QueryEscape(state), nil)
	_, result, ok := strings.Cut(res.Header.Get("Location"), "https://journal.example.com/provider#")
	if !ok {
		b.t.Fatal(res.StatusCode, res.Header)
	}
	v, _ := url.ParseQuery(result)
	return v
}

func startProvider(t *testing.T) (*httptest.Server, func() *browser) {
	srv, _ := startWith(t)
	srv.Config.Handler.(*Server).Provider = someone{}
	return srv, func() *browser { return &browser{t: t, url: srv.URL, cookies: map[string]string{}} }
}

func TestSignInAtTheProvider(t *testing.T) {
	srv, open := startProvider(t)
	admin := claimed(t, srv)

	b := open()
	ticket := b.back(b.start(nil), "dana").Get("ticket")
	code, out, _, _ := b.do("POST", "/api/provider/finish", map[string]any{"ticket": ticket})
	expect(t, "new people have to wait for the admin", code, 403, out, "provider_no_account")
	call(t, "POST", srv.URL+"/api/admin/provider", admin, map[string]any{"on": true})

	ticket = b.back(b.start(nil), "dana").Get("ticket")
	code, out, _, _ = open().do("POST", "/api/provider/finish", map[string]any{"ticket": ticket})
	expect(t, "a ticket in another browser", code, 401, out, "wrong_code")

	ticket = b.back(b.start(nil), "dana").Get("ticket")
	_, out, _, _ = b.do("POST", "/api/provider/finish", map[string]any{"ticket": ticket})
	if out["new"] != true || out["username"] != "dana" {
		t.Fatal(out)
	}
	code, out, _, _ = b.do("POST", "/api/provider/finish", map[string]any{"ticket": ticket, "username": "robin"})
	expect(t, "a name that is taken", code, 409, out, "taken")
	code, out, _, _ = b.do("POST", "/api/provider/finish", map[string]any{"ticket": ticket, "username": "dana", "cookie": true})
	expect(t, "join", code, 200, out, "")
	if _, out, _, _ := b.do("GET", "/api/me", nil); out["account"].(map[string]any)["password"] != false || out["account"].(map[string]any)["linked"] != true {
		t.Fatal(out)
	}
	code, out, _, _ = b.do("POST", "/api/provider/finish", map[string]any{"ticket": ticket})
	expect(t, "a ticket works twice", code, 401, out, "wrong_code")
	code, out, _, _ = b.do("DELETE", "/api/provider/link", nil)
	expect(t, "the only way in", code, 409, out, "no_password")

	// Nobody signs in to an account without a password, and asking about it looks like any other name.
	for _, secret := range []string{"", strings.Repeat("0", 64)} {
		code, out, _ = call(t, "POST", srv.URL+"/api/login", "", map[string]any{"username": "dana", "secret": secret})
		expect(t, "no password", code, 401, out, "wrong_password")
	}
	if code, out, _ := call(t, "POST", srv.URL+"/api/kdf", "", map[string]any{"username": "dana"}); code != 200 {
		t.Fatal(code, out)
	}

	// The second time goes straight in.
	other := open()
	ticket = other.back(other.start(nil), "dana").Get("ticket")
	code, out, _, _ = other.do("POST", "/api/provider/finish", map[string]any{"ticket": ticket})
	if code != 200 || out["account"].(map[string]any)["username"] != "dana" {
		t.Fatal(code, out)
	}
}

func TestMembersOfTheGroupJoin(t *testing.T) {
	srv, open := startProvider(t)
	srv.Config.Handler.(*Server).ProviderGroup = "dotbook_users"
	admin := claimed(t, srv)
	b := open()
	if got := b.back(b.start(nil), "outsider"); got.Get("error") != "group" || got.Get("ticket") != "" {
		t.Fatal(got)
	}
	ticket := b.back(b.start(nil), "dana").Get("ticket")
	code, out, _, _ := b.do("POST", "/api/provider/finish", map[string]any{"ticket": ticket, "username": "dana"})
	expect(t, "join without the admin", code, 200, out, "")
	if _, out, _ := call(t, "GET", srv.URL+"/api/admin", admin, nil); out["providerGroup"] != "dotbook_users" {
		t.Fatal(out)
	}
}

func TestLinkTheProvider(t *testing.T) {
	srv, open := startProvider(t)
	robin := claimed(t, srv)
	b := open()
	code, out, _, _ := b.do("POST", "/api/provider/start", map[string]any{"link": true})
	expect(t, "link without being signed in", code, 401, out, "sign_in")
	b.token = robin
	code, out, _, _ = b.do("POST", "/api/provider/start", map[string]any{"link": true, "current": strings.Repeat("9", 64)})
	expect(t, "link without the password", code, 401, out, "wrong_password")
	link := func() (int, map[string]any) {
		ticket := b.back(b.start(map[string]any{"link": true, "current": strings.Repeat("1", 64)}), "sub-1").Get("ticket")
		code, out, _, _ := b.do("POST", "/api/provider/finish", map[string]any{"ticket": ticket})
		return code, out
	}
	if code, out := link(); code != 200 || out["linked"] != true {
		t.Fatal(code, out)
	}
	code, out = link()
	expect(t, "a second link", code, 409, out, "taken")

	other := open()
	ticket := other.back(other.start(nil), "sub-1").Get("ticket")
	if code, out, _, _ := other.do("POST", "/api/provider/finish", map[string]any{"ticket": ticket}); code != 200 || out["account"].(map[string]any)["username"] != "robin" {
		t.Fatal(code, out)
	}
	call(t, "DELETE", srv.URL+"/api/provider/link", robin, nil)
	ticket = other.back(other.start(nil), "sub-1").Get("ticket")
	code, out, _, _ = other.do("POST", "/api/provider/finish", map[string]any{"ticket": ticket})
	expect(t, "after the link is removed", code, 403, out, "provider_no_account")
}

func TestABrowserThatDidNotStartTheSignIn(t *testing.T) {
	srv, open := startProvider(t)
	claimed(t, srv)
	// Someone sends a person the end of their own sign-in, to get them to write in the wrong journal.
	mallory, victim := open(), open()
	if got := victim.back(mallory.start(nil), "mallory"); got.Get("error") != "expired" || got.Get("ticket") != "" {
		t.Fatal(got)
	}
	b := open()
	state := b.start(nil)
	if got := b.back(state, "bad"); got.Get("error") != "failed" {
		t.Fatal(got)
	}
	if got := b.back(state, "dana"); got.Get("error") != "expired" {
		t.Fatal("a state works twice:", got)
	}
	_, _, res, _ := b.do("GET", "/api/provider/callback?error=access_denied&state="+url.QueryEscape(b.start(nil)), nil)
	if !strings.HasSuffix(res.Header.Get("Location"), "/provider#error=denied") {
		t.Fatal(res.Header)
	}
}

func TestSignInAtTheProviderFromAndroid(t *testing.T) {
	srv, open := startProvider(t)
	claimed(t, srv)
	acc := srv.Config.Handler.(*Server).Accounts
	if _, err := acc.JoinFromProvider("dana", "https://id.example.com", "dana"); err != nil {
		t.Fatal(err)
	}
	const app, proof = "io.github.trevorswanson.dotbook", "only the app knows this"
	sum := sha256.Sum256([]byte(proof))
	b := open()
	code, out, _, _ := b.do("POST", "/api/provider/start", map[string]any{"app": "evil.example.com", "challenge": hex.EncodeToString(sum[:])})
	expect(t, "another app", code, 400, out, "bad_request")
	for _, try := range []struct {
		proof string
		want  int
	}{{"a guess", 401}, {proof, 200}} {
		state := b.start(map[string]any{"app": app, "challenge": hex.EncodeToString(sum[:])})
		_, _, _, text := open().do("GET", "/api/provider/callback?code=dana&state="+url.QueryEscape(state), nil)
		_, rest, ok := strings.Cut(text, `<a href="`+app+`:/provider?ticket=`)
		if !ok {
			t.Fatal(text)
		}
		ticket, _, _ := strings.Cut(rest, `"`)
		code, out, _, _ := b.do("POST", "/api/provider/finish", map[string]any{"ticket": ticket, "proof": try.proof})
		expect(t, "with "+try.proof, code, try.want, out, "")
		if code == 200 && out["token"] == nil {
			t.Fatal(out)
		}
	}
}
