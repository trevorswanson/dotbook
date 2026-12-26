package passkey

import (
	"crypto"
	"crypto/ecdsa"
	"crypto/ed25519"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/rsa"
	"crypto/sha256"
	"crypto/x509"
	"encoding/json"
	"testing"
)

var site, _ = SiteOf("https://journal.example.com:8443")

func answer(kind, challenge, origin, id string, flags byte, more ...byte) Answer {
	client, _ := json.Marshal(map[string]any{"type": kind, "challenge": challenge, "origin": origin, "crossOrigin": false})
	sum := sha256.Sum256([]byte(id))
	return Answer{client, append(append(sum[:], flags, 0, 0, 0, 1), more...)}
}

func signed(t *testing.T, k crypto.Signer, a Answer) (key, signature []byte) {
	t.Helper()
	key, err := x509.MarshalPKIXPublicKey(k.Public())
	if err != nil {
		t.Fatal(err)
	}
	client := sha256.Sum256(a.Client)
	said := append(append([]byte{}, a.Data...), client[:]...)
	if _, ok := k.(ed25519.PrivateKey); ok {
		signature, err = k.Sign(rand.Reader, said, crypto.Hash(0))
	} else {
		sum := sha256.Sum256(said)
		signature, err = k.Sign(rand.Reader, sum[:], crypto.SHA256)
	}
	if err != nil {
		t.Fatal(err)
	}
	return key, signature
}

func TestUsed(t *testing.T) {
	if site.ID != "journal.example.com" || site.Origin != "https://journal.example.com:8443" {
		t.Fatal(site)
	}
	ec, _ := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	_, ed, _ := ed25519.GenerateKey(rand.Reader)
	rs, _ := rsa.GenerateKey(rand.Reader, 2048)
	good := answer("webauthn.get", "c", site.Origin, site.ID, present|verified)
	for _, k := range []crypto.Signer{ec, ed, rs} {
		key, sig := signed(t, k, good)
		if err := site.Used(good, "c", key, sig); err != nil {
			t.Fatalf("%T: %v", k, err)
		}
		other := good
		other.Data = append([]byte{}, good.Data...)
		other.Data[36]++
		if site.Used(other, "c", key, sig) == nil {
			t.Fatalf("%T: a changed answer passes", k)
		}
	}
	for name, a := range map[string]Answer{
		"another challenge": answer("webauthn.get", "d", site.Origin, site.ID, present|verified),
		"a new passkey":     answer("webauthn.create", "c", site.Origin, site.ID, present|verified),
		"another site":      answer("webauthn.get", "c", "https://evil.example.com", site.ID, present|verified),
		"another name":      answer("webauthn.get", "c", site.Origin, "evil.example.com", present|verified),
		"not unlocked":      answer("webauthn.get", "c", site.Origin, site.ID, present),
		"nothing":           {},
	} {
		key, sig := signed(t, ec, a)
		if site.Used(a, "c", key, sig) == nil {
			t.Error(name, "passes")
		}
	}
	key, sig := signed(t, ec, answer("webauthn.get", "", site.Origin, site.ID, present|verified))
	if site.Used(answer("webauthn.get", "", site.Origin, site.ID, present|verified), "", key, sig) == nil {
		t.Error("an empty challenge passes")
	}
}

func TestMade(t *testing.T) {
	ec, _ := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	key, _ := x509.MarshalPKIXPublicKey(ec.Public())
	id := []byte{1, 2, 3}
	rest := append(make([]byte, 16), 0, 3, 1, 2, 3, 0xa5)
	a := answer("webauthn.create", "c", site.Origin, site.ID, present|verified|withKey, rest...)
	if err := site.Made(a, "c", id, key); err != nil {
		t.Fatal(err)
	}
	weak, _ := rsa.GenerateKey(rand.Reader, 1024)
	small := []byte{}
	if weak != nil {
		small, _ = x509.MarshalPKIXPublicKey(weak.Public())
	}
	for name, bad := range map[string]error{
		"another id":     site.Made(a, "c", []byte{1, 2, 4}, key),
		"no id":          site.Made(a, "c", nil, key),
		"no key":         site.Made(a, "c", id, []byte("key")),
		"a weak key":     site.Made(a, "c", id, small),
		"a short answer": site.Made(answer("webauthn.create", "c", site.Origin, site.ID, present|verified|withKey), "c", id, key),
	} {
		if bad == nil {
			t.Error(name, "passes")
		}
	}
}
