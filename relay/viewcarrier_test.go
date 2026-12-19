package main

import (
	"bytes"
	"encoding/json"
	"testing"
)

func TestViewAttachmentTrackedAndDetached(t *testing.T) {
	s := newTestSession(t)
	buf := &bytes.Buffer{}
	a := &agentProc{
		pig:         &pigProcess{stdin: bufferWriteCloser{buf}, dead: make(chan struct{})},
		activeTools: map[string]toolProgress{},
		pendingUI:   map[string]json.RawMessage{},
		widgets:     map[string]json.RawMessage{},
		statuses:    map[string]json.RawMessage{},
	}

	a.trackFrame(s, []byte(`{"type":"response","command":"ui_view_attach","success":true,"data":{"attachment":7,"seq":0,"snapshots":[]}}`))
	if string(a.viewAttachment) != "7" {
		t.Fatalf("attachment not tracked: %q", a.viewAttachment)
	}
	a.sendViewDetach()
	if len(a.viewAttachment) != 0 {
		t.Fatalf("attachment not cleared: %q", a.viewAttachment)
	}
	if got := buf.String(); got != "{\"type\":\"ui_view_detach\",\"attachment\":7}\n" {
		t.Fatalf("detach frame = %q", got)
	}
	// A second detach must not write again.
	buf.Reset()
	a.sendViewDetach()
	if buf.Len() != 0 {
		t.Fatalf("second detach wrote %q", buf.String())
	}

	// A successful new_session / detach response also clears the attachment.
	a.trackFrame(s, []byte(`{"type":"response","command":"ui_view_attach","success":true,"data":{"attachment":8}}`))
	a.trackFrame(s, []byte(`{"type":"response","command":"ui_view_detach","success":false,"code":"stale"}`))
	if string(a.viewAttachment) != "8" {
		t.Fatalf("failed detach cleared attachment: %q", a.viewAttachment)
	}
	a.trackFrame(s, []byte(`{"type":"response","command":"new_session","success":true,"data":{}}`))
	if len(a.viewAttachment) != 0 {
		t.Fatalf("new_session did not clear attachment: %q", a.viewAttachment)
	}
}

func TestViewAttachWithoutActiveSessionIsDeferred(t *testing.T) {
	s, reader := testSessionWithConn(t)
	go s.handleAgentFrame([]byte(`{"id":"a1","type":"ui_view_attach"}`), "ui_view_attach", "a1", "")
	reply := readJSONFrame(t, reader)
	if reply["success"] != false || reply["code"] != "unsupported" {
		t.Fatalf("unexpected attach reply: %#v", reply)
	}
	if s.activeAgent() != nil {
		t.Fatal("attach spawned a blank agent")
	}

	go s.handleAgentFrame([]byte(`{"id":"d1","type":"ui_view_detach","attachment":1}`), "ui_view_detach", "d1", "")
	reply = readJSONFrame(t, reader)
	if reply["success"] != true {
		t.Fatalf("detach without session should succeed: %#v", reply)
	}
}
