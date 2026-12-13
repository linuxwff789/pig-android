// Package secrets keeps credentials out of the model's context.
//
// The `context` event runs before every provider request and lets a handler
// edit the message objects in place. This extension walks them, replaces every
// credential with a stable placeholder ($$NAME_HASH$$) and remembers the
// mapping in memory. `tool_call` puts the real value back into the arguments
// (edits to event["input"] reach the tool), and `tool_result` masks a value a
// tool echoed back.
//
// The model therefore never sees a secret, while shell commands, file writes and
// HTTP calls still receive the real one. The mapping is process-local and never
// written to disk: after a pig restart the old placeholders stay as they are,
// and asking a tool to use one fails until the user pastes the value again.
package secrets

import (
	"bytes"
	"crypto/rand"
	"crypto/sha256"
	"encoding/base64"
	"encoding/json"
	"os"
	"path/filepath"
	"regexp"
	"sort"
	"strconv"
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

// placeholderRe finds an already masked value so a later rule cannot rewrite
// the hash inside it (a user regex such as [A-Z0-9]{12} would).
var placeholderRe = regexp.MustCompile(`\$\$[A-Z0-9_]+\$\$`)

// Built-in token shapes, matching the relay's display masking.
var builtinSecretRe = regexp.MustCompile(
	`(?i)(?:gh[opusr]_[a-z0-9_*]{36,}|github_pat_[a-z0-9_*]{36,}|glpat-[a-z0-9_*-]{20,}|sk-proj-[a-z0-9_*-]{36,}|sk-ant-[a-z0-9_*-]{36,}|sk-[a-z0-9_*-]{20,})`,
)

type rule struct {
	text     string
	re       *regexp.Regexp
	friendly string
}

type engine struct {
	mu      sync.Mutex
	cwd     string
	checked time.Time
	key     []byte
	rules   []rule
	// byName maps a placeholder back to the secret it replaced.
	byName map[string]string
	// order holds the placeholders longest first; a short one must not rewrite
	// part of a longer one.
	order []string
}

var eng engine

// Extension registers the context, tool_call and tool_result hooks.
func Extension() *sdk.Extension {
	ext := sdk.New("secrets")
	ext.OnEvent(sdk.EventContext, func(ctx sdk.Context, data map[string]any) (any, error) {
		if messages, ok := data["messages"].([]any); ok {
			eng.maskValue(messages, ctx.Cwd())
		}
		// The system prompt carries text the user never typed into a message:
		// pi-memory injects MEMORY.md here, and a memory_write that carried a
		// secret was unmasked on its way to the tool, so the file holds the
		// literal value. Mask every section the same way. The sections pointer
		// is the live list pi renders, so the edit is what the model sees.
		if options, ok := data["systemPromptOptions"].(map[string]any); ok {
			eng.maskPrompt(options["sections"], ctx.Cwd())
		}
		return nil, nil
	})
	ext.OnEvent(sdk.EventToolCall, func(ctx sdk.Context, data map[string]any) (any, error) {
		if input, ok := data["input"].(map[string]any); ok {
			eng.unmaskValue(input, ctx.Cwd())
		}
		return nil, nil
	})
	ext.OnEvent(sdk.EventToolResult, func(ctx sdk.Context, data map[string]any) (any, error) {
		// A tool may echo the value (curl -v, env, cat .env); the model must not
		// see it in the result either. A string result has to be returned: the
		// value itself cannot be edited in place.
		if text, ok := data["content"].(string); ok {
			if masked, changed := eng.maskText(text, ctx.Cwd()); changed {
				return map[string]any{"content": masked}, nil
			}
			return nil, nil
		}
		eng.maskValue(data["content"], ctx.Cwd())
		return nil, nil
	})
	return ext
}

// refresh reloads the rules and the placeholder key at most once a second.
//
// The reverse mapping survives that reload: a tool call arrives after a full
// model turn, always longer than the cache TTL, so clearing it here would make
// every restore a no-op. Only a different key invalidates the mapping, because
// the same secret would then produce a different placeholder.
func (e *engine) refresh(cwd string) {
	e.mu.Lock()
	defer e.mu.Unlock()
	if e.rules != nil && e.cwd == cwd && time.Since(e.checked) < cacheTTL {
		return
	}
	key := loadKey()
	if len(e.key) == 0 || !bytes.Equal(e.key, key) {
		e.byName = map[string]string{}
		e.order = nil
	}
	if e.byName == nil {
		e.byName = map[string]string{}
	}
	e.key = key
	e.rules = loadRules(cwd)
	e.cwd = cwd
	e.checked = time.Now()
	// A relay that masks before pig (or a message that only carries a
	// placeholder) never shows the extension the secret, so a literal rule
	// must resolve its own placeholder without having seen the value.
	for _, rule := range e.rules {
		if rule.text != "" {
			e.remember(rule.text, rule.friendly)
		}
	}
}

// maskText masks one string and reports whether it changed.
func (e *engine) maskText(text, cwd string) (string, bool) {
	e.refresh(cwd)
	e.mu.Lock()
	defer e.mu.Unlock()
	return e.maskString(text)
}

func (e *engine) maskValue(value any, cwd string) {
	if value == nil {
		return
	}
	e.refresh(cwd)
	e.mu.Lock()
	defer e.mu.Unlock()
	e.maskLocked(value)
}

// maskPrompt masks the secret inside every system prompt section. pi hands
// the extension a *sdk.SystemPromptSections that points at the live list, so
// the Value is rewritten in place; anything else (a test slice, an unknown
// shape) is walked generically.
func (e *engine) maskPrompt(value any, cwd string) {
	if value == nil {
		return
	}
	if sections, ok := value.(*sdk.SystemPromptSections); ok && sections != nil {
		e.refresh(cwd)
		e.mu.Lock()
		defer e.mu.Unlock()
		for i := range *sections {
			if masked, changed := e.maskString((*sections)[i].Value); changed {
				(*sections)[i].Value = masked
			}
		}
		return
	}
	e.maskValue(value, cwd)
}

func (e *engine) unmaskValue(value any, cwd string) {
	if value == nil {
		return
	}
	e.refresh(cwd)
	e.mu.Lock()
	defer e.mu.Unlock()
	e.unmaskLocked(value)
}

func (e *engine) maskLocked(value any) {
	switch v := value.(type) {
	case string:
		e.maskString(v)
	case map[string]any:
		for key, item := range v {
			if text, ok := item.(string); ok {
				if masked, changed := e.maskString(text); changed {
					v[key] = masked
				}
				continue
			}
			e.maskLocked(item)
		}
	case []any:
		for index := range v {
			if text, ok := v[index].(string); ok {
				if masked, changed := e.maskString(text); changed {
					v[index] = masked
				}
				continue
			}
			e.maskLocked(v[index])
		}
	}
}

// maskString replaces secrets and records their placeholders. It returns the
// original string when nothing matched.
//
// Every placeholder — one that was already in the text and one produced by an
// earlier rule — is swapped for an opaque sentinel while the remaining rules
// run, so a rule can never match part of a placeholder and produce a nested or
// broken one. This is the origin mask oh-my-pi keeps as a parallel string.
func (e *engine) maskString(text string) (string, bool) {
	if len(text) < minSecretLen {
		return text, false
	}
	keeper := &placeholderKeeper{}
	if strings.Contains(text, "$$") {
		text = placeholderRe.ReplaceAllStringFunc(text, func(match string) string {
			return keeper.add(match)
		})
	}
	changed := false
	for _, rule := range e.rules {
		if rule.text != "" {
			if !strings.Contains(text, rule.text) {
				continue
			}
			text = strings.ReplaceAll(text, rule.text, keeper.add(e.remember(rule.text, rule.friendly)))
			changed = true
			continue
		}
		if rule.re == nil || !rule.re.MatchString(text) {
			continue
		}
		text = rule.re.ReplaceAllStringFunc(text, func(match string) string {
			if len(match) < minSecretLen {
				return match
			}
			changed = true
			return keeper.add(e.remember(match, rule.friendly))
		})
	}
	return keeper.restore(text), changed
}

// placeholderKeeper hides placeholders behind sentinels while rules run.
type placeholderKeeper struct {
	items []string
}

func (k *placeholderKeeper) add(value string) string {
	k.items = append(k.items, value)
	return "\x00" + strconv.Itoa(len(k.items)-1) + "\x00"
}

func (k *placeholderKeeper) restore(text string) string {
	if len(k.items) == 0 {
		return text
	}
	return sentinelRe.ReplaceAllStringFunc(text, func(match string) string {
		index, err := strconv.Atoi(match[1 : len(match)-1])
		if err != nil || index < 0 || index >= len(k.items) {
			return match
		}
		return k.items[index]
	})
}

var sentinelRe = regexp.MustCompile("\x00([0-9]+)\x00")

// remember returns the stable placeholder for a secret and keeps the reverse
// mapping for tool_call.
func (e *engine) remember(secret, friendly string) string {
	name := placeholder(e.key, secret, friendly)
	if _, exists := e.byName[name]; !exists {
		e.byName[name] = secret
		e.order = append(e.order, name)
		sort.SliceStable(e.order, func(i, j int) bool { return len(e.order[i]) > len(e.order[j]) })
	}
	return name
}

func (e *engine) unmaskLocked(value any) {
	if len(e.byName) == 0 {
		return
	}
	switch v := value.(type) {
	case string:
		_ = e.unmaskString(v) // maps are edited by the caller; strings are not
	case map[string]any:
		for key, item := range v {
			if text, ok := item.(string); ok {
				v[key] = e.unmaskString(text)
				continue
			}
			e.unmaskLocked(item)
		}
	case []any:
		for index := range v {
			if text, ok := v[index].(string); ok {
				v[index] = e.unmaskString(text)
				continue
			}
			e.unmaskLocked(v[index])
		}
	}
}

func (e *engine) unmaskString(text string) string {
	if !strings.Contains(text, "$$") {
		return text
	}
	for _, name := range e.order {
		if strings.Contains(text, name) {
			text = strings.ReplaceAll(text, name, e.byName[name])
		}
	}
	return text
}

func loadRules(cwd string) []rule {
	var out []rule
	seen := map[string]bool{}
	add := func(r rule) {
		if r.text != "" {
			if len(r.text) < minSecretLen || seen[r.text] {
				return
			}
			seen[r.text] = true
		}
		out = append(out, r)
	}
	home, err := os.UserHomeDir()
	if err == nil {
		for _, path := range []string{
			filepath.Join(cwd, ".pig", "secrets.yml"),
			filepath.Join(home, ".pig", "secrets.yml"),
			filepath.Join(cwd, ".pig", "secrets.json"),
			filepath.Join(home, ".pig", "secrets.json"),
		} {
			for _, entry := range loadFile(path) {
				add(entry)
			}
		}
	}
	for _, pair := range os.Environ() {
		name, value, ok := strings.Cut(pair, "=")
		if !ok || len(value) < minSecretLen || !credentialEnvRe.MatchString(name) {
			continue
		}
		add(rule{text: value, friendly: name})
	}
	add(rule{re: builtinSecretRe, friendly: "Credential"})
	// Longest literal first so a short secret cannot split a longer one.
	sort.SliceStable(out, func(i, j int) bool {
		return len(out[i].text) > len(out[j].text)
	})
	return out
}

func loadFile(path string) []rule {
	raw, err := os.ReadFile(path)
	if err != nil {
		return nil
	}
	if strings.HasSuffix(path, ".json") {
		return parseJSON(raw)
	}
	return parseYAML(string(raw))
}

func parseJSON(raw []byte) []rule {
	var entries []struct {
		Type         string `json:"type"`
		Content      string `json:"content"`
		Mode         string `json:"mode"`
		Flags        string `json:"flags"`
		FriendlyName string `json:"friendlyName"`
	}
	if json.Unmarshal(raw, &entries) != nil {
		return nil
	}
	var out []rule
	for _, entry := range entries {
		if entry.Content == "" || entry.Mode == "replace" {
			continue
		}
		rule := rule{friendly: entry.FriendlyName}
		if entry.Type == "regex" {
			pattern, flags := splitRegex(entry.Content)
			re, err := compileRegex(pattern, flags)
			if err != nil {
				continue
			}
			rule.re = re
		} else {
			rule.text = entry.Content
		}
		out = append(out, rule)
	}
	return out
}

// parseYAML reads the oh-my-pi `secrets.yml` subset.
func parseYAML(text string) []rule {
	var out []rule
	var current map[string]string
	flush := func() {
		if current == nil {
			return
		}
		if current["mode"] != "replace" && current["content"] != "" {
			rule := rule{friendly: current["friendlyName"]}
			if current["type"] == "regex" {
				pattern, flags := splitRegex(current["content"])
				if re, err := compileRegex(pattern, flags); err == nil {
					rule.re = re
				} else {
					current = nil
					return
				}
			} else {
				rule.text = current["content"]
			}
			out = append(out, rule)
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

func splitRegex(content string) (string, string) {
	content = strings.TrimSpace(content)
	if len(content) >= 2 && strings.HasPrefix(content, "/") {
		if end := strings.LastIndex(content, "/"); end > 0 {
			return content[1:end], content[end+1:]
		}
	}
	return content, ""
}

func compileRegex(pattern, flags string) (*regexp.Regexp, error) {
	keep := strings.Map(func(r rune) rune {
		if strings.ContainsRune("ims", r) {
			return r
		}
		return -1
	}, flags)
	if keep != "" {
		pattern = "(?" + keep + ")" + pattern
	}
	return regexp.Compile(pattern)
}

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

func placeholder(key []byte, secret, friendly string) string {
	sum := sha256.Sum256(append(append([]byte(nil), key...), secret...))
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
