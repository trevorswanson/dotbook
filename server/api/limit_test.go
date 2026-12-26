package api

import (
	"fmt"
	"net/http/httptest"
	"testing"
	"time"
)

func TestOneGuesserDoesNotLockOutTheOwner(t *testing.T) {
	l := newLimiter()
	now := time.Now()
	wrong, right := func() bool { return false }, func() bool { return true }
	for range 300 { // a guess every second for five minutes
		now = now.Add(time.Second)
		l.try("guesser", "trevor", now, wrong)
	}
	if ok, wait := l.try("guesser", "trevor", now, right); ok || wait == 0 {
		t.Error("the guesser isn't slowed down")
	}
	if ok, _ := l.try("owner", "trevor", now, right); !ok {
		t.Error("the owner can't sign in")
	}
}

func TestGuessingFromEverywhereIsSlowedDownToo(t *testing.T) {
	l := newLimiter()
	now := time.Now()
	checked := 0
	for n := range 1000 {
		l.try(fmt.Sprint(n), "trevor", now, func() bool { checked++; return false })
	}
	if checked != accountTries {
		t.Error("checked", checked)
	}
	if ok, _ := l.try("neighbor", "someone else", now, func() bool { return true }); !ok {
		t.Error("guessing at one account keeps others out")
	}
	if ok, _ := l.try("owner", "trevor", now.Add(time.Minute), func() bool { return true }); !ok {
		t.Error("still closed a minute later")
	}
	l.try("x", "trevor", now.Add(2*forgetAfter), func() bool { return false })
	if len(l.from) != 1 {
		t.Error("remembers", len(l.from))
	}
}

func TestClientAddress(t *testing.T) {
	for _, c := range []struct{ remote, forwarded, want string }{
		{"203.0.113.5:1000", "", "203.0.113.5"},
		{"203.0.113.5:1000", "198.51.100.7", "203.0.113.5"}, // from the internet: not to be believed
		{"172.18.0.2:1000", "198.51.100.7", "198.51.100.7"},
		{"172.18.0.2:1000", "1.1.1.1, 198.51.100.7", "198.51.100.7"}, // only the last one is the proxy's
		{"172.18.0.2:1000", "nonsense", "172.18.0.2"},
		{"[::1]:1000", "2001:db8:1:2:3:4:5:6", "2001:db8:1:2::/64"},
		{"[::ffff:192.168.1.9]:1000", "", "192.168.1.9"},
	} {
		r := httptest.NewRequest("POST", "/api/login", nil)
		r.RemoteAddr = c.remote
		if c.forwarded != "" {
			r.Header.Set("X-Forwarded-For", c.forwarded)
		}
		if got := client(r); got != c.want {
			t.Errorf("%v: %s", c, got)
		}
	}
}

func TestRequestsAtOnce(t *testing.T) {
	b := busy{open: map[string]int{}}
	for range atOnce {
		if !b.enter("a") {
			t.Fatal("too few")
		}
	}
	if b.enter("a") || !b.enter("b") {
		t.Fatal("the limit is for one account")
	}
	b.leave("a")
	if !b.enter("a") {
		t.Fatal("a request that ended still counts")
	}
}
