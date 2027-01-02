package main

import (
	"bufio"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"log"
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
	models           []acpModel
	currentModel     acpModel
	modelConfigID    string // non-empty when models come from configOptions (DSH)
	thinkingConfigID string // non-empty when thought_level/reasoning_effort is a configOption
	thinkingLevels   []string
	thinkingLevel    string
	commands         []map[string]any

	// Streaming turn accumulator.
	turnActive     bool
	turnSeq        int
	assistantOpen  bool
	assistantID    string
	assistantText  strings.Builder
	assistantThink strings.Builder
	activeToolName map[string]string
	activeToolArgs map[string]json.RawMessage
	activeToolOut  map[string]*strings.Builder
	pendingPerms   map[string]acpPermissionPending
	permCounter    int
	cancelPrompt   context.CancelFunc

	fileMu sync.Mutex
}

func (s *session) startACPAgent(backend, path string, load bool) (*agentProc, error) {
	if !s.install.isReady() {
		return nil, errors.New("install in progress")
	}
	bin, args := s.resolveBackendCommand(backend)
	if bin == "" {
		return nil, fmt.Errorf("%s binary not found in PATH", backend)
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
		session:        s,
		agent:          a,
		backend:        backend,
		activeToolName: map[string]string{},
		activeToolArgs: map[string]json.RawMessage{},
		activeToolOut:  map[string]*strings.Builder{},
		pendingPerms:   map[string]acpPermissionPending{},
	}
	a.acp = b

	client, err := startACPClient(
		bin, args, s.cwd,
		b.onNotify,
		b.onRequest,
		func(line string) {
			a.rememberStderr(line)
			s.emitLog(backend, logLevel(line), line)
			log.Printf("%s stderr: %s", backend, line)
		},
		func(code int, exitErr error) {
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
			if !b.client.stopping.Load() {
				logf("%s exited: code=%d err=%v path=%q", backend, code, exitErr, s.agentPath(a))
			}
		},
	)
	if err != nil {
		return nil, err
	}
	b.client = client

	ctx, cancel := context.WithTimeout(context.Background(), 20*time.Second)
	defer cancel()
	if err := b.initialize(ctx, path, load); err != nil {
		client.Stop()
		return nil, err
	}
	a.path = b.sessionFile
	return a, nil
}

func (b *acpBridge) initialize(ctx context.Context, existingPath string, load bool) error {
	initRaw, err := b.client.Call(ctx, "initialize", map[string]any{
		"protocolVersion":    1,
		"clientCapabilities": map[string]any{},
		"clientInfo": map[string]any{
			"name":    "pig-relay",
			"version": buildVersion,
		},
	})
	if err != nil {
		return fmt.Errorf("acp initialize: %w", err)
	}
	var initResp struct {
		AgentCapabilities struct {
			LoadSession        bool `json:"loadSession"`
			PromptCapabilities struct {
				Image bool `json:"image"`
			} `json:"promptCapabilities"`
			SessionCapabilities struct {
				Resume any `json:"resume"`
				Load   any `json:"load"`
			} `json:"sessionCapabilities"`
		} `json:"agentCapabilities"`
	}
	if json.Unmarshal(initRaw, &initResp) == nil {
		b.supportsImages = initResp.AgentCapabilities.PromptCapabilities.Image
		b.canResume = initResp.AgentCapabilities.SessionCapabilities.Resume != nil
		b.canLoad = initResp.AgentCapabilities.LoadSession || initResp.AgentCapabilities.SessionCapabilities.Load != nil
	}

	if load && existingPath != "" {
		if err := b.openOrResumeSession(ctx, existingPath); err != nil {
			return err
		}
		return nil
	}
	return b.createNewACPSession(ctx)
}

func (b *acpBridge) openOrResumeSession(ctx context.Context, path string) error {
	b.session.hydrateACPSession(path)
	hdr := readACPSessionHeaderInfo(path)
	savedID := hdr.ACPSessionID
	savedModel := hdr.Model
	savedThinking := hdr.ThinkingLevel
	sessionCwd := firstNonEmpty(hdr.CWD, b.session.cwd)

	b.mu.Lock()
	b.sessionFile = path
	b.headerWritten = true
	b.mu.Unlock()

	if savedID != "" && b.canResume {
		raw, err := b.client.Call(ctx, "session/resume", map[string]any{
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
				b.currentModel = acpModel{Provider: b.backend, ID: savedModel, Name: savedModel}
				b.mu.Unlock()
			}
			if savedThinking != "" && b.thinkingLevel == "" {
				b.mu.Lock()
				b.thinkingLevel = savedThinking
				b.mu.Unlock()
			}
			return nil
		}
		logf("%s session/resume(%s) fallback to new: %v", b.backend, savedID, err)
	}
	// Backend could not resume the old remote id; open a fresh ACP session
	// while keeping the local JSONL transcript file intact.
	raw, err := b.client.Call(ctx, "session/new", map[string]any{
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
	raw, err := b.client.Call(ctx, "session/new", map[string]any{
		"cwd":        b.session.cwd,
		"mcpServers": []any{},
	})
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
		ConfigOptions []acpConfigOption `json:"configOptions"`
	}
	if json.Unmarshal(raw, &resp) != nil {
		return
	}
	b.mu.Lock()
	defer b.mu.Unlock()
	if resp.SessionID != "" {
		b.acpSessionID = resp.SessionID
	}
	if resp.Models != nil && len(resp.Models.AvailableModels) > 0 {
		models := make([]acpModel, 0, len(resp.Models.AvailableModels))
		for _, m := range resp.Models.AvailableModels {
			name := m.Name
			if name == "" {
				name = m.ModelID
			}
			models = append(models, acpModel{
				Provider:  b.backend,
				ID:        m.ModelID,
				Name:      name,
				Reasoning: true,
				Images:    b.supportsImages,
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
				models = append(models, acpModel{
					Provider:  provider,
					ID:        it.Value,
					Name:      name,
					Reasoning: hasThought,
					Images:    b.supportsImages,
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
				b.currentModel = acpModel{Provider: b.backend, ID: cur, Name: cur, Reasoning: hasThought, Images: b.supportsImages}
			}
		}
	}
}

func (b *acpBridge) emit(v any) {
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

func (b *acpBridge) stop() {
	b.mu.Lock()
	cancel := b.cancelPrompt
	b.cancelPrompt = nil
	b.mu.Unlock()
	if cancel != nil {
		cancel()
	}
	if b.client != nil {
		b.client.Stop()
	}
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
		Type      string `json:"type"`
		ID        any    `json:"id"`
		Message   string `json:"message"`
		Provider  string `json:"provider"`
		ModelID   string `json:"modelId"`
		Level     string `json:"level"`
		Value     any    `json:"value"`
		Confirmed *bool  `json:"confirmed"`
		Cancelled bool   `json:"cancelled"`
		Images    []struct {
			Data     string `json:"data"`
			MimeType string `json:"mimeType"`
		} `json:"images"`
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
		b.emit(frame{
			"type": "response", "id": req.ID, "command": "get_session_stats",
			"success": true, "data": frame{},
		})
	case "set_model":
		go b.handleSetModel(req.ID, req.Provider, req.ModelID)
	case "set_thinking_level":
		go b.handleSetThinkingLevel(req.ID, req.Level)
	case "prompt", "steer", "follow_up":
		go b.handlePrompt(req.ID, req.Type, req.Message, req.Images)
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
	b.mu.Unlock()

	data := frame{
		"sessionFile":           file,
		"sessionId":             sid,
		"backend":               backend,
		"thinkingLevel":         thinking,
		"isStreaming":           busy,
		"pendingMessageCount":   0,
		"autoCompactionEnabled": false,
		"autoRetryEnabled":      false,
	}
	if cur.ID != "" {
		data["model"] = frame{
			"provider":      cur.Provider,
			"id":            cur.ID,
			"name":          cur.Name,
			"reasoning":     cur.Reasoning,
			"contextWindow": cur.ContextWindow,
		}
	}
	b.emit(frame{
		"type": "response", "id": id, "command": "get_state",
		"success": true, "data": data,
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
		models = append(models, frame{
			"provider":      m.Provider,
			"id":            m.ID,
			"name":          m.Name,
			"reasoning":     m.Reasoning,
			"input":         inputs,
			"contextWindow": m.ContextWindow,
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
	b.mu.Unlock()

	ctx, cancel := context.WithTimeout(context.Background(), 15*time.Second)
	defer cancel()
	var (
		raw json.RawMessage
		err error
	)
	if cfgID != "" {
		raw, err = b.client.Call(ctx, "session/set_config_option", map[string]any{
			"sessionId": sid,
			"configId":  cfgID,
			"value":     modelID,
		})
	} else {
		raw, err = b.client.Call(ctx, "session/set_model", map[string]any{
			"sessionId": sid,
			"modelId":   modelID,
		})
	}
	if err != nil {
		b.emit(frame{
			"type": "response", "id": id, "command": "set_model",
			"success": false, "error": err.Error(),
		})
		return
	}
	b.applySessionMetadata(raw)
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
		b.currentModel = acpModel{Provider: prov, ID: modelID, Name: modelID, Images: b.supportsImages}
	}
	cur := b.currentModel
	b.mu.Unlock()

	b.emit(frame{
		"type": "response", "id": id, "command": "set_model",
		"success": true,
		"data": frame{
			"provider": cur.Provider,
			"id":       cur.ID,
			"name":     cur.Name,
		},
	})
}

func (b *acpBridge) handleSetThinkingLevel(id any, level string) {
	b.mu.Lock()
	sid := b.acpSessionID
	cfgID := b.thinkingConfigID
	b.mu.Unlock()

	if cfgID != "" {
		ctx, cancel := context.WithTimeout(context.Background(), 15*time.Second)
		defer cancel()
		raw, err := b.client.Call(ctx, "session/set_config_option", map[string]any{
			"sessionId": sid,
			"configId":  cfgID,
			"value":     level,
		})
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
	b.emit(frame{
		"type": "response", "id": id, "command": "set_thinking_level",
		"success": true, "data": frame{"level": level},
	})
}

func (b *acpBridge) handleNewSession(id any) {
	ctx, cancel := context.WithTimeout(context.Background(), 20*time.Second)
	defer cancel()
	if err := b.createNewACPSession(ctx); err != nil {
		b.emit(frame{
			"type": "response", "id": id, "command": "new_session",
			"success": false, "error": err.Error(),
		})
		return
	}
	b.session.mapAgentPath(b.agent, b.sessionFile)
	b.emit(frame{
		"type": "response", "id": id, "command": "new_session",
		"success": true, "data": frame{},
	})
}

func (b *acpBridge) handlePrompt(id any, cmdName, text string, images []struct {
	Data     string `json:"data"`
	MimeType string `json:"mimeType"`
}) {
	b.mu.Lock()
	if b.turnActive {
		b.mu.Unlock()
		b.emit(frame{
			"type": "response", "id": id, "command": cmdName,
			"success": false, "error": "Agent is already processing",
		})
		return
	}
	b.turnActive = true
	b.turnSeq++
	b.assistantOpen = false
	b.assistantText.Reset()
	b.assistantThink.Reset()
	sid := b.acpSessionID
	supportsImg := b.supportsImages
	ctx, cancel := context.WithCancel(context.Background())
	b.cancelPrompt = cancel
	b.mu.Unlock()

	// Ensure header + user entry exist on disk so history survives reconnects.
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

	b.emit(frame{"type": "response", "id": id, "command": cmdName, "success": true, "data": frame{}})
	b.emit(frame{"type": "agent_start"})

	_, err := b.client.Call(ctx, "session/prompt", map[string]any{
		"sessionId": sid,
		"prompt":    acpBlocks,
	})

	b.mu.Lock()
	b.cancelPrompt = nil
	wasCancelled := ctx.Err() != nil
	b.mu.Unlock()
	cancel()

	b.finalizeAssistantIfOpen(err, wasCancelled)

	b.mu.Lock()
	b.turnActive = false
	b.mu.Unlock()

	b.emit(frame{"type": "agent_end"})
	b.emit(frame{"type": "agent_settled", "aborted": wasCancelled})
}

func (b *acpBridge) handleAbort(id any) {
	b.mu.Lock()
	sid := b.acpSessionID
	cancel := b.cancelPrompt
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
	b.assistantOpen = false
	b.assistantText.Reset()
	b.assistantThink.Reset()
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
	msg := frame{
		"id":        aid,
		"role":      "assistant",
		"timestamp": time.Now().UTC().Format(time.RFC3339Nano),
		"content":   content,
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
			b.mu.Unlock()
			b.emit(frame{
				"type": "message_update",
				"assistantMessageEvent": frame{
					"type":  "text_delta",
					"delta": u.Content.Text,
				},
			})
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
			b.mu.Unlock()
			b.emit(frame{
				"type": "message_update",
				"assistantMessageEvent": frame{
					"type":  "thinking_delta",
					"delta": u.Content.Text,
				},
			})
		}

	case "tool_call":
		var u struct {
			ToolCallID string          `json:"toolCallId"`
			Title      string          `json:"title"`
			Kind       string          `json:"kind"`
			Status     string          `json:"status"`
			RawInput   json.RawMessage `json:"rawInput"`
		}
		if json.Unmarshal(env.Update, &u) != nil || u.ToolCallID == "" {
			return
		}
		name := u.Kind
		if name == "" {
			name = u.Title
		}
		if name == "" {
			name = "tool"
		}
		args := u.RawInput
		if len(args) == 0 {
			args, _ = json.Marshal(frame{"title": u.Title})
		}
		b.mu.Lock()
		b.activeToolName[u.ToolCallID] = name
		b.activeToolArgs[u.ToolCallID] = args
		b.mu.Unlock()
		b.emit(frame{
			"type":       "tool_execution_start",
			"toolCallId": u.ToolCallID,
			"toolName":   name,
			"args":       json.RawMessage(args),
		})

	case "tool_call_update":
		var u struct {
			ToolCallID string          `json:"toolCallId"`
			Title      string          `json:"title"`
			Kind       string          `json:"kind"`
			Status     string          `json:"status"`
			RawInput   json.RawMessage `json:"rawInput"`
			RawOutput  json.RawMessage `json:"rawOutput"`
			Content    []struct {
				Type    string `json:"type"`
				Text    string `json:"text"`
				Content *struct {
					Type string `json:"type"`
					Text string `json:"text"`
				} `json:"content"`
			} `json:"content"`
		}
		if json.Unmarshal(env.Update, &u) != nil || u.ToolCallID == "" {
			return
		}
		var chunkText strings.Builder
		for _, c := range u.Content {
			if c.Text != "" {
				chunkText.WriteString(c.Text)
			} else if c.Content != nil && c.Content.Text != "" {
				chunkText.WriteString(c.Content.Text)
			}
		}
		if chunkText.Len() == 0 && len(u.RawOutput) > 0 {
			var s string
			if json.Unmarshal(u.RawOutput, &s) == nil {
				chunkText.WriteString(s)
			} else {
				chunkText.Write(u.RawOutput)
			}
		}

		b.mu.Lock()
		name := b.activeToolName[u.ToolCallID]
		if name == "" {
			name = u.Kind
			if name == "" {
				name = u.Title
			}
			if name == "" {
				name = "tool"
			}
			b.activeToolName[u.ToolCallID] = name
		}
		if chunkText.Len() > 0 {
			sb := b.activeToolOut[u.ToolCallID]
			if sb == nil {
				sb = &strings.Builder{}
				b.activeToolOut[u.ToolCallID] = sb
			}
			sb.WriteString(chunkText.String())
		}
		fullOut := ""
		if sb := b.activeToolOut[u.ToolCallID]; sb != nil {
			fullOut = sb.String()
		}
		b.mu.Unlock()

		status := strings.ToLower(u.Status)
		if status == "completed" || status == "failed" || status == "error" || status == "cancelled" {
			isErr := status == "failed" || status == "error"
			resultBlocks := []any{}
			if fullOut != "" {
				resultBlocks = append(resultBlocks, frame{"type": "text", "text": fullOut})
			}
			b.mu.Lock()
			toolArgs := b.activeToolArgs[u.ToolCallID]
			b.mu.Unlock()
			b.emit(frame{
				"type":       "tool_execution_end",
				"toolCallId": u.ToolCallID,
				"toolName":   name,
				"isError":    isErr,
				"result":     frame{"content": resultBlocks},
			})
			b.appendMessageRecord(frame{
				"role":       "assistant",
				"stopReason": "toolUse",
				"timestamp":  time.Now().UTC().Format(time.RFC3339Nano),
				"content": []any{frame{
					"type":      "toolCall",
					"id":        u.ToolCallID,
					"name":      name,
					"arguments": json.RawMessage(normalizeToolArgs(toolArgs, u.Title)),
				}},
			})
			b.appendMessageRecord(frame{
				"role":       "toolResult",
				"toolCallId": u.ToolCallID,
				"toolName":   name,
				"isError":    isErr,
				"timestamp":  time.Now().UTC().Format(time.RFC3339Nano),
				"content":    resultBlocks,
			})
			b.mu.Lock()
			delete(b.activeToolName, u.ToolCallID)
			delete(b.activeToolArgs, u.ToolCallID)
			delete(b.activeToolOut, u.ToolCallID)
			b.mu.Unlock()
		} else if fullOut != "" {
			b.emit(frame{
				"type":          "tool_execution_update",
				"toolCallId":    u.ToolCallID,
				"toolName":      name,
				"partialResult": frame{"content": []any{frame{"type": "text", "text": fullOut}}},
			})
		}

	case "plan":
		var u struct {
			Entries []struct {
				Content string `json:"content"`
				Status  string `json:"status"`
			} `json:"entries"`
		}
		if json.Unmarshal(env.Update, &u) == nil && len(u.Entries) > 0 {
			lines := make([]string, 0, len(u.Entries))
			for _, e := range u.Entries {
				mark := "☐"
				switch strings.ToLower(e.Status) {
				case "completed":
					mark = "☑"
				case "in_progress":
					mark = "▸"
				}
				lines = append(lines, mark+" "+e.Content)
			}
			b.emit(frame{
				"type":        "extension_ui_request",
				"method":      "setWidget",
				"widgetKey":   "plan",
				"widgetLines": lines,
			})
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
				cmds = append(cmds, map[string]any{
					"name":        c.Name,
					"description": c.Description,
				})
			}
			b.mu.Lock()
			b.commands = cmds
			b.mu.Unlock()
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
	hdr := frame{
		"type":          "session",
		"version":       3,
		"id":            b.acpSessionID,
		"acpSessionId":  b.acpSessionID,
		"backend":       b.backend,
		"timestamp":     time.Now().UTC().Format(time.RFC3339Nano),
		"cwd":           b.session.cwd,
		"model":         b.currentModel.ID,
		"thinkingLevel": b.thinkingLevel,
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
