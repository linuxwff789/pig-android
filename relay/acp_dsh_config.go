package main

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"sort"
	"strconv"
	"strings"
	"time"
)

type dshProviderView struct {
	ID          string   `json:"id"`
	DisplayName string   `json:"displayName"`
	API         string   `json:"api"`
	BaseURL     string   `json:"baseUrl"`
	APIKeyEnv   string   `json:"apiKeyEnv"`
	HasAPIKey   bool     `json:"hasApiKey"`
	Models      []string `json:"models"`
}

type dshPluginView struct {
	Name         string `json:"name"`
	Version      string `json:"version"`
	Source       string `json:"source"` // "local" | "npm"
	Path         string `json:"path,omitempty"`
	EnabledInACP bool   `json:"enabledInAcp"`
	EnabledInWeb bool   `json:"enabledInWeb"`
}

type dshMcpServerView struct {
	Name      string   `json:"name"`
	Transport string   `json:"transport"` // "streamable-http" | "stdio"
	URL       string   `json:"url,omitempty"`
	Command   string   `json:"command,omitempty"`
	Args      []string `json:"args,omitempty"`
	Enabled   bool     `json:"enabled"`
}

type dshEngineParamsView struct {
	SubagentMaxDepth     int    `json:"subagentMaxDepth"`
	MaxParallelToolCalls int    `json:"maxParallelToolCalls"`
	ShellTimeoutMs       int    `json:"shellTimeoutMs"`
	SearchProvider       string `json:"searchProvider"`
}

type dshPigProviderSummary struct {
	ID         string `json:"id"`
	BaseURL    string `json:"baseUrl"`
	API        string `json:"api"`
	ModelCount int    `json:"modelCount"`
}

type dshConfigSnapshot struct {
	Installed        bool                    `json:"installed"`
	Command          string                  `json:"command"`
	Version          string                  `json:"version"`
	NodeVersion      string                  `json:"nodeVersion"`
	DSHHome          string                  `json:"dshHome"`
	WebProviderCount int                     `json:"webProviderCount"`
	ACPProviderCount int                     `json:"acpProviderCount"`
	WebPluginCount   int                     `json:"webPluginCount"`
	ACPPluginCount   int                     `json:"acpPluginCount"`
	ProfilesInSync   bool                    `json:"profilesInSync"`
	DefaultProvider  string                  `json:"defaultProvider"`
	DefaultModel     string                  `json:"defaultModel"`
	DefaultReasoning string                  `json:"defaultReasoning"`
	Providers        []dshProviderView       `json:"providers"`
	Plugins          []dshPluginView         `json:"plugins"`
	McpServers       []dshMcpServerView      `json:"mcpServers"`
	EngineParams     dshEngineParamsView     `json:"engineParams"`
	AgentsMD         string                  `json:"agentsMd"`
	PigProviders     []dshPigProviderSummary `json:"pigProviders"`
	InitSteps        []string                `json:"initSteps,omitempty"`
}

var dshCoreBundles = map[string]bool{
	"@deepseek-ai/dsh-base":         true,
	"@deepseek-ai/dsh-web-app":      true,
	"@deepseek-ai/dsh-acp-app":      true,
	"@deepseek-ai/dsh-headless-app": true,
	"@deepseek-ai/dsh-tui-app":      true,
}

func dshHomeDir() string {
	if v := strings.TrimSpace(os.Getenv("DSH_HOME")); v != "" {
		return v
	}
	home, _ := os.UserHomeDir()
	return filepath.Join(home, ".dsh")
}

func dshProfilePatchPath(profile string) string {
	return filepath.Join(dshHomeDir(), "profiles", profile, "cordis.patch.yml")
}

func dshProfilePkgPath(profile string) string {
	return filepath.Join(dshHomeDir(), "profiles", profile, "package.json")
}

func findNodeAndDSHYaml() (nodeBin, yamlMod string) {
	home, _ := os.UserHomeDir()
	candidates := []string{
		"/data/data/com.termux/files/usr/opt/nodejs-24/bin/node",
		"/data/data/com.termux/files/usr/bin/node",
	}
	for _, p := range candidates {
		if st, err := os.Stat(p); err == nil && !st.IsDir() {
			nodeBin = p
			break
		}
	}
	if nodeBin == "" {
		if p, err := exec.LookPath("node"); err == nil {
			nodeBin = p
		}
	}
	yamlCandidates := []string{
		filepath.Join(home, "opt", "dsh-termux", "node_modules", "yaml"),
		filepath.Join(dshHomeDir(), "node_modules", "yaml"),
	}
	for _, p := range yamlCandidates {
		if st, err := os.Stat(p); err == nil && st.IsDir() {
			yamlMod = p
			break
		}
	}
	return nodeBin, yamlMod
}

func readDSHPatch(path string) ([]map[string]any, error) {
	raw, err := os.ReadFile(path)
	if err != nil {
		if os.IsNotExist(err) {
			return []map[string]any{}, nil
		}
		return nil, err
	}
	trimmed := strings.TrimSpace(string(raw))
	if trimmed == "" || trimmed == "[]" {
		return []map[string]any{}, nil
	}
	// Pure JSON (valid YAML 1.2) fast path — also keeps Go unit tests 100% hermetic.
	if strings.HasPrefix(trimmed, "[") {
		var out []map[string]any
		if err := json.Unmarshal([]byte(trimmed), &out); err == nil {
			if out == nil {
				return []map[string]any{}, nil
			}
			return out, nil
		}
	}
	// Strip comment-only files before invoking node.
	hasData := false
	for _, ln := range strings.Split(trimmed, "\n") {
		s := strings.TrimSpace(ln)
		if s != "" && !strings.HasPrefix(s, "#") && s != "[]" {
			hasData = true
			break
		}
	}
	if !hasData {
		return []map[string]any{}, nil
	}
	nodeBin, yamlMod := findNodeAndDSHYaml()
	if nodeBin == "" || yamlMod == "" {
		return nil, fmt.Errorf("cannot parse YAML %s: node/yaml module not found", filepath.Base(path))
	}
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	js := `const fs=require('fs'),y=require(process.argv[1]);const d=y.parse(fs.readFileSync(process.argv[2],'utf8'));process.stdout.write(JSON.stringify(Array.isArray(d)?d:[]));`
	cmd := exec.CommandContext(ctx, nodeBin, "-e", js, yamlMod, path)
	var stdout, stderr bytes.Buffer
	cmd.Stdout = &stdout
	cmd.Stderr = &stderr
	if err := cmd.Run(); err != nil {
		return nil, fmt.Errorf("parse %s: %v (%s)", filepath.Base(path), err, strings.TrimSpace(stderr.String()))
	}
	var out []map[string]any
	if err := json.Unmarshal(stdout.Bytes(), &out); err != nil {
		return nil, err
	}
	if out == nil {
		return []map[string]any{}, nil
	}
	return out, nil
}

func writeDSHPatch(path string, entries []map[string]any) error {
	if entries == nil {
		entries = []map[string]any{}
	}
	if err := os.MkdirAll(filepath.Dir(path), 0o700); err != nil {
		return err
	}
	if prev, err := os.ReadFile(path); err == nil && len(prev) > 0 {
		_ = os.WriteFile(path+".bak", prev, 0o600)
	}
	jsonBytes, err := json.MarshalIndent(entries, "", "  ")
	if err != nil {
		return err
	}
	outBytes := append(jsonBytes, '\n')
	nodeBin, yamlMod := findNodeAndDSHYaml()
	if nodeBin != "" && yamlMod != "" {
		ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
		defer cancel()
		js := `const y=require(process.argv[1]);let s='';process.stdin.on('data',c=>s+=c);process.stdin.on('end',()=>{const d=JSON.parse(s);process.stdout.write('# Managed by pig-android DSH settings\n'+(Array.isArray(d)&&d.length?y.stringify(d):'[]\n'));});`
		cmd := exec.CommandContext(ctx, nodeBin, "-e", js, yamlMod)
		cmd.Stdin = bytes.NewReader(jsonBytes)
		var stdout bytes.Buffer
		cmd.Stdout = &stdout
		if cmd.Run() == nil && stdout.Len() > 0 {
			outBytes = stdout.Bytes()
		}
	}
	tmp := path + ".tmp"
	if err := os.WriteFile(tmp, outBytes, 0o600); err != nil {
		return err
	}
	return os.Rename(tmp, path)
}

func findOrCreatePatchEntry(entries *[]map[string]any, id string) map[string]any {
	for _, e := range *entries {
		if strVal(e["id"]) == id {
			return e
		}
	}
	created := map[string]any{
		"id":     id,
		"config": map[string]any{},
	}
	*entries = append(*entries, created)
	return created
}

func ensureMap(m map[string]any, key string) map[string]any {
	if existing, ok := m[key].(map[string]any); ok && existing != nil {
		return existing
	}
	created := map[string]any{}
	m[key] = created
	return created
}

func strVal(v any) string {
	s, _ := v.(string)
	return s
}

func intVal(v any, fallback int) int {
	switch n := v.(type) {
	case float64:
		return int(n)
	case int:
		return n
	case int64:
		return int(n)
	case string:
		if parsed, err := strconv.Atoi(strings.TrimSpace(n)); err == nil {
			return parsed
		}
	}
	return fallback
}

func readDSHWrapperEnvValue(dshBin, envName string) string {
	if envName == "" {
		return ""
	}
	if v := strings.TrimSpace(os.Getenv(envName)); v != "" {
		return v
	}
	if dshBin == "" {
		return ""
	}
	raw, err := os.ReadFile(dshBin)
	if err != nil {
		return ""
	}
	prefix := "export " + envName + "="
	for _, line := range strings.Split(string(raw), "\n") {
		s := strings.TrimSpace(line)
		if strings.HasPrefix(s, prefix) {
			val := strings.TrimSpace(strings.TrimPrefix(s, prefix))
			val = strings.Trim(val, `"'`)
			return val
		}
	}
	return ""
}

func upsertDSHWrapperEnvValue(dshBin, envName, value string) bool {
	if dshBin == "" || envName == "" || value == "" {
		return false
	}
	raw, err := os.ReadFile(dshBin)
	if err != nil {
		return false
	}
	content := string(raw)
	if !strings.HasPrefix(content, "#!") || !strings.Contains(content, "exec ") {
		return false
	}
	escaped := "'" + strings.ReplaceAll(value, "'", `'\''`) + "'"
	newLine := "export " + envName + "=" + escaped
	lines := strings.Split(content, "\n")
	replaced := false
	prefix := "export " + envName + "="
	for i, line := range lines {
		if strings.HasPrefix(strings.TrimSpace(line), prefix) {
			lines[i] = newLine
			replaced = true
			break
		}
	}
	if !replaced {
		inserted := false
		for i, line := range lines {
			if strings.HasPrefix(strings.TrimSpace(line), "exec ") {
				lines = append(lines[:i], append([]string{newLine}, lines[i:]...)...)
				inserted = true
				break
			}
		}
		if !inserted {
			lines = append(lines, newLine)
		}
	}
	tmp := dshBin + ".tmp"
	if err := os.WriteFile(tmp, []byte(strings.Join(lines, "\n")), 0o700); err != nil {
		return false
	}
	return os.Rename(tmp, dshBin) == nil
}

func parseDSHProvidersFromEntries(entries []map[string]any, dshBin string) []dshProviderView {
	var providers []dshProviderView
	for _, e := range entries {
		if strVal(e["id"]) != "llm-pi-ai" {
			continue
		}
		cfg, _ := e["config"].(map[string]any)
		pmap, _ := cfg["providers"].(map[string]any)
		for pid, raw := range pmap {
			pm, _ := raw.(map[string]any)
			if pm == nil {
				continue
			}
			envName := strVal(pm["apiKeyEnv"])
			inlineKey := strings.TrimSpace(strVal(pm["apiKey"]))
			hasKey := inlineKey != "" || readDSHWrapperEnvValue(dshBin, envName) != ""
			var models []string
			if rawModels, ok := pm["models"].([]any); ok {
				for _, rm := range rawModels {
					switch m := rm.(type) {
					case string:
						if strings.TrimSpace(m) != "" {
							models = append(models, strings.TrimSpace(m))
						}
					case map[string]any:
						if id := strings.TrimSpace(strVal(m["id"])); id != "" {
							models = append(models, id)
						}
					}
				}
			}
			display := strings.TrimSpace(strVal(pm["displayName"]))
			if display == "" {
				display = pid
			}
			api := strings.TrimSpace(strVal(pm["api"]))
			if api == "" {
				api = "openai-completions"
			}
			providers = append(providers, dshProviderView{
				ID:          pid,
				DisplayName: display,
				API:         api,
				BaseURL:     strings.TrimSpace(strVal(pm["baseURL"])),
				APIKeyEnv:   envName,
				HasAPIKey:   hasKey,
				Models:      models,
			})
		}
	}
	sort.Slice(providers, func(i, j int) bool { return providers[i].ID < providers[j].ID })
	if providers == nil {
		providers = []dshProviderView{}
	}
	return providers
}

func parseDSHDefaultModel(entries []map[string]any) (provider, model, reasoning string) {
	for _, e := range entries {
		if strVal(e["id"]) != "agent-default-model" {
			continue
		}
		cfg, _ := e["config"].(map[string]any)
		if cfg == nil {
			continue
		}
		provider = strings.TrimSpace(strVal(cfg["provider"]))
		model = strings.TrimSpace(strVal(cfg["model"]))
		reasoning = strings.TrimSpace(strVal(cfg["reasoningEffort"]))
	}
	return
}

func parseDSHMcpServers(entries []map[string]any) []dshMcpServerView {
	var out []dshMcpServerView
	for _, e := range entries {
		if strVal(e["id"]) != "mcp-manager" {
			continue
		}
		cfg, _ := e["config"].(map[string]any)
		smap, _ := cfg["servers"].(map[string]any)
		for name, raw := range smap {
			sm, _ := raw.(map[string]any)
			if sm == nil {
				continue
			}
			enabled := true
			if b, ok := sm["enabled"].(bool); ok {
				enabled = b
			}
			transport := strings.TrimSpace(strVal(sm["transport"]))
			url := strings.TrimSpace(strVal(sm["url"]))
			cmd := strings.TrimSpace(strVal(sm["command"]))
			if transport == "" {
				if url != "" {
					transport = "streamable-http"
				} else {
					transport = "stdio"
				}
			}
			var args []string
			if rawArgs, ok := sm["args"].([]any); ok {
				for _, a := range rawArgs {
					if s, ok := a.(string); ok {
						args = append(args, s)
					}
				}
			}
			out = append(out, dshMcpServerView{
				Name:      name,
				Transport: transport,
				URL:       url,
				Command:   cmd,
				Args:      args,
				Enabled:   enabled,
			})
		}
	}
	sort.Slice(out, func(i, j int) bool { return out[i].Name < out[j].Name })
	if out == nil {
		out = []dshMcpServerView{}
	}
	return out
}

func parseDSHEngineParams(entries []map[string]any) dshEngineParamsView {
	params := dshEngineParamsView{
		SubagentMaxDepth:     2,
		MaxParallelToolCalls: 8,
		ShellTimeoutMs:       60000,
	}
	for _, e := range entries {
		cfg, _ := e["config"].(map[string]any)
		if cfg == nil {
			continue
		}
		switch strVal(e["id"]) {
		case "subagent":
			params.SubagentMaxDepth = intVal(cfg["maxDepth"], params.SubagentMaxDepth)
		case "agent-loop":
			params.MaxParallelToolCalls = intVal(cfg["maxParallelToolCalls"], params.MaxParallelToolCalls)
		case "bash-sandbox":
			params.ShellTimeoutMs = intVal(cfg["timeoutMs"], params.ShellTimeoutMs)
		case "web":
			params.SearchProvider = strings.TrimSpace(strVal(cfg["searchProvider"]))
		}
	}
	return params
}

type dshProfilePkg struct {
	Name         string            `json:"name"`
	Private      bool              `json:"private"`
	Dependencies map[string]string `json:"dependencies"`
	DSH          struct {
		Profile struct {
			Bundles []string `json:"bundles"`
		} `json:"profile"`
	} `json:"dsh"`
}

func readDSHProfilePkg(profile string) (*dshProfilePkg, map[string]any) {
	path := dshProfilePkgPath(profile)
	raw, err := os.ReadFile(path)
	if err != nil {
		pkg := &dshProfilePkg{
			Name:         "dsh-profile-" + profile,
			Private:      true,
			Dependencies: map[string]string{},
		}
		return pkg, map[string]any{
			"name":         pkg.Name,
			"private":      true,
			"dependencies": map[string]any{},
			"dsh":          map[string]any{"profile": map[string]any{"bundles": []any{}}},
		}
	}
	var pkg dshProfilePkg
	_ = json.Unmarshal(raw, &pkg)
	if pkg.Dependencies == nil {
		pkg.Dependencies = map[string]string{}
	}
	var doc map[string]any
	_ = json.Unmarshal(raw, &doc)
	if doc == nil {
		doc = map[string]any{}
	}
	return &pkg, doc
}

func writeDSHProfilePkg(profile string, doc map[string]any) error {
	path := dshProfilePkgPath(profile)
	if err := os.MkdirAll(filepath.Dir(path), 0o700); err != nil {
		return err
	}
	data, err := json.MarshalIndent(doc, "", "  ")
	if err != nil {
		return err
	}
	tmp := path + ".tmp"
	if err := os.WriteFile(tmp, append(data, '\n'), 0o600); err != nil {
		return err
	}
	return os.Rename(tmp, path)
}

func pkgHasUserPlugin(pkg *dshProfilePkg, name string) bool {
	if pkg == nil {
		return false
	}
	for _, b := range pkg.DSH.Profile.Bundles {
		if b == name {
			return true
		}
	}
	return false
}

func countUserPlugins(pkg *dshProfilePkg) int {
	if pkg == nil {
		return 0
	}
	n := 0
	for _, b := range pkg.DSH.Profile.Bundles {
		if !dshCoreBundles[b] {
			n++
		}
	}
	return n
}

func scanDSHPlugins() []dshPluginView {
	acpPkg, _ := readDSHProfilePkg("acp")
	webPkg, _ := readDSHProfilePkg("web")
	byName := map[string]*dshPluginView{}

	// 1) Scan ~/.dsh/plugins/*
	pluginsRoot := filepath.Join(dshHomeDir(), "plugins")
	if dirEntries, err := os.ReadDir(pluginsRoot); err == nil {
		for _, de := range dirEntries {
			if !de.IsDir() {
				continue
			}
			pdir := filepath.Join(pluginsRoot, de.Name())
			name := de.Name()
			ver := ""
			if raw, err := os.ReadFile(filepath.Join(pdir, "package.json")); err == nil {
				var meta struct {
					Name    string `json:"name"`
					Version string `json:"version"`
				}
				if json.Unmarshal(raw, &meta) == nil {
					if strings.TrimSpace(meta.Name) != "" {
						name = strings.TrimSpace(meta.Name)
					}
					ver = strings.TrimSpace(meta.Version)
				}
			}
			byName[name] = &dshPluginView{
				Name:         name,
				Version:      ver,
				Source:       "local",
				Path:         pdir,
				EnabledInACP: pkgHasUserPlugin(acpPkg, name),
				EnabledInWeb: pkgHasUserPlugin(webPkg, name),
			}
		}
	}

	// 2) Add any non-core bundles/dependencies declared in acp or web package.json.
	addFromPkg := func(pkg *dshProfilePkg) {
		if pkg == nil {
			return
		}
		for _, b := range pkg.DSH.Profile.Bundles {
			if dshCoreBundles[b] {
				continue
			}
			if _, ok := byName[b]; !ok {
				spec := pkg.Dependencies[b]
				src := "npm"
				p := ""
				if strings.HasPrefix(spec, "link:") || strings.HasPrefix(spec, "file:") {
					src = "local"
					p = strings.TrimPrefix(strings.TrimPrefix(spec, "link:"), "file:")
				}
				byName[b] = &dshPluginView{
					Name:         b,
					Version:      spec,
					Source:       src,
					Path:         p,
					EnabledInACP: pkgHasUserPlugin(acpPkg, b),
					EnabledInWeb: pkgHasUserPlugin(webPkg, b),
				}
			}
		}
		for dep, spec := range pkg.Dependencies {
			if dshCoreBundles[dep] {
				continue
			}
			if _, ok := byName[dep]; !ok {
				src := "npm"
				p := ""
				if strings.HasPrefix(spec, "link:") || strings.HasPrefix(spec, "file:") {
					src = "local"
					p = strings.TrimPrefix(strings.TrimPrefix(spec, "link:"), "file:")
				}
				byName[dep] = &dshPluginView{
					Name:         dep,
					Version:      spec,
					Source:       src,
					Path:         p,
					EnabledInACP: pkgHasUserPlugin(acpPkg, dep),
					EnabledInWeb: pkgHasUserPlugin(webPkg, dep),
				}
			}
		}
	}
	addFromPkg(acpPkg)
	addFromPkg(webPkg)

	out := make([]dshPluginView, 0, len(byName))
	for _, v := range byName {
		out = append(out, *v)
	}
	sort.Slice(out, func(i, j int) bool { return out[i].Name < out[j].Name })
	return out
}

func scanPigProvidersForImport() []dshPigProviderSummary {
	home, _ := os.UserHomeDir()
	cePath := filepath.Join(home, ".pig", "agent", "custom-endpoints.json")
	raw, err := os.ReadFile(cePath)
	if err != nil {
		return []dshPigProviderSummary{}
	}
	var doc struct {
		Providers map[string]struct {
			BaseURL string `json:"baseUrl"`
			API     string `json:"api"`
			Models  []any  `json:"models"`
		} `json:"providers"`
	}
	if json.Unmarshal(raw, &doc) != nil || len(doc.Providers) == 0 {
		return []dshPigProviderSummary{}
	}
	// Also count cached discovered models if custom-endpoints.cache.json exists.
	cacheCounts := map[string]int{}
	if craw, err := os.ReadFile(filepath.Join(home, ".pig", "agent", "custom-endpoints.cache.json")); err == nil {
		var cdoc map[string]any
		if json.Unmarshal(craw, &cdoc) == nil {
			if pmap, ok := cdoc["providers"].(map[string]any); ok {
				for k, v := range pmap {
					if vm, ok := v.(map[string]any); ok {
						if arr, ok := vm["models"].([]any); ok {
							cacheCounts[k] = len(arr)
						}
					}
				}
			}
		}
	}
	out := make([]dshPigProviderSummary, 0, len(doc.Providers))
	for id, p := range doc.Providers {
		cnt := len(p.Models)
		if cnt == 0 {
			cnt = cacheCounts[id]
		}
		out = append(out, dshPigProviderSummary{
			ID:         id,
			BaseURL:    strings.TrimSpace(p.BaseURL),
			API:        firstNonEmpty(strings.TrimSpace(p.API), "openai-completions"),
			ModelCount: cnt,
		})
	}
	sort.Slice(out, func(i, j int) bool { return out[i].ID < out[j].ID })
	return out
}

func (s *session) inspectDSHConfig() dshConfigSnapshot {
	dshBin, _ := s.resolveBackendCommand(backendDSH)
	snap := dshConfigSnapshot{
		Installed:   dshBin != "",
		Command:     dshBin,
		NodeVersion: detectDSHNodeVersion(),
		DSHHome:     dshHomeDir(),
		Providers:   []dshProviderView{},
		Plugins:     []dshPluginView{},
		McpServers:  []dshMcpServerView{},
	}
	if dshBin != "" {
		ctx, cancel := context.WithTimeout(context.Background(), 4*time.Second)
		cmd := exec.CommandContext(ctx, dshBin, "--version")
		if out, err := cmd.Output(); err == nil {
			snap.Version = strings.TrimSpace(string(out))
		}
		cancel()
	}

	acpEntries, _ := readDSHPatch(dshProfilePatchPath("acp"))
	webEntries, _ := readDSHPatch(dshProfilePatchPath("web"))
	acpProviders := parseDSHProvidersFromEntries(acpEntries, dshBin)
	webProviders := parseDSHProvidersFromEntries(webEntries, dshBin)
	snap.Providers = acpProviders
	snap.ACPProviderCount = len(acpProviders)
	snap.WebProviderCount = len(webProviders)
	snap.DefaultProvider, snap.DefaultModel, snap.DefaultReasoning = parseDSHDefaultModel(acpEntries)
	snap.McpServers = parseDSHMcpServers(acpEntries)
	snap.EngineParams = parseDSHEngineParams(acpEntries)

	acpPkg, _ := readDSHProfilePkg("acp")
	webPkg, _ := readDSHProfilePkg("web")
	snap.ACPPluginCount = countUserPlugins(acpPkg)
	snap.WebPluginCount = countUserPlugins(webPkg)
	snap.Plugins = scanDSHPlugins()

	// Check if provider IDs and user plugin sets match between acp and web.
	inSync := len(acpProviders) == len(webProviders) && snap.ACPPluginCount == snap.WebPluginCount
	if inSync {
		for i := range acpProviders {
			if acpProviders[i].ID != webProviders[i].ID || len(acpProviders[i].Models) != len(webProviders[i].Models) {
				inSync = false
				break
			}
		}
	}
	if inSync {
		for _, pl := range snap.Plugins {
			if pl.EnabledInACP != pl.EnabledInWeb {
				inSync = false
				break
			}
		}
	}
	snap.ProfilesInSync = inSync

	if raw, err := os.ReadFile(filepath.Join(dshHomeDir(), "AGENTS.md")); err == nil {
		snap.AgentsMD = string(raw)
	}
	snap.PigProviders = scanPigProvidersForImport()
	return snap
}

func setPluginInProfile(profile, name, spec string, enabled bool) error {
	pkg, doc := readDSHProfilePkg(profile)
	deps := ensureMap(doc, "dependencies")
	dshObj := ensureMap(doc, "dsh")
	profObj := ensureMap(dshObj, "profile")

	bundles := []string{}
	for _, b := range pkg.DSH.Profile.Bundles {
		if b != name {
			bundles = append(bundles, b)
		}
	}
	if enabled {
		bundles = append(bundles, name)
		if spec != "" {
			deps[name] = spec
		} else if _, exists := deps[name]; !exists {
			localDir := filepath.Join(dshHomeDir(), "plugins", name)
			if st, err := os.Stat(localDir); err == nil && st.IsDir() {
				deps[name] = "link:" + localDir
			}
		}
	} else {
		delete(deps, name)
	}
	rawBundles := make([]any, 0, len(bundles))
	for _, b := range bundles {
		rawBundles = append(rawBundles, b)
	}
	profObj["bundles"] = rawBundles
	return writeDSHProfilePkg(profile, doc)
}

func (s *session) invalidateDSHAfterConfigChange() {
	s.acpPoolMu.Lock()
	delete(s.acpMeta, backendDSH)
	s.saveACPMetaCacheLocked()
	s.acpPoolMu.Unlock()
	if !s.hasBusyBackendAgent(backendDSH) {
		s.resetACPClient(backendDSH)
	}
}

func (s *session) handleDSHConfig(id any, action string, payload json.RawMessage) {
	action = strings.TrimSpace(strings.ToLower(action))
	if action == "" {
		action = "status"
	}
	dshBin, _ := s.resolveBackendCommand(backendDSH)

	sendRespWithSteps := func(ok bool, msg, errMsg string, models []string, steps []string) {
		snap := s.inspectDSHConfig()
		if len(steps) > 0 {
			snap.InitSteps = steps
		}
		resp := frame{
			"type":    "relay_dsh_config",
			"id":      id,
			"action":  action,
			"ok":      ok,
			"message": msg,
			"config":  snap,
		}
		if errMsg != "" {
			resp["error"] = errMsg
		}
		if models != nil {
			resp["models"] = models
		}
		_ = s.send(resp)
	}
	sendResp := func(ok bool, msg, errMsg string, models []string) {
		sendRespWithSteps(ok, msg, errMsg, models, nil)
	}

	switch action {
	case "status":
		sendResp(true, "", "", nil)

	case "install", "init", "update", "reinstall":
		steps, err := s.runDSHInstallAction(action == "reinstall")
		if err != nil {
			sendRespWithSteps(false, "", "DSH 安装/初始化失败: "+err.Error(), nil, steps)
			return
		}
		label := "DSH 安装与初始化完成"
		if action == "update" {
			label = "DSH 已更新至官方最新版"
		} else if action == "reinstall" {
			label = "DSH 全新重装与初始化完成"
		}
		sendRespWithSteps(true, label, "", nil, steps)

	case "sync_from_web":
		webEntries, err := readDSHPatch(dshProfilePatchPath("web"))
		if err != nil {
			sendResp(false, "", "读取 web 配置失败: "+err.Error(), nil)
			return
		}
		filtered := make([]map[string]any, 0, len(webEntries))
		for _, e := range webEntries {
			if strVal(e["id"]) == "ui-settings-general" {
				continue
			}
			filtered = append(filtered, e)
		}
		if err := writeDSHPatch(dshProfilePatchPath("acp"), filtered); err != nil {
			sendResp(false, "", "写入 acp 配置失败: "+err.Error(), nil)
			return
		}
		// Sync user plugins from web package.json into acp package.json.
		webPkg, _ := readDSHProfilePkg("web")
		for _, b := range webPkg.DSH.Profile.Bundles {
			if dshCoreBundles[b] {
				continue
			}
			_ = setPluginInProfile("acp", b, webPkg.Dependencies[b], true)
		}
		s.invalidateDSHAfterConfigChange()
		sendResp(true, "已将 Web Profile 的供应商、参数与插件同步到 ACP", "", nil)

	case "sync_to_web":
		acpEntries, err := readDSHPatch(dshProfilePatchPath("acp"))
		if err != nil {
			sendResp(false, "", "读取 acp 配置失败: "+err.Error(), nil)
			return
		}
		webEntries, _ := readDSHPatch(dshProfilePatchPath("web"))
		merged := make([]map[string]any, 0, len(acpEntries)+1)
		for _, e := range webEntries {
			if strVal(e["id"]) == "ui-settings-general" {
				merged = append(merged, e)
			}
		}
		for _, e := range acpEntries {
			if strVal(e["id"]) == "ui-settings-general" {
				continue
			}
			merged = append(merged, e)
		}
		if err := writeDSHPatch(dshProfilePatchPath("web"), merged); err != nil {
			sendResp(false, "", "写入 web 配置失败: "+err.Error(), nil)
			return
		}
		acpPkg, _ := readDSHProfilePkg("acp")
		for _, b := range acpPkg.DSH.Profile.Bundles {
			if dshCoreBundles[b] {
				continue
			}
			_ = setPluginInProfile("web", b, acpPkg.Dependencies[b], true)
		}
		sendResp(true, "已将 ACP 配置同步到 Web Profile", "", nil)

	case "save_provider":
		var req struct {
			ID          string   `json:"id"`
			DisplayName string   `json:"displayName"`
			API         string   `json:"api"`
			BaseURL     string   `json:"baseUrl"`
			APIKeyEnv   string   `json:"apiKeyEnv"`
			APIKey      string   `json:"apiKey"`
			Models      []string `json:"models"`
			SyncWeb     bool     `json:"syncWeb"`
		}
		if err := json.Unmarshal(payload, &req); err != nil {
			sendResp(false, "", "参数格式错误: "+err.Error(), nil)
			return
		}
		pid := strings.TrimSpace(req.ID)
		if pid == "" {
			sendResp(false, "", "供应商 ID 不能为空", nil)
			return
		}
		if strings.TrimSpace(req.BaseURL) == "" {
			sendResp(false, "", "Base URL 不能为空", nil)
			return
		}
		display := firstNonEmpty(strings.TrimSpace(req.DisplayName), pid)
		api := firstNonEmpty(strings.TrimSpace(req.API), "openai-completions")
		envName := strings.TrimSpace(req.APIKeyEnv)
		inlineKey := ""
		if strings.TrimSpace(req.APIKey) != "" {
			if envName == "" {
				envName = strings.ToUpper(strings.NewReplacer("-", "_", ".", "_", " ", "_").Replace(pid)) + "_API_KEY"
			}
			if !upsertDSHWrapperEnvValue(dshBin, envName, strings.TrimSpace(req.APIKey)) {
				inlineKey = strings.TrimSpace(req.APIKey)
			}
		}

		applyToProfile := func(prof string) error {
			entries, err := readDSHPatch(dshProfilePatchPath(prof))
			if err != nil {
				return err
			}
			entry := findOrCreatePatchEntry(&entries, "llm-pi-ai")
			cfg := ensureMap(entry, "config")
			pmap := ensureMap(cfg, "providers")
			existing, _ := pmap[pid].(map[string]any)
			existingModels := map[string]map[string]any{}
			if existing != nil {
				if arr, ok := existing["models"].([]any); ok {
					for _, rm := range arr {
						if mm, ok := rm.(map[string]any); ok {
							if mid := strVal(mm["id"]); mid != "" {
								existingModels[mid] = mm
							}
						}
					}
				}
			}
			modelObjs := make([]any, 0, len(req.Models))
			seen := map[string]bool{}
			for _, m := range req.Models {
				mid := strings.TrimSpace(m)
				if mid == "" || seen[mid] {
					continue
				}
				seen[mid] = true
				if prev, ok := existingModels[mid]; ok {
					modelObjs = append(modelObjs, prev)
				} else {
					modelObjs = append(modelObjs, map[string]any{
						"id":            mid,
						"name":          mid,
						"contextWindow": 128000,
						"maxTokens":     16384,
						"input":         []any{"text"},
					})
				}
			}
			pobj := map[string]any{
				"displayName":  display,
				"api":          api,
				"baseURL":      strings.TrimSpace(req.BaseURL),
				"defaultInput": []any{"text"},
				"models":       modelObjs,
			}
			if envName != "" && inlineKey == "" {
				pobj["apiKeyEnv"] = envName
			} else if inlineKey != "" {
				pobj["apiKey"] = inlineKey
			} else if existing != nil && strVal(existing["apiKey"]) != "" {
				pobj["apiKey"] = existing["apiKey"]
			} else if existing != nil && strVal(existing["apiKeyEnv"]) != "" {
				pobj["apiKeyEnv"] = existing["apiKeyEnv"]
			}
			pmap[pid] = pobj
			return writeDSHPatch(dshProfilePatchPath(prof), entries)
		}
		if err := applyToProfile("acp"); err != nil {
			sendResp(false, "", "保存供应商失败: "+err.Error(), nil)
			return
		}
		if req.SyncWeb {
			_ = applyToProfile("web")
		}
		s.invalidateDSHAfterConfigChange()
		sendResp(true, fmt.Sprintf("已保存供应商 %s（%d 个模型）", pid, len(req.Models)), "", nil)

	case "delete_provider":
		var req struct {
			ID      string `json:"id"`
			SyncWeb bool   `json:"syncWeb"`
		}
		if err := json.Unmarshal(payload, &req); err != nil || strings.TrimSpace(req.ID) == "" {
			sendResp(false, "", "请指定要删除的供应商 ID", nil)
			return
		}
		pid := strings.TrimSpace(req.ID)
		delFrom := func(prof string) error {
			entries, err := readDSHPatch(dshProfilePatchPath(prof))
			if err != nil {
				return err
			}
			for _, e := range entries {
				if strVal(e["id"]) == "llm-pi-ai" {
					if cfg, ok := e["config"].(map[string]any); ok {
						if pmap, ok := cfg["providers"].(map[string]any); ok {
							delete(pmap, pid)
						}
					}
				}
			}
			return writeDSHPatch(dshProfilePatchPath(prof), entries)
		}
		if err := delFrom("acp"); err != nil {
			sendResp(false, "", "删除供应商失败: "+err.Error(), nil)
			return
		}
		if req.SyncWeb {
			_ = delFrom("web")
		}
		s.invalidateDSHAfterConfigChange()
		sendResp(true, "已删除供应商 "+pid, "", nil)

	case "fetch_models":
		var req struct {
			BaseURL   string `json:"baseUrl"`
			APIKey    string `json:"apiKey"`
			APIKeyEnv string `json:"apiKeyEnv"`
		}
		if err := json.Unmarshal(payload, &req); err != nil || strings.TrimSpace(req.BaseURL) == "" {
			sendResp(false, "", "请先填写 Base URL", nil)
			return
		}
		key := strings.TrimSpace(req.APIKey)
		if key == "" && strings.TrimSpace(req.APIKeyEnv) != "" {
			key = readDSHWrapperEnvValue(dshBin, strings.TrimSpace(req.APIKeyEnv))
		}
		models, err := fetchRemoteOpenAIModels(strings.TrimSpace(req.BaseURL), key)
		if err != nil {
			sendResp(false, "", "拉取模型失败: "+err.Error(), nil)
			return
		}
		sendResp(true, fmt.Sprintf("已拉取 %d 个模型", len(models)), "", models)

	case "import_from_pig":
		var req struct {
			ProviderID string `json:"providerId"`
			SyncWeb    bool   `json:"syncWeb"`
		}
		_ = json.Unmarshal(payload, &req)
		imported, err := s.importPigProvidersToDSH(strings.TrimSpace(req.ProviderID), req.SyncWeb, dshBin)
		if err != nil {
			sendResp(false, "", "从 PiG 导入失败: "+err.Error(), nil)
			return
		}
		s.invalidateDSHAfterConfigChange()
		sendResp(true, fmt.Sprintf("已从 PiG 导入 %d 个供应商到 DSH", imported), "", nil)

	case "set_default_model":
		var req struct {
			Provider        string `json:"provider"`
			Model           string `json:"model"`
			ReasoningEffort string `json:"reasoningEffort"`
			SyncWeb         bool   `json:"syncWeb"`
		}
		if err := json.Unmarshal(payload, &req); err != nil || strings.TrimSpace(req.Model) == "" {
			sendResp(false, "", "默认模型不能为空", nil)
			return
		}
		applyDef := func(prof string) error {
			entries, err := readDSHPatch(dshProfilePatchPath(prof))
			if err != nil {
				return err
			}
			entry := findOrCreatePatchEntry(&entries, "agent-default-model")
			cfg := ensureMap(entry, "config")
			if strings.TrimSpace(req.Provider) != "" {
				cfg["provider"] = strings.TrimSpace(req.Provider)
			}
			cfg["model"] = strings.TrimSpace(req.Model)
			if strings.TrimSpace(req.ReasoningEffort) != "" {
				cfg["reasoningEffort"] = strings.TrimSpace(req.ReasoningEffort)
			}
			return writeDSHPatch(dshProfilePatchPath(prof), entries)
		}
		if err := applyDef("acp"); err != nil {
			sendResp(false, "", "保存默认模型失败: "+err.Error(), nil)
			return
		}
		if req.SyncWeb {
			_ = applyDef("web")
		}
		s.invalidateDSHAfterConfigChange()
		sendResp(true, "已更新 DSH 默认模型", "", nil)

	case "toggle_plugin":
		var req struct {
			Name    string `json:"name"`
			Enabled bool   `json:"enabled"`
			SyncWeb bool   `json:"syncWeb"`
		}
		if err := json.Unmarshal(payload, &req); err != nil || strings.TrimSpace(req.Name) == "" {
			sendResp(false, "", "插件名不能为空", nil)
			return
		}
		name := strings.TrimSpace(req.Name)
		webPkg, _ := readDSHProfilePkg("web")
		spec := webPkg.Dependencies[name]
		if err := setPluginInProfile("acp", name, spec, req.Enabled); err != nil {
			sendResp(false, "", "更新插件失败: "+err.Error(), nil)
			return
		}
		if req.SyncWeb {
			_ = setPluginInProfile("web", name, spec, req.Enabled)
		}
		s.invalidateDSHAfterConfigChange()
		verb := "禁用"
		if req.Enabled {
			verb = "启用"
		}
		sendResp(true, fmt.Sprintf("已在 ACP %s插件 %s", verb, name), "", nil)

	case "install_plugin":
		var req struct {
			Spec string `json:"spec"`
		}
		if err := json.Unmarshal(payload, &req); err != nil || strings.TrimSpace(req.Spec) == "" {
			sendResp(false, "", "请输入插件包名或本地路径", nil)
			return
		}
		if dshBin == "" {
			sendResp(false, "", "未检测到 dsh-termux 命令", nil)
			return
		}
		ctx, cancel := context.WithTimeout(context.Background(), 90*time.Second)
		defer cancel()
		cmd := exec.CommandContext(ctx, dshBin, "plugin", "--profile", "acp", "add", strings.TrimSpace(req.Spec))
		cmd.Dir = s.cwd
		out, err := cmd.CombinedOutput()
		if err != nil {
			sendResp(false, "", fmt.Sprintf("安装插件失败: %v (%s)", err, strings.TrimSpace(string(out))), nil)
			return
		}
		s.invalidateDSHAfterConfigChange()
		sendResp(true, "已安装插件 "+strings.TrimSpace(req.Spec), "", nil)

	case "remove_plugin":
		var req struct {
			Name    string `json:"name"`
			SyncWeb bool   `json:"syncWeb"`
		}
		if err := json.Unmarshal(payload, &req); err != nil || strings.TrimSpace(req.Name) == "" {
			sendResp(false, "", "插件名不能为空", nil)
			return
		}
		name := strings.TrimSpace(req.Name)
		_ = setPluginInProfile("acp", name, "", false)
		if req.SyncWeb {
			_ = setPluginInProfile("web", name, "", false)
		}
		s.invalidateDSHAfterConfigChange()
		sendResp(true, "已从配置移除插件 "+name, "", nil)

	case "save_mcp":
		var req struct {
			Name      string   `json:"name"`
			Transport string   `json:"transport"`
			URL       string   `json:"url"`
			Command   string   `json:"command"`
			Args      []string `json:"args"`
			Enabled   bool     `json:"enabled"`
			SyncWeb   bool     `json:"syncWeb"`
		}
		if err := json.Unmarshal(payload, &req); err != nil || strings.TrimSpace(req.Name) == "" {
			sendResp(false, "", "MCP 服务器名称不能为空", nil)
			return
		}
		name := strings.TrimSpace(req.Name)
		transport := firstNonEmpty(strings.TrimSpace(req.Transport), "streamable-http")
		applyMcp := func(prof string) error {
			entries, err := readDSHPatch(dshProfilePatchPath(prof))
			if err != nil {
				return err
			}
			entry := findOrCreatePatchEntry(&entries, "mcp-manager")
			cfg := ensureMap(entry, "config")
			servers := ensureMap(cfg, "servers")
			obj := map[string]any{
				"enabled":   req.Enabled,
				"transport": transport,
			}
			if transport == "streamable-http" {
				obj["url"] = strings.TrimSpace(req.URL)
			} else {
				obj["command"] = strings.TrimSpace(req.Command)
				rawArgs := make([]any, 0, len(req.Args))
				for _, a := range req.Args {
					if strings.TrimSpace(a) != "" {
						rawArgs = append(rawArgs, a)
					}
				}
				obj["args"] = rawArgs
			}
			servers[name] = obj
			return writeDSHPatch(dshProfilePatchPath(prof), entries)
		}
		if err := applyMcp("acp"); err != nil {
			sendResp(false, "", "保存 MCP 失败: "+err.Error(), nil)
			return
		}
		if req.SyncWeb {
			_ = applyMcp("web")
		}
		s.invalidateDSHAfterConfigChange()
		sendResp(true, "已保存 MCP 服务器 "+name, "", nil)

	case "delete_mcp":
		var req struct {
			Name    string `json:"name"`
			SyncWeb bool   `json:"syncWeb"`
		}
		if err := json.Unmarshal(payload, &req); err != nil || strings.TrimSpace(req.Name) == "" {
			sendResp(false, "", "请指定要删除的 MCP 名称", nil)
			return
		}
		name := strings.TrimSpace(req.Name)
		delMcp := func(prof string) error {
			entries, err := readDSHPatch(dshProfilePatchPath(prof))
			if err != nil {
				return err
			}
			for _, e := range entries {
				if strVal(e["id"]) == "mcp-manager" {
					if cfg, ok := e["config"].(map[string]any); ok {
						if servers, ok := cfg["servers"].(map[string]any); ok {
							delete(servers, name)
						}
					}
				}
			}
			return writeDSHPatch(dshProfilePatchPath(prof), entries)
		}
		if err := delMcp("acp"); err != nil {
			sendResp(false, "", "删除 MCP 失败: "+err.Error(), nil)
			return
		}
		if req.SyncWeb {
			_ = delMcp("web")
		}
		s.invalidateDSHAfterConfigChange()
		sendResp(true, "已删除 MCP 服务器 "+name, "", nil)

	case "import_mcp_json":
		var req struct {
			RawJSON string `json:"rawJson"`
			SyncWeb bool   `json:"syncWeb"`
		}
		if err := json.Unmarshal(payload, &req); err != nil || strings.TrimSpace(req.RawJSON) == "" {
			sendResp(false, "", "请粘贴有效的 MCP JSON", nil)
			return
		}
		var doc map[string]any
		if err := json.Unmarshal([]byte(req.RawJSON), &doc); err != nil {
			sendResp(false, "", "JSON 解析失败: "+err.Error(), nil)
			return
		}
		root := doc
		if m, ok := doc["mcpServers"].(map[string]any); ok {
			root = m
		} else if m, ok := doc["servers"].(map[string]any); ok {
			root = m
		}
		imported := 0
		applyImport := func(prof string) error {
			entries, err := readDSHPatch(dshProfilePatchPath(prof))
			if err != nil {
				return err
			}
			entry := findOrCreatePatchEntry(&entries, "mcp-manager")
			cfg := ensureMap(entry, "config")
			servers := ensureMap(cfg, "servers")
			for name, raw := range root {
				sm, ok := raw.(map[string]any)
				if !ok || strings.TrimSpace(name) == "" {
					continue
				}
				obj := map[string]any{"enabled": true}
				if u := strings.TrimSpace(strVal(sm["url"])); u != "" {
					obj["transport"] = "streamable-http"
					obj["url"] = u
				} else if c := strings.TrimSpace(strVal(sm["command"])); c != "" {
					obj["transport"] = "stdio"
					obj["command"] = c
					if args, ok := sm["args"].([]any); ok {
						obj["args"] = args
					}
				} else {
					continue
				}
				servers[name] = obj
				if prof == "acp" {
					imported++
				}
			}
			return writeDSHPatch(dshProfilePatchPath(prof), entries)
		}
		if err := applyImport("acp"); err != nil {
			sendResp(false, "", "导入 MCP 失败: "+err.Error(), nil)
			return
		}
		if imported == 0 {
			sendResp(false, "", "未在 JSON 中找到有效的 url 或 command MCP 条目", nil)
			return
		}
		if req.SyncWeb {
			_ = applyImport("web")
		}
		s.invalidateDSHAfterConfigChange()
		sendResp(true, fmt.Sprintf("已导入 %d 个 MCP 服务器", imported), "", nil)

	case "save_engine_params":
		var req struct {
			SubagentMaxDepth     int    `json:"subagentMaxDepth"`
			MaxParallelToolCalls int    `json:"maxParallelToolCalls"`
			ShellTimeoutMs       int    `json:"shellTimeoutMs"`
			SearchProvider       string `json:"searchProvider"`
			SyncWeb              bool   `json:"syncWeb"`
		}
		if err := json.Unmarshal(payload, &req); err != nil {
			sendResp(false, "", "引擎参数格式错误: "+err.Error(), nil)
			return
		}
		if req.SubagentMaxDepth < 0 {
			req.SubagentMaxDepth = 0
		}
		if req.MaxParallelToolCalls < 1 {
			req.MaxParallelToolCalls = 1
		}
		if req.ShellTimeoutMs < 5000 {
			req.ShellTimeoutMs = 5000
		}
		applyParams := func(prof string) error {
			entries, err := readDSHPatch(dshProfilePatchPath(prof))
			if err != nil {
				return err
			}
			subCfg := ensureMap(findOrCreatePatchEntry(&entries, "subagent"), "config")
			subCfg["maxDepth"] = req.SubagentMaxDepth
			loopCfg := ensureMap(findOrCreatePatchEntry(&entries, "agent-loop"), "config")
			loopCfg["maxParallelToolCalls"] = req.MaxParallelToolCalls
			bashCfg := ensureMap(findOrCreatePatchEntry(&entries, "bash-sandbox"), "config")
			bashCfg["timeoutMs"] = req.ShellTimeoutMs
			if strings.TrimSpace(req.SearchProvider) != "" {
				webCfg := ensureMap(findOrCreatePatchEntry(&entries, "web"), "config")
				webCfg["searchProvider"] = strings.TrimSpace(req.SearchProvider)
			}
			return writeDSHPatch(dshProfilePatchPath(prof), entries)
		}
		if err := applyParams("acp"); err != nil {
			sendResp(false, "", "保存引擎参数失败: "+err.Error(), nil)
			return
		}
		if req.SyncWeb {
			_ = applyParams("web")
		}
		s.invalidateDSHAfterConfigChange()
		sendResp(true, "已保存 DSH 引擎运行参数", "", nil)

	case "save_agents_md":
		var req struct {
			Content string `json:"content"`
		}
		if err := json.Unmarshal(payload, &req); err != nil {
			sendResp(false, "", "参数错误: "+err.Error(), nil)
			return
		}
		target := filepath.Join(dshHomeDir(), "AGENTS.md")
		if err := os.MkdirAll(filepath.Dir(target), 0o700); err != nil {
			sendResp(false, "", err.Error(), nil)
			return
		}
		tmp := target + ".tmp"
		if err := os.WriteFile(tmp, []byte(req.Content), 0o600); err != nil {
			sendResp(false, "", "写入 AGENTS.md 失败: "+err.Error(), nil)
			return
		}
		if err := os.Rename(tmp, target); err != nil {
			sendResp(false, "", "保存 AGENTS.md 失败: "+err.Error(), nil)
			return
		}
		sendResp(true, "已保存全局指令 AGENTS.md", "", nil)

	default:
		sendResp(false, "", "未知的 DSH 配置操作: "+action, nil)
	}
}

func fetchRemoteOpenAIModels(baseURL, apiKey string) ([]string, error) {
	url := strings.TrimRight(baseURL, "/") + "/models"
	var body []byte
	var err error

	// On Android Termux, CGO_ENABLED=0 Go binaries lack /etc/resolv.conf and
	// pure-Go DNS falls back to [::1]:53 (connection refused). Prefer curl
	// (which uses Android Bionic DNS) when available, falling back to Go HTTP.
	if curlBin, cerr := exec.LookPath("curl"); cerr == nil {
		ctx, cancel := context.WithTimeout(context.Background(), 15*time.Second)
		defer cancel()
		args := []string{"-fsSL", "--max-time", "12"}
		if apiKey != "" {
			args = append(args, "-H", "Authorization: Bearer "+apiKey)
		}
		args = append(args, url)
		cmd := exec.CommandContext(ctx, curlBin, args...)
		var stdout, stderr bytes.Buffer
		cmd.Stdout = &stdout
		cmd.Stderr = &stderr
		if runErr := cmd.Run(); runErr == nil && stdout.Len() > 0 {
			body = stdout.Bytes()
		} else {
			err = fmt.Errorf("%v (%s)", runErr, strings.TrimSpace(stderr.String()))
		}
	}

	if len(body) == 0 {
		ctx, cancel := context.WithTimeout(context.Background(), 12*time.Second)
		defer cancel()
		req, reqErr := http.NewRequestWithContext(ctx, http.MethodGet, url, nil)
		if reqErr != nil {
			return nil, reqErr
		}
		if apiKey != "" {
			req.Header.Set("Authorization", "Bearer "+apiKey)
		}
		resp, doErr := http.DefaultClient.Do(req)
		if doErr != nil {
			if err != nil {
				return nil, err
			}
			return nil, doErr
		}
		defer resp.Body.Close()
		body, err = io.ReadAll(io.LimitReader(resp.Body, 4<<20))
		if err != nil {
			return nil, err
		}
		if resp.StatusCode >= 400 {
			return nil, fmt.Errorf("HTTP %d: %s", resp.StatusCode, strings.TrimSpace(string(body)))
		}
	}
	var doc struct {
		Data []struct {
			ID string `json:"id"`
		} `json:"data"`
	}
	if err := json.Unmarshal(body, &doc); err != nil {
		return nil, err
	}
	out := make([]string, 0, len(doc.Data))
	seen := map[string]bool{}
	for _, item := range doc.Data {
		id := strings.TrimSpace(item.ID)
		if id != "" && !seen[id] {
			seen[id] = true
			out = append(out, id)
		}
	}
	sort.Strings(out)
	return out, nil
}

func (s *session) importPigProvidersToDSH(filterID string, syncWeb bool, dshBin string) (int, error) {
	home, _ := os.UserHomeDir()
	cePath := filepath.Join(home, ".pig", "agent", "custom-endpoints.json")
	raw, err := os.ReadFile(cePath)
	if err != nil {
		return 0, fmt.Errorf("未找到 PiG 供应商配置 %s", cePath)
	}
	var doc struct {
		Providers map[string]struct {
			BaseURL string `json:"baseUrl"`
			API     string `json:"api"`
			APIKey  string `json:"apiKey"`
			Models  []any  `json:"models"`
		} `json:"providers"`
	}
	if err := json.Unmarshal(raw, &doc); err != nil || len(doc.Providers) == 0 {
		return 0, fmt.Errorf("PiG 供应商配置为空")
	}
	cachedModels := map[string][]string{}
	if craw, err := os.ReadFile(filepath.Join(home, ".pig", "agent", "custom-endpoints.cache.json")); err == nil {
		var cdoc map[string]any
		if json.Unmarshal(craw, &cdoc) == nil {
			if pmap, ok := cdoc["providers"].(map[string]any); ok {
				for k, v := range pmap {
					if vm, ok := v.(map[string]any); ok {
						if arr, ok := vm["models"].([]any); ok {
							for _, item := range arr {
								switch m := item.(type) {
								case string:
									if strings.TrimSpace(m) != "" {
										cachedModels[k] = append(cachedModels[k], strings.TrimSpace(m))
									}
								case map[string]any:
									if mid := strings.TrimSpace(strVal(m["id"])); mid != "" {
										cachedModels[k] = append(cachedModels[k], mid)
									}
								}
							}
						}
					}
				}
			}
		}
	}

	imported := 0
	applyTo := func(prof string) error {
		entries, err := readDSHPatch(dshProfilePatchPath(prof))
		if err != nil {
			return err
		}
		entry := findOrCreatePatchEntry(&entries, "llm-pi-ai")
		cfg := ensureMap(entry, "config")
		pmap := ensureMap(cfg, "providers")
		for pid, p := range doc.Providers {
			if filterID != "" && pid != filterID {
				continue
			}
			if strings.TrimSpace(p.BaseURL) == "" {
				continue
			}
			var modelIDs []string
			for _, item := range p.Models {
				switch m := item.(type) {
				case string:
					if strings.TrimSpace(m) != "" {
						modelIDs = append(modelIDs, strings.TrimSpace(m))
					}
				case map[string]any:
					if mid := strings.TrimSpace(strVal(m["id"])); mid != "" {
						modelIDs = append(modelIDs, mid)
					}
				}
			}
			if len(modelIDs) == 0 {
				modelIDs = cachedModels[pid]
			}
			modelObjs := make([]any, 0, len(modelIDs))
			for _, mid := range modelIDs {
				modelObjs = append(modelObjs, map[string]any{
					"id":            mid,
					"name":          mid,
					"contextWindow": 128000,
					"maxTokens":     16384,
					"input":         []any{"text"},
				})
			}
			envName := strings.ToUpper(strings.NewReplacer("-", "_", ".", "_", " ", "_").Replace(pid)) + "_API_KEY"
			pobj := map[string]any{
				"displayName":  pid,
				"api":          firstNonEmpty(strings.TrimSpace(p.API), "openai-completions"),
				"baseURL":      strings.TrimSpace(p.BaseURL),
				"defaultInput": []any{"text"},
				"models":       modelObjs,
			}
			if key := strings.TrimSpace(p.APIKey); key != "" {
				if upsertDSHWrapperEnvValue(dshBin, envName, key) {
					pobj["apiKeyEnv"] = envName
				} else {
					pobj["apiKey"] = key
				}
			}
			pmap[pid] = pobj
			if prof == "acp" {
				imported++
			}
		}
		return writeDSHPatch(dshProfilePatchPath(prof), entries)
	}
	if err := applyTo("acp"); err != nil {
		return 0, err
	}
	if imported == 0 {
		return 0, fmt.Errorf("未找到匹配的 PiG 供应商")
	}
	if syncWeb {
		_ = applyTo("web")
	}
	return imported, nil
}
