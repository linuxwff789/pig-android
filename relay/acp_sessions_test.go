package main

import (
	"bufio"
	"context"
	"encoding/json"
	"fmt"
	"net"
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

func TestBuildUnifiedDiffContextHunksAndToolReplay(t *testing.T) {
	// Build a 30-line file where only line 15 changes; verify hunk diff stays compact.
	var oldLines, newLines []string
	for i := 1; i <= 30; i++ {
		oldLines = append(oldLines, fmt.Sprintf("line %02d", i))
		if i == 15 {
			newLines = append(newLines, "line 15 CHANGED")
		} else {
			newLines = append(newLines, fmt.Sprintf("line %02d", i))
		}
	}
	diff := buildUnifiedDiff("foo.go", strings.Join(oldLines, "\n"), strings.Join(newLines, "\n"))
	if !strings.Contains(diff, "--- a/foo.go") || !strings.Contains(diff, "-line 15") || !strings.Contains(diff, "+line 15 CHANGED") {
		t.Fatalf("unexpected hunk diff:\n%s", diff)
	}
	if strings.Contains(diff, "-line 01") || strings.Contains(diff, "+line 30") {
		t.Fatalf("expected unchanged distant lines omitted, got:\n%s", diff)
	}

	// Verify AGY session/load inline completed tool_call (0 tool_call_update frames)
	// produces BOTH toolCall AND toolResult with details.diff!
	c := newACPReplayCollector(backendAGY)
	payload, _ := json.Marshal(frame{
		"sessionId": "s1",
		"update": frame{
			"sessionUpdate": "tool_call",
			"toolCallId":    "tc-inline-1",
			"name":          "edit_file",
			"kind":          "edit",
			"status":        "completed",
			"title":         "File foo.go",
			"locations":     []frame{{"path": "foo.go"}},
			"args":          frame{"Path": "foo.go", "Target": "line 15", "Replacement": "line 15 CHANGED"},
			"content": []frame{{
				"type":    "diff",
				"path":    "foo.go",
				"oldText": strings.Join(oldLines, "\n"),
				"newText": strings.Join(newLines, "\n"),
			}},
		},
	})
	c.handleNotify("session/update", payload)
	msgs := c.finish()
	if len(msgs) != 2 {
		t.Fatalf("expected toolCall + toolResult from inline completed tool_call, got %d: %+v", len(msgs), msgs)
	}
	if msgs[1]["role"] != "toolResult" {
		t.Fatalf("expected toolResult, got %+v", msgs[1])
	}
	det, _ := msgs[1]["details"].(frame)
	if det == nil || !strings.Contains(fmt.Sprint(det["diff"]), "+line 15 CHANGED") {
		t.Fatalf("expected hunk diff on toolResult, got %+v", msgs[1])
	}
}

func TestConvertDSHV4UsageContextAndEditDiff(t *testing.T) {
	input := strings.Join([]string{
		`{"type":"session","version":4,"id":"dsh-u1","createdAt":1797907580020,"cwd":"/tmp/ws"}`,
		`{"type":"request/context","time":1797907580100,"data":{"provider":"eu","model":"deepseek-v4.1-flash","contextWindow":1000000}}`,
		`{"type":"user/message","time":1797907580200,"data":{"id":"u1","source":{"kind":"user"},"content":[{"type":"text","text":"edit it"}]}}`,
		`{"type":"assistant/message","time":1797907580300,"data":{"usage":{"inputTokens":500,"outputTokens":120,"cacheReadTokens":4000,"totalTokens":4620},"message":{"role":"assistant","content":[{"type":"text","text":"done"}]}}}`,
		`{"type":"tool/call","time":1797907580400,"data":{"callId":"e1","name":"edit","arguments":{"file_path":"a.go","old_string":"x := 1","new_string":"x := 2"}}}`,
		`{"type":"tool/result","time":1797907580500,"data":{"message":{"toolCallId":"e1","content":[{"type":"text","text":"updated"}]}}}`,
		`{"type":"tool/call","time":1797907580600,"data":{"callId":"p1","name":"apply_patch","arguments":{"input":"*** Begin Patch\n*** Update File: b.go\n@@\n-old\n+new\n*** End Patch"}}}`,
		`{"type":"tool/result","time":1797907580700,"data":{"message":{"toolCallId":"p1","content":[{"type":"text","text":"applied"}]}}}`,
	}, "\n")

	meta, msgs, err := convertDSHV4Stream(strings.NewReader(input))
	if err != nil {
		t.Fatalf("convertDSHV4Stream: %v", err)
	}
	if meta.ContextWindow != 1000000 {
		t.Fatalf("expected contextWindow=1000000, got %d", meta.ContextWindow)
	}
	// Verify assistant message preserved usage.
	u, _ := msgs[1]["usage"].(frame)
	if u == nil || u["cacheRead"] != int64(4000) || u["output"] != int64(120) {
		t.Fatalf("expected preserved usage, got %+v", msgs[1]["usage"])
	}
	// Verify edit and apply_patch toolResults carry details.diff.
	editDet, _ := msgs[3]["details"].(frame)
	if editDet == nil || !strings.Contains(fmt.Sprint(editDet["diff"]), "+x := 2") {
		t.Fatalf("expected synthesized edit diff, got %+v", msgs[3])
	}
	patchDet, _ := msgs[5]["details"].(frame)
	if patchDet == nil || !strings.Contains(fmt.Sprint(patchDet["diff"]), "+new") {
		t.Fatalf("expected apply_patch diff, got %+v", msgs[5])
	}

	// Write mirror and verify scanACPSessionStats reconstructs tokens & contextWindow.
	tmp := t.TempDir()
	mirror := filepath.Join(tmp, "acp-dsh", "dsh-u1.jsonl")
	if err := writeHydratedMirror(mirror, acpSessionHeader{
		Type: "session", Version: 3, MirrorRev: currentACPMirrorRev,
		ID: "dsh-u1", ACPSessionID: "dsh-u1", Backend: backendDSH,
		ContextWindow: meta.ContextWindow, Hydrated: true,
	}, "test", msgs, time.Now()); err != nil {
		t.Fatal(err)
	}
	st := scanACPSessionStats(mirror)
	if st.contextWindow != 1000000 || st.contextTokens != 4620 || st.cacheReadTokens != 4000 || st.toolCalls != 2 {
		t.Fatalf("unexpected scanned stats: %+v", st)
	}
	statsFrame := buildACPStatsFrame(acpSessionStats{contextWindow: 1048576}, 0)
	if _, ok := statsFrame["contextUsage"]; !ok {
		t.Fatalf("expected contextUsage even when used=0, got %+v", statsFrame)
	}
}

func TestACPBackendSwitchNoBlankSessionAndProcessReuse(t *testing.T) {
	py, err := exec.LookPath("python3")
	if err != nil {
		t.Skip("python3 not available")
	}
	tmp := t.TempDir()
	counterFile := filepath.Join(tmp, "counts.log")
	mockBin := filepath.Join(tmp, "mock-agy-lazy")
	script := "#!" + py + fmt.Sprintf(`
import json, sys, os

log_path = %q
with open(log_path, "a") as f:
    f.write("SPAWN\n")

for line in sys.stdin:
    line = line.strip()
    if not line:
        continue
    req = json.loads(line)
    rid = req.get("id")
    method = req.get("method")
    with open(log_path, "a") as f:
        f.write(method + "\n")
    if method == "initialize":
        sys.stdout.write(json.dumps({"jsonrpc":"2.0","id":rid,"result":{"protocolVersion":1,"agentCapabilities":{"sessionCapabilities":{"resume":{},"list":{},"close":{}}}}}) + "\n")
        sys.stdout.flush()
    elif method == "session/list":
        sys.stdout.write(json.dumps({"jsonrpc":"2.0","id":rid,"result":{"sessions":[]}}) + "\n")
        sys.stdout.flush()
    elif method == "session/new":
        sys.stdout.write(json.dumps({"jsonrpc":"2.0","id":rid,"result":{"sessionId":"lazy-1","models":{"currentModelId":"gemini-4-neon","availableModels":[{"modelId":"gemini-4-neon","name":"Gemini Neon"}]}}}) + "\n")
        sys.stdout.flush()
    elif method == "session/close":
        sys.stdout.write(json.dumps({"jsonrpc":"2.0","id":rid,"result":{}}) + "\n")
        sys.stdout.flush()
`, counterFile)
	if err := os.WriteFile(mockBin, []byte(script), 0o755); err != nil {
		t.Fatal(err)
	}

	sessionsDir := filepath.Join(tmp, "agent", "sessions")
	s := newSession("tok", tmp, filepath.Join(tmp, "ui"), sessionsDir, filepath.Join(tmp, "missing-pig"))
	defer s.stop()
	close(s.extReady)
	s.install.finish()
	s.backends.mu.Lock()
	s.backends.cfg.Commands[backendAGY] = mockBin
	s.backends.mu.Unlock()
	// Pre-populate cache to simulate a warmed installation.
	s.updateACPMeta(backendAGY, func(c *acpBackendCache) {
		c.Models = []acpModel{{Provider: backendAGY, ID: "gemini-4-neon", Name: "Gemini Neon", ContextWindow: 1048576}}
		c.CurrentModel = c.Models[0]
		c.ContextWindow = 1048576
		c.Commands = []map[string]any{{"name": "plan", "description": "Plan carefully"}}
	})

	// Switch PiG -> AGY -> PiG -> AGY and query state/models/commands/stats/new_session:
	// ZERO subprocesses should spawn and ZERO session/new calls should happen!
	for i := 0; i < 3; i++ {
		s.handleClientLine([]byte(`{"type":"relay_backend_select","id":"b1","backend":"agy"}`))
		s.handleClientLine([]byte(`{"type":"get_state","id":"s1"}`))
		s.handleClientLine([]byte(`{"type":"get_available_models","id":"m1"}`))
		s.handleClientLine([]byte(`{"type":"get_commands","id":"c1"}`))
		s.handleClientLine([]byte(`{"type":"get_session_stats","id":"st1"}`))
		s.handleClientLine([]byte(`{"type":"new_session","id":"n1","backend":"agy"}`))
		s.handleClientLine([]byte(`{"type":"relay_backend_select","id":"b2","backend":"pig"}`))
	}
	if _, err := os.Stat(counterFile); err == nil {
		raw, _ := os.ReadFile(counterFile)
		t.Fatalf("expected ZERO ACP subprocess spawns on backend switches with cached metadata, got:\n%s", string(raw))
	}
}

func TestACPTPSStatusAndDSHDurationMs(t *testing.T) {
	// Verify AGY cachedReadTokens + thoughtTokens parsing without double-counting.
	b := &acpBridge{backend: backendAGY}
	b.turnStartAt = time.Now().Add(-500 * time.Millisecond)
	b.stepStartAt = b.turnStartAt
	b.firstTokAt = time.Now().Add(-400 * time.Millisecond)
	b.applyUsagePayload(json.RawMessage(`{"used":10087,"size":1048576,"_meta":{"antigravity":{"turnUsage":{"inputTokens":10064,"outputTokens":23,"cachedReadTokens":512,"thoughtTokens":21}}}}`))
	if !b.turnUsageApplied || b.stats.cacheReadTokens != 512 || b.stats.contextWindow != 1048576 || b.turnOutputTokens != 23 {
		t.Fatalf("unexpected AGY usage state: applied=%v cacheR=%d ctxWin=%d out=%d", b.turnUsageApplied, b.stats.cacheReadTokens, b.stats.contextWindow, b.turnOutputTokens)
	}
	if tok := estimateStreamTokens("你好世界 hello world"); tok < 6 {
		t.Fatalf("expected estimated tokens >= 6, got %v", tok)
	}

	// Verify DSH v4 step/start -> assistant/message computes durationMs for history TPS.
	input := strings.Join([]string{
		`{"type":"session","version":4,"id":"dsh-dur","createdAt":1797907580000,"cwd":"/tmp/ws"}`,
		`{"type":"step/start","time":1797907581000,"data":{"turn":1,"step":1}}`,
		`{"type":"assistant/message","time":1797907583500,"data":{"usage":{"inputTokens":200,"outputTokens":250,"totalTokens":450},"message":{"role":"assistant","content":[{"type":"text","text":"fast reply"}]}}}`,
	}, "\n")
	_, msgs, err := convertDSHV4Stream(strings.NewReader(input))
	if err != nil || len(msgs) != 1 {
		t.Fatalf("convertDSHV4Stream: err=%v msgs=%d", err, len(msgs))
	}
	if msgs[0]["durationMs"] != int64(2500) {
		t.Fatalf("expected durationMs=2500, got %+v", msgs[0]["durationMs"])
	}
}

func TestACPConcurrentNewSessionWhileBusyNoCrosstalk(t *testing.T) {
	py, err := exec.LookPath("python3")
	if err != nil {
		t.Skip("python3 not available")
	}
	tmp := t.TempDir()
	mockBin := filepath.Join(tmp, "mock-acp-concurrent")
	script := "#!" + py + `
import json, sys, threading, time

lock = threading.Lock()
def send(obj):
    with lock:
        sys.stdout.write(json.dumps(obj) + "\n")
        sys.stdout.flush()

seq = 0
def handle_prompt(rid, sid, text):
    if sid == "s-1":
        time.sleep(0.15)
        send({"jsonrpc":"2.0","method":"session/update","params":{"sessionId":sid,"update":{"sessionUpdate":"agent_message_chunk","content":{"type":"text","text":"OLD_SESSION_OUTPUT"}}}})
        time.sleep(0.05)
        send({"jsonrpc":"2.0","id":rid,"result":{"stopReason":"end_turn"}})
    else:
        send({"jsonrpc":"2.0","method":"session/update","params":{"sessionId":sid,"update":{"sessionUpdate":"agent_message_chunk","content":{"type":"text","text":"NEW_SESSION_OUTPUT"}}}})
        send({"jsonrpc":"2.0","id":rid,"result":{"stopReason":"end_turn"}})

for line in sys.stdin:
    line = line.strip()
    if not line:
        continue
    req = json.loads(line)
    rid = req.get("id")
    method = req.get("method")
    if method == "initialize":
        send({"jsonrpc":"2.0","id":rid,"result":{"protocolVersion":1,"agentCapabilities":{"sessionCapabilities":{"resume":{},"close":{}}}}})
    elif method == "session/new":
        seq += 1
        send({"jsonrpc":"2.0","id":rid,"result":{"sessionId":f"s-{seq}","models":{"currentModelId":"m1","availableModels":[{"modelId":"m1","name":"M1"}]}}})
    elif method == "session/prompt":
        sid = req["params"]["sessionId"]
        text = req["params"]["prompt"][0].get("text", "")
        threading.Thread(target=handle_prompt, args=(rid, sid, text), daemon=True).start()
    elif method == "session/close":
        send({"jsonrpc":"2.0","id":rid,"result":{}})
`
	if err := os.WriteFile(mockBin, []byte(script), 0o755); err != nil {
		t.Fatal(err)
	}

	sessionsDir := filepath.Join(tmp, "agent", "sessions")
	s := newSession("tok", tmp, filepath.Join(tmp, "ui"), sessionsDir, filepath.Join(tmp, "missing-pig"))
	defer s.stop()
	close(s.extReady)
	s.install.finish()
	s.backends.mu.Lock()
	s.backends.cfg.Commands[backendAGY] = mockBin
	s.backends.mu.Unlock()
	_ = s.backends.setActiveBackend(backendAGY)

	// Start session 1 and kick off a slow turn.
	a1, err := s.ensureAgent("", false)
	if err != nil {
		t.Fatalf("ensureAgent #1: %v", err)
	}
	done1 := make(chan struct{})
	go func() {
		a1.acp.handlePrompt("p1", "prompt", "", "slow task", nil)
		close(done1)
	}()
	time.Sleep(30 * time.Millisecond)

	// While session 1 is busy, click "+" (new_session) and run a prompt in session 2!
	s.handleClientLine([]byte(`{"type":"new_session","id":"n1","backend":"agy"}`))
	a2, err := s.ensureAgent("", false)
	if err != nil {
		t.Fatalf("ensureAgent #2: %v", err)
	}
	if a1 == a2 {
		t.Fatalf("expected distinct agentProc for new session while old is busy")
	}
	a2.acp.handlePrompt("p2", "prompt", "", "quick task", nil)
	<-done1

	// Verify session 1 persisted ONLY OLD_SESSION_OUTPUT and session 2 persisted ONLY NEW_SESSION_OUTPUT!
	m1, err := scanMessages(a1.acp.sessionFile, 0)
	if err != nil {
		t.Fatalf("scanMessages s1: %v", err)
	}
	m2, err := scanMessages(a2.acp.sessionFile, 0)
	if err != nil {
		t.Fatalf("scanMessages s2: %v", err)
	}
	s1Text := fmt.Sprintf("%s", m1)
	s2Text := fmt.Sprintf("%s", m2)
	if !strings.Contains(s1Text, "OLD_SESSION_OUTPUT") || strings.Contains(s1Text, "NEW_SESSION_OUTPUT") {
		t.Fatalf("session 1 crosstalk or missing output: %s", s1Text)
	}
	if !strings.Contains(s2Text, "NEW_SESSION_OUTPUT") || strings.Contains(s2Text, "OLD_SESSION_OUTPUT") {
		t.Fatalf("session 2 crosstalk or missing output: %s", s2Text)
	}
}

func TestACPPlanFromUpdateStepsAndSessionPlan(t *testing.T) {
	// Verify AGY `update_steps` tool args extract structured plan steps + JSON widget + status text.
	rawArgs := json.RawMessage(`{"steps":[{"title":"Inspect repo","status":"done"},{"title":"Implement fix","status":"in_progress"},{"title":"Run tests","status":"pending"}]}`)
	title, steps, ok := extractPlanStepsFromTool("update_steps", rawArgs)
	if !ok || len(steps) != 3 {
		t.Fatalf("expected 3 steps from update_steps, got ok=%v len=%d", ok, len(steps))
	}
	if !steps[0].Done || steps[1].Status != "in_progress" || steps[2].Done {
		t.Fatalf("unexpected parsed steps: %+v", steps)
	}
	jsonWidget := buildPlanWidgetJSON(title, steps)
	if !strings.Contains(jsonWidget, `"status":"in_progress"`) || !strings.Contains(jsonWidget, `"Implement fix"`) {
		t.Fatalf("unexpected plan widget json: %s", jsonWidget)
	}
	statusText := buildPlanStatusText(steps)
	if !strings.Contains(statusText, "1/3") || !strings.Contains(statusText, "Implement fix") {
		t.Fatalf("unexpected plan status text: %q", statusText)
	}
}

func TestACPTrackedSubagentsAndBackgroundTasks(t *testing.T) {
	tr := newACPTaskTracker()

	// 1. Subagent launched via invoke_subagent, then re-keyed to conversationId.
	if !tr.onToolStart("call-sub-1", "invoke_subagent", json.RawMessage(`{"TypeName":"research","Role":"Codebase Researcher","Prompt":"Inspect relay code"}`)) {
		t.Fatalf("expected invoke_subagent start to be tracked")
	}
	if !tr.onToolFinish("call-sub-1", "invoke_subagent", json.RawMessage(`{"TypeName":"research","Role":"Codebase Researcher"}`), "Subagent launched. conversationId: sub-conv-99", false) {
		t.Fatalf("expected invoke_subagent finish to update tracker")
	}

	// 2. Background run_command emitting task id in output.
	if tr.onToolStart("call-cmd-1", "run_command", json.RawMessage(`{"CommandLine":"gh run watch","toolSummary":"Watch CI"}`)) {
		t.Fatalf("non-daemon run_command should not track on start")
	}
	if !tr.onToolFinish("call-cmd-1", "run_command", json.RawMessage(`{"CommandLine":"gh run watch","toolSummary":"Watch CI"}`), "Command running in background.\nTask ID: task-42", false) {
		t.Fatalf("background run_command should track on finish when Task ID is reported")
	}

	// 3. Scheduled job.
	if !tr.onToolStart("call-sched-1", "schedule", json.RawMessage(`{"CronExpression":"*/5 * * * *","Prompt":"Check build"}`)) {
		t.Fatalf("schedule should track on start")
	}

	st := tr.statusText()
	if !strings.Contains(st, "1 子代理") || !strings.Contains(st, "1 后台任务") || !strings.Contains(st, "1 定时") {
		t.Fatalf("unexpected statusText: %q", st)
	}
	wj := tr.widgetJSON()
	if !strings.Contains(wj, `"sub-conv-99"`) || !strings.Contains(wj, `"task-42"`) || !strings.Contains(wj, `"schedule"`) {
		t.Fatalf("unexpected widgetJSON: %s", wj)
	}

	// 4. Kill background task via manage_task and kill subagent via manage_subagents.
	if !tr.onToolFinish("call-mt-1", "manage_task", json.RawMessage(`{"Action":"kill","TaskId":"task-42"}`), "killed", false) {
		t.Fatalf("expected manage_task(kill) to update task-42")
	}
	if !tr.onToolFinish("call-ms-1", "manage_subagents", json.RawMessage(`{"Action":"kill","ConversationIds":["sub-conv-99"]}`), "killed", false) {
		t.Fatalf("expected manage_subagents(kill) to update sub-conv-99")
	}
	stAfter := tr.statusText()
	if strings.Contains(stAfter, "子代理") || strings.Contains(stAfter, "后台任务") || !strings.Contains(stAfter, "1 定时") {
		t.Fatalf("unexpected statusText after kills: %q", stAfter)
	}
	// Finished/killed tasks must disappear from widgetJSON; only running schedule remains.
	wjAfter := tr.widgetJSON()
	if strings.Contains(wjAfter, "task-42") || strings.Contains(wjAfter, "sub-conv-99") || !strings.Contains(wjAfter, "schedule") {
		t.Fatalf("expected finished tasks to be removed from widgetJSON, got: %s", wjAfter)
	}
}

func TestSwitchFromACPToPiGStartsPiGAndLoadsModelsAndCommands(t *testing.T) {
	py, err := exec.LookPath("python3")
	if err != nil {
		t.Skip("python3 not available")
	}
	tmp := t.TempDir()
	mockPiG := filepath.Join(tmp, "mock-pig")
	script := "#!" + py + `
import json, sys

for line in sys.stdin:
    line = line.strip()
    if not line:
        continue
    req = json.loads(line)
    rid = req.get("id")
    typ = req.get("type")
    if typ == "get_available_models":
        sys.stdout.write(json.dumps({"id":rid,"type":"response","command":typ,"success":True,"data":{"models":[{"provider":"eu","id":"deepseek-v4","name":"DeepSeek V4"}]}}) + "\n")
    elif typ == "get_commands":
        sys.stdout.write(json.dumps({"id":rid,"type":"response","command":typ,"success":True,"data":{"commands":[{"name":"provider-ui","description":"Manage providers"}]}}) + "\n")
    elif typ == "get_state":
        sys.stdout.write(json.dumps({"id":rid,"type":"response","command":typ,"success":True,"data":{"model":{"provider":"eu","id":"deepseek-v4"}}}) + "\n")
    else:
        sys.stdout.write(json.dumps({"id":rid,"type":"response","command":typ,"success":True,"data":{}}) + "\n")
    sys.stdout.flush()
`
	if err := os.WriteFile(mockPiG, []byte(script), 0o755); err != nil {
		t.Fatal(err)
	}

	sessionsDir := filepath.Join(tmp, "agent", "sessions")
	s := newSession("tok", tmp, filepath.Join(tmp, "ui"), sessionsDir, mockPiG)
	defer s.stop()
	close(s.extReady)
	s.install.finish()

	server, client := net.Pipe()
	defer server.Close()
	defer client.Close()
	s.conn, s.out, s.connGen = server, &connWriter{conn: server}, 1
	reader := bufio.NewReader(client)

	readUntil := func(match func(map[string]any) bool) map[string]any {
		deadline := time.Now().Add(5 * time.Second)
		for time.Now().Before(deadline) {
			_ = client.SetReadDeadline(deadline)
			raw, err := reader.ReadBytes('\n')
			if err != nil {
				t.Fatalf("readUntil failed: %v", err)
			}
			var m map[string]any
			if json.Unmarshal(raw, &m) == nil && match(m) {
				return m
			}
		}
		t.Fatal("readUntil timed out")
		return nil
	}

	// Start on AGY, then switch back to PiG.
	go func() {
		s.handleClientLine([]byte(`{"type":"relay_backend_select","id":"b1","backend":"agy"}`))
		s.handleClientLine([]byte(`{"type":"relay_backend_select","id":"b2","backend":"pig"}`))
		s.handleClientLine([]byte(`{"type":"get_available_models","id":"m1"}`))
		s.handleClientLine([]byte(`{"type":"get_commands","id":"c1"}`))
	}()

	_ = readUntil(func(m map[string]any) bool { return m["type"] == "relay_backend_selected" && m["id"] == "b2" })
	modelsResp := readUntil(func(m map[string]any) bool { return m["type"] == "response" && m["id"] == "m1" })
	cmdsResp := readUntil(func(m map[string]any) bool { return m["type"] == "response" && m["id"] == "c1" })

	mData, _ := modelsResp["data"].(map[string]any)
	mList, _ := mData["models"].([]any)
	if len(mList) != 1 {
		t.Fatalf("expected 1 PiG model after switching from ACP, got %+v", modelsResp)
	}
	cData, _ := cmdsResp["data"].(map[string]any)
	cList, _ := cData["commands"].([]any)
	if len(cList) != 1 {
		t.Fatalf("expected provider-ui command after switching from ACP, got %+v", cmdsResp)
	}
}

func TestACPSteerWaitsForCancelAndRetriesRace(t *testing.T) {
	py, err := exec.LookPath("python3")
	if err != nil {
		t.Skip("python3 not available")
	}
	tmp := t.TempDir()
	mockBin := filepath.Join(tmp, "mock-acp-steer")
	script := "#!" + py + `
import json, sys, threading, time

lock = threading.Lock()
def send(obj):
    with lock:
        sys.stdout.write(json.dumps(obj) + "\n")
        sys.stdout.flush()

cancelling = False
active_rid = None
steer_attempts = 0

def finish_cancel(rid):
    global cancelling, active_rid
    time.sleep(0.12)
    send({"jsonrpc":"2.0","id":rid,"result":{"stopReason":"cancelled"}})
    time.sleep(0.08)
    with lock:
        cancelling = False
        active_rid = None

for line in sys.stdin:
    line = line.strip()
    if not line:
        continue
    req = json.loads(line)
    rid = req.get("id")
    method = req.get("method")
    if method == "initialize":
        send({"jsonrpc":"2.0","id":rid,"result":{"protocolVersion":1,"agentCapabilities":{"sessionCapabilities":{"resume":{},"close":{}}}}})
    elif method == "session/new":
        send({"jsonrpc":"2.0","id":rid,"result":{"sessionId":"s-steer","models":{"currentModelId":"m1","availableModels":[{"modelId":"m1","name":"M1"}]}}})
    elif method == "session/cancel":
        with lock:
            cancelling = True
            if active_rid is not None:
                threading.Thread(target=finish_cancel, args=(active_rid,), daemon=True).start()
    elif method == "session/prompt":
        text = req["params"]["prompt"][0].get("text", "")
        if text == "long-first":
            with lock:
                active_rid = rid
            send({"jsonrpc":"2.0","method":"session/update","params":{"sessionId":"s-steer","update":{"sessionUpdate":"agent_message_chunk","content":{"type":"text","text":"working..."}}}})
        else:
            steer_attempts += 1
            if steer_attempts == 1:
                send({"jsonrpc":"2.0","id":rid,"error":{"code":-32603,"message":"Can't add this prompt to session s-steer: the running prompt is being cancelled; wait for it to finish, then send this prompt again"}})
            else:
                send({"jsonrpc":"2.0","method":"session/update","params":{"sessionId":"s-steer","update":{"sessionUpdate":"agent_message_chunk","content":{"type":"text","text":"STEER_OK"}}}})
                send({"jsonrpc":"2.0","id":rid,"result":{"stopReason":"end_turn"}})
    elif method == "session/close":
        send({"jsonrpc":"2.0","id":rid,"result":{}})
`
	if err := os.WriteFile(mockBin, []byte(script), 0o755); err != nil {
		t.Fatal(err)
	}

	sessionsDir := filepath.Join(tmp, "agent", "sessions")
	s := newSession("tok", tmp, filepath.Join(tmp, "ui"), sessionsDir, filepath.Join(tmp, "missing-pig"))
	defer s.stop()
	close(s.extReady)
	s.install.finish()
	s.backends.mu.Lock()
	s.backends.cfg.Commands[backendAGY] = mockBin
	s.backends.mu.Unlock()
	_ = s.backends.setActiveBackend(backendAGY)

	a, err := s.ensureAgent("", false)
	if err != nil {
		t.Fatalf("ensureAgent: %v", err)
	}
	done := make(chan struct{})
	go func() {
		a.acp.handlePrompt("p1", "prompt", "", "long-first", nil)
		close(done)
	}()
	time.Sleep(60 * time.Millisecond)
	a.acp.handlePrompt("p2", "prompt", "steer", "urgent-steer", nil)
	<-done

	msgs, err := scanMessages(a.acp.sessionFile, 0)
	if err != nil {
		t.Fatalf("scanMessages: %v", err)
	}
	joined := fmt.Sprintf("%s", msgs)
	if !strings.Contains(joined, "STEER_OK") {
		t.Fatalf("expected steered prompt to succeed with STEER_OK, got: %s", joined)
	}
}

func TestACPTPSBurstRateAndTurnUsageCumulativeDedup(t *testing.T) {
	b := &acpBridge{backend: backendAGY, taskTracker: newACPTaskTracker()}
	b.turnStartAt = time.Now().Add(-10 * time.Second)

	// Cumulative turnUsage across 3 steps must NOT sum quadratically.
	b.applyUsagePayload(json.RawMessage(`{"used":1000,"size":1048576,"_meta":{"antigravity":{"turnUsage":{"inputTokens":900,"outputTokens":100,"cachedReadTokens":500}}}}`))
	b.applyUsagePayload(json.RawMessage(`{"used":1500,"size":1048576,"_meta":{"antigravity":{"turnUsage":{"inputTokens":1200,"outputTokens":250,"cachedReadTokens":900}}}}`))
	b.applyUsagePayload(json.RawMessage(`{"used":2000,"size":1048576,"_meta":{"antigravity":{"turnUsage":{"inputTokens":1500,"outputTokens":400,"cachedReadTokens":1200}}}}`))
	if b.turnOutputTokens != 400 || b.stats.outputTokens != 400 || b.stats.cacheReadTokens != 1200 {
		t.Fatalf("cumulative turnUsage double-counted: turnOut=%d statsOut=%d cacheR=%d", b.turnOutputTokens, b.stats.outputTokens, b.stats.cacheReadTokens)
	}

	// Opening chunk of a new burst after an 8s idle gap must NOT emit a
	// bogus single-shot 3000+ tok/s reading and must NOT add the 8s gap.
	b.firstTokAt = time.Now().Add(-8 * time.Second)
	b.lastTokAt = time.Now().Add(-8 * time.Second)
	b.activeGenDur = 200 * time.Millisecond
	b.turnEstOutTokens = 20
	if got := b.recordStreamTokensLocked("这是一段快速生成的中文文本测试"); got != "" {
		t.Fatalf("expected opening burst chunk to not emit single-shot TPS, got %q", got)
	}
	if b.activeGenDur > time.Second {
		t.Fatalf("expected activeGenDur to exclude 8s idle gap, got %v", b.activeGenDur)
	}

	// Verify overlapping command promotion + manage_task upsert.
	if !b.taskTracker.promoteActiveCommand("call-bg-1", "run_command", json.RawMessage(`{"toolSummary":"Watch CI","CommandLine":"gh run watch"}`)) {
		t.Fatalf("expected promoteActiveCommand to add running command")
	}
	if !b.taskTracker.onToolStart("call-mt-2", "manage_task", json.RawMessage(`{"Action":"status","TaskId":"conv/task-99"}`)) {
		t.Fatalf("expected manage_task(status) to upsert unknown background task")
	}
	wj := b.taskTracker.widgetJSON()
	if !strings.Contains(wj, `"Watch CI"`) || !strings.Contains(wj, `"task-99"`) {
		t.Fatalf("unexpected task widget json: %s", wj)
	}
}

func TestMultiAgentConcurrentRunAndSwitchWithoutBlocking(t *testing.T) {
	py, err := exec.LookPath("python3")
	if err != nil {
		t.Skip("python3 not available")
	}
	tmp := t.TempDir()
	mockAGY := filepath.Join(tmp, "mock-agy-busy")
	agyScript := "#!" + py + `
import json, sys, threading, time

lock = threading.Lock()
def send(obj):
    with lock:
        sys.stdout.write(json.dumps(obj) + "\n")
        sys.stdout.flush()

def run_slow(rid):
    send({"jsonrpc":"2.0","method":"session/update","params":{"sessionId":"agy-busy-1","update":{"sessionUpdate":"agent_message_chunk","content":{"type":"text","text":"AGY_PART_1 "}}}})
    time.sleep(0.35)
    send({"jsonrpc":"2.0","method":"session/update","params":{"sessionId":"agy-busy-1","update":{"sessionUpdate":"agent_message_chunk","content":{"type":"text","text":"AGY_PART_2"}}}})
    send({"jsonrpc":"2.0","id":rid,"result":{"stopReason":"end_turn"}})

for line in sys.stdin:
    line = line.strip()
    if not line:
        continue
    req = json.loads(line)
    rid = req.get("id")
    method = req.get("method")
    if method == "initialize":
        send({"jsonrpc":"2.0","id":rid,"result":{"protocolVersion":1,"agentCapabilities":{"sessionCapabilities":{"resume":{},"close":{}}}}})
    elif method == "session/new":
        send({"jsonrpc":"2.0","id":rid,"result":{"sessionId":"agy-busy-1","models":{"currentModelId":"m1","availableModels":[{"modelId":"m1","name":"M1"}]}}})
    elif method == "session/prompt":
        threading.Thread(target=run_slow, args=(rid,), daemon=True).start()
    elif method == "session/close":
        send({"jsonrpc":"2.0","id":rid,"result":{}})
`
	if err := os.WriteFile(mockAGY, []byte(agyScript), 0o755); err != nil {
		t.Fatal(err)
	}

	mockPiG := filepath.Join(tmp, "mock-pig-concurrent")
	pigScript := "#!" + py + `
import json, sys

for line in sys.stdin:
    line = line.strip()
    if not line:
        continue
    req = json.loads(line)
    rid = req.get("id")
    typ = req.get("type")
    if typ == "get_available_models":
        sys.stdout.write(json.dumps({"id":rid,"type":"response","command":typ,"success":True,"data":{"models":[{"provider":"eu","id":"deepseek-v4","name":"DeepSeek V4"}]}}) + "\n")
    elif typ == "get_commands":
        sys.stdout.write(json.dumps({"id":rid,"type":"response","command":typ,"success":True,"data":{"commands":[{"name":"provider-ui","description":"Providers"}]}}) + "\n")
    else:
        sys.stdout.write(json.dumps({"id":rid,"type":"response","command":typ,"success":True,"data":{}}) + "\n")
    sys.stdout.flush()
`
	if err := os.WriteFile(mockPiG, []byte(pigScript), 0o755); err != nil {
		t.Fatal(err)
	}

	sessionsDir := filepath.Join(tmp, "agent", "sessions")
	s := newSession("tok", tmp, filepath.Join(tmp, "ui"), sessionsDir, mockPiG)
	defer s.stop()
	close(s.extReady)
	s.install.finish()
	s.backends.mu.Lock()
	s.backends.cfg.Commands[backendAGY] = mockAGY
	s.backends.mu.Unlock()
	_ = s.backends.setActiveBackend(backendAGY)

	server, client := net.Pipe()
	defer server.Close()
	defer client.Close()
	s.conn, s.out, s.connGen = server, &connWriter{conn: server}, 1
	reader := bufio.NewReader(client)

	readUntil := func(match func(map[string]any) bool) map[string]any {
		deadline := time.Now().Add(6 * time.Second)
		for time.Now().Before(deadline) {
			_ = client.SetReadDeadline(deadline)
			raw, err := reader.ReadBytes('\n')
			if err != nil {
				t.Fatalf("readUntil failed: %v", err)
			}
			var m map[string]any
			if json.Unmarshal(raw, &m) == nil && match(m) {
				return m
			}
		}
		t.Fatal("readUntil timed out")
		return nil
	}

	// 1. Start a slow AGY turn in background.
	agyAgent, err := s.ensureAgent("", false)
	if err != nil {
		t.Fatalf("ensureAgent AGY: %v", err)
	}
	agyDone := make(chan struct{})
	go func() {
		agyAgent.acp.handlePrompt("p-agy", "prompt", "", "slow agy task", nil)
		close(agyDone)
	}()

	// Wait until AGY is actively streaming.
	_ = readUntil(func(m map[string]any) bool { return m["type"] == "message_update" })

	// 2. While AGY is STILL busy, switch to PiG and query models + commands!
	go func() {
		s.handleClientLine([]byte(`{"type":"relay_backend_select","id":"sw-pig","backend":"pig"}`))
		s.handleClientLine([]byte(`{"type":"get_available_models","id":"m-pig"}`))
		s.handleClientLine([]byte(`{"type":"get_commands","id":"c-pig"}`))
	}()

	selPiG := readUntil(func(m map[string]any) bool { return m["type"] == "relay_backend_selected" && m["id"] == "sw-pig" })
	if selPiG["backend"] != backendPiG {
		t.Fatalf("expected switch to pig while AGY busy, got %+v", selPiG)
	}
	mResp := readUntil(func(m map[string]any) bool { return m["type"] == "response" && m["id"] == "m-pig" })
	cResp := readUntil(func(m map[string]any) bool { return m["type"] == "response" && m["id"] == "c-pig" })
	mData, _ := mResp["data"].(map[string]any)
	cData, _ := cResp["data"].(map[string]any)
	if len(mData["models"].([]any)) != 1 || len(cData["commands"].([]any)) != 1 {
		t.Fatalf("expected PiG models & commands while AGY busy, got models=%+v cmds=%+v", mResp, cResp)
	}

	// 3. Switch back to AGY while PiG stays parked: should resume AGY session path!
	go func() {
		s.handleClientLine([]byte(`{"type":"relay_backend_select","id":"sw-agy","backend":"agy"}`))
	}()
	selAGY := readUntil(func(m map[string]any) bool { return m["type"] == "relay_backend_selected" && m["id"] == "sw-agy" })
	if selAGY["sessionPath"] != agyAgent.acp.sessionFile {
		t.Fatalf("expected switch back to AGY to restore sessionPath=%q, got %+v", agyAgent.acp.sessionFile, selAGY)
	}
	// Drain client socket while AGY finishes so net.Pipe writes don't block.
	drainDone := make(chan struct{})
	go func() {
		defer close(drainDone)
		for {
			_ = client.SetReadDeadline(time.Now().Add(2 * time.Second))
			raw, err := reader.ReadBytes('\n')
			if err != nil {
				return
			}
			var m map[string]any
			if json.Unmarshal(raw, &m) == nil && m["type"] == "agent_settled" {
				return
			}
		}
	}()
	<-agyDone
	<-drainDone

	// Verify AGY finished cleanly in background and saved BOTH chunks.
	msgs, err := scanMessages(agyAgent.acp.sessionFile, 0)
	if err != nil {
		t.Fatalf("scanMessages AGY: %v", err)
	}
	joined := fmt.Sprintf("%s", msgs)
	if !strings.Contains(joined, "AGY_PART_1") || !strings.Contains(joined, "AGY_PART_2") {
		t.Fatalf("expected AGY background turn to complete intact, got %s", joined)
	}
}

func TestSwitchSessionCrossBackendUpdatesActiveBackend(t *testing.T) {
	tmp := t.TempDir()
	sessionsDir := filepath.Join(tmp, "agent", "sessions")
	agyFile := filepath.Join(sessionsDir, "acp-agy", "s1.jsonl")
	if err := os.MkdirAll(filepath.Dir(agyFile), 0o700); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(agyFile, []byte(`{"type":"session","id":"s1","backend":"agy"}`+"\n"), 0o600); err != nil {
		t.Fatal(err)
	}
	s := newSession("tok", tmp, filepath.Join(tmp, "ui"), sessionsDir, filepath.Join(tmp, "missing-pig"))
	defer s.stop()
	close(s.extReady)
	s.install.finish()

	_ = s.backends.setActiveBackend(backendPiG)
	s.switchTo(agyFile)
	if got := s.currentBackend(); got != backendAGY {
		t.Fatalf("expected switchTo(acp-agy) to update activeBackend to agy, got %q", got)
	}
}

func TestACPSetModelRejectsForeignBackendModel(t *testing.T) {
	b := &acpBridge{
		backend: backendAGY,
		models: []acpModel{
			{Provider: backendAGY, ID: "gemini-4-neon", Name: "Gemini Neon", ContextWindow: 1048576},
		},
		currentModel: acpModel{Provider: backendAGY, ID: "gemini-4-neon", Name: "Gemini Neon", ContextWindow: 1048576},
	}
	b.handleSetModel("m1", "eu", "cheap/deepseek-v4.1-flash-1214")
	if b.currentModel.Provider != backendAGY || b.currentModel.ID != "gemini-4-neon" {
		t.Fatalf("foreign PiG model overwrote AGY currentModel: %+v", b.currentModel)
	}
}

func TestAGYUsageJSONParsingAndCommand(t *testing.T) {
	raw := []byte("ERROR: logging before google.Init: timezone info\n" +
		`{"status":"SUCCESS","response":"Gemini Models\tWeekly\t72%","command":{"name":"usage","data":{"description":"Shared limits","groups":[{"name":"Gemini Models","description":"Models within this group: Gemini Neon","buckets":[{"id":"gemini-weekly","name":"Weekly Limit Remaining","window":"weekly","remaining_fraction":0.7239,"reset_time":"2027-01-08T17:33:14Z"},{"id":"gemini-5h","name":"Five Hour Limit Remaining","window":"5h","remaining_fraction":0.78,"reset_time":"2027-01-02T09:42:56Z"}]}]}}}`)
	parsed, err := parseAGYUsageOutput(raw)
	if err != nil {
		t.Fatalf("parseAGYUsageOutput failed: %v", err)
	}
	if len(parsed.Groups) != 1 || len(parsed.Groups[0].Buckets) != 2 {
		t.Fatalf("unexpected parsed groups: %+v", parsed)
	}
	if parsed.Groups[0].Buckets[0].Window != "weekly" || parsed.Groups[0].Buckets[0].RemainingFraction < 0.72 {
		t.Fatalf("unexpected bucket 0: %+v", parsed.Groups[0].Buckets[0])
	}
	if parsed.Groups[0].Buckets[1].Window != "5h" || parsed.Groups[0].Buckets[1].ResetTime != "2027-01-02T09:42:56Z" {
		t.Fatalf("unexpected bucket 1: %+v", parsed.Groups[0].Buckets[1])
	}

	// End-to-end mock agy binary via relay_backend_usage frame.
	py, err := exec.LookPath("python3")
	if err != nil {
		t.Skip("python3 not available")
	}
	tmp := t.TempDir()
	mockAGY := filepath.Join(tmp, "mock-agy-usage")
	script := "#!" + py + `
import json, sys
if len(sys.argv) >= 2 and sys.argv[1] == "usage":
    print(json.dumps({
        "status": "SUCCESS",
        "response": "Gemini Models\t5h\t85%",
        "command": {"name": "usage", "data": {"groups": [{"name": "Gemini Models", "buckets": [{"id": "g5h", "name": "Five Hour", "window": "5h", "remaining_fraction": 0.85}]}]}}
    }))
`
	if err := os.WriteFile(mockAGY, []byte(script), 0o755); err != nil {
		t.Fatal(err)
	}
	agyUsageCacheMu.Lock()
	agyUsageCache = nil
	agyUsageCacheAt = time.Time{}
	agyUsageCacheMu.Unlock()

	sessionsDir := filepath.Join(tmp, "agent", "sessions")
	s := newSession("tok", tmp, filepath.Join(tmp, "ui"), sessionsDir, filepath.Join(tmp, "missing-pig"))
	defer s.stop()
	close(s.extReady)
	s.install.finish()
	s.backends.mu.Lock()
	s.backends.cfg.Commands[backendAGY] = mockAGY
	s.backends.mu.Unlock()

	server, client := net.Pipe()
	defer server.Close()
	defer client.Close()
	s.conn, s.out, s.connGen = server, &connWriter{conn: server}, 1
	reader := bufio.NewReader(client)

	go s.handleClientLine([]byte(`{"type":"relay_backend_usage","id":"u1","backend":"agy","force":true}`))
	_ = client.SetReadDeadline(time.Now().Add(5 * time.Second))
	line, err := reader.ReadBytes('\n')
	if err != nil {
		t.Fatalf("read relay_backend_usage: %v", err)
	}
	var resp map[string]any
	if err := json.Unmarshal(line, &resp); err != nil {
		t.Fatalf("unmarshal: %v", err)
	}
	if resp["type"] != "relay_backend_usage" || resp["backend"] != backendAGY || resp["usage"] == nil {
		t.Fatalf("unexpected relay_backend_usage response: %+v", resp)
	}
}

func TestReplayAgentSyncsThinkingStatusStartedAtAndToolArgs(t *testing.T) {
	s, m := memSession(t)
	a := &agentProc{
		backend:     backendAGY,
		activeTools: map[string]toolProgress{},
		pendingUI:   map[string]json.RawMessage{},
		widgets:     map[string]json.RawMessage{},
		statuses:    map[string]json.RawMessage{},
	}
	a.trackFrame(s, []byte(`{"type":"agent_start"}`))
	a.trackFrame(s, []byte(`{"type":"message_update","assistantMessageEvent":{"type":"thinking_delta","delta":"先检查配置"}}`))
	a.trackFrame(s, []byte(`{"type":"message_update","assistantMessageEvent":{"type":"text_delta","delta":"正在处理"}}`))
	a.trackFrame(s, []byte(`{"type":"tool_execution_start","toolCallId":"tc-1","toolName":"run_command","args":{"CommandLine":"go test ./..."}}`))
	a.trackFrame(s, []byte(`{"type":"extension_ui_request","method":"setWidget","widgetKey":"plan","widgetPlacement":"aboveEditor","widgetLines":["{\"plan\":{\"title\":\"计划\",\"steps\":[{\"text\":\"A\",\"done\":false,\"status\":\"in_progress\"}]}}"]}`))

	s.replayAgent(a)
	frames := m.frames(t)
	var sawResume, sawTool, sawPlan bool
	for _, f := range frames {
		switch f["type"] {
		case "relay_resume":
			sawResume = true
			if f["text"] != "正在处理" || f["thinking"] != "先检查配置" || f["status"] != "tool:run_command" || f["busy"] != true {
				t.Fatalf("unexpected relay_resume payload: %+v", f)
			}
			if started, _ := f["startedAt"].(float64); started <= 0 {
				t.Fatalf("expected positive startedAt in relay_resume, got %+v", f)
			}
		case "relay_tool":
			sawTool = true
			argsMap, _ := f["args"].(map[string]any)
			if f["toolCallId"] != "tc-1" || f["toolName"] != "run_command" || argsMap["CommandLine"] != "go test ./..." {
				t.Fatalf("unexpected relay_tool payload: %+v", f)
			}
		case "extension_ui_request":
			if f["widgetKey"] == "plan" {
				sawPlan = true
			}
		}
	}
	if !sawResume || !sawTool || !sawPlan {
		t.Fatalf("missing replay frames: resume=%v tool=%v plan=%v", sawResume, sawTool, sawPlan)
	}
}

func TestAGYInitStatusAndWorkspaceTrust(t *testing.T) {
	py, err := exec.LookPath("python3")
	if err != nil {
		t.Skip("python3 not available")
	}
	tmp := t.TempDir()
	t.Setenv("HOME", tmp)
	mockAGY := filepath.Join(tmp, "mock-agy-init")
	script := "#!" + py + `
import json, sys
args = sys.argv[1:]
if args == ["--version"]:
    print("1.6.7")
elif args == ["login", "--status"]:
    print("Signed in as tester@example.com (Google OAuth).")
elif args[:1] == ["install"]:
    print("installed ok")
elif args[:1] == ["acp"]:
    for line in sys.stdin:
        line = line.strip()
        if not line:
            continue
        req = json.loads(line)
        rid = req.get("id")
        m = req.get("method")
        if m == "initialize":
            print(json.dumps({"jsonrpc":"2.0","id":rid,"result":{"protocolVersion":1,"agentCapabilities":{"sessionCapabilities":{"resume":{},"close":{}}}}}), flush=True)
        elif m == "session/new":
            print(json.dumps({"jsonrpc":"2.0","id":rid,"result":{"sessionId":"init-s1","models":{"currentModelId":"gemini-4-neon","availableModels":[{"modelId":"gemini-4-neon","name":"Gemini Neon"}]}}}), flush=True)
        elif m == "session/close":
            print(json.dumps({"jsonrpc":"2.0","id":rid,"result":{}}), flush=True)
`
	if err := os.WriteFile(mockAGY, []byte(script), 0o755); err != nil {
		t.Fatal(err)
	}

	sessionsDir := filepath.Join(tmp, "agent", "sessions")
	s := newSession("tok", tmp, filepath.Join(tmp, "ui"), sessionsDir, filepath.Join(tmp, "missing-pig"))
	defer s.stop()
	close(s.extReady)
	s.install.finish()
	s.backends.mu.Lock()
	s.backends.cfg.Commands[backendAGY] = mockAGY
	s.backends.mu.Unlock()

	server, client := net.Pipe()
	defer server.Close()
	defer client.Close()
	s.conn, s.out, s.connGen = server, &connWriter{conn: server}, 1
	reader := bufio.NewReader(client)

	go s.handleClientLine([]byte(`{"type":"relay_backend_init","id":"init1","backend":"agy","action":"init"}`))
	_ = client.SetReadDeadline(time.Now().Add(10 * time.Second))
	line, err := reader.ReadBytes('\n')
	if err != nil {
		t.Fatalf("read relay_backend_init: %v", err)
	}
	var resp map[string]any
	if err := json.Unmarshal(line, &resp); err != nil {
		t.Fatalf("unmarshal: %v", err)
	}
	st, _ := resp["status"].(map[string]any)
	if resp["type"] != "relay_backend_init" || st == nil {
		t.Fatalf("unexpected resp: %+v", resp)
	}
	if st["installed"] != true || st["signedIn"] != true || st["account"] != "tester@example.com" || st["workspaceTrusted"] != true || st["chineseRuleReady"] != true {
		t.Fatalf("unexpected agy init status: %+v", st)
	}
}

func TestACPUsageUpdateEmitsLiveSpeedAndBgSessionDoneBroadcasts(t *testing.T) {
	tmp := t.TempDir()
	s := newSession("tok", tmp, filepath.Join(tmp, "ui"), filepath.Join(tmp, "sessions"), filepath.Join(tmp, "missing-pig"))
	defer s.stop()
	close(s.extReady)
	s.install.finish()

	server, client := net.Pipe()
	defer server.Close()
	defer client.Close()
	s.conn, s.out, s.connGen = server, &connWriter{conn: server}, 1
	reader := bufio.NewReader(client)

	active := &agentProc{
		backend:     backendAGY,
		path:        "/tmp/active.jsonl",
		activeTools: map[string]toolProgress{},
		pendingUI:   map[string]json.RawMessage{},
		widgets:     map[string]json.RawMessage{},
		statuses:    map[string]json.RawMessage{},
	}
	b := &acpBridge{
		session:      s,
		agent:        active,
		backend:      backendAGY,
		turnActive:   true,
		turnStartAt:  time.Now().Add(-2 * time.Second),
		firstTokAt:   time.Now().Add(-1500 * time.Millisecond),
		taskTracker:  newACPTaskTracker(),
	}
	s.agentMu.Lock()
	s.active = active
	s.agents[active.path] = active
	s.agentMu.Unlock()

	// 1) usage_update during an active turn must emit both stats_update and live model-speed.
	go b.applyUsagePayload(json.RawMessage(`{"used":1200,"size":1048576,"_meta":{"antigravity":{"turnUsage":{"inputTokens":900,"outputTokens":180}}}}`))
	seenSpeed := false
	_ = client.SetReadDeadline(time.Now().Add(3 * time.Second))
	for i := 0; i < 2; i++ {
		line, err := reader.ReadBytes('\n')
		if err != nil {
			t.Fatalf("read frame %d: %v", i, err)
		}
		var m map[string]any
		if json.Unmarshal(line, &m) == nil && m["type"] == "extension_ui_request" && m["statusKey"] == "model-speed" {
			txt, _ := m["statusText"].(string)
			if strings.Contains(txt, "tok/s") && strings.Contains(txt, "180 tok") {
				seenSpeed = true
			}
		}
	}
	if !seenSpeed {
		t.Fatalf("expected usage_update to emit live model-speed status")
	}

	// 2) emitPlanProgress marks planDone when all steps are done.
	go b.emitPlanProgress("Plan", []acpPlanStep{{Text: "step 1", Status: "done"}})
	for i := 0; i < 2; i++ {
		_, err := reader.ReadBytes('\n')
		if err != nil {
			t.Fatalf("read plan frame %d: %v", i, err)
		}
	}
	b.mu.Lock()
	doneFlag := b.planDone
	b.mu.Unlock()
	if !doneFlag {
		t.Fatalf("expected planDone=true when all steps are completed")
	}

	// 3) Inactive background agent finishing must broadcast relay_session_done.
	bg := &agentProc{
		backend:     backendDSH,
		path:        "/tmp/bg-dsh.jsonl",
		busy:        true,
		activeTools: map[string]toolProgress{},
		pendingUI:   map[string]json.RawMessage{},
		widgets:     map[string]json.RawMessage{},
		statuses:    map[string]json.RawMessage{},
	}
	s.agentMu.Lock()
	s.agents[bg.path] = bg
	s.agentMu.Unlock()
	bg.trackFrame(s, []byte(`{"type":"message_end","message":{"role":"assistant","content":[{"type":"text","text":"后台任务已经完成"}]}}`))
	bg.trackFrame(s, []byte(`{"type":"agent_settled","aborted":false}`))

	_ = client.SetReadDeadline(time.Now().Add(3 * time.Second))
	line, err := reader.ReadBytes('\n')
	if err != nil {
		t.Fatalf("read relay_session_done: %v", err)
	}
	var doneEvt map[string]any
	if err := json.Unmarshal(line, &doneEvt); err != nil {
		t.Fatalf("unmarshal relay_session_done: %v", err)
	}
	if doneEvt["type"] != "relay_session_done" || doneEvt["backend"] != backendDSH || doneEvt["preview"] != "后台任务已经完成" {
		t.Fatalf("unexpected relay_session_done event: %+v", doneEvt)
	}
}

func TestLogLevelIgnoresBenignGlogInitInfo(t *testing.T) {
	benign := "ERROR: logging before google.Init: I0102 16:24:10.641872       1 server_zerog.go:64] Initialized Android local timezone to Asia/Shanghai"
	if got := logLevel(benign); got != "info" {
		t.Fatalf("expected benign glog timezone line to be info, got %q", got)
	}
	realErr := "ERROR: logging before google.Init: E0102 16:24:10.641872       1 main.go:12] fatal crash"
	if got := logLevel(realErr); got != "error" {
		t.Fatalf("expected real glog E-level error to stay error, got %q", got)
	}
}

func TestDSHConfigCRUDProfileSyncAndImport(t *testing.T) {
	tmp := t.TempDir()
	t.Setenv("HOME", tmp)
	dshHome := filepath.Join(tmp, ".dsh")
	t.Setenv("DSH_HOME", dshHome)

	// Prepare fake dsh wrapper script
	binDir := filepath.Join(tmp, "bin")
	_ = os.MkdirAll(binDir, 0o755)
	fakeDSH := filepath.Join(binDir, "dsh-termux")
	_ = os.WriteFile(fakeDSH, []byte("#!/bin/sh\nif [ \"$1\" = \"--version\" ]; then echo \"0.3.0-rc.4\"; exit 0; fi\nexport EU_API_KEY='secret-eu'\nexec true \"$@\"\n"), 0o755)

	// Seed web profile with eu provider + local plugin
	webDir := filepath.Join(dshHome, "profiles", "web")
	acpDir := filepath.Join(dshHome, "profiles", "acp")
	plDir := filepath.Join(dshHome, "plugins", "my-dsh-plugin")
	_ = os.MkdirAll(webDir, 0o755)
	_ = os.MkdirAll(acpDir, 0o755)
	_ = os.MkdirAll(plDir, 0o755)
	_ = os.WriteFile(filepath.Join(plDir, "package.json"), []byte(`{"name":"my-dsh-plugin","version":"1.2.3"}`), 0o600)
	_ = os.WriteFile(filepath.Join(webDir, "package.json"), []byte(`{"name":"dsh-profile-web","private":true,"dependencies":{"my-dsh-plugin":"link:`+plDir+`"},"dsh":{"profile":{"bundles":["@deepseek-ai/dsh-base","@deepseek-ai/dsh-web-app","my-dsh-plugin"]}}}`), 0o600)
	_ = os.WriteFile(filepath.Join(acpDir, "package.json"), []byte(`{"name":"dsh-profile-acp","private":true,"dependencies":{},"dsh":{"profile":{"bundles":["@deepseek-ai/dsh-base","@deepseek-ai/dsh-acp-app"]}}}`), 0o600)
	_ = os.WriteFile(filepath.Join(webDir, "cordis.patch.yml"), []byte(`[{"id":"ui-settings-general","config":{"welcomeNoticeVersion":"1"}},{"id":"llm-pi-ai","config":{"providers":{"eu":{"displayName":"eu","api":"openai-completions","baseURL":"https://eu.example/v1","apiKeyEnv":"EU_API_KEY","models":[{"id":"deepseek-v4.1-flash","name":"deepseek-v4.1-flash"}]}}}},{"id":"agent-default-model","config":{"provider":"eu","model":"deepseek-v4.1-flash","reasoningEffort":"high"}}]`), 0o600)
	_ = os.WriteFile(filepath.Join(acpDir, "cordis.patch.yml"), []byte("[]\n"), 0o600)

	// Seed PiG custom-endpoints.json for import test
	pigAgentDir := filepath.Join(tmp, ".pig", "agent")
	_ = os.MkdirAll(pigAgentDir, 0o755)
	_ = os.WriteFile(filepath.Join(pigAgentDir, "custom-endpoints.json"), []byte(`{"providers":{"custom1":{"baseUrl":"https://api.custom.dev/v1","api":"openai-completions","apiKey":"sk-custom-123","models":["m-a","m-b"]}}}`), 0o600)

	s := newSession("tok", tmp, filepath.Join(tmp, "ui"), filepath.Join(tmp, "sessions"), filepath.Join(tmp, "missing-pig"))
	defer s.stop()
	close(s.extReady)
	s.install.finish()
	s.backends.mu.Lock()
	s.backends.cfg.Commands[backendDSH] = fakeDSH
	s.backends.mu.Unlock()

	server, client := net.Pipe()
	defer server.Close()
	defer client.Close()
	s.conn, s.out, s.connGen = server, &connWriter{conn: server}, 1
	reader := bufio.NewReader(client)

	callDSH := func(action string, payload any) map[string]any {
		t.Helper()
		req := map[string]any{"type": "relay_dsh_config", "id": "id-" + action, "action": action}
		if payload != nil {
			req["payload"] = payload
		}
		raw, _ := json.Marshal(req)
		go s.handleClientLine(raw)
		_ = client.SetReadDeadline(time.Now().Add(5 * time.Second))
		line, err := reader.ReadBytes('\n')
		if err != nil {
			t.Fatalf("read %s: %v", action, err)
		}
		var out map[string]any
		if err := json.Unmarshal(line, &out); err != nil {
			t.Fatalf("unmarshal %s: %v", action, err)
		}
		if out["ok"] != true {
			t.Fatalf("action %s failed: %+v", action, out)
		}
		return out
	}

	// 1) Initial status: out of sync, web has eu & plugin, acp has 0.
	r1 := callDSH("status", nil)
	cfg1 := r1["config"].(map[string]any)
	if cfg1["version"] != "0.3.0-rc.4" || cfg1["profilesInSync"] != false || cfg1["acpProviderCount"].(float64) != 0 || cfg1["webProviderCount"].(float64) != 1 {
		t.Fatalf("unexpected initial dsh status: %+v", cfg1)
	}

	// 2) sync_from_web brings eu provider & plugin to acp.
	r2 := callDSH("sync_from_web", nil)
	cfg2 := r2["config"].(map[string]any)
	if cfg2["profilesInSync"] != true || cfg2["acpProviderCount"].(float64) != 1 || cfg2["acpPluginCount"].(float64) != 1 || cfg2["defaultModel"] != "deepseek-v4.1-flash" {
		t.Fatalf("unexpected post-sync status: %+v", cfg2)
	}

	// 3) import_from_pig imports custom1 and updates wrapper env.
	r3 := callDSH("import_from_pig", map[string]any{"providerId": "custom1", "syncWeb": true})
	cfg3 := r3["config"].(map[string]any)
	if cfg3["acpProviderCount"].(float64) != 2 || cfg3["webProviderCount"].(float64) != 2 {
		t.Fatalf("expected 2 providers after PiG import: %+v", cfg3)
	}

	// 4) import_mcp_json + save_engine_params + save_agents_md.
	r4 := callDSH("import_mcp_json", map[string]any{"rawJson": `{"mcpServers":{"docs":{"url":"https://docs.example/mcp"}}}`, "syncWeb": true})
	mcps := r4["config"].(map[string]any)["mcpServers"].([]any)
	if len(mcps) != 1 {
		t.Fatalf("expected 1 mcp server, got %+v", mcps)
	}

	r5 := callDSH("save_engine_params", map[string]any{"subagentMaxDepth": 4, "maxParallelToolCalls": 12, "shellTimeoutMs": 90000, "searchProvider": "deepseek-official", "syncWeb": true})
	ep := r5["config"].(map[string]any)["engineParams"].(map[string]any)
	if ep["subagentMaxDepth"].(float64) != 4 || ep["maxParallelToolCalls"].(float64) != 12 || ep["shellTimeoutMs"].(float64) != 90000 {
		t.Fatalf("unexpected engine params: %+v", ep)
	}

	r6 := callDSH("save_agents_md", map[string]any{"content": "# Always respond in Chinese\n"})
	if r6["config"].(map[string]any)["agentsMd"] != "# Always respond in Chinese\n" {
		t.Fatalf("unexpected agentsMd: %+v", r6["config"])
	}

	// 5) install action runs overridden installer script and returns parsed [dsh-init] steps.
	fakeInstaller := filepath.Join(tmp, "fake-install-dsh.sh")
	_ = os.WriteFile(fakeInstaller, []byte("#!/bin/sh\necho '[dsh-init] 使用 Node.js v24.24.0'\necho '[dsh-init] ACP 握手通过'\n"), 0o755)
	t.Setenv("PIG_DSH_INSTALL_SCRIPT", fakeInstaller)
	r7 := callDSH("install", nil)
	steps, _ := r7["config"].(map[string]any)["initSteps"].([]any)
	if len(steps) < 2 {
		t.Fatalf("expected initSteps from install action, got %+v", r7["config"])
	}
}

func TestACPDeadClientAutoRecoveryAndCleanExitLog(t *testing.T) {
	if got := logLevel("dsh acp client exited: code=0 err=<nil>"); got != "info" {
		t.Fatalf("expected clean exit code=0 to be info, got %q", got)
	}
	if !isACPDeadPipeError(fmt.Errorf("wrapped: acp stdin closed")) {
		t.Fatalf("expected acp stdin closed to be recognized as dead pipe error")
	}

	py, err := exec.LookPath("python3")
	if err != nil {
		t.Skip("python3 not available")
	}
	tmp := t.TempDir()
	mockDSH := filepath.Join(tmp, "mock-dsh-recover")
	script := "#!" + py + `
import json, sys
for line in sys.stdin:
    line = line.strip()
    if not line:
        continue
    req = json.loads(line)
    rid = req.get("id")
    m = req.get("method")
    if m == "initialize":
        resp = {"jsonrpc": "2.0", "id": rid, "result": {"protocolVersion": 1, "agentCapabilities": {"sessionCapabilities": {"resume": {}}}}}
    elif m == "session/new":
        resp = {"jsonrpc": "2.0", "id": rid, "result": {"sessionId": "sid-recovered", "configOptions": [{"id": "model", "category": "model", "currentValue": "m1", "options": [{"value": "m1", "name": "m1"}]}]}}
    elif m == "session/resume":
        resp = {"jsonrpc": "2.0", "id": rid, "result": {"sessionId": req["params"]["sessionId"], "configOptions": [{"id": "model", "category": "model", "currentValue": "m1", "options": [{"value": "m1", "name": "m1"}]}]}}
    else:
        resp = {"jsonrpc": "2.0", "id": rid, "result": {}}
    sys.stdout.write(json.dumps(resp) + "\n")
    sys.stdout.flush()
`
	if err := os.WriteFile(mockDSH, []byte(script), 0o755); err != nil {
		t.Fatal(err)
	}
	s := newSession("tok", tmp, filepath.Join(tmp, "ui"), filepath.Join(tmp, "sessions"), filepath.Join(tmp, "missing-pig"))
	defer s.stop()
	close(s.extReady)
	s.install.finish()
	s.backends.mu.Lock()
	s.backends.cfg.Commands[backendDSH] = mockDSH
	s.backends.mu.Unlock()

	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	c1, err := s.acquireACPClient(ctx, backendDSH)
	if err != nil {
		t.Fatalf("acquire initial client: %v", err)
	}
	b := &acpBridge{
		session:      s,
		backend:      backendDSH,
		client:       c1,
		canResume:    true,
		acpSessionID: "sid-old",
		taskTracker:  newACPTaskTracker(),
	}
	// Kill pooled client (closes c1.stdin); bridge still holds stale c1.
	s.resetACPClient(backendDSH)
	if c1.IsAlive() {
		t.Fatalf("expected c1 to be stopped after resetACPClient")
	}
	// ensureLiveClient must transparently spawn a fresh client & resume sid-old without "acp stdin closed".
	c2, sid, err := b.ensureLiveClient(ctx)
	if err != nil {
		t.Fatalf("ensureLiveClient after reset failed: %v", err)
	}
	if c2 == nil || c2 == c1 || !c2.IsAlive() || sid != "sid-old" {
		t.Fatalf("unexpected recovered client/sid: same=%v alive=%v sid=%q", c2 == c1, c2 != nil && c2.IsAlive(), sid)
	}
}
