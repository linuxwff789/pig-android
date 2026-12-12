package main

import (
	"encoding/json"
	"strings"
	"testing"
)

func testRedactor(rules ...secretRule) *redactor {
	return &redactor{key: []byte("0123456789abcdef0123456789abcdef"), rules: rules}
}

func TestPlaceholderIsStableAndUnguessable(t *testing.T) {
	r := testRedactor(secretRule{text: "sk-abcdef1234567890", friendly: "OPENAI_API_KEY"})
	first := r.placeholder("sk-abcdef1234567890", "OPENAI_API_KEY")
	second := r.placeholder("sk-abcdef1234567890", "OPENAI_API_KEY")
	if first != second {
		t.Fatalf("placeholder changed: %q vs %q", first, second)
	}
	if !strings.HasPrefix(first, "$$OPENAI_API_KEY_") || !strings.HasSuffix(first, "$$") {
		t.Fatalf("placeholder shape = %q", first)
	}
	other := r.placeholder("sk-abcdef1234567891", "OPENAI_API_KEY")
	if other == first {
		t.Fatalf("different secrets share a placeholder")
	}
	// A different key must not reproduce the same placeholder.
	r2 := &redactor{key: []byte("ffffffffffffffffffffffffffffffff")}
	if r2.placeholder("sk-abcdef1234567890", "OPENAI_API_KEY") == first {
		t.Fatalf("placeholder does not depend on the key")
	}
}

// The extension recomputes the placeholder from the same key; if the two
// algorithms drift, tool arguments keep the placeholder and every API call
// fails.
func TestPlaceholderMatchesTheExtension(t *testing.T) {
	r := testRedactor(secretRule{text: "sk-abcdef1234567890", friendly: "OPENAI_API_KEY"})
	if got := r.placeholder("sk-abcdef1234567890", "OPENAI_API_KEY"); got != "$$OPENAI_API_KEY_HRECTVYGHIIX$$" {
		t.Fatalf("placeholder = %q", got)
	}
}

func TestRedactPrefersTheLongestMatch(t *testing.T) {
	short := "abcdefgh"
	long := "abcdefgh12345678"
	r := testRedactor(
		secretRule{text: long},
		secretRule{text: short},
	)
	got := r.redact("token=" + long + " end")
	if strings.Contains(got, long) || strings.Contains(got, short) {
		t.Fatalf("secret leaked: %q", got)
	}
	if strings.Count(got, "$$") != 2 {
		t.Fatalf("want one placeholder, got %q", got)
	}
}

func TestRedactIgnoresShortValues(t *testing.T) {
	r := testRedactor(secretRule{text: "abc"})
	if got := r.redact("abc"); got != "abc" {
		t.Fatalf("short value replaced: %q", got)
	}
}

func TestRedactJSONKeepsNumbersAndReplacesStrings(t *testing.T) {
	r := testRedactor(secretRule{text: "sk-abcdef1234567890", friendly: "KEY"})
	payload := []byte(`{"type":"message_update","ts":1734567890123,"text":"key sk-abcdef1234567890 done"}`)
	out := r.redactJSON(payload)
	if strings.Contains(string(out), "sk-abcdef1234567890") {
		t.Fatalf("secret leaked: %s", out)
	}
	var decoded map[string]any
	decoder := json.NewDecoder(strings.NewReader(string(out)))
	decoder.UseNumber()
	if err := decoder.Decode(&decoded); err != nil {
		t.Fatal(err)
	}
	if decoded["ts"].(json.Number).String() != "1734567890123" {
		t.Fatalf("timestamp changed: %v", decoded["ts"])
	}
	if !strings.Contains(decoded["text"].(string), "$$KEY_") {
		t.Fatalf("text = %q", decoded["text"])
	}
}

func TestRedactJSONLeavesCleanPayloadAlone(t *testing.T) {
	r := testRedactor(secretRule{text: "sk-abcdef1234567890"})
	payload := []byte(`{"type":"ping","n":1}`)
	if got := r.redactJSON(payload); string(got) != string(payload) {
		t.Fatalf("payload rewritten: %s", got)
	}
}

func TestRedactFrameWalksNestedValues(t *testing.T) {
	r := testRedactor(secretRule{text: "sk-abcdef1234567890"})
	frame := map[string]any{
		"type": "relay_log",
		"lines": []any{
			"ok",
			map[string]any{"text": "key sk-abcdef1234567890"},
		},
	}
	got := r.redactFrame(frame).(map[string]any)
	encoded, _ := json.Marshal(got)
	if strings.Contains(string(encoded), "sk-abcdef1234567890") {
		t.Fatalf("secret leaked: %s", encoded)
	}
}

func TestParseSecretYAML(t *testing.T) {
	rules := parseSecretYAML(`
# credentials the app should mask
- type: plain
  content: "sk-live-1234567890"
  friendlyName: OPENAI_API_KEY
- type: regex
  content: /company_[A-Za-z0-9]{32}/
  flags: g
  friendlyName: CompanyToken
- type: plain
  content: replaced-literally
  mode: replace
`)
	if len(rules) != 2 {
		t.Fatalf("rules = %d, want 2", len(rules))
	}
	if rules[0].text != "sk-live-1234567890" || rules[0].friendly != "OPENAI_API_KEY" {
		t.Fatalf("plain rule = %+v", rules[0])
	}
	if rules[1].regex == nil || rules[1].friendly != "COMPANYTOKEN" {
		t.Fatalf("regex rule = %+v", rules[1])
	}
}

func TestRegexRuleRedactsMatches(t *testing.T) {
	pattern, flags := splitRegex("/company_[A-Za-z0-9]{32}/g")
	re, err := compileSecretRegex(pattern, flags)
	if err != nil {
		t.Fatal(err)
	}
	r := testRedactor(secretRule{regex: re, friendly: "CompanyToken"})
	got := r.redact("token company_abcdefghijklmnopqrstuvwxyz012345 ok")
	if strings.Contains(got, "company_") {
		t.Fatalf("regex secret leaked: %q", got)
	}
}

func TestObfuscateReplacesLiteralsOnly(t *testing.T) {
	re, err := compileSecretRegex(`sk-[a-z0-9]{10,}`, "")
	if err != nil {
		t.Fatal(err)
	}
	r := testRedactor(
		secretRule{text: "literal-secret-123", friendly: "LIT"},
		secretRule{regex: re, friendly: "RX"},
	)
	out := r.obfuscate("a literal-secret-123 and sk-abcdefghij")
	if strings.Contains(out, "literal-secret-123") {
		t.Fatalf("literal not replaced: %q", out)
	}
	if !strings.Contains(out, "sk-abcdefghij") {
		t.Fatalf("regex rule must stay reversible=display-only: %q", out)
	}
}

func TestObfuscateJSONLeavesCleanPayloadAlone(t *testing.T) {
	r := testRedactor(secretRule{text: "literal-secret-123"})
	payload := []byte(`{"type":"get_state","id":"1"}`)
	if got := r.obfuscateJSON(payload); string(got) != string(payload) {
		t.Fatalf("payload rewritten: %s", got)
	}
}

func TestObfuscateJSONRewritesPrompt(t *testing.T) {
	r := testRedactor(secretRule{text: "literal-secret-123", friendly: "LIT"})
	payload := []byte(`{"type":"send_prompt","text":"use literal-secret-123 please"}`)
	out := r.obfuscateJSON(payload)
	if strings.Contains(string(out), "literal-secret-123") {
		t.Fatalf("secret leaked to pig: %s", out)
	}
	if !strings.Contains(string(out), "$$LIT_") {
		t.Fatalf("placeholder missing: %s", out)
	}
}
