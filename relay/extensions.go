package main

import (
	"context"
	"encoding/json"
	"fmt"
	"io"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"sort"
	"strings"
	"sync"
	"time"
)

// extResource is one row of `pig status --json` resources.items[], decorated
// with the two facts the app needs to decide what it may offer: whether the
// entry ships inside the relay (so it cannot be deleted) and whether its
// directory belongs to pig (so deleting it does not touch a source checkout).
type extResource struct {
	Kind      string `json:"kind"`
	Name      string `json:"name"`
	Path      string `json:"path"`
	Scope     string `json:"scope"`
	Origin    string `json:"origin"`
	Source    string `json:"source"`
	Enabled   bool   `json:"enabled"`
	Health    string `json:"health"`
	Builtin   bool   `json:"builtin"`
	Deletable bool   `json:"deletable"`
	// Description and DescriptionEn say what an extension does. The app picks
	// one from its UI language; built-ins come from the table below, user
	// packages can ship `description.txt` / `description.en.txt`.
	Description   string `json:"description,omitempty"`
	DescriptionEn string `json:"descriptionEn,omitempty"`
	// Package metadata (package.json next to the extension/package, or relay
	// version for the embedded sources); shown in the app's plugin screen.
	Version  string `json:"version,omitempty"`
	Author   string `json:"author,omitempty"`
	Homepage string `json:"homepage,omitempty"`
	License  string `json:"license,omitempty"`
}

// builtinExtDescriptions uses the `source` pig reports for a bundled extension.
var builtinExtDescriptions = map[string][2]string{
	"plan":                        {"计划模式：只读执行计划，逐步标记完成", "Plan mode: read-only plan with step tracking"},
	"subagent":                    {"把独立任务委派给子代理并取回结果", "Delegate a self-contained task to a child agent"},
	"pigkit/secrets":              {"密钥打码：模型只看到占位符，工具仍拿到真值", "Secret masking: the model sees placeholders, tools get the real value"},
	"pigkit/i18n":                 {"扩展界面语言：跟随 App 的中英文切换", "Extension UI language: follows the app's Chinese/English switch"},
	"pigkit/custom-endpoints":     {"自定义模型供应商与接口", "Custom model providers and endpoints"},
	"pigkit/model-speed":          {"模型响应速度（TPS）显示", "Model response speed (TPS) display"},
	"pigkit/pi-memory":            {"长期记忆与日记", "Long-term memory and daily notes"},
	"pigkit/pi-permission-system": {"工具调用权限控制", "Tool-call permission control"},
	"pigkit/provider-ui":          {"供应商设置的界面窗口", "Provider settings window"},
	"pigkit/questionnaire":        {"向用户一次性提问的问卷工具", "Questionnaire tool for asking several questions at once"},
	"pigkit/reload-runtime":       {"不重启 pig 重新加载扩展", "Reload extensions without restarting pig"},
	"pigkit/codegraph":            {"代码索引与查询", "Code index and queries"},
	"pigkit/fetch":                {"网页抓取与联网搜索路由", "Web fetching and search routing"},
}

// isBundledExtensionSource reports whether source names an extension the relay
// itself installs (pigkit packages, plan, subagent).
func isBundledExtensionSource(source string) bool {
	if strings.HasPrefix(source, "pigkit/") {
		return true
	}
	_, builtin := builtinExtDescriptions[source]
	return builtin
}

func describeExtension(item *extResource) {
	if item.Description != "" || item.DescriptionEn != "" {
		return
	}
	if entry, ok := builtinExtDescriptions[item.Source]; ok {
		item.Description, item.DescriptionEn = entry[0], entry[1]
		return
	}
	item.Description = readDescriptionFile(item.Path, "")
	item.DescriptionEn = readDescriptionFile(item.Path, "en")
}

// extensionMetadata fills version/author/homepage/license from package.json:
// first at the package root (settings source), then the extension directory
// itself and its parents. Embedded extensions follow the relay version.
func extensionMetadata(item *extResource, agentDir string) {
	if item.Version != "" || item.Author != "" || item.Homepage != "" || item.License != "" {
		return
	}
	if _, builtin := builtinExtDescriptions[item.Source]; builtin || isBundledExtensionSource(item.Source) {
		if buildVersion != "" {
			item.Version = buildVersion
		}
		return
	}
	var dirs []string
	if item.Source != "" && item.Source != "auto" && agentDir != "" {
		if root := resolveSourcePath(agentDir, item.Source); root != "" {
			dirs = append(dirs, root)
		}
	}
	dir := item.Path
	if dir != "" {
		if info, err := os.Stat(dir); err == nil && !info.IsDir() {
			dir = filepath.Dir(dir)
		}
		for i := 0; i < 5 && dir != "" && dir != filepath.Dir(dir); i++ {
			dirs = append(dirs, dir)
			dir = filepath.Dir(dir)
		}
	}
	seen := map[string]bool{}
	for _, candidate := range dirs {
		if seen[candidate] {
			continue
		}
		seen[candidate] = true
		raw, err := os.ReadFile(filepath.Join(candidate, "package.json"))
		if err != nil || len(raw) > 256<<10 {
			continue
		}
		var manifest struct {
			Name        string          `json:"name"`
			Version     string          `json:"version"`
			Description string          `json:"description"`
			Author      json.RawMessage `json:"author"`
			Homepage    string          `json:"homepage"`
			License     json.RawMessage `json:"license"`
			Repository  json.RawMessage `json:"repository"`
		}
		if json.Unmarshal(raw, &manifest) != nil {
			continue
		}
		item.Version = strings.TrimSpace(manifest.Version)
		item.Author = manifestTextField(manifest.Author)
		item.License = manifestTextField(manifest.License)
		home := strings.TrimSpace(manifest.Homepage)
		if home == "" {
			home = manifestRepositoryURL(manifest.Repository)
		}
		item.Homepage = home
		if item.Description == "" && item.DescriptionEn == "" && manifest.Description != "" {
			item.DescriptionEn = strings.TrimSpace(manifest.Description)
			item.Description = item.DescriptionEn
		}
		return
	}
}

// extensionMetadataWithMarket fills metadata from package.json and falls back
// to the marketplace state for plugins whose extension directory has no
// package.json (such as the Go rtk extension).
func extensionMetadataWithMarket(item *extResource, agentDir string) {
	extensionMetadata(item, agentDir)
	if item.Version == "" {
		item.Version = marketStateVersion(agentDir, item)
	}
}

// marketStateVersion reads the installed version recorded by the marketplace.
func marketStateVersion(agentDir string, item *extResource) string {
	if agentDir == "" || item == nil {
		return ""
	}
	raw, err := os.ReadFile(filepath.Join(agentDir, "market-state.json"))
	if err != nil {
		return ""
	}
	var state map[string]struct {
		Version string `json:"version"`
	}
	if json.Unmarshal(raw, &state) != nil {
		return ""
	}
	keys := []string{item.Name, filepath.Base(item.Source)}
	for _, key := range keys {
		if entry, ok := state[key]; ok && strings.TrimSpace(entry.Version) != "" {
			return strings.TrimSpace(entry.Version)
		}
	}
	return ""
}

func manifestTextField(raw json.RawMessage) string {
	text := strings.TrimSpace(string(raw))
	if text == "" || text == "null" {
		return ""
	}
	if text[0] == '"' {
		var value string
		if json.Unmarshal(raw, &value) == nil {
			return strings.TrimSpace(value)
		}
		return ""
	}
	if text[0] == '{' {
		var value map[string]any
		if json.Unmarshal(raw, &value) == nil {
			for _, key := range []string{"name", "type"} {
				if v, ok := value[key].(string); ok && strings.TrimSpace(v) != "" {
					return strings.TrimSpace(v)
				}
			}
		}
	}
	return ""
}

func manifestRepositoryURL(raw json.RawMessage) string {
	text := strings.TrimSpace(string(raw))
	if text == "" || text == "null" {
		return ""
	}
	if text[0] == '"' {
		var value string
		if json.Unmarshal(raw, &value) == nil {
			value = strings.TrimSpace(value)
			if strings.HasPrefix(value, "github:") {
				return "https://github.com/" + strings.TrimPrefix(value, "github:")
			}
			return value
		}
	}
	if text[0] == '{' {
		var value map[string]any
		if json.Unmarshal(raw, &value) == nil {
			if v, ok := value["url"].(string); ok {
				return strings.TrimSpace(v)
			}
		}
	}
	return ""
}

// readDescriptionFile reads the first line of `description[.<lang>].txt` in an
// extension directory. A user package can describe itself without a rebuild.
func readDescriptionFile(dir, lang string) string {
	if dir == "" {
		return ""
	}
	name := "description.txt"
	if lang != "" {
		name = "description." + lang + ".txt"
	}
	file, err := os.Open(filepath.Join(dir, name))
	if err != nil {
		return ""
	}
	defer file.Close()

	raw, err := io.ReadAll(io.LimitReader(file, 1<<20+1))
	if err != nil || len(raw) > 1<<20 {
		return ""
	}
	line, _, _ := strings.Cut(string(raw), "\n")
	return strings.TrimSpace(line)
}

type pigStatus struct {
	Healthy   bool `json:"healthy"`
	Resources struct {
		Total    int           `json:"total"`
		Enabled  int           `json:"enabled"`
		Disabled int           `json:"disabled"`
		Items    []extResource `json:"items"`
	} `json:"resources"`
	Packages struct {
		Total int `json:"total"`
		User  int `json:"user"`
	} `json:"packages"`
}

const (
	// The status command starts a second pig; caching keeps a screen that the
	// user opens and closes from spawning one per redraw.
	extStatusTTL = 3 * time.Second
	extStatusMax = 20 * time.Second
	// Removed package entries are parked here so "disable" can be undone even
	// though settings.json no longer mentions them.
	extStashName = "android-disabled-packages.json"
)

func (s *session) agentDir() string { return filepath.Dir(s.settingsPath) }

// extensionStatus runs `pig status --json` and decorates the rows. A failure to
// run it is reported to the caller instead of being swallowed: a plugin screen
// that silently shows nothing is worse than one that says why.
func (s *session) extensionStatus(force bool) (pigStatus, error) {
	s.extMu.Lock()
	if !force && !s.extAt.IsZero() && time.Since(s.extAt) < extStatusTTL {
		cached := s.extCached
		s.extMu.Unlock()
		s.appendDisabledResources(&cached)
		return cached, s.extErr
	}
	s.extMu.Unlock()

	ctx, cancel := context.WithTimeout(context.Background(), extStatusMax)
	defer cancel()
	cmd := exec.CommandContext(ctx, s.pigBin, "status", "--json")
	cmd.Dir = s.cwd
	cmd.Env = append(os.Environ(), "PI_OFFLINE=1")
	out, err := cmd.Output()

	var status pigStatus
	if err == nil {
		err = json.Unmarshal(out, &status)
	}
	if err != nil {
		s.extMu.Lock()
		s.extAt = time.Now()
		s.extErr = err
		s.extCached = pigStatus{}
		s.extMu.Unlock()
		return pigStatus{}, err
	}

	extensionRoot := filepath.Join(s.agentDir(), "extensions")
	extensionRoot = filepath.Clean(extensionRoot) + string(filepath.Separator)
	for index := range status.Resources.Items {
		item := &status.Resources.Items[index]
		item.Builtin = isBundledExtensionSource(item.Source)
		clean := filepath.Clean(item.Path) + string(filepath.Separator)
		item.Deletable = !item.Builtin && strings.HasPrefix(clean, extensionRoot)
		describeExtension(item)
		extensionMetadataWithMarket(item, s.agentDir())
	}
	sort.SliceStable(status.Resources.Items, func(i, j int) bool {
		if status.Resources.Items[i].Kind != status.Resources.Items[j].Kind {
			return status.Resources.Items[i].Kind < status.Resources.Items[j].Kind
		}
		return status.Resources.Items[i].Name < status.Resources.Items[j].Name
	})

	s.extMu.Lock()
	s.extAt = time.Now()
	s.extErr = nil
	s.extCached = status
	s.extMu.Unlock()
	s.appendDisabledResources(&status)
	return status, nil
}

// appendDisabledResources adds a row for every resource the user parked with
// "disable". pig stops listing a package once its `packages` entry is gone and
// an ambient extension once its directory is moved, so without this the plugin
// screen would lose the row — and the one-tap re-enable with it.
func (s *session) appendDisabledResources(status *pigStatus) {
	agentDir := s.agentDir()
	for _, entry := range s.readStash() {
		var kind, name, path, origin, source string
		switch {
		case strings.HasPrefix(entry, "auto:"):
			parts := strings.SplitN(entry, ":", 3)
			if len(parts) != 3 || parts[1] == "" || parts[2] == "" {
				continue
			}
			kind, name, origin, source = parts[1], parts[2], "top-level", "auto"
			path = filepath.Join(agentDir, kind, name)
		case strings.HasPrefix(entry, "pigkit/"):
			kind, origin, source = "extensions", "package", entry
			name = strings.TrimPrefix(entry, "pigkit/")
			path = filepath.Join(agentDir, "pigkit", name)
		default:
			if entry == "" {
				continue
			}
			kind, origin, source = "extensions", "package", entry
			path = resolveSourcePath(agentDir, entry)
			if path == "" {
				continue
			}
			name = filepath.Base(filepath.Clean(path))
		}
		row := extResource{
			Kind:      kind,
			Name:      name,
			Path:      path,
			Scope:     "user",
			Origin:    origin,
			Source:    source,
			Enabled:   false,
			Builtin:   true,
			Deletable: false,
		}
		describeExtension(&row)
		extensionMetadataWithMarket(&row, agentDir)
		status.Resources.Items = append(status.Resources.Items, row)
		status.Resources.Disabled++
	}
}

func (s *session) invalidateExtensions() {
	s.extMu.Lock()
	s.extAt = time.Time{}
	s.extCached = pigStatus{}
	s.extMu.Unlock()
}

// settingsPackages reads the global settings file and the package list inside
// it, keeping every other key as raw JSON so a rewrite cannot drop settings this
// build does not know about.
func (s *session) settingsPackages() (map[string]json.RawMessage, []string, error) {
	raw, err := os.ReadFile(s.settingsPath)
	if err != nil {
		return nil, nil, err
	}
	var doc map[string]json.RawMessage
	if err := json.Unmarshal(raw, &doc); err != nil {
		return nil, nil, err
	}
	var packages []string
	if entry, ok := doc["packages"]; ok {
		_ = json.Unmarshal(entry, &packages)
	}
	return doc, packages, nil
}

func (s *session) writeSettingsPackages(doc map[string]json.RawMessage, packages []string) error {
	encoded, err := json.Marshal(packages)
	if err != nil {
		return err
	}
	if packages == nil {
		delete(doc, "packages")
	} else {
		doc["packages"] = encoded
	}
	out, err := json.MarshalIndent(doc, "", "  ")
	if err != nil {
		return err
	}
	return writeFileAtomic(s.settingsPath, append(out, '\n'))
}

func writeFileAtomic(path string, data []byte) error {
	dir := filepath.Dir(path)
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return err
	}
	tmp, err := os.CreateTemp(dir, ".tmp-*")
	if err != nil {
		return err
	}
	name := tmp.Name()
	defer os.Remove(name)
	if _, err := tmp.Write(data); err != nil {
		tmp.Close()
		return err
	}
	if err := tmp.Close(); err != nil {
		return err
	}
	if err := os.Chmod(name, 0o600); err != nil {
		return err
	}
	return os.Rename(name, path)
}

func (s *session) stashPath() string { return filepath.Join(s.agentDir(), extStashName) }

func (s *session) readStash() []string {
	raw, err := os.ReadFile(s.stashPath())
	if err != nil {
		return nil
	}
	var doc struct {
		Disabled []string `json:"disabled"`
	}
	if json.Unmarshal(raw, &doc) != nil {
		return nil
	}
	return doc.Disabled
}

func (s *session) writeStash(disabled []string) error {
	sort.Strings(disabled)
	encoded, err := json.MarshalIndent(map[string]any{"disabled": disabled}, "", "  ")
	if err != nil {
		return err
	}
	if len(disabled) == 0 {
		return os.Remove(s.stashPath())
	}
	return writeFileAtomic(s.stashPath(), append(encoded, '\n'))
}

func indexOf(list []string, value string) int {
	for index, entry := range list {
		if entry == value {
			return index
		}
	}
	return -1
}

// withSettingsLock serializes a read-modify-write of settings.json, both
// inside this process and against a running pig (Pi's "<file>.lock" directory
// protocol). Callers must not call registerPigkitPackages or handleSettings
// inside fn: the lock is not reentrant.
func (s *session) withSettingsLock(fn func() error) error {
	settingsWriteMu.Lock()
	defer settingsWriteMu.Unlock()
	return withFileLock(s.settingsPath, fn)
}

// setExtensionEnabled toggles a package entry. It mirrors what `pig config`
// persists: membership in settings.json `packages`.
func (s *session) setExtensionEnabled(source, path, name string, enabled bool) error {
	if source == "" && path == "" {
		return fmt.Errorf("empty source")
	}
	// A package entry is toggled in settings.json; everything else (`auto`) is
	// an ambient extension under the agent directory, which pig loads by
	// presence and which has to be moved out of the way instead.
	if source != "" && source != "auto" {
		// The settings page (handleSettings) and the embedded-extension installer
		// write the same file. Without this lock one read-modify-write silently
		// replaced the other: a disabled extension came back, or a new setting
		// was lost.
		err := s.withSettingsLock(func() error {
			doc, packages, err := s.settingsPackages()
			if err != nil {
				return err
			}
			stash := s.readStash()
			index := indexOf(packages, source)
			if index >= 0 {
				packages = append(packages[:index], packages[index+1:]...)
			}
			if enabled {
				if index < 0 {
					// Re-enabled: pig reads packages in order, and the entry was
					// dropped when it was disabled.
					packages = append(packages, source)
				}
				if at := indexOf(stash, source); at >= 0 {
					stash = append(stash[:at], stash[at+1:]...)
				}
			} else if indexOf(stash, source) < 0 {
				stash = append(stash, source)
			}
			if err := s.writeSettingsPackages(doc, packages); err != nil {
				return err
			}
			return s.writeStash(stash)
		})
		if err != nil {
			return err
		}
		s.invalidateExtensions()
		return nil
	}
	return s.setDiscoveredEnabled(path, name, enabled)
}

// setDiscoveredEnabled disables an ambient resource (a top-level extension or
// skill under the agent directory) by moving it out of the scanned tree. pig
// has no settings switch for those: the only way to stop loading one is to stop
// it from existing, and moving it keeps a one-tap re-enable possible.
func (s *session) setDiscoveredEnabled(path, name string, enabled bool) error {
	agentDir := s.agentDir()
	if path == "" {
		return fmt.Errorf("源不在 package 列表里，无法停用")
	}
	clean := filepath.Clean(path)
	kind := ""
	for _, candidate := range []string{"extensions", "skills"} {
		root := filepath.Join(agentDir, candidate) + string(filepath.Separator)
		if strings.HasPrefix(clean, root) && !strings.Contains(strings.TrimPrefix(clean, root), string(filepath.Separator)) {
			kind = candidate
			break
		}
	}
	if kind == "" {
		return fmt.Errorf("只能停用 agent 目录下的顶层扩展或技能")
	}
	base := filepath.Base(clean)
	entry := "auto:" + kind + ":" + base
	parked := filepath.Join(agentDir, ".disabled", kind, base)

	if enabled {
		if _, err := os.Stat(parked); err != nil {
			return fmt.Errorf("%s 未处于停用状态", base)
		}
		if err := os.Rename(parked, clean); err != nil {
			return err
		}
		s.dropStashEntry(entry)
		if err := runPigInstall(s.pigBin, clean); err != nil {
			logf("re-register %s failed: %v", name, err)
		}
		s.invalidateExtensions()
		return nil
	}

	if err := os.MkdirAll(filepath.Dir(parked), 0o755); err != nil {
		return err
	}
	if err := os.Rename(clean, parked); err != nil {
		return err
	}
	s.addStashEntry(entry)
	// A package entry that pointed at the moved directory would make pig fail
	// to load a missing path; drop it and let re-enable install it again.
	_ = s.withSettingsLock(func() error {
		doc, packages, err := s.settingsPackages()
		if err != nil {
			return err
		}
		kept := packages[:0]
		for _, item := range packages {
			if filepath.Clean(resolveSourcePath(agentDir, item)) == clean {
				continue
			}
			kept = append(kept, item)
		}
		if len(kept) == len(packages) {
			return nil
		}
		return s.writeSettingsPackages(doc, kept)
	})
	s.invalidateExtensions()
	return nil
}

func (s *session) addStashEntry(entry string) {
	_ = s.withSettingsLock(func() error {
		stash := s.readStash()
		if indexOf(stash, entry) >= 0 {
			return nil
		}
		return s.writeStash(append(stash, entry))
	})
}

func (s *session) dropStashEntry(entry string) {
	_ = s.withSettingsLock(func() error {
		stash := s.readStash()
		at := indexOf(stash, entry)
		if at < 0 {
			return nil
		}
		return s.writeStash(append(stash[:at], stash[at+1:]...))
	})
}

// removeExtension unregisters a package and, when asked, deletes its directory.
// Deletion is limited to pig's own extensions directory: a source checkout that
// happens to be listed must never be removed by a tap in the app.
func (s *session) removeExtension(source string, deleteFiles bool) (string, error) {
	if source == "" {
		return "", fmt.Errorf("empty source")
	}
	if strings.HasPrefix(source, "pigkit/") {
		return "", fmt.Errorf("内置扩展不能卸载，只能停用")
	}
	err := s.withSettingsLock(func() error {
		doc, packages, err := s.settingsPackages()
		if err != nil {
			return err
		}
		index := indexOf(packages, source)
		if index < 0 {
			return fmt.Errorf("不在 package 列表里")
		}
		packages = append(packages[:index], packages[index+1:]...)
		if err := s.writeSettingsPackages(doc, packages); err != nil {
			return err
		}
		if stash := s.readStash(); indexOf(stash, source) >= 0 {
			_ = s.writeStash(append(stash[:indexOf(stash, source)], stash[indexOf(stash, source)+1:]...))
		}
		return nil
	})
	if err != nil {
		return "", err
	}
	s.invalidateExtensions()

	deleted := ""
	if deleteFiles {
		path := resolveSourcePath(s.agentDir(), source)
		base := filepath.Clean(filepath.Join(s.agentDir(), "extensions"))
		if path != "" {
			rel, relErr := filepath.Rel(base, filepath.Clean(path))
			if relErr == nil && rel != "." && rel != ".." && !strings.HasPrefix(rel, ".."+string(filepath.Separator)) && !filepath.IsAbs(rel) {
				if err := os.RemoveAll(path); err == nil {
					deleted = path
				}
			}
		}
	}
	return deleted, nil
}

// resolveSourcePath turns a settings entry into an absolute path the way pig
// resolves it: relative entries are relative to the agent directory.
func resolveSourcePath(agentDir, source string) string {
	if source == "" {
		return ""
	}
	if strings.HasPrefix(source, "pigkit/") || strings.HasPrefix(source, "npm:") ||
		strings.HasPrefix(source, "git+") || strings.HasPrefix(source, "@") {
		return ""
	}
	if filepath.IsAbs(source) {
		return source
	}
	return filepath.Join(agentDir, source)
}

// failedExtensionSource extracts the package a failed start blamed. pig exits
// with `Error: Failed to load extension "<path>": ...` when a package does not
// build; the path is mapped back to its settings.json entry so it can be
// disabled instead of leaving the app unable to connect at all.
func (s *session) failedExtensionSource(stderr string) (string, bool) {
	matches := reFailedExtension.FindAllStringSubmatch(stderr, -1)
	if len(matches) == 0 {
		return "", false
	}
	doc, packages, err := s.settingsPackages()
	if err != nil {
		return "", false
	}
	_ = doc
	agentDir := s.agentDir()
	pigkitRoot := filepath.Join(agentDir, "pigkit")
	for _, match := range matches {
		path := filepath.Clean(match[1])
		for _, source := range packages {
			if filepath.Clean(resolveSourcePath(agentDir, source)) == path {
				return source, true
			}
		}
		// An embedded package is listed as `pigkit/<name>` but blamed by path.
		if rel, relErr := filepath.Rel(pigkitRoot, path); relErr == nil &&
			rel != ".." && !strings.HasPrefix(rel, ".."+string(filepath.Separator)) {
			name := strings.Split(rel, string(filepath.Separator))[0]
			source := "pigkit/" + name
			if indexOf(packages, source) >= 0 {
				return source, true
			}
		}
	}
	return "", false
}

var (
	reFailedExtension = regexp.MustCompile(`Failed to load extension "([^"]+)"`)
	// autoDisabled guards the self-heal path: a package that still fails after
	// being parked must not restart pig forever.
	autoDisableMu    sync.Mutex
	autoDisableCount = map[string]int{}
)

// recoverFromBadExtension disables the package pig refused to load and starts
// the agent again. Without this a single broken extension makes `pig --mode
// rpc` exit before the app can connect, so the plugin screen that could
// disable it is unreachable — a restart loop with no way out.
func (s *session) recoverFromBadExtension(path string, load bool, stderr string) {
	source, ok := s.failedExtensionSource(stderr)
	if !ok {
		return
	}
	autoDisableMu.Lock()
	attempts := autoDisableCount[source]
	if attempts >= 2 {
		autoDisableMu.Unlock()
		return
	}
	autoDisableCount[source] = attempts + 1
	autoDisableMu.Unlock()

	if err := s.setExtensionEnabled(source, "", "", false); err != nil {
		logf("auto-disable %s failed: %v", source, err)
		return
	}
	logf("auto-disabled %s: it failed to build", source)
	_ = s.send(frame{
		"type":         "relay_ext_changed",
		"source":       source,
		"enabled":      false,
		"autoDisabled": true,
	})
	if _, err := s.ensureAgent(path, load); err != nil {
		logf("restart after auto-disable failed: %v", err)
	}
}
