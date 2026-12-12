// Language lookup for the plan extension. The app writes `ui.language` into
// ~/.pig/agent/settings.json; tr() picks the matching string so command output
// follows the Android interface without restarting pig.
package plan

import (
	"encoding/json"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"
)

const langCacheTTL = time.Second

var (
	langMu      sync.RWMutex
	langValue   = "zh"
	langChecked time.Time
)

func langCode() string {
	if v := strings.TrimSpace(os.Getenv("PIG_UI_LANG")); v != "" {
		return normalizeLang(v)
	}
	langMu.RLock()
	fresh := time.Since(langChecked) < langCacheTTL
	cached := langValue
	langMu.RUnlock()
	if fresh {
		return cached
	}
	lang := readLang()
	langMu.Lock()
	langValue = lang
	langChecked = time.Now()
	langMu.Unlock()
	return lang
}

func tr(zh, en string) string {
	if langCode() == "en" && en != "" {
		return en
	}
	return zh
}

func normalizeLang(v string) string {
	if strings.HasPrefix(strings.ToLower(v), "en") {
		return "en"
	}
	return "zh"
}

func readLang() string {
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
	return normalizeLang(raw)
}
