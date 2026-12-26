package api

import (
	"net"
	"net/http"
	"net/netip"
	"strings"
	"sync"
	"time"
)

const (
	freeTries    = 5                // wrong passwords from one address before it has to wait
	longestWait  = 30 * time.Second // for one address
	accountTries = 60               // wrong passwords in a minute for one account, from everywhere, before it has to wait
	forgetAfter  = time.Hour
)

type tries struct {
	failures int
	last     time.Time
	blocked  time.Time
}

// limiter slows down guessing. It counts each address by itself, so that someone who guesses from one place
// can't keep the owner from signing in at another. Guesses at one account from many places are counted by account, so
// that they don't keep other people out.
type limiter struct {
	mu       sync.Mutex
	from     map[string]*tries
	minute   time.Time
	accounts map[string]int // wrong passwords this minute
}

func newLimiter() limiter { return limiter{from: map[string]*tries{}, accounts: map[string]int{}} }

// try runs check, unless this address or account has to wait. Tries are checked one at a time, so sending many at once doesn't help.
func (l *limiter) try(from, account string, now time.Time, check func() bool) (ok bool, wait time.Duration) {
	l.mu.Lock()
	defer l.mu.Unlock()
	if now.Sub(l.minute) >= time.Minute {
		l.minute = now
		clear(l.accounts)
		for k, t := range l.from {
			if now.Sub(t.last) > forgetAfter {
				delete(l.from, k)
			}
		}
	}
	if l.accounts[account] >= accountTries {
		return false, l.minute.Add(time.Minute).Sub(now)
	}
	t := l.from[from]
	if t != nil && t.blocked.After(now) {
		return false, t.blocked.Sub(now)
	}
	if check() {
		delete(l.from, from)
		return true, 0
	}
	if t == nil {
		t = &tries{}
		l.from[from] = t
	}
	l.accounts[account]++
	t.last = now
	if t.failures++; t.failures >= freeTries {
		t.blocked = now.Add(min(longestWait, time.Second<<min(t.failures-freeTries, 5)))
	}
	return false, 0
}

// atOnce is how many requests to its journal one account can have open. Each open app holds one to wait for news.
const atOnce = 40

type busy struct {
	mu   sync.Mutex
	open map[string]int
}

func (b *busy) enter(account string) bool {
	b.mu.Lock()
	defer b.mu.Unlock()
	if b.open[account] >= atOnce {
		return false
	}
	b.open[account]++
	return true
}

func (b *busy) leave(account string) {
	b.mu.Lock()
	defer b.mu.Unlock()
	if b.open[account]--; b.open[account] <= 0 {
		delete(b.open, account)
	}
}

// client is the address a request came from. Behind a reverse proxy, that is what the proxy wrote last in
// X-Forwarded-For. The header is ignored on requests from the internet, where anyone can write it.
func client(r *http.Request) string {
	host, _, _ := net.SplitHostPort(r.RemoteAddr)
	a, err := netip.ParseAddr(host)
	if err != nil {
		return host
	}
	if a = a.Unmap(); a.IsPrivate() || a.IsLoopback() {
		all := strings.Split(strings.Join(r.Header.Values("X-Forwarded-For"), ","), ",")
		if f, err := netip.ParseAddr(strings.TrimSpace(all[len(all)-1])); err == nil {
			a = f.Unmap()
		}
	}
	if a.Is6() { // one connection at home has a whole /64 to pick from
		p, _ := a.WithZone("").Prefix(64)
		return p.String()
	}
	return a.String()
}
