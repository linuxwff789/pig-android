package main

import (
	"bufio"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"log"
	"math"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"
)

// acpModel describes one model surfaced by an ACP agent (either via
// `models.availableModels` like AGY or `configOptions[category=model]` like DSH).
type acpModel struct {
	Provider      string
	ID            string
	Name          string
	Reasoning     bool
	Images        bool
	ContextWindow int
}

type acpPermissionPending struct {
	rpcID   json.RawMessage
	options []acpPermOption
}

type acpPermOption struct {
	OptionID string `json:"optionId"`
	Name     string `json:"name"`
	Kind     string `json:"kind"`
}

type acpModeInfo struct {
	ID          string `json:"id"`
	Name        string `json:"name"`
	Description string `json:"description,omitempty"`
}

type acpPromptImage struct {
	Data     string `json:"data"`
	MimeType string `json:"mimeType"`
}

type acpQueuedPrompt struct {
	kind   string // "steer" or "followUp"
	text   string
	images []acpPromptImage
}

type acpSessionStats struct {
	inputTokens       int64
	outputTokens      int64
	cacheReadTokens   int64
	cacheWriteTokens  int64
	cost              float64
	contextTokens     int
	contextWindow     int
	userMessages      int
	assistantMessages int
	toolCalls         int
	toolResults       int
}

// acpBridge adapts an ACP v1 stdio agent (`agy acp --stdio` or `dsh-termux acp`)
// to the exact PiG RPC JSONL frame stream that pig-relay and the Android app speak.
type acpBridge struct {
	session *session
	agent   *agentProc
	backend string
	client  *acpClient

	mu sync.Mutex

	acpSessionID     string
	sessionFile      string
	headerWritten    bool
	supportsImages   bool
	canResume        bool
	canLoad          bool
	canFork          bool
	canClose         bool
	models           []acpModel
	currentModel     acpModel
	modelConfigID    string // non-empty when models come from configOptions (DSH)
	thinkingConfigID string // non-empty when thought_level/reasoning_effort is a configOption
	thinkingLevels   []string
	thinkingLevel    string
	modes            []acpModeInfo
	currentMode      string
	commands         []map[string]any

	// Streaming turn accumulator & queued prompts.
	turnActive           bool
	planDone             bool
	turnSeq              int
	turnStartAt          time.Time
	stepStartAt          time.Time
	firstTokAt           time.Time
	lastTokAt            time.Time
	burstStartAt         time.Time
	burstTokens          float64
	burstChunks          int
	activeGenDur         time.Duration
	toolBusySince        time.Time
	turnToolDur          time.Duration
	lastSpeedEmitAt      time.Time
	turnEstOutTokens     float64
	turnUsageApplied     bool
	turnInputTokens      int64
	turnOutputTokens     int64
	turnCacheReadTokens  int64
	turnCacheWriteTokens int64
	turnCost             float64
	assistantOpen        bool
	assistantID          string
	assistantText        strings.Builder
	assistantThink       strings.Builder
	activeToolName       map[string]string
	activeToolArgs       map[string]json.RawMessage
	activeToolOut        map[string]*strings.Builder
	activeToolDiff       map[string]string
	activeToolImages     map[string][]frame
	activeToolExit       map[string]*int
	activeToolStart      map[string]time.Time
	activeToolTimer      map[string]*time.Timer
	pendingPerms         map[string]acpPermissionPending
	permCounter          int
	cancelPrompt         context.CancelFunc
	steerQueue           []acpQueuedPrompt
	followUpQueue        []acpQueuedPrompt
	steerInterrupt       bool
	stats                acpSessionStats
	taskTracker          *acpTaskTracker

	fileMu sync.Mutex
}

func (s *session) startACPAgent(backend, path string, load bool) (*agentProc, error) {
	if !s.install.isReady() {
		return nil, errors.New("install in progress")
	}

	a := &agentProc{
		backend:     backend,
		path:        path,
		startedAt:   time.Now(),
		activeTools: map[string]toolProgress{},
		pendingUI:   map[string]json.RawMessage{},
		widgets:     map[string]json.RawMessage{},
		statuses:    map[string]json.RawMessage{},
	}

	b := &acpBridge{
		session:          s,
		agent:            a,
		backend:          backend,
		activeToolName:   map[string]string{},
		activeToolArgs:   map[string]json.RawMessage{},
		activeToolOut:    map[string]*strings.Builder{},
		activeToolDiff:   map[string]string{},
		activeToolImages: map[string][]frame{},
		activeToolExit:   map[string]*int{},
		activeToolStart:  map[string]time.Time{},
		activeToolTimer:  map[string]*time.Timer{},
		pendingPerms:     map[string]acpPermissionPending{},
		taskTracker:      newACPTaskTracker(),
	}
	a.acp = b

	if cached := s.getACPMeta(backend); cached != nil {
		b.models = cached.Models
		b.currentModel = cached.CurrentModel
		b.modelConfigID = cached.ModelConfigID
		b.thinkingConfigID = cached.ThinkingConfigID
		b.thinkingLevels = cached.ThinkingLevels
		b.thinkingLevel = cached.ThinkingLevel
		b.modes = cached.Modes
		b.currentMode = cached.CurrentMode
		b.commands = cached.Commands
		b.stats.contextWindow = cached.ContextWindow
	}
	if backend == backendDSH && len(b.commands) == 0 {
		b.commands = s.discoverDSHCommands()
	}

	ctx, cancel := context.WithTimeout(context.Background(), 20*time.Second)
	defer cancel()
	client, err := s.acquireACPClient(ctx, backend)
	if err != nil {
		return nil, err
	}
	b.client = client
	b.supportsImages = client.initCaps.SupportsImages
	b.canResume = client.initCaps.CanResume
	b.canLoad = client.initCaps.CanLoad
	b.canFork = client.initCaps.CanFork
	b.canClose = client.initCaps.CanClose

	if !s.hasBusyBackendAgent(backend) {
		client.SetHandlers(
			b.onNotify,
			b.onRequest,
			func(line string) {
				a.rememberStderr(line)
				s.emitLog(backend, logLevel(line), line)
				log.Printf("%s stderr: %s", backend, line)
			},
		)
	}

	if err := b.initialize(ctx, path, load); err != nil {
		return nil, err
	}
	a.path = b.sessionFile
	return a, nil
}

func (b *acpBridge) initialize(ctx context.Context, existingPath string, load bool) error {
	if load && existingPath != "" {
		return b.openOrResumeSession(ctx, existingPath)
	}
	return b.createNewACPSession(ctx)
}

func isACPDeadPipeError(err error) bool {
	if err == nil {
		return false
	}
	low := strings.ToLower(err.Error())
	return strings.Contains(low, "acp stdin closed") ||
		strings.Contains(low, "acp process exited") ||
		strings.Contains(low, "broken pipe") ||
		strings.Contains(low, "file already closed")
}

// ensureLiveClient guarantees that b.client points to a live ACP subprocess.
// If the previous pooled client was stopped (e.g. idle reap, config change, or
// backend restart), it transparently acquires a fresh process and re-attaches
// the existing session so callers never fail with "acp stdin closed".
func (b *acpBridge) ensureLiveClient(ctx context.Context) (*acpClient, string, error) {
	b.mu.Lock()
	cur := b.client
	sid := b.acpSessionID
	canResume := b.canResume
	sfile := b.sessionFile
	b.mu.Unlock()
	if cur != nil && cur.IsAlive() {
		return cur, sid, nil
	}
	if b.session == nil {
		return nil, sid, errors.New("acp session unavailable")
	}
	client, err := b.session.acquireACPClient(ctx, b.backend)
	if err != nil {
		return nil, sid, err
	}
	b.mu.Lock()
	b.client = client
	b.supportsImages = client.initCaps.SupportsImages
	b.canResume = client.initCaps.CanResume
	b.canLoad = client.initCaps.CanLoad
	b.canFork = client.initCaps.CanFork
	b.canClose = client.initCaps.CanClose
	canResume = b.canResume
	b.mu.Unlock()

	if sid == "" {
		return client, "", nil
	}
	cwd := b.session.cwd
	if sfile != "" {
		if hdr := readACPSessionHeaderInfo(sfile); hdr.CWD != "" {
			cwd = hdr.CWD
		}
	}
	if canResume {
		client.RegisterSessionListener(sid, b.onNotify)
		client.RegisterSessionRequestListener(sid, b.onRequest)
		if raw, err := client.Call(ctx, "session/resume", map[string]any{
			"sessionId":  sid,
			"cwd":        cwd,
			"mcpServers": []any{},
		}); err == nil {
			b.applySessionMetadata(raw)
			b.mu.Lock()
			sid = b.acpSessionID
			b.mu.Unlock()
			return client, sid, nil
		}
		client.UnregisterSessionListener(sid)
		client.UnregisterSessionRequestListener(sid)
	}
	raw, err := client.Call(ctx, "session/new", map[string]any{
		"cwd":        cwd,
		"mcpServers": []any{},
	})
	if err != nil {
		return client, "", fmt.Errorf("acp reconnect session/new: %w", err)
	}
	b.mu.Lock()
	b.acpSessionID = ""
	b.mu.Unlock()
	b.applySessionMetadata(raw)
	b.mu.Lock()
	sid = b.acpSessionID
	b.mu.Unlock()
	return client, sid, nil
}

func (b *acpBridge) openOrResumeSession(ctx context.Context, path string) error {
	client, _, err := b.ensureLiveClient(ctx)
	if err != nil {
		return err
	}
	b.session.hydrateACPSession(path)
	hdr := readACPSessionHeaderInfo(path)
	savedID := hdr.ACPSessionID
	savedModel := hdr.Model
	savedThinking := hdr.ThinkingLevel
	sessionCwd := firstNonEmpty(hdr.CWD, b.session.cwd)
	restoredStats := scanACPSessionStats(path)

	b.mu.Lock()
	b.sessionFile = path
	b.headerWritten = true
	b.stats = restoredStats
	if b.stats.contextWindow == 0 && hdr.ContextWindow > 0 {
		b.stats.contextWindow = hdr.ContextWindow
	}
	b.mu.Unlock()

	if savedID != "" && b.canResume {
		client.RegisterSessionListener(savedID, b.onNotify)
		client.RegisterSessionRequestListener(savedID, b.onRequest)
		raw, err := client.Call(ctx, "session/resume", map[string]any{
			"sessionId":  savedID,
			"cwd":        sessionCwd,
			"mcpServers": []any{},
		})
		if err == nil {
			b.mu.Lock()
			b.acpSessionID = savedID
			b.mu.Unlock()
			b.applySessionMetadata(raw)
			if savedModel != "" && b.currentModel.ID == "" {
				b.mu.Lock()
				cw := defaultACPContextWindow(b.backend, savedModel)
				if b.stats.contextWindow > 0 {
					cw = b.stats.contextWindow
				}
				b.currentModel = acpModel{Provider: b.backend, ID: savedModel, Name: savedModel, ContextWindow: cw}
				b.mu.Unlock()
			}
			if savedThinking != "" && b.thinkingLevel == "" {
				b.mu.Lock()
				b.thinkingLevel = savedThinking
				b.mu.Unlock()
			}
			return nil
		}
		client.UnregisterSessionListener(savedID)
		client.UnregisterSessionRequestListener(savedID)
		logf("%s session/resume(%s) fallback to new: %v", b.backend, savedID, err)
	}
	// Backend could not resume the old remote id; open a fresh ACP session
	// while keeping the local JSONL transcript file intact.
	raw, err := client.Call(ctx, "session/new", map[string]any{
		"cwd":        sessionCwd,
		"mcpServers": []any{},
	})
	if err != nil {
		return fmt.Errorf("acp session/new: %w", err)
	}
	b.applySessionMetadata(raw)
	return nil
}

func (b *acpBridge) createNewACPSession(ctx context.Context) error {
	client, _, err := b.ensureLiveClient(ctx)
	if err != nil {
		return fmt.Errorf("acp acquire client: %w", err)
	}
	raw, err := client.Call(ctx, "session/new", map[string]any{
		"cwd":        b.session.cwd,
		"mcpServers": []any{},
	})
	if isACPDeadPipeError(err) && b.session != nil {
		b.session.resetACPClient(b.backend)
		if fresh, _, err2 := b.ensureLiveClient(ctx); err2 == nil {
			raw, err = fresh.Call(ctx, "session/new", map[string]any{
				"cwd":        b.session.cwd,
				"mcpServers": []any{},
			})
		}
	}
	if err != nil {
		return fmt.Errorf("acp session/new: %w", err)
	}
	b.mu.Lock()
	b.acpSessionID = ""
	b.headerWritten = false
	b.mu.Unlock()
	b.applySessionMetadata(raw)

	b.mu.Lock()
	sid := b.acpSessionID
	if sid == "" {
		sid = fmt.Sprintf("%s-%d", b.backend, time.Now().UnixNano())
		b.acpSessionID = sid
	}
	b.sessionFile = acpSessionFilePath(b.session.sessionsDir, b.backend, sid)
	b.mu.Unlock()
	return nil
}

func (b *acpBridge) applySessionMetadata(raw json.RawMessage) {
	var resp struct {
		SessionID string `json:"sessionId"`
		Models    *struct {
			CurrentModelID  string `json:"currentModelId"`
			AvailableModels []struct {
				ModelID     string `json:"modelId"`
				Name        string `json:"name"`
				Description string `json:"description"`
			} `json:"availableModels"`
		} `json:"models"`
		Modes *struct {
			CurrentModeID  string        `json:"currentModeId"`
			AvailableModes []acpModeInfo `json:"availableModes"`
		} `json:"modes"`
		ConfigOptions []acpConfigOption `json:"configOptions"`
	}
	if json.Unmarshal(raw, &resp) != nil {
		return
	}
	b.mu.Lock()
	if resp.SessionID != "" {
		oldSID := b.acpSessionID
		b.acpSessionID = resp.SessionID
		if b.client != nil {
			if oldSID != "" && oldSID != resp.SessionID {
				b.client.UnregisterSessionListener(oldSID)
				b.client.UnregisterSessionRequestListener(oldSID)
			}
			b.client.RegisterSessionListener(resp.SessionID, b.onNotify)
			b.client.RegisterSessionRequestListener(resp.SessionID, b.onRequest)
		}
	}
	if resp.Modes != nil && len(resp.Modes.AvailableModes) > 0 {
		b.modes = append([]acpModeInfo(nil), resp.Modes.AvailableModes...)
		if resp.Modes.CurrentModeID != "" {
			b.currentMode = resp.Modes.CurrentModeID
		} else if b.currentMode == "" {
			b.currentMode = b.modes[0].ID
		}
	}
	if resp.Models != nil && len(resp.Models.AvailableModels) > 0 {
		models := make([]acpModel, 0, len(resp.Models.AvailableModels))
		for _, m := range resp.Models.AvailableModels {
			name := m.Name
			if name == "" {
				name = m.ModelID
			}
			cw := b.stats.contextWindow
			if cw == 0 {
				cw = defaultACPContextWindow(b.backend, m.ModelID)
			}
			models = append(models, acpModel{
				Provider:      b.backend,
				ID:            m.ModelID,
				Name:          name,
				Reasoning:     true,
				Images:        b.supportsImages,
				ContextWindow: cw,
			})
		}
		b.models = models
		b.modelConfigID = ""
		curID := resp.Models.CurrentModelID
		if curID == "" && len(models) > 0 {
			curID = models[0].ID
		}
		for _, m := range models {
			if m.ID == curID {
				b.currentModel = m
				break
			}
		}
	}
	if len(resp.ConfigOptions) > 0 {
		b.applyConfigOptionsLocked(resp.ConfigOptions)
	}
	if b.currentModel.ContextWindow == 0 && b.currentModel.ID != "" {
		cw := b.stats.contextWindow
		if cw == 0 {
			cw = defaultACPContextWindow(b.backend, b.currentModel.ID)
		}
		b.currentModel.ContextWindow = cw
	}
	if b.stats.contextWindow == 0 && b.currentModel.ContextWindow > 0 {
		b.stats.contextWindow = b.currentModel.ContextWindow
	}
	snapModels := append([]acpModel(nil), b.models...)
	snapCurModel := b.currentModel
	snapModelCfg := b.modelConfigID
	snapThinkCfg := b.thinkingConfigID
	snapThinkLvls := append([]string(nil), b.thinkingLevels...)
	snapThink := b.thinkingLevel
	snapModes := append([]acpModeInfo(nil), b.modes...)
	snapCurMode := b.currentMode
	snapCtxWin := b.stats.contextWindow
	b.mu.Unlock()

	if b.session != nil {
		b.session.updateACPMeta(b.backend, func(c *acpBackendCache) {
			if len(snapModels) > 0 {
				c.Models = snapModels
			}
			if snapCurModel.ID != "" {
				c.CurrentModel = snapCurModel
			}
			if snapModelCfg != "" {
				c.ModelConfigID = snapModelCfg
			}
			if snapThinkCfg != "" {
				c.ThinkingConfigID = snapThinkCfg
			}
			if len(snapThinkLvls) > 0 {
				c.ThinkingLevels = snapThinkLvls
			}
			if snapThink != "" {
				c.ThinkingLevel = snapThink
			}
			if len(snapModes) > 0 {
				c.Modes = snapModes
			}
			if snapCurMode != "" {
				c.CurrentMode = snapCurMode
			}
			if snapCtxWin > 0 {
				c.ContextWindow = snapCtxWin
			}
		})
	}
	if snapCurMode != "" {
		b.emitModeStatus(snapCurMode)
	}
}

func (b *acpBridge) emitModeStatus(modeID string) {
	statusText := ""
	switch strings.ToLower(strings.TrimSpace(modeID)) {
	case "plan":
		statusText = "📋 Plan 模式"
	case "accept-edits", "auto-edit", "auto_edit":
		statusText = "⚡ 自动编辑"
	case "bypass-permissions", "yolo", "dontask":
		statusText = "⚡ 自动批准"
	}
	b.emit(frame{
		"type":       "extension_ui_request",
		"method":     "setStatus",
		"statusKey":  "mode",
		"statusText": statusText,
	})
}

func (b *acpBridge) emitPlanProgress(title string, steps []acpPlanStep) {
	if len(steps) == 0 {
		return
	}
	hasOpen := false
	for _, st := range steps {
		switch strings.ToLower(strings.TrimSpace(st.Status)) {
		case "pending", "in_progress", "in-progress", "running", "active":
			hasOpen = true
		}
	}
	b.mu.Lock()
	b.planDone = !hasOpen
	b.mu.Unlock()
	if jsonLine := buildPlanWidgetJSON(title, steps); jsonLine != "" {
		b.emit(frame{
			"type":            "extension_ui_request",
			"method":          "setWidget",
			"widgetKey":       "plan",
			"widgetPlacement": "aboveEditor",
			"widgetLines":     []string{jsonLine},
		})
	}
	if st := buildPlanStatusText(steps); st != "" {
		b.emit(frame{
			"type":       "extension_ui_request",
			"method":     "setStatus",
			"statusKey":  "plan",
			"statusText": st,
		})
	}
}

type acpConfigOption struct {
	ID           string          `json:"id"`
	Name         string          `json:"name"`
	Category     string          `json:"category"`
	Type         string          `json:"type"`
	CurrentValue string          `json:"currentValue"`
	Options      json.RawMessage `json:"options"`
}

type acpSelectItem struct {
	Value string `json:"value"`
	Name  string `json:"name"`
	Group string `json:"group"`
}

func flattenConfigOptions(raw json.RawMessage) []acpSelectItem {
	var items []struct {
		Value   string          `json:"value"`
		Name    string          `json:"name"`
		Group   string          `json:"group"`
		Options json.RawMessage `json:"options"`
	}
	if json.Unmarshal(raw, &items) != nil {
		return nil
	}
	var out []acpSelectItem
	for _, it := range items {
		if len(it.Options) > 0 {
			var nested []struct {
				Value string `json:"value"`
				Name  string `json:"name"`
			}
			if json.Unmarshal(it.Options, &nested) == nil {
				grp := it.Group
				if grp == "" {
					grp = it.Name
				}
				for _, n := range nested {
					out = append(out, acpSelectItem{Value: n.Value, Name: n.Name, Group: grp})
				}
			}
		} else if it.Value != "" {
			out = append(out, acpSelectItem{Value: it.Value, Name: it.Name, Group: it.Group})
		}
	}
	return out
}

func (b *acpBridge) applyConfigOptionsLocked(opts []acpConfigOption) {
	var hasThought bool
	for _, o := range opts {
		cat := strings.ToLower(o.Category)
		id := strings.ToLower(o.ID)
		if cat == "thought_level" || id == "reasoning_effort" || id == "thought_level" {
			hasThought = true
			b.thinkingConfigID = o.ID
			b.thinkingLevel = o.CurrentValue
			flat := flattenConfigOptions(o.Options)
			levels := make([]string, 0, len(flat))
			for _, it := range flat {
				if it.Value != "" {
					levels = append(levels, it.Value)
				}
			}
			b.thinkingLevels = levels
		}
	}
	for _, o := range opts {
		cat := strings.ToLower(o.Category)
		id := strings.ToLower(o.ID)
		if cat == "model" || id == "model" {
			b.modelConfigID = o.ID
			flat := flattenConfigOptions(o.Options)
			models := make([]acpModel, 0, len(flat))
			for _, it := range flat {
				provider := it.Group
				if provider == "" {
					provider = b.backend
				}
				name := it.Name
				if name == "" {
					name = it.Value
				}
				cw := b.stats.contextWindow
				if cw == 0 {
					cw = defaultACPContextWindow(b.backend, it.Value)
				}
				models = append(models, acpModel{
					Provider:      provider,
					ID:            it.Value,
					Name:          name,
					Reasoning:     hasThought,
					Images:        b.supportsImages,
					ContextWindow: cw,
				})
			}
			if len(models) > 0 {
				b.models = models
			}
			cur := o.CurrentValue
			matched := false
			for _, m := range b.models {
				if m.ID == cur {
					b.currentModel = m
					matched = true
					break
				}
			}
			if !matched && cur != "" {
				cw := b.stats.contextWindow
				if cw == 0 {
					cw = defaultACPContextWindow(b.backend, cur)
				}
				b.currentModel = acpModel{Provider: b.backend, ID: cur, Name: cur, Reasoning: hasThought, Images: b.supportsImages, ContextWindow: cw}
			}
		}
	}
}

func (b *acpBridge) emit(v any) {
	if b == nil || b.session == nil || b.agent == nil {
		return
	}
	payload, err := json.Marshal(v)
	if err != nil {
		return
	}
	b.agent.trackFrame(b.session, payload)
	if b.session.isActive(b.agent) {
		kind := frameTypeHead(payload)
		tagged := b.session.fitHistory(b.session.tagResponse(b.agent, payload), b.session.agentPath(b.agent))
		if b.session.currentOut() == nil {
			b.agent.rememberEnd(kind, tagged)
		} else if err := b.session.sendRaw(tagged); err != nil {
			b.agent.rememberEnd(kind, tagged)
			b.session.dropOutput(err)
		}
	}
}

func (b *acpBridge) closeCurrentACPSession() {
	b.mu.Lock()
	sid := b.acpSessionID
	canClose := b.canClose
	client := b.client
	b.mu.Unlock()
	if client != nil && sid != "" {
		client.UnregisterSessionListener(sid)
		client.UnregisterSessionRequestListener(sid)
	}
	if !canClose || sid == "" || client == nil || client.stopping.Load() {
		return
	}
	ctx, cancel := context.WithTimeout(context.Background(), 1500*time.Millisecond)
	defer cancel()
	_, _ = client.Call(ctx, "session/close", map[string]any{"sessionId": sid})
}

func (b *acpBridge) stop() {
	b.mu.Lock()
	cancel := b.cancelPrompt
	b.cancelPrompt = nil
	b.steerQueue = nil
	b.followUpQueue = nil
	b.mu.Unlock()
	if cancel != nil {
		cancel()
	}
	b.closeCurrentACPSession()
	// Keep the shared per-backend warm acpClient alive in the pool so switching
	// sessions or backends never spawns redundant child processes. Do not wipe
	// the client's default handlers if another session is actively using it.
}

func (b *acpBridge) isStopping() bool {
	return b.client != nil && b.client.stopping.Load()
}

func (b *acpBridge) pid() int {
	if b.client == nil {
		return 0
	}
	return b.client.PID()
}

// write handles one inbound PiG RPC frame from the Android app and translates it to ACP.
func (b *acpBridge) write(line []byte) error {
	var req struct {
		Type              string           `json:"type"`
		ID                any              `json:"id"`
		Message           string           `json:"message"`
		Provider          string           `json:"provider"`
		ModelID           string           `json:"modelId"`
		Level             string           `json:"level"`
		ModeID            string           `json:"modeId"`
		Mode              string           `json:"mode"`
		Name              string           `json:"name"`
		Kind              string           `json:"kind"`
		StreamingBehavior string           `json:"streamingBehavior"`
		Value             any              `json:"value"`
		Confirmed         *bool            `json:"confirmed"`
		Cancelled         bool             `json:"cancelled"`
		Images            []acpPromptImage `json:"images"`
	}
	if err := json.Unmarshal(line, &req); err != nil {
		return err
	}

	switch req.Type {
	case "get_state":
		b.handleGetState(req.ID)
	case "get_messages":
		b.handleGetMessages(req.ID)
	case "get_available_models":
		b.handleGetModels(req.ID)
	case "get_available_thinking_levels":
		b.mu.Lock()
		levels := append([]string(nil), b.thinkingLevels...)
		b.mu.Unlock()
		b.emit(frame{
			"type": "response", "id": req.ID, "command": "get_available_thinking_levels",
			"success": true, "data": frame{"levels": levels},
		})
	case "get_commands":
		b.mu.Lock()
		cmds := b.commands
		if cmds == nil {
			cmds = []map[string]any{}
		}
		b.mu.Unlock()
		b.emit(frame{
			"type": "response", "id": req.ID, "command": "get_commands",
			"success": true, "data": frame{"commands": cmds},
		})
	case "get_session_stats":
		b.handleGetSessionStats(req.ID)
	case "set_model":
		go b.handleSetModel(req.ID, req.Provider, req.ModelID)
	case "set_thinking_level":
		go b.handleSetThinkingLevel(req.ID, req.Level)
	case "set_mode":
		modeID := firstNonEmpty(req.ModeID, req.Mode)
		go b.handleSetMode(req.ID, modeID)
	case "set_session_name":
		b.handleSetSessionName(req.ID, req.Name)
	case "clear_queue":
		b.handleClearQueue(req.ID, req.Kind)
	case "compact":
		go b.handleCompact(req.ID)
	case "prompt", "steer", "follow_up":
		go b.handlePrompt(req.ID, req.Type, req.StreamingBehavior, req.Message, req.Images)
	case "abort":
		go b.handleAbort(req.ID)
	case "new_session":
		go b.handleNewSession(req.ID)
	case "extension_ui_response":
		b.handleUIResponse(req.ID, req.Value, req.Confirmed, req.Cancelled)
	default:
		if strings.HasPrefix(req.Type, "ui_view_") {
			code := "unsupported"
			if req.Type == "ui_view_detach" {
				b.emit(frame{
					"type": "response", "id": req.ID, "command": req.Type,
					"success": true, "data": frame{},
				})
				return nil
			}
			b.emit(frame{
				"type": "response", "id": req.ID, "command": req.Type,
				"success": false, "code": code, "error": "unsupported on ACP backend",
			})
			return nil
		}
		if req.ID != nil {
			b.emit(frame{
				"type": "response", "id": req.ID, "command": req.Type,
				"success": true, "data": frame{},
			})
		}
	}
	return nil
}

func (b *acpBridge) handleGetState(id any) {
	b.mu.Lock()
	file := b.sessionFile
	sid := b.acpSessionID
	cur := b.currentModel
	thinking := b.thinkingLevel
	busy := b.turnActive
	backend := b.backend
	curMode := b.currentMode
	modes := append([]acpModeInfo(nil), b.modes...)
	pendingCount := len(b.steerQueue) + len(b.followUpQueue)
	canFork := b.canFork
	b.mu.Unlock()

	data := frame{
		"sessionFile":           file,
		"sessionId":             sid,
		"backend":               backend,
		"thinkingLevel":         thinking,
		"mode":                  curMode,
		"availableModes":        modes,
		"canFork":               canFork,
		"isStreaming":           busy,
		"pendingMessageCount":   pendingCount,
		"autoCompactionEnabled": false,
		"autoRetryEnabled":      false,
	}
	if cur.ID != "" {
		cw := cur.ContextWindow
		if cw == 0 {
			b.mu.Lock()
			cw = b.stats.contextWindow
			b.mu.Unlock()
		}
		if cw == 0 {
			cw = defaultACPContextWindow(backend, cur.ID)
		}
		data["model"] = frame{
			"provider":      cur.Provider,
			"id":            cur.ID,
			"name":          cur.Name,
			"reasoning":     cur.Reasoning,
			"contextWindow": cw,
		}
	}
	b.emit(frame{
		"type": "response", "id": id, "command": "get_state",
		"success": true, "data": data,
	})
}

func (b *acpBridge) handleGetSessionStats(id any) {
	b.mu.Lock()
	st := b.stats
	fallbackWin := b.currentModel.ContextWindow
	if fallbackWin == 0 {
		fallbackWin = defaultACPContextWindow(b.backend, b.currentModel.ID)
	}
	b.mu.Unlock()

	b.emit(frame{
		"type": "response", "id": id, "command": "get_session_stats",
		"success": true, "data": buildACPStatsFrame(st, fallbackWin),
	})
}

func (b *acpBridge) handleCompact(id any) {
	b.mu.Lock()
	supportsCompact := b.backend == backendAGY
	for _, c := range b.commands {
		if strings.EqualFold(fmt.Sprint(c["name"]), "compact") {
			supportsCompact = true
			break
		}
	}
	b.mu.Unlock()

	if !supportsCompact {
		b.emit(frame{
			"type": "response", "id": id, "command": "compact",
			"success": false, "error": "当前后端不支持 /compact",
		})
		return
	}
	b.emit(frame{"type": "compaction_start"})
	b.handlePrompt(id, "compact", "", "/compact", nil)
	b.emit(frame{"type": "compaction_end", "aborted": false})
}

func (b *acpBridge) handleSetMode(id any, modeID string) {
	modeID = strings.TrimSpace(modeID)
	if modeID == "" {
		b.emit(frame{
			"type": "response", "id": id, "command": "set_mode",
			"success": false, "error": "missing modeId",
		})
		return
	}
	b.mu.Lock()
	sid := b.acpSessionID
	b.mu.Unlock()

	if sid != "" {
		ctx, cancel := context.WithTimeout(context.Background(), 15*time.Second)
		defer cancel()
		client, liveSID, err := b.ensureLiveClient(ctx)
		if err == nil && liveSID != "" {
			_, err = client.Call(ctx, "session/set_mode", map[string]any{
				"sessionId": liveSID,
				"modeId":    modeID,
			})
		}
		if err != nil {
			b.emit(frame{
				"type": "response", "id": id, "command": "set_mode",
				"success": false, "error": err.Error(),
			})
			return
		}
	}
	b.mu.Lock()
	b.currentMode = modeID
	b.mu.Unlock()
	if b.session != nil {
		b.session.updateACPMeta(b.backend, func(c *acpBackendCache) {
			c.CurrentMode = modeID
		})
	}
	b.emit(frame{
		"type": "response", "id": id, "command": "set_mode",
		"success": true, "data": frame{"mode": modeID},
	})
	b.emit(frame{"type": "mode_changed", "mode": modeID})
	b.emitModeStatus(modeID)
}

func (b *acpBridge) handleSetSessionName(id any, name string) {
	name = truncateRunes(strings.TrimSpace(name), 80)
	b.mu.Lock()
	path := b.sessionFile
	b.mu.Unlock()
	if path != "" {
		b.fileMu.Lock()
		b.mu.Lock()
		_ = b.ensureHeaderLocked()
		b.mu.Unlock()
		b.fileMu.Unlock()
		if err := appendSessionInfo(path, name, b.session.sessionsDir); err != nil {
			b.emit(frame{
				"type": "response", "id": id, "command": "set_session_name",
				"success": false, "error": err.Error(),
			})
			return
		}
	}
	b.emit(frame{
		"type": "response", "id": id, "command": "set_session_name",
		"success": true, "data": frame{"name": name},
	})
	b.emit(frame{"type": "session_info_changed", "name": name})
}

func (b *acpBridge) emitQueueUpdateLocked() {
	steer := make([]string, 0, len(b.steerQueue))
	for _, q := range b.steerQueue {
		steer = append(steer, q.text)
	}
	follow := make([]string, 0, len(b.followUpQueue))
	for _, q := range b.followUpQueue {
		follow = append(follow, q.text)
	}
	b.mu.Unlock()
	b.emit(frame{
		"type":     "queue_update",
		"steering": steer,
		"followUp": follow,
	})
	b.mu.Lock()
}

func (b *acpBridge) handleClearQueue(id any, kind string) {
	b.mu.Lock()
	switch strings.ToLower(strings.TrimSpace(kind)) {
	case "steer", "steering":
		b.steerQueue = nil
	case "followup", "follow_up":
		b.followUpQueue = nil
	default:
		b.steerQueue = nil
		b.followUpQueue = nil
	}
	b.emitQueueUpdateLocked()
	b.mu.Unlock()
	b.emit(frame{
		"type": "response", "id": id, "command": "clear_queue",
		"success": true, "data": frame{},
	})
}

func (b *acpBridge) handleGetMessages(id any) {
	b.mu.Lock()
	file := b.sessionFile
	b.mu.Unlock()
	if file != "" && !sessionHasMessages(file) {
		b.session.hydrateACPSession(file)
	}
	msgs := []json.RawMessage{}
	if file != "" {
		if loaded, err := scanMessages(file, 0); err == nil && len(loaded) > 0 {
			msgs = loaded
		}
	}
	b.emit(frame{
		"type": "response", "id": id, "command": "get_messages",
		"success": true, "data": frame{"messages": msgs},
	})
}

func (b *acpBridge) handleGetModels(id any) {
	b.mu.Lock()
	models := make([]frame, 0, len(b.models))
	for _, m := range b.models {
		inputs := []string{"text"}
		if m.Images {
			inputs = append(inputs, "image")
		}
		cw := m.ContextWindow
		if cw == 0 {
			cw = b.stats.contextWindow
		}
		if cw == 0 {
			cw = defaultACPContextWindow(b.backend, m.ID)
		}
		models = append(models, frame{
			"provider":      m.Provider,
			"id":            m.ID,
			"name":          m.Name,
			"reasoning":     m.Reasoning,
			"input":         inputs,
			"contextWindow": cw,
		})
	}
	b.mu.Unlock()
	b.emit(frame{
		"type": "response", "id": id, "command": "get_available_models",
		"success": true, "data": frame{"models": models},
	})
}

func (b *acpBridge) handleSetModel(id any, provider, modelID string) {
	b.mu.Lock()
	sid := b.acpSessionID
	cfgID := b.modelConfigID
	hasKnownModels := len(b.models) > 0
	knownModel := false
	for _, m := range b.models {
		if m.ID == modelID {
			knownModel = true
			break
		}
	}
	b.mu.Unlock()

	// Reject foreign backend models (e.g. a PiG default model sent to AGY/DSH)
	// before they can corrupt b.currentModel or acp_meta_cache.json.
	if hasKnownModels && !knownModel {
		b.emit(frame{
			"type": "response", "id": id, "command": "set_model",
			"success": false, "error": "model not available on " + b.backend + ": " + modelID,
		})
		return
	}

	if sid != "" {
		ctx, cancel := context.WithTimeout(context.Background(), 15*time.Second)
		defer cancel()
		callSetModel := func(c *acpClient, targetSID string) (json.RawMessage, error) {
			if cfgID != "" {
				return c.Call(ctx, "session/set_config_option", map[string]any{
					"sessionId": targetSID,
					"configId":  cfgID,
					"value":     modelID,
				})
			}
			return c.Call(ctx, "session/set_model", map[string]any{
				"sessionId": targetSID,
				"modelId":   modelID,
			})
		}
		client, liveSID, err := b.ensureLiveClient(ctx)
		var raw json.RawMessage
		if err == nil && liveSID != "" {
			raw, err = callSetModel(client, liveSID)
			if isACPDeadPipeError(err) && b.session != nil {
				b.session.resetACPClient(b.backend)
				if fresh, freshSID, err2 := b.ensureLiveClient(ctx); err2 == nil && freshSID != "" {
					raw, err = callSetModel(fresh, freshSID)
				}
			}
		}
		if err != nil {
			b.emit(frame{
				"type": "response", "id": id, "command": "set_model",
				"success": false, "error": err.Error(),
			})
			return
		}
		b.applySessionMetadata(raw)
	}
	b.mu.Lock()
	matched := false
	for _, m := range b.models {
		if m.ID == modelID {
			b.currentModel = m
			matched = true
			break
		}
	}
	if !matched {
		prov := provider
		if prov == "" {
			prov = b.backend
		}
		cw := defaultACPContextWindow(b.backend, modelID)
		b.currentModel = acpModel{Provider: prov, ID: modelID, Name: modelID, Images: b.supportsImages, ContextWindow: cw}
	}
	cur := b.currentModel
	b.mu.Unlock()
	if b.session != nil {
		b.session.updateACPMeta(b.backend, func(c *acpBackendCache) {
			c.CurrentModel = cur
		})
	}

	b.emit(frame{
		"type": "response", "id": id, "command": "set_model",
		"success": true,
		"data": frame{
			"provider":      cur.Provider,
			"id":            cur.ID,
			"name":          cur.Name,
			"contextWindow": cur.ContextWindow,
		},
	})
}

func (b *acpBridge) handleSetThinkingLevel(id any, level string) {
	b.mu.Lock()
	sid := b.acpSessionID
	cfgID := b.thinkingConfigID
	b.mu.Unlock()

	if cfgID != "" && sid != "" {
		ctx, cancel := context.WithTimeout(context.Background(), 15*time.Second)
		defer cancel()
		client, liveSID, err := b.ensureLiveClient(ctx)
		var raw json.RawMessage
		if err == nil && liveSID != "" {
			raw, err = client.Call(ctx, "session/set_config_option", map[string]any{
				"sessionId": liveSID,
				"configId":  cfgID,
				"value":     level,
			})
		}
		if err != nil {
			b.emit(frame{
				"type": "response", "id": id, "command": "set_thinking_level",
				"success": false, "error": err.Error(),
			})
			return
		}
		b.applySessionMetadata(raw)
	}
	b.mu.Lock()
	b.thinkingLevel = level
	b.mu.Unlock()
	if b.session != nil {
		b.session.updateACPMeta(b.backend, func(c *acpBackendCache) {
			c.ThinkingLevel = level
		})
	}
	b.emit(frame{
		"type": "response", "id": id, "command": "set_thinking_level",
		"success": true, "data": frame{"level": level},
	})
}

func (b *acpBridge) emitTrackedTasks() {
	b.mu.Lock()
	if b.taskTracker == nil {
		b.mu.Unlock()
		return
	}
	jsonLine := b.taskTracker.widgetJSON()
	statusLine := b.taskTracker.statusText()
	b.mu.Unlock()

	lines := []string{}
	if jsonLine != "" {
		lines = []string{jsonLine}
	}
	b.emit(frame{
		"type":            "extension_ui_request",
		"method":          "setWidget",
		"widgetKey":       "tasks",
		"widgetPlacement": "aboveEditor",
		"widgetLines":     lines,
	})
	b.emit(frame{
		"type":       "extension_ui_request",
		"method":     "setStatus",
		"statusKey":  "tasks",
		"statusText": statusLine,
	})
}

func (b *acpBridge) handleNewSession(id any) {
	// Close the previous remote session and enter lazy draft state: do NOT
	// call remote `session/new` until the user actually sends a prompt.
	b.closeCurrentACPSession()
	b.mu.Lock()
	ctxWin := b.stats.contextWindow
	if ctxWin == 0 {
		ctxWin = b.currentModel.ContextWindow
	}
	b.acpSessionID = ""
	b.sessionFile = ""
	b.headerWritten = false
	b.stats = acpSessionStats{contextWindow: ctxWin}
	b.steerQueue = nil
	b.followUpQueue = nil
	for cid, tm := range b.activeToolTimer {
		if tm != nil {
			tm.Stop()
		}
		delete(b.activeToolTimer, cid)
	}
	if b.taskTracker != nil {
		b.taskTracker.reset()
	}
	b.mu.Unlock()
	b.session.agentMu.Lock()
	if b.agent.path != "" && b.session.agents[b.agent.path] == b.agent {
		delete(b.session.agents, b.agent.path)
	}
	b.agent.path = ""
	b.session.agents[agentDraftKey(b.backend)] = b.agent
	if b.session.active == b.agent {
		b.session.activePath = ""
	}
	b.session.agentMu.Unlock()
	b.emit(frame{
		"type":            "extension_ui_request",
		"method":          "setWidget",
		"widgetKey":       "plan",
		"widgetPlacement": "aboveEditor",
		"widgetLines":     []string{},
	})
	b.emit(frame{
		"type":       "extension_ui_request",
		"method":     "setStatus",
		"statusKey":  "plan",
		"statusText": "",
	})
	b.emit(frame{
		"type":            "extension_ui_request",
		"method":          "setWidget",
		"widgetKey":       "tasks",
		"widgetPlacement": "aboveEditor",
		"widgetLines":     []string{},
	})
	b.emit(frame{
		"type":       "extension_ui_request",
		"method":     "setStatus",
		"statusKey":  "tasks",
		"statusText": "",
	})
	b.emit(frame{
		"type": "response", "id": id, "command": "new_session",
		"success": true, "data": frame{"backend": b.backend},
	})
}

func (b *acpBridge) handlePrompt(id any, cmdName, streamingBehavior, text string, images []acpPromptImage) {
	b.mu.Lock()
	if b.turnActive {
		qKind := "followUp"
		if cmdName == "steer" || strings.EqualFold(streamingBehavior, "steer") {
			qKind = "steer"
		}
		item := acpQueuedPrompt{kind: qKind, text: text, images: images}
		var sid string
		var cancel context.CancelFunc
		var seq int
		if qKind == "steer" {
			b.steerQueue = append(b.steerQueue, item)
			b.steerInterrupt = true
			sid = b.acpSessionID
			cancel = b.cancelPrompt
			seq = b.turnSeq
		} else {
			b.followUpQueue = append(b.followUpQueue, item)
		}
		b.emitQueueUpdateLocked()
		b.mu.Unlock()

		b.emit(frame{"type": "response", "id": id, "command": cmdName, "success": true, "data": frame{}})
		if qKind == "steer" {
			// Notify the ACP backend to cancel the active turn and let it
			// return its own prompt response (`stopReason: cancelled`) before
			// sending the steered prompt; cancelling our Go ctx immediately
			// raced ahead of AGY's teardown and triggered `-32603: the running
			// prompt is being cancelled`.
			if sid != "" {
				_ = b.client.Notify("session/cancel", map[string]any{"sessionId": sid})
			}
			if cancel != nil {
				go func(targetSeq int, cancelFn context.CancelFunc) {
					time.Sleep(8 * time.Second)
					b.mu.Lock()
					stillSame := b.turnActive && b.turnSeq == targetSeq
					b.mu.Unlock()
					if stillSame {
						cancelFn()
					}
				}(seq, cancel)
			}
		}
		return
	}
	b.turnActive = true
	b.steerInterrupt = false
	b.mu.Unlock()

	b.emit(frame{"type": "response", "id": id, "command": cmdName, "success": true, "data": frame{}})
	b.emit(frame{"type": "agent_start"})

	curText := text
	curImages := images
	abortedFinal := false

	for {
		aborted, continueQueue := b.runOnePromptTurn(curText, curImages)
		if !continueQueue {
			abortedFinal = aborted
			break
		}
		b.mu.Lock()
		var next acpQueuedPrompt
		hasNext := false
		if len(b.steerQueue) > 0 {
			next = b.steerQueue[0]
			b.steerQueue = b.steerQueue[1:]
			hasNext = true
		} else if len(b.followUpQueue) > 0 {
			next = b.followUpQueue[0]
			b.followUpQueue = b.followUpQueue[1:]
			hasNext = true
		}
		if hasNext {
			b.steerInterrupt = false
			b.emitQueueUpdateLocked()
		}
		b.mu.Unlock()
		if !hasNext {
			abortedFinal = aborted
			break
		}
		curText = next.text
		curImages = next.images
	}

	b.mu.Lock()
	b.turnActive = false
	b.steerInterrupt = false
	b.mu.Unlock()

	b.emit(frame{"type": "agent_end"})
	b.emit(frame{"type": "agent_settled", "aborted": abortedFinal})
}

func (b *acpBridge) runOnePromptTurn(text string, images []acpPromptImage) (aborted bool, drainQueue bool) {
	b.mu.Lock()
	b.turnSeq++
	b.turnStartAt = time.Now()
	b.stepStartAt = b.turnStartAt
	b.firstTokAt = time.Time{}
	b.lastTokAt = time.Time{}
	b.burstStartAt = time.Time{}
	b.burstTokens = 0
	b.burstChunks = 0
	b.activeGenDur = 0
	b.toolBusySince = time.Time{}
	b.turnToolDur = 0
	b.lastSpeedEmitAt = time.Time{}
	b.turnEstOutTokens = 0
	b.turnUsageApplied = false
	b.turnInputTokens = 0
	b.turnOutputTokens = 0
	b.turnCacheReadTokens = 0
	b.turnCacheWriteTokens = 0
	b.turnCost = 0
	b.assistantOpen = false
	b.assistantText.Reset()
	b.assistantThink.Reset()
	b.stats.userMessages++
	sid := b.acpSessionID
	wantModel := b.currentModel.ID
	wantModelCfg := b.modelConfigID
	wantMode := b.currentMode
	wantThinking := b.thinkingLevel
	wantThinkCfg := b.thinkingConfigID
	supportsImg := b.supportsImages
	ctx, cancel := context.WithCancel(context.Background())
	b.cancelPrompt = cancel
	clearOldPlan := b.planDone
	if clearOldPlan {
		b.planDone = false
	}
	b.mu.Unlock()

	// Clear the previous turn's final TPS readout immediately so StatusBar
	// never keeps showing a stale speed from an earlier turn; also clear a
	// completed plan pill/card when a brand-new turn begins.
	b.emit(frame{
		"type":       "extension_ui_request",
		"method":     "setStatus",
		"statusKey":  "model-speed",
		"statusText": "",
	})
	if clearOldPlan {
		b.emit(frame{
			"type":            "extension_ui_request",
			"method":          "setWidget",
			"widgetKey":       "plan",
			"widgetPlacement": "aboveEditor",
			"widgetLines":     []string{},
		})
		b.emit(frame{
			"type":       "extension_ui_request",
			"method":     "setStatus",
			"statusKey":  "plan",
			"statusText": "",
		})
	}

	// Ensure the underlying pooled ACP client is alive (e.g. after config
	// reload, idle reap, or backend restart) before sending a prompt.
	liveClient, liveSID, liveErr := b.ensureLiveClient(ctx)
	if liveErr != nil {
		cancel()
		b.finalizeAssistantIfOpen(liveErr, false)
		return false, false
	}
	sid = liveSID

	// Lazy materialization: only create the remote ACP session when the user
	// actually sends a prompt, then apply any draft model/mode/thinking choices.
	if sid == "" {
		if err := b.createNewACPSession(ctx); err != nil {
			cancel()
			b.finalizeAssistantIfOpen(err, false)
			return false, false
		}
		b.mu.Lock()
		sid = b.acpSessionID
		liveClient = b.client
		b.mu.Unlock()
		if wantModel != "" && wantModel != b.currentModel.ID {
			if wantModelCfg != "" {
				_, _ = liveClient.Call(ctx, "session/set_config_option", map[string]any{
					"sessionId": sid, "configId": wantModelCfg, "value": wantModel,
				})
			} else {
				_, _ = liveClient.Call(ctx, "session/set_model", map[string]any{
					"sessionId": sid, "modelId": wantModel,
				})
			}
		}
		if wantMode != "" && wantMode != b.currentMode {
			_, _ = liveClient.Call(ctx, "session/set_mode", map[string]any{
				"sessionId": sid, "modeId": wantMode,
			})
		}
		if wantThinking != "" && wantThinkCfg != "" && wantThinking != b.thinkingLevel {
			_, _ = liveClient.Call(ctx, "session/set_config_option", map[string]any{
				"sessionId": sid, "configId": wantThinkCfg, "value": wantThinking,
			})
		}
	}

	userBlocks := []any{}
	acpBlocks := []any{}
	if text != "" {
		userBlocks = append(userBlocks, frame{"type": "text", "text": text})
		acpBlocks = append(acpBlocks, frame{"type": "text", "text": text})
	}
	for _, img := range images {
		if img.Data == "" {
			continue
		}
		mime := img.MimeType
		if mime == "" {
			mime = "image/jpeg"
		}
		userBlocks = append(userBlocks, frame{"type": "image", "data": img.Data, "mimeType": mime})
		if supportsImg {
			acpBlocks = append(acpBlocks, frame{"type": "image", "data": img.Data, "mimeType": mime})
		}
	}
	if len(images) > 0 && !supportsImg {
		b.session.emitLog(b.backend, "info", b.backend+" does not advertise image prompt support; sending text only")
	}
	if len(acpBlocks) == 0 {
		acpBlocks = append(acpBlocks, frame{"type": "text", "text": " "})
	}

	b.appendUserMessage(userBlocks)
	b.session.mapAgentPath(b.agent, b.sessionFile)
	b.emit(frame{"type": "turn_start"})

	var rawResp json.RawMessage
	var err error
	retriedDeadPipe := false
	for attempt := 0; attempt < 10; attempt++ {
		rawResp, err = liveClient.Call(ctx, "session/prompt", map[string]any{
			"sessionId": sid,
			"prompt":    acpBlocks,
		})
		if err == nil || ctx.Err() != nil {
			break
		}
		if !retriedDeadPipe && isACPDeadPipeError(err) && b.session != nil {
			retriedDeadPipe = true
			b.session.resetACPClient(b.backend)
			fresh, freshSID, err2 := b.ensureLiveClient(ctx)
			if err2 == nil && fresh != nil {
				liveClient = fresh
				if freshSID != "" {
					sid = freshSID
				}
				continue
			}
		}
		if !isACPPromptCancelRaceError(err) {
			break
		}
		wait := time.Duration(250*(attempt+1)) * time.Millisecond
		if wait > time.Second {
			wait = time.Second
		}
		select {
		case <-time.After(wait):
		case <-ctx.Done():
		}
		if ctx.Err() != nil {
			break
		}
	}
	serverCancelled := false
	if len(rawResp) > 0 {
		var respMeta struct {
			StopReason string `json:"stopReason"`
		}
		if json.Unmarshal(rawResp, &respMeta) == nil {
			sr := strings.ToLower(strings.TrimSpace(respMeta.StopReason))
			if sr == "cancelled" || sr == "canceled" {
				serverCancelled = true
			}
		}
		b.mu.Lock()
		alreadyApplied := b.turnUsageApplied
		b.mu.Unlock()
		if !alreadyApplied {
			b.applyUsagePayload(rawResp)
		}
	}

	b.mu.Lock()
	b.cancelPrompt = nil
	wasCancelled := ctx.Err() != nil || serverCancelled
	wasSteer := b.steerInterrupt
	b.mu.Unlock()
	cancel()

	b.finalizeAssistantIfOpen(err, wasCancelled)

	// Only stop draining the queue if the user explicitly aborted (not a steer interrupt).
	if wasCancelled && !wasSteer {
		return true, false
	}
	return false, true
}

func (b *acpBridge) handleAbort(id any) {
	b.mu.Lock()
	sid := b.acpSessionID
	cancel := b.cancelPrompt
	b.steerInterrupt = false
	hadQueue := len(b.steerQueue) > 0 || len(b.followUpQueue) > 0
	b.steerQueue = nil
	b.followUpQueue = nil
	if hadQueue {
		b.emitQueueUpdateLocked()
	}
	b.mu.Unlock()
	if sid != "" {
		_ = b.client.Notify("session/cancel", map[string]any{"sessionId": sid})
	}
	if cancel != nil {
		cancel()
	}
	b.emit(frame{
		"type": "response", "id": id, "command": "abort",
		"success": true, "data": frame{},
	})
}

func (b *acpBridge) ensureAssistantOpenLocked() {
	if b.assistantOpen {
		return
	}
	b.assistantOpen = true
	b.stepStartAt = time.Now()
	b.assistantID = fmt.Sprintf("acp-%s-%d", b.backend, time.Now().UnixNano())
	msg := frame{
		"id":        b.assistantID,
		"role":      "assistant",
		"timestamp": time.Now().UTC().Format(time.RFC3339Nano),
		"content":   []any{},
	}
	// Release lock while emitting to avoid lock inversion with trackFrame.
	b.mu.Unlock()
	b.emit(frame{"type": "message_start", "message": msg})
	b.mu.Lock()
}

func (b *acpBridge) finalizeAssistantIfOpen(promptErr error, cancelled bool) {
	b.mu.Lock()
	open := b.assistantOpen
	text := b.assistantText.String()
	think := b.assistantThink.String()
	aid := b.assistantID
	startAt := b.stepStartAt
	if startAt.IsZero() {
		startAt = b.turnStartAt
	}
	firstTok := b.firstTokAt
	turnStart := b.turnStartAt
	activeDur := b.activeGenDur
	toolDur := b.turnToolDur
	if !b.toolBusySince.IsZero() {
		toolDur += time.Since(b.toolBusySince)
		b.toolBusySince = time.Time{}
	}
	estOut := b.turnEstOutTokens
	inTok := b.turnInputTokens
	outTok := b.turnOutputTokens
	cacheR := b.turnCacheReadTokens
	cacheW := b.turnCacheWriteTokens
	turnCost := b.turnCost
	ctxTok := b.stats.contextTokens
	b.assistantOpen = false
	b.assistantText.Reset()
	b.assistantThink.Reset()
	if open || text != "" || think != "" {
		b.stats.assistantMessages++
	}
	b.mu.Unlock()

	errMsg := ""
	if promptErr != nil && !cancelled {
		errMsg = promptErr.Error()
	}
	if !open && text == "" && think == "" && errMsg == "" {
		return
	}
	content := []any{}
	if think != "" {
		content = append(content, frame{"type": "thinking", "thinking": think})
	}
	if text != "" {
		content = append(content, frame{"type": "text", "text": text})
	}
	// If the ACP backend did not report outputTokens (e.g. DSH ACP), fall back
	// to the streaming token estimate so per-turn TPS & tok counters still work.
	reportedOut := outTok
	estimated := false
	if reportedOut <= 0 && estOut > 0 {
		reportedOut = int64(math.Round(estOut))
		if reportedOut < 1 {
			reportedOut = 1
		}
		estimated = true
	}
	// Compute real LLM generation duration:
	// - When backend reported total outputTokens (which includes visible text,
	//   thinking, AND tool-call JSON arguments across all steps), use exact
	//   LLM time = total turn wall time minus tool execution time (and TTFT),
	//   never just the short visible-text streaming burst!
	// - When using streaming text estimates only (no backend outputTokens),
	//   prefer active streaming duration.
	var durMs int64
	if !estimated && !turnStart.IsZero() {
		wallDur := time.Since(turnStart)
		llmDur := wallDur - toolDur
		if !firstTok.IsZero() && firstTok.After(turnStart) {
			ttft := firstTok.Sub(turnStart)
			if llmDur-ttft >= 250*time.Millisecond {
				llmDur -= ttft
			}
		}
		if llmDur < activeDur {
			llmDur = activeDur
		}
		durMs = llmDur.Milliseconds()
	} else {
		durMs = activeDur.Milliseconds()
		if durMs < 150 {
			genStart := firstTok
			if genStart.IsZero() {
				genStart = startAt
			}
			if !genStart.IsZero() {
				llmDur := time.Since(genStart) - toolDur
				if llmDur > 0 {
					durMs = llmDur.Milliseconds()
				}
			}
		}
	}
	if durMs < 1 {
		durMs = 1
	}
	msg := frame{
		"id":         aid,
		"role":       "assistant",
		"timestamp":  time.Now().UTC().Format(time.RFC3339Nano),
		"content":    content,
		"durationMs": durMs,
	}
	if inTok > 0 || reportedOut > 0 || cacheR > 0 || cacheW > 0 || ctxTok > 0 || turnCost > 0 {
		totalTok := int64(ctxTok)
		if totalTok == 0 {
			totalTok = inTok + reportedOut + cacheR + cacheW
		}
		u := frame{
			"input":       inTok,
			"output":      reportedOut,
			"cacheRead":   cacheR,
			"cacheWrite":  cacheW,
			"totalTokens": totalTok,
		}
		if turnCost > 0 {
			u["cost"] = frame{"total": turnCost}
		}
		msg["usage"] = u
	}
	if reportedOut > 0 && durMs > 0 {
		tps := float64(reportedOut) * 1000.0 / float64(durMs)
		prefix := ""
		if estimated {
			prefix = "~"
		}
		ttftPart := ""
		if !turnStart.IsZero() && !firstTok.IsZero() && firstTok.After(turnStart) {
			ttftMs := firstTok.Sub(turnStart).Milliseconds()
			if ttftMs > 0 {
				ttftPart = fmt.Sprintf(" · TTFT %s", formatSpeedMs(ttftMs))
			}
		}
		statusText := fmt.Sprintf("⏱ %s%s tok/s · %d tok%s", prefix, formatSpeedRate(tps), reportedOut, ttftPart)
		b.emit(frame{
			"type":       "extension_ui_request",
			"method":     "setStatus",
			"statusKey":  "model-speed",
			"statusText": statusText,
		})
	}
	if errMsg != "" {
		msg["stopReason"] = "error"
		msg["errorMessage"] = errMsg
	} else if cancelled {
		msg["stopReason"] = "aborted"
	} else {
		msg["stopReason"] = "stop"
	}
	b.appendMessageRecord(msg)
	b.emit(frame{"type": "message_end", "message": msg})
}

// applyUsagePayload extracts token/context/cost metrics from ACP `usage_update`
// notifications or `session/prompt` result payloads (including `_meta.usage`
// and `_meta.antigravity.turnUsage`).
func (b *acpBridge) applyUsagePayload(raw json.RawMessage) {
	var doc map[string]any
	if json.Unmarshal(raw, &doc) != nil || len(doc) == 0 {
		return
	}
	// Flatten candidate usage objects in priority order.
	isCumulativeTurnUsage := false
	candidates := []map[string]any{doc}
	if u, ok := doc["usage"].(map[string]any); ok {
		candidates = append(candidates, u)
	}
	if meta, ok := doc["_meta"].(map[string]any); ok {
		if u, ok := meta["usage"].(map[string]any); ok {
			candidates = append(candidates, u)
		}
		if ag, ok := meta["antigravity"].(map[string]any); ok {
			if u, ok := ag["turnUsage"].(map[string]any); ok {
				candidates = append(candidates, u)
				isCumulativeTurnUsage = true
			}
		}
	}

	var inTok, outTok, thoughtTok, cacheR, cacheW int64
	var ctxUsed, ctxWin int
	var cost float64
	for _, m := range candidates {
		if v := jsonInt64(m, "inputTokens", "input_tokens", "input", "promptTokens", "prompt_tokens"); v > 0 && inTok == 0 {
			inTok = v
		}
		if v := jsonInt64(m, "outputTokens", "output_tokens", "output", "completionTokens", "completion_tokens"); v > 0 && outTok == 0 {
			outTok = v
		}
		if v := jsonInt64(m, "thoughtTokens", "thought_tokens", "reasoningTokens", "reasoning_tokens"); v > 0 && thoughtTok == 0 {
			thoughtTok = v
		}
		if v := jsonInt64(m, "cacheReadTokens", "cachedReadTokens", "cache_read_tokens", "cacheRead", "cachedInputTokens", "cached_input_tokens"); v > 0 && cacheR == 0 {
			cacheR = v
		}
		if v := jsonInt64(m, "cacheWriteTokens", "cachedWriteTokens", "cache_write_tokens", "cacheWrite"); v > 0 && cacheW == 0 {
			cacheW = v
		}
		if v := jsonInt64(m, "used", "contextTokens", "context_tokens"); v > 0 && ctxUsed == 0 {
			ctxUsed = int(v)
		}
		if v := jsonInt64(m, "size", "contextWindow", "context_window"); v > 0 && ctxWin == 0 {
			ctxWin = int(v)
		}
		if c := jsonFloat64(m, "cost", "totalCost", "total_cost"); c > 0 && cost == 0 {
			cost = c
		}
		if cObj, ok := m["cost"].(map[string]any); ok && cost == 0 {
			if c := jsonFloat64(cObj, "amount", "total", "usd"); c > 0 {
				cost = c
			}
		}
	}
	if thoughtTok > 0 && outTok < thoughtTok {
		outTok += thoughtTok
	}
	if inTok == 0 && outTok == 0 && cacheR == 0 && cacheW == 0 && ctxUsed == 0 && ctxWin == 0 && cost == 0 {
		return
	}
	b.mu.Lock()
	if inTok > 0 || outTok > 0 || cacheR > 0 || cacheW > 0 {
		b.turnUsageApplied = true
	}
	applyMetric := func(turnField *int64, statsField *int64, val int64) {
		if val <= 0 {
			return
		}
		if isCumulativeTurnUsage {
			if val >= *turnField {
				delta := val - *turnField
				*turnField = val
				*statsField += delta
			} else {
				// Counter reset for a fresh sub-step.
				*turnField += val
				*statsField += val
			}
			return
		}
		*turnField += val
		*statsField += val
	}
	applyMetric(&b.turnInputTokens, &b.stats.inputTokens, inTok)
	applyMetric(&b.turnOutputTokens, &b.stats.outputTokens, outTok)
	applyMetric(&b.turnCacheReadTokens, &b.stats.cacheReadTokens, cacheR)
	applyMetric(&b.turnCacheWriteTokens, &b.stats.cacheWriteTokens, cacheW)
	if ctxUsed > 0 {
		b.stats.contextTokens = ctxUsed
	} else if inTok > 0 {
		b.stats.contextTokens = int(inTok + cacheR + outTok)
	}
	if ctxWin > 0 {
		b.stats.contextWindow = ctxWin
		b.currentModel.ContextWindow = ctxWin
		for i := range b.models {
			if b.models[i].ContextWindow == 0 || b.models[i].ID == b.currentModel.ID {
				b.models[i].ContextWindow = ctxWin
			}
		}
	}
	if cost > 0 {
		b.stats.cost += cost
		b.turnCost += cost
	}
	stSnap := b.stats
	fallbackWin := b.currentModel.ContextWindow
	if fallbackWin == 0 {
		fallbackWin = defaultACPContextWindow(b.backend, b.currentModel.ID)
	}
	usageSpeedLine := ""
	if b.turnActive && b.turnOutputTokens > 0 && !b.turnStartAt.IsZero() {
		now := time.Now()
		toolDur := b.turnToolDur
		if !b.toolBusySince.IsZero() && now.After(b.toolBusySince) {
			toolDur += now.Sub(b.toolBusySince)
		}
		llmDur := now.Sub(b.turnStartAt) - toolDur
		if !b.firstTokAt.IsZero() && b.firstTokAt.After(b.turnStartAt) {
			ttft := b.firstTokAt.Sub(b.turnStartAt)
			if ttft > 0 && llmDur-ttft >= 400*time.Millisecond {
				llmDur -= ttft
			}
		}
		if b.activeGenDur >= 400*time.Millisecond && (llmDur <= 0 || llmDur > b.activeGenDur*3) {
			llmDur = b.activeGenDur
		}
		if llmDur >= 300*time.Millisecond {
			tps := float64(b.turnOutputTokens) * 1000.0 / float64(llmDur.Milliseconds())
			usageSpeedLine = fmt.Sprintf("⏱ %s tok/s · %d tok", formatSpeedRate(tps), b.turnOutputTokens)
		} else {
			usageSpeedLine = fmt.Sprintf("⏱ %d tok", b.turnOutputTokens)
		}
		b.lastSpeedEmitAt = now
	}
	b.mu.Unlock()

	if ctxWin > 0 && b.session != nil {
		b.session.updateACPMeta(b.backend, func(c *acpBackendCache) {
			c.ContextWindow = ctxWin
			if c.CurrentModel.ID != "" {
				c.CurrentModel.ContextWindow = ctxWin
			}
			for i := range c.Models {
				if c.Models[i].ContextWindow == 0 || c.Models[i].ID == c.CurrentModel.ID {
					c.Models[i].ContextWindow = ctxWin
				}
			}
		})
	}
	b.emit(frame{
		"type": "stats_update",
		"data": buildACPStatsFrame(stSnap, fallbackWin),
	})
	if usageSpeedLine != "" {
		b.emit(frame{
			"type":       "extension_ui_request",
			"method":     "setStatus",
			"statusKey":  "model-speed",
			"statusText": usageSpeedLine,
		})
	}
}

func jsonInt64(m map[string]any, keys ...string) int64 {
	for _, k := range keys {
		if v, ok := m[k]; ok {
			switch n := v.(type) {
			case float64:
				return int64(n)
			case int64:
				return n
			}
		}
	}
	return 0
}

func jsonFloat64(m map[string]any, keys ...string) float64 {
	for _, k := range keys {
		if v, ok := m[k]; ok {
			if f, ok := v.(float64); ok {
				return f
			}
		}
	}
	return 0
}

func splitNonEmptyLines(s string) []string {
	if s == "" {
		return nil
	}
	s = strings.TrimSuffix(s, "\n")
	return strings.Split(s, "\n")
}

// estimateStreamTokens mirrors pigkit/model-speed's lightweight token counter:
// CJK/full-width runes ~1 token, ASCII/Latin ~0.25 token.
func estimateStreamTokens(text string) float64 {
	var tok float64
	for _, r := range text {
		if r > 0x2e80 {
			tok += 1.0
		} else {
			tok += 0.25
		}
	}
	return tok
}

func formatSpeedRate(tps float64) string {
	if math.IsNaN(tps) || math.IsInf(tps, 0) || tps <= 0 {
		return "0"
	}
	if tps >= 100 {
		return fmt.Sprintf("%.0f", tps)
	}
	return fmt.Sprintf("%.1f", tps)
}

func formatSpeedMs(ms int64) string {
	if ms >= 1000 {
		return fmt.Sprintf("%.1fs", float64(ms)/1000.0)
	}
	return fmt.Sprintf("%dms", ms)
}

func isACPPromptCancelRaceError(err error) bool {
	if err == nil {
		return false
	}
	low := strings.ToLower(err.Error())
	return strings.Contains(low, "being cancelled") ||
		strings.Contains(low, "being canceled") ||
		strings.Contains(low, "wait for it to finish") ||
		strings.Contains(low, "already running")
}

// recordStreamTokensLocked updates live TPS tracking using multi-chunk active
// streaming bursts (excluding single-shot bursts, tool execution, and
// inter-step idle gaps) and returns a formatted `model-speed` status line at
// most once every 250ms while streaming.
func (b *acpBridge) recordStreamTokensLocked(delta string) string {
	now := time.Now()
	tok := estimateStreamTokens(delta)
	if b.firstTokAt.IsZero() {
		b.firstTokAt = now
	}
	const maxStreamGap = 2500 * time.Millisecond
	b.turnEstOutTokens += tok
	if b.lastTokAt.IsZero() || now.Sub(b.lastTokAt) > maxStreamGap {
		// Opening chunk of a burst arrives at elapsed=0ms; do not include its
		// tokens in the burst rate numerator or emit on chunk #1 (avoids
		// bogus 3000+ tok/s spikes on single-shot chunks).
		b.burstStartAt = now
		b.burstTokens = 0
		b.burstChunks = 1
		b.lastTokAt = now
		return ""
	}
	gap := now.Sub(b.lastTokAt)
	b.activeGenDur += gap
	b.burstTokens += tok
	b.burstChunks++
	b.lastTokAt = now
	if !b.lastSpeedEmitAt.IsZero() && now.Sub(b.lastSpeedEmitAt) < 250*time.Millisecond {
		return ""
	}
	burstMs := now.Sub(b.burstStartAt).Milliseconds()
	if b.burstChunks < 2 || burstMs < 250 || b.burstTokens < 4 {
		return ""
	}
	tps := b.burstTokens * 1000.0 / float64(burstMs)
	b.lastSpeedEmitAt = now
	tokCount := int64(math.Round(b.turnEstOutTokens))
	if tokCount < 1 {
		tokCount = 1
	}
	return fmt.Sprintf("⏱ ~%s tok/s · %d tok", formatSpeedRate(tps), tokCount)
}

// promoteOverlappingCommandsLocked promotes any still-running shell command
// into the task tracker when other work starts concurrently.
func (b *acpBridge) promoteOverlappingCommandsLocked(excludeCallID string) bool {
	if b.taskTracker == nil {
		return false
	}
	changed := false
	for cid, cname := range b.activeToolName {
		if cid == excludeCallID {
			continue
		}
		if b.taskTracker.promoteActiveCommand(cid, cname, b.activeToolArgs[cid]) {
			changed = true
		}
	}
	return changed
}

func (b *acpBridge) finishActiveTool(toolCallID, title string, isErr bool) {
	b.mu.Lock()
	name := b.activeToolName[toolCallID]
	if name == "" {
		name = firstNonEmpty(title, "tool")
	}
	fullOut := ""
	if sb := b.activeToolOut[toolCallID]; sb != nil {
		fullOut = sb.String()
	}
	fullDiff := b.activeToolDiff[toolCallID]
	fullImgs := b.activeToolImages[toolCallID]
	toolArgs := b.activeToolArgs[toolCallID]
	toolExit := b.activeToolExit[toolCallID]
	toolStart := b.activeToolStart[toolCallID]
	if tm := b.activeToolTimer[toolCallID]; tm != nil {
		tm.Stop()
		delete(b.activeToolTimer, toolCallID)
	}
	b.stats.toolResults++
	delete(b.activeToolName, toolCallID)
	delete(b.activeToolArgs, toolCallID)
	delete(b.activeToolOut, toolCallID)
	delete(b.activeToolDiff, toolCallID)
	delete(b.activeToolImages, toolCallID)
	delete(b.activeToolExit, toolCallID)
	delete(b.activeToolStart, toolCallID)
	if len(b.activeToolName) == 0 && !b.toolBusySince.IsZero() {
		b.turnToolDur += time.Since(b.toolBusySince)
		b.toolBusySince = time.Time{}
	}
	b.mu.Unlock()

	normArgs := normalizeToolArgs(toolArgs, title)
	if fullDiff == "" {
		fullDiff = synthesizeDiffFromToolArgs(name, normArgs)
	}

	toolDurMs := int64(0)
	if !toolStart.IsZero() {
		toolDurMs = time.Since(toolStart).Milliseconds()
	}
	resultBlocks := []any{}
	if fullOut != "" {
		resultBlocks = append(resultBlocks, frame{"type": "text", "text": fullOut})
	}
	for _, img := range fullImgs {
		resultBlocks = append(resultBlocks, img)
	}
	resultPayload := frame{"content": resultBlocks}
	if fullDiff != "" {
		resultPayload["details"] = frame{"diff": fullDiff}
	}
	if toolExit != nil {
		resultPayload["structured"] = frame{"exit_code": *toolExit}
	}
	b.emit(frame{
		"type":       "tool_execution_end",
		"toolCallId": toolCallID,
		"toolName":   name,
		"isError":    isErr,
		"durationMs": toolDurMs,
		"result":     resultPayload,
	})
	b.appendMessageRecord(frame{
		"role":       "assistant",
		"stopReason": "toolUse",
		"timestamp":  time.Now().UTC().Format(time.RFC3339Nano),
		"content": []any{frame{
			"type":      "toolCall",
			"id":        toolCallID,
			"name":      name,
			"arguments": json.RawMessage(normArgs),
		}},
	})
	toolResultRecord := frame{
		"role":       "toolResult",
		"toolCallId": toolCallID,
		"toolName":   name,
		"isError":    isErr,
		"durationMs": toolDurMs,
		"timestamp":  time.Now().UTC().Format(time.RFC3339Nano),
		"content":    resultBlocks,
	}
	if fullDiff != "" {
		toolResultRecord["details"] = frame{"diff": fullDiff}
	}
	if toolExit != nil {
		toolResultRecord["structured"] = frame{"exit_code": *toolExit}
	}
	b.appendMessageRecord(toolResultRecord)

	b.mu.Lock()
	taskChanged := b.taskTracker != nil && b.taskTracker.onToolFinish(toolCallID, name, normArgs, fullOut, isErr)
	b.mu.Unlock()
	if taskChanged {
		b.emitTrackedTasks()
	}
}

func (b *acpBridge) onNotify(method string, params json.RawMessage) {
	if method != "session/update" {
		return
	}
	var env struct {
		SessionID string          `json:"sessionId"`
		Update    json.RawMessage `json:"update"`
	}
	if json.Unmarshal(params, &env) != nil || len(env.Update) == 0 {
		return
	}
	// Strictly isolate notifications by sessionId so a parked/background ACP
	// session's chunks can never leak into a newly opened session on the same
	// shared acpClient.
	b.mu.Lock()
	mySID := b.acpSessionID
	b.mu.Unlock()
	if env.SessionID != "" && mySID != "" && env.SessionID != mySID {
		return
	}
	var kind struct {
		SessionUpdate string `json:"sessionUpdate"`
	}
	if json.Unmarshal(env.Update, &kind) != nil {
		return
	}

	switch kind.SessionUpdate {
	case "agent_message_chunk":
		var u struct {
			Content struct {
				Type string `json:"type"`
				Text string `json:"text"`
			} `json:"content"`
		}
		if json.Unmarshal(env.Update, &u) == nil && u.Content.Text != "" {
			b.mu.Lock()
			b.ensureAssistantOpenLocked()
			b.assistantText.WriteString(u.Content.Text)
			speedLine := b.recordStreamTokensLocked(u.Content.Text)
			promoted := b.promoteOverlappingCommandsLocked("")
			b.mu.Unlock()
			if promoted {
				b.emitTrackedTasks()
			}
			b.emit(frame{
				"type": "message_update",
				"assistantMessageEvent": frame{
					"type":  "text_delta",
					"delta": u.Content.Text,
				},
			})
			if speedLine != "" {
				b.emit(frame{
					"type":       "extension_ui_request",
					"method":     "setStatus",
					"statusKey":  "model-speed",
					"statusText": speedLine,
				})
			}
		}

	case "agent_thought_chunk":
		var u struct {
			Content struct {
				Type string `json:"type"`
				Text string `json:"text"`
			} `json:"content"`
		}
		if json.Unmarshal(env.Update, &u) == nil && u.Content.Text != "" {
			b.mu.Lock()
			b.ensureAssistantOpenLocked()
			b.assistantThink.WriteString(u.Content.Text)
			speedLine := b.recordStreamTokensLocked(u.Content.Text)
			promoted := b.promoteOverlappingCommandsLocked("")
			b.mu.Unlock()
			if promoted {
				b.emitTrackedTasks()
			}
			b.emit(frame{
				"type": "message_update",
				"assistantMessageEvent": frame{
					"type":  "thinking_delta",
					"delta": u.Content.Text,
				},
			})
			if speedLine != "" {
				b.emit(frame{
					"type":       "extension_ui_request",
					"method":     "setStatus",
					"statusKey":  "model-speed",
					"statusText": speedLine,
				})
			}
		}

	case "tool_call":
		ev, ok := parseACPToolEvent(env.Update)
		if !ok {
			return
		}
		name := ev.resolvedName("")
		b.mu.Lock()
		if len(b.activeToolName) == 0 && b.toolBusySince.IsZero() {
			b.toolBusySince = time.Now()
		}
		b.activeToolName[ev.ToolCallID] = name
		b.activeToolArgs[ev.ToolCallID] = ev.Args
		b.activeToolStart[ev.ToolCallID] = time.Now()
		b.stats.toolCalls++
		if ev.Text != "" {
			sb := b.activeToolOut[ev.ToolCallID]
			if sb == nil {
				sb = &strings.Builder{}
				b.activeToolOut[ev.ToolCallID] = sb
			}
			sb.WriteString(ev.Text)
		}
		if ev.Diff != "" {
			b.activeToolDiff[ev.ToolCallID] = ev.Diff
		}
		if len(ev.Images) > 0 {
			b.activeToolImages[ev.ToolCallID] = append(b.activeToolImages[ev.ToolCallID], ev.Images...)
		}
		if ev.ExitCode != nil {
			b.activeToolExit[ev.ToolCallID] = ev.ExitCode
		}
		b.mu.Unlock()
		b.emit(frame{
			"type":       "tool_execution_start",
			"toolCallId": ev.ToolCallID,
			"toolName":   name,
			"args":       json.RawMessage(ev.Args),
		})
		if pTitle, pSteps, ok := extractPlanStepsFromTool(name, ev.Args); ok {
			b.emitPlanProgress(pTitle, pSteps)
		}
		b.mu.Lock()
		taskChanged := b.taskTracker != nil && b.taskTracker.onToolStart(ev.ToolCallID, name, ev.Args)
		if b.promoteOverlappingCommandsLocked(ev.ToolCallID) {
			taskChanged = true
		}
		lowName := strings.ToLower(strings.TrimSpace(name))
		if !ev.isTerminal() && (lowName == "run_command" || lowName == "execute" || lowName == "bash") {
			cid := ev.ToolCallID
			cname := name
			cargs := ev.Args
			b.activeToolTimer[cid] = time.AfterFunc(2500*time.Millisecond, func() {
				b.mu.Lock()
				stillActive := b.activeToolName[cid] != ""
				changed := stillActive && b.taskTracker != nil && b.taskTracker.promoteActiveCommand(cid, cname, cargs)
				delete(b.activeToolTimer, cid)
				b.mu.Unlock()
				if changed {
					b.emitTrackedTasks()
				}
			})
		}
		b.mu.Unlock()
		if taskChanged {
			b.emitTrackedTasks()
		}
		if ev.isTerminal() {
			b.finishActiveTool(ev.ToolCallID, ev.Title, ev.isError())
		}

	case "tool_call_update":
		ev, ok := parseACPToolEvent(env.Update)
		if !ok {
			return
		}
		b.mu.Lock()
		name := ev.resolvedName(b.activeToolName[ev.ToolCallID])
		b.activeToolName[ev.ToolCallID] = name
		if ev.HasInput && len(b.activeToolArgs[ev.ToolCallID]) == 0 {
			b.activeToolArgs[ev.ToolCallID] = ev.Args
		}
		if ev.Text != "" {
			sb := b.activeToolOut[ev.ToolCallID]
			if sb == nil {
				sb = &strings.Builder{}
				b.activeToolOut[ev.ToolCallID] = sb
			}
			sb.WriteString(ev.Text)
		}
		if ev.Diff != "" {
			if prev := b.activeToolDiff[ev.ToolCallID]; prev != "" {
				b.activeToolDiff[ev.ToolCallID] = prev + "\n" + ev.Diff
			} else {
				b.activeToolDiff[ev.ToolCallID] = ev.Diff
			}
		}
		if len(ev.Images) > 0 {
			b.activeToolImages[ev.ToolCallID] = append(b.activeToolImages[ev.ToolCallID], ev.Images...)
		}
		if ev.ExitCode != nil {
			b.activeToolExit[ev.ToolCallID] = ev.ExitCode
		}
		fullOut := ""
		if sb := b.activeToolOut[ev.ToolCallID]; sb != nil {
			fullOut = sb.String()
		}
		taskUpdated := b.taskTracker != nil && b.taskTracker.onToolUpdate(ev.ToolCallID, name, b.activeToolArgs[ev.ToolCallID], fullOut)
		b.mu.Unlock()
		if taskUpdated {
			b.emitTrackedTasks()
		}

		if ev.HasInput {
			if pTitle, pSteps, ok := extractPlanStepsFromTool(name, ev.Args); ok {
				b.emitPlanProgress(pTitle, pSteps)
			}
		}
		if ev.isTerminal() {
			b.finishActiveTool(ev.ToolCallID, ev.Title, ev.isError())
		} else if fullOut != "" {
			b.emit(frame{
				"type":          "tool_execution_update",
				"toolCallId":    ev.ToolCallID,
				"toolName":      name,
				"partialResult": frame{"content": []any{frame{"type": "text", "text": fullOut}}},
			})
		}

	case "current_mode_update":
		var u struct {
			CurrentModeID string `json:"currentModeId"`
		}
		if json.Unmarshal(env.Update, &u) == nil && u.CurrentModeID != "" {
			b.mu.Lock()
			b.currentMode = u.CurrentModeID
			b.mu.Unlock()
			b.emit(frame{"type": "mode_changed", "mode": u.CurrentModeID})
			b.emitModeStatus(u.CurrentModeID)
		}

	case "usage_update":
		b.applyUsagePayload(env.Update)

	case "plan":
		var u struct {
			Title   string `json:"title"`
			Entries []struct {
				Content string `json:"content"`
				Status  string `json:"status"`
			} `json:"entries"`
		}
		if json.Unmarshal(env.Update, &u) == nil && len(u.Entries) > 0 {
			steps := make([]acpPlanStep, 0, len(u.Entries))
			for _, e := range u.Entries {
				text := strings.TrimSpace(e.Content)
				if text == "" {
					continue
				}
				st, done := normalizePlanStepStatus(e.Status, false)
				steps = append(steps, acpPlanStep{Text: text, Done: done, Status: st})
			}
			b.emitPlanProgress(u.Title, steps)
		}

	case "available_commands_update":
		var u struct {
			AvailableCommands []struct {
				Name        string `json:"name"`
				Description string `json:"description"`
			} `json:"availableCommands"`
		}
		if json.Unmarshal(env.Update, &u) == nil {
			cmds := make([]map[string]any, 0, len(u.AvailableCommands))
			for _, c := range u.AvailableCommands {
				if strings.TrimSpace(c.Name) == "" {
					continue
				}
				cmds = append(cmds, map[string]any{
					"name":        strings.TrimPrefix(strings.TrimSpace(c.Name), "/"),
					"description": c.Description,
				})
			}
			b.mu.Lock()
			b.commands = cmds
			b.mu.Unlock()
			if b.session != nil {
				b.session.updateACPMeta(b.backend, func(c *acpBackendCache) {
					c.Commands = cmds
				})
			}
			b.emit(frame{
				"type":     "commands_updated",
				"commands": cmds,
			})
		}

	case "config_option_update":
		var u struct {
			ConfigOptions []acpConfigOption `json:"configOptions"`
		}
		if json.Unmarshal(env.Update, &u) == nil && len(u.ConfigOptions) > 0 {
			b.mu.Lock()
			b.applyConfigOptionsLocked(u.ConfigOptions)
			b.mu.Unlock()
		}
	}
}

func (b *acpBridge) onRequest(rpcID json.RawMessage, method string, params json.RawMessage) {
	if method != "session/request_permission" {
		_ = b.client.Respond(rpcID, nil, &acpRPCError{Code: -32601, Message: "method not supported: " + method})
		return
	}
	var req struct {
		SessionID string `json:"sessionId"`
		ToolCall  struct {
			Title    string          `json:"title"`
			Kind     string          `json:"kind"`
			RawInput json.RawMessage `json:"rawInput"`
		} `json:"toolCall"`
		Options []acpPermOption `json:"options"`
	}
	if err := json.Unmarshal(params, &req); err != nil {
		_ = b.client.Respond(rpcID, frame{"outcome": frame{"outcome": "cancelled"}}, nil)
		return
	}

	// Auto-approve when explicitly enabled by the user for this backend.
	if b.session.backends != nil && b.session.backends.autoApprove(b.backend) {
		chosen := pickAutoAllowOption(req.Options)
		if chosen != "" {
			_ = b.client.Respond(rpcID, frame{
				"outcome": frame{"outcome": "selected", "optionId": chosen},
			}, nil)
			return
		}
	}

	b.mu.Lock()
	b.permCounter++
	uiID := fmt.Sprintf("acp-perm-%d", b.permCounter)
	b.pendingPerms[uiID] = acpPermissionPending{rpcID: rpcID, options: req.Options}
	b.mu.Unlock()

	labels := make([]string, 0, len(req.Options))
	for _, opt := range req.Options {
		label := opt.Name
		if label == "" {
			label = opt.OptionID
		}
		labels = append(labels, label)
	}
	title := strings.ToUpper(b.backend) + " · " + req.ToolCall.Title
	if req.ToolCall.Title == "" {
		title = strings.ToUpper(b.backend) + " 权限审批"
	}
	msg := string(req.ToolCall.RawInput)
	b.emit(frame{
		"type":    "extension_ui_request",
		"id":      uiID,
		"method":  "select",
		"title":   title,
		"message": msg,
		"options": labels,
	})
}

func pickAutoAllowOption(opts []acpPermOption) string {
	for _, o := range opts {
		if o.Kind == "allow_once" || o.Kind == "allow_always" {
			return o.OptionID
		}
	}
	if len(opts) > 0 {
		return opts[0].OptionID
	}
	return ""
}

func (b *acpBridge) handleUIResponse(id any, value any, confirmed *bool, cancelled bool) {
	idStr, _ := id.(string)
	b.mu.Lock()
	pending, ok := b.pendingPerms[idStr]
	if ok {
		delete(b.pendingPerms, idStr)
	}
	b.mu.Unlock()
	if !ok {
		return
	}
	if cancelled || (confirmed != nil && !*confirmed) {
		_ = b.client.Respond(pending.rpcID, frame{
			"outcome": frame{"outcome": "cancelled"},
		}, nil)
		return
	}
	chosen := ""
	if valStr, ok := value.(string); ok && valStr != "" {
		for _, o := range pending.options {
			if o.Name == valStr || o.OptionID == valStr {
				chosen = o.OptionID
				break
			}
		}
	}
	if chosen == "" {
		chosen = pickAutoAllowOption(pending.options)
	}
	if chosen == "" {
		_ = b.client.Respond(pending.rpcID, frame{"outcome": frame{"outcome": "cancelled"}}, nil)
		return
	}
	_ = b.client.Respond(pending.rpcID, frame{
		"outcome": frame{"outcome": "selected", "optionId": chosen},
	}, nil)
}

// ── Local PiG-compatible JSONL persistence ───────────────────────────────────

func (b *acpBridge) ensureHeaderLocked() error {
	if b.headerWritten || b.sessionFile == "" {
		return nil
	}
	if err := os.MkdirAll(filepath.Dir(b.sessionFile), 0o700); err != nil {
		return err
	}
	cw := b.stats.contextWindow
	if cw == 0 {
		cw = b.currentModel.ContextWindow
	}
	if cw == 0 {
		cw = defaultACPContextWindow(b.backend, b.currentModel.ID)
	}
	hdr := frame{
		"type":          "session",
		"version":       3,
		"mirrorRev":     currentACPMirrorRev,
		"id":            b.acpSessionID,
		"acpSessionId":  b.acpSessionID,
		"backend":       b.backend,
		"timestamp":     time.Now().UTC().Format(time.RFC3339Nano),
		"cwd":           b.session.cwd,
		"model":         b.currentModel.ID,
		"thinkingLevel": b.thinkingLevel,
		"contextWindow": cw,
		"hydrated":      true,
	}
	data, err := json.Marshal(hdr)
	if err != nil {
		return err
	}
	f, err := os.OpenFile(b.sessionFile, os.O_CREATE|os.O_APPEND|os.O_WRONLY, 0o600)
	if err != nil {
		return err
	}
	_, err = f.Write(append(data, '\n'))
	_ = f.Close()
	if err == nil {
		b.headerWritten = true
	}
	return err
}

func (b *acpBridge) appendUserMessage(content []any) {
	b.appendMessageRecord(frame{
		"role":      "user",
		"timestamp": time.Now().UTC().Format(time.RFC3339Nano),
		"content":   content,
	})
}

func (b *acpBridge) appendMessageRecord(msg frame) {
	b.fileMu.Lock()
	defer b.fileMu.Unlock()
	b.mu.Lock()
	err := b.ensureHeaderLocked()
	path := b.sessionFile
	b.mu.Unlock()
	if err != nil || path == "" {
		return
	}
	entry := frame{
		"type":      "message",
		"id":        fmt.Sprintf("m-%d", time.Now().UnixNano()),
		"timestamp": time.Now().UTC().Format(time.RFC3339Nano),
		"message":   msg,
	}
	data, err := json.Marshal(entry)
	if err != nil {
		return
	}
	f, err := os.OpenFile(path, os.O_CREATE|os.O_APPEND|os.O_WRONLY, 0o600)
	if err != nil {
		return
	}
	_, _ = f.Write(append(data, '\n'))
	_ = f.Close()
}

func readACPSessionHeader(path string) (acpSessionID, model, thinking string) {
	f, err := os.Open(path)
	if err != nil {
		return "", "", ""
	}
	defer f.Close()
	r := bufio.NewReaderSize(f, 8192)
	line, err := r.ReadBytes('\n')
	if err != nil && len(line) == 0 {
		return "", "", ""
	}
	var hdr struct {
		ID            string `json:"id"`
		ACPSessionID  string `json:"acpSessionId"`
		Model         string `json:"model"`
		ThinkingLevel string `json:"thinkingLevel"`
	}
	if json.Unmarshal(line, &hdr) == nil {
		sid := hdr.ACPSessionID
		if sid == "" {
			sid = hdr.ID
		}
		return sid, hdr.Model, hdr.ThinkingLevel
	}
	return "", "", ""
}
