// Package i18n resolves the language of the Android interface for pigkit
// extensions.
//
// The app writes the selected language to `~/.pig/agent/settings.json` as
// `ui.language`. Extensions call T to answer in the same language as the UI
// without a restart: the value is cached for a second, which keeps command
// output consistent while avoiding a file read per string.
package i18n

import (
	"encoding/json"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"
)

const cacheTTL = time.Second

var (
	mu      sync.RWMutex
	value   = "zh"
	checked time.Time
)

// Language reports "en" when the app is showing its English interface.
// PIG_UI_LANG wins when it is set explicitly (a shell user pinning a language).
func Language() string {
	if v := strings.TrimSpace(os.Getenv("PIG_UI_LANG")); v != "" {
		return normalize(v)
	}
	mu.RLock()
	fresh := time.Since(checked) < cacheTTL
	cached := value
	mu.RUnlock()
	if fresh {
		return cached
	}
	lang := readLanguage()
	mu.Lock()
	value = lang
	checked = time.Now()
	mu.Unlock()
	return lang
}

// T returns zh normally and en when the app's interface is English. An empty
// translation falls back to the Chinese text instead of an empty label.
func T(zh, en string) string {
	if Language() == "en" && en != "" {
		return en
	}
	return zh
}

func normalize(v string) string {
	if strings.HasPrefix(strings.ToLower(v), "en") {
		return "en"
	}
	return "zh"
}

func readLanguage() string {
	home, err := os.UserHomeDir()
	if err != nil {
		return "zh"
	}
	data, err := os.ReadFile(filepath.Join(home, ".pig", "agent", "settings.json"))
	if err != nil {
		return "zh"
	}
	var root map[string]any
	if json.Unmarshal(data, &root) != nil {
		return "zh"
	}
	ui, _ := root["ui"].(map[string]any)
	raw, _ := ui["language"].(string)
	return normalize(raw)
}
