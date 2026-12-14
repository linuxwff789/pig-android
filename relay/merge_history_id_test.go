package main

import (
	"encoding/json"
	"strings"
	"testing"
)

// The same turn read from the session file (which carries the session id) and
// from pig's memory (which does not) must come out as one row, with the id.
// Byte-level dedupe kept both, so the app showed recent turns twice and its
// search, which points at the id, could not find the copy on screen.
func TestMergeHistoryKeepsTheDiskCopyOfADuplicatedTurn(t *testing.T) {
	disk := []json.RawMessage{
		json.RawMessage(`{"id":"a1","role":"assistant","content":[{"type":"text","text":"hi"}],"timestamp":"2026-12-14T00:00:00.000Z"}`),
		json.RawMessage(`{"id":"r1","role":"toolResult","toolCallId":"c1","toolName":"bash","content":[{"type":"text","text":"out"}]}`),
	}
	// Same assistant message as the runtime reports it: no id, different stamp format.
	tail := []json.RawMessage{
		json.RawMessage(`{"role":"assistant","content":[{"type":"text","text":"hi"}],"timestamp":1797200000000}`),
	}
	merged := mergeHistory(disk, tail)
	if len(merged) != 2 {
		t.Fatalf("merged %d rows, want 2:\n%s", len(merged), joined(merged))
	}
	if !strings.Contains(string(merged[0]), `"id":"a1"`) {
		t.Fatalf("the disk copy with the id was dropped: %s", merged[0])
	}
}

func joined(rows []json.RawMessage) string {
	var b strings.Builder
	for _, r := range rows {
		b.Write(r)
		b.WriteByte('\n')
	}
	return b.String()
}
