package main

import (
	"bytes"
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"sync"
	"time"
)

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
