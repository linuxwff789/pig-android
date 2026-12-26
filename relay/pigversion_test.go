package main

import (
	"os"
	"path/filepath"
	"testing"
)

func TestParsePigVersionBanner(t *testing.T) {
	out := "pig: 0.9.6\nupstream pi: 1.10.0\ngo: go1.27.5\nplatform: android/arm64\n"
	pig, pi := parsePigVersionBanner(out)
	if pig != "0.9.6" || pi != "1.10.0" {
		t.Fatalf("got pig=%q pi=%q", pig, pi)
	}
	if pig, pi := parsePigVersionBanner("pig: 0.7.0\nupstream pi: 1.5.0\n"); pig != "0.7.0" || pi != "1.5.0" {
		t.Fatalf("old banner: pig=%q pi=%q", pig, pi)
	}
	if pig, pi := parsePigVersionBanner("garbage"); pig != "" || pi != "" {
		t.Fatalf("garbage parsed: pig=%q pi=%q", pig, pi)
	}
}

func TestLegacyPigVersion(t *testing.T) {
	if got := legacyPigVersion("0.7.0+1.5.0\n"); got != "0.7.0" {
		t.Fatalf("got %q", got)
	}
	if got := legacyPigVersion("1.9.0\n"); got != "" {
		t.Fatalf("new --version must not be read as a pig release: %q", got)
	}
}

func TestPigCompatVersionIsReported(t *testing.T) {
	if pigCompatVersion == "" {
		t.Fatal("empty compat version")
	}
}

func TestReadSessionSummaryThinkingLevel(t *testing.T) {
	dir := t.TempDir()
	path := filepath.Join(dir, "s.jsonl")
	body := `{"type":"session","version":3,"id":"sid-1","timestamp":"2026-12-19T00:00:00Z","cwd":"/x"}
{"type":"model_change","id":"a","parentId":null,"provider":"eu","modelId":"m1"}
{"type":"thinking_level_change","id":"b","parentId":"a","thinkingLevel":"high"}
{"type":"message","id":"c","parentId":"b","message":{"role":"user","content":"hi"}}
{"type":"usage","id":"d","parentId":"c","kind":"cache_warm","usage":{"input":1}}
`
	if err := os.WriteFile(path, []byte(body), 0o600); err != nil {
		t.Fatal(err)
	}
	sid, provider, model, thinking, count := readSessionSummary(path)
	if sid != "sid-1" || provider != "eu" || model != "m1" || thinking != "high" || count != 1 {
		t.Fatalf("summary: sid=%q provider=%q model=%q thinking=%q count=%d", sid, provider, model, thinking, count)
	}
	empty := filepath.Join(dir, "empty.jsonl")
	if err := os.WriteFile(empty, []byte(`{"type":"session","id":"x"}`+"\n"), 0o600); err != nil {
		t.Fatal(err)
	}
	_, _, _, thinking, _ = readSessionSummary(empty)
	if thinking != "" {
		t.Fatalf("no change entry should yield empty thinking, got %q", thinking)
	}
}
