package main

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func TestRunningSessionCannotBeDeletedOrArchived(t *testing.T) {
	s, m := memSession(t)
	project := filepath.Join(s.sessionsDir, "p")
	if err := os.MkdirAll(project, 0o700); err != nil {
		t.Fatal(err)
	}
	file := filepath.Join(project, "busy.jsonl")
	if err := os.WriteFile(file, []byte("{}\n"), 0o600); err != nil {
		t.Fatal(err)
	}
	a, _ := testAgent(file)
	a.busy = true
	s.agents[file], s.active, s.activePath = a, a, file

	for _, typ := range []string{"relay_session_delete", "relay_session_archive"} {
		s.handleClientLine([]byte(`{"type":"` + typ + `","id":"x","path":` + quote(file) + `}`))
		frame := m.frames(t)[0]
		if frame["type"] != "relay_session_error" {
			t.Fatalf("%s: expected error, got %#v", typ, frame)
		}
		if !strings.Contains(frame["message"].(string), "running") {
			t.Fatalf("%s: unexpected message %#v", typ, frame["message"])
		}
		if _, err := os.Stat(file); err != nil {
			t.Fatalf("%s removed a running session: %v", typ, err)
		}
	}
}
