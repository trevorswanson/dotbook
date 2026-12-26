package api

import (
	"strings"
	"testing"
	"time"

	"dotbook/accounts"
	"dotbook/store"
)

func with(c string, more map[string]any) map[string]any {
	out := map[string]any{"kdf": accounts.KDF{Alg: "argon2id", Memory: 65536, Passes: 3, Lanes: 1, Salt: strings.Repeat("ab", 16)}, "secret": strings.Repeat(c, 64)}
	for k, v := range more {
		out[k] = v
	}
	return out
}

func TestClaimTheFirstAccount(t *testing.T) {
	srv := start(t)
	old := signIn(t, srv) // an app from before there were accounts
	if _, out, _ := call(t, "GET", srv.URL+"/api/server", "", nil); out["claimed"] != false {
		t.Fatal(out)
	}
	if code, _, _ := call(t, "POST", srv.URL+"/api/claim", "", with("1", map[string]any{"username": "mallory", "password": "a guess"})); code != 401 {
		t.Fatal("claimed without the server's password:", code)
	}
	code, out, _ := call(t, "POST", srv.URL+"/api/claim", old, with("1", map[string]any{"username": "Trevor", "password": pass}))
	if code != 200 || out["token"] != nil || out["account"].(map[string]any)["username"] != "trevor" {
		t.Fatal("a device that was signed in stays as it is:", code, out)
	}
	if _, out, _ := call(t, "GET", srv.URL+"/api/me", old, nil); out["account"].(map[string]any)["username"] != "trevor" {
		t.Fatal(out)
	}
	if code, _, _ := call(t, "POST", srv.URL+"/api/claim", "", with("2", map[string]any{"username": "mallory", "password": pass})); code != 409 {
		t.Fatal("claimed twice:", code)
	}
	if code, out, _ := call(t, "POST", srv.URL+"/api/login", "", map[string]any{"password": pass}); code != 401 || out["error"] != "username_needed" {
		t.Fatal("the server's password still signs in:", code, out)
	}
	if code, out, _ := call(t, "POST", srv.URL+"/api/login", "", map[string]any{"username": "trevor", "secret": strings.Repeat("1", 64)}); code != 200 || out["token"] == nil {
		t.Fatal(code, out)
	}
	if code, _, _ := call(t, "POST", srv.URL+"/api/login", "", map[string]any{"username": "trevor", "secret": strings.Repeat("2", 64)}); code != 401 {
		t.Fatal("a wrong password signs in:", code)
	}
}

func TestEachAccountSyncsItsOwnJournal(t *testing.T) {
	srv, acc := startWith(t)
	first := signIn(t, srv)
	dana, err := acc.Add("dana", accounts.Login{KDF: with("2", nil)["kdf"].(accounts.KDF), Secret: strings.Repeat("2", 64)})
	if err != nil {
		t.Fatal(err)
	}
	d, second, _ := acc.AddDevice(dana.ID, "Phone")
	ts := store.MakeStamp(time.Now().UnixMilli(), 0, "phone")
	change := map[string]any{"id": "a", "type": "item", "f": map[string]any{"text": map[string]any{"v": "Private", "ts": ts, "base": ""}}}
	if code, out, _ := call(t, "POST", srv.URL+"/api/sync", first, map[string]any{"changes": []any{change}}); code != 200 {
		t.Fatal(code, out)
	}
	_, out, _ := call(t, "POST", srv.URL+"/api/sync", second, map[string]any{})
	if out["cursor"] != 0.0 || len(out["records"].([]any)) != 0 {
		t.Fatal("dana reads", out)
	}
	if _, out, _ := call(t, "GET", srv.URL+"/api/export", second, nil); out["records"] != nil {
		t.Fatal("dana exports", out)
	}
	call(t, "DELETE", srv.URL+"/api/devices/"+d.ID, first, nil)
	if code, _, _ := call(t, "GET", srv.URL+"/api/me", second, nil); code != 200 {
		t.Fatal("one account signed out another's device")
	}
}

func TestChangeAndResetThePassword(t *testing.T) {
	srv, acc := startWith(t)
	_, out, _ := call(t, "POST", srv.URL+"/api/claim", "", with("1", map[string]any{"username": "trevor", "password": pass}))
	phone := out["token"].(string)
	if code, _, _ := call(t, "POST", srv.URL+"/api/password", phone, with("2", map[string]any{"current": strings.Repeat("9", 64)})); code != 401 {
		t.Fatal("changed without the old one:", code)
	}
	if code, out, _ := call(t, "POST", srv.URL+"/api/password", phone, with("2", map[string]any{"current": strings.Repeat("1", 64)})); code != 200 {
		t.Fatal(code, out)
	}
	reset, err := acc.ResetCode("trevor", accounts.CodeLasts)
	if err != nil {
		t.Fatal(err)
	}
	if _, out, _ := call(t, "POST", srv.URL+"/api/reset/check", "", map[string]any{"code": reset}); out["username"] != "trevor" {
		t.Fatal(out)
	}
	code, out, _ := call(t, "POST", srv.URL+"/api/reset", "", with("3", map[string]any{"code": reset, "device": "New phone"}))
	if code != 200 || out["token"] == nil {
		t.Fatal(code, out)
	}
	if code, _, _ := call(t, "GET", srv.URL+"/api/me", phone, nil); code != 401 {
		t.Fatal("the old phone is still signed in")
	}
	if code, _, _ := call(t, "POST", srv.URL+"/api/reset", "", with("4", map[string]any{"code": reset})); code != 401 {
		t.Fatal("a code works twice")
	}
}
