package sso

import (
	"context"
	"crypto"
	"crypto/rand"
	"crypto/rsa"
	"crypto/sha256"
	"encoding/base64"
	"encoding/json"
	"maps"
	"math/big"
	"net/http"
	"net/http/httptest"
	"net/url"
	"strings"
	"testing"
	"time"
)

var b64 = base64.RawURLEncoding.EncodeToString

// idp plays a provider. It gives out one token, for whatever claims a test wants.
type idp struct {
	*httptest.Server
	key       *rsa.PrivateKey
	claims    map[string]any
	challenge string
	scopes    []string
	info      map[string]any // what it says when asked. Nothing for a provider that can't be asked
}

func startIDP(t *testing.T) *idp {
	t.Helper()
	key, err := rsa.GenerateKey(rand.Reader, 2048)
	if err != nil {
		t.Fatal(err)
	}
	p := &idp{key: key}
	send := func(w http.ResponseWriter, v any) {
		w.Header().Set("Content-Type", "application/json")
		json.NewEncoder(w).Encode(v)
	}
	mux := http.NewServeMux()
	mux.HandleFunc("/.well-known/openid-configuration", func(w http.ResponseWriter, _ *http.Request) {
		about := map[string]any{"issuer": p.URL, "authorization_endpoint": p.URL + "/authorize", "token_endpoint": p.URL + "/token", "jwks_uri": p.URL + "/keys",
			"id_token_signing_alg_values_supported": []string{"RS256"}, "scopes_supported": p.scopes}
		if p.info != nil {
			about["userinfo_endpoint"] = p.URL + "/userinfo"
		}
		send(w, about)
	})
	mux.HandleFunc("/userinfo", func(w http.ResponseWriter, _ *http.Request) { send(w, p.info) })
	mux.HandleFunc("/keys", func(w http.ResponseWriter, _ *http.Request) {
		send(w, map[string]any{"keys": []any{map[string]any{"kty": "RSA", "alg": "RS256", "use": "sig", "kid": "1",
			"n": b64(key.N.Bytes()), "e": b64(big.NewInt(int64(key.E)).Bytes())}}})
	})
	mux.HandleFunc("/token", func(w http.ResponseWriter, r *http.Request) {
		sum := sha256.Sum256([]byte(r.FormValue("code_verifier")))
		if r.FormValue("code") != "good" || b64(sum[:]) != p.challenge {
			w.WriteHeader(400)
			send(w, map[string]any{"error": "invalid_grant"})
			return
		}
		body, _ := json.Marshal(p.claims)
		text := b64([]byte(`{"alg":"RS256","kid":"1"}`)) + "." + b64(body)
		h := sha256.Sum256([]byte(text))
		sig, _ := rsa.SignPKCS1v15(rand.Reader, key, crypto.SHA256, h[:])
		send(w, map[string]any{"access_token": "x", "token_type": "Bearer", "id_token": text + "." + b64(sig)})
	})
	p.Server = httptest.NewServer(mux)
	t.Cleanup(p.Close)
	return p
}

func TestSignIn(t *testing.T) {
	idp := startIDP(t)
	ctx := context.Background()
	p := New(idp.URL, "dotbook", "secret", "https://journal.example.com/api/provider/callback")
	verifier := strings.Repeat("v", 43)
	page, err := p.Start(ctx, "the state", "the nonce", verifier)
	if err != nil {
		t.Fatal(err)
	}
	u, _ := url.Parse(page)
	q := u.Query()
	if q.Get("state") != "the state" || q.Get("nonce") != "the nonce" || q.Get("redirect_uri") != "https://journal.example.com/api/provider/callback" ||
		q.Get("code_challenge_method") != "S256" || !strings.Contains(q.Get("scope"), "openid") {
		t.Fatal(page)
	}
	idp.challenge = q.Get("code_challenge")
	good := func() map[string]any {
		return map[string]any{"iss": idp.URL, "aud": "dotbook", "sub": "42", "exp": time.Now().Add(time.Minute).Unix(), "iat": time.Now().Unix(),
			"nonce": "the nonce", "email": "Dana@example.com"}
	}
	idp.claims = good()
	who, err := p.Finish(ctx, "good", "the nonce", verifier)
	if err != nil || who != (Person{idp.URL, "42", "Dana"}) {
		t.Fatal(who, err)
	}
	if _, err := p.Finish(ctx, "bad", "the nonce", verifier); err == nil {
		t.Error("a wrong code passes")
	}
	if _, err := p.Finish(ctx, "good", "the nonce", strings.Repeat("w", 43)); err == nil {
		t.Error("a wrong verifier passes")
	}
	for name, v := range map[string]any{"nonce": "another", "aud": "another app", "iss": "https://evil.example.com", "exp": time.Now().Add(-time.Hour).Unix()} {
		idp.claims = good()
		idp.claims[name] = v
		if _, err := p.Finish(ctx, "good", "the nonce", verifier); err == nil {
			t.Errorf("a token with %s %v passes", name, v)
		}
	}
}

func TestProviderThatIsDownAtFirst(t *testing.T) {
	idp := startIDP(t)
	up := false
	front := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if !up {
			w.WriteHeader(503)
			return
		}
		idp.Config.Handler.ServeHTTP(w, r)
	}))
	defer front.Close()
	idp.URL = front.URL
	p := New(front.URL, "dotbook", "secret", "https://journal.example.com/cb")
	if _, err := p.Start(context.Background(), "s", "n", "v"); err == nil {
		t.Fatal("it isn't there yet")
	}
	up = true
	if _, err := p.Start(context.Background(), "s", "n", "v"); err != nil {
		t.Fatal(err)
	}
}

func TestGroup(t *testing.T) {
	type claims = map[string]any
	in, out := []string{"staff", "dotbook_users"}, []string{"staff", "dotbook_users_old"}
	for name, c := range map[string]struct {
		token, info claims
		want        string // the username, or empty when they are turned away
	}{
		"in the token":             {claims{"groups": in, "preferred_username": "dana"}, nil, "dana"},
		"one name, with a slash":   {claims{"groups": "/dotbook_users", "preferred_username": "dana"}, nil, "dana"},
		"only when asked":          {claims{}, claims{"sub": "42", "groups": in, "preferred_username": "dana"}, "dana"},
		"in another group":         {claims{"groups": out, "preferred_username": "dana"}, nil, ""},
		"no groups anywhere":       {claims{}, claims{"sub": "42", "preferred_username": "dana"}, ""},
		"the token goes first":     {claims{"groups": out}, claims{"sub": "42", "groups": in}, ""},
		"an answer about another":  {claims{}, claims{"sub": "43", "groups": in}, ""},
		"something else entirely":  {claims{"groups": claims{"dotbook_users": true}}, nil, ""},
		"an empty list of nothing": {claims{"groups": []string{}}, nil, ""},
	} {
		t.Run(name, func(t *testing.T) {
			idp := startIDP(t)
			idp.scopes, idp.info = []string{"openid", "groups"}, c.info
			p := New(idp.URL, "dotbook", "secret", "https://journal.example.com/cb")
			p.OnlyGroup("dotbook_users", "groups")
			verifier := strings.Repeat("v", 43)
			page, err := p.Start(context.Background(), "s", "n", verifier)
			if err != nil {
				t.Fatal(err)
			}
			u, _ := url.Parse(page)
			if u.Query().Get("scope") != "openid profile groups" {
				t.Fatal(page)
			}
			idp.challenge = u.Query().Get("code_challenge")
			idp.claims = claims{"iss": idp.URL, "aud": "dotbook", "sub": "42", "exp": time.Now().Add(time.Minute).Unix(), "nonce": "n"}
			maps.Copy(idp.claims, c.token)
			who, err := p.Finish(context.Background(), "good", "n", verifier)
			if who.Username != c.want || (err == nil) != (c.want != "") {
				t.Fatal(who, err)
			}
		})
	}
}

func TestNoScopeThatTheProviderDoesNotKnow(t *testing.T) {
	idp := startIDP(t)
	p := New(idp.URL, "dotbook", "secret", "https://journal.example.com/cb")
	p.OnlyGroup("dotbook_users", "groups")
	if page, err := p.Start(context.Background(), "s", "n", "v"); err != nil || strings.Contains(page, "groups") {
		t.Fatal(page, err)
	}
}
