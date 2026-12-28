package accounts

import (
	"strings"
	"testing"
	"time"
)

func TestADeletedAccountIsErasedInTime(t *testing.T) {
	dir := t.TempDir()
	a, err := Open(dir)
	if err != nil {
		t.Fatal(err)
	}
	defer a.Close()
	journals := NewJournals(dir)
	defer journals.Close()
	now := time.Now()
	a.now = func() time.Time { return now }
	login := Login{KDF{"argon2id", 65536, 3, 1, strings.Repeat("ab", 16)}, strings.Repeat("1", 64)}
	acc, err := a.Add("dana", login)
	if err != nil {
		t.Fatal(err)
	}
	other, _ := a.Add("sam", login)
	for _, id := range []string{acc.Journal, other.Journal} {
		_, done, err := journals.Use(id)
		if err != nil {
			t.Fatal(err)
		}
		done()
	}
	if _, err := a.Leave(acc.ID); err != nil {
		t.Fatal(err)
	}
	for _, step := range []struct {
		after time.Duration
		there bool
	}{{leavesAfter - time.Minute, true}, {2 * time.Minute, false}} {
		now = now.Add(step.after)
		if err := a.Sweep(journals); err != nil {
			t.Fatal(err)
		}
		if _, err := a.Get(acc.ID); (err == nil) != step.there || (journals.Size(acc.Journal) > 0) != step.there {
			t.Fatalf("after %v: %v, %d bytes", step.after, err, journals.Size(acc.Journal))
		}
	}
	if _, err := a.Get(other.ID); err != nil || journals.Size(other.Journal) == 0 {
		t.Fatal("someone else's went too:", err)
	}
}
