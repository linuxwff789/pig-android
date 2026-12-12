package main

import (
	"bytes"
	"crypto/rand"
	"crypto/sha256"
	"encoding/base64"
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"regexp"
	"sort"
	"strings"
	"sync"
	"time"
)

// Secret redaction for everything the relay sends to the app.
//
// The model still receives the real value, because pig executes the tools: a
// placeholder there would reach the tool as a literal string. What this guards
// is the app side — transcripts, screenshots, notifications and the exported
// diagnostic log never show the secret, only a stable placeholder such as
// $$OPENAI_API_KEY_A1B2C3D4E5F6$$.
//
// Rules come from `~/.pig/secrets.yml` and `<cwd>/.pig/secrets.yml` (the
// oh-my-pi entry format), from environment variables whose name looks like a
// credential, and from built-in token shapes.

const (
	secretMinLen       = 8
	secretHashLen      = 12
	secretAlphabet     = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
	secretRuleFileName = "secrets.yml"
)

// Built-in shapes: GitHub, GitLab, OpenAI and Anthropic tokens.
var builtinSecretRe = regexp.MustCompile(
	`(?i)(?:gh[opusr]_[a-z0-9_*]{36,}|github_pat_[a-z0-9_*]{36,}|glpat-[a-z0-9_*-]{20,}|sk-proj-[a-z0-9_*-]{36,}|sk-ant-[a-z0-9_*-]{36,}|sk-[a-z0-9_*-]{48,})`,
)

// Names that mark an environment variable as a credential.
var credentialEnvRe = regexp.MustCompile(`(?i)(?:KEY|SECRET|TOKEN|PASSWORD|PASS|AUTH|CREDENTIAL|PRIVATE|OAUTH)(?:_|$)`)

type secretRule struct {
	text     string
	regex    *regexp.Regexp
	friendly string
	// prefix is a literal every match must contain; it makes the fast path
	// (bytes.Contains) possible for regex rules.
	prefix string
}

type redactor struct {
	// The key file is created on first use: a relay that never sees a secret
	// must not add a file to the agent directory (a backup would report it as
	// a change).
	key      []byte
	stateDir string
	keyOnce  sync.Once
	rules    []secretRule
}

// redactState caches the rules; the config files and the environment change
// rarely and a frame is redacted every few milliseconds.
var redactState struct {
	mu        sync.Mutex
	cached    *redactor
	finger    string
	checkedAt time.Time
}

// redactorFor returns the current rules, reloading them at most every two
// seconds or when a config file changes.
func (s *session) redactor() *redactor {
	agentDir := filepath.Dir(s.settingsPath)
	rootDir := filepath.Dir(agentDir)
	projectDir := filepath.Join(s.cwd, ".pig")
	finger := fmt.Sprintf("%s|%s|%d", s.cwd, s.settingsPath, time.Now().Unix()/2)
	redactState.mu.Lock()
	defer redactState.mu.Unlock()
	if redactState.cached != nil && !time.Now().After(redactState.checkedAt) &&
		finger == redactState.finger {
		return redactState.cached
	}
	// Rebuild when the cached rules are older than two seconds; the fingerprint
	// only makes the fast path cheap.
	redactState.cached = buildRedactor(rootDir, projectDir, agentDir)
	redactState.finger = finger
	redactState.checkedAt = time.Now().Add(2 * time.Second)
	return redactState.cached
}

func buildRedactor(rootDir, projectDir, agentDir string) *redactor {
	if v := strings.TrimSpace(os.Getenv("PIG_RELAY_MASK_SECRETS")); v == "0" || strings.EqualFold(v, "false") {
		return &redactor{}
	}
	r := &redactor{stateDir: filepath.Join(rootDir, "state")}
	seen := map[string]bool{}
	add := func(rule secretRule) {
		if rule.text != "" {
			if len(rule.text) < secretMinLen || seen[rule.text] {
				return
			}
			seen[rule.text] = true
		}
		r.rules = append(r.rules, rule)
	}

	for _, file := range []string{
		filepath.Join(projectDir, secretRuleFileName),
		filepath.Join(rootDir, secretRuleFileName),
		filepath.Join(projectDir, "secrets.json"),
		filepath.Join(rootDir, "secrets.json"),
	} {
		for _, rule := range loadSecretRules(file) {
			add(rule)
		}
	}
	for _, entry := range os.Environ() {
		name, value, ok := strings.Cut(entry, "=")
		if !ok || len(value) < secretMinLen || !credentialEnvRe.MatchString(name) {
			continue
		}
		add(secretRule{text: value, friendly: name})
	}
	add(secretRule{regex: builtinSecretRe, friendly: "Credential", prefix: ""})

	// Longest first so a short secret that is a substring of a longer one
	// cannot split the longer match.
	sort.SliceStable(r.rules, func(i, j int) bool {
		return len(r.rules[i].text) > len(r.rules[j].text)
	})
	return r
}

// loadPlaceholderKey reads (or creates) the 32-byte key the placeholders are
// derived from. Without a stable key a secret would get a new placeholder on
// every restart, which makes the transcript unreadable and lets a reader count
// occurrences.
func loadPlaceholderKey(stateDir string) []byte {
	path := filepath.Join(stateDir, "secret-placeholder.key")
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
		return []byte("pig-relay-fallback-secret-key")
	}
	_ = os.MkdirAll(filepath.Dir(path), 0o755)
	_ = os.WriteFile(path, []byte(base64.RawURLEncoding.EncodeToString(key)), 0o600)
	return key
}

// loadSecretRules reads the oh-my-pi `secrets.yml` array shape (or plain JSON).
func loadSecretRules(path string) []secretRule {
	raw, err := os.ReadFile(path)
	if err != nil {
		return nil
	}
	if strings.HasSuffix(path, ".json") {
		return parseSecretJSON(raw)
	}
	return parseSecretYAML(string(raw))
}

func parseSecretJSON(raw []byte) []secretRule {
	var entries []struct {
		Type         string `json:"type"`
		Content      string `json:"content"`
		Mode         string `json:"mode"`
		Replacement  string `json:"replacement"`
		Flags        string `json:"flags"`
		FriendlyName string `json:"friendlyName"`
	}
	if json.Unmarshal(raw, &entries) != nil {
		return nil
	}
	out := make([]secretRule, 0, len(entries))
	for _, entry := range entries {
		if entry.Mode == "replace" || entry.Content == "" {
			// A fixed replacement is for the app's own eye only; redaction keeps
			// the placeholder shape so a reader still knows what it was.
			continue
		}
		rule := secretRule{friendly: friendlyName(entry.FriendlyName)}
		if entry.Type == "regex" {
			pattern, flags := splitRegex(entry.Content)
			re, err := compileSecretRegex(pattern, flags)
			if err != nil {
				continue
			}
			rule.regex = re
		} else {
			rule.text = entry.Content
		}
		out = append(out, rule)
	}
	return out
}

// parseSecretYAML reads the small YAML subset the entry format needs: a list
// of `- key: value` items with optional quoted strings.
func parseSecretYAML(text string) []secretRule {
	var out []secretRule
	var current map[string]string
	flush := func() {
		if current == nil {
			return
		}
		entry := secretRule{friendly: friendlyName(current["friendlyName"])}
		switch current["type"] {
		case "regex":
			pattern, flags := splitRegex(current["content"])
			if re, err := compileSecretRegex(pattern, flags); err == nil {
				entry.regex = re
			} else {
				current = nil
				return
			}
		default:
			entry.text = current["content"]
		}
		if current["mode"] == "replace" {
			current = nil
			return
		}
		out = append(out, entry)
		current = nil
	}
	for _, line := range strings.Split(text, "\n") {
		line = strings.TrimRight(line, " \t\r")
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
		key = strings.TrimSpace(key)
		value = strings.TrimSpace(value)
		if len(value) >= 2 {
			if (value[0] == '"' && value[len(value)-1] == '"') ||
				(value[0] == '\'' && value[len(value)-1] == '\'') {
				value = value[1 : len(value)-1]
			}
		}
		current[key] = value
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

func compileSecretRegex(pattern, flags string) (*regexp.Regexp, error) {
	// JavaScript flags such as `g` have no Go equivalent; `i`, `m` and `s` do.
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

// placeholder derives a stable token from the secret; the key is what makes it
// unguessable, the hash is what makes it stable across restarts.
func (r *redactor) placeholder(secret, friendly string) string {
	sum := sha256.Sum256(append(append([]byte(nil), r.placeholderKey()...), secret...))
	var hash strings.Builder
	for i := 0; i < secretHashLen; i++ {
		hash.WriteByte(secretAlphabet[int(sum[i])%len(secretAlphabet)])
	}
	name := friendlyName(friendly)
	if name != "" {
		return "$$" + name + "_" + hash.String() + "$$"
	}
	return "$$" + hash.String() + "$$"
}

func (r *redactor) placeholderKey() []byte {
	if r.key != nil {
		return r.key
	}
	r.keyOnce.Do(func() {
		r.key = loadPlaceholderKey(r.stateDir)
	})
	return r.key
}

func (r *redactor) redact(text string) string {
	if r == nil || len(r.rules) == 0 || len(text) < secretMinLen {
		return text
	}
	for _, rule := range r.rules {
		if rule.text != "" {
			if strings.Contains(text, rule.text) {
				text = strings.ReplaceAll(text, rule.text, r.placeholder(rule.text, rule.friendly))
			}
			continue
		}
		if rule.regex == nil {
			continue
		}
		if rule.prefix != "" && !strings.Contains(text, rule.prefix) {
			continue
		}
		text = rule.regex.ReplaceAllStringFunc(text, func(match string) string {
			if len(match) < secretMinLen {
				return match
			}
			return r.placeholder(match, rule.friendly)
		})
	}
	return text
}

// likely reports whether a payload can contain a secret at all. Frames are
// written every few milliseconds while a turn streams, so the common case must
// stay a handful of byte searches.
func (r *redactor) likely(payload []byte) bool {
	if r == nil || len(r.rules) == 0 {
		return false
	}
	for _, rule := range r.rules {
		if rule.text != "" {
			if bytes.Contains(payload, []byte(rule.text)) {
				return true
			}
			continue
		}
		if rule.prefix == "" {
			return true
		}
		if bytes.Contains(payload, []byte(rule.prefix)) {
			return true
		}
	}
	return false
}

func (r *redactor) redactValue(value any) any {
	switch v := value.(type) {
	case string:
		return r.redact(v)
	case map[string]any:
		for key, item := range v {
			v[key] = r.redactValue(item)
		}
		return v
	case []any:
		for index := range v {
			v[index] = r.redactValue(v[index])
		}
		return v
	}
	return value
}

// obfuscate replaces literal rules on the way to pig. Regex rules are not
// reversible in the secrets extension, so they stay display-only masking.
func (r *redactor) obfuscate(text string) string {
	if r == nil || len(r.rules) == 0 || len(text) < secretMinLen {
		return text
	}
	for _, rule := range r.rules {
		if rule.text == "" {
			continue
		}
		if strings.Contains(text, rule.text) {
			text = strings.ReplaceAll(text, rule.text, r.placeholder(rule.text, rule.friendly))
		}
	}
	return text
}

func (r *redactor) obfuscateValue(value any) any {
	switch v := value.(type) {
	case string:
		return r.obfuscate(v)
	case map[string]any:
		for key, item := range v {
			v[key] = r.obfuscateValue(item)
		}
		return v
	case []any:
		for index := range v {
			v[index] = r.obfuscateValue(v[index])
		}
		return v
	}
	return value
}

// literalLikely reports whether a payload can contain a reversible secret.
func (r *redactor) literalLikely(payload []byte) bool {
	if r == nil {
		return false
	}
	for _, rule := range r.rules {
		if rule.text != "" && bytes.Contains(payload, []byte(rule.text)) {
			return true
		}
	}
	return false
}

// obfuscateJSON rewrites a serialized client frame before pig reads it.
func (r *redactor) obfuscateJSON(payload []byte) []byte {
	if !r.literalLikely(payload) {
		return payload
	}
	decoder := json.NewDecoder(bytes.NewReader(payload))
	decoder.UseNumber()
	var value any
	if decoder.Decode(&value) != nil {
		return payload
	}
	encoded, err := json.Marshal(r.obfuscateValue(value))
	if err != nil {
		return payload
	}
	return encoded
}

// redactFrame rewrites every string in a control frame.
func (r *redactor) redactFrame(v any) any {
	if r == nil || len(r.rules) == 0 {
		return v
	}
	return r.redactValue(v)
}

// redactJSON rewrites a serialized frame, keeping numbers byte-identical.
func (r *redactor) redactJSON(payload []byte) []byte {
	if !r.likely(payload) {
		return payload
	}
	decoder := json.NewDecoder(bytes.NewReader(payload))
	decoder.UseNumber()
	var value any
	if decoder.Decode(&value) != nil {
		return payload
	}
	encoded, err := json.Marshal(r.redactValue(value))
	if err != nil {
		return payload
	}
	return encoded
}
