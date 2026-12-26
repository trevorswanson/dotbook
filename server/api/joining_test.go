package api

import (
	"net/http/httptest"
	"regexp"
	"strings"
	"testing"
	"time"

	"dotbook/accounts"
	"dotbook/store"
)

func claimed(t *testing.T, srv *httptest.Server) string {
	t.Helper()
	code, out, _ := call(t, "POST", srv.URL+"/api/claim", "", with("1", map[string]any{"username": "robin", "password": pass}))
	if code != 200 {
		t.Fatal(code, out)
	}
	return out["token"].(string)
}

func expect(t *testing.T, what string, code, want int, out map[string]any, reason string) {
	t.Helper()
	if code != want || reason != "" && out["error"] != reason {
		t.Fatalf("%s: got %d %v, want %d %s", what, code, out, want, reason)
	}
}

func link(t *testing.T, l letters, to, page string) string {
	t.Helper()
	select {
	case m := <-l:
		found := regexp.MustCompile(`https://journal\.example\.com/` + page + `#([0-9a-f]{32})\n`).FindStringSubmatch(m.body)
		if m.to != to || found == nil {
			t.Fatal("not the mail that was expected:", m)
		}
		return found[1]
	case <-time.After(3 * time.Second):
		t.Fatal("no mail came")
	}
	return ""
}

func quiet(t *testing.T, l letters) {
	t.Helper()
	select {
	case m := <-l:
		t.Fatal("a mail went out:", m)
	case <-time.After(50 * time.Millisecond):
	}
}

func TestInvites(t *testing.T) {
	srv := start(t)
	admin := claimed(t, srv)
	_, out, _ := call(t, "POST", srv.URL+"/api/admin/invites", admin, map[string]any{"note": "For Dana"})
	code := out["code"].(string)
	status, out, _ := call(t, "POST", srv.URL+"/api/join", "", with("2", map[string]any{"code": code, "username": "Robin"}))
	expect(t, "a name that is taken", status, 409, out, "taken")
	status, out, _ = call(t, "POST", srv.URL+"/api/join", "", with("2", map[string]any{"code": code, "username": "Dana", "device": "Phone"}))
	expect(t, "join", status, 200, out, "")
	dana := out["token"].(string)
	if who := out["account"].(map[string]any); who["admin"] != false || who["username"] != "dana" {
		t.Fatal(who)
	}
	status, out, _ = call(t, "POST", srv.URL+"/api/join", "", with("3", map[string]any{"code": code, "username": "third"}))
	expect(t, "an invite works twice", status, 401, out, "wrong_code")

	for _, path := range []string{"GET /api/admin", "POST /api/admin/invites", "POST /api/admin/registration"} {
		method, path, _ := strings.Cut(path, " ")
		status, out, _ = call(t, method, srv.URL+path, dana, map[string]any{})
		expect(t, "dana is no admin at "+path, status, 403, out, "not_admin")
	}

	_, out, _ = call(t, "POST", srv.URL+"/api/admin/invites", admin, map[string]any{})
	call(t, "DELETE", srv.URL+"/api/admin/invites/"+out["invite"].(map[string]any)["id"].(string), admin, nil)
	status, out, _ = call(t, "POST", srv.URL+"/api/join/check", "", map[string]any{"code": out["code"]})
	expect(t, "a withdrawn invite", status, 401, out, "wrong_code")
}

func TestTheAdminManagesAccounts(t *testing.T) {
	srv, acc := startWith(t)
	admin := claimed(t, srv)
	who, err := acc.Add("dana", accounts.Login{KDF: with("2", nil)["kdf"].(accounts.KDF), Secret: strings.Repeat("2", 64)})
	if err != nil {
		t.Fatal(err)
	}
	signIn := func() (int, map[string]any) {
		code, out, _ := call(t, "POST", srv.URL+"/api/login", "", map[string]any{"username": "dana", "secret": strings.Repeat("2", 64)})
		return code, out
	}
	_, out := signIn()
	dana := out["token"].(string)
	ts := store.MakeStamp(time.Now().UnixMilli(), 0, "phone")
	secret := map[string]any{"id": "a", "type": "item", "f": map[string]any{"text": map[string]any{"v": "Private", "ts": ts, "base": ""}}}
	call(t, "POST", srv.URL+"/api/sync", dana, map[string]any{"changes": []any{secret}})

	_, out, _ = call(t, "GET", srv.URL+"/api/admin", admin, nil)
	list := out["accounts"].([]any)
	if row := list[1].(map[string]any); len(list) != 2 || row["username"] != "dana" || row["size"].(float64) <= 0 || row["seen"].(float64) <= 0 {
		t.Fatal(out)
	}

	of := srv.URL + "/api/admin/accounts/" + who.ID
	call(t, "POST", of+"/disabled", admin, map[string]any{"disabled": true})
	code, out, _ := call(t, "POST", srv.URL+"/api/sync", dana, map[string]any{})
	expect(t, "a disabled account syncs", code, 401, out, "sign_in")
	code, out = signIn()
	expect(t, "a disabled account signs in", code, 403, out, "disabled")
	call(t, "POST", of+"/disabled", admin, map[string]any{"disabled": false})
	if code, out, _ := call(t, "POST", srv.URL+"/api/sync", dana, map[string]any{}); code != 200 || len(out["records"].([]any)) != 1 {
		t.Fatal("its device goes on where it was:", code, out)
	}

	change := map[string]any{"changes": []any{secret}}
	call(t, "POST", of+"/room", admin, map[string]any{"room": 1000})
	code, out, _ = call(t, "POST", srv.URL+"/api/sync", dana, change)
	expect(t, "a journal that is full", code, 413, out, "full")
	if code, _, _ := call(t, "POST", srv.URL+"/api/sync", dana, map[string]any{}); code != 200 {
		t.Fatal("a full journal can still be read:", code)
	}
	call(t, "POST", of+"/room", admin, map[string]any{"room": 0})
	code, out, _ = call(t, "POST", srv.URL+"/api/sync", dana, change)
	expect(t, "no limit", code, 200, out, "")

	_, out, _ = call(t, "POST", of+"/reset", admin, nil)
	code, out, _ = call(t, "POST", srv.URL+"/api/reset", "", with("3", map[string]any{"code": out["code"]}))
	expect(t, "the admin's reset link", code, 200, out, "")

	me, _ := acc.Find("robin")
	for _, what := range []string{"POST /reset", "POST /disabled", "DELETE "} {
		method, path, _ := strings.Cut(what, " ")
		code, out, _ = call(t, method, srv.URL+"/api/admin/accounts/"+me.ID+path, admin, map[string]any{"disabled": true})
		expect(t, "an admin's own account", code, 404, out, "no_account")
	}

	if code, _, _ := call(t, "DELETE", of, admin, nil); code != 200 {
		t.Fatal(code)
	}
	code, out = signIn()
	expect(t, "a deleted account signs in", code, 401, out, "wrong_password")
	if _, out, _ := call(t, "GET", srv.URL+"/api/admin", admin, nil); len(out["accounts"].([]any)) != 1 {
		t.Fatal(out)
	}
}

func TestOpenRegistration(t *testing.T) {
	srv, acc, mails := startMailing(t)
	admin := claimed(t, srv)
	code, out, _ := call(t, "POST", srv.URL+"/api/register", "", map[string]any{"email": "dana@example.com"})
	expect(t, "it starts closed", code, 403, out, "registration_off")
	call(t, "POST", srv.URL+"/api/admin/registration", admin, map[string]any{"open": true})
	if _, out, _ := call(t, "GET", srv.URL+"/api/server", "", nil); out["open"] != true {
		t.Fatal(out)
	}
	code, out, _ = call(t, "POST", srv.URL+"/api/register", "", map[string]any{"email": "dana@example.com\r\nBcc: x@example.com"})
	expect(t, "a header in an address", code, 400, out, "bad_email")
	call(t, "POST", srv.URL+"/api/register", "", map[string]any{"email": "Dana@Example.com"})
	join := link(t, mails, "dana@example.com", "join")
	call(t, "POST", srv.URL+"/api/register", "", map[string]any{"email": "dana@example.com"})
	second := link(t, mails, "dana@example.com", "join")
	code, out, _ = call(t, "POST", srv.URL+"/api/join", "", with("2", map[string]any{"code": join, "username": "dana"}))
	expect(t, "join", code, 200, out, "")
	if who, ok := acc.Find("dana@example.com"); !ok || who.Username != "dana" {
		t.Fatal(who, ok)
	}
	code, out, _ = call(t, "POST", srv.URL+"/api/join", "", with("2", map[string]any{"code": second, "username": "dana2"}))
	expect(t, "two accounts with one address", code, 401, out, "wrong_code")

	// The answer is the same for an address that has an account. Only its owner reads that it does.
	code, out, _ = call(t, "POST", srv.URL+"/api/register", "", map[string]any{"email": "dana@example.com"})
	expect(t, "an address with an account", code, 200, out, "")
	if m := <-mails; !strings.Contains(m.body, "The username is dana") || strings.Contains(m.body, "#") {
		t.Fatal(m)
	}
	for range 2 {
		call(t, "POST", srv.URL+"/api/register", "", map[string]any{"email": "dana@example.com"})
		<-mails
	}
	code, out, _ = call(t, "POST", srv.URL+"/api/register", "", map[string]any{"email": "dana@example.com"})
	expect(t, "a sixth mail in an hour", code, 429, out, "too_many_tries")

	call(t, "POST", srv.URL+"/api/register", "", map[string]any{"email": "late@example.com"})
	late := link(t, mails, "late@example.com", "join")
	call(t, "POST", srv.URL+"/api/admin/registration", admin, map[string]any{"open": false})
	code, out, _ = call(t, "POST", srv.URL+"/api/join", "", with("2", map[string]any{"code": late, "username": "late"}))
	expect(t, "closed since the mail", code, 403, out, "registration_off")
}

func TestEmailAndForgottenPassword(t *testing.T) {
	srv, _, mails := startMailing(t)
	robin := claimed(t, srv)
	old := strings.Repeat("1", 64)
	forgot := func(name string) {
		t.Helper()
		code, out, _ := call(t, "POST", srv.URL+"/api/forgot", "", map[string]any{"name": name})
		expect(t, "forgot "+name, code, 200, out, "")
	}
	forgot("robin") // has no address yet
	quiet(t, mails)

	code, out, _ := call(t, "POST", srv.URL+"/api/email", robin, map[string]any{"email": "robin@example.com", "current": strings.Repeat("9", 64)})
	expect(t, "an address without the password", code, 401, out, "wrong_password")
	code, out, _ = call(t, "POST", srv.URL+"/api/email", robin, map[string]any{"email": "robin@example.com", "current": old})
	expect(t, "set the address", code, 200, out, "")
	confirm := link(t, mails, "robin@example.com", "email")
	forgot("robin@example.com") // isn't confirmed yet
	quiet(t, mails)
	code, out, _ = call(t, "POST", srv.URL+"/api/email/confirm", "", map[string]any{"code": confirm})
	expect(t, "confirm", code, 200, out, "")
	if _, out, _ := call(t, "GET", srv.URL+"/api/me", robin, nil); out["account"].(map[string]any)["email"] != "robin@example.com" {
		t.Fatal(out)
	}
	code, out, _ = call(t, "POST", srv.URL+"/api/email/confirm", "", map[string]any{"code": confirm})
	expect(t, "confirm twice", code, 401, out, "wrong_code")

	forgot("nobody")
	quiet(t, mails)
	forgot("robin")
	reset := link(t, mails, "robin@example.com", "reset")
	code, out, _ = call(t, "POST", srv.URL+"/api/reset", "", with("2", map[string]any{"code": reset}))
	expect(t, "reset", code, 200, out, "")
	robin = out["token"].(string)

	// Removing the address ends the links that were sent there.
	forgot("robin")
	reset = link(t, mails, "robin@example.com", "reset")
	call(t, "POST", srv.URL+"/api/email", robin, map[string]any{"email": "", "current": strings.Repeat("2", 64)})
	code, out, _ = call(t, "POST", srv.URL+"/api/reset", "", with("3", map[string]any{"code": reset}))
	expect(t, "a link to an address that was removed", code, 401, out, "wrong_code")
	forgot("robin@example.com")
	quiet(t, mails)
}
