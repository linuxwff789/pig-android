package main

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func waitFor(t *testing.T, timeout time.Duration, what string, cond func() bool) {
	t.Helper()
	deadline := time.Now().Add(timeout)
	for time.Now().Before(deadline) {
		if cond() {
			return
		}
		time.Sleep(10 * time.Millisecond)
	}
	t.Fatalf("timed out waiting for %s", what)
}

func TestAbortWithoutAgentRepliesWithoutSpawning(t *testing.T) {
	s, m := memSession(t)
	s.pigBin = filepath.Join(t.TempDir(), "must-not-run")

	s.handleAgentFrame([]byte(`{"type":"abort","id":"a1"}`), "abort", "a1", "")
	frames := m.frames(t)
	if len(frames) != 1 || frames[0]["type"] != "response" ||
		frames[0]["command"] != "abort" || frames[0]["success"] != true || frames[0]["id"] != "a1" {
		t.Fatalf("abort reply: %#v", frames)
	}
	if s.activeAgent() != nil || len(s.agents) != 0 {
		t.Fatalf("abort spawned an agent: active=%v agents=%v", s.activeAgent(), s.agents)
	}
}

func TestAbortWatchdogStopsWedgedAgent(t *testing.T) {
	s, m := memSession(t)
	s.abortForceDelay = 25 * time.Millisecond
	path := filepath.Join(s.sessionsDir, "p", "stuck.jsonl")
	a, written := testAgent(path)
	a.busy = true
	s.agentMu.Lock()
	s.agents[path] = a
	s.active, s.activePath = a, path
	s.agentMu.Unlock()

	s.handleAgentFrame([]byte(`{"type":"abort","id":"a1"}`), "abort", "a1", path)
	if !strings.Contains(written.String(), `"type":"abort"`) {
		t.Fatalf("abort not forwarded: %s", written.String())
	}

	seen := map[string]bool{}
	waitFor(t, 2*time.Second, "forced abort frames", func() bool {
		for _, f := range m.frames(t) {
			typ, _ := f["type"].(string)
			seen[typ] = true
			if typ == "response" && f["command"] == "abort" && f["id"] == "a1" && f["success"] == true {
				seen["abort-ack"] = true
			}
			if typ == "agent_settled" && f["aborted"] == true {
				seen["settled-aborted"] = true
			}
		}
		return seen["agent_end"] && seen["abort-ack"] && seen["settled-aborted"]
	})
	if s.activeAgent() != nil {
		t.Fatal("wedged agent stayed active after abort watchdog")
	}
	if s.agents[path] != nil {
		t.Fatal("wedged agent stayed registered after abort watchdog")
	}
	if !a.pig.stopping.Load() {
		t.Fatal("watchdog did not stop the pig process")
	}
}

func TestAbortQueuesPromptUntilPigAcknowledges(t *testing.T) {
	s, _ := memSession(t)
	s.abortForceDelay = 100 * time.Millisecond
	path := filepath.Join(s.sessionsDir, "p", "s.jsonl")
	a, written := testAgent(path)
	a.busy = true
	s.agentMu.Lock()
	s.agents[path] = a
	s.active, s.activePath = a, path
	s.agentMu.Unlock()

	s.handleAgentFrame([]byte(`{"type":"abort","id":"a1"}`), "abort", "a1", path)
	s.handleAgentFrame([]byte(`{"type":"prompt","id":"p1","message":"继续"}`), "prompt", "p1", path)
	if strings.Contains(written.String(), `"id":"p1"`) {
		t.Fatalf("prompt was forwarded before abort settled: %s", written.String())
	}

	a.trackFrame(s, []byte(`{"type":"agent_end"}`))
	a.trackFrame(s, []byte(`{"type":"response","id":"a1","command":"abort","success":true}`))
	if !strings.Contains(written.String(), `"id":"p1"`) {
		t.Fatalf("queued prompt was not replayed after abort: %s", written.String())
	}
	// The abort ack disarmed the watchdog: a short wait must not kill the agent.
	time.Sleep(200 * time.Millisecond)
	if a.pig.stopping.Load() {
		t.Fatal("watchdog fired after pig acknowledged abort")
	}
}

func TestAbortWatchdogReplaysPromptIntoFreshPig(t *testing.T) {
	s, m := memSession(t)
	dir := t.TempDir()
	logPath := filepath.Join(dir, "pig.log")
	script := filepath.Join(dir, "pig")
	body := `#!/bin/sh
printf 'start %s\n' "$*" >> "$FAKE_ABORT_LOG"
while IFS= read -r line; do
  printf 'line %s\n' "$line" >> "$FAKE_ABORT_LOG"
done
`
	if err := os.WriteFile(script, []byte(body), 0o755); err != nil {
		t.Fatal(err)
	}
	t.Setenv("FAKE_ABORT_LOG", logPath)
	s.pigBin = script
	s.cwd = dir
	s.abortForceDelay = 40 * time.Millisecond
	defer s.stop()

	a, err := s.ensureAgent("", false)
	if err != nil || a == nil {
		t.Fatalf("ensureAgent: %v", err)
	}
	s.handleAgentFrame([]byte(`{"type":"abort","id":"a1"}`), "abort", "a1", "")
	s.handleAgentFrame([]byte(`{"type":"prompt","id":"p1","message":"继续"}`), "prompt", "p1", "")

	// The watchdog sends terminal frames so the app stops, then the queued
	// prompt starts a fresh pig process and reaches its stdin.
	seenAck := false
	waitFor(t, 3*time.Second, "forced abort ack and queued prompt", func() bool {
		for _, f := range m.frames(t) {
			if f["type"] == "response" && f["command"] == "abort" && f["success"] == true {
				seenAck = true
			}
		}
		body, _ := os.ReadFile(logPath)
		return seenAck && strings.Contains(string(body), `"id":"p1"`)
	})
	logBody, _ := os.ReadFile(logPath)
	if strings.Count(string(logBody), "start ") < 2 {
		t.Fatalf("queued prompt did not start a fresh pig: %s", logBody)
	}
}
