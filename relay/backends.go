package main

import (
	"bufio"
	"encoding/json"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"sync"
)

const (
	backendPiG = "pig"
	backendAGY = "agy"
	backendDSH = "dsh"
)

// BackendInfo describes one agent backend available (or detectable) on this host.
type BackendInfo struct {
	ID              string `json:"id"`
	Name            string `json:"name"`
	Description     string `json:"description"`
	Available       bool   `json:"available"`
	Command         string `json:"command,omitempty"`
	CommandOverride string `json:"commandOverride,omitempty"`
	SupportsImages  bool   `json:"supportsImages"`
	AutoApprove     bool   `json:"autoApprove"`
	Protocol        string `json:"protocol"`
}

type backendsConfig struct {
	ActiveBackend string            `json:"activeBackend,omitempty"`
	AutoApprove   map[string]bool   `json:"autoApprove,omitempty"`
	Commands      map[string]string `json:"commands,omitempty"`
}

type backendStore struct {
	mu   sync.Mutex
	path string
	cfg  backendsConfig
}

func newBackendStore(agentDir string) *backendStore {
	bs := &backendStore{
		path: filepath.Join(agentDir, "backends.json"),
		cfg: backendsConfig{
			ActiveBackend: backendPiG,
			AutoApprove:   map[string]bool{},
			Commands:      map[string]string{},
		},
	}
	bs.load()
	return bs
}

func (bs *backendStore) load() {
	if bs == nil || bs.path == "" {
		return
	}
	raw, err := os.ReadFile(bs.path)
	if err != nil {
		return
	}
	var cfg backendsConfig
	if json.Unmarshal(raw, &cfg) != nil {
		return
	}
	if cfg.ActiveBackend == "" {
		cfg.ActiveBackend = backendPiG
	}
	if cfg.AutoApprove == nil {
		cfg.AutoApprove = map[string]bool{}
	}
	if cfg.Commands == nil {
		cfg.Commands = map[string]string{}
	}
	bs.cfg = cfg
}

func (bs *backendStore) saveLocked() error {
	if bs == nil || bs.path == "" {
		return nil
	}
	if err := os.MkdirAll(filepath.Dir(bs.path), 0o700); err != nil {
		return err
	}
	data, err := json.MarshalIndent(bs.cfg, "", "  ")
	if err != nil {
		return err
	}
	tmp := bs.path + ".tmp"
	if err := os.WriteFile(tmp, append(data, '\n'), 0o600); err != nil {
		return err
	}
	return os.Rename(tmp, bs.path)
}

func (bs *backendStore) activeBackend() string {
	if bs == nil {
		return backendPiG
	}
	bs.mu.Lock()
	defer bs.mu.Unlock()
	if bs.cfg.ActiveBackend == "" {
		return backendPiG
	}
	return bs.cfg.ActiveBackend
}

func (bs *backendStore) setActiveBackend(id string) error {
	if bs == nil {
		return nil
	}
	id = normalizeBackendID(id)
	bs.mu.Lock()
	defer bs.mu.Unlock()
	bs.cfg.ActiveBackend = id
	return bs.saveLocked()
}

func (bs *backendStore) autoApprove(id string) bool {
	if bs == nil {
		return false
	}
	bs.mu.Lock()
	defer bs.mu.Unlock()
	return bs.cfg.AutoApprove[id]
}

func (bs *backendStore) setAutoApprove(id string, enabled bool) error {
	if bs == nil {
		return nil
	}
	id = normalizeBackendID(id)
	bs.mu.Lock()
	defer bs.mu.Unlock()
	if bs.cfg.AutoApprove == nil {
		bs.cfg.AutoApprove = map[string]bool{}
	}
	bs.cfg.AutoApprove[id] = enabled
	return bs.saveLocked()
}

func (bs *backendStore) commandOverride(id string) string {
	if bs == nil {
		return ""
	}
	bs.mu.Lock()
	defer bs.mu.Unlock()
	return strings.TrimSpace(bs.cfg.Commands[id])
}

func (bs *backendStore) setCommandOverride(id, cmd string) error {
	if bs == nil {
		return nil
	}
	id = normalizeBackendID(id)
	cmd = strings.TrimSpace(cmd)
	bs.mu.Lock()
	defer bs.mu.Unlock()
	if bs.cfg.Commands == nil {
		bs.cfg.Commands = map[string]string{}
	}
	if cmd == "" {
		delete(bs.cfg.Commands, id)
	} else {
		bs.cfg.Commands[id] = cmd
	}
	return bs.saveLocked()
}

func normalizeBackendID(id string) string {
	switch strings.ToLower(strings.TrimSpace(id)) {
	case backendAGY, "antigravity":
		return backendAGY
	case backendDSH, "deepseek-harness":
		return backendDSH
	default:
		return backendPiG
	}
}

func isValidBackendID(id string) bool {
	switch strings.ToLower(strings.TrimSpace(id)) {
	case backendPiG, backendAGY, backendDSH:
		return true
	default:
		return false
	}
}

func lookupFirstExecutable(candidates ...string) string {
	for _, c := range candidates {
		c = strings.TrimSpace(c)
		if c == "" {
			continue
		}
		if strings.ContainsRune(c, os.PathSeparator) {
			if info, err := os.Stat(c); err == nil && !info.IsDir() {
				return c
			}
			continue
		}
		if p, err := exec.LookPath(c); err == nil && p != "" {
			return p
		}
	}
	return ""
}

func (s *session) resolveBackendCommand(id string) (string, []string) {
	home := s.cwd
	if h, err := os.UserHomeDir(); err == nil && h != "" {
		home = h
	}
	override := ""
	if s.backends != nil {
		override = s.backends.commandOverride(id)
	}
	if override == "none" {
		return "", nil
	}
	switch normalizeBackendID(id) {
	case backendAGY:
		bin := lookupFirstExecutable(
			override,
			"agy",
			filepath.Join(home, "bin", "agy"),
			filepath.Join(home, ".local", "bin", "agy"),
		)
		args := []string{"acp", "--stdio"}
		if s.backends != nil && s.backends.autoApprove(backendAGY) {
			args = append(args, "--dangerously-skip-permissions")
		}
		return bin, args
	case backendDSH:
		bin := lookupFirstExecutable(
			override,
			filepath.Join(home, "bin", "dsh-termux"),
			"dsh-termux",
			"dsh",
		)
		return bin, []string{"acp"}
	default:
		bin := lookupFirstExecutable(override, s.pigBin, "pig")
		return bin, []string{"--mode", "rpc"}
	}
}

func (s *session) listBackends() []BackendInfo {
	pigBin, _ := s.resolveBackendCommand(backendPiG)
	agyBin, _ := s.resolveBackendCommand(backendAGY)
	dshBin, _ := s.resolveBackendCommand(backendDSH)
	return []BackendInfo{
		{
			ID:              backendPiG,
			Name:            "PiG",
			Description:     "Native PiG coding agent",
			Available:       pigBin != "" || s.pigBin != "",
			Command:         pigBin,
			CommandOverride: s.backends.commandOverride(backendPiG),
			SupportsImages:  true,
			AutoApprove:     false,
			Protocol:        "pig-rpc",
		},
		{
			ID:              backendAGY,
			Name:            "AGY",
			Description:     "Google Antigravity (ACP)",
			Available:       agyBin != "",
			Command:         agyBin,
			CommandOverride: s.backends.commandOverride(backendAGY),
			SupportsImages:  true,
			AutoApprove:     s.backends != nil && s.backends.autoApprove(backendAGY),
			Protocol:        "acp/1",
		},
		{
			ID:              backendDSH,
			Name:            "DSH",
			Description:     "DeepSeek Harness (ACP)",
			Available:       dshBin != "",
			Command:         dshBin,
			CommandOverride: s.backends.commandOverride(backendDSH),
			SupportsImages:  false,
			AutoApprove:     s.backends != nil && s.backends.autoApprove(backendDSH),
			Protocol:        "acp/1",
		},
	}
}

// backendForSessionPath determines which backend owns a session JSONL file.
// ACP sessions live in `<sessionsDir>/acp-<backend>/<id>.jsonl` and also carry
// `"backend"` in their first header line.
func backendForSessionPath(path string) string {
	if path == "" {
		return backendPiG
	}
	parent := filepath.Base(filepath.Dir(path))
	if strings.HasPrefix(parent, "acp-") {
		b := strings.TrimPrefix(parent, "acp-")
		if isValidBackendID(b) {
			return normalizeBackendID(b)
		}
	}
	f, err := os.Open(path)
	if err != nil {
		return backendPiG
	}
	defer f.Close()
	r := bufio.NewReaderSize(f, 4096)
	line, err := r.ReadBytes('\n')
	if err != nil && len(line) == 0 {
		return backendPiG
	}
	var hdr struct {
		Backend string `json:"backend"`
	}
	if json.Unmarshal(line, &hdr) == nil && hdr.Backend != "" {
		return normalizeBackendID(hdr.Backend)
	}
	return backendPiG
}

func acpSessionFilePath(sessionsDir, backend, id string) string {
	safe := strings.Map(func(r rune) rune {
		if (r >= 'a' && r <= 'z') || (r >= 'A' && r <= 'Z') ||
			(r >= '0' && r <= '9') || r == '-' || r == '_' {
			return r
		}
		return '_'
	}, id)
	if safe == "" {
		safe = "session"
	}
	return filepath.Join(sessionsDir, "acp-"+normalizeBackendID(backend), safe+".jsonl")
}
