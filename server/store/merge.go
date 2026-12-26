package store

import (
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"slices"
	"strings"
)

// Field is one value and the stamp of the edit that set it. Seen holds the stamps this value replaced,
// so that a push that is sent twice isn't taken for a second, conflicting edit.
type Field struct {
	V    json.RawMessage `json:"v"`
	TS   string          `json:"ts"`
	Seen []string        `json:"seen,omitempty"`
}

type Record struct {
	ID     string           `json:"id"`
	Type   string           `json:"type"`
	Fields map[string]Field `json:"f"`
	Seq    int64            `json:"-"`
}

type FieldChange struct {
	V    json.RawMessage `json:"v"`
	TS   string          `json:"ts"`
	Base string          `json:"base"` // stamp of the value this edit was made on; "*" turns conflict checks off
}

type Change struct {
	ID     string                 `json:"id"`
	Type   string                 `json:"type"`
	Fields map[string]FieldChange `json:"f"`
}

// Lost is wording that another device's later edit replaced.
type Lost struct {
	Item, Field, TS string
	V               json.RawMessage
}

const maxSeen = 24

// Fields that hold a person's words. Only these are worth offering back after a conflict.
func isProse(typ, field string) bool {
	switch field {
	case "text", "body":
		return typ == "item"
	case "a1", "a2", "a3", "a4":
		return typ == "review"
	}
	return false
}

func str(v json.RawMessage) string {
	var s string
	if json.Unmarshal(v, &s) != nil {
		return ""
	}
	return s
}

// Merge applies a change to a record in place. The later stamp wins for each field. In a sealed journal it can't tell
// words from other values, or whether two are the same, so it keeps every value that lost and leaves that to the devices.
func Merge(rec *Record, ch Change, sealed bool) (changed bool, lost []Lost) {
	if rec.Fields == nil {
		rec.Fields = map[string]Field{}
	}
	for name, in := range ch.Fields {
		cur, exists := rec.Fields[name]
		if !exists {
			rec.Fields[name] = Field{V: in.V, TS: in.TS}
			changed = true
			continue
		}
		if in.TS == cur.TS || slices.Contains(cur.Seen, in.TS) {
			continue
		}
		conflict := (isProse(rec.Type, name) || sealed && rec.Type == SealedType) && in.Base != "*" && in.Base != cur.TS &&
			stampNode(in.TS) != stampNode(cur.TS) && str(in.V) != str(cur.V)
		seen := append(slices.Clone(cur.Seen), min(in.TS, cur.TS))
		if len(seen) > maxSeen {
			seen = seen[len(seen)-maxSeen:]
		}
		loser := Lost{Item: rec.ID, Field: name, TS: in.TS, V: in.V}
		if in.TS > cur.TS {
			loser.TS, loser.V = cur.TS, cur.V
			cur.V, cur.TS = in.V, in.TS
			changed = true
		}
		cur.Seen = seen
		rec.Fields[name] = cur
		if conflict && strings.TrimSpace(str(loser.V)) != "" {
			lost = append(lost, loser)
		}
	}
	return changed, lost
}

func conflictID(l Lost) string {
	h := sha256.Sum256([]byte(l.Item + "|" + l.Field + "|" + l.TS))
	return "x" + hex.EncodeToString(h[:10])
}
