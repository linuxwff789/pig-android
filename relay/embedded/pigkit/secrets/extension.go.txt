// Package secrets keeps credentials out of the model's context.
//
// The relay replaces a literal secret with a stable placeholder
// ($$NAME_HASH$$) in everything the app sends to pig, so the model never sees
// the real value. This extension puts the real value back into tool arguments
// right before the tool runs: `tool_call` handlers may edit the members of
// event["input"], and the tool executes with that object.
//
// Only literal rules are reversible here: the placeholder is a one-way hash of
// the secret, and this process recomputes it from ~/.pig/secrets.yml and the
// environment, which it can read. Regex rules (and the built-in token shapes)
// stay display-only masking: the relay cannot hand a discovered value to this
// process without writing it somewhere the model could read.
package secrets

import (
	"crypto/rand"
	"crypto/sha256"
	"encoding/base64"
	"encoding/json"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"sync"
	"time"

	sdk "github.com/MichaelKinsy/PiG/extensions/sdk"
)

const (
	minSecretLen   = 8
	hashLen        = 12
	alphabet       = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
	cacheTTL       = time.Second
	placeholderKey = "secret-placeholder.key"
)

var credentialEnvRe = regexp.MustCompile(`(?i)(?:KEY|SECRET|TOKEN|PASSWORD|PASS|AUTH|CREDENTIAL|PRIVATE|OAUTH)(?:_|$)`)

var placeholderRe = regexp.MustCompile(`\$\$[A-Z0-9_]+\$\$`)

type literal struct {
	text     string
	friendly string
}

var state struct {
	mu      sync.Mutex
	cwd     string
	checked time.Time
	key     []byte
	byName  map[string]string
}

// Extension registers the tool_call hook.
func Extension() *sdk.Extension {
	ext := sdk.New("secrets")
	ext.OnEvent(sdk.EventToolCall, func(ctx sdk.Context, data map[string]any) (any, error) {
		input, ok := data["input"].(map[string]any)
		if !ok {
			return nil, nil
		}
		deobfuscateValue(input, values(ctx.Cwd()))
		return nil, nil
	})
	return ext
}

// values maps placeholder -> secret, reloading at most once a second.
func values(cwd string) map[string]string {
	state.mu.Lock()
	defer state.mu.Unlock()
	if state.byName != nil && state.cwd == cwd && time.Since(state.checked) < cacheTTL {
		return state.byName
	}
	state.cwd = cwd
	state.checked = time.Now()
	state.key = loadKey()
	state.byName = map[string]string{}
	for _, entry := range literals(cwd) {
		state.byName[placeholder(entry.text, entry.friendly)] = entry.text
	}
	return state.byName
}

func literals(cwd string) []literal {
	var out []literal
	seen := map[string]bool{}
	add := func(text, friendly string) {
		if len(text) < minSecretLen || seen[text] {
			return
		}
		seen[text] = true
		out = append(out, literal{text: text, friendly: friendly})
	}
	home, err := os.UserHomeDir()
	if err == nil {
		for _, path := range []string{
			filepath.Join(cwd, ".pig", "secrets.yml"),
			filepath.Join(home, ".pig", "secrets.yml"),
			filepath.Join(cwd, ".pig", "secrets.json"),
			filepath.Join(home, ".pig", "secrets.json"),
		} {
			for _, entry := range loadRules(path) {
				add(entry.text, entry.friendly)
			}
		}
	}
	for _, pair := range os.Environ() {
		name, value, ok := strings.Cut(pair, "=")
		if !ok || !credentialEnvRe.MatchString(name) {
			continue
		}
		add(value, name)
	}
	return out
}

func loadRules(path string) []literal {
	raw, err := os.ReadFile(path)
	if err != nil {
		return nil
	}
	if strings.HasSuffix(path, ".json") {
		return parseJSON(string(raw))
	}
	return parseYAML(string(raw))
}

func parseJSON(text string) []literal {
	var entries []struct {
		Type         string `json:"type"`
		Content      string `json:"content"`
		Mode         string `json:"mode"`
		FriendlyName string `json:"friendlyName"`
	}
	if json.Unmarshal([]byte(text), &entries) != nil {
		return nil
	}
	var out []literal
	for _, entry := range entries {
		if entry.Mode == "replace" || entry.Content == "" {
			continue
		}
		if entry.Type == "regex" {
			continue // not reversible here
		}
		out = append(out, literal{text: entry.Content, friendly: entry.FriendlyName})
	}
	return out
}

// parseYAML reads the small oh-my-pi `secrets.yml` subset: a list of
// `- key: value` items. Regex and replace entries are skipped.
func parseYAML(text string) []literal {
	var out []literal
	var current map[string]string
	flush := func() {
		if current == nil {
			return
		}
		if current["type"] != "regex" && current["mode"] != "replace" && current["content"] != "" {
			out = append(out, literal{text: current["content"], friendly: current["friendlyName"]})
		}
		current = nil
	}
	for _, line := range strings.Split(text, "\n") {
		trimmed := strings.TrimSpace(line)
		if trimmed == "" || strings.HasPrefix(trimmed, "#") {
			continue
		}
		if strings.HasPrefix(trimmed, "- ") {
			flush()
			current = map[string]string{}
			trimmed = strings.TrimSpace(trimmed[2:])
		}
		if current == nil {
			continue
		}
		key, value, ok := strings.Cut(trimmed, ":")
		if !ok {
			continue
		}
		value = strings.TrimSpace(value)
		if len(value) >= 2 {
			if (value[0] == '"' && value[len(value)-1] == '"') ||
				(value[0] == '\'' && value[len(value)-1] == '\'') {
				value = value[1 : len(value)-1]
			}
		}
		current[strings.TrimSpace(key)] = value
	}
	flush()
	return out
}

// loadKey reads the key the relay derives placeholders from; it creates the
// file when the relay has not run yet, so both processes agree.
func loadKey() []byte {
	home, err := os.UserHomeDir()
	if err != nil {
		return nil
	}
	path := filepath.Join(home, ".pig", "state", placeholderKey)
	if raw, err := os.ReadFile(path); err == nil {
		text := strings.TrimSpace(string(raw))
		if len(text) == 43 {
			if key, err := base64.RawURLEncoding.DecodeString(text); err == nil {
				return key
			}
		}
	}
	key := make([]byte, 32)
	if _, err := rand.Read(key); err != nil {
		return nil
	}
	_ = os.MkdirAll(filepath.Dir(path), 0o755)
	_ = os.WriteFile(path, []byte(base64.RawURLEncoding.EncodeToString(key)), 0o600)
	return key
}

func placeholder(secret, friendly string) string {
	sum := sha256.Sum256(append(append([]byte(nil), state.key...), secret...))
	var hash strings.Builder
	for i := 0; i < hashLen; i++ {
		hash.WriteByte(alphabet[int(sum[i])%len(alphabet)])
	}
	name := friendlyName(friendly)
	if name != "" {
		return "$$" + name + "_" + hash.String() + "$$"
	}
	return "$$" + hash.String() + "$$"
}

func friendlyName(raw string) string {
	clean := strings.Map(func(r rune) rune {
		switch {
		case r >= 'a' && r <= 'z':
			return r - 'a' + 'A'
		case r >= 'A' && r <= 'Z', r >= '0' && r <= '9', r == '_':
			return r
		}
		return -1
	}, raw)
	clean = strings.Trim(clean, "_")
	if len(clean) > 32 {
		clean = clean[:32]
	}
	return clean
}

func deobfuscateValue(value any, byName map[string]string) {
	if len(byName) == 0 {
		return
	}
	switch v := value.(type) {
	case string:
		if !strings.Contains(v, "$$") {
			return
		}
		// The map keys are the placeholders; replace longest first so a name
		// that is a prefix of another cannot shadow it.
		for _, name := range sortedKeys(byName) {
			if strings.Contains(v, name) {
				v = strings.ReplaceAll(v, name, byName[name])
			}
		}
	case map[string]any:
		for key, item := range v {
			if text, ok := item.(string); ok {
				if !strings.Contains(text, "$$") {
					continue
				}
				for _, name := range sortedKeys(byName) {
					if strings.Contains(text, name) {
						text = strings.ReplaceAll(text, name, byName[name])
					}
				}
				v[key] = text
				continue
			}
			deobfuscateValue(item, byName)
		}
	case []any:
		for index := range v {
			if text, ok := v[index].(string); ok {
				if !strings.Contains(text, "$$") {
					continue
				}
				for _, name := range sortedKeys(byName) {
					if strings.Contains(text, name) {
						text = strings.ReplaceAll(text, name, byName[name])
					}
				}
				v[index] = text
				continue
			}
			deobfuscateValue(v[index], byName)
		}
	}
}

// sortedKeys returns placeholders longest first: a shorter placeholder must not
// rewrite part of a longer one.
func sortedKeys(byName map[string]string) []string {
	keys := make([]string, 0, len(byName))
	for key := range byName {
		keys = append(keys, key)
	}
	for i := 1; i < len(keys); i++ {
		for j := i; j > 0 && len(keys[j]) > len(keys[j-1]); j-- {
			keys[j], keys[j-1] = keys[j-1], keys[j]
		}
	}
	return keys
}
