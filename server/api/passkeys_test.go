package api

import (
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/sha256"
	"crypto/x509"
	"encoding/hex"
	"encoding/json"
	"net/url"
	"strings"
	"testing"

	"dotbook/passkey"
)

// authenticator does what a phone does with a passkey.
type authenticator struct {
	id  []byte
	key *ecdsa.PrivateKey
}

func newAuthenticator() authenticator {
	key, _ := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	id := make([]byte, 16)
	rand.Read(id)
	return authenticator{id, key}
}

func (a authenticator) name() string { return passkey.Code.EncodeToString(a.id) }

func (a authenticator) answer(kind, challenge string, flags byte, more ...byte) obj {
	client, _ := json.Marshal(obj{"type": kind, "challenge": challenge, "origin": "https://journal.example.com"})
	site := sha256.Sum256([]byte("journal.example.com"))
	return obj{"challenge": challenge, "id": a.name(), "client": client, "data": append(append(site[:], flags, 0, 0, 0, 0), more...)}
}

func (a authenticator) make(challenge string) obj {
	out := a.answer("webauthn.create", challenge, 0x45, append(append(make([]byte, 16), 0, 16), a.id...)...)
	out["key"], _ = x509.MarshalPKIXPublicKey(a.key.Public())
	out["name"] = "Phone"
	return out
}

func (a authenticator) use(challenge string, more obj) obj {
	out := a.answer("webauthn.get", challenge, 5)
	client := sha256.Sum256(out["client"].([]byte))
	sum := sha256.Sum256(append(append([]byte{}, out["data"].([]byte)...), client[:]...))
	out["signature"], _ = ecdsa.SignASN1(rand.Reader, a.key, sum[:])
	for k, v := range more {
		out[k] = v
	}
	return out
}

func TestPasskeys(t *testing.T) {
	srv, _ := startWith(t)
	nobody := owner{t, srv, ""}
	robin := owner{t, srv, claimed(t, srv)}
	about := func() obj { _, out, _ := call(t, "GET", srv.URL+"/api/server", "", nil); return out }
	if about()["passkeys"] != "" {
		t.Fatal("passkeys are offered before anyone has one")
	}
	robin.refused("/api/passkeys/new", obj{"current": one("9")}, 401, "wrong_password")
	fresh := func() string { return robin.ok("/api/passkeys/new", obj{"current": one("1")})["challenge"].(string) }
	phone := newAuthenticator()
	laptop := owner{t, srv, robin.ok("/api/login", with("1", obj{"username": "robin"}))["token"].(string)}
	laptop.refused("/api/passkeys", phone.make(fresh()), 401, "too_late")
	robin.refused("/api/passkeys", phone.make("made up"), 401, "too_late")
	c := fresh()
	robin.ok("/api/passkeys", phone.make(c))
	robin.refused("/api/passkeys", phone.make(c), 401, "too_late")
	robin.refused("/api/passkeys", phone.make(fresh()), 409, "taken")
	if about()["passkeys"] != "https://journal.example.com" {
		t.Fatal(about())
	}

	// Signing in, once for each challenge.
	begin := func() string { return nobody.ok("/api/passkey/start", obj{})["challenge"].(string) }
	c = begin()
	in := nobody.ok("/api/passkey/finish", phone.use(c, obj{"device": "Laptop"}))
	if in["account"].(obj)["username"] != "robin" || in["lock"] != "" {
		t.Fatal(in)
	}
	(owner{t, srv, in["token"].(string)}).ok("/api/sync", obj{})
	nobody.refused("/api/passkey/finish", phone.use(c, nil), 401, "too_late")
	nobody.refused("/api/passkey/finish", newAuthenticator().use(begin(), nil), 401, "wrong_passkey")
	stranger := newAuthenticator()
	stranger.id = phone.id
	nobody.refused("/api/passkey/finish", stranger.use(begin(), nil), 401, "wrong_passkey")
	nobody.refused("/api/passkey/finish", phone.use(fresh(), nil), 401, "too_late")

	// It opens an encrypted journal once it has a copy of the key, until there is another key.
	path := "/api/passkeys/" + phone.name() + "/lock"
	mine := obj{"secret": one("a"), "lock": lockOf("k"), "current": one("1")}
	robin.refused(path, mine, 401, "wrong_password")
	robin.encrypt()
	robin.ok(path, mine)
	robin.refused("/api/passkeys/unknown/lock", mine, 401, "wrong_code")
	for secret, lock := range map[string]string{one("a"): lockOf("k"), one("b"): "", "": ""} {
		if out := nobody.ok("/api/passkey/finish", phone.use(begin(), obj{"secret": secret})); out["lock"] != lock {
			t.Fatal(secret, out)
		}
	}
	robin.encryptAgain()
	if out := nobody.ok("/api/passkey/finish", phone.use(begin(), obj{"secret": one("a")})); out["lock"] != "" {
		t.Fatal("a copy of the old key is still there:", out)
	}

	// The Android app gets a ticket by way of the browser, which only works with its proof.
	sum := sha256.Sum256([]byte("proof"))
	nobody.refused("/api/passkey/start", obj{"app": "com.example.other", "challenge": hex.EncodeToString(sum[:])}, 400, "bad_request")
	page := nobody.ok("/api/passkey/start", obj{"app": apps[0], "challenge": hex.EncodeToString(sum[:])})["url"].(string)
	base, hash, _ := strings.Cut(page, "#")
	q, _ := url.ParseQuery(hash)
	if base != "https://journal.example.com/passkey" {
		t.Fatal(page)
	}
	back := nobody.ok("/api/passkey/finish", phone.use(q.Get("challenge"), nil))
	if back["token"] != nil || back["ticket"] == nil {
		t.Fatal(back)
	}
	other := nobody.ok("/api/passkey/start", obj{"app": apps[0], "challenge": hex.EncodeToString(sum[:])})["url"].(string)
	_, hash, _ = strings.Cut(other, "#")
	q, _ = url.ParseQuery(hash)
	stolen := nobody.ok("/api/passkey/finish", phone.use(q.Get("challenge"), nil))
	nobody.refused("/api/provider/finish", obj{"ticket": stolen["ticket"], "proof": "another"}, 401, "wrong_code")
	in = nobody.ok("/api/provider/finish", obj{"ticket": back["ticket"], "proof": "proof", "device": "Phone"})
	if in["account"].(obj)["username"] != "robin" || in["token"] == nil {
		t.Fatal(in)
	}

	_, list, _ := call(t, "GET", srv.URL+"/api/passkeys", robin.token, nil)
	if l := list["passkeys"].([]any); len(l) != 1 || l[0].(obj)["name"] != "Phone" || l[0].(obj)["opens"] != false {
		t.Fatal(list)
	}
	call(t, "DELETE", srv.URL+"/api/passkeys/"+phone.name(), robin.token, nil)
	nobody.refused("/api/passkey/finish", phone.use(begin(), nil), 401, "wrong_passkey")
}
