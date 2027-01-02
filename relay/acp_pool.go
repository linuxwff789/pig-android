package main

import (
	"bufio"
	"context"
	"encoding/json"
	"fmt"
	"log"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"time"
)

const acpIdleReapTimeout = 5 * time.Minute

// acpBackendCache remembers the most recent metadata advertised by an ACP
// backend (models, modes, thinking levels, commands, context window) so
// switching backends or opening a draft chat answers UI queries immediately
// without spawning a subprocess or creating a blank remote session.
type acpBackendCache struct {
	Models           []acpModel       `json:"models,omitempty"`
	CurrentModel     acpModel         `json:"currentModel,omitempty"`
	ModelConfigID    string           `json:"modelConfigId,omitempty"`
	ThinkingConfigID string           `json:"thinkingConfigId,omitempty"`
	ThinkingLevels   []string         `json:"thinkingLevels,omitempty"`
	ThinkingLevel    string           `json:"thinkingLevel,omitempty"`
	Modes            []acpModeInfo    `json:"modes,omitempty"`
	CurrentMode      string           `json:"currentMode,omitempty"`
	Commands         []map[string]any `json:"commands,omitempty"`
	ContextWindow    int              `json:"contextWindow,omitempty"`
	SupportsImages   bool             `json:"supportsImages,omitempty"`
	CanResume        bool             `json:"canResume,omitempty"`
	CanLoad          bool             `json:"canLoad,omitempty"`
	CanFork          bool             `json:"canFork,omitempty"`
	CanClose         bool             `json:"canClose,omitempty"`
}

func (c *acpBackendCache) clone() *acpBackendCache {
	if c == nil {
		return nil
	}
	cp := *c
	if len(c.Models) > 0 {
		cp.Models = append([]acpModel(nil), c.Models...)
	}
	if len(c.ThinkingLevels) > 0 {
		cp.ThinkingLevels = append([]string(nil), c.ThinkingLevels...)
	}
	if len(c.Modes) > 0 {
		cp.Modes = append([]acpModeInfo(nil), c.Modes...)
	}
	if len(c.Commands) > 0 {
		cp.Commands = make([]map[string]any, len(c.Commands))
		for i, cmd := range c.Commands {
			m := make(map[string]any, len(cmd))
			for k, v := range cmd {
				m[k] = v
			}
			cp.Commands[i] = m
		}
	}
	return &cp
}

func (s *session) acpMetaCachePath() string {
	if s == nil || s.sessionsDir == "" {
		return ""
	}
	return filepath.Join(filepath.Dir(s.sessionsDir), "acp_meta_cache.json")
}

func (s *session) loadACPMetaCache() {
	p := s.acpMetaCachePath()
	if p == "" {
		return
	}
	raw, err := os.ReadFile(p)
	if err != nil {
		return
	}
	var loaded map[string]*acpBackendCache
	if json.Unmarshal(raw, &loaded) != nil {
		return
	}
	s.acpPoolMu.Lock()
	for k, v := range loaded {
		if v != nil {
			// Self-heal any poisoned CurrentModel that is not in Models.
			if len(v.Models) > 0 && v.CurrentModel.ID != "" {
				found := false
				for _, m := range v.Models {
					if m.ID == v.CurrentModel.ID {
						found = true
						break
					}
				}
				if !found {
					v.CurrentModel = v.Models[0]
				}
			}
			s.acpMeta[k] = v
		}
	}
	s.acpPoolMu.Unlock()
}

func (s *session) saveACPMetaCacheLocked() {
	p := s.acpMetaCachePath()
	if p == "" {
		return
	}
	data, err := json.MarshalIndent(s.acpMeta, "", "  ")
	if err != nil {
		return
	}
	_ = os.MkdirAll(filepath.Dir(p), 0o700)
	tmp := p + ".tmp"
	if os.WriteFile(tmp, data, 0o600) == nil {
		_ = os.Rename(tmp, p)
	}
}

func (s *session) getACPMeta(backend string) *acpBackendCache {
	if s == nil {
		return nil
	}
	s.acpPoolMu.Lock()
	defer s.acpPoolMu.Unlock()
	return s.acpMeta[normalizeBackendID(backend)].clone()
}

func (s *session) updateACPMeta(backend string, mutate func(c *acpBackendCache)) {
	if s == nil {
		return
	}
	backend = normalizeBackendID(backend)
	s.acpPoolMu.Lock()
	c := s.acpMeta[backend]
	if c == nil {
		c = &acpBackendCache{}
		s.acpMeta[backend] = c
	}
	mutate(c)
	s.saveACPMetaCacheLocked()
	s.acpPoolMu.Unlock()
}

// acquireACPClient returns the single warm, initialized ACP subprocess for
// `backend`, spawning and running `initialize` once on demand.
func (s *session) acquireACPClient(ctx context.Context, backend string) (*acpClient, error) {
	backend = normalizeBackendID(backend)
	s.acpPoolMu.Lock()
	if existing := s.acpClients[backend]; existing != nil && existing.IsAlive() {
		existing.Touch()
		s.acpPoolMu.Unlock()
		return existing, nil
	}
	s.acpPoolMu.Unlock()

	bin, args := s.resolveBackendCommand(backend)
	if bin == "" {
		return nil, fmt.Errorf("%s binary not found in PATH", backend)
	}

	var clientRef *acpClient
	client, err := startACPClient(
		bin, args, s.cwd,
		nil,
		nil,
		func(line string) {
			s.emitLog(backend, logLevel(line), line)
			log.Printf("%s stderr: %s", backend, line)
		},
		func(code int, exitErr error) {
			s.acpPoolMu.Lock()
			if s.acpClients[backend] == clientRef {
				delete(s.acpClients, backend)
			}
			s.acpPoolMu.Unlock()
			if clientRef != nil && !clientRef.stopping.Load() {
				if code == 0 && exitErr == nil {
					s.emitLog(backend, "info", fmt.Sprintf("%s acp client exited cleanly", backend))
				} else {
					logf("%s acp client exited: code=%d err=%v", backend, code, exitErr)
				}
			}
		},
	)
	if err != nil {
		return nil, err
	}
	clientRef = client

	initRaw, err := client.Call(ctx, "initialize", map[string]any{
		"protocolVersion":    1,
		"clientCapabilities": map[string]any{},
		"clientInfo": map[string]any{
			"name":    "pig-relay",
			"version": buildVersion,
		},
	})
	if err != nil {
		client.Stop()
		return nil, fmt.Errorf("acp initialize: %w", err)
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
				Fork   any `json:"fork"`
				Close  any `json:"close"`
			} `json:"sessionCapabilities"`
		} `json:"agentCapabilities"`
	}
	if json.Unmarshal(initRaw, &initResp) == nil {
		client.initCaps = acpInitCaps{
			SupportsImages: initResp.AgentCapabilities.PromptCapabilities.Image,
			CanResume:      initResp.AgentCapabilities.SessionCapabilities.Resume != nil,
			CanLoad:        initResp.AgentCapabilities.LoadSession || initResp.AgentCapabilities.SessionCapabilities.Load != nil,
			CanFork:        initResp.AgentCapabilities.SessionCapabilities.Fork != nil,
			CanClose:       initResp.AgentCapabilities.SessionCapabilities.Close != nil,
		}
		s.updateACPMeta(backend, func(c *acpBackendCache) {
			c.SupportsImages = client.initCaps.SupportsImages
			c.CanResume = client.initCaps.CanResume
			c.CanLoad = client.initCaps.CanLoad
			c.CanFork = client.initCaps.CanFork
			c.CanClose = client.initCaps.CanClose
		})
	}

	s.acpPoolMu.Lock()
	if existing := s.acpClients[backend]; existing != nil && existing.IsAlive() {
		s.acpPoolMu.Unlock()
		client.Stop()
		return existing, nil
	}
	s.acpClients[backend] = client
	s.acpPoolMu.Unlock()

	go s.watchACPClientIdle(backend, client)
	return client, nil
}

func (s *session) getLiveACPClient(backend string) *acpClient {
	backend = normalizeBackendID(backend)
	s.acpPoolMu.Lock()
	defer s.acpPoolMu.Unlock()
	if c := s.acpClients[backend]; c != nil && c.IsAlive() {
		return c
	}
	return nil
}

func (s *session) watchACPClientIdle(backend string, client *acpClient) {
	ticker := time.NewTicker(1 * time.Minute)
	defer ticker.Stop()
	for {
		select {
		case <-s.stopped:
			return
		case <-client.dead:
			return
		case <-ticker.C:
			if s.currentBackend() == backend {
				continue
			}
			if s.hasBusyBackendAgent(backend) {
				continue
			}
			if time.Since(client.LastUsed()) >= acpIdleReapTimeout {
				s.resetACPClient(backend)
				return
			}
		}
	}
}

func (s *session) hasBusyBackendAgent(backend string) bool {
	s.agentMu.Lock()
	defer s.agentMu.Unlock()
	for _, a := range s.agents {
		if a != nil && a.backendName() == backend && a.isBusy() {
			return true
		}
	}
	return false
}

func (s *session) resetACPClient(backend string) {
	backend = normalizeBackendID(backend)
	s.acpPoolMu.Lock()
	c := s.acpClients[backend]
	delete(s.acpClients, backend)
	s.acpPoolMu.Unlock()
	if c != nil {
		c.Stop()
	}
}

func (s *session) stopAllACPClients() {
	s.acpPoolMu.Lock()
	clients := make([]*acpClient, 0, len(s.acpClients))
	for k, c := range s.acpClients {
		delete(s.acpClients, k)
		if c != nil {
			clients = append(clients, c)
		}
	}
	s.acpPoolMu.Unlock()
	for _, c := range clients {
		c.Stop()
	}
}

// probeACPBackendMetadata populates acpMeta[backend] on demand (e.g. first time
// the user opens the Model Picker on a fresh install) using the shared warm
// acpClient. It prefers `session/resume` on an existing session (followed by
// `session/close`) so no blank session is created; only when zero sessions
// exist does it fall back to `session/new` + `session/close`.
func (s *session) probeACPBackendMetadata(backend string) *acpBackendCache {
	backend = normalizeBackendID(backend)
	if cached := s.getACPMeta(backend); cached != nil && len(cached.Models) > 0 {
		return cached
	}
	ctx, cancel := context.WithTimeout(context.Background(), 15*time.Second)
	defer cancel()
	client, err := s.acquireACPClient(ctx, backend)
	if err != nil {
		return nil
	}

	var (
		raw       json.RawMessage
		probedSID string
		probedCWD = s.cwd
		useResume bool
	)
	if client.initCaps.CanResume {
		// Prefer an existing mirrored session on disk first (instant, zero extra RPC).
		if dir := filepath.Join(s.sessionsDir, "acp-"+backend); dir != "" {
			if entries, derr := os.ReadDir(dir); derr == nil {
				for _, e := range entries {
					if e.IsDir() || !strings.HasSuffix(e.Name(), ".jsonl") {
						continue
					}
					hdr := readACPSessionHeaderInfo(filepath.Join(dir, e.Name()))
					if hdr.ACPSessionID != "" {
						probedSID = hdr.ACPSessionID
						if hdr.CWD != "" {
							probedCWD = hdr.CWD
						}
						useResume = true
						break
					}
				}
			}
		}
		if !useResume {
			listCtx, listCancel := context.WithTimeout(ctx, 2*time.Second)
			listRaw, lerr := client.Call(listCtx, "session/list", map[string]any{})
			listCancel()
			if lerr == nil {
				var lr struct {
					Sessions []acpListedSession `json:"sessions"`
				}
				if json.Unmarshal(listRaw, &lr) == nil && len(lr.Sessions) > 0 {
					probedSID = strings.TrimSpace(lr.Sessions[0].SessionID)
					if lr.Sessions[0].CWD != "" {
						probedCWD = lr.Sessions[0].CWD
					}
					useResume = probedSID != ""
				}
			}
		}
	}

	tmpBridge := &acpBridge{
		session:        s,
		backend:        backend,
		client:         client,
		supportsImages: client.initCaps.SupportsImages,
		canResume:      client.initCaps.CanResume,
		canLoad:        client.initCaps.CanLoad,
		canFork:        client.initCaps.CanFork,
		canClose:       client.initCaps.CanClose,
	}

	// Capture async `available_commands_update` and `usage_update` notifications
	// emitted immediately after session/resume or session/new.
	client.SetHandlers(func(method string, params json.RawMessage) {
		if method != "session/update" {
			return
		}
		var env struct {
			Update json.RawMessage `json:"update"`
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
		case "available_commands_update":
			var u struct {
				AvailableCommands []struct {
					Name        string `json:"name"`
					Description string `json:"description"`
				} `json:"availableCommands"`
			}
			if json.Unmarshal(env.Update, &u) == nil && len(u.AvailableCommands) > 0 {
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
				s.updateACPMeta(backend, func(c *acpBackendCache) {
					c.Commands = cmds
				})
				_ = s.send(frame{"type": "commands_updated", "commands": cmds})
			}
		case "usage_update":
			var u struct {
				Size          int `json:"size"`
				ContextWindow int `json:"contextWindow"`
			}
			if json.Unmarshal(env.Update, &u) == nil {
				cw := u.Size
				if cw == 0 {
					cw = u.ContextWindow
				}
				if cw > 0 {
					s.updateACPMeta(backend, func(c *acpBackendCache) {
						c.ContextWindow = cw
					})
				}
			}
		}
	}, nil, nil)

	if useResume {
		raw, err = client.Call(ctx, "session/resume", map[string]any{
			"sessionId":  probedSID,
			"cwd":        probedCWD,
			"mcpServers": []any{},
		})
	}
	if !useResume || err != nil {
		raw, err = client.Call(ctx, "session/new", map[string]any{
			"cwd":        s.cwd,
			"mcpServers": []any{},
		})
		if err != nil {
			client.SetHandlers(nil, nil, nil)
			return nil
		}
	}

	tmpBridge.applySessionMetadata(raw)
	if client.initCaps.CanClose && tmpBridge.acpSessionID != "" {
		_, _ = client.Call(ctx, "session/close", map[string]any{"sessionId": tmpBridge.acpSessionID})
	}
	client.SetHandlers(nil, nil, nil)
	return s.getACPMeta(backend)
}

// defaultACPContextWindow returns a sensible model-family context window
// fallback when an ACP agent has not explicitly reported `usage_update.size`
// or `contextWindow` yet. Any explicit report from the agent overrides this.
func defaultACPContextWindow(backend, modelID string) int {
	low := strings.ToLower(strings.TrimSpace(modelID))
	switch {
	case strings.Contains(low, "gemini"):
		return 1048576
	case strings.Contains(low, "deepseek-v4") || strings.Contains(low, "deepseek-v4."):
		return 1000000
	case strings.Contains(low, "deepseek"):
		return 128000
	case strings.Contains(low, "claude-opus-5") || strings.Contains(low, "claude-sonnet-5"):
		return 200000
	case strings.Contains(low, "claude"):
		return 200000
	case strings.Contains(low, "gpt-5") || strings.Contains(low, "gpt-4.1"):
		return 1048576
	case backend == backendAGY:
		return 1048576
	case backend == backendDSH:
		return 1000000
	default:
		return 0
	}
}

// scanACPSessionStats computes full-session counters, token totals, cache
// tokens, and context window from a persisted PiG/ACP JSONL session file.
func scanACPSessionStats(path string) acpSessionStats {
	var st acpSessionStats
	if path == "" {
		return st
	}
	f, err := os.Open(path)
	if err != nil {
		return st
	}
	defer f.Close()

	var backend, modelID string
	sc := bufio.NewScanner(f)
	sc.Buffer(make([]byte, 64*1024), 32*1024*1024)
	for sc.Scan() {
		var env struct {
			Type          string `json:"type"`
			Backend       string `json:"backend"`
			Model         string `json:"model"`
			ContextWindow int    `json:"contextWindow"`
			Message       *struct {
				Role    string `json:"role"`
				Content []struct {
					Type string `json:"type"`
				} `json:"content"`
				Usage *struct {
					Input       int64   `json:"input"`
					Output      int64   `json:"output"`
					CacheRead   int64   `json:"cacheRead"`
					CacheWrite  int64   `json:"cacheWrite"`
					TotalTokens int64   `json:"totalTokens"`
					Total       int64   `json:"total"`
					Cost        any     `json:"cost"`
				} `json:"usage"`
			} `json:"message"`
		}
		if json.Unmarshal(sc.Bytes(), &env) != nil {
			continue
		}
		switch env.Type {
		case "session":
			backend = env.Backend
			modelID = env.Model
			if env.ContextWindow > 0 {
				st.contextWindow = env.ContextWindow
			}
		case "message":
			if env.Message == nil {
				continue
			}
			switch env.Message.Role {
			case "user":
				st.userMessages++
			case "assistant":
				st.assistantMessages++
				for _, b := range env.Message.Content {
					if b.Type == "toolCall" {
						st.toolCalls++
					}
				}
				if u := env.Message.Usage; u != nil {
					st.inputTokens += u.Input
					st.outputTokens += u.Output
					st.cacheReadTokens += u.CacheRead
					st.cacheWriteTokens += u.CacheWrite
					turnCtx := u.TotalTokens
					if turnCtx == 0 {
						turnCtx = u.Total
					}
					if turnCtx == 0 {
						turnCtx = u.Input + u.CacheRead + u.Output
					}
					if turnCtx > 0 {
						st.contextTokens = int(turnCtx)
					}
					switch cv := u.Cost.(type) {
					case float64:
						st.cost += cv
					case map[string]any:
						st.cost += jsonFloat64(cv, "total", "amount", "usd")
					}
				}
			case "toolResult":
				st.toolResults++
			}
		}
	}
	if st.contextWindow == 0 {
		if backend == "" {
			backend = backendForSessionPath(path)
		}
		st.contextWindow = defaultACPContextWindow(backend, modelID)
	}
	return st
}

// buildACPStatsFrame formats an acpSessionStats snapshot into the exact PiG
// `get_session_stats` data payload expected by the Android app.
func buildACPStatsFrame(st acpSessionStats, fallbackWindow int) frame {
	ctxWin := st.contextWindow
	if ctxWin == 0 {
		ctxWin = fallbackWindow
	}
	total := st.inputTokens + st.outputTokens + st.cacheReadTokens + st.cacheWriteTokens
	data := frame{
		"tokens": frame{
			"input":      st.inputTokens,
			"output":     st.outputTokens,
			"cacheRead":  st.cacheReadTokens,
			"cacheWrite": st.cacheWriteTokens,
			"total":      total,
		},
		"cost":              st.cost,
		"userMessages":      st.userMessages,
		"assistantMessages": st.assistantMessages,
		"toolCalls":         st.toolCalls,
		"toolResults":       st.toolResults,
		"totalMessages":     st.userMessages + st.assistantMessages + st.toolResults,
	}
	if ctxWin > 0 {
		pct := float64(st.contextTokens) * 100.0 / float64(ctxWin)
		data["contextUsage"] = frame{
			"tokens":        st.contextTokens,
			"contextWindow": ctxWin,
			"percent":       pct,
		}
	}
	return data
}

// discoverDSHCommands scans local DSH skill/command directories (`~/.dsh/skills`
// or `~/.dsh/profiles/*/skills`) so the slash command palette can autocomplete
// installed DSH skills even when `dsh-termux acp` omits `available_commands_update`.
func (s *session) discoverDSHCommands() []map[string]any {
	home := s.cwd
	if h, err := os.UserHomeDir(); err == nil && h != "" {
		home = h
	}
	roots := []string{
		filepath.Join(home, ".dsh", "skills"),
		filepath.Join(home, ".dsh", "commands"),
	}
	if profs, err := os.ReadDir(filepath.Join(home, ".dsh", "profiles")); err == nil {
		for _, p := range profs {
			if p.IsDir() {
				roots = append(roots, filepath.Join(home, ".dsh", "profiles", p.Name(), "skills"))
			}
		}
	}
	seen := map[string]bool{}
	var out []map[string]any
	for _, root := range roots {
		entries, err := os.ReadDir(root)
		if err != nil {
			continue
		}
		for _, e := range entries {
			name := ""
			desc := ""
			if e.IsDir() {
				skillFile := filepath.Join(root, e.Name(), "SKILL.md")
				if raw, err := os.ReadFile(skillFile); err == nil {
					name, desc = parseSkillFrontmatter(string(raw), e.Name())
				}
			} else if strings.HasSuffix(e.Name(), ".md") {
				if raw, err := os.ReadFile(filepath.Join(root, e.Name())); err == nil {
					base := strings.TrimSuffix(e.Name(), ".md")
					name, desc = parseSkillFrontmatter(string(raw), base)
				}
			}
			name = strings.TrimSpace(strings.TrimPrefix(name, "/"))
			if name == "" || seen[name] {
				continue
			}
			seen[name] = true
			if desc == "" {
				desc = "DSH skill"
			}
			out = append(out, map[string]any{
				"name":        name,
				"description": truncateRunes(desc, 160),
			})
		}
	}
	sort.Slice(out, func(i, j int) bool {
		return fmt.Sprint(out[i]["name"]) < fmt.Sprint(out[j]["name"])
	})
	return out
}

func parseSkillFrontmatter(content, fallbackName string) (name, desc string) {
	name = fallbackName
	if !strings.HasPrefix(content, "---") {
		return name, ""
	}
	rest := content[3:]
	end := strings.Index(rest, "\n---")
	if end < 0 {
		return name, ""
	}
	for _, line := range strings.Split(rest[:end], "\n") {
		line = strings.TrimSpace(line)
		if strings.HasPrefix(line, "name:") {
			v := strings.Trim(strings.TrimSpace(strings.TrimPrefix(line, "name:")), `"'`)
			if v != "" {
				name = v
			}
		} else if strings.HasPrefix(line, "description:") {
			v := strings.Trim(strings.TrimSpace(strings.TrimPrefix(line, "description:")), `"'`)
			if v != "" {
				desc = v
			}
		}
	}
	return name, desc
}
