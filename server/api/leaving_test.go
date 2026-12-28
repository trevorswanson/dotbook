package api

import (
	"strings"
	"testing"
	"time"

	"dotbook/store"
)

func TestDeletingAnAccount(t *testing.T) {
	srv, acc := startWith(t)
	admin := claimed(t, srv)
	journals := srv.Config.Handler.(*Server).Journals
	code, out, _ := call(t, "POST", srv.URL+"/api/leave", admin, map[string]any{"current": one("1")})
	expect(t, "the admin", code, 409, out, "admin")

	_, out, _ = call(t, "POST", srv.URL+"/api/admin/invites", admin, map[string]any{"note": "Dana"})
	code, out, _ = call(t, "POST", srv.URL+"/api/join", "", with("2", map[string]any{"code": out["code"], "username": "dana"}))
	expect(t, "join", code, 200, out, "")
	dana := out["token"].(string)
	ts := store.MakeStamp(time.Now().UnixMilli(), 0, "phone")
	change := map[string]any{"id": "a", "type": "item", "f": map[string]any{"text": map[string]any{"v": "Private", "ts": ts, "base": ""}}}
	call(t, "POST", srv.URL+"/api/sync", dana, map[string]any{"changes": []any{change}})
	who, _, _ := acc.ByToken(dana)

	code, out, _ = call(t, "POST", srv.URL+"/api/leave", dana, map[string]any{"current": one("3")})
	expect(t, "a wrong password", code, 401, out, "wrong_password")
	code, out, _ = call(t, "POST", srv.URL+"/api/leave", dana, map[string]any{"current": one("2")})
	expect(t, "leave", code, 200, out, "")
	if days := time.Until(time.UnixMilli(int64(out["until"].(float64)))).Hours() / 24; days < 13.9 || days > 14.1 {
		t.Fatal("days to take it back:", days)
	}
	code, out, _ = call(t, "GET", srv.URL+"/api/me", dana, nil)
	expect(t, "it is off at once", code, 401, out, "sign_in")

	login := func(secret string) string {
		t.Helper()
		code, out, _ := call(t, "POST", srv.URL+"/api/login", "", map[string]any{"username": "dana", "secret": secret})
		expect(t, "signing in", code, 403, out, "leaving")
		if out["token"] != nil {
			t.Fatal("signed in:", out)
		}
		return out["ticket"].(string)
	}
	code, out, _ = call(t, "POST", srv.URL+"/api/login", "", map[string]any{"username": "dana", "secret": one("3")})
	expect(t, "a stranger learns nothing", code, 401, out, "wrong_password")

	// Taken back, with everything in it.
	ticket := login(one("2"))
	code, out, _ = call(t, "POST", srv.URL+"/api/stay", "", map[string]any{"ticket": ticket, "device": "Phone"})
	expect(t, "stay", code, 200, out, "")
	dana = out["token"].(string)
	if _, out, _ := call(t, "POST", srv.URL+"/api/sync", dana, map[string]any{}); len(out["records"].([]any)) != 1 {
		t.Fatal(out)
	}
	code, out, _ = call(t, "POST", srv.URL+"/api/stay", "", map[string]any{"ticket": ticket})
	expect(t, "a ticket works twice", code, 401, out, "too_late")

	// A ticket from before it was taken back must not erase it.
	call(t, "POST", srv.URL+"/api/leave", dana, map[string]any{"current": one("2")})
	old, ticket := login(one("2")), login(one("2"))
	call(t, "POST", srv.URL+"/api/stay", "", map[string]any{"ticket": ticket})
	code, out, _ = call(t, "POST", srv.URL+"/api/stay", "", map[string]any{"ticket": old, "erase": true})
	expect(t, "an old ticket", code, 401, out, "too_late")

	// Erased at once.
	_, out, _ = call(t, "POST", srv.URL+"/api/login", "", map[string]any{"username": "dana", "secret": one("2")})
	call(t, "POST", srv.URL+"/api/leave", out["token"].(string), map[string]any{"current": one("2")})
	if journals.Size(who.Journal) == 0 {
		t.Fatal("the journal went before its time")
	}
	code, out, _ = call(t, "POST", srv.URL+"/api/stay", "", map[string]any{"ticket": login(one("2")), "erase": true})
	expect(t, "erase", code, 200, out, "")
	if n := journals.Size(who.Journal); n != 0 {
		t.Fatal("the journal is still there:", n)
	}
	code, out, _ = call(t, "POST", srv.URL+"/api/login", "", map[string]any{"username": "dana", "secret": strings.Repeat("2", 64)})
	expect(t, "gone", code, 401, out, "wrong_password")
}
