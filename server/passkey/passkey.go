// Package passkey checks what a browser says when someone makes or uses a passkey (WebAuthn). It keeps to what Dotbook
// needs: passkeys that say who someone is by themselves, unlocked with a fingerprint, face or PIN.
package passkey

import (
	"bytes"
	"crypto"
	"crypto/ecdsa"
	"crypto/ed25519"
	"crypto/rsa"
	"crypto/sha256"
	"crypto/x509"
	"encoding/base64"
	"encoding/binary"
	"encoding/json"
	"errors"
	"net/url"
)

// Site is the address that passkeys belong to. The browser won't use them anywhere else.
type Site struct {
	Origin string // such as https://journal.example.com
	ID     string // its host name
}

func SiteOf(address string) (Site, bool) {
	u, err := url.Parse(address)
	if err != nil || u.Hostname() == "" {
		return Site{}, false
	}
	return Site{u.Scheme + "://" + u.Host, u.Hostname()}, true
}

const (
	present  = 1 << 0 // someone touched it
	verified = 1 << 2 // and unlocked it
	withKey  = 1 << 6 // a new passkey comes along
	head     = 37     // hash of the site's name, flags and a counter
)

var ErrWrong = errors.New("the browser's answer is not right")

// Answer is what the browser gives back.
type Answer struct {
	Client []byte `json:"client"` // clientDataJSON
	Data   []byte `json:"data"`   // authenticatorData
}

func (s Site) check(a Answer, kind, challenge string) error {
	var c struct {
		Type        string `json:"type"`
		Challenge   string `json:"challenge"`
		Origin      string `json:"origin"`
		CrossOrigin bool   `json:"crossOrigin"`
	}
	if json.Unmarshal(a.Client, &c) != nil || c.Type != kind || challenge == "" || c.Challenge != challenge || c.Origin != s.Origin || c.CrossOrigin {
		return ErrWrong
	}
	site := sha256.Sum256([]byte(s.ID))
	if len(a.Data) < head || !bytes.Equal(a.Data[:32], site[:]) || a.Data[32]&present == 0 || a.Data[32]&verified == 0 {
		return ErrWrong
	}
	return nil
}

// Made checks a new passkey. key is its public key as SubjectPublicKeyInfo. Who made the device isn't asked for, so there is
// no signature to check: the person is signed in, and only shuts themselves out with a wrong key.
func (s Site) Made(a Answer, challenge string, id, key []byte) error {
	if err := s.check(a, "webauthn.create", challenge); err != nil {
		return err
	}
	const long = head + 16 // after the maker's id comes the length of the passkey's own
	if a.Data[32]&withKey == 0 || len(a.Data) < long+2 || len(id) == 0 || int(binary.BigEndian.Uint16(a.Data[long:])) != len(id) ||
		!bytes.HasPrefix(a.Data[long+2:], id) {
		return ErrWrong
	}
	_, err := public(key)
	return err
}

func public(key []byte) (crypto.PublicKey, error) {
	k, err := x509.ParsePKIXPublicKey(key)
	if err != nil {
		return nil, ErrWrong
	}
	switch k := k.(type) {
	case *ecdsa.PublicKey, ed25519.PublicKey:
		return k, nil
	case *rsa.PublicKey:
		if k.N.BitLen() >= 2048 {
			return k, nil
		}
	}
	return nil, ErrWrong
}

// Used checks that a passkey answered the challenge.
func (s Site) Used(a Answer, challenge string, key, signature []byte) error {
	if err := s.check(a, "webauthn.get", challenge); err != nil {
		return err
	}
	k, err := public(key)
	if err != nil {
		return err
	}
	client := sha256.Sum256(a.Client)
	said := append(bytes.Clone(a.Data), client[:]...)
	sum := sha256.Sum256(said)
	ok := false
	switch k := k.(type) {
	case *ecdsa.PublicKey:
		ok = ecdsa.VerifyASN1(k, sum[:], signature)
	case ed25519.PublicKey:
		ok = ed25519.Verify(k, said, signature)
	case *rsa.PublicKey:
		ok = rsa.VerifyPKCS1v15(k, crypto.SHA256, sum[:], signature) == nil
	}
	if !ok {
		return ErrWrong
	}
	return nil
}

// Code is how ids and challenges are written.
var Code = base64.RawURLEncoding
