package main

import (
	"encoding/json"
	"fmt"
	"os"
	"strings"
	"time"
)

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
			_ = a.writeLine(line)
		} else {
			_ = s.send(s.syntheticState(id))
		}
	case "get_messages":
		if a := s.activeAgent(); a != nil {
			_ = a.writeLine(line)
		} else {
			_ = s.send(s.syntheticMessages(id))
		}
	case "get_session_stats":
		if a := s.activeAgent(); a != nil {
			_ = a.writeLine(line)
		} else {
			activePath := s.activePathValue()
			backend := s.currentBackend()
			if activePath != "" && backendForSessionPath(activePath) != backendPiG {
				s.hydrateACPSession(activePath)
				st := scanACPSessionStats(activePath)
				fallbackWin := 0
				if meta := s.getACPMeta(backendForSessionPath(activePath)); meta != nil {
					fallbackWin = meta.ContextWindow
				}
				_ = s.send(frame{
					"type": "response", "id": id, "command": "get_session_stats",
					"success": true, "sessionPath": activePath,
					"data": buildACPStatsFrame(st, fallbackWin),
				})
			} else if backend != backendPiG {
				fallbackWin := defaultACPContextWindow(backend, "")
				if meta := s.getACPMeta(backend); meta != nil && meta.ContextWindow > 0 {
					fallbackWin = meta.ContextWindow
				}
				_ = s.send(frame{
					"type": "response", "id": id, "command": "get_session_stats",
					"success": true, "sessionPath": activePath,
					"data": buildACPStatsFrame(acpSessionStats{}, fallbackWin),
				})
			} else if activePath != "" {
				st := scanACPSessionStats(activePath)
				_ = s.send(frame{
					"type": "response", "id": id, "command": "get_session_stats",
					"success": true, "sessionPath": activePath,
					"data": buildACPStatsFrame(st, 0),
				})
			} else {
				_ = s.send(frame{
					"type": "response", "id": id, "command": "get_session_stats",
					"success": true, "sessionPath": activePath, "data": frame{},
				})
			}
		}
	case "get_commands":
		if a := s.activeAgent(); a != nil {
			_ = a.writeLine(line)
		} else {
			backend := s.currentBackend()
			if backend == backendPiG {
				activePath := s.activePathValue()
				if a, err := s.ensureAgent(activePath, activePath != ""); err == nil {
					_ = a.writeLine(line)
					return
				}
			}
			cmds := []map[string]any{}
			if backend != backendPiG {
				if meta := s.getACPMeta(backend); meta != nil && len(meta.Commands) > 0 {
					cmds = meta.Commands
				} else if backend == backendDSH {
					cmds = s.discoverDSHCommands()
				}
			}
			_ = s.send(frame{
				"type": "response", "id": id, "command": "get_commands",
				"success": true, "data": frame{"commands": cmds},
			})
		}
	case "get_available_models", "get_available_thinking_levels":
		command := "get_available_models"
		empty := frame{"models": []any{}}
		if typ == "get_available_thinking_levels" {
			command = typ
			empty = frame{"levels": []any{}}
		}
		activePath := s.activePathValue()
		backend := s.currentBackend()
		if a := s.activeAgent(); a != nil {
			_ = a.writeLine(line)
		} else if backend != backendPiG {
			// Serve cached ACP models/thinking levels without spawning a subprocess
			// or creating a blank remote session.
			if meta := s.getACPMeta(backend); meta != nil && ((typ == "get_available_models" && len(meta.Models) > 0) || (typ == "get_available_thinking_levels" && len(meta.ThinkingLevels) > 0)) {
				if typ == "get_available_models" {
					models := make([]frame, 0, len(meta.Models))
					for _, m := range meta.Models {
						inputs := []string{"text"}
						if m.Images {
							inputs = append(inputs, "image")
						}
						cw := m.ContextWindow
						if cw == 0 {
							cw = meta.ContextWindow
						}
						if cw == 0 {
							cw = defaultACPContextWindow(backend, m.ID)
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
					_ = s.send(frame{
						"type": "response", "id": id, "command": command,
						"success": true, "data": frame{"models": models},
					})
				} else {
					_ = s.send(frame{
						"type": "response", "id": id, "command": command,
						"success": true, "data": frame{"levels": meta.ThinkingLevels},
					})
				}
			} else if activePath != "" {
				if a, err := s.ensureAgent(activePath, true); err == nil {
					_ = a.writeLine(line)
				} else {
					_ = s.send(frame{
						"type": "response", "id": id, "command": command,
						"success": true, "data": empty,
					})
				}
			} else if probed := s.probeACPBackendMetadata(backend); probed != nil {
				if typ == "get_available_models" {
					models := make([]frame, 0, len(probed.Models))
					for _, m := range probed.Models {
						inputs := []string{"text"}
						if m.Images {
							inputs = append(inputs, "image")
						}
						cw := m.ContextWindow
						if cw == 0 {
							cw = probed.ContextWindow
						}
						if cw == 0 {
							cw = defaultACPContextWindow(backend, m.ID)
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
					_ = s.send(frame{
						"type": "response", "id": id, "command": command,
						"success": true, "data": frame{"models": models},
					})
				} else {
					_ = s.send(frame{
						"type": "response", "id": id, "command": command,
						"success": true, "data": frame{"levels": probed.ThinkingLevels},
					})
				}
			} else {
				_ = s.send(frame{
					"type": "response", "id": id, "command": command,
					"success": true, "data": empty,
				})
			}
		} else if activePath != "" {
			if a, err := s.ensureAgent(activePath, true); err == nil {
				_ = a.writeLine(line)
			} else {
				_ = s.send(frame{
					"type":    "relay_error",
					"id":      id,
					"message": fmt.Sprintf("%s: cannot start agent: %v", command, err),
				})
			}
		} else {
			if backend == backendPiG {
				if a, err := s.ensureAgent("", false); err == nil {
					_ = a.writeLine(line)
					return
				}
			}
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
		if err := a.writeLine(line); err != nil {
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
					"success": false, "error": "cannot start agent: " + err.Error(),
				})
				return
			}
		}
		_ = a.writeLine(line)
	case "new_session":
		var newReq struct {
			Backend string `json:"backend"`
		}
		_ = json.Unmarshal(line, &newReq)
		desiredBackend := backendPiG
		if newReq.Backend != "" && isValidBackendID(newReq.Backend) {
			desiredBackend = normalizeBackendID(newReq.Backend)
			if s.backends != nil {
				_ = s.backends.setActiveBackend(desiredBackend)
			}
		} else if s.backends != nil {
			desiredBackend = s.backends.activeBackend()
		}

		if s.lastBackendPath != nil {
			s.acpPoolMu.Lock()
			delete(s.lastBackendPath, desiredBackend)
			s.acpPoolMu.Unlock()
		}
		// A session the user created and never wrote to is already empty:
		// reuse its process only if it matches the desired backend.
		if desiredBackend == backendPiG {
			if a := s.promoteEmptyParked(); a != nil && a.backendName() == desiredBackend {
				s.stopEmptyParked()
				_ = s.send(frame{
					"type": "response", "id": id, "command": "new_session",
					"success": true, "data": frame{"backend": desiredBackend},
				})
				return
			}
		}
		// On ACP backends, `new_session` enters lazy standby without creating a
		// blank remote session until the user sends their first prompt.
		if desiredBackend != backendPiG {
			a := s.activeAgent()
			if a != nil && !a.isBusy() && a.backendName() == desiredBackend {
				_ = a.writeLine(line)
				return
			}
			if a != nil && !a.isBusy() {
				s.stopAgent(a)
			}
			s.agentMu.Lock()
			s.active = nil
			s.activePath = ""
			s.agentMu.Unlock()
			_ = s.send(frame{
				"type": "response", "id": id, "command": "new_session",
				"success": true, "data": frame{"backend": desiredBackend},
			})
			return
		}
		a := s.activeAgent()
		if a != nil && !a.isBusy() && a.backendName() == desiredBackend {
			_ = a.writeLine(line)
			return
		}
		if a != nil && !a.isBusy() && a.backendName() != desiredBackend {
			s.stopAgent(a)
		}
		if _, err := s.ensureAgent("", false); err != nil {
			_ = s.send(frame{
				"type": "response", "id": id, "command": "new_session",
				"success": false, "error": "cannot start " + desiredBackend + ": " + err.Error(),
			})
			return
		}
		_ = s.send(frame{
			"type": "response", "id": id, "command": "new_session",
			"success": true, "data": frame{"backend": desiredBackend},
		})
	case "extension_ui_response":
		if a := s.activeAgent(); a != nil {
			var response struct {
				ID string `json:"id"`
			}
			if json.Unmarshal(line, &response) == nil && response.ID != "" {
				a.clearPending(response.ID)
			}
			_ = a.writeLine(line)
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
		_ = a.writeLine(line)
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
		Backend     string         `json:"backend"`
		Action      string         `json:"action"`
		AutoApprove *bool          `json:"autoApprove"`
		Command     *string        `json:"command"`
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
		Mode             string          `json:"mode"`
		Query            string          `json:"query"`
		Offset           int             `json:"offset"`
		Payload          json.RawMessage `json:"payload"`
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
	case "relay_backends":
		if head.Backend != "" && isValidBackendID(head.Backend) && s.backends != nil {
			id := normalizeBackendID(head.Backend)
			restartIdle := false
			if head.AutoApprove != nil {
				_ = s.backends.setAutoApprove(id, *head.AutoApprove)
				// AGY reads --dangerously-skip-permissions at spawn time.
				if id == backendAGY {
					restartIdle = true
				}
			}
			if head.Command != nil {
				_ = s.backends.setCommandOverride(id, *head.Command)
				restartIdle = true
			}
			if restartIdle {
				if id != backendPiG {
					s.resetACPClient(id)
				}
				if a := s.activeAgent(); a != nil && !a.isBusy() && a.backendName() == id {
					p := s.agentPath(a)
					s.stopAgent(a)
					if p != "" || id == backendPiG {
						_, _ = s.ensureAgent(p, p != "")
					}
				}
			}
		}
		_ = s.send(frame{
			"type":          "relay_backends",
			"id":            head.ID,
			"backends":      s.listBackends(),
			"activeBackend": s.currentBackend(),
			"busyBackends":  s.busyBackends(),
		})
	case "relay_backend_usage":
		go s.sendBackendUsage(head.ID, head.Backend, head.Force)
	case "relay_backend_init":
		go s.sendBackendInit(head.ID, head.Backend, head.Action)
	case "relay_dsh_config":
		go s.handleDSHConfig(head.ID, head.Action, head.Payload)
	case "relay_backend_select":
		if !isValidBackendID(head.Backend) {
			_ = s.send(frame{"type": "relay_error", "id": head.ID, "message": "unknown backend: " + head.Backend})
			break
		}
		target := normalizeBackendID(head.Backend)
		if s.backends != nil {
			_ = s.backends.setActiveBackend(target)
		}
		a := s.activeAgent()
		if a != nil && a.backendName() != target {
			oldBackend := a.backendName()
			oldPath := s.agentPath(a)
			if oldPath != "" && s.lastBackendPath != nil {
				s.acpPoolMu.Lock()
				s.lastBackendPath[oldBackend] = oldPath
				s.acpPoolMu.Unlock()
			}
			// Detach the previous agent's view and park it in s.agents (even
			// while busy!) so PiG, AGY, and DSH stay open and run concurrently.
			a.sendViewDetach()
			parkKey := oldPath
			if parkKey == "" {
				parkKey = agentDraftKey(oldBackend)
			}
			s.agentMu.Lock()
			s.agents[parkKey] = a
			if s.active == a {
				s.active = nil
				s.activePath = ""
			}
			s.agentMu.Unlock()
		}
		// Reuse a busy or parked agent for `target` so switching back resumes
		// its live conversation seamlessly.
		reused := s.parkedAgentForBackend(target)
		var restorePath string
		if reused == nil && s.lastBackendPath != nil {
			s.acpPoolMu.Lock()
			cand := s.lastBackendPath[target]
			s.acpPoolMu.Unlock()
			if cand != "" && sessionHasContent(cand) {
				restorePath = cand
			}
		}
		s.agentMu.Lock()
		if reused != nil {
			s.active = reused
			s.activePath = reused.path
		} else {
			s.active = nil
			s.activePath = restorePath
		}
		s.agentMu.Unlock()
		// PiG loads its providers, models, and extensions (e.g. /provider-ui)
		// from the local pig RPC process without creating a blank session file
		// on disk until the first prompt. Start it eagerly when switching to
		// PiG so get_state/get_available_models/get_commands succeed immediately;
		// ACP backends stay in lazy standby to avoid blank remote sessions.
		if target == backendPiG && reused == nil {
			reused, _ = s.ensureAgent(restorePath, restorePath != "")
		}
		activePath := s.activePathValue()
		_ = s.send(frame{
			"type":          "relay_backend_selected",
			"id":            head.ID,
			"backend":       target,
			"activeBackend": target,
			"backends":      s.listBackends(),
			"sessionPath":   activePath,
			"busy":          reused != nil && reused.isBusy(),
			"busyBackends":  s.busyBackends(),
		})
		if reused != nil {
			s.replayAgent(reused)
		}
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
			if err != nil || na == nil || na.procPID() == 0 {
				message := "restart failed"
				if err != nil {
					message += ": " + err.Error()
				}
				_ = s.send(frame{"type": "relay_error", "id": head.ID, "message": message})
			} else {
				_ = s.send(frame{"type": "relay_restarted", "pid": na.procPID()})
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
		if head.Force {
			s.resetExternalACPSyncTTL()
		}
		s.syncExternalACPSessions(4 * time.Second)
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
			if isDraftAgentKey(path) || known[path] || sessionHasContent(path) {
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
				"backend": a.backendName(),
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
	case "relay_session_fork":
		newPath, newID, err := s.forkACPSession(head.Path)
		if err != nil {
			_ = s.send(frame{"type": "relay_session_error", "id": head.ID, "message": "fork: " + err.Error()})
		} else {
			_ = s.send(frame{
				"type":    "relay_session_forked",
				"id":      head.ID,
				"path":    newPath,
				"session": newID,
				"backend": backendForSessionPath(newPath),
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
