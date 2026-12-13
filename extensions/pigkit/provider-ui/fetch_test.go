package providerui

import (
	"os"
	"path/filepath"
	"testing"
)

// A key typed into the provider window must never run as a command: the
// bang is kept literal through the save and the model fetch.
func TestLiteralValueKeepsTheBang(t *testing.T) {
	marker := filepath.Join(t.TempDir(), "pwned")
	got := resolveValue(literalValue("!touch " + marker))
	if got != "!touch "+marker {
		t.Fatalf("resolved to %q, want the literal bang", got)
	}
	if _, err := os.Stat(marker); err == nil {
		t.Fatal("a form apiKey executed a shell command")
	}
	// The escape does not break an ordinary key or env expansion.
	if got := literalValue("sk-live"); got != "sk-live" {
		t.Fatalf("plain key changed: %q", got)
	}
	t.Setenv("PIG_TEST_KEY_UI", "sk-env")
	if got := resolveValue(literalValue("$PIG_TEST_KEY_UI")); got != "sk-env" {
		t.Fatalf("env expansion = %q", got)
	}
}
