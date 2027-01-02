package main

import (
	"bufio"
	"bytes"
	"encoding/json"
	"errors"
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
	pig     *pigProcess
	acp     *acpBridge
	backend string
	path    string
	// When the process was spawned. A client reconnect must not stop a pig
	// that is still loading/compiling its extensions (pig exits with
	// `load_cancelled` and the app only sees a crash loop).
	startedAt time.Time

	mu             sync.Mutex
	streamText     strings.Builder
	streamThinking strings.Builder
	lastPreview    string
	liveStatus     string
	turnStartedAt  int64
	activeTools    map[string]toolProgress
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
	Args    json.RawMessage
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
	// backends stores detected/configured agent backends (pig, agy, dsh).
	backends *backendStore
	// Persistent ACP subprocess pool & per-backend metadata cache.
	acpPoolMu       sync.Mutex
	acpClients      map[string]*acpClient
	acpMeta         map[string]*acpBackendCache
	lastBackendPath map[string]string
	// External ACP session discovery & on-demand hydration state.
	acpSyncMu            sync.Mutex
	acpSyncAt            time.Time
	acpHydrateMu         sync.Mutex
	dshSessionsOverride  string
	allowExternalACPSync bool
}

func (a *agentProc) backendName() string {
	if a == nil || a.backend == "" {
		return backendPiG
	}
	return a.backend
}

func (a *agentProc) writeLine(line []byte) error {
	if a == nil {
		return errors.New("agent not started")
	}
	if a.acp != nil {
		return a.acp.write(line)
	}
	if a.pig == nil {
		return errors.New("pig not started")
	}
	return a.pig.write(line)
}

func (a *agentProc) stopProc() {
	if a == nil {
		return
	}
	if a.acp != nil {
		a.acp.stop()
		return
	}
	if a.pig != nil {
		a.pig.stop()
	}
}

func (a *agentProc) procPID() int {
	if a == nil {
		return 0
	}
	if a.acp != nil {
		return a.acp.pid()
	}
	if a.pig != nil && a.pig.cmd != nil && a.pig.cmd.Process != nil {
		return a.pig.cmd.Process.Pid
	}
	return 0
}

func (s *session) currentBackend() string {
	if a := s.activeAgent(); a != nil {
		return a.backendName()
	}
	if p := s.activePathValue(); p != "" {
		return backendForSessionPath(p)
	}
	if s.backends != nil {
		return s.backends.activeBackend()
	}
	return backendPiG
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
		extReady:        make(chan struct{}),
		install:         newInstallGate(),
		safeMode:        readSafeMode(cwd),
		backends:        newBackendStore(filepath.Dir(sessionsDir)),
		acpClients:      map[string]*acpClient{},
		acpMeta:         map[string]*acpBackendCache{},
		lastBackendPath: map[string]string{},
	}
	s.loadACPMetaCache()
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
			a.stopProc()
		}
		s.stopAllACPClients()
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
		Aborted bool   `json:"aborted"`
		Data    struct {
			SessionFile string          `json:"sessionFile"`
			Attachment  json.RawMessage `json:"attachment"`
		} `json:"data"`
		Message struct {
			Role    string          `json:"role"`
			Content json.RawMessage `json:"content"`
		} `json:"message"`
		AssistantMessageEvent struct {
			Type  string `json:"type"`
			Delta string `json:"delta"`
		} `json:"assistantMessageEvent"`
		ToolCallID    string          `json:"toolCallId"`
		ToolName      string          `json:"toolName"`
		Args          json.RawMessage `json:"args"`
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
		a.lastPreview = ""
		a.turnStartedAt = time.Now().UnixMilli()
		a.liveStatus = "thinking"
		a.mu.Unlock()
	case "agent_end", "agent_settled", "error":
		a.mu.Lock()
		a.busy = false
		a.liveStatus = ""
		a.turnStartedAt = 0
		preview := strings.TrimSpace(a.lastPreview)
		if preview == "" {
			preview = previewFirstLine(a.streamText.String(), 160)
		}
		a.streamText.Reset()
		a.streamThinking.Reset()
		a.activeTools = map[string]toolProgress{}
		a.mu.Unlock()
		if !s.isActive(a) {
			if head.Type == "agent_settled" && !head.Aborted {
				backend := strings.TrimSpace(strings.ToLower(a.backend))
				if backend == "" {
					backend = backendPiG
				}
				path := s.agentPath(a)
				go func(be, sp, pv string) {
					_ = s.send(frame{
						"type":         "relay_session_done",
						"backend":      be,
						"sessionPath":  sp,
						"preview":      pv,
						"busyBackends": s.busyBackends(),
					})
				}(backend, path, preview)
			}
			go s.reapAgent(a)
		}
	case "message_start":
		if head.Message.Role == "assistant" {
			a.mu.Lock()
			a.streamText.Reset()
			a.streamThinking.Reset()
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
			a.liveStatus = "writing"
			a.mu.Unlock()
		} else if head.AssistantMessageEvent.Type == "thinking_delta" && head.AssistantMessageEvent.Delta != "" {
			a.mu.Lock()
			if a.streamThinking.Len() < maxStreamText {
				a.streamThinking.WriteString(head.AssistantMessageEvent.Delta)
			}
			a.liveStatus = "thinking"
			a.mu.Unlock()
		}
	case "message_end":
		if head.Message.Role == "assistant" {
			extracted := extractMessagePreview(head.Message.Content)
			a.mu.Lock()
			if extracted != "" {
				a.lastPreview = extracted
			} else if p := previewFirstLine(a.streamText.String(), 160); p != "" {
				a.lastPreview = p
			}
			a.streamText.Reset()
			a.streamThinking.Reset()
			a.mu.Unlock()
		}
	case "tool_execution_start":
		if head.ToolCallID != "" {
			a.mu.Lock()
			a.activeTools[head.ToolCallID] = toolProgress{
				Name: head.ToolName,
				Args: append(json.RawMessage(nil), head.Args...),
			}
			if head.ToolName != "" {
				a.liveStatus = "tool:" + head.ToolName
			}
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
			if a.busy {
				next := "thinking"
				for _, t := range a.activeTools {
					if t.Name != "" {
						next = "tool:" + t.Name
						break
					}
				}
				a.liveStatus = next
			}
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

// agentDraftKey returns the map key in s.agents for an agent whose session has
// not yet been assigned a file path. PiG keeps "" for backward compatibility;
// each ACP backend gets its own draft key so PiG, AGY, and DSH can stay open
// simultaneously without overwriting each other.
func agentDraftKey(backend string) string {
	b := normalizeBackendID(backend)
	if b == backendPiG {
		return ""
	}
	return "\x00draft:" + b
}

func isDraftAgentKey(path string) bool {
	return path == "" || strings.HasPrefix(path, "\x00")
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
	dk := agentDraftKey(a.backendName())
	if s.agents[dk] == a {
		delete(s.agents, dk)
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
	if s.lastBackendPath != nil {
		s.acpPoolMu.Lock()
		s.lastBackendPath[a.backendName()] = path
		s.acpPoolMu.Unlock()
	}
}

// secretSystemPrompt explains the placeholders the agent extension puts into
// the provider context.
const secretSystemPrompt = "Credential placeholders: a value shaped like $$NAME_HASH$$ is a real " +
	"credential that the agent masks in your context. Pass it to tools unchanged (shell, files, HTTP); " +
	"the agent restores the real value before the tool runs. Never guess or expand one."

// startAgent launches pig with --session (when path is set) so no switch is
// needed for history sessions.
func (s *session) startAgent(path string, load bool) (*agentProc, error) {
	backend := backendPiG
	if load && path != "" {
		backend = backendForSessionPath(path)
	} else if s.backends != nil {
		backend = s.backends.activeBackend()
	}
	return s.startAgentForBackend(backend, path, load)
}

func (s *session) startAgentForBackend(backend, path string, load bool) (*agentProc, error) {
	backend = normalizeBackendID(backend)
	if backend != backendPiG {
		return s.startACPAgent(backend, path, load)
	}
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
		backend:     backendPiG,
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
		dk := agentDraftKey(a.backendName())
		if s.agents[dk] == a {
			delete(s.agents, dk)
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
	keyPath := a.path
	if keyPath == "" {
		keyPath = path
	}
	mapKey := keyPath
	if mapKey == "" {
		mapKey = agentDraftKey(a.backendName())
	}
	s.agentMu.Lock()
	old := s.active
	if keyPath == "" {
		if stale := s.agents[mapKey]; stale != nil && stale != a && !stale.isBusy() {
			delete(s.agents, mapKey)
			go stale.stopProc()
		}
	}
	s.agents[mapKey] = a
	s.active = a
	s.activePath = keyPath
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
	dk := agentDraftKey(a.backendName())
	if s.agents[dk] == a {
		delete(s.agents, dk)
	}
	if s.agents[""] == a {
		delete(s.agents, "")
	}
	if s.active == a {
		s.active = nil
	}
	s.agentMu.Unlock()
	s.dropAbort(a)
	a.stopProc()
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
		if a == s.active || isDraftAgentKey(path) || a.isBusy() || sessionHasContent(path) {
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
		if a == s.active || a.isBusy() || isDraftAgentKey(path) || sessionHasContent(path) {
			continue
		}
		if a.backendName() != backendPiG {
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

// parkedAgentForBackend finds the best already-running/parked agent for a
// backend: a busy agent first, then its last active session path, then any
// parked agent of that backend (preferring one with a session file).
func (s *session) parkedAgentForBackend(backend string) *agentProc {
	target := normalizeBackendID(backend)
	var lastPath string
	if s.lastBackendPath != nil {
		s.acpPoolMu.Lock()
		lastPath = s.lastBackendPath[target]
		s.acpPoolMu.Unlock()
	}
	s.agentMu.Lock()
	defer s.agentMu.Unlock()
	if s.active != nil && s.active.backendName() == target && s.active.isBusy() {
		return s.active
	}
	for _, a := range s.agents {
		if a != nil && a.backendName() == target && a.isBusy() {
			return a
		}
	}
	if lastPath != "" {
		if a := s.agents[lastPath]; a != nil && a.backendName() == target {
			return a
		}
	}
	if s.active != nil && s.active.backendName() == target {
		return s.active
	}
	var fallback *agentProc
	for k, a := range s.agents {
		if a == nil || a.backendName() != target {
			continue
		}
		if !isDraftAgentKey(k) {
			return a
		}
		fallback = a
	}
	return fallback
}

// busyBackends returns the sorted list of backend ids that currently have at
// least one running turn (active or parked in background).
func (s *session) busyBackends() []string {
	seen := map[string]bool{}
	s.agentMu.Lock()
	if s.active != nil && s.active.isBusy() {
		seen[s.active.backendName()] = true
	}
	for _, a := range s.agents {
		if a != nil && a.isBusy() {
			seen[a.backendName()] = true
		}
	}
	s.agentMu.Unlock()
	if len(seen) == 0 {
		return nil
	}
	out := make([]string, 0, len(seen))
	for b := range seen {
		out = append(out, b)
	}
	sort.Strings(out)
	return out
}

// switchTo makes path active, reusing a parked agent when it exists. Idle
// same-backend agents of the previous session are stopped; busy agents and
// agents belonging to another backend stay parked so PiG/AGY/DSH can run
// concurrently.
func (s *session) switchTo(path string) *agentProc {
	targetBackend := backendForSessionPath(path)
	if path != "" && s.backends != nil {
		_ = s.backends.setActiveBackend(targetBackend)
	}
	s.agentMu.Lock()
	old := s.active
	a := s.agents[path]
	s.active = a
	s.activePath = path
	s.agentMu.Unlock()
	if path != "" && s.lastBackendPath != nil {
		s.acpPoolMu.Lock()
		s.lastBackendPath[targetBackend] = path
		s.acpPoolMu.Unlock()
	}
	if old != nil && old != a {
		oldBackend := old.backendName()
		oldPath := s.agentPath(old)
		if oldPath != "" && s.lastBackendPath != nil {
			s.acpPoolMu.Lock()
			s.lastBackendPath[oldBackend] = oldPath
			s.acpPoolMu.Unlock()
		}
		// The app is leaving this session's view attachment behind; the
		// carrier allows one per connection, and a busy parked pig comes back.
		old.sendViewDetach()
		if !old.isBusy() && oldBackend == targetBackend && sessionHasContent(oldPath) {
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
	resumeThink := a.streamThinking.String()
	liveStatus := a.liveStatus
	turnStartedAt := a.turnStartedAt
	isBusy := a.busy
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
	if isBusy || resume != "" || resumeThink != "" || liveStatus != "" {
		f := frame{
			"type": "relay_resume",
			"text": resume,
			"busy": isBusy,
		}
		if resumeThink != "" {
			f["thinking"] = resumeThink
		}
		if liveStatus != "" {
			f["status"] = liveStatus
		}
		if turnStartedAt > 0 {
			f["startedAt"] = turnStartedAt
		}
		_ = s.send(f)
	}
	for id, tool := range tools {
		tf := frame{
			"type":          "relay_tool",
			"toolCallId":    id,
			"toolName":      tool.Name,
			"partialResult": tool.Partial,
		}
		if len(tool.Args) > 0 {
			tf["args"] = tool.Args
		}
		_ = s.send(tf)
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
	if len(attachment) == 0 || (a.pig == nil && a.acp == nil) {
		return
	}
	line, err := json.Marshal(struct {
		Type       string          `json:"type"`
		Attachment json.RawMessage `json:"attachment"`
	}{"ui_view_detach", attachment})
	if err != nil {
		return
	}
	_ = a.writeLine(line)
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
	if a := s.activeAgent(); a != nil {
		pid = a.procPID()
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
		"backends":         s.listBackends(),
		"activeBackend":    s.currentBackend(),
		"busyBackends":     s.busyBackends(),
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

func previewFirstLine(text string, maxRunes int) string {
	for _, line := range strings.Split(text, "\n") {
		trimmed := strings.TrimSpace(line)
		if trimmed == "" {
			continue
		}
		r := []rune(trimmed)
		if len(r) > maxRunes && maxRunes > 1 {
			return string(r[:maxRunes-1]) + "…"
		}
		return trimmed
	}
	return ""
}

func extractMessagePreview(raw json.RawMessage) string {
	if len(raw) == 0 {
		return ""
	}
	var s string
	if json.Unmarshal(raw, &s) == nil && strings.TrimSpace(s) != "" {
		return previewFirstLine(s, 160)
	}
	var blocks []struct {
		Type string `json:"type"`
		Text string `json:"text"`
	}
	if json.Unmarshal(raw, &blocks) == nil {
		for _, b := range blocks {
			if (b.Type == "" || b.Type == "text") && strings.TrimSpace(b.Text) != "" {
				return previewFirstLine(b.Text, 160)
			}
		}
	}
	return ""
}
