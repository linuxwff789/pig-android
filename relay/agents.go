package main

import (
	"bufio"
	"bytes"
	"crypto/sha256"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"net"
	"os"
	"os/exec"
	"path/filepath"
	"sort"
	"strings"
	"sync"
	"time"
)

// agentProc is one pig process pinned to one session. Sessions with a running
// turn keep their process (parked); idle agents are stopped when they are not
// the active session so history sessions need no process.
type agentProc struct {
	pig  *pigProcess
	path string
	// When the process was spawned. A client reconnect must not stop a pig
	// that is still loading/compiling its extensions (pig exits with
	// `load_cancelled` and the app only sees a crash loop).
	startedAt time.Time

	mu          sync.Mutex
	streamText  strings.Builder
	activeTools map[string]toolProgress
	pendingUI   map[string]json.RawMessage
	// The host pushes setWidget/setStatus/setTitle once and never repeats them,
	// so the last frame per key is kept here: a client that reconnects (the app
	// was killed, not the relay) gets its cards and status line back.
	widgets  map[string]json.RawMessage
	statuses map[string]json.RawMessage
	title    json.RawMessage
	busy     bool
	// Last stderr lines, so a crash report says *why* instead of only a code.
	stderr []string
	// The last transition frame (message_end/agent_end) that no client received.
	// Sent once on the next attach; see rememberEnd.
	lastEnd json.RawMessage
	// The active `ui_view` carrier attachment of the current client (PiG 0.9.5).
	// Kept so a reconnect can end it before the app attaches again: the host
	// allows one attachment per connection.
	viewAttachment json.RawMessage

	// An abort is in flight: pig has not confirmed it yet (response abort) and
	// prompts sent meanwhile wait here instead of racing the dying turn.
	abortMu      sync.Mutex
	abortPending bool
	abortID      any
	abortTimer   *time.Timer
	abortSeq     uint64
	abortQueue   []queuedAgentFrame
}

type queuedAgentFrame struct {
	line        []byte
	typ         string
	id          any
	sessionPath string
}

// abortStopGrace is how long pig gets to confirm an abort before the relay
// stops the process. A wedged agent (for example one deadlocked inside a
// connection teardown) never answers abort at all.
const abortStopGrace = 8 * time.Second

type toolProgress struct {
	Name    string
	Partial json.RawMessage
}

type msgCacheEntry struct {
	size     int64
	mod      time.Time
	messages []json.RawMessage
}

type session struct {
	token        string
	cwd          string
	uiDir        string
	sessionsDir  string
	settingsPath string
	pigBin       string

	mu      sync.Mutex
	conn    net.Conn
	out     *connWriter
	connGen uint64

	startMu sync.Mutex
	agentMu sync.Mutex
	agents  map[string]*agentProc
	active  *agentProc
	// activePath is the session the app is looking at; it may have no agent.
	activePath string

	uiMu   sync.Mutex
	uiHash string
	// extMu guards the cached `pig status --json` answer behind the plugin screen.
	extMu     sync.Mutex
	extAt     time.Time
	extErr    error
	extCached pigStatus
	// uiStat is a metadata-only fingerprint (path + size + mtime) of the pack
	// directory. Comparing it is ~1000x cheaper than re-reading and hashing
	// every file, which used to wake the SoC every 800ms while idle.
	uiStat string

	msgMu    sync.Mutex
	msgCache map[string]msgCacheEntry

	// historyLimits maps a pending get_messages id to the page size the
	// client asked for; the reply (pig's or the disk cache's) is cut to it.
	historyMu     sync.Mutex
	historyLimits map[string]int
	// historyBefore keeps the exclusive end index of a cursor page request;
	// absent means the newest page. It lets byte-budgeted pages walk backward
	// one page at a time instead of re-reading the same suffix.
	historyBefore map[string]int
	// imageModes keeps the imageMode of a pending get_messages request
	// ("ref" asks for hashes instead of inline base64).
	imageModes map[string]string
	// imageRefPaths maps a content hash served to the app back to a session
	// file that still carries the inline bytes, so an evicted cache blob can
	// be rehydrated instead of reported missing.
	imageRefMu    sync.Mutex
	imageRefPaths map[string]string

	// Recent relay/pig log lines. The app cannot read Termux's stderr, and the
	// interesting ones (a failed extension build, a pig crash) happen before
	// anyone connects, so they are buffered and replayed on connect.
	logMu   sync.Mutex
	logRing []logLine

	// One backup/restore at a time; see backup.go.
	transfer transferState
	// Market index cache; see market.go.
	marketMu     sync.Mutex
	marketAt     time.Time
	marketSource string
	marketCached *marketIndex
	// extImportMu serializes plugin imports (zip extraction + `pig install`)
	// so two imports cannot race settings.json or the extract directory.
	extImportMu sync.Mutex
	// Metadata of the session files listed in the drawer, keyed by path and
	// invalidated by size/mtime; see listSessions.
	metaCache sessionMetaCache
	// The first install gates agent RPCs until the installer is done; see
	// install.go.
	install *installGate

	stopOnce sync.Once
	stopped  chan struct{}
	// extReady closes once the extensions the relay carries are written and
	// registered; a pig started before that would miss them.
	extReady chan struct{}
	// safeMode is "": normal, "all": pig with no extensions at all, "user":
	// only the bundled extensions load. Persisted next to the state dir so a
	// relay restart keeps the choice.
	safeMode string
	// abortForceDelay overrides abortStopGrace in tests.
	abortForceDelay time.Duration
}

func newSession(token, cwd, uiDir, sessionsDir, pigBin string) *session {
	s := &session{
		token:         token,
		cwd:           cwd,
		uiDir:         uiDir,
		sessionsDir:   sessionsDir,
		settingsPath:  filepath.Join(filepath.Dir(sessionsDir), "settings.json"),
		pigBin:        pigBin,
		agents:        map[string]*agentProc{},
		msgCache:      map[string]msgCacheEntry{},
		historyLimits: map[string]int{},
		imageModes:    map[string]string{},
		stopped:       make(chan struct{}),
		extReady:      make(chan struct{}),
		install:       newInstallGate(),
		safeMode:      readSafeMode(cwd),
	}
	// Every logf() now also reaches the app (see logs.go). One session per
	// process, so a package-level sink is enough.
	setRelayLogSink(func(source, level, message string) {
		s.emitLog(source, level, message)
	})
	return s
}

func (s *session) stop() {
	s.stopOnce.Do(func() {
		close(s.stopped)
		s.agentMu.Lock()
		agents := make([]*agentProc, 0, len(s.agents))
		for _, a := range s.agents {
			agents = append(agents, a)
		}
		s.agents = map[string]*agentProc{}
		s.active = nil
		s.agentMu.Unlock()
		for _, a := range agents {
			a.pig.stop()
		}
		s.mu.Lock()
		conn := s.conn
		s.conn = nil
		s.out = nil
		s.mu.Unlock()
		if conn != nil {
			_ = conn.Close()
		}
	})
}

func (s *session) currentOut() *connWriter {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.out
}

func (s *session) send(v any) error {
	out := s.currentOut()
	if out == nil {
		return nil
	}
	// The app never needs the real value: secrets are replaced with a stable
	// placeholder on the way out (see secrets.go). Always go through JSON so
	// concrete structs/slices are redacted too, not only map[string]any.
	payload, err := json.Marshal(v)
	if err != nil {
		return err
	}
	return out.sendRaw(s.redactor().redactJSON(payload))
}

func (s *session) sendRaw(payload []byte) error {
	out := s.currentOut()
	if out == nil {
		return nil
	}
	return out.sendRaw(s.redactor().redactJSON(payload))
}

// dropOutput closes the current client connection after a write failure. There
// is no per-frame retry: the app learns about the gap by reconnecting, and the
// relay_hello that follows makes it re-read the transcript.
func (s *session) dropOutput(reason error) {
	s.mu.Lock()
	conn := s.conn
	s.mu.Unlock()
	if conn == nil {
		return
	}
	log.Printf("dropping client after write failure: %v", reason)
	_ = conn.Close()
}

// projectsRootAllowed restricts directory listing to the workspace root.
func projectsRootAllowed(cwd, root string) bool {
	cwdAbs, err := filepath.Abs(cwd)
	if err != nil {
		return false
	}
	rootAbs, err := filepath.Abs(root)
	if err != nil {
		return false
	}
	cwdAbs, rootAbs = filepath.Clean(cwdAbs), filepath.Clean(rootAbs)
	return rootAbs == cwdAbs || strings.HasPrefix(rootAbs, cwdAbs+string(filepath.Separator))
}

func (s *session) activeAgent() *agentProc {
	s.agentMu.Lock()
	defer s.agentMu.Unlock()
	return s.active
}

// activePathValue snapshots activePath; writers hold agentMu.
func (s *session) activePathValue() string {
	s.agentMu.Lock()
	defer s.agentMu.Unlock()
	return s.activePath
}

// agentPath reads a.path under the lock that guards it.
func (s *session) agentPath(a *agentProc) string {
	if a == nil {
		return ""
	}
	s.agentMu.Lock()
	defer s.agentMu.Unlock()
	return a.path
}

func (s *session) isActive(a *agentProc) bool {
	s.agentMu.Lock()
	defer s.agentMu.Unlock()
	return s.active == a
}

func (a *agentProc) isBusy() bool {
	a.mu.Lock()
	defer a.mu.Unlock()
	return a.busy
}

func abortQueueable(typ string) bool {
	switch typ {
	case "prompt", "steer", "follow_up":
		return true
	}
	return false
}

func (s *session) abortDelay() time.Duration {
	if s.abortForceDelay > 0 {
		return s.abortForceDelay
	}
	return abortStopGrace
}

// ownsAgent reports whether a is still registered to this session (active or
// parked). A stale watchdog must not touch a process that was already replaced.
func (s *session) ownsAgent(a *agentProc) bool {
	if a == nil {
		return false
	}
	s.agentMu.Lock()
	defer s.agentMu.Unlock()
	if s.active == a {
		return true
	}
	for _, x := range s.agents {
		if x == a {
			return true
		}
	}
	return false
}

// queueAbortFrame holds prompt frames that arrive before pig confirms an abort.
// Forwarding them immediately fails with "Agent is already processing" (or,
// when pig is wedged, disappears into its dead stdin). They are replayed when
// the abort settles.
func (s *session) queueAbortFrame(a *agentProc, line []byte, typ string, id any, sessionPath string) bool {
	if a == nil || !abortQueueable(typ) {
		return false
	}
	a.abortMu.Lock()
	defer a.abortMu.Unlock()
	if !a.abortPending {
		return false
	}
	a.abortQueue = append(a.abortQueue, queuedAgentFrame{
		line:        append([]byte(nil), line...),
		typ:         typ,
		id:          id,
		sessionPath: sessionPath,
	})
	return true
}

// startAbortWatch arms the abort watchdog for a. It is disarmed by pig's
// response to the abort; if that never comes, abortWatchExpired stops pig.
func (s *session) startAbortWatch(a *agentProc, id any) {
	if a == nil {
		return
	}
	a.abortMu.Lock()
	a.abortPending = true
	a.abortID = id
	a.abortSeq++
	seq := a.abortSeq
	if a.abortTimer != nil {
		a.abortTimer.Stop()
	}
	a.abortTimer = time.AfterFunc(s.abortDelay(), func() {
		s.abortWatchExpired(a, seq)
	})
	a.abortMu.Unlock()
}

// dropAbort cancels the watchdog and discards anything waiting on it.
func (s *session) dropAbort(a *agentProc) {
	if a == nil {
		return
	}
	a.abortMu.Lock()
	if a.abortTimer != nil {
		a.abortTimer.Stop()
		a.abortTimer = nil
	}
	a.abortPending = false
	a.abortID = nil
	a.abortQueue = nil
	a.abortSeq++
	a.abortMu.Unlock()
}

// finishAbort handles pig's acknowledgement of an abort: the watchdog is
// disarmed and prompts typed while stopping are delivered to the idle agent.
func (s *session) finishAbort(a *agentProc) {
	if a == nil {
		return
	}
	active := s.isActive(a)
	a.abortMu.Lock()
	a.abortPending = false
	a.abortID = nil
	if a.abortTimer != nil {
		a.abortTimer.Stop()
		a.abortTimer = nil
	}
	a.abortSeq++
	queued := a.abortQueue
	a.abortQueue = nil
	a.abortMu.Unlock()
	if active {
		s.replayAbortQueue(queued)
	}
}

func (s *session) replayAbortQueue(frames []queuedAgentFrame) {
	for _, f := range frames {
		// A session switch while stopping means these prompts belonged to the
		// conversation the user left; do not run them against the new one.
		if f.sessionPath != "" && s.activePathValue() != f.sessionPath {
			continue
		}
		s.handleAgentFrame(f.line, f.typ, f.id, f.sessionPath)
	}
}

// abortWatchExpired stops a pig that did not answer abort. The app's stop
// button has no other way out of a deadlocked agent, and the next prompt
// reopens the same session file in a fresh process.
func (s *session) abortWatchExpired(a *agentProc, seq uint64) {
	a.abortMu.Lock()
	if !a.abortPending || a.abortSeq != seq {
		a.abortMu.Unlock()
		return
	}
	id := a.abortID
	a.abortPending = false
	a.abortID = nil
	if a.abortTimer != nil {
		a.abortTimer.Stop()
		a.abortTimer = nil
	}
	a.abortSeq++
	queued := a.abortQueue
	a.abortQueue = nil
	a.abortMu.Unlock()
	if !s.ownsAgent(a) {
		return
	}
	active := s.isActive(a)
	pid := 0
	if a.pig != nil && a.pig.cmd != nil && a.pig.cmd.Process != nil {
		pid = a.pig.cmd.Process.Pid
	}
	logf("abort watchdog stopping wedged pig after %s (pid=%d path=%q)", s.abortDelay(), pid, s.agentPath(a))
	s.stopAgent(a)
	if !active {
		// The user switched away while the abort was pending: stop the parked
		// process, but do not feed its terminal frames to another session.
		return
	}
	_ = s.send(frame{"type": "agent_end"})
	_ = s.send(frame{"type": "agent_settled", "aborted": true})
	if id != nil {
		_ = s.send(frame{"type": "response", "id": id, "command": "abort", "success": true, "data": frame{}})
	} else {
		_ = s.send(frame{"type": "response", "command": "abort", "success": true, "data": frame{}})
	}
	s.replayAbortQueue(queued)
}

// transitionFrame reports whether a pig frame carries a state change the host
// sends once: losing it leaves the client's bubble in its streaming branch until
// something unrelated forces a transcript reload.
func transitionFrame(kind string) bool {
	switch kind {
	case "message_end", "agent_end", "agent_settled":
		return true
	}
	return false
}

// A transition frame larger than this carries image payloads; pinning it until
// the next attach would cost more memory than the resync it saves, and the
// reconnect's get_messages re-reads it anyway.
const maxReplayedEnd = 16 << 20

// rememberEnd keeps the last transition frame that did not reach a client.
// Only the latest matters: it carries the complete text and the turn's outcome.
func (a *agentProc) rememberEnd(kind string, payload []byte) {
	if !transitionFrame(kind) || len(payload) > maxReplayedEnd {
		return
	}
	a.mu.Lock()
	a.lastEnd = payload
	a.mu.Unlock()
}

func (a *agentProc) clearPending(id string) {
	a.mu.Lock()
	delete(a.pendingUI, id)
	a.mu.Unlock()
}

// frameTypeHead returns a pig frame's top-level "type" without decoding it.
// pig writes "type" first, so scanning the head is enough; a full Unmarshal of
// a multi-megabyte frame just to read this one field is what this avoids.
func frameTypeHead(payload []byte) string {
	limit := len(payload)
	if limit > 128 {
		limit = 128
	}
	const key = `"type":"`
	i := bytes.Index(payload[:limit], []byte(key))
	if i < 0 {
		return ""
	}
	rest := payload[i+len(key) : limit]
	if j := bytes.IndexByte(rest, '"'); j >= 0 {
		return string(rest[:j])
	}
	return ""
}

// trackFrame keeps per-agent state and learns its session path from get_state.
func (a *agentProc) trackFrame(s *session, payload []byte) {
	var head struct {
		Type    string `json:"type"`
		Command string `json:"command"`
		Success bool   `json:"success"`
		Data    struct {
			SessionFile string          `json:"sessionFile"`
			Attachment  json.RawMessage `json:"attachment"`
		} `json:"data"`
		Message struct {
			Role string `json:"role"`
		} `json:"message"`
		AssistantMessageEvent struct {
			Type  string `json:"type"`
			Delta string `json:"delta"`
		} `json:"assistantMessageEvent"`
		ToolCallID    string          `json:"toolCallId"`
		ToolName      string          `json:"toolName"`
		PartialResult json.RawMessage `json:"partialResult"`
		ID            string          `json:"id"`
		Method        string          `json:"method"`
		WidgetKey     string          `json:"widgetKey"`
		WidgetLines   []string        `json:"widgetLines"`
		StatusKey     string          `json:"statusKey"`
		StatusText    *string         `json:"statusText"`
		Title         string          `json:"title"`
	}
	if !bytes.Contains(payload[:min(len(payload), 128)], []byte(`"type"`)) {
		return
	}
	// turn_end repeats the whole turn (reasoning plus every tool result) and
	// drives no state here. Decoding it allocated a full copy just to drop it.
	if frameTypeHead(payload) == "turn_end" {
		return
	}
	if err := json.Unmarshal(payload, &head); err != nil {
		return
	}
	switch head.Type {
	case "response":
		if head.Command == "get_state" && head.Data.SessionFile != "" {
			s.mapAgentPath(a, head.Data.SessionFile)
		}
		switch head.Command {
		case "ui_view_attach":
			if head.Success && len(head.Data.Attachment) > 0 {
				a.mu.Lock()
				a.viewAttachment = append(json.RawMessage(nil), head.Data.Attachment...)
				a.mu.Unlock()
			}
		case "ui_view_detach", "new_session", "switch_session":
			if head.Success {
				a.mu.Lock()
				a.viewAttachment = nil
				a.mu.Unlock()
			}
		case "abort":
			// pig answers abort after the run settled; until then the watchdog
			// stays armed and prompts wait in abortQueue.
			if head.Success {
				s.finishAbort(a)
			} else {
				s.dropAbort(a)
			}
		}
	case "agent_start":
		a.mu.Lock()
		a.busy = true
		a.mu.Unlock()
	case "agent_end", "agent_settled", "error":
		a.mu.Lock()
		a.busy = false
		a.streamText.Reset()
		a.activeTools = map[string]toolProgress{}
		a.mu.Unlock()
		if !s.isActive(a) {
			go s.reapAgent(a)
		}
	case "message_start":
		if head.Message.Role == "assistant" {
			a.mu.Lock()
			a.streamText.Reset()
			a.mu.Unlock()
		}
	case "message_update":
		if head.AssistantMessageEvent.Type == "text_delta" && head.AssistantMessageEvent.Delta != "" {
			a.mu.Lock()
			// The replay buffer only covers the gap until the client's next
			// get_messages; a long answer must not grow without bound.
			if a.streamText.Len() < maxStreamText {
				a.streamText.WriteString(head.AssistantMessageEvent.Delta)
			}
			a.mu.Unlock()
		}
	case "message_end":
		if head.Message.Role == "assistant" {
			a.mu.Lock()
			a.streamText.Reset()
			a.mu.Unlock()
		}
	case "tool_execution_start":
		if head.ToolCallID != "" {
			a.mu.Lock()
			a.activeTools[head.ToolCallID] = toolProgress{Name: head.ToolName}
			a.mu.Unlock()
		}
	case "tool_execution_update":
		if head.ToolCallID != "" && len(head.PartialResult) > 0 {
			a.mu.Lock()
			tool := a.activeTools[head.ToolCallID]
			tool.Partial = head.PartialResult
			a.activeTools[head.ToolCallID] = tool
			a.mu.Unlock()
		}
	case "tool_execution_end":
		if head.ToolCallID != "" {
			a.mu.Lock()
			delete(a.activeTools, head.ToolCallID)
			a.mu.Unlock()
		}
	case "extension_ui_request":
		answerable := head.Method == "confirm" || head.Method == "select" ||
			head.Method == "input" || head.Method == "editor"
		if head.ID != "" && answerable {
			a.mu.Lock()
			a.pendingUI[head.ID] = append([]byte(nil), payload...)
			a.mu.Unlock()
		}
		// Remember the state-carrying UI frames, including their clear form, so
		// a reconnecting client is not left with a stale card or status line.
		switch head.Method {
		case "setWidget":
			key := head.WidgetKey
			if key == "" {
				key = "widget"
			}
			a.mu.Lock()
			if len(head.WidgetLines) == 0 {
				delete(a.widgets, key)
			} else {
				a.widgets[key] = append([]byte(nil), payload...)
			}
			a.mu.Unlock()
		case "setStatus":
			if head.StatusKey != "" {
				a.mu.Lock()
				if head.StatusText == nil || *head.StatusText == "" {
					delete(a.statuses, head.StatusKey)
				} else {
					a.statuses[head.StatusKey] = append([]byte(nil), payload...)
				}
				a.mu.Unlock()
			}
		case "setTitle":
			a.mu.Lock()
			if head.Title == "" {
				a.title = nil
			} else {
				a.title = append([]byte(nil), payload...)
			}
			a.mu.Unlock()
		}
	}
}

// tagResponse adds the producing session path to state/message responses so a
// client can drop stale replies that raced a session switch.
func (s *session) tagResponse(a *agentProc, payload []byte) []byte {
	head := payload
	if len(head) > 256 {
		head = head[:256]
	}
	if !bytes.Contains(head, []byte(`"command":"get_messages"`)) &&
		!bytes.Contains(head, []byte(`"command":"get_state"`)) &&
		!bytes.Contains(head, []byte(`"command":"get_session_stats"`)) {
		return payload
	}
	s.agentMu.Lock()
	path := a.path
	s.agentMu.Unlock()
	if path == "" || len(payload) == 0 || payload[0] != '{' {
		return payload
	}
	quoted, err := json.Marshal(path)
	if err != nil {
		return payload
	}
	out := make([]byte, 0, len(payload)+len(quoted)+20)
	out = append(out, '{')
	out = append(out, []byte(`"sessionPath":`)...)
	out = append(out, quoted...)
	out = append(out, ',')
	out = append(out, payload[1:]...)
	return out
}

func (s *session) mapAgentPath(a *agentProc, path string) {
	if path == "" {
		return
	}
	s.agentMu.Lock()
	old := a.path
	if old != "" && old != path && s.agents[old] == a {
		delete(s.agents, old)
	}
	if s.agents[""] == a {
		delete(s.agents, "")
	}
	a.path = path
	s.agents[path] = a
	if s.active == a {
		s.activePath = path
	}
	s.agentMu.Unlock()
}

// secretSystemPrompt explains the placeholders the agent extension puts into
// the provider context.
const secretSystemPrompt = "Credential placeholders: a value shaped like $$NAME_HASH$$ is a real " +
	"credential that the agent masks in your context. Pass it to tools unchanged (shell, files, HTTP); " +
	"the agent restores the real value before the tool runs. Never guess or expand one."

// startAgent launches pig with --session (when path is set) so no switch is
// needed for history sessions.
func (s *session) startAgent(path string, load bool) (*agentProc, error) {
	// Refuse to spawn pig while the Termux installer is still running: the
	// components it is about to write would be missing from this process.
	if !s.install.isReady() {
		return nil, errors.New("install in progress")
	}
	// The embedded extensions are extracted and registered in the background;
	// the first pig has to see them, or the session starts without /plan.
	<-s.extReady
	args := []string{"--mode", "rpc"}
	args = append(args, s.safeModeArgs()...)
	// Tell the model what a placeholder is; without this it tries to decode one.
	args = append(args, "--append-system-prompt", secretSystemPrompt)
	if load && path != "" {
		args = append(args, "--session", path)
	}
	cmd := exec.Command(s.pigBin, args...)
	cmd.Dir = s.cwd
	cmd.Env = os.Environ()

	stdin, err := cmd.StdinPipe()
	if err != nil {
		return nil, err
	}
	stdout, err := cmd.StdoutPipe()
	if err != nil {
		return nil, err
	}
	stderr, err := cmd.StderrPipe()
	if err != nil {
		return nil, err
	}
	if err := cmd.Start(); err != nil {
		return nil, err
	}

	pig := &pigProcess{cmd: cmd, stdin: stdin, dead: make(chan struct{})}
	a := &agentProc{
		pig:         pig,
		path:        path,
		startedAt:   time.Now(),
		activeTools: map[string]toolProgress{},
		pendingUI:   map[string]json.RawMessage{},
		widgets:     map[string]json.RawMessage{},
		statuses:    map[string]json.RawMessage{},
	}

	// Both pipes must be drained before Wait: os/exec closes StdoutPipe and
	// StderrPipe inside Wait, and a read that races with that close surfaced as
	// "pig frame too large" plus a bogus relay_exit on every normal exit.
	var readers sync.WaitGroup
	readers.Add(2)

	go func() {
		defer readers.Done()
		scanner := bufio.NewScanner(stdout)
		// Image blocks make `get_messages` frames large; the cap has to cover a
		// transcript with screenshots or pig blocks on a full stdout pipe.
		scanner.Buffer(make([]byte, 64*1024), 64*1024*1024)
		for scanner.Scan() {
			line := scanner.Bytes()
			if len(line) == 0 {
				continue
			}
			payload := append([]byte(nil), line...)
			a.trackFrame(s, payload)
			if s.isActive(a) {
				kind := frameTypeHead(payload)
				frame := s.fitHistory(s.tagResponse(a, payload), s.agentPath(a))
				if s.currentOut() == nil {
					// Nobody is listening: the turn still finishes, so keep the
					// frame that says so for the next attach.
					a.rememberEnd(kind, frame)
				} else if err := s.sendRaw(frame); err != nil {
					// A refused write cannot be retried in place, and the client
					// only re-reads its transcript after a fresh relay_hello.
					a.rememberEnd(kind, frame)
					s.dropOutput(err)
				}
			}
		}
		if err := scanner.Err(); err != nil {
			log.Printf("pig stdout scan: %v", err)
			wasActive := s.isActive(a)
			// A frame that does not fit cannot be recovered at a line boundary:
			// leaving the process in s.agents made every later request hang on a
			// pig whose stdout is no longer read.
			s.stopAgent(a)
			if wasActive {
				_ = s.send(frame{
					"type":   "relay_exit",
					"code":   -1,
					"reason": "pig frame too large: " + err.Error(),
				})
			}
		}
	}()

	go func() {
		defer readers.Done()
		scanner := bufio.NewScanner(stderr)
		scanner.Buffer(make([]byte, 16*1024), 4*1024*1024)
		for scanner.Scan() {
			line := scanner.Text()
			if line == "" {
				continue
			}
			a.rememberStderr(line)
			// Always forwarded: the app is the only place this text is visible.
			// (Previously only the *active* agent's stderr reached the client,
			// so a failure during startup - or in a session the user was not
			// looking at - was invisible until something reconnected.)
			s.emitLog("pig", logLevel(line), line)
			log.Printf("pig stderr: %s", line)
		}
	}()

	go func() {
		readers.Wait()
		err := cmd.Wait()
		close(pig.dead)
		code := 0
		if err != nil {
			var exitErr *exec.ExitError
			if errors.As(err, &exitErr) {
				code = exitErr.ExitCode()
			} else {
				code = -1
			}
		}
		s.agentMu.Lock()
		if a.path != "" && s.agents[a.path] == a {
			delete(s.agents, a.path)
		}
		if s.agents[""] == a {
			delete(s.agents, "")
		}
		wasActive := s.active == a
		if wasActive {
			s.active = nil
		}
		s.agentMu.Unlock()
		if wasActive {
			_ = s.send(frame{
				"type":   "relay_exit",
				"code":   code,
				"stderr": a.stderrTail(),
				"reason": a.lastStderr(),
			})
		}
		if a.pig.stopping.Load() {
			// "exited" makes logLevel() classify the line as an error, and the
			// app toasts every relay error; a deliberate stop is not one.
			logf("pig stopped: code=%d path=%q", code, s.agentPath(a))
		} else {
			logf("pig exited: code=%d err=%v path=%q", code, err, s.agentPath(a))
			// A package that fails to build makes pig exit before it can talk
			// to the app. Disable it and try again, off this goroutine.
			if code != 0 {
				go s.recoverFromBadExtension(path, load, strings.Join(a.stderrTail(), "\n"))
			}
		}
	}()

	return a, nil
}

func (s *session) ensureAgent(path string, load bool) (*agentProc, error) {
	s.agentMu.Lock()
	if path != "" {
		if a := s.agents[path]; a != nil {
			old := s.active
			s.active = a
			s.activePath = path
			s.agentMu.Unlock()
			if old != nil && old != a {
				old.sendViewDetach()
			}
			return a, nil
		}
	}
	s.agentMu.Unlock()

	s.startMu.Lock()
	defer s.startMu.Unlock()
	s.agentMu.Lock()
	if path != "" {
		if a := s.agents[path]; a != nil {
			old := s.active
			s.active = a
			s.activePath = path
			s.agentMu.Unlock()
			if old != nil && old != a {
				old.sendViewDetach()
			}
			return a, nil
		}
	}
	s.agentMu.Unlock()

	a, err := s.startAgent(path, load)
	if err != nil {
		return nil, err
	}
	s.agentMu.Lock()
	old := s.active
	if path == "" {
		if stale := s.agents[""]; stale != nil && stale != a {
			delete(s.agents, "")
			go stale.pig.stop()
		}
	}
	s.agents[path] = a
	s.active = a
	s.activePath = path
	s.agentMu.Unlock()
	if old != nil && old != a {
		old.sendViewDetach()
	}
	return a, nil
}

func (s *session) stopAgent(a *agentProc) {
	if a == nil {
		return
	}
	s.agentMu.Lock()
	if a.path != "" && s.agents[a.path] == a {
		delete(s.agents, a.path)
	}
	if s.agents[""] == a {
		delete(s.agents, "")
	}
	if s.active == a {
		s.active = nil
	}
	s.agentMu.Unlock()
	s.dropAbort(a)
	a.pig.stop()
}

func (s *session) reapAgent(a *agentProc) {
	time.Sleep(1500 * time.Millisecond)
	if s.isActive(a) || a.isBusy() {
		return
	}
	s.stopAgent(a)
}

// stopEmptyParked stops parked sessions that were never written to disk; a new
// session replaced them, and there is no file to reopen anyway.
func (s *session) stopEmptyParked() {
	s.agentMu.Lock()
	var stale []*agentProc
	for path, a := range s.agents {
		if a == s.active || path == "" || a.isBusy() || sessionHasContent(path) {
			continue
		}
		delete(s.agents, path)
		stale = append(stale, a)
	}
	s.agentMu.Unlock()
	for _, a := range stale {
		go s.stopAgent(a)
	}
}

// promoteEmptyParked turns a parked session that was never written to disk into
// the active agent. It is as empty as a new session, so `new_session` can reuse
// its process instead of starting another one.
func (s *session) promoteEmptyParked() *agentProc {
	s.agentMu.Lock()
	var toStop *agentProc
	for path, a := range s.agents {
		if a == s.active || a.isBusy() || path == "" || sessionHasContent(path) {
			continue
		}
		delete(s.agents, path)
		a.path = ""
		s.agents[""] = a
		old := s.active
		s.active = a
		s.activePath = ""
		// Already under agentMu; agentPath() would self-deadlock here.
		if old != nil && old != a && !old.isBusy() && sessionHasContent(old.path) {
			toStop = old
		}
		s.agentMu.Unlock()
		if old != nil && old != a {
			old.sendViewDetach()
		}
		if toStop != nil {
			go s.stopAgent(toStop)
		}
		s.replayAgent(a)
		return a
	}
	s.agentMu.Unlock()
	return nil
}

// switchTo makes path active, reusing a parked agent when it exists. Idle
// agents of the previous session are stopped; history sessions stay read-only.
// An agent whose session was never written to disk (a new conversation the user
// switched away from without sending anything) is parked instead: it is the
// only copy of that session.
func (s *session) switchTo(path string) *agentProc {
	s.agentMu.Lock()
	old := s.active
	a := s.agents[path]
	s.active = a
	s.activePath = path
	s.agentMu.Unlock()
	if old != nil && old != a {
		// The app is leaving this session's view attachment behind; the
		// carrier allows one per connection, and a busy parked pig comes back.
		old.sendViewDetach()
		if !old.isBusy() && sessionHasContent(s.agentPath(old)) {
			s.stopAgent(old)
		}
	}
	return a
}

// sessionHasContent reports whether the session file exists with at least one
// entry, i.e. whether discarding the agent loses anything.
func sessionHasContent(path string) bool {
	if path == "" {
		return true
	}
	info, err := os.Stat(path)
	if err != nil {
		return false
	}
	return info.Size() > 0
}

func (s *session) replayAgent(a *agentProc) {
	if a == nil {
		return
	}
	a.mu.Lock()
	pending := make([]json.RawMessage, 0, len(a.pendingUI))
	for _, raw := range a.pendingUI {
		pending = append(pending, raw)
	}
	resume := a.streamText.String()
	tools := make(map[string]toolProgress, len(a.activeTools))
	for id, tool := range a.activeTools {
		tools[id] = tool
	}
	title := a.title
	widgets := make(map[string]json.RawMessage, len(a.widgets))
	for key, raw := range a.widgets {
		widgets[key] = raw
	}
	statuses := make(map[string]json.RawMessage, len(a.statuses))
	for key, raw := range a.statuses {
		statuses[key] = raw
	}
	// A transition frame that the last client never received: replaying it is
	// the only thing that unsticks a bubble parked in its streaming branch.
	lastEnd := a.lastEnd
	a.lastEnd = nil
	a.mu.Unlock()

	// Card and status frames first: the client drew them before the disconnect
	// and has no way to ask for them again. They are keyed, so replaying an
	// unchanged frame is a no-op in the UI.
	if title != nil {
		_ = s.sendRaw(title)
	}
	for _, key := range sortedRawKeys(widgets) {
		_ = s.sendRaw(widgets[key])
	}
	for _, key := range sortedRawKeys(statuses) {
		_ = s.sendRaw(statuses[key])
	}
	for _, raw := range pending {
		_ = s.sendRaw(raw)
	}
	if resume != "" {
		_ = s.send(frame{"type": "relay_resume", "text": resume})
	}
	for id, tool := range tools {
		_ = s.send(frame{
			"type":          "relay_tool",
			"toolCallId":    id,
			"toolName":      tool.Name,
			"partialResult": tool.Partial,
		})
	}
	// Last, so it wins over anything above: the turn really did end while no
	// client was listening.
	if lastEnd != nil {
		_ = s.sendRaw(lastEnd)
	}
}

// sendViewDetach ends the carrier attachment this agent holds, if any. The
// app always attaches again after reconnecting; leaving the old attachment
// behind would make ui_view_attach fail with code "limit".
func (a *agentProc) sendViewDetach() {
	a.mu.Lock()
	attachment := a.viewAttachment
	a.viewAttachment = nil
	a.mu.Unlock()
	if len(attachment) == 0 || a.pig == nil {
		return
	}
	line, err := json.Marshal(struct {
		Type       string          `json:"type"`
		Attachment json.RawMessage `json:"attachment"`
	}{"ui_view_detach", attachment})
	if err != nil {
		return
	}
	_ = a.pig.write(line)
}

func (s *session) attach(conn net.Conn) (*connWriter, uint64, error) {
	s.mu.Lock()
	old := s.conn
	s.connGen++
	gen := s.connGen
	s.conn = conn
	out := &connWriter{conn: conn}
	s.out = out
	s.mu.Unlock()
	if old != nil && old != conn {
		_ = old.Close()
	}

	// A new client connection is a new carrier connection. End any attachment
	// left by the previous one before it sends its own ui_view_attach.
	if a := s.activeAgent(); a != nil {
		a.sendViewDetach()
	}
	pid := 0
	if a := s.activeAgent(); a != nil && a.pig.cmd.Process != nil {
		pid = a.pig.cmd.Process.Pid
	}
	pigVersion, piVersion := s.pigVersionInfo()
	_ = out.send(frame{
		"type":             "relay_hello",
		"protocol":         protocol,
		"version":          buildVersion,
		"features":         relayFeatures,
		"installing":       !s.install.isReady(),
		"cwd":              s.cwd,
		"uiDir":            s.uiDir,
		"pigPid":           pid,
		"safeMode":         s.safeMode,
		"pigVersion":       pigVersion,
		"pigPiVersion":     piVersion,
		"pigCompatVersion": pigCompatVersion,
	})
	// What the relay said before this client existed: a failed extension
	// build, a pig crash, a refused payload. Without this the app only saw
	// such lines after the *next* reconnect.
	_ = s.send(frame{"type": "relay_logs", "lines": s.logHistory()})
	// A client that arrives mid-install gets the current stage right away; the
	// watcher pushes every later change.
	if status, ok := s.install.frame(); ok && status["state"] != "done" {
		_ = out.send(status)
	}

	files, assets, assetHashes, hash, err := scanUI(s.uiDir)
	if err == nil {
		s.uiMu.Lock()
		s.uiHash = hash
		s.uiMu.Unlock()
		_ = out.send(frame{
			"type":        "relay_ui_pack",
			"hash":        hash,
			"files":       files,
			"assets":      assets,
			"assetHashes": assetHashes,
		})
	}
	s.replayAgent(s.activeAgent())
	return out, gen, nil
}

// sortedRawKeys keeps replayed frames in a stable order, so two reconnects of
// the same agent render identically.
func sortedRawKeys(frames map[string]json.RawMessage) []string {
	keys := make([]string, 0, len(frames))
	for key := range frames {
		keys = append(keys, key)
	}
	sort.Strings(keys)
	return keys
}

func (s *session) detach(conn net.Conn, gen uint64) {
	s.mu.Lock()
	currentGen := s.connGen
	if s.conn == conn && currentGen == gen {
		s.conn = nil
		s.out = nil
	}
	s.mu.Unlock()
	_ = conn.Close()
	// attach() closes the previous socket, so the old connection's detach runs
	// after a new client is already attached. Abandoning "the" transfer or
	// looking up "the" active agent here would hit the new client's restore
	// staging file / freshly started pig.
	if gen != currentGen {
		return
	}
	// The carrier attachment ends with this client connection; the extension
	// mounts stay live in the host and are sent again on the next attach.
	if a := s.activeAgent(); a != nil {
		a.sendViewDetach()
	}
	// A backup/restore is a request from this client; without it the transfer
	// has nowhere to go and must not hold ~/.pig hostage.
	s.abandonTransfer(gen)
	// No client: keep streaming turns, drop an idle active process so a later
	// switch to history does not need one.
	go func() {
		a := s.activeAgent()
		// Give a just-spawned pig time to finish loading extensions. Stopping
		// it mid-load makes pig exit with `load_cancelled`, which looks like a
		// broken install to a client that reconnected during startup.
		if a != nil && !a.isBusy() && time.Since(a.startedAt) > 30*time.Second {
			s.stopAgent(a)
		}
	}()
}

func readSessionSummary(path string) (sid, provider, model, thinking string, count int) {
	if path == "" {
		return
	}
	f, err := os.Open(path)
	if err != nil {
		return
	}
	defer f.Close()
	sc := bufio.NewScanner(f)
	sc.Buffer(make([]byte, 64*1024), 32*1024*1024)
	for sc.Scan() {
		var e struct {
			Type          string `json:"type"`
			ID            string `json:"id"`
			Provider      string `json:"provider"`
			ModelID       string `json:"modelId"`
			ThinkingLevel string `json:"thinkingLevel"`
		}
		if json.Unmarshal(sc.Bytes(), &e) != nil {
			continue
		}
		switch e.Type {
		case "session":
			sid = e.ID
		case "model_change":
			if e.Provider != "" || e.ModelID != "" {
				provider, model = e.Provider, e.ModelID
			}
		case "thinking_level_change":
			if e.ThinkingLevel != "" {
				thinking = e.ThinkingLevel
			}
		case "message":
			count++
		}
	}
	return
}

func readSessionMessages(path string) []json.RawMessage {
	if path == "" {
		return []json.RawMessage{}
	}
	// Return the whole session. The app asks for the total once the reader
	// reaches the top; a fixed cap made the oldest turns unreachable.
	out, _ := scanMessages(path, 0)
	return out
}

// readMessagesFrom reads the messages appended after offset.
func readMessagesFrom(path string, offset int64) []json.RawMessage {
	out, err := scanMessages(path, offset)
	if err != nil {
		return nil
	}
	return out
}

// scanMessages reads message entries from offset and reports the new offset.
// The type check is done on the raw line: most session lines are metadata, and
// unmarshalling each of them just to drop it is the expensive part.
func scanMessages(path string, offset int64) ([]json.RawMessage, error) {
	f, err := os.Open(path)
	if err != nil {
		return nil, err
	}
	defer f.Close()
	if offset > 0 {
		info, statErr := f.Stat()
		if statErr != nil {
			return nil, statErr
		}
		if info.Size() < offset {
			return nil, io.ErrUnexpectedEOF
		}
		if _, err := f.Seek(offset, io.SeekStart); err != nil {
			return nil, err
		}
	}
	out := []json.RawMessage{}
	sc := bufio.NewScanner(f)
	sc.Buffer(make([]byte, 64*1024), 32*1024*1024)
	// Match the key, not a serialized spelling: pig writes compact JSON, but a
	// spaced `"type": "message"` (older files, hand edits) must not be dropped.
	messageMarker := []byte(`"message"`)
	for sc.Scan() {
		line := sc.Bytes()
		if !bytes.Contains(line, messageMarker) {
			continue
		}
		var e struct {
			Type      string          `json:"type"`
			ID        string          `json:"id"`
			Timestamp string          `json:"timestamp"`
			Message   json.RawMessage `json:"message"`
		}
		if json.Unmarshal(line, &e) == nil && e.Type == "message" && len(e.Message) > 0 {
			// The envelope id is the key the app's search hits point at. A
			// message object may carry pig's own id (which need not match the
			// session-file row), and tool payloads contain `"id":` strings, so
			// a byte-level "already present" check is wrong on both counts.
			// Overwrite deliberately: history and search must agree.
			message := e.Message
			if e.ID != "" || e.Timestamp != "" {
				var doc map[string]json.RawMessage
				if json.Unmarshal(message, &doc) == nil {
					changed := false
					if e.ID != "" {
						if encoded, err := json.Marshal(e.ID); err == nil {
							doc["id"] = encoded
							changed = true
						}
					}
					if e.Timestamp != "" {
						if encoded, err := json.Marshal(e.Timestamp); err == nil {
							doc["timestamp"] = encoded
							changed = true
						}
					}
					if changed {
						if encoded, err := json.Marshal(doc); err == nil {
							message = encoded
						}
					}
				}
			}
			out = append(out, message)
		}
	}
	return out, sc.Err()
}

func (s *session) syntheticState(id any) frame {
	path := s.activePathValue()
	sid, provider, model, thinking, count := readSessionSummary(path)
	if thinking == "" {
		// PiG 0.8+ (Pi 1.6+) starts new sessions on "medium"; older files
		// without a thinking_level_change entry used to read as "off".
		thinking = "medium"
	}
	return frame{
		"type":        "response",
		"id":          id,
		"command":     "get_state",
		"success":     true,
		"sessionPath": path,
		"data": frame{
			"model": frame{
				"provider":      provider,
				"id":            model,
				"name":          model,
				"contextWindow": 0,
			},
			"thinkingLevel": thinking,
			"isStreaming":   false,
			"isCompacting":  false,
			"sessionFile":   path,
			"sessionId":     sid,
			"messageCount":  count,
			"live":          false,
		},
	}
}

func (s *session) syntheticMessages(id any) frame {
	limit, imageMode, before, limited := s.takeHistoryLimit(id)
	activePath := s.activePathValue()
	all := s.cachedMessages(activePath)
	if imageMode == "ref" {
		all = s.rewriteHistoryImages(all)
		s.rememberImageRefs(activePath, all)
	}
	start := 0
	end := len(all)
	window := all
	if limited {
		window, start = clipHistoryRange(all, limit, before)
		end = historyRangeEnd(len(all), before)
	}
	return frame{
		"type":        "response",
		"id":          id,
		"command":     "get_messages",
		"success":     true,
		"sessionPath": activePath,
		"data": frame{
			"messages":     window,
			"historyStart": start,
			"historyEnd":   end,
			"historyTotal": len(all),
		},
	}
}

// historyAlignSlack bounds how far a page may move back to reach the user
// message that opened its first turn.
const historyAlignSlack = 24

// maxStreamText caps the assistant text replayed to a reconnecting client.
// Anything longer is re-read from the session file by get_messages.
const maxStreamText = 1 << 20

// historyByteBudget bounds a history page by content, not only by message
// count. A single message can carry a few megabytes of base64 screenshots, so
// "the newest 200 messages" was not a bound on what crossed the socket and was
// parsed on the phone.
const historyByteBudget = 8 << 20

// historyRangeEnd clamps a cursor request to the stored transcript. A negative
// before means the newest page (the legacy growing-window path).
func historyRangeEnd(total, before int) int {
	if before < 0 || before > total {
		return total
	}
	return before
}

// clipHistory keeps the newest `limit` messages of a transcript.
func clipHistory(messages []json.RawMessage, limit int) ([]json.RawMessage, int) {
	return clipHistoryRange(messages, limit, -1)
}

// clipHistoryRange returns the page of at most `limit` messages ending before
// `before` (exclusive; negative means the transcript end). The window is moved
// back to the start of the turn that opened it, so a page does not begin with a
// tool result whose call sits on the previous page. Keeping the end fixed is
// what lets a byte-budgeted page still advance: the caller requests the next
// page with before=historyStart.
func clipHistoryRange(messages []json.RawMessage, limit, before int) ([]json.RawMessage, int) {
	total := len(messages)
	end := historyRangeEnd(total, before)
	if end == 0 {
		return []json.RawMessage{}, 0
	}
	start := 0
	if limit > 0 && end > limit {
		start = end - limit
	}
	// Byte budget: walk back from the end of this page while it still fits.
	// One message is always kept, even when it alone exceeds the budget.
	bytes := 0
	byteStart := end
	for i := end - 1; i >= start; i-- {
		if bytes+len(messages[i]) > historyByteBudget && i < end-1 {
			break
		}
		bytes += len(messages[i])
		byteStart = i
	}
	if byteStart > start {
		start = byteStart
	}
	// Move the window back to the user message that opened the turn, but do not
	// let the alignment blow past the byte budget (24 tool results can be
	// tens of megabytes).
	windowBytes := 0
	for i := start; i < end; i++ {
		windowBytes += len(messages[i])
	}
	for i := 0; i < historyAlignSlack && start > 0; i++ {
		if messageRole(messages[start]) == "user" {
			break
		}
		if windowBytes+len(messages[start-1]) > historyByteBudget*3/2 {
			break
		}
		start--
		windowBytes += len(messages[start])
	}
	return messages[start:end], start
}

// mergeHistory keeps the whole disk transcript and appends the messages pig
// has that are newer than the file (typically the partial assistant message of
// a running turn). Byte equality is enough: both sides carry pig's raw JSON.
func mergeHistory(disk, tail []json.RawMessage) []json.RawMessage {
	if len(disk) == 0 {
		return tail
	}
	if len(tail) == 0 {
		return disk
	}
	// Session files are append-only, so the runtime tail is almost always a
	// suffix of the file (or the whole file plus one streaming message).
	// Finding the common suffix first turns the common case into O(1) slice
	// returns instead of hashing every message of a 18 MB transcript.
	common := 0
	for common < len(disk) && common < len(tail) {
		if !bytes.Equal(disk[len(disk)-1-common], tail[len(tail)-1-common]) {
			break
		}
		common++
	}
	if common == len(tail) {
		return disk
	}
	if common == len(disk) {
		return tail
	}
	// Compaction can leave a tail whose head overlaps the middle of the file.
	// Only the unaligned parts need a content check, and a fixed-size digest
	// keeps multi-megabyte messages out of the map (string(message) copied
	// every message and held it for the life of the call).
	seen := make(map[[32]byte]bool, len(disk)+len(tail))
	out := make([]json.RawMessage, 0, len(disk)+len(tail)-common)
	// The disk row carries the session id the app's search hits point at; the
	// runtime tail for the same message does not, so a byte-level key kept
	// both and the transcript showed every recent turn twice. Key on the
	// message body and keep the disk copy (which has the id).
	add := func(message json.RawMessage, key []byte) {
		var sum [32]byte
		if len(key) > 0 {
			sum = sha256.Sum256(key)
		} else {
			sum = sha256.Sum256(message)
		}
		if seen[sum] {
			return
		}
		seen[sum] = true
		out = append(out, message)
	}
	for _, message := range disk[:len(disk)-common] {
		add(message, messageBodyKey(message))
	}
	for _, message := range tail {
		add(message, messageBodyKey(message))
	}
	return out
}

// messageBodyKey identifies a message by what it says rather than by its
// envelope, so the same turn read from the file and from the runtime's memory
// compares equal. Falls back to nil (raw bytes) for a row without a message
// object, which then dedupes only against an exact copy.
func messageBodyKey(raw json.RawMessage) []byte {
	// Rows are the message object itself (role/content/toolCallId/...), with
	// the session id written in by the relay on the disk path only. Drop the
	// two fields the sources disagree on and key on the rest.
	var body map[string]json.RawMessage
	if json.Unmarshal(raw, &body) != nil {
		return nil
	}
	delete(body, "id")
	delete(body, "timestamp")
	encoded, err := json.Marshal(body)
	if err != nil {
		return nil
	}
	return encoded
}

func messageRole(raw json.RawMessage) string {
	var head struct {
		Role string `json:"role"`
	}
	_ = json.Unmarshal(raw, &head)
	return head.Role
}

// wantHistory records the page size (and optional image mode) requested for a
// get_messages id. The reply is cut when it arrives, whoever produces it.
func (s *session) wantHistory(id any, limit int, imageMode string) {
	s.wantHistoryRange(id, limit, imageMode, -1)
}

// wantHistoryRange records a cursor page request too. before is an exclusive
// transcript index; negative asks for the newest page.
func (s *session) wantHistoryRange(id any, limit int, imageMode string, before int) {
	key := fmt.Sprint(id)
	s.historyMu.Lock()
	defer s.historyMu.Unlock()
	if s.historyLimits == nil || len(s.historyLimits) > 32 {
		s.historyLimits = map[string]int{}
		s.imageModes = map[string]string{}
		s.historyBefore = map[string]int{}
	}
	s.historyLimits[key] = limit
	if before >= 0 {
		if s.historyBefore == nil {
			s.historyBefore = map[string]int{}
		}
		s.historyBefore[key] = before
	} else {
		delete(s.historyBefore, key)
	}
	if imageMode == "ref" {
		if s.imageModes == nil {
			s.imageModes = map[string]string{}
		}
		s.imageModes[key] = imageMode
	} else {
		delete(s.imageModes, key)
	}
}

func (s *session) takeHistoryLimit(id any) (int, string, int, bool) {
	key := fmt.Sprint(id)
	s.historyMu.Lock()
	defer s.historyMu.Unlock()
	limit, ok := s.historyLimits[key]
	mode := s.imageModes[key]
	before, hasBefore := s.historyBefore[key]
	delete(s.historyLimits, key)
	delete(s.imageModes, key)
	delete(s.historyBefore, key)
	if !hasBefore {
		before = -1
	}
	return limit, mode, before, ok
}

// fitHistory trims a forwarded get_messages reply to the window the app asked
// for. pig answers with the whole transcript, screenshots included, so a
// 4000-message session would otherwise cross the socket as one ~18 MB line and
// be parsed in full on the phone.
func (s *session) fitHistory(payload []byte, paths ...string) []byte {
	head := payload
	if len(head) > 256 {
		head = head[:256]
	}
	if !bytes.Contains(head, []byte(`"command":"get_messages"`)) {
		return payload
	}
	// One pass into known fields: get_messages replies carry nothing else, and
	// decoding into maps would copy the whole payload twice more.
	var env struct {
		Type        string          `json:"type"`
		ID          json.RawMessage `json:"id"`
		Command     string          `json:"command"`
		Success     bool            `json:"success"`
		Error       string          `json:"error,omitempty"`
		SessionPath string          `json:"sessionPath,omitempty"`
		Data        struct {
			Messages []json.RawMessage `json:"messages"`
		} `json:"data"`
	}
	if err := json.Unmarshal(payload, &env); err != nil {
		return payload
	}
	var id any
	_ = json.Unmarshal(env.ID, &id)
	limit, imageMode, before, ok := s.takeHistoryLimit(id)
	if !ok || limit <= 0 {
		return payload
	}
	if !env.Success {
		return payload
	}
	messages := env.Data.Messages
	// pig's runtime may only hold the last context window after compaction,
	// while the session file still has every turn. Merge the disk transcript
	// under pig's tail so pulling history during a turn is not capped at what
	// the model currently remembers.
	path := s.activePathValue()
	if len(paths) > 0 {
		path = paths[0]
	}
	if path != "" {
		if disk := s.cachedMessages(path); len(disk) > len(messages) {
			messages = mergeHistory(disk, messages)
		}
	}
	if len(messages) == 0 {
		return payload
	}
	// Rewrite screenshots before clipping: otherwise the byte budget counts
	// multi-megabyte inline base64, pins the window to the same newest suffix
	// for every larger limit, and older pages can never be reached.
	if imageMode == "ref" {
		messages = s.rewriteHistoryImages(messages)
		s.rememberImageRefs(path, messages)
	}
	window, start := clipHistoryRange(messages, limit, before)
	end := historyRangeEnd(len(messages), before)
	out, err := json.Marshal(struct {
		Type        string          `json:"type"`
		ID          json.RawMessage `json:"id"`
		Command     string          `json:"command"`
		Success     bool            `json:"success"`
		Error       string          `json:"error,omitempty"`
		SessionPath string          `json:"sessionPath,omitempty"`
		Data        struct {
			Messages     []json.RawMessage `json:"messages"`
			HistoryStart int               `json:"historyStart"`
			HistoryEnd   int               `json:"historyEnd"`
			HistoryTotal int               `json:"historyTotal"`
		} `json:"data"`
	}{
		Type:        env.Type,
		ID:          env.ID,
		Command:     env.Command,
		Success:     env.Success,
		Error:       env.Error,
		SessionPath: env.SessionPath,
		Data: struct {
			Messages     []json.RawMessage `json:"messages"`
			HistoryStart int               `json:"historyStart"`
			HistoryEnd   int               `json:"historyEnd"`
			HistoryTotal int               `json:"historyTotal"`
		}{window, start, end, len(messages)},
	})
	if err != nil {
		return payload
	}
	return out
}

// msgCacheKeep bounds the cache: every entry can hold a few megabytes.
const msgCacheKeep = 4

// cachedMessages avoids re-reading multi-megabyte JSONL files when switching
// back and forth between history sessions.
//
// Session files are append-only, so when the file only grew we read the new
// tail instead of the whole thing. Without that every reconnect after a turn
// paid for the full 10-20 MB file scan.
func (s *session) cachedMessages(path string) []json.RawMessage {
	if path == "" {
		return []json.RawMessage{}
	}
	info, err := os.Stat(path)
	if err != nil {
		return []json.RawMessage{}
	}
	s.msgMu.Lock()
	entry, ok := s.msgCache[path]
	s.msgMu.Unlock()
	if ok && entry.size == info.Size() && entry.mod.Equal(info.ModTime()) {
		return entry.messages
	}
	var messages []json.RawMessage
	if ok && info.Size() > entry.size {
		messages = make([]json.RawMessage, 0, len(entry.messages)+16)
		messages = append(messages, entry.messages...)
		messages = append(messages, readMessagesFrom(path, entry.size)...)
	} else {
		messages = readSessionMessages(path)
	}
	s.msgMu.Lock()
	if len(s.msgCache) >= msgCacheKeep {
		for cachedPath := range s.msgCache {
			if cachedPath != path {
				delete(s.msgCache, cachedPath)
				break
			}
		}
	}
	s.msgCache[path] = msgCacheEntry{
		size:     info.Size(),
		mod:      info.ModTime(),
		messages: messages,
	}
	s.msgMu.Unlock()
	return messages
}

func (s *session) handleAgentFrame(line []byte, typ string, id any, sessionPath string) {
	// Keep pings and control frames alive, but do not start a half-installed
	// agent from a get_state/switch_session/prompt that arrived too early.
	if !s.install.isReady() {
		// Dropping the request left the app waiting forever with only the
		// install banner to explain it.
		if id != nil {
			_ = s.send(frame{
				"type": "response", "id": id, "command": typ,
				"success": false, "error": "install in progress",
			})
		}
		return
	}
	if abortQueueable(typ) {
		if a := s.activeAgent(); a != nil && s.queueAbortFrame(a, line, typ, id, sessionPath) {
			return
		}
	}
	switch typ {
	case "switch_session":
		// Every other path-taking command validates; without this a client
		// could make pig create/append JSONL at any path it can write.
		if err := validateSessionPath(sessionPath, s.sessionsDir); err != nil {
			_ = s.send(frame{
				"type": "response", "id": id, "command": "switch_session",
				"success": false, "error": err.Error(),
				"sessionPath": s.activePathValue(),
			})
			return
		}
		a := s.switchTo(sessionPath)
		_ = s.send(frame{
			"type": "response", "id": id, "command": "switch_session",
			"success": true, "data": frame{},
		})
		s.replayAgent(a)
	case "get_state":
		if a := s.activeAgent(); a != nil {
			_ = a.pig.write(line)
		} else {
			_ = s.send(s.syntheticState(id))
		}
	case "get_messages":
		if a := s.activeAgent(); a != nil {
			_ = a.pig.write(line)
		} else {
			_ = s.send(s.syntheticMessages(id))
		}
	case "get_session_stats":
		if a := s.activeAgent(); a != nil {
			_ = a.pig.write(line)
		} else {
			_ = s.send(frame{
				"type": "response", "id": id, "command": "get_session_stats",
				"success": true, "sessionPath": s.activePathValue(), "data": frame{},
			})
		}
	case "get_available_models", "get_available_thinking_levels":
		// A fresh backend has no agent yet; without an answer the app never
		// learns that the model list is empty and cannot show its setup banner.
		//
		// With a restored session it is the opposite: the relay stopped the idle
		// pig when the client went away, the app reconnects and opens the model
		// picker, and answering "no models" left it empty until the next prompt.
		// Start the agent for the known session and let pig answer.
		command := "get_available_models"
		empty := frame{"models": []any{}}
		if typ == "get_available_thinking_levels" {
			command = typ
			empty = frame{"levels": []any{}}
		}
		activePath := s.activePathValue()
		if a := s.activeAgent(); a != nil {
			_ = a.pig.write(line)
		} else if activePath != "" {
			if a, err := s.ensureAgent(activePath, true); err == nil {
				_ = a.pig.write(line)
			} else {
				_ = s.send(frame{
					"type":    "relay_error",
					"id":      id,
					"message": fmt.Sprintf("%s: cannot start pig: %v", command, err),
				})
			}
		} else {
			_ = s.send(frame{
				"type": "response", "id": id, "command": command,
				"success": true, "data": empty,
			})
		}
	case "abort":
		a := s.activeAgent()
		if a == nil {
			// Never spawn a fresh pig just to stop nothing.
			_ = s.send(frame{
				"type": "response", "id": id, "command": "abort",
				"success": true, "data": frame{},
			})
			return
		}
		if err := a.pig.write(line); err != nil {
			s.stopAgent(a)
			_ = s.send(frame{
				"type": "response", "id": id, "command": "abort",
				"success": true, "data": frame{},
			})
			return
		}
		s.startAbortWatch(a, id)
	case "prompt":
		a := s.activeAgent()
		if a == nil {
			var err error
			activePath := s.activePathValue()
			a, err = s.ensureAgent(activePath, activePath != "")
			if err != nil {
				_ = s.send(frame{
					"type": "response", "id": id, "command": "prompt",
					"success": false, "error": "cannot start pig: " + err.Error(),
				})
				return
			}
		}
		_ = a.pig.write(line)
	case "new_session":
		// A session the user created and never wrote to is already empty:
		// reuse its process instead of starting another one.
		if a := s.promoteEmptyParked(); a != nil {
			// Any other unwritten session is superseded by this one.
			s.stopEmptyParked()
			_ = s.send(frame{
				"type": "response", "id": id, "command": "new_session",
				"success": true, "data": frame{},
			})
			return
		}
		a := s.activeAgent()
		if a != nil && !a.isBusy() {
			// pig replaces its runtime in-process (~10s). The app opens the empty
			// conversation and the 正在新建对话 banner right away, so the wait is
			// visible but does not block typing.
			_ = a.pig.write(line)
			return
		}
		if _, err := s.ensureAgent("", false); err != nil {
			_ = s.send(frame{
				"type": "response", "id": id, "command": "new_session",
				"success": false, "error": "cannot start pig: " + err.Error(),
			})
			return
		}
		_ = s.send(frame{
			"type": "response", "id": id, "command": "new_session",
			"success": true, "data": frame{},
		})
	case "extension_ui_response":
		if a := s.activeAgent(); a != nil {
			var response struct {
				ID string `json:"id"`
			}
			if json.Unmarshal(line, &response) == nil && response.ID != "" {
				a.clearPending(response.ID)
			}
			_ = a.pig.write(line)
		}
	default:
		// No active session and no session to restore: there is no extension
		// host to attach to. Do not spawn a blank pig just to answer the carrier
		// (the app attaches again on agent_start once the first prompt starts it).
		if strings.HasPrefix(typ, "ui_view_") && s.activeAgent() == nil && s.activePathValue() == "" {
			switch typ {
			case "ui_view_detach":
				_ = s.send(frame{
					"type": "response", "id": id, "command": typ,
					"success": true, "data": frame{},
				})
			case "ui_view_attach":
				_ = s.send(frame{
					"type": "response", "id": id, "command": typ,
					"success": false, "code": "unsupported",
					"error": "unsupported: no active extension host",
				})
			default:
				_ = s.send(frame{
					"type": "response", "id": id, "command": typ,
					"success": false, "code": "stale",
					"error": "stale: the connection does not hold an attachment",
				})
			}
			return
		}
		a := s.activeAgent()
		if a == nil {
			var err error
			activePath := s.activePathValue()
			a, err = s.ensureAgent(activePath, activePath != "")
			if err != nil {
				// Dropping the frame silently leaves the app waiting forever.
				logf("cannot start pig for %s: %v", typ, err)
				_ = s.send(frame{
					"type": "response", "id": id, "command": typ,
					"success": false, "error": "cannot start pig: " + err.Error(),
				})
				return
			}
		}
		_ = a.pig.write(line)
	}
}

func (s *session) handleClientLine(line []byte) {
	var head struct {
		Type        string         `json:"type"`
		ID          any            `json:"id"`
		Token       string         `json:"token"`
		Root        string         `json:"root"`
		Path        string         `json:"path"`
		Name        string         `json:"name"`
		SessionPath string         `json:"sessionPath"`
		Set         map[string]any `json:"set"`
		Provider    string         `json:"provider"`
		Model       string         `json:"model"`
		Window      *int           `json:"contextWindow"`
		Limit       *int           `json:"limit"`
		Source      string         `json:"source"`
		Plugin      string         `json:"plugin"`
		Enabled     *bool          `json:"enabled"`
		Delete      *bool          `json:"delete"`
		Force       bool           `json:"force"`
		Entry       map[string]any `json:"entry"`
		Sessions    *bool          `json:"sessions"`
		UI          *bool          `json:"ui"`
		// Incremental asks for an archive of only the files that changed
		// since Base, which must name the archive the relay produced last.
		Incremental bool   `json:"incremental"`
		Base        string `json:"base"`
		Full        bool   `json:"full"`
		// SkipSafetyBackup is set on the second and later archive of a restore
		// chain: the first one already backed up the live tree and stopped the
		// agents.
		SkipSafetyBackup bool     `json:"skipSafetyBackup"`
		Size             int64    `json:"size"`
		Sha256           string   `json:"sha256"`
		Data             string   `json:"data"`
		ImageMode        string   `json:"imageMode"`
		Before           *int     `json:"before"`
		Refs             []string `json:"refs"`
		Mode             string   `json:"mode"`
		Query            string   `json:"query"`
		Offset           int      `json:"offset"`
	}
	if err := json.Unmarshal(line, &head); err != nil {
		_ = s.send(frame{"type": "relay_error", "message": "invalid json: " + err.Error()})
		return
	}

	if head.Type == "get_messages" && head.Limit != nil && *head.Limit > 0 {
		before := -1
		if head.Before != nil && *head.Before >= 0 {
			before = *head.Before
		}
		s.wantHistoryRange(head.ID, *head.Limit, head.ImageMode, before)
	}

	if !strings.HasPrefix(head.Type, "relay_") {
		s.handleAgentFrame(line, head.Type, head.ID, head.SessionPath)
		return
	}

	switch head.Type {
	case "relay_auth":
	case "relay_ping":
		_ = s.send(frame{"type": "relay_pong", "id": head.ID})
	case "relay_image_get":
		go s.sendImages(head.ID, head.Refs)
	case "relay_search":
		// path limits the scan to one session (in-conversation search); empty
		// searches every session the drawer can show.
		limit := searchMaxResults
		if head.Limit != nil && *head.Limit > 0 {
			limit = *head.Limit
		}
		s.searchSessions(head.ID, head.Query, head.Path, head.Offset, limit)
	case "relay_restart":
		a := s.activeAgent()
		if a != nil && a.isBusy() {
			// Restarting mid-turn kills pig and leaves a partial assistant
			// message; the user can stop first, then restart.
			_ = s.send(frame{
				"type": "relay_error", "id": head.ID,
				"message": "cannot restart while a turn is running",
			})
			break
		}
		if a != nil {
			path := s.agentPath(a)
			s.stopAgent(a)
			na, err := s.ensureAgent(path, path != "")
			if err != nil || na == nil || na.pig == nil || na.pig.cmd == nil ||
				na.pig.cmd.Process == nil {
				message := "restart failed"
				if err != nil {
					message += ": " + err.Error()
				}
				_ = s.send(frame{"type": "relay_error", "id": head.ID, "message": message})
			} else {
				_ = s.send(frame{"type": "relay_restarted", "pid": na.pig.cmd.Process.Pid})
			}
		} else {
			_ = s.send(frame{"type": "relay_restarted", "pid": 0})
		}
	case "relay_install_skip":
		// The installer can wedge (a mirror that never answers, a Go build
		// waiting on a lock). Without an escape hatch the app would sit on the
		// install dialog forever, and the safe-mode switches live behind it.
		s.install.finish()
		_ = os.WriteFile(s.installStatusPath(), []byte(
			`{"state":"done","step":0,"total":0,"message":"skipped by user"}`), 0o600)
		if s.safeMode == "" {
			// Keep the bundled extensions when they are actually there: that is
			// what makes custom providers and secret masking keep working.
			// Only a half-installed tree falls back to all-off.
			mode := "user"
			if len(s.builtinExtensionDirs()) == 0 {
				mode = "all"
			}
			s.safeMode = mode
			_ = s.writeSafeMode(mode)
		}
		_ = s.send(frame{"type": "relay_install", "state": "done", "message": "skipped by user"})
	case "relay_safe_mode":
		mode := head.Mode
		if mode != "" && mode != "all" && mode != "user" {
			_ = s.send(frame{"type": "relay_error", "id": head.ID, "message": "unknown safe mode: " + mode})
			break
		}
		a := s.activeAgent()
		if a != nil && a.isBusy() {
			_ = s.send(frame{
				"type": "relay_error", "id": head.ID,
				"message": "cannot change safe mode while a turn is running",
			})
			break
		}
		if err := s.writeSafeMode(mode); err != nil {
			_ = s.send(frame{"type": "relay_error", "id": head.ID, "message": err.Error()})
			break
		}
		s.safeMode = mode
		if a != nil {
			path := s.agentPath(a)
			s.stopAgent(a)
			if _, err := s.ensureAgent(path, path != ""); err != nil {
				_ = s.send(frame{
					"type": "relay_error", "id": head.ID,
					"message": "restart failed: " + err.Error(),
				})
				break
			}
		}
		_ = s.send(frame{"type": "relay_safe_mode_ok", "id": head.ID, "mode": mode})
	case "relay_projects":
		root := head.Root
		if root == "" {
			root = s.cwd
		}
		if !projectsRootAllowed(s.cwd, root) {
			_ = s.send(frame{"type": "relay_error", "id": head.ID, "message": "projects root is outside the workspace"})
			break
		}
		_ = s.send(frame{"type": "relay_projects", "id": head.ID, "root": root, "projects": listProjects(root)})
	case "relay_sessions":
		sessions := listSessions(s.sessionsDir, &s.metaCache)
		s.agentMu.Lock()
		for _, item := range sessions {
			path, _ := item["path"].(string)
			item["live"] = false
			item["busy"] = false
			if a := s.agents[path]; a != nil {
				item["live"] = true
				item["busy"] = a.isBusy()
			}
		}
		// A session created but not yet written to disk (no message sent) has
		// no file, so the disk scan cannot see it. List it anyway while its pig
		// is alive: otherwise switching away loses it completely.
		known := make(map[string]bool, len(sessions))
		for _, item := range sessions {
			if path, ok := item["path"].(string); ok {
				known[path] = true
			}
		}
		for path, a := range s.agents {
			if path == "" || known[path] || sessionHasContent(path) {
				continue
			}
			sessions = append([]map[string]any{{
				"path":    path,
				"updated": time.Now().UnixMilli(),
				"size":    0,
				"id":      "",
				"cwd":     s.cwd,
				"name":    "",
				"preview": "",
				"live":    true,
				"busy":    a.isBusy(),
				"unsaved": true,
			}}, sessions...)
		}
		active := s.activePath
		s.agentMu.Unlock()
		_ = s.send(frame{
			"type":     "relay_sessions",
			"id":       head.ID,
			"sessions": sessions,
			"active":   active,
		})
	case "relay_session_rename":
		if err := appendSessionInfo(head.Path, head.Name, s.sessionsDir); err != nil {
			_ = s.send(frame{"type": "relay_session_error", "id": head.ID, "message": "rename: " + err.Error()})
		} else {
			_ = s.send(frame{
				"type": "relay_session_renamed", "id": head.ID,
				"path": head.Path, "name": truncateRunes(head.Name, 80),
			})
		}
	case "relay_session_archive":
		s.agentMu.Lock()
		a := s.agents[head.Path]
		s.agentMu.Unlock()
		if a != nil && a.isBusy() {
			_ = s.send(frame{"type": "relay_session_error", "id": head.ID, "message": "session is running; stop it before archiving"})
			break
		}
		if a != nil {
			s.stopAgent(a)
		}
		s.agentMu.Lock()
		if s.activePath == head.Path {
			s.activePath = ""
		}
		s.agentMu.Unlock()
		s.msgMu.Lock()
		delete(s.msgCache, head.Path)
		s.msgMu.Unlock()
		if dest, err := archiveSessionFile(head.Path, s.sessionsDir); err != nil {
			_ = s.send(frame{"type": "relay_session_error", "id": head.ID, "message": "archive: " + err.Error()})
		} else {
			_ = s.send(frame{
				"type": "relay_session_archived", "id": head.ID,
				"path": head.Path, "archived": dest,
			})
		}
	case "relay_archived_sessions":
		_ = s.send(frame{
			"type": "relay_archived_sessions", "id": head.ID,
			"sessions": listArchived(s.sessionsDir),
		})
	case "relay_session_restore":
		if dest, err := restoreArchivedFile(head.Path, s.sessionsDir); err != nil {
			_ = s.send(frame{"type": "relay_session_error", "id": head.ID, "message": "restore: " + err.Error()})
		} else {
			_ = s.send(frame{"type": "relay_session_restored", "id": head.ID, "path": dest})
		}
	case "relay_session_purge":
		if err := purgeArchivedFile(head.Path, s.sessionsDir); err != nil {
			_ = s.send(frame{"type": "relay_session_error", "id": head.ID, "message": "purge: " + err.Error()})
		} else {
			_ = s.send(frame{"type": "relay_session_purged", "id": head.ID, "path": head.Path})
		}
	case "relay_session_delete":
		s.agentMu.Lock()
		a := s.agents[head.Path]
		s.agentMu.Unlock()
		if a != nil && a.isBusy() {
			_ = s.send(frame{"type": "relay_session_error", "id": head.ID, "message": "session is running; stop it before deleting"})
			break
		}
		// The deleted file must not stay the target of a later get_state /
		// ensureAgent call: the next client would have pig load a session that
		// no longer exists.
		s.agentMu.Lock()
		if s.activePath == head.Path {
			s.activePath = ""
		}
		s.agentMu.Unlock()
		if a != nil {
			s.stopAgent(a)
		}
		s.msgMu.Lock()
		delete(s.msgCache, head.Path)
		s.msgMu.Unlock()
		if err := deleteSession(head.Path, s.sessionsDir); err != nil {
			_ = s.send(frame{"type": "relay_session_error", "id": head.ID, "message": "delete: " + err.Error()})
		} else {
			_ = s.send(frame{"type": "relay_session_deleted", "id": head.ID, "path": head.Path})
		}
	case "relay_settings":
		handleSettings(s, head.ID, head.Set)
	case "relay_backup":
		// Both default to on: a complete backup is the safe default, and the
		// app sends explicit switches when the user unticked something.
		includeSessions := head.Sessions == nil || *head.Sessions
		includeUI := head.UI == nil || *head.UI
		s.startBackupWithOptions(head.ID, backupOptions{
			IncludeSessions: includeSessions,
			IncludeUI:       includeUI,
			Incremental:     head.Incremental,
			Base:            head.Base,
			ForceFull:       head.Full,
		})
	case "relay_backup_cancel":
		s.transfer.cancel.Store(true)
	case "relay_restore_begin":
		s.beginRestore(head.ID, head.Name, head.Size, head.SkipSafetyBackup)
	case "relay_restore_chunk":
		s.restoreChunk(head.ID, head.Data)
	case "relay_restore_end":
		s.endRestore(head.ID, head.Sha256)
	case "relay_ext_import_begin":
		s.beginExtensionImport(head.ID, head.Name, head.Size)
	case "relay_ext_import_chunk":
		s.extensionImportChunk(head.ID, head.Data)
	case "relay_ext_import_end":
		s.endExtensionImport(head.ID, head.Sha256)
	case "relay_ext_import_url":
		s.importExtensionSource(head.ID, head.Source)
	case "relay_market_index":
		s.sendMarketIndex(head.ID, head.Force)
	case "relay_market_install":
		s.installMarketPlugin(head.ID, head.Plugin)
	case "relay_market_uninstall":
		s.uninstallMarketPlugin(head.ID, head.Plugin, head.Source)
	case "relay_providers":
		s.sendProviders(head.ID)
	case "relay_provider_save":
		// The auto mode fetches /models on save (up to 20 s); the read loop
		// must keep answering pings and restore chunks meanwhile.
		go s.saveProvider(head.ID, head.Entry)
	case "relay_provider_delete":
		s.deleteProvider(head.ID, head.Entry)
	case "relay_provider_models":
		// A fetch can take seconds; do not block pings or the transcript.
		go s.sendProviderModels(head.ID, head.Entry)
	case "relay_model_cache_refresh":
		// Pig caches a provider's model list for 5 minutes and reads a missing
		// contextWindow/maxTokens as zero (which makes it ask for a single
		// output token). Let the app repair that cache on demand instead of
		// waiting for the TTL.
		s.refreshModelCache(head.ID)
	case "relay_ext_status":
		// `pig status` spawns a second pig; keep it off the read loop.
		go func(id any, force bool) {
			status, err := s.extensionStatus(force)
			if err != nil {
				_ = s.send(frame{"type": "relay_ext_error", "id": id, "message": err.Error()})
				return
			}
			_ = s.send(frame{"type": "relay_ext_status", "id": id, "status": status})
		}(head.ID, head.Force)
	case "relay_ext_toggle":
		enabled := true
		if head.Enabled != nil {
			enabled = *head.Enabled
		}
		if err := s.setExtensionEnabled(head.Source, head.Path, head.Name, enabled); err != nil {
			_ = s.send(frame{"type": "relay_ext_error", "id": head.ID, "message": err.Error()})
			return
		}
		_ = s.send(frame{
			"type": "relay_ext_changed", "id": head.ID,
			"source": head.Source, "enabled": enabled,
		})
	case "relay_ext_remove":
		deleted, err := s.removeExtension(head.Source, head.Delete != nil && *head.Delete)
		if err != nil {
			_ = s.send(frame{"type": "relay_ext_error", "id": head.ID, "message": err.Error()})
			return
		}
		_ = s.send(frame{
			"type": "relay_ext_changed", "id": head.ID,
			"source": head.Source, "removed": true, "deleted": deleted,
		})
	case "relay_model_override":
		handleModelOverride(s, head.ID, head.Provider, head.Model, head.Window)
	case "relay_ui":
		files, assets, assetHashes, hash, err := scanUI(s.uiDir)
		if err != nil {
			_ = s.send(frame{"type": "relay_error", "message": "ui pack: " + err.Error()})
			return
		}
		_ = s.send(frame{
			"type": "relay_ui_pack", "hash": hash, "files": files,
			"assets": assets, "assetHashes": assetHashes,
		})
	case "relay_stop":
		s.mu.Lock()
		conn := s.conn
		s.mu.Unlock()
		if conn != nil {
			_ = conn.Close()
		}
	default:
		_ = s.send(frame{"type": "relay_error", "message": "unknown relay frame: " + head.Type})
	}
}

func (s *session) watchUI() {
	const (
		fast       = 800 * time.Millisecond
		slow       = 5 * time.Second
		quietAfter = 40 // ~32s with no edit before backing off
	)
	timer := time.NewTimer(fast)
	defer timer.Stop()
	interval := fast
	quiet := 0
	for {
		select {
		case <-s.stopped:
			return
		case <-timer.C:
		}
		fingerprint := statUI(s.uiDir)
		s.uiMu.Lock()
		same := fingerprint != "" && s.uiStat == fingerprint
		s.uiMu.Unlock()
		if same {
			quiet++
			if quiet >= quietAfter && interval != slow {
				interval = slow
			}
			timer.Reset(interval)
			continue
		}
		files, assets, assetHashes, hash, err := scanUI(s.uiDir)
		if err != nil {
			timer.Reset(interval)
			continue
		}
		s.uiMu.Lock()
		changed := hash != s.uiHash
		s.uiHash = hash
		if fingerprint != "" {
			s.uiStat = fingerprint
		}
		s.uiMu.Unlock()
		quiet = 0
		interval = fast
		if changed {
			_ = s.send(frame{
				"type": "relay_ui_pack", "hash": hash, "files": files,
				"assets": assets, "assetHashes": assetHashes,
			})
		}
		timer.Reset(interval)
	}
}

// settingsKey describes one settings.json key the app may read and write.
type settingsKey struct {
	kind string // "bool", "int", "enum"
	enum []string
	min  int
}

var editableSettings = map[string]settingsKey{
	"compaction.enabled":          {kind: "bool"},
	"compaction.reserveTokens":    {kind: "int", min: 1024},
	"compaction.keepRecentTokens": {kind: "int", min: 1024},
	"cacheWarming":                {kind: "enum", enum: []string{"off", "streaming", "idle"}},
	"hideThinkingBlock":           {kind: "bool"},
	// The Android UI's language. Plugins read it to answer in the same language;
	// "" follows the system and is resolved by the app before it is written.
	"ui.language":           {kind: "enum", enum: []string{"", "zh", "en"}},
	"retry.enabled":         {kind: "bool"},
	"retry.maxRetries":      {kind: "int", min: 0},
	"retry.baseDelayMs":     {kind: "int", min: 0},
	"retry.maxAgentDelayMs": {kind: "int", min: 0},
	"defaultThinkingLevel": {kind: "enum", enum: []string{
		"off", "minimal", "low", "medium", "high", "xhigh", "max",
	}},
	"thinkingBudgets.minimal": {kind: "int", min: 0},
	"thinkingBudgets.low":     {kind: "int", min: 0},
	"thinkingBudgets.medium":  {kind: "int", min: 0},
	"thinkingBudgets.high":    {kind: "int", min: 0},
}

// settingsWriteMu serializes every read-modify-write of settings.json. The
// embedded-extension installer appends `packages` entries right after the
// relay starts, while the app can send relay_settings at the same time; with
// no lock (and a fixed .tmp name) one writer silently replaced the other.
var settingsWriteMu sync.Mutex

// pig 0.8 changed cacheWarming's default from "streaming" to "idle". An
// absent key means that effective default; report it so the app does not draw
// an empty choice while pig is actually warming the cache between turns.
const defaultCacheWarming = "idle"

// handleSettings reads settings.json, or merges the allow-listed keys from the
// frame's `set` object and writes it back. Unknown keys are preserved.
func handleSettings(s *session, id any, set map[string]any) {
	var root map[string]interface{}
	err := s.withSettingsLock(func() error {
		var err error
		root, err = readSettingsFile(s.settingsPath)
		if err != nil {
			return err
		}
		if set == nil {
			return nil
		}
		for path, raw := range set {
			key, ok := editableSettings[path]
			if !ok {
				continue
			}
			value, ok := coerceSetting(key, raw)
			if !ok {
				continue
			}
			setPath(root, path, value)
		}
		return writeSettingsFile(s.settingsPath, root)
	})
	if err != nil {
		_ = s.send(frame{"type": "relay_settings_error", "id": id, "message": err.Error()})
		return
	}
	// Resolve the effective defaults after the write, so an unrelated save
	// does not persist a key the user never set.
	if value, _ := root["cacheWarming"].(string); value == "" {
		root["cacheWarming"] = defaultCacheWarming
	}
	_ = s.send(frame{
		"type":     "relay_settings",
		"id":       id,
		"settings": root,
		"editable": editableSettingsList(),
	})
}

func editableSettingsList() []string {
	list := make([]string, 0, len(editableSettings))
	for key := range editableSettings {
		list = append(list, key)
	}
	sort.Strings(list)
	return list
}

// handleModelOverride pins (or clears, with a zero window) the context window
// of `provider/model` in models.json under
// `providers.<provider>.modelOverrides.<model>.contextWindow`. PiG reads that
// file when it starts, so the value applies to newly spawned agents — the app
// uses it to make a user-pinned context length real instead of display-only.
func handleModelOverride(s *session, id any, provider, model string, window *int) {
	fail := func(msg string) {
		_ = s.send(frame{"type": "relay_model_override_error", "id": id, "message": msg})
	}
	if provider == "" || model == "" {
		fail("provider and model are required")
		return
	}
	if window != nil && (*window < 0 || *window > 10_000_000) {
		fail("contextWindow out of range")
		return
	}
	path := filepath.Join(filepath.Dir(s.settingsPath), "models.json")
	value := 0
	if window != nil && *window > 0 {
		value = *window
	}
	err := withFileLock(path, func() error {
		root, err := readSettingsFile(path)
		if err != nil {
			return err
		}
		providers, _ := root["providers"].(map[string]interface{})
		if providers == nil {
			// A fresh install can have an empty (or missing) models.json. Creating
			// the container is safe: the only owner of this file is the app.
			providers = map[string]interface{}{}
			root["providers"] = providers
		}
		entry, _ := providers[provider].(map[string]interface{})
		if entry == nil {
			// Keep the pin instead of failing: an entry with only modelOverrides is
			// valid for pig (custom-endpoints still supplies baseUrl/apiKey).
			entry = map[string]interface{}{}
			providers[provider] = entry
		}
		overrides, _ := entry["modelOverrides"].(map[string]interface{})
		if overrides == nil {
			overrides = map[string]interface{}{}
			entry["modelOverrides"] = overrides
		}
		fields, _ := overrides[model].(map[string]interface{})
		if fields == nil {
			fields = map[string]interface{}{}
		}
		if window != nil && *window > 0 {
			fields["contextWindow"] = value
			overrides[model] = fields
		} else {
			delete(fields, "contextWindow")
			if len(fields) == 0 {
				delete(overrides, model)
			} else {
				overrides[model] = fields
			}
		}
		return writeSettingsFile(path, root)
	})
	if err != nil {
		fail(err.Error())
		return
	}
	_ = s.send(frame{
		"type":          "relay_model_override",
		"id":            id,
		"provider":      provider,
		"model":         model,
		"contextWindow": value,
	})
}

func readSettingsFile(path string) (map[string]interface{}, error) {
	root := map[string]interface{}{}
	data, err := os.ReadFile(path)
	if err != nil {
		if os.IsNotExist(err) {
			return root, nil
		}
		return nil, err
	}
	if len(bytes.TrimSpace(data)) == 0 {
		return root, nil
	}
	if err := json.Unmarshal(data, &root); err != nil {
		return nil, fmt.Errorf("settings.json: %w", err)
	}
	return root, nil
}

func writeSettingsFile(path string, root map[string]interface{}) error {
	data, err := json.MarshalIndent(root, "", "  ")
	if err != nil {
		return err
	}
	if existing, err := os.ReadFile(path); err == nil {
		backup := path + ".bak-" + time.Now().Format("20060102-150405") + "-pre-app"
		if err := os.WriteFile(backup, existing, 0o600); err != nil {
			return err
		}
	}
	// A unique temp name: two writers sharing `settings.json.tmp` used to
	// rename each other's bytes into place.
	tmp, err := os.CreateTemp(filepath.Dir(path), ".settings-*.tmp")
	if err != nil {
		return err
	}
	tmpName := tmp.Name()
	if _, err := tmp.Write(append(data, '\n')); err != nil {
		_ = tmp.Close()
		_ = os.Remove(tmpName)
		return err
	}
	if err := tmp.Chmod(0o600); err != nil {
		_ = tmp.Close()
		_ = os.Remove(tmpName)
		return err
	}
	if err := tmp.Sync(); err != nil {
		_ = tmp.Close()
		_ = os.Remove(tmpName)
		return err
	}
	if err := tmp.Close(); err != nil {
		_ = os.Remove(tmpName)
		return err
	}
	if err := os.Rename(tmpName, path); err != nil {
		_ = os.Remove(tmpName)
		return err
	}
	return nil
}

// coerceSetting accepts the JSON shapes the app sends (numbers arrive as
// float64) and rejects values of the wrong type or outside the allow-list.
func coerceSetting(key settingsKey, raw interface{}) (interface{}, bool) {
	switch key.kind {
	case "bool":
		value, ok := raw.(bool)
		return value, ok
	case "int":
		number, ok := raw.(float64)
		if !ok {
			if n, ok2 := raw.(int); ok2 {
				number, ok = float64(n), true
			}
		}
		if !ok {
			return nil, false
		}
		value := int(number)
		if value < key.min {
			return nil, false
		}
		return value, true
	case "enum":
		value, ok := raw.(string)
		if !ok {
			return nil, false
		}
		for _, allowed := range key.enum {
			if value == allowed {
				return value, true
			}
		}
	}
	return nil, false
}

func setPath(root map[string]interface{}, path string, value interface{}) {
	parts := strings.Split(path, ".")
	node := root
	for _, part := range parts[:len(parts)-1] {
		next, ok := node[part].(map[string]interface{})
		if !ok {
			next = map[string]interface{}{}
			node[part] = next
		}
		node = next
	}
	node[parts[len(parts)-1]] = value
}

// safeModePath is where the app's safe-mode choice lives. It sits in state so a
// backup carries it and a relay restart re-reads it.
func safeModePath(cwd string) string {
	return filepath.Join(cwd, ".pig", "state", "android-safe-mode.json")
}

func readSafeMode(cwd string) string {
	raw, err := os.ReadFile(safeModePath(cwd))
	if err != nil {
		return ""
	}
	var doc struct {
		Mode string `json:"mode"`
	}
	if json.Unmarshal(raw, &doc) != nil {
		return ""
	}
	if doc.Mode != "all" && doc.Mode != "user" {
		return ""
	}
	return doc.Mode
}

func (s *session) writeSafeMode(mode string) error {
	path := safeModePath(s.cwd)
	if mode == "" {
		if err := os.Remove(path); err != nil && !os.IsNotExist(err) {
			return err
		}
		return nil
	}
	if err := os.MkdirAll(filepath.Dir(path), 0o755); err != nil {
		return err
	}
	raw, _ := json.Marshal(map[string]string{"mode": mode})
	return os.WriteFile(path, raw, 0o600)
}

// safeModeArgs turns the choice into pig flags. "user" keeps the extensions the
// relay ships (and plan) by loading them explicitly, which --no-extensions
// still honours, and drops everything the user installed.
func (s *session) safeModeArgs() []string {
	switch s.safeMode {
	case "all":
		return []string{"--no-extensions", "--no-skills", "--no-context-files"}
	case "user":
		args := []string{"--no-extensions"}
		for _, dir := range s.builtinExtensionDirs() {
			args = append(args, "-e", dir)
		}
		return args
	}
	return nil
}

// builtinExtensionDirs lists the bundled Go extensions that have a factory.
// i18n is a shared package, not an extension, and loading it with -e fails.
func (s *session) builtinExtensionDirs() []string {
	var dirs []string
	pigkit := filepath.Join(s.agentDir(), "pigkit")
	if entries, err := os.ReadDir(pigkit); err == nil {
		for _, entry := range entries {
			if !entry.IsDir() {
				continue
			}
			dir := filepath.Join(pigkit, entry.Name())
			if _, err := os.Stat(filepath.Join(dir, "extension.go")); err == nil {
				dirs = append(dirs, dir)
			}
		}
	}
	for _, name := range []string{"plan", "subagent"} {
		dir := filepath.Join(s.agentDir(), "extensions", name)
		if _, err := os.Stat(filepath.Join(dir, "extension.go")); err == nil {
			dirs = append(dirs, dir)
		}
	}
	return dirs
}
