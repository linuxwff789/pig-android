package secrets

import (
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"testing"
	"time"

	"github.com/MichaelKinsy/PiG/extensions/sdk"
)

func writeSecretFile(t *testing.T, home, body string) {
	t.Helper()
	path := filepath.Join(home, ".pig", "secrets.yml")
	if err := os.MkdirAll(filepath.Dir(path), 0o700); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(path, []byte(body), 0o600); err != nil {
		t.Fatal(err)
	}
}

func testEngine(rules ...rule) *engine {
	return &engine{
		key:    []byte("0123456789abcdef0123456789abcdef"),
		rules:  rules,
		byName: map[string]string{},
	}
}

func TestPlaceholderMatchesTheRelay(t *testing.T) {
	key := []byte("0123456789abcdef0123456789abcdef")
	got := placeholder(key, "sk-abcdef1234567890", "OPENAI_API_KEY")
	if got != "$$OPENAI_API_KEY_HRECTVYGHIIX$$" {
		t.Fatalf("placeholder = %q", got)
	}
	if again := placeholder(key, "sk-abcdef1234567890", "OPENAI_API_KEY"); again != got {
		t.Fatalf("placeholder is not stable: %q", again)
	}
}

func TestMaskAndUnmaskRoundTrip(t *testing.T) {
	secret := "sk-live-1234567890"
	e := testEngine(rule{text: secret, friendly: "OPENAI_API_KEY"})
	message := map[string]any{
		"role":    "user",
		"content": "please use " + secret + " for this call",
	}
	e.maskLocked(message)
	masked := message["content"].(string)
	if strings.Contains(masked, secret) {
		t.Fatalf("secret leaked: %q", masked)
	}
	if !strings.Contains(masked, "$$OPENAI_API_KEY_") {
		t.Fatalf("placeholder missing: %q", masked)
	}

	input := map[string]any{"command": "curl -H 'Bearer " + masked + "'"}
	e.unmaskLocked(input)
	if got := input["command"].(string); !strings.Contains(got, secret) {
		t.Fatalf("not restored: %q", got)
	}
}

func TestMaskWalksNestedMessages(t *testing.T) {
	secret := "sk-live-1234567890"
	e := testEngine(rule{text: secret, friendly: "KEY"})
	messages := []any{
		map[string]any{
			"role": "user",
			"content": []any{
				map[string]any{"type": "text", "text": "key=" + secret},
			},
		},
	}
	e.maskLocked(messages)
	encoded := messages[0].(map[string]any)["content"].([]any)[0].(map[string]any)["text"].(string)
	if strings.Contains(encoded, secret) {
		t.Fatalf("nested secret leaked: %q", encoded)
	}
}

func TestBuiltinTokenIsMasked(t *testing.T) {
	token := "ghp_" + strings.Repeat("a", 36)
	e := testEngine(rule{re: builtinSecretRe, friendly: "Credential"})
	got, changed := e.maskString("token " + token + " end")
	if !changed || strings.Contains(got, token) {
		t.Fatalf("token not masked: %q", got)
	}
	if !strings.Contains(got, "$$CREDENTIAL_") {
		t.Fatalf("placeholder missing: %q", got)
	}
}

func TestShortValuesAreLeftAlone(t *testing.T) {
	e := testEngine(rule{text: "abc"})
	got, changed := e.maskString("abc")
	if changed || got != "abc" {
		t.Fatalf("short value changed: %q", got)
	}
}

func TestParseYAMLReadsPlainAndRegex(t *testing.T) {
	entries := parseYAML(`
- type: plain
  content: sk-live-1234567890
  friendlyName: OPENAI_API_KEY
- type: regex
  content: /company_[a-z]{32}/
  friendlyName: CompanyToken
`)
	if len(entries) != 2 {
		t.Fatalf("entries = %d, want 2", len(entries))
	}
	if entries[0].text != "sk-live-1234567890" || entries[0].friendly != "OPENAI_API_KEY" {
		t.Fatalf("plain rule = %+v", entries[0])
	}
	if entries[1].re == nil {
		t.Fatalf("regex rule = %+v", entries[1])
	}
}

// A user regex such as [A-Z0-9]{12} must not rewrite the hash inside a
// placeholder, whether the placeholder came from an earlier rule or was
// already in the text.
func TestRulesCannotRewritePlaceholders(t *testing.T) {
	hashRule := rule{re: regexp.MustCompile(`[A-Z0-9]{12}`), friendly: "HASH"}
	e := testEngine(
		rule{text: "sk-live-1234567890", friendly: "KEY"},
		hashRule,
	)
	got, _ := e.maskString("use sk-live-1234567890")
	if strings.Count(got, "$$") != 2 {
		t.Fatalf("placeholder was rewritten: %q", got)
	}
	if !strings.Contains(got, "$$KEY_") {
		t.Fatalf("placeholder missing: %q", got)
	}
	if strings.Contains(got, "$$HASH_") {
		t.Fatalf("hash rule matched the placeholder: %q", got)
	}
}

func TestExistingPlaceholderIsLeftAlone(t *testing.T) {
	e := testEngine(rule{re: regexp.MustCompile(`[A-Z0-9]{12}`), friendly: "HASH"})
	text := "keep $$OPENAI_API_KEY_HRECTVYGHIIX$$ as is"
	got, changed := e.maskString(text)
	if changed || got != text {
		t.Fatalf("existing placeholder changed: %q", got)
	}
}

func TestLiteralSecretInsidePlaceholderIsNotTouched(t *testing.T) {
	// A secret that happens to look like the placeholder alphabet must not
	// rewrite the placeholder text it appears in.
	e := testEngine(rule{text: "ABCDEFGHIJKL", friendly: "LIT"})
	text := "$$KEY_ABCDEFGHIJKL$$"
	got, changed := e.maskString(text)
	if changed || got != text {
		t.Fatalf("placeholder rewritten: %q", got)
	}
}

// A tool call arrives after a full model turn, always longer than the one
// second rule cache; the reverse mapping must survive the reload.
func TestRefreshKeepsTheMapping(t *testing.T) {
	home := t.TempDir()
	t.Setenv("HOME", home)
	writeSecretFile(t, home, "- type: plain\n  content: sk-live-1234567890\n  friendlyName: KEY\n")

	e := &engine{}
	e.refresh(home)
	masked, changed := e.maskString("use sk-live-1234567890")
	if !changed || strings.Contains(masked, "sk-live-1234567890") {
		t.Fatalf("not masked: %q", masked)
	}

	e.checked = time.Now().Add(-2 * time.Second) // the cache has expired
	e.refresh(home)
	if got := e.unmaskString(masked); !strings.Contains(got, "sk-live-1234567890") {
		t.Fatalf("mapping lost after refresh: %q", got)
	}
}

// A relay that masks before pig never shows the extension the secret, so a
// literal rule has to resolve its own placeholder.
func TestLiteralRuleResolvesWithoutSeeingTheSecret(t *testing.T) {
	home := t.TempDir()
	t.Setenv("HOME", home)
	writeSecretFile(t, home, "- type: plain\n  content: sk-live-1234567890\n  friendlyName: KEY\n")

	e := &engine{}
	e.refresh(home)
	seeded := placeholder(e.key, "sk-live-1234567890", "KEY")
	if got := e.unmaskString(seeded); got != "sk-live-1234567890" {
		t.Fatalf("seeded placeholder %q resolved to %q", seeded, got)
	}
}

func TestShortSkTokenIsMasked(t *testing.T) {
	token := "sk-" + strings.Repeat("a", 20)
	e := testEngine(rule{re: builtinSecretRe, friendly: "Credential"})
	got, changed := e.maskString("token " + token + " end")
	if !changed || strings.Contains(got, token) {
		t.Fatalf("token not masked: %q", got)
	}
}

// pi-memory writes MEMORY.md into a system prompt section. A secret that was
// typed in chat, masked for the model, then unmasked into memory_write lands
// in that file literally - and would reach the model on every later turn.
func TestMaskCoversSystemPromptSections(t *testing.T) {
	secret := "sk-live-1234567890"
	e := testEngine(rule{text: secret, friendly: "KEY"})
	// A cwd the engine has already checked keeps refresh from reloading the
	// rules from disk; the test engine is the rule set here.
	e.cwd, e.checked = "/proc", time.Now()
	sections := &sdk.SystemPromptSections{
		{Name: "memory", Value: "## Memory\nAPI_KEY=" + secret + "\n"},
		{Name: "tools", Value: "plain"},
	}
	e.maskPrompt(sections, "/proc")
	if got := (*sections)[0].Value; strings.Contains(got, secret) || !strings.Contains(got, "$$KEY_") {
		t.Fatalf("section not masked: %q", got)
	}
	if got := (*sections)[1].Value; got != "plain" {
		t.Fatalf("untouched section changed: %q", got)
	}
	// The mask is a round trip: a later tool call that repeats the placeholder
	// still gets the real value.
	input := map[string]any{"path": (*sections)[0].Value}
	e.unmaskValue(input, "/proc")
	if got := input["path"].(string); !strings.Contains(got, secret) {
		t.Fatalf("placeholder not restored: %q", got)
	}
}
