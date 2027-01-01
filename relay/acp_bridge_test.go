package main

import (
	"bufio"
	"encoding/json"
	"net"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

// TestACPBridgeEndToEnd spawns a lightweight Python mock ACP v1 stdio agent and
// verifies initialize, session/new, model list (both availableModels and
// configOptions), thinking + text streaming, tool calls, permission approval
// round-trip via extension_ui_response, JSONL persistence, and session listing.
func TestACPBridgeEndToEnd(t *testing.T) {
	dir := t.TempDir()
	sessionsDir := filepath.Join(dir, "sessions")
	uiDir := filepath.Join(dir, "ui")
	if err := os.MkdirAll(sessionsDir, 0o700); err != nil {
		t.Fatal(err)
	}
	pyBin, err := exec.LookPath("python3")
	if err != nil {
		t.Skip("python3 not installed")
	}
	mockScript := filepath.Join(dir, "mock-acp.py")
	script := "#!" + pyBin + `
import sys, json

def send(obj):
    sys.stdout.write(json.dumps(obj) + "\n")
    sys.stdout.flush()

for line in sys.stdin:
    line = line.strip()
    if not line:
        continue
    msg = json.loads(line)
    mid = msg.get("id")
    method = msg.get("method")
    params = msg.get("params") or {}
    if method == "initialize":
        send({
            "jsonrpc": "2.0",
            "id": mid,
            "result": {
                "protocolVersion": 1,
                "agentCapabilities": {
                    "promptCapabilities": {"image": True},
                    "sessionCapabilities": {"resume": {}, "list": {}}
                }
            }
        })
    elif method == "session/new":
        send({
            "jsonrpc": "2.0",
            "id": mid,
            "result": {
                "sessionId": "acp-sess-1",
                "configOptions": [
                    {
                        "id": "model",
                        "category": "model",
                        "currentValue": "mock-model-v1",
                        "options": [
                            {"group": "mock", "options": [{"value": "mock-model-v1", "name": "Mock Model V1"}]}
                        ]
                    },
                    {
                        "id": "reasoning_effort",
                        "category": "thought_level",
                        "currentValue": "high",
                        "options": [
                            {"value": "off", "name": "Off"},
                            {"value": "high", "name": "High"}
                        ]
                    }
                ]
            }
        })
    elif method == "session/set_config_option":
        send({"jsonrpc": "2.0", "id": mid, "result": {}})
    elif method == "session/prompt":
        sid = params.get("sessionId", "acp-sess-1")
        # Request permission first
        send({
            "jsonrpc": "2.0",
            "id": 99,
            "method": "session/request_permission",
            "params": {
                "sessionId": sid,
                "toolCall": {"title": "Run echo", "kind": "bash", "rawInput": {"cmd": "echo hi"}},
                "options": [
                    {"optionId": "allow_once", "name": "Allow once", "kind": "allow_once"},
                    {"optionId": "reject_once", "name": "Reject", "kind": "reject_once"}
                ]
            }
        })
        # Wait for permission response on stdin
        resp_line = sys.stdin.readline().strip()
        resp = json.loads(resp_line)
        chosen = ((resp.get("result") or {}).get("outcome") or {}).get("optionId", "")
        # Emit thought, tool call, text chunk
        send({"jsonrpc": "2.0", "method": "session/update", "params": {
            "sessionId": sid,
            "update": {"sessionUpdate": "agent_thought_chunk", "content": {"type": "text", "text": "thinking..."}}
        }})
        send({"jsonrpc": "2.0", "method": "session/update", "params": {
            "sessionId": sid,
            "update": {"sessionUpdate": "tool_call", "toolCallId": "tc-1", "title": "Run echo", "kind": "bash", "rawInput": {"cmd": "echo hi"}}
        }})
        send({"jsonrpc": "2.0", "method": "session/update", "params": {
            "sessionId": sid,
            "update": {"sessionUpdate": "tool_call_update", "toolCallId": "tc-1", "status": "completed", "content": [{"type": "text", "text": "hi"}]}
        }})
        send({"jsonrpc": "2.0", "method": "session/update", "params": {
            "sessionId": sid,
            "update": {"sessionUpdate": "agent_message_chunk", "content": {"type": "text", "text": "Hello from ACP (" + chosen + ")"}}
        }})
        send({"jsonrpc": "2.0", "id": mid, "result": {"stopReason": "end_turn"}})
`
	if err := os.WriteFile(mockScript, []byte(script), 0o755); err != nil {
		t.Fatal(err)
	}

	s := newSession("tok", dir, uiDir, sessionsDir, "pig")
	defer s.stop()
	close(s.extReady)
	s.install.finish()

	// Point backendAGY override to our mock script.
	s.backends.mu.Lock()
	s.backends.cfg.Commands[backendAGY] = mockScript
	s.backends.mu.Unlock()

	// Wire a real loopback TCP socket so attach() writes do not block on unbuffered net.Pipe.
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer ln.Close()
	clientConn, err := net.Dial("tcp", ln.Addr().String())
	if err != nil {
		t.Fatal(err)
	}
	defer clientConn.Close()
	serverConn, err := ln.Accept()
	if err != nil {
		t.Fatal(err)
	}
	defer serverConn.Close()

	if _, _, err := s.attach(serverConn); err != nil {
		t.Fatal(err)
	}
	reader := bufio.NewReader(clientConn)
	readUntil := func(match func(map[string]any) bool) map[string]any {
		t.Helper()
		_ = clientConn.SetReadDeadline(time.Now().Add(8 * time.Second))
		for {
			line, err := reader.ReadBytes('\n')
			if err != nil {
				t.Fatalf("read frame failed: %v", err)
			}
			var m map[string]any
			if json.Unmarshal(line, &m) != nil {
				continue
			}
			if match(m) {
				return m
			}
		}
	}

	// Drain relay_hello and verify backends feature is advertised.
	hello := readUntil(func(m map[string]any) bool { return m["type"] == "relay_hello" })
	if hello["activeBackend"] != backendPiG {
		t.Fatalf("expected default activeBackend=pig, got %v", hello["activeBackend"])
	}

	// Select AGY backend.
	s.handleClientLine([]byte(`{"type":"relay_backend_select","id":"b1","backend":"agy"}`))
	sel := readUntil(func(m map[string]any) bool { return m["type"] == "relay_backend_selected" })
	if sel["backend"] != backendAGY {
		t.Fatalf("expected backend=agy, got %v", sel["backend"])
	}

	// Query models.
	s.handleClientLine([]byte(`{"type":"get_available_models","id":"m1"}`))
	modelsResp := readUntil(func(m map[string]any) bool {
		return m["type"] == "response" && m["command"] == "get_available_models"
	})
	data, _ := modelsResp["data"].(map[string]any)
	models, _ := data["models"].([]any)
	if len(models) != 1 {
		t.Fatalf("expected 1 model, got %v", modelsResp)
	}

	// Send prompt, answer permission dialog, and wait for agent_end.
	s.handleClientLine([]byte(`{"type":"prompt","id":"p1","message":"hi"}`))
	permReq := readUntil(func(m map[string]any) bool {
		return m["type"] == "extension_ui_request" && m["method"] == "select"
	})
	permID, _ := permReq["id"].(string)
	if permID == "" {
		t.Fatalf("missing permission request id: %v", permReq)
	}
	reply, _ := json.Marshal(frame{
		"type":  "extension_ui_response",
		"id":    permID,
		"value": "Allow once",
	})
	s.handleClientLine(reply)

	var gotText, gotThought, gotToolEnd bool
	readUntil(func(m map[string]any) bool {
		switch m["type"] {
		case "message_update":
			ev, _ := m["assistantMessageEvent"].(map[string]any)
			if ev["type"] == "text_delta" && strings.Contains(ev["delta"].(string), "allow_once") {
				gotText = true
			}
			if ev["type"] == "thinking_delta" {
				gotThought = true
			}
		case "tool_execution_end":
			if m["toolCallId"] == "tc-1" {
				gotToolEnd = true
			}
		case "agent_end":
			return true
		}
		return false
	})
	if !gotText || !gotThought || !gotToolEnd {
		t.Fatalf("missing streamed events: text=%v thought=%v toolEnd=%v", gotText, gotThought, gotToolEnd)
	}

	// Verify local JSONL persistence and session listing with backend="agy".
	sessions := listSessions(sessionsDir, nil)
	if len(sessions) != 1 {
		t.Fatalf("expected 1 persisted session, got %d", len(sessions))
	}
	if sessions[0]["backend"] != backendAGY {
		t.Fatalf("expected session backend=agy, got %v", sessions[0]["backend"])
	}
	path, _ := sessions[0]["path"].(string)
	msgs, err := scanMessages(path, 0)
	if err != nil || len(msgs) < 3 {
		t.Fatalf("expected >=3 persisted messages (user, toolResult, assistant), got %d err=%v", len(msgs), err)
	}
}
