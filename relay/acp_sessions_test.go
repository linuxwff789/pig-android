package main

import (
	"encoding/json"
	"fmt"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func TestConvertDSHV4StreamFiltersRemindersAndPairsTools(t *testing.T) {
	input := strings.Join([]string{
		`{"type":"session","version":4,"id":"session-abc","createdAt":1797907580020,"cwd":"/tmp/dsh-ws"}`,
		`{"type":"session/title","time":1797907580342,"data":{"title":"Check root access"}}`,
		`{"type":"model/selection","time":1797907580400,"data":{"provider":"eu","model":"deepseek-v4.1-flash","reasoningEffort":"high"}}`,
		`{"type":"user/message","time":1797907580500,"data":{"id":"u1","source":{"kind":"user"},"content":[{"type":"text","text":"hello dsh"}]}}`,
		`{"type":"user/message","time":1797907580510,"data":{"id":"sys1","source":{"kind":"agent-instructions"},"content":[{"type":"text","text":"<system-reminder>ignore me</system-reminder>"}]}}`,
		`{"type":"assistant/message","time":1797907581000,"data":{"message":{"role":"assistant","content":[{"type":"reasoning","text":"thinking step"},{"type":"text","text":"running bash"}]}}}`,
		`{"type":"tool/call","time":1797907581100,"data":{"callId":"call_1","name":"bash","arguments":"{\"command\":\"id\"}"}}`,
		`{"type":"tool/result","time":1797907581200,"data":{"message":{"role":"tool","toolCallId":"call_1","content":[{"type":"text","text":"uid=1000"}]}}}`,
	}, "\n")

	meta, msgs, err := convertDSHV4Stream(strings.NewReader(input))
	if err != nil {
		t.Fatalf("convertDSHV4Stream: %v", err)
	}
	if meta.ID != "session-abc" || meta.CWD != "/tmp/dsh-ws" || meta.Title != "Check root access" {
		t.Fatalf("unexpected meta: %+v", meta)
	}
	if meta.Model != "deepseek-v4.1-flash" || meta.Thinking != "high" {
		t.Fatalf("unexpected model/thinking: %+v", meta)
	}
	if len(msgs) != 4 {
		t.Fatalf("expected 4 messages (user, assistant, toolCall, toolResult), got %d: %+v", len(msgs), msgs)
	}
	if msgs[0]["role"] != "user" {
		t.Fatalf("msg[0] expected user, got %v", msgs[0]["role"])
	}
	// Verify assistant reasoning mapped to thinking.
	asstBlocks, _ := msgs[1]["content"].([]any)
	if len(asstBlocks) != 2 {
		t.Fatalf("expected 2 blocks in assistant msg, got %v", asstBlocks)
	}
	b0, _ := asstBlocks[0].(frame)
	if b0["type"] != "thinking" || b0["thinking"] != "thinking step" {
		t.Fatalf("expected thinking block, got %+v", b0)
	}
	// Verify toolCall + toolResult pairing.
	tcBlocks, _ := msgs[2]["content"].([]any)
	tc0, _ := tcBlocks[0].(frame)
	if tc0["type"] != "toolCall" || tc0["id"] != "call_1" || tc0["name"] != "bash" {
		t.Fatalf("unexpected toolCall block: %+v", tc0)
	}
	if msgs[3]["role"] != "toolResult" || msgs[3]["toolCallId"] != "call_1" || msgs[3]["toolName"] != "bash" {
		t.Fatalf("unexpected toolResult: %+v", msgs[3])
	}
}

func TestListSessionsPerBackendQuota(t *testing.T) {
	dir := t.TempDir()
	pigDir := filepath.Join(dir, "--workspace--")
	agyDir := filepath.Join(dir, "acp-agy")
	dshDir := filepath.Join(dir, "acp-dsh")
	for _, d := range []string{pigDir, agyDir, dshDir} {
		if err := os.MkdirAll(d, 0o700); err != nil {
			t.Fatal(err)
		}
	}
	base := time.Now().Add(-2 * time.Hour)
	// Create 65 newer PiG sessions and 3 older AGY/DSH sessions.
	for i := 0; i < 65; i++ {
		p := filepath.Join(pigDir, fmt.Sprintf("pig-%02d.jsonl", i))
		_ = os.WriteFile(p, []byte(`{"type":"session","id":"pig"}`+"\n"), 0o600)
		mt := base.Add(time.Duration(i+10) * time.Minute)
		_ = os.Chtimes(p, mt, mt)
	}
	for i := 0; i < 2; i++ {
		p := filepath.Join(agyDir, fmt.Sprintf("agy-%d.jsonl", i))
		_ = os.WriteFile(p, []byte(`{"type":"session","id":"agy","backend":"agy"}`+"\n"), 0o600)
		mt := base.Add(time.Duration(i) * time.Minute)
		_ = os.Chtimes(p, mt, mt)
	}
	pDSH := filepath.Join(dshDir, "dsh-0.jsonl")
	_ = os.WriteFile(pDSH, []byte(`{"type":"session","id":"dsh","backend":"dsh"}`+"\n"), 0o600)
	_ = os.Chtimes(pDSH, base, base)

	got := listSessions(dir, nil)
	counts := map[string]int{}
	for _, item := range got {
		b, _ := item["backend"].(string)
		counts[b]++
	}
	if counts[backendPiG] != 60 {
		t.Fatalf("expected 60 pig sessions, got %d", counts[backendPiG])
	}
	if counts[backendAGY] != 2 {
		t.Fatalf("expected 2 agy sessions preserved, got %d", counts[backendAGY])
	}
	if counts[backendDSH] != 1 {
		t.Fatalf("expected 1 dsh session preserved, got %d", counts[backendDSH])
	}
}

func TestAGYExternalDiscoveryAndLoadHydration(t *testing.T) {
	py, err := exec.LookPath("python3")
	if err != nil {
		t.Skip("python3 not available")
	}
	tmp := t.TempDir()
	mockBin := filepath.Join(tmp, "mock-agy")
	script := "#!" + py + `
import json, sys

for line in sys.stdin:
    line = line.strip()
    if not line:
        continue
    req = json.loads(line)
    rid = req.get("id")
    method = req.get("method")
    if method == "initialize":
        resp = {
            "jsonrpc": "2.0", "id": rid,
            "result": {
                "protocolVersion": 1,
                "agentCapabilities": {
                    "loadSession": True,
                    "sessionCapabilities": {"list": {}, "load": {}, "resume": {}},
                },
            },
        }
        sys.stdout.write(json.dumps(resp) + "\n")
        sys.stdout.flush()
    elif method == "session/list":
        resp = {
            "jsonrpc": "2.0", "id": rid,
            "result": {
                "sessions": [{
                    "sessionId": "ext-agy-1",
                    "cwd": "/tmp/project",
                    "title": "CLI Refactor Task",
                    "updatedAt": "2027-01-01T12:00:00Z",
                }],
            },
        }
        sys.stdout.write(json.dumps(resp) + "\n")
        sys.stdout.flush()
    elif method == "session/load":
        sid = req["params"]["sessionId"]
        notifs = [
            {"jsonrpc": "2.0", "method": "session/update", "params": {"sessionId": sid, "update": {"sessionUpdate": "user_message_chunk", "content": {"type": "text", "text": "Inspect repo"}}}},
            {"jsonrpc": "2.0", "method": "session/update", "params": {"sessionId": sid, "update": {"sessionUpdate": "agent_thought_chunk", "content": {"type": "text", "text": "Checking files"}}}},
            {"jsonrpc": "2.0", "method": "session/update", "params": {"sessionId": sid, "update": {"sessionUpdate": "agent_message_chunk", "content": {"type": "text", "text": "Looks clean!"}}}},
        ]
        for n in notifs:
            sys.stdout.write(json.dumps(n) + "\n")
        resp = {
            "jsonrpc": "2.0", "id": rid,
            "result": {
                "sessionId": sid,
                "models": {"currentModelId": "gemini-4-neon"},
            },
        }
        sys.stdout.write(json.dumps(resp) + "\n")
        sys.stdout.flush()
`
	if err := os.WriteFile(mockBin, []byte(script), 0o755); err != nil {
		t.Fatal(err)
	}

	sessionsDir := filepath.Join(tmp, "agent", "sessions")
	s := newSession("tok", tmp, filepath.Join(tmp, "ui"), sessionsDir, "pig")
	s.install.finish()
	s.allowExternalACPSync = true
	s.dshSessionsOverride = filepath.Join(tmp, "empty-dsh")
	s.backends.mu.Lock()
	s.backends.cfg.Commands[backendAGY] = mockBin
	s.backends.cfg.Commands[backendDSH] = "none"
	s.backends.mu.Unlock()

	s.syncExternalACPSessions(5 * time.Second)
	listed := listSessions(sessionsDir, nil)
	if len(listed) != 1 {
		t.Fatalf("expected 1 discovered agy session, got %d: %+v", len(listed), listed)
	}
	if listed[0]["backend"] != backendAGY || listed[0]["name"] != "CLI Refactor Task" {
		t.Fatalf("unexpected stub metadata: %+v", listed[0])
	}

	mirrorPath := listed[0]["path"].(string)
	s.hydrateACPSession(mirrorPath)

	msgs, err := scanMessages(mirrorPath, 0)
	if err != nil {
		t.Fatalf("scanMessages: %v", err)
	}
	if len(msgs) != 2 {
		t.Fatalf("expected 2 hydrated messages (user + assistant), got %d", len(msgs))
	}
	var m0, m1 map[string]any
	_ = json.Unmarshal(msgs[0], &m0)
	_ = json.Unmarshal(msgs[1], &m1)
	if m0["role"] != "user" || m1["role"] != "assistant" {
		t.Fatalf("unexpected roles: %v, %v", m0["role"], m1["role"])
	}
	sid, prov, model, _, count := readSessionSummary(mirrorPath)
	if sid != "ext-agy-1" || prov != backendAGY || model != "gemini-4-neon" || count != 2 {
		t.Fatalf("unexpected summary: sid=%q prov=%q model=%q count=%d", sid, prov, model, count)
	}
}

func TestACPBridgeFullParityFeatures(t *testing.T) {
	py, err := exec.LookPath("python3")
	if err != nil {
		t.Skip("python3 not available")
	}
	tmp := t.TempDir()
	mockBin := filepath.Join(tmp, "mock-agy-full")
	script := "#!" + py + `
import json, sys, time

for line in sys.stdin:
    line = line.strip()
    if not line:
        continue
    req = json.loads(line)
    rid = req.get("id")
    method = req.get("method")
    if method == "initialize":
        resp = {
            "jsonrpc": "2.0", "id": rid,
            "result": {
                "protocolVersion": 1,
                "agentCapabilities": {
                    "loadSession": True,
                    "promptCapabilities": {"image": True},
                    "sessionCapabilities": {"list": {}, "load": {}, "resume": {}, "fork": {}, "close": {}},
                },
            },
        }
        sys.stdout.write(json.dumps(resp) + "\n")
        sys.stdout.flush()
    elif method == "session/new":
        resp = {
            "jsonrpc": "2.0", "id": rid,
            "result": {
                "sessionId": "agy-full-1",
                "models": {"currentModelId": "gemini-4-neon", "availableModels": [{"modelId": "gemini-4-neon", "name": "Gemini Neon"}]},
                "modes": {
                    "currentModeId": "default",
                    "availableModes": [
                        {"id": "default", "name": "Default"},
                        {"id": "plan", "name": "Plan"},
                    ],
                },
            },
        }
        sys.stdout.write(json.dumps(resp) + "\n")
        sys.stdout.flush()
    elif method == "session/set_mode":
        mode_id = req["params"]["modeId"]
        sys.stdout.write(json.dumps({"jsonrpc": "2.0", "id": rid, "result": {"modeId": mode_id}}) + "\n")
        sys.stdout.flush()
    elif method == "session/prompt":
        sid = req["params"]["sessionId"]
        prompt_text = req["params"]["prompt"][0].get("text", "")
        if "slow" in prompt_text:
            time.sleep(0.15)
        notifs = [
            {"jsonrpc": "2.0", "method": "session/update", "params": {"sessionId": sid, "update": {"sessionUpdate": "tool_call", "toolCallId": "tc1", "kind": "edit_file", "title": "Edit foo.go", "rawInput": {"path": "foo.go"}}}},
            {"jsonrpc": "2.0", "method": "session/update", "params": {"sessionId": sid, "update": {"sessionUpdate": "tool_call_update", "toolCallId": "tc1", "status": "completed", "content": [
                {"type": "diff", "path": "foo.go", "oldText": "a := 1", "newText": "a := 2"},
                {"type": "image", "data": "iVBORw0KGgo=", "mimeType": "image/png"},
            ]}}},
            {"jsonrpc": "2.0", "method": "session/update", "params": {"sessionId": sid, "update": {"sessionUpdate": "usage_update", "used": 1200, "size": 100000, "inputTokens": 900, "outputTokens": 300}}},
            {"jsonrpc": "2.0", "method": "session/update", "params": {"sessionId": sid, "update": {"sessionUpdate": "agent_message_chunk", "content": {"type": "text", "text": "echo:" + prompt_text}}}},
        ]
        for n in notifs:
            sys.stdout.write(json.dumps(n) + "\n")
        sys.stdout.write(json.dumps({"jsonrpc": "2.0", "id": rid, "result": {"stopReason": "end_turn"}}) + "\n")
        sys.stdout.flush()
    elif method == "session/fork":
        sys.stdout.write(json.dumps({"jsonrpc": "2.0", "id": rid, "result": {"sessionId": "agy-fork-2"}}) + "\n")
        sys.stdout.flush()
    elif method == "session/close":
        sys.stdout.write(json.dumps({"jsonrpc": "2.0", "id": rid, "result": {}}) + "\n")
        sys.stdout.flush()
`
	if err := os.WriteFile(mockBin, []byte(script), 0o755); err != nil {
		t.Fatal(err)
	}

	sessionsDir := filepath.Join(tmp, "agent", "sessions")
	s := newSession("tok", tmp, filepath.Join(tmp, "ui"), sessionsDir, "pig")
	s.install.finish()
	s.backends.mu.Lock()
	s.backends.cfg.Commands[backendAGY] = mockBin
	s.backends.mu.Unlock()

	a, err := s.startACPAgent(backendAGY, "", false)
	if err != nil {
		t.Fatalf("startACPAgent: %v", err)
	}
	defer a.stopProc()
	s.agentMu.Lock()
	s.active = a
	s.agents[a.path] = a
	s.activePath = a.path
	s.agentMu.Unlock()

	// Verify modes parsed and switchable.
	if a.acp.currentMode != "default" || len(a.acp.modes) != 2 {
		t.Fatalf("expected 2 modes with default active, got %q %+v", a.acp.currentMode, a.acp.modes)
	}
	a.acp.handleSetMode("m1", "plan")
	if a.acp.currentMode != "plan" {
		t.Fatalf("expected mode=plan, got %q", a.acp.currentMode)
	}

	// Verify prompt + follow_up queue + diff + image + usage stats.
	done := make(chan struct{})
	go func() {
		a.acp.handlePrompt("p1", "prompt", "", "slow first", nil)
		close(done)
	}()
	time.Sleep(40 * time.Millisecond)
	a.acp.handlePrompt("p2", "follow_up", "followUp", "queued second", nil)
	<-done

	if a.acp.stats.userMessages != 2 || a.acp.stats.outputTokens < 600 || a.acp.stats.contextWindow != 100000 {
		t.Fatalf("unexpected stats after 2 turns: %+v", a.acp.stats)
	}
	msgs, err := scanMessages(a.acp.sessionFile, 0)
	if err != nil {
		t.Fatalf("scanMessages: %v", err)
	}
	foundDiff := false
	foundImg := false
	for _, raw := range msgs {
		str := string(raw)
		if strings.Contains(str, `"diff":"--- a/foo.go`) {
			foundDiff = true
		}
		if strings.Contains(str, `"data":"iVBORw0KGgo="`) {
			foundImg = true
		}
	}
	if !foundDiff || !foundImg {
		t.Fatalf("expected persisted diff (%v) and image (%v) in %s", foundDiff, foundImg, a.acp.sessionFile)
	}

	// Verify set_session_name + forkACPSession.
	a.acp.handleSetSessionName("rn1", "Main Branch")
	newPath, newID, err := s.forkACPSession(a.acp.sessionFile)
	if err != nil {
		t.Fatalf("forkACPSession: %v", err)
	}
	if newID != "agy-fork-2" {
		t.Fatalf("expected agy-fork-2, got %q", newID)
	}
	forkMsgs, err := scanMessages(newPath, 0)
	if err != nil || len(forkMsgs) != len(msgs) {
		t.Fatalf("expected forked history len %d, got %d (err=%v)", len(msgs), len(forkMsgs), err)
	}
}
