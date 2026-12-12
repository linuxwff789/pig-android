package secrets

import (
	"strings"
	"testing"
)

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
