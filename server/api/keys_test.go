package api

import (
	"net/http/httptest"
	"strings"
	"testing"
	"time"

	"dotbook/store"
)

type obj = map[string]any

// owner is a signed-in device with shortcuts for its requests.
type owner struct {
	t     *testing.T
	srv   *httptest.Server
	token string
}

func (o owner) post(path string, body obj) (int, obj) {
	o.t.Helper()
	code, out, _ := call(o.t, "POST", o.srv.URL+path, o.token, body)
	return code, out
}

func (o owner) ok(path string, body obj) obj {
	o.t.Helper()
	code, out := o.post(path, body)
	if code != 200 {
		o.t.Fatal(path, code, out)
	}
	return out
}

func (o owner) refused(path string, body obj, want int, reason string) {
	o.t.Helper()
	code, out := o.post(path, body)
	expect(o.t, path, code, want, out, reason)
}

func lockOf(c string) string { return "1" + strings.Repeat(c, 80) }

// secret "1" is the one that claimed signs in with.
func keysWith(c string) obj {
	return with(c, obj{"lock": lockOf("p"), "recovery": strings.Repeat("c", 64), "recoveryLock": lockOf("r"), "proof": strings.Repeat("d", 64)})
}

var (
	sealedItem = obj{"id": "r1", "type": "x", "f": obj{"f1": obj{"v": "1" + strings.Repeat("A", 60), "ts": store.MakeStamp(time.Now().UnixMilli(), 0, "node1")}}}
	plainItem  = obj{"id": "a", "type": "item", "f": obj{"text": obj{"v": "Hi", "ts": store.MakeStamp(time.Now().UnixMilli(), 0, "node1")}}}
)

func one(c string) string { return strings.Repeat(c, 64) }

func (o owner) encrypt() {
	o.t.Helper()
	was := o.ok("/api/sync", obj{"changes": []any{plainItem}})
	id := o.ok("/api/move", obj{})["journal"].(string)
	o.ok("/api/move/"+id+"/sync", obj{"sealed": true, "changes": []any{sealedItem}})
	o.ok("/api/move/"+id+"/finish", obj{"epoch": was["epoch"], "cursor": was["cursor"], "current": one("1"), "keys": keysWith("1")})
}

// encryptAgain replaces the key.
func (o owner) encryptAgain() {
	o.t.Helper()
	was := o.ok("/api/sync", obj{"sealed": true})
	id := o.ok("/api/move", obj{})["journal"].(string)
	o.ok("/api/move/"+id+"/sync", obj{"sealed": true, "changes": []any{sealedItem}})
	o.ok("/api/move/"+id+"/finish", obj{"epoch": was["epoch"], "cursor": was["cursor"], "current": one("1"), "keys": keysWith("1")})
}

func TestTurningEncryptionOn(t *testing.T) {
	srv, acc := startWith(t)
	robin := owner{t, srv, claimed(t, srv)}
	other := owner{t, srv, robin.ok("/api/login", with("1", obj{"username": "robin"}))["token"].(string)}
	robin.refused("/api/sync", obj{"sealed": true, "changes": []any{sealedItem}}, 422, "not_sealed")
	robin.refused("/api/password/check", obj{"current": one("9")}, 401, "wrong_password")
	robin.ok("/api/password/check", obj{"current": one("1")})
	was := robin.ok("/api/sync", obj{"changes": []any{plainItem}})
	id := robin.ok("/api/move", obj{})["journal"].(string)
	robin.ok("/api/move/"+id+"/sync", obj{"sealed": true, "changes": []any{sealedItem}})
	robin.refused("/api/move/"+id+"/sync", obj{"changes": []any{plainItem}}, 422, "sealed")

	finish := func(cursor any, current string, keys any) obj {
		return obj{"epoch": was["epoch"], "cursor": cursor, "current": current, "keys": keys}
	}
	path := "/api/move/" + id + "/finish"
	robin.refused(path, finish(was["cursor"], one("9"), keysWith("1")), 401, "wrong_password")
	robin.refused(path, finish(was["cursor"], one("1"), keysWith("9")), 400, "bad_login")
	robin.refused(path, finish(was["cursor"], one("1"), nil), 422, "")
	robin.refused(path, finish(0, one("1"), keysWith("1")), 409, "behind")
	bad := keysWith("1")
	bad["lock"] = "short"
	robin.refused(path, finish(was["cursor"], one("1"), bad), 400, "bad_login")
	robin.ok("/api/sync", obj{"changes": []any{}}) // the old one still works after all that
	robin.ok(path, finish(was["cursor"], one("1"), keysWith("1")))
	robin.refused(path, finish(was["cursor"], one("1"), keysWith("1")), 409, "moved")

	if out := robin.ok("/api/sync", obj{"sealed": true}); len(out["records"].([]any)) != 1 || out["epoch"] == was["epoch"] {
		t.Fatal(out)
	}
	if n, _ := acc.AdminJournal(); n != id {
		t.Fatal("the journal is", n)
	}
	// Another device gets nothing, not even what is encrypted, until it has shown that it has the key.
	other.refused("/api/sync", obj{"sealed": true}, 422, "sealed")
	other.refused("/api/move", obj{}, 422, "sealed")
	if code, out, _ := call(t, "GET", srv.URL+"/api/export", other.token, nil); code != 422 {
		t.Fatal(code, out)
	}
	if _, out, _ := call(t, "GET", srv.URL+"/api/key", other.token, nil); out["own"] != false || out["kdf"] == nil {
		t.Fatal(out)
	}
	other.refused("/api/key", obj{"secret": one("9")}, 401, "wrong_password")
	other.refused("/api/key", obj{}, 401, "wrong_password")
	if out := other.ok("/api/key", obj{"secret": one("1")}); out["lock"] != lockOf("p") {
		t.Fatal(out)
	}
	if out := other.ok("/api/key", obj{"recovery": one("c")}); out["lock"] != lockOf("r") {
		t.Fatal(out)
	}
	other.refused("/api/key/proof", obj{"proof": one("9")}, 401, "wrong_password")
	other.ok("/api/key/proof", obj{"proof": one("d")})
	other.ok("/api/sync", obj{"sealed": true})
	other.refused("/api/sync", obj{}, 422, "sealed")

	// And off again.
	was = robin.ok("/api/sync", obj{"sealed": true})
	id = robin.ok("/api/move", obj{})["journal"].(string)
	robin.ok("/api/move/"+id+"/sync", obj{"changes": []any{plainItem}})
	robin.refused("/api/move/"+id+"/finish", finish(was["cursor"], one("9"), nil), 401, "wrong_password")
	robin.ok("/api/move/"+id+"/finish", finish(was["cursor"], one("1"), nil))
	other.ok("/api/sync", obj{})
	if _, out, _ := call(t, "GET", srv.URL+"/api/wait?cursor=1&epoch="+was["epoch"].(string), other.token, nil); out["cursor"] != -1.0 {
		t.Fatal("a device that waits doesn't hear that the journal was replaced:", out)
	}
	if code, out, _ := call(t, "GET", srv.URL+"/api/key", other.token, nil); code != 409 {
		t.Fatal(code, out)
	}
}

func TestPasswordsOfAnEncryptedJournal(t *testing.T) {
	srv, acc := startWith(t)
	robin := owner{t, srv, claimed(t, srv)}
	robin.encrypt()

	robin.refused("/api/password", with("2", obj{"current": one("1")}), 409, "lock_needed")
	robin.ok("/api/password", with("2", obj{"current": one("1"), "lock": lockOf("q")}))
	robin.refused("/api/key", obj{"secret": one("1")}, 401, "")
	if out := robin.ok("/api/key", obj{"secret": one("2")}); out["lock"] != lockOf("q") {
		t.Fatal(out)
	}

	// A reset leaves the journal locked with the password from before.
	code, err := acc.ResetCode("robin", time.Hour)
	if err != nil {
		t.Fatal(err)
	}
	robin.token = robin.ok("/api/reset", with("3", obj{"code": code}))["token"].(string)
	if _, out, _ := call(t, "GET", srv.URL+"/api/key", robin.token, nil); out["own"] != true {
		t.Fatal(out)
	}
	robin.refused("/api/sync", obj{"sealed": true}, 422, "sealed")
	robin.refused("/api/key", obj{"secret": one("3")}, 401, "")
	lock := with("3", obj{"lock": lockOf("s")})
	robin.refused("/api/key/lock", obj{"recovery": one("9"), "new": lock}, 401, "")
	robin.refused("/api/key/lock", obj{"recovery": one("c"), "new": with("4", obj{"lock": lockOf("s")})}, 401, "")
	robin.ok("/api/key/lock", obj{"recovery": one("c"), "new": lock})
	if out := robin.ok("/api/key", obj{"secret": one("3")}); out["lock"] != lockOf("s") {
		t.Fatal(out)
	}

	fresh := obj{"current": one("3"), "recovery": one("e"), "recoveryLock": lockOf("t")}
	robin.ok("/api/key/recovery", fresh)
	robin.refused("/api/key", obj{"recovery": one("c")}, 401, "")
	robin.ok("/api/key", obj{"recovery": one("e")})
}

func TestRecoveringAnAccount(t *testing.T) {
	srv, _ := startWith(t)
	robin := owner{t, srv, claimed(t, srv)}
	nobody := owner{t, srv, ""}
	nobody.refused("/api/recover", obj{"username": "robin", "recovery": one("c")}, 401, "wrong_password")
	robin.encrypt()
	nobody.refused("/api/recover", obj{"username": "robin", "recovery": one("1")}, 401, "wrong_password")
	nobody.refused("/api/recover", obj{"username": "nobody", "recovery": one("c")}, 401, "wrong_password")
	if out := nobody.ok("/api/recover", obj{"username": "Robin", "recovery": one("c")}); out["lock"] != lockOf("r") {
		t.Fatal(out)
	}
	set := with("5", obj{"lock": lockOf("u")})
	nobody.refused("/api/recover/finish", obj{"username": "robin", "recovery": one("1"), "new": set}, 401, "wrong_password")
	in := owner{t, srv, nobody.ok("/api/recover/finish", obj{"username": "robin", "recovery": one("c"), "new": set})["token"].(string)}
	robin.refused("/api/sync", obj{"sealed": true}, 401, "sign_in")
	in.refused("/api/sync", obj{"sealed": true}, 422, "sealed")
	in.ok("/api/key", obj{"secret": one("5")})
	in.ok("/api/key/proof", obj{"proof": one("d")})
	in.ok("/api/sync", obj{"sealed": true})
}

func TestReplacingTheKey(t *testing.T) {
	srv, acc := startWith(t)
	robin := owner{t, srv, claimed(t, srv)}
	robin.encrypt()
	thief := owner{t, srv, robin.ok("/api/login", with("1", obj{"username": "robin"}))["token"].(string)}
	thief.ok("/api/key/proof", obj{"proof": one("d")})
	replace := func(o owner, current, login string) (int, obj) {
		was := o.ok("/api/sync", obj{"sealed": true})
		id := o.ok("/api/move", obj{})["journal"].(string)
		o.ok("/api/move/"+id+"/sync", obj{"sealed": true, "changes": []any{sealedItem}})
		keys := keysWith(login)
		keys["proof"] = one("e")
		return o.post("/api/move/"+id+"/finish", obj{"epoch": was["epoch"], "cursor": was["cursor"], "current": one(current), "keys": keys})
	}
	if code, out := replace(thief, "9", "9"); code != 401 {
		t.Fatal("a device can replace the key without a password:", code, out)
	}
	if code, out := replace(robin, "1", "1"); code != 200 {
		t.Fatal(code, out)
	}
	thief.refused("/api/sync", obj{"sealed": true}, 422, "sealed")
	thief.refused("/api/key/proof", obj{"proof": one("d")}, 401, "wrong_password")
	robin.ok("/api/sync", obj{"sealed": true})

	// The password was reset, and nobody knows the one from before. A device that has the journal open is enough.
	code, err := acc.ResetCode("robin", time.Hour)
	if err != nil {
		t.Fatal(err)
	}
	robin.token = robin.ok("/api/reset", with("2", obj{"code": code}))["token"].(string)
	robin.refused("/api/move", obj{}, 422, "sealed")
	robin.ok("/api/key/proof", obj{"proof": one("e")})
	if code, out := replace(robin, "2", "2"); code != 200 {
		t.Fatal(code, out)
	}
	if _, out, _ := call(t, "GET", srv.URL+"/api/key", robin.token, nil); out["own"] != false {
		t.Fatal(out)
	}
}

func TestGoingOnWithoutTheJournal(t *testing.T) {
	srv, _ := startWith(t)
	robin := owner{t, srv, claimed(t, srv)}
	robin.refused("/api/shelf", obj{"current": one("1")}, 401, "wrong_code")
	robin.encrypt()
	me := func() obj {
		_, out, _ := call(t, "GET", srv.URL+"/api/me", robin.token, nil)
		return out["account"].(obj)
	}
	robin.refused("/api/shelf", obj{"current": one("9")}, 401, "wrong_password")
	robin.ok("/api/shelf", obj{"current": one("1")})
	if a := me(); a["sealed"] != false || a["shelved"].(float64) < float64(time.Now().Add(29*24*time.Hour).UnixMilli()) {
		t.Fatal(a)
	}
	was := robin.ok("/api/sync", obj{"changes": []any{plainItem}})
	if n := len(was["records"].([]any)); n != 1 {
		t.Fatal("the new journal isn't empty:", was)
	}

	// The code turns up.
	robin.refused("/api/shelf/key", obj{"recovery": one("9")}, 401, "wrong_password")
	if out := robin.ok("/api/shelf/key", obj{"recovery": one("c")}); out["lock"] != lockOf("r") {
		t.Fatal(out)
	}
	back := func(recovery, login, proof string, cursor any) obj {
		return obj{"epoch": was["epoch"], "cursor": cursor, "recovery": one(recovery), "proof": one(proof), "new": with(login, obj{"lock": lockOf("n")})}
	}
	path := "/api/shelf/restore"
	robin.refused(path, back("9", "1", "d", was["cursor"]), 401, "wrong_password")
	robin.refused(path, back("c", "9", "d", was["cursor"]), 401, "wrong_password")
	robin.refused(path, back("c", "1", "9", was["cursor"]), 400, "bad_login")
	robin.refused(path, back("c", "1", "d", 0), 409, "behind")
	robin.ok(path, back("c", "1", "d", was["cursor"]))
	if out := robin.ok("/api/sync", obj{"sealed": true}); len(out["records"].([]any)) != 1 || out["epoch"] == was["epoch"] {
		t.Fatal(out)
	}
	if out := robin.ok("/api/key", obj{"secret": one("1")}); out["lock"] != lockOf("n") {
		t.Fatal(out)
	}
	if a := me(); a["sealed"] != true || a["shelved"] != nil {
		t.Fatal(a)
	}

	// Whoever is in the account can't push the journal off the shelf with another one.
	robin.ok("/api/shelf", obj{"current": one("1")})
	robin.encrypt()
	robin.refused("/api/shelf", obj{"current": one("1")}, 409, "shelved")
	robin.ok("/api/sync", obj{"sealed": true})
}

func TestSyncWithAnOldKey(t *testing.T) {
	srv, _ := startWith(t)
	robin := owner{t, srv, claimed(t, srv)}
	robin.encrypt()
	// This device has shown that it has the key, but another tab of it may still have the one from before.
	robin.refused("/api/sync", obj{"sealed": true, "proof": one("9"), "changes": []any{sealedItem}}, 422, "sealed")
	if out := robin.ok("/api/sync", obj{"sealed": true, "proof": one("d")}); out["proven"] != true || len(out["records"].([]any)) != 1 {
		t.Fatal(out)
	}
	// Apps from before this don't say.
	if out := robin.ok("/api/sync", obj{"sealed": true}); out["proven"] != false {
		t.Fatal(out)
	}
}
