package main

import (
	"bufio"
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"io"
	"os"
	"os/exec"
	"path/filepath"
	"sort"
	"strings"
	"sync"
	"testing"
	"time"
)

const (
	acpSyncTTL              = 15 * time.Second
	dshInlineHydrateMaxSize = 512 * 1024
)

type acpSessionHeader struct {
	Type            string `json:"type"`
	Version         int    `json:"version"`
	ID              string `json:"id"`
	ACPSessionID    string `json:"acpSessionId"`
	Backend         string `json:"backend"`
	Timestamp       string `json:"timestamp"`
	CWD             string `json:"cwd"`
	Model           string `json:"model,omitempty"`
	ThinkingLevel   string `json:"thinkingLevel,omitempty"`
	DSHSource       string `json:"dshSource,omitempty"`
	RemoteUpdatedAt string `json:"remoteUpdatedAt,omitempty"`
	External        bool   `json:"external,omitempty"`
	Hydrated        bool   `json:"hydrated,omitempty"`
}

func readACPSessionHeaderInfo(path string) acpSessionHeader {
	var hdr acpSessionHeader
	f, err := os.Open(path)
	if err != nil {
		return hdr
	}
	defer f.Close()
	r := bufio.NewReaderSize(f, 16*1024)
	line, err := r.ReadBytes('\n')
	if err != nil && len(line) == 0 {
		return hdr
	}
	_ = json.Unmarshal(line, &hdr)
	if hdr.ACPSessionID == "" {
		hdr.ACPSessionID = hdr.ID
	}
	if hdr.Backend == "" {
		hdr.Backend = backendForSessionPath(path)
	}
	return hdr
}

func (s *session) dshSessionsDir() string {
	if s != nil && s.dshSessionsOverride != "" {
		return s.dshSessionsOverride
	}
	home := s.cwd
	if h, err := os.UserHomeDir(); err == nil && h != "" {
		home = h
	}
	return filepath.Join(home, ".dsh", "sessions")
}

func (s *session) resetExternalACPSyncTTL() {
	if s == nil {
		return
	}
	s.acpSyncMu.Lock()
	s.acpSyncAt = time.Time{}
	s.acpSyncMu.Unlock()
}

// syncExternalACPSessions discovers historical AGY and DSH sessions via ACP
// `session/list` and native DSH metadata, writing lightweight PiG-compatible
// mirrors under `<sessionsDir>/acp-<backend>/` without modifying native files.
func (s *session) syncExternalACPSessions(maxWait time.Duration) {
	if s == nil || s.sessionsDir == "" || !s.install.isReady() {
		return
	}
	if testing.Testing() && !s.allowExternalACPSync {
		return
	}
	s.acpSyncMu.Lock()
	if time.Since(s.acpSyncAt) < acpSyncTTL {
		s.acpSyncMu.Unlock()
		return
	}
	s.acpSyncAt = time.Now()
	s.acpSyncMu.Unlock()

	if maxWait <= 0 {
		maxWait = 4 * time.Second
	}
	ctx, cancel := context.WithTimeout(context.Background(), maxWait)
	defer cancel()

	var wg sync.WaitGroup
	wg.Add(2)
	go func() {
		defer wg.Done()
		s.syncAGYExternalSessions(ctx)
	}()
	go func() {
		defer wg.Done()
		s.syncDSHExternalSessions(ctx)
	}()
	wg.Wait()
}

type acpListedSession struct {
	SessionID string `json:"sessionId"`
	CWD       string `json:"cwd"`
	Title     string `json:"title"`
	UpdatedAt string `json:"updatedAt"`
}

func (s *session) listACPSessionsRemote(ctx context.Context, backend string) ([]acpListedSession, error) {
	// Reuse a live ACP client for this backend if one is already running.
	var liveClient *acpClient
	s.agentMu.Lock()
	for _, a := range s.agents {
		if a != nil && a.acp != nil && a.acp.backend == backend && a.acp.client != nil && !a.acp.isStopping() {
			liveClient = a.acp.client
			break
		}
	}
	s.agentMu.Unlock()

	var (
		client    = liveClient
		ephemeral bool
		err       error
	)
	if client == nil {
		bin, args := s.resolveBackendCommand(backend)
		if bin == "" {
			return nil, nil
		}
		client, err = startACPClient(bin, args, s.cwd, nil, nil, nil, nil)
		if err != nil {
			return nil, err
		}
		ephemeral = true
		defer client.Stop()

		if _, err := client.Call(ctx, "initialize", map[string]any{
			"protocolVersion":    1,
			"clientCapabilities": map[string]any{},
			"clientInfo":         map[string]any{"name": "pig-relay", "version": buildVersion},
		}); err != nil {
			return nil, err
		}
	}

	raw, err := client.Call(ctx, "session/list", map[string]any{})
	if err != nil {
		if ephemeral {
			return nil, err
		}
		return nil, err
	}
	var resp struct {
		Sessions []acpListedSession `json:"sessions"`
	}
	if err := json.Unmarshal(raw, &resp); err != nil {
		return nil, err
	}
	return resp.Sessions, nil
}

func (s *session) syncAGYExternalSessions(ctx context.Context) {
	listed, err := s.listACPSessionsRemote(ctx, backendAGY)
	if err != nil || len(listed) == 0 {
		return
	}
	for _, item := range listed {
		sid := strings.TrimSpace(item.SessionID)
		if sid == "" {
			continue
		}
		path := acpSessionFilePath(s.sessionsDir, backendAGY, sid)
		remoteTime := parseACPTimestamp(item.UpdatedAt)
		s.upsertAGYMirrorStub(path, sid, item.CWD, item.Title, item.UpdatedAt, remoteTime)
	}
}

func parseACPTimestamp(raw string) time.Time {
	raw = strings.TrimSpace(raw)
	if raw == "" {
		return time.Time{}
	}
	if t, err := time.Parse(time.RFC3339Nano, raw); err == nil {
		return t
	}
	if t, err := time.Parse(time.RFC3339, raw); err == nil {
		return t
	}
	return time.Time{}
}

func (s *session) upsertAGYMirrorStub(path, sid, cwd, title, updatedAt string, remoteTime time.Time) {
	if cwd == "" {
		cwd = s.cwd
	}
	title = truncateRunes(strings.TrimSpace(title), 80)

	info, err := os.Stat(path)
	if err == nil {
		hdr := readACPSessionHeaderInfo(path)
		// If already hydrated and remote is not newer, keep existing mirror untouched.
		if hdr.Hydrated || !hdr.External {
			if remoteTime.IsZero() || !remoteTime.After(info.ModTime().Add(2*time.Second)) {
				return
			}
			// Remote session was updated externally (e.g., via CLI): mark as needing
			// re-hydration on next open while updating file mtime for sorting.
			if !s.isSessionPathActiveOrLive(path) {
				if err := rewriteACPHeaderMetadata(path, func(h *acpSessionHeader) {
					h.RemoteUpdatedAt = updatedAt
					h.Hydrated = false
					if cwd != "" {
						h.CWD = cwd
					}
				}, title); err == nil && !remoteTime.IsZero() {
					_ = os.Chtimes(path, remoteTime, remoteTime)
				}
			}
			return
		}
		// Existing unhydrated stub: only rewrite if title or updatedAt changed.
		if hdr.RemoteUpdatedAt == updatedAt && (remoteTime.IsZero() || info.ModTime().Equal(remoteTime)) {
			return
		}
	}

	ts := updatedAt
	if ts == "" {
		ts = time.Now().UTC().Format(time.RFC3339Nano)
	}
	hdr := acpSessionHeader{
		Type:            "session",
		Version:         3,
		ID:              sid,
		ACPSessionID:    sid,
		Backend:         backendAGY,
		Timestamp:       ts,
		CWD:             cwd,
		RemoteUpdatedAt: updatedAt,
		External:        true,
		Hydrated:        false,
	}
	var lines [][]byte
	if b, err := json.Marshal(hdr); err == nil {
		lines = append(lines, b)
	}
	if title != "" {
		if b, err := json.Marshal(frame{
			"type":      "session_info",
			"timestamp": ts,
			"name":      title,
		}); err == nil {
			lines = append(lines, b)
		}
	}
	if err := writeJSONLLinesAtomic(path, lines, remoteTime); err != nil {
		logf("agy stub write %s: %v", path, err)
	}
}

func (s *session) isSessionPathActiveOrLive(path string) bool {
	s.agentMu.Lock()
	defer s.agentMu.Unlock()
	if s.activePath == path {
		return true
	}
	_, ok := s.agents[path]
	return ok
}

func rewriteACPHeaderMetadata(path string, mutate func(*acpSessionHeader), newTitle string) error {
	raw, err := os.ReadFile(path)
	if err != nil {
		return err
	}
	idx := bytes.IndexByte(raw, '\n')
	var firstLine, rest []byte
	if idx < 0 {
		firstLine = raw
	} else {
		firstLine = raw[:idx]
		rest = raw[idx+1:]
	}
	var hdr acpSessionHeader
	if err := json.Unmarshal(firstLine, &hdr); err != nil {
		return err
	}
	mutate(&hdr)
	encoded, err := json.Marshal(hdr)
	if err != nil {
		return err
	}
	var buf bytes.Buffer
	buf.Write(encoded)
	buf.WriteByte('\n')
	buf.Write(rest)
	if newTitle != "" {
		if b, err := json.Marshal(frame{
			"type":      "session_info",
			"timestamp": time.Now().UTC().Format(time.RFC3339Nano),
			"name":      newTitle,
		}); err == nil {
			if buf.Len() > 0 && buf.Bytes()[buf.Len()-1] != '\n' {
				buf.WriteByte('\n')
			}
			buf.Write(b)
			buf.WriteByte('\n')
		}
	}
	tmp := path + ".tmp"
	if err := os.WriteFile(tmp, buf.Bytes(), 0o600); err != nil {
		return err
	}
	return os.Rename(tmp, path)
}

func writeJSONLLinesAtomic(path string, lines [][]byte, modTime time.Time) error {
	if err := os.MkdirAll(filepath.Dir(path), 0o700); err != nil {
		return err
	}
	var buf bytes.Buffer
	for _, line := range lines {
		buf.Write(line)
		buf.WriteByte('\n')
	}
	tmp := path + ".tmp"
	if err := os.WriteFile(tmp, buf.Bytes(), 0o600); err != nil {
		return err
	}
	if err := os.Rename(tmp, path); err != nil {
		_ = os.Remove(tmp)
		return err
	}
	if !modTime.IsZero() {
		_ = os.Chtimes(path, modTime, modTime)
	}
	return nil
}

// ── DSH external session discovery & zstd v4 conversion ─────────────────────

type dshSourceFile struct {
	sessionID string
	path      string
	info      os.FileInfo
}

func (s *session) discoverDSHSourceFiles() map[string]dshSourceFile {
	out := map[string]dshSourceFile{}
	root := s.dshSessionsDir()
	workspaces, err := os.ReadDir(root)
	if err != nil {
		return out
	}
	for _, ws := range workspaces {
		if !ws.IsDir() {
			continue
		}
		wsDir := filepath.Join(root, ws.Name())
		sessions, err := os.ReadDir(wsDir)
		if err != nil {
			continue
		}
		for _, sd := range sessions {
			if !sd.IsDir() {
				continue
			}
			zpath := filepath.Join(wsDir, sd.Name(), "session.v4.jsonl.zstd")
			info, err := os.Stat(zpath)
			if err != nil || info.IsDir() || info.Size() == 0 {
				continue
			}
			out[sd.Name()] = dshSourceFile{
				sessionID: sd.Name(),
				path:      zpath,
				info:      info,
			}
		}
	}
	return out
}

func (s *session) syncDSHExternalSessions(ctx context.Context) {
	sources := s.discoverDSHSourceFiles()
	// Also consult ACP session/list if available, to catch sessions outside default root.
	listedCWD := map[string]string{}
	if listed, err := s.listACPSessionsRemote(ctx, backendDSH); err == nil {
		for _, item := range listed {
			if item.SessionID != "" {
				listedCWD[item.SessionID] = item.CWD
			}
		}
	}

	// Sort newest first so the most recent sessions are always processed first.
	ordered := make([]dshSourceFile, 0, len(sources))
	for _, src := range sources {
		ordered = append(ordered, src)
	}
	sort.Slice(ordered, func(i, j int) bool {
		return ordered[i].info.ModTime().After(ordered[j].info.ModTime())
	})

	for _, src := range ordered {
		if ctx.Err() != nil {
			break
		}
		mirrorPath := acpSessionFilePath(s.sessionsDir, backendDSH, src.sessionID)
		if info, err := os.Stat(mirrorPath); err == nil {
			hdr := readACPSessionHeaderInfo(mirrorPath)
			// Skip if mirror is already up-to-date with the .zstd source.
			if !src.info.ModTime().After(info.ModTime().Add(time.Second)) && (hdr.Hydrated || hdr.DSHSource == src.path) {
				continue
			}
		}

		// Hydrate small/medium DSH sessions immediately; write a lightweight
		// stub for larger files (>512 KiB compressed) and hydrate on click.
		if src.info.Size() <= dshInlineHydrateMaxSize {
			if err := s.hydrateDSHFromZstd(mirrorPath, src.sessionID, src.path, listedCWD[src.sessionID], src.info.ModTime()); err == nil {
				continue
			}
		}
		meta, err := peekDSHZstdMeta(ctx, src.path)
		if err != nil || (meta.Title == "" && meta.Preview == "") {
			continue
		}
		cwd := meta.CWD
		if cwd == "" {
			cwd = listedCWD[src.sessionID]
		}
		if cwd == "" {
			cwd = s.cwd
		}
		ts := src.info.ModTime().UTC().Format(time.RFC3339Nano)
		hdr := acpSessionHeader{
			Type:            "session",
			Version:         3,
			ID:              src.sessionID,
			ACPSessionID:    src.sessionID,
			Backend:         backendDSH,
			Timestamp:       ts,
			CWD:             cwd,
			Model:           meta.Model,
			ThinkingLevel:   meta.Thinking,
			DSHSource:       src.path,
			RemoteUpdatedAt: ts,
			External:        true,
			Hydrated:        false,
		}
		var lines [][]byte
		if b, err := json.Marshal(hdr); err == nil {
			lines = append(lines, b)
		}
		title := meta.Title
		if title == "" {
			title = meta.Preview
		}
		if title != "" {
			if b, err := json.Marshal(frame{
				"type":      "session_info",
				"timestamp": ts,
				"name":      truncateRunes(title, 80),
			}); err == nil {
				lines = append(lines, b)
			}
		}
		_ = writeJSONLLinesAtomic(mirrorPath, lines, src.info.ModTime())
	}

	// Ensure any session reported by `session/list` without a local .zstd file still gets a stub.
	for sid, cwd := range listedCWD {
		if _, ok := sources[sid]; ok {
			continue
		}
		mirrorPath := acpSessionFilePath(s.sessionsDir, backendDSH, sid)
		if _, err := os.Stat(mirrorPath); err == nil {
			continue
		}
		if cwd == "" {
			cwd = s.cwd
		}
		ts := time.Now().UTC().Format(time.RFC3339Nano)
		hdr := acpSessionHeader{
			Type:         "session",
			Version:      3,
			ID:           sid,
			ACPSessionID: sid,
			Backend:      backendDSH,
			Timestamp:    ts,
			CWD:          cwd,
			External:     true,
			Hydrated:     false,
		}
		if b, err := json.Marshal(hdr); err == nil {
			_ = writeJSONLLinesAtomic(mirrorPath, [][]byte{b}, time.Time{})
		}
	}
}

type dshMeta struct {
	ID       string
	CWD      string
	Title    string
	Preview  string
	Model    string
	Thinking string
}

func peekDSHZstdMeta(ctx context.Context, zstdPath string) (dshMeta, error) {
	var meta dshMeta
	zstdBin, err := exec.LookPath("zstd")
	if err != nil {
		return meta, err
	}
	cmd := exec.CommandContext(ctx, zstdBin, "-dc", zstdPath)
	stdout, err := cmd.StdoutPipe()
	if err != nil {
		return meta, err
	}
	if err := cmd.Start(); err != nil {
		return meta, err
	}
	defer func() {
		_ = cmd.Process.Kill()
		_ = cmd.Wait()
	}()

	sc := bufio.NewScanner(stdout)
	sc.Buffer(make([]byte, 64*1024), 8*1024*1024)
	linesRead := 0
	for sc.Scan() && linesRead < 200 {
		linesRead++
		var rec struct {
			Type string          `json:"type"`
			ID   string          `json:"id"`
			CWD  string          `json:"cwd"`
			Data json.RawMessage `json:"data"`
		}
		if json.Unmarshal(sc.Bytes(), &rec) != nil {
			continue
		}
		switch rec.Type {
		case "session":
			meta.ID = rec.ID
			meta.CWD = rec.CWD
		case "session/title":
			var d struct {
				Title string `json:"title"`
			}
			if json.Unmarshal(rec.Data, &d) == nil && d.Title != "" {
				meta.Title = d.Title
			}
		case "model/selection":
			var d struct {
				Model           string `json:"model"`
				ReasoningEffort string `json:"reasoningEffort"`
			}
			if json.Unmarshal(rec.Data, &d) == nil {
				if d.Model != "" {
					meta.Model = d.Model
				}
				if d.ReasoningEffort != "" {
					meta.Thinking = d.ReasoningEffort
				}
			}
		case "user/message":
			if meta.Preview == "" {
				if text := extractDSHRealUserText(rec.Data); text != "" {
					meta.Preview = truncateRunes(text, 80)
				}
			}
		}
		if meta.Title != "" && meta.Preview != "" && meta.Model != "" {
			break
		}
	}
	return meta, nil
}

func extractDSHRealUserText(raw json.RawMessage) string {
	var d struct {
		Source struct {
			Kind string `json:"kind"`
		} `json:"source"`
		Content []struct {
			Type string `json:"type"`
			Text string `json:"text"`
		} `json:"content"`
	}
	if json.Unmarshal(raw, &d) != nil || d.Source.Kind != "user" {
		return ""
	}
	for _, b := range d.Content {
		if b.Type == "text" && strings.TrimSpace(b.Text) != "" {
			return strings.TrimSpace(b.Text)
		}
	}
	return ""
}

// ── On-demand hydration for AGY (ACP session/load) and DSH (.zstd) ──────────

func (s *session) hydrateACPSession(path string) {
	if s == nil || path == "" {
		return
	}
	backend := backendForSessionPath(path)
	if backend == backendPiG {
		return
	}
	// Single-flight hydration lock so concurrent get_messages + openOrResumeSession
	// never race on the same mirror file.
	s.acpHydrateMu.Lock()
	defer s.acpHydrateMu.Unlock()

	hdr := readACPSessionHeaderInfo(path)
	switch backend {
	case backendAGY:
		if hdr.Hydrated && sessionHasMessages(path) {
			return
		}
		if hdr.ACPSessionID == "" {
			return
		}
		ctx, cancel := context.WithTimeout(context.Background(), 20*time.Second)
		defer cancel()
		if err := s.hydrateAGYViaLoad(ctx, path, hdr); err != nil {
			logf("agy hydrate %s: %v", hdr.ACPSessionID, err)
		} else {
			s.invalidateSessionCache(path)
		}
	case backendDSH:
		zpath := hdr.DSHSource
		if zpath == "" && hdr.ACPSessionID != "" {
			if src, ok := s.discoverDSHSourceFiles()[hdr.ACPSessionID]; ok {
				zpath = src.path
			}
		}
		if zpath == "" {
			return
		}
		zinfo, err := os.Stat(zpath)
		if err != nil || zinfo.Size() == 0 {
			return
		}
		if minfo, err := os.Stat(path); err == nil && hdr.Hydrated &&
			!zinfo.ModTime().After(minfo.ModTime().Add(time.Second)) && sessionHasMessages(path) {
			return
		}
		if err := s.hydrateDSHFromZstd(path, hdr.ACPSessionID, zpath, hdr.CWD, zinfo.ModTime()); err != nil {
			logf("dsh hydrate %s: %v", hdr.ACPSessionID, err)
		} else {
			s.invalidateSessionCache(path)
		}
	}
}

func (s *session) invalidateSessionCache(path string) {
	s.msgMu.Lock()
	delete(s.msgCache, path)
	s.msgMu.Unlock()
}

func sessionHasMessages(path string) bool {
	msgs, err := scanMessages(path, 0)
	return err == nil && len(msgs) > 0
}

// acpReplayCollector converts ACP `session/load` replayed `session/update`
// notifications into PiG-compatible JSONL message records.
type acpReplayCollector struct {
	mu       sync.Mutex
	backend  string
	messages []frame

	userBuf  strings.Builder
	asstText strings.Builder
	asstThnk strings.Builder
	toolName map[string]string
	toolArgs map[string]json.RawMessage
	toolOut  map[string]*strings.Builder
	toolDiff map[string]string
	toolImgs map[string][]frame
	toolSent map[string]bool
	seq      int
}

func newACPReplayCollector(backend string) *acpReplayCollector {
	return &acpReplayCollector{
		backend:  backend,
		toolName: map[string]string{},
		toolArgs: map[string]json.RawMessage{},
		toolOut:  map[string]*strings.Builder{},
		toolDiff: map[string]string{},
		toolImgs: map[string][]frame{},
		toolSent: map[string]bool{},
	}
}

func (c *acpReplayCollector) flushUserLocked() {
	if c.userBuf.Len() == 0 {
		return
	}
	text := c.userBuf.String()
	c.userBuf.Reset()
	c.seq++
	c.messages = append(c.messages, frame{
		"role":      "user",
		"timestamp": time.Now().UTC().Format(time.RFC3339Nano),
		"content":   []any{frame{"type": "text", "text": text}},
	})
}

func (c *acpReplayCollector) flushAssistantLocked() {
	if c.asstText.Len() == 0 && c.asstThnk.Len() == 0 {
		return
	}
	content := []any{}
	if c.asstThnk.Len() > 0 {
		content = append(content, frame{"type": "thinking", "thinking": c.asstThnk.String()})
		c.asstThnk.Reset()
	}
	if c.asstText.Len() > 0 {
		content = append(content, frame{"type": "text", "text": c.asstText.String()})
		c.asstText.Reset()
	}
	c.seq++
	c.messages = append(c.messages, frame{
		"id":         fmt.Sprintf("acp-%s-r%d", c.backend, c.seq),
		"role":       "assistant",
		"stopReason": "stop",
		"timestamp":  time.Now().UTC().Format(time.RFC3339Nano),
		"content":    content,
	})
}

func (c *acpReplayCollector) handleNotify(method string, params json.RawMessage) {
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

	c.mu.Lock()
	defer c.mu.Unlock()

	switch kind.SessionUpdate {
	case "user_message_chunk":
		var u struct {
			Content struct {
				Type string `json:"type"`
				Text string `json:"text"`
			} `json:"content"`
		}
		if json.Unmarshal(env.Update, &u) == nil && u.Content.Text != "" {
			c.flushAssistantLocked()
			c.userBuf.WriteString(u.Content.Text)
		}

	case "agent_thought_chunk":
		var u struct {
			Content struct {
				Type string `json:"type"`
				Text string `json:"text"`
			} `json:"content"`
		}
		if json.Unmarshal(env.Update, &u) == nil && u.Content.Text != "" {
			c.flushUserLocked()
			c.asstThnk.WriteString(u.Content.Text)
		}

	case "agent_message_chunk":
		var u struct {
			Content struct {
				Type string `json:"type"`
				Text string `json:"text"`
			} `json:"content"`
		}
		if json.Unmarshal(env.Update, &u) == nil && u.Content.Text != "" {
			c.flushUserLocked()
			c.asstText.WriteString(u.Content.Text)
		}

	case "tool_call":
		var u struct {
			ToolCallID string          `json:"toolCallId"`
			Title      string          `json:"title"`
			Kind       string          `json:"kind"`
			RawInput   json.RawMessage `json:"rawInput"`
		}
		if json.Unmarshal(env.Update, &u) != nil || u.ToolCallID == "" {
			return
		}
		c.flushUserLocked()
		c.flushAssistantLocked()
		name := u.Kind
		if name == "" {
			name = u.Title
		}
		if name == "" {
			name = "tool"
		}
		args := normalizeToolArgs(u.RawInput, u.Title)
		c.toolName[u.ToolCallID] = name
		c.toolArgs[u.ToolCallID] = args
		if !c.toolSent[u.ToolCallID] {
			c.toolSent[u.ToolCallID] = true
			c.seq++
			c.messages = append(c.messages, frame{
				"id":         fmt.Sprintf("acp-%s-tc%d", c.backend, c.seq),
				"role":       "assistant",
				"stopReason": "toolUse",
				"timestamp":  time.Now().UTC().Format(time.RFC3339Nano),
				"content": []any{frame{
					"type":      "toolCall",
					"id":        u.ToolCallID,
					"name":      name,
					"arguments": json.RawMessage(args),
				}},
			})
		}

	case "tool_call_update":
		var u struct {
			ToolCallID string          `json:"toolCallId"`
			Title      string          `json:"title"`
			Kind       string          `json:"kind"`
			Status     string          `json:"status"`
			RawInput   json.RawMessage `json:"rawInput"`
			RawOutput  json.RawMessage `json:"rawOutput"`
			Content    []struct {
				Type     string `json:"type"`
				Text     string `json:"text"`
				Path     string `json:"path"`
				OldText  string `json:"oldText"`
				NewText  string `json:"newText"`
				Data     string `json:"data"`
				MimeType string `json:"mimeType"`
				Content  *struct {
					Type     string `json:"type"`
					Text     string `json:"text"`
					Data     string `json:"data"`
					MimeType string `json:"mimeType"`
				} `json:"content"`
			} `json:"content"`
		}
		if json.Unmarshal(env.Update, &u) != nil || u.ToolCallID == "" {
			return
		}
		name := c.toolName[u.ToolCallID]
		if name == "" {
			name = u.Kind
			if name == "" {
				name = u.Title
			}
			if name == "" {
				name = "tool"
			}
			c.toolName[u.ToolCallID] = name
		}
		if !c.toolSent[u.ToolCallID] {
			c.flushUserLocked()
			c.flushAssistantLocked()
			args := normalizeToolArgs(u.RawInput, u.Title)
			c.toolSent[u.ToolCallID] = true
			c.seq++
			c.messages = append(c.messages, frame{
				"id":         fmt.Sprintf("acp-%s-tc%d", c.backend, c.seq),
				"role":       "assistant",
				"stopReason": "toolUse",
				"timestamp":  time.Now().UTC().Format(time.RFC3339Nano),
				"content": []any{frame{
					"type":      "toolCall",
					"id":        u.ToolCallID,
					"name":      name,
					"arguments": json.RawMessage(args),
				}},
			})
		}
		var chunk strings.Builder
		for _, item := range u.Content {
			switch item.Type {
			case "diff":
				if item.OldText != "" || item.NewText != "" {
					d := buildUnifiedDiff(item.Path, item.OldText, item.NewText)
					if prev := c.toolDiff[u.ToolCallID]; prev != "" {
						c.toolDiff[u.ToolCallID] = prev + "\n" + d
					} else {
						c.toolDiff[u.ToolCallID] = d
					}
				}
			case "image":
				if item.Data != "" {
					c.toolImgs[u.ToolCallID] = append(c.toolImgs[u.ToolCallID], frame{
						"type": "image", "data": item.Data, "mimeType": firstNonEmpty(item.MimeType, "image/png"),
					})
				}
			default:
				if item.Text != "" {
					chunk.WriteString(item.Text)
				} else if item.Content != nil {
					if item.Content.Type == "image" && item.Content.Data != "" {
						c.toolImgs[u.ToolCallID] = append(c.toolImgs[u.ToolCallID], frame{
							"type": "image", "data": item.Content.Data, "mimeType": firstNonEmpty(item.Content.MimeType, "image/png"),
						})
					} else if item.Content.Text != "" {
						chunk.WriteString(item.Content.Text)
					}
				}
			}
		}
		if chunk.Len() == 0 && len(u.RawOutput) > 0 {
			var str string
			if json.Unmarshal(u.RawOutput, &str) == nil {
				chunk.WriteString(str)
			} else {
				chunk.Write(u.RawOutput)
			}
		}
		if chunk.Len() > 0 {
			sb := c.toolOut[u.ToolCallID]
			if sb == nil {
				sb = &strings.Builder{}
				c.toolOut[u.ToolCallID] = sb
			}
			sb.WriteString(chunk.String())
		}
		st := strings.ToLower(u.Status)
		if st == "completed" || st == "failed" || st == "error" || st == "cancelled" {
			full := ""
			if sb := c.toolOut[u.ToolCallID]; sb != nil {
				full = sb.String()
			}
			blocks := []any{}
			if full != "" {
				blocks = append(blocks, frame{"type": "text", "text": full})
			}
			for _, img := range c.toolImgs[u.ToolCallID] {
				blocks = append(blocks, img)
			}
			rec := frame{
				"role":       "toolResult",
				"toolCallId": u.ToolCallID,
				"toolName":   name,
				"isError":    st == "failed" || st == "error",
				"timestamp":  time.Now().UTC().Format(time.RFC3339Nano),
				"content":    blocks,
			}
			if diff := c.toolDiff[u.ToolCallID]; diff != "" {
				rec["details"] = frame{"diff": diff}
			}
			c.messages = append(c.messages, rec)
			delete(c.toolOut, u.ToolCallID)
			delete(c.toolDiff, u.ToolCallID)
			delete(c.toolImgs, u.ToolCallID)
		}
	}
}

func (c *acpReplayCollector) finish() []frame {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.flushUserLocked()
	c.flushAssistantLocked()
	out := make([]frame, len(c.messages))
	copy(out, c.messages)
	return out
}

func normalizeToolArgs(raw json.RawMessage, title string) json.RawMessage {
	trimmed := bytes.TrimSpace(raw)
	if len(trimmed) > 0 && trimmed[0] == '{' {
		return trimmed
	}
	if len(trimmed) > 0 {
		var s string
		if json.Unmarshal(trimmed, &s) == nil {
			inner := bytes.TrimSpace([]byte(s))
			if len(inner) > 0 && inner[0] == '{' {
				return inner
			}
			b, _ := json.Marshal(frame{"input": s})
			return b
		}
	}
	b, _ := json.Marshal(frame{"title": title})
	return b
}

func (s *session) hydrateAGYViaLoad(ctx context.Context, path string, hdr acpSessionHeader) error {
	bin, args := s.resolveBackendCommand(backendAGY)
	if bin == "" {
		return fmt.Errorf("agy binary not found")
	}
	collector := newACPReplayCollector(backendAGY)
	client, err := startACPClient(bin, args, s.cwd, collector.handleNotify, nil, nil, nil)
	if err != nil {
		return err
	}
	defer client.Stop()

	if _, err := client.Call(ctx, "initialize", map[string]any{
		"protocolVersion":    1,
		"clientCapabilities": map[string]any{},
		"clientInfo":         map[string]any{"name": "pig-relay", "version": buildVersion},
	}); err != nil {
		return err
	}

	sessionCwd := hdr.CWD
	if sessionCwd == "" {
		sessionCwd = s.cwd
	}
	raw, err := client.Call(ctx, "session/load", map[string]any{
		"sessionId":  hdr.ACPSessionID,
		"cwd":        sessionCwd,
		"mcpServers": []any{},
	})
	if err != nil {
		return err
	}

	var loadResp struct {
		Models *struct {
			CurrentModelID string `json:"currentModelId"`
		} `json:"models"`
		ConfigOptions []acpConfigOption `json:"configOptions"`
	}
	modelID := hdr.Model
	thinking := hdr.ThinkingLevel
	if json.Unmarshal(raw, &loadResp) == nil {
		if loadResp.Models != nil && loadResp.Models.CurrentModelID != "" {
			modelID = loadResp.Models.CurrentModelID
		}
		for _, o := range loadResp.ConfigOptions {
			cat := strings.ToLower(o.Category)
			id := strings.ToLower(o.ID)
			if (cat == "model" || id == "model") && o.CurrentValue != "" {
				modelID = o.CurrentValue
			}
			if (cat == "thought_level" || id == "reasoning_effort" || id == "thought_level") && o.CurrentValue != "" {
				thinking = o.CurrentValue
			}
		}
	}

	existingTitle := ""
	if info, err := os.Stat(path); err == nil {
		if t, ok := tailSessionName(path, info.Size()); ok {
			existingTitle = t
		}
	}

	msgs := collector.finish()
	return writeHydratedMirror(path, acpSessionHeader{
		Type:            "session",
		Version:         3,
		ID:              hdr.ACPSessionID,
		ACPSessionID:    hdr.ACPSessionID,
		Backend:         backendAGY,
		Timestamp:       firstNonEmpty(hdr.Timestamp, time.Now().UTC().Format(time.RFC3339Nano)),
		CWD:             sessionCwd,
		Model:           modelID,
		ThinkingLevel:   thinking,
		RemoteUpdatedAt: hdr.RemoteUpdatedAt,
		External:        true,
		Hydrated:        true,
	}, existingTitle, msgs, parseACPTimestamp(hdr.RemoteUpdatedAt))
}

func writeHydratedMirror(path string, hdr acpSessionHeader, title string, msgs []frame, modTime time.Time) error {
	var lines [][]byte
	if b, err := json.Marshal(hdr); err == nil {
		lines = append(lines, b)
	}
	if title != "" {
		if b, err := json.Marshal(frame{
			"type":      "session_info",
			"timestamp": hdr.Timestamp,
			"name":      truncateRunes(title, 80),
		}); err == nil {
			lines = append(lines, b)
		}
	}
	baseNow := time.Now().UnixNano()
	for i, msg := range msgs {
		ts, _ := msg["timestamp"].(string)
		if ts == "" {
			ts = hdr.Timestamp
		}
		entry := frame{
			"type":      "message",
			"id":        fmt.Sprintf("m-%d-%d", baseNow, i),
			"timestamp": ts,
			"message":   msg,
		}
		if b, err := json.Marshal(entry); err == nil {
			lines = append(lines, b)
		}
	}
	return writeJSONLLinesAtomic(path, lines, modTime)
}

func (s *session) hydrateDSHFromZstd(mirrorPath, sessionID, zstdPath, fallbackCWD string, modTime time.Time) error {
	zstdBin, err := exec.LookPath("zstd")
	if err != nil {
		return err
	}
	ctx, cancel := context.WithTimeout(context.Background(), 20*time.Second)
	defer cancel()
	cmd := exec.CommandContext(ctx, zstdBin, "-dc", zstdPath)
	stdout, err := cmd.StdoutPipe()
	if err != nil {
		return err
	}
	if err := cmd.Start(); err != nil {
		return err
	}
	meta, msgs, convErr := convertDSHV4Stream(stdout)
	waitErr := cmd.Wait()
	if convErr != nil {
		return convErr
	}
	if waitErr != nil && len(msgs) == 0 {
		return waitErr
	}
	if len(msgs) == 0 && meta.Title == "" {
		// Skip empty/unused DSH sessions that never received a prompt.
		return nil
	}
	sid := firstNonEmpty(sessionID, meta.ID)
	cwd := firstNonEmpty(meta.CWD, fallbackCWD, s.cwd)
	ts := modTime.UTC().Format(time.RFC3339Nano)
	if modTime.IsZero() {
		ts = time.Now().UTC().Format(time.RFC3339Nano)
	}
	title := firstNonEmpty(meta.Title, meta.Preview)
	return writeHydratedMirror(mirrorPath, acpSessionHeader{
		Type:            "session",
		Version:         3,
		ID:              sid,
		ACPSessionID:    sid,
		Backend:         backendDSH,
		Timestamp:       ts,
		CWD:             cwd,
		Model:           meta.Model,
		ThinkingLevel:   meta.Thinking,
		DSHSource:       zstdPath,
		RemoteUpdatedAt: ts,
		External:        true,
		Hydrated:        true,
	}, title, msgs, modTime)
}

// convertDSHV4Stream parses a decompressed DeepSeek Harness v4 JSONL stream
// into metadata + PiG-compatible message frames.
func convertDSHV4Stream(r io.Reader) (dshMeta, []frame, error) {
	var (
		meta      dshMeta
		msgs      []frame
		seenUsers = map[string]bool{}
		toolNames = map[string]string{}
	)
	sc := bufio.NewScanner(r)
	sc.Buffer(make([]byte, 64*1024), 32*1024*1024)
	for sc.Scan() {
		var rec struct {
			Type      string          `json:"type"`
			Time      int64           `json:"time"`
			ID        string          `json:"id"`
			CWD       string          `json:"cwd"`
			CreatedAt int64           `json:"createdAt"`
			Data      json.RawMessage `json:"data"`
		}
		if json.Unmarshal(sc.Bytes(), &rec) != nil {
			continue
		}
		ts := formatEpochMs(rec.Time)
		switch rec.Type {
		case "session":
			if rec.ID != "" {
				meta.ID = rec.ID
			}
			if rec.CWD != "" {
				meta.CWD = rec.CWD
			}
		case "session/title":
			var d struct {
				Title string `json:"title"`
			}
			if json.Unmarshal(rec.Data, &d) == nil && strings.TrimSpace(d.Title) != "" {
				meta.Title = strings.TrimSpace(d.Title)
			}
		case "model/selection":
			var d struct {
				Model           string `json:"model"`
				ReasoningEffort string `json:"reasoningEffort"`
			}
			if json.Unmarshal(rec.Data, &d) == nil {
				if d.Model != "" {
					meta.Model = d.Model
				}
				if d.ReasoningEffort != "" {
					meta.Thinking = d.ReasoningEffort
				}
			}
		case "user/message":
			var d struct {
				ID     string `json:"id"`
				Source struct {
					Kind string `json:"kind"`
				} `json:"source"`
				Content []struct {
					Type string `json:"type"`
					Text string `json:"text"`
				} `json:"content"`
			}
			if json.Unmarshal(rec.Data, &d) != nil || d.Source.Kind != "user" {
				continue
			}
			if d.ID != "" {
				if seenUsers[d.ID] {
					continue
				}
				seenUsers[d.ID] = true
			}
			blocks := []any{}
			for _, b := range d.Content {
				if b.Type == "text" && strings.TrimSpace(b.Text) != "" {
					if meta.Preview == "" {
						meta.Preview = truncateRunes(strings.TrimSpace(b.Text), 80)
					}
					blocks = append(blocks, frame{"type": "text", "text": b.Text})
				}
			}
			if len(blocks) > 0 {
				msgs = append(msgs, frame{
					"role":      "user",
					"timestamp": ts,
					"content":   blocks,
				})
			}

		case "assistant/message":
			var d struct {
				Message struct {
					Content []struct {
						Type string `json:"type"`
						Text string `json:"text"`
					} `json:"content"`
				} `json:"message"`
			}
			if json.Unmarshal(rec.Data, &d) != nil {
				continue
			}
			blocks := []any{}
			for _, b := range d.Message.Content {
				switch b.Type {
				case "reasoning", "thinking":
					if b.Text != "" {
						blocks = append(blocks, frame{"type": "thinking", "thinking": b.Text})
					}
				case "text":
					if b.Text != "" {
						blocks = append(blocks, frame{"type": "text", "text": b.Text})
					}
				}
			}
			if len(blocks) > 0 {
				msgs = append(msgs, frame{
					"role":       "assistant",
					"stopReason": "stop",
					"timestamp":  ts,
					"content":    blocks,
				})
			}

		case "tool/call":
			var d struct {
				CallID    string          `json:"callId"`
				Name      string          `json:"name"`
				Arguments json.RawMessage `json:"arguments"`
			}
			if json.Unmarshal(rec.Data, &d) != nil || d.CallID == "" {
				continue
			}
			name := firstNonEmpty(d.Name, "tool")
			toolNames[d.CallID] = name
			args := normalizeToolArgs(d.Arguments, name)
			callBlock := frame{
				"type":      "toolCall",
				"id":        d.CallID,
				"name":      name,
				"arguments": json.RawMessage(args),
			}
			msgs = append(msgs, frame{
				"role":       "assistant",
				"stopReason": "toolUse",
				"timestamp":  ts,
				"content":    []any{callBlock},
			})

		case "tool/result":
			var d struct {
				Message struct {
					ToolCallID string `json:"toolCallId"`
					IsError    bool   `json:"isError"`
					Content    []struct {
						Type string `json:"type"`
						Text string `json:"text"`
					} `json:"content"`
				} `json:"message"`
			}
			if json.Unmarshal(rec.Data, &d) != nil || d.Message.ToolCallID == "" {
				continue
			}
			blocks := []any{}
			isErr := d.Message.IsError
			for _, b := range d.Message.Content {
				if b.Type == "text" && b.Text != "" {
					if strings.HasPrefix(b.Text, "Error:") {
						isErr = true
					}
					blocks = append(blocks, frame{"type": "text", "text": b.Text})
				}
			}
			msgs = append(msgs, frame{
				"role":       "toolResult",
				"toolCallId": d.Message.ToolCallID,
				"toolName":   firstNonEmpty(toolNames[d.Message.ToolCallID], "tool"),
				"isError":    isErr,
				"timestamp":  ts,
				"content":    blocks,
			})
		}
	}
	return meta, msgs, sc.Err()
}

func formatEpochMs(ms int64) string {
	if ms <= 0 {
		return time.Now().UTC().Format(time.RFC3339Nano)
	}
	return time.UnixMilli(ms).UTC().Format(time.RFC3339Nano)
}

func firstNonEmpty(vals ...string) string {
	for _, v := range vals {
		if strings.TrimSpace(v) != "" {
			return v
		}
	}
	return ""
}

// forkACPSession forks an ACP session (e.g. AGY `session/fork`) into a new
// branch and copies its mirrored history into the new local JSONL file.
func (s *session) forkACPSession(path string) (string, string, error) {
	if err := validateSessionPath(path, s.sessionsDir); err != nil {
		return "", "", err
	}
	backend := backendForSessionPath(path)
	if backend == backendPiG {
		return "", "", fmt.Errorf("fork is only supported for ACP sessions")
	}
	s.hydrateACPSession(path)
	hdr := readACPSessionHeaderInfo(path)
	if hdr.ACPSessionID == "" {
		return "", "", fmt.Errorf("missing ACP session id")
	}
	sessionCwd := firstNonEmpty(hdr.CWD, s.cwd)

	ctx, cancel := context.WithTimeout(context.Background(), 20*time.Second)
	defer cancel()

	var liveClient *acpClient
	s.agentMu.Lock()
	for _, a := range s.agents {
		if a != nil && a.acp != nil && a.acp.backend == backend && a.acp.client != nil && !a.acp.isStopping() {
			liveClient = a.acp.client
			break
		}
	}
	s.agentMu.Unlock()

	client := liveClient
	if client == nil {
		bin, args := s.resolveBackendCommand(backend)
		if bin == "" {
			return "", "", fmt.Errorf("%s binary not found", backend)
		}
		var err error
		client, err = startACPClient(bin, args, s.cwd, nil, nil, nil, nil)
		if err != nil {
			return "", "", err
		}
		defer client.Stop()
		if _, err := client.Call(ctx, "initialize", map[string]any{
			"protocolVersion":    1,
			"clientCapabilities": map[string]any{},
			"clientInfo":         map[string]any{"name": "pig-relay", "version": buildVersion},
		}); err != nil {
			return "", "", err
		}
	}

	raw, err := client.Call(ctx, "session/fork", map[string]any{
		"sessionId":  hdr.ACPSessionID,
		"cwd":        sessionCwd,
		"mcpServers": []any{},
	})
	if err != nil {
		return "", "", err
	}
	var resp struct {
		SessionID string `json:"sessionId"`
	}
	if err := json.Unmarshal(raw, &resp); err != nil || strings.TrimSpace(resp.SessionID) == "" {
		return "", "", fmt.Errorf("session/fork returned empty sessionId")
	}

	newID := strings.TrimSpace(resp.SessionID)
	newPath := acpSessionFilePath(s.sessionsDir, backend, newID)

	oldTitle := ""
	if info, err := os.Stat(path); err == nil {
		if t, ok := tailSessionName(path, info.Size()); ok {
			oldTitle = t
		}
	}
	newTitle := "Fork"
	if oldTitle != "" {
		newTitle = truncateRunes(oldTitle+" (fork)", 80)
	}
	now := time.Now().UTC()
	ts := now.Format(time.RFC3339Nano)
	newHdr := acpSessionHeader{
		Type:            "session",
		Version:         3,
		ID:              newID,
		ACPSessionID:    newID,
		Backend:         backend,
		Timestamp:       ts,
		CWD:             sessionCwd,
		Model:           hdr.Model,
		ThinkingLevel:   hdr.ThinkingLevel,
		RemoteUpdatedAt: ts,
		External:        false,
		Hydrated:        true,
	}
	var lines [][]byte
	if b, err := json.Marshal(newHdr); err == nil {
		lines = append(lines, b)
	}
	if b, err := json.Marshal(frame{
		"type":      "session_info",
		"timestamp": ts,
		"name":      newTitle,
	}); err == nil {
		lines = append(lines, b)
	}
	// Copy existing messages so the forked branch opens with full history immediately.
	if existing, err := scanMessages(path, 0); err == nil {
		baseNow := time.Now().UnixNano()
		for i, m := range existing {
			if b, err := json.Marshal(frame{
				"type":      "message",
				"id":        fmt.Sprintf("m-%d-%d", baseNow, i),
				"timestamp": ts,
				"message":   m,
			}); err == nil {
				lines = append(lines, b)
			}
		}
	}
	if err := writeJSONLLinesAtomic(newPath, lines, now); err != nil {
		return "", "", err
	}
	return newPath, newID, nil
}
