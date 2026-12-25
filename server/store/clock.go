package store

import (
	"regexp"
	"strconv"
	"strings"
	"sync"
	"time"
)

// A stamp orders edits: 9 base-36 digits of milliseconds, 3 of counter, then the device.
// Stamps are ASCII and fixed width, so comparing them as strings compares them in time order.
var stampRe = regexp.MustCompile(`^[0-9a-z]{9}-[0-9a-z]{3}-[0-9a-z]{4,16}$`)

func ValidStamp(s string) bool { return stampRe.MatchString(s) }

func StampMillis(s string) int64 {
	n, _ := strconv.ParseInt(s[:9], 36, 64)
	return n
}

func stampNode(s string) string {
	if len(s) < 15 {
		return ""
	}
	return s[14:]
}

func pad(n int64, width int) string {
	s := strconv.FormatInt(n, 36)
	return strings.Repeat("0", max(0, width-len(s))) + s
}

func MakeStamp(ms int64, counter int, node string) string {
	return pad(ms, 9) + "-" + pad(int64(counter), 3) + "-" + node
}

type clock struct {
	mu      sync.Mutex
	last    int64
	counter int
}

func (c *clock) next(now time.Time) string {
	c.mu.Lock()
	defer c.mu.Unlock()
	if ms := now.UnixMilli(); ms > c.last {
		c.last, c.counter = ms, 0
	} else if c.counter++; c.counter >= 36*36*36 {
		c.last, c.counter = c.last+1, 0
	}
	return MakeStamp(c.last, c.counter, "server")
}
