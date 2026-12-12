package secrets

import (
	"testing"
)

func withKey(t *testing.T, key string) {
	t.Helper()
	state.mu.Lock()
	state.key = []byte(key)
	state.mu.Unlock()
}

func TestPlaceholderMatchesTheRelay(t *testing.T) {
	withKey(t, "0123456789abcdef0123456789abcdef")
	got := placeholder("sk-abcdef1234567890", "OPENAI_API_KEY")
	if got != "$$OPENAI_API_KEY_HRECTVYGHIIX$$" {
		t.Fatalf("placeholder = %q", got)
	}
	if again := placeholder("sk-abcdef1234567890", "OPENAI_API_KEY"); again != got {
		t.Fatalf("placeholder is not stable: %q", again)
	}
}

func TestDeobfuscateRestoresNestedStrings(t *testing.T) {
	withKey(t, "0123456789abcdef0123456789abcdef")
	secret := "sk-abcdef1234567890"
	mark := placeholder(secret, "OPENAI_API_KEY")
	input := map[string]any{
		"command": "curl -H 'Authorization: Bearer " + mark + "' https://example.com",
		"files":   []any{"echo " + mark},
		"n":       float64(1),
	}
	deobfuscateValue(input, map[string]string{mark: secret})
	if got := input["command"].(string); got != "curl -H 'Authorization: Bearer "+secret+"' https://example.com" {
		t.Fatalf("command = %q", got)
	}
	if got := input["files"].([]any)[0].(string); got != "echo "+secret {
		t.Fatalf("files = %q", got)
	}
}

func TestDeobfuscateIgnoresUnknownPlaceholders(t *testing.T) {
	withKey(t, "0123456789abcdef0123456789abcdef")
	input := map[string]any{"command": "echo $$UNKNOWN_ABCDEFGHIJKL$$"}
	deobfuscateValue(input, map[string]string{})
	if got := input["command"].(string); got != "echo $$UNKNOWN_ABCDEFGHIJKL$$" {
		t.Fatalf("command = %q", got)
	}
}

func TestParseYAMLReadsPlainEntriesOnly(t *testing.T) {
	entries := parseYAML(`
- type: plain
  content: sk-live-1234567890
  friendlyName: OPENAI_API_KEY
- type: regex
  content: /company_[a-z]{32}/
`)
	if len(entries) != 1 || entries[0].text != "sk-live-1234567890" {
		t.Fatalf("entries = %+v", entries)
	}
}
