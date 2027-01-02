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
	s := newSession("tok", tmp, filepath.Join(tmp, "ui"), sessionsDir, "pig")
	defer s.stop()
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
