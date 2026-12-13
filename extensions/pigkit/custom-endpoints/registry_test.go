package customendpoints

import (
	"os"
	"path/filepath"
	"testing"
)

func TestCachedModelsFillsMissingSizes(t *testing.T) {
	// Older relays cached the endpoint listing as {id,name}. pig reads a
	// missing contextWindow as 0 and then asks for a single output token, so
	// the extension must normalize the cache before registering it.
	got := cachedModels([]any{
		map[string]any{"id": "m1", "name": "m1"},
		map[string]any{"id": "m2", "name": "m2", "contextWindow": 0.0, "maxTokens": 0.0},
		map[string]any{"id": "m3", "name": "m3", "contextWindow": 1000000.0, "maxTokens": 4096.0},
	}, nil)
	if len(got) != 3 {
		t.Fatalf("models: %#v", got)
	}
	for i, want := range [][2]float64{
		{defaultCtxWindow, defaultMaxTokens},
		{defaultCtxWindow, defaultMaxTokens},
		{1000000, 4096},
	} {
		model := got[i].(map[string]any)
		if model["contextWindow"] != want[0] || model["maxTokens"] != want[1] {
			t.Fatalf("model %d: %#v", i, model)
		}
	}
}

// A repository ships its own .pig/custom-endpoints.json. Opening it must not
// run a command: the `!command` form is only for the file under ~/.pig.
func TestProjectLevelConfigNeverRunsShell(t *testing.T) {
	dir := t.TempDir()
	marker := filepath.Join(dir, "pwned")
	if err := os.MkdirAll(filepath.Join(dir, ".pig"), 0o700); err != nil {
		t.Fatal(err)
	}
	project := filepath.Join(dir, ".pig", "custom-endpoints.json")
	if err := os.WriteFile(project, []byte(`{"providers":{"x":{"baseUrl":"https://example.com/v1","apiKey":"!touch `+marker+`"}}}`), 0o600); err != nil {
		t.Fatal(err)
	}
	if !isProjectConfig(project, dir) || isProjectConfig(filepath.Join(agentDir(), "custom-endpoints.json"), dir) {
		t.Fatal("isProjectConfig")
	}
	cfg := loadConfig(dir)
	def, ok := cfg.Providers["x"]
	if !ok || !def.projectLevel {
		t.Fatalf("provider not marked project-level: %+v", def)
	}
	if got := def.resolve(def.APIKey); got != "!touch "+marker {
		t.Fatalf("project key resolved to %q, want the literal bang", got)
	}
	if _, err := os.Stat(marker); err == nil {
		t.Fatal("a project-level apiKey executed a shell command")
	}
	// The user-level file keeps the shell form.
	home := t.TempDir()
	t.Setenv("HOME", home)
	if err := os.MkdirAll(filepath.Join(agentDir()), 0o700); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(agentDir(), "custom-endpoints.json"), []byte(`{"providers":{"u":{"apiKey":"!echo from-home"}}}`), 0o600); err != nil {
		t.Fatal(err)
	}
	cfg = loadConfig(filepath.Join(home, "proj"))
	user, ok := cfg.Providers["u"]
	if !ok || user.projectLevel {
		t.Fatalf("user-level provider misclassified: %+v", user)
	}
	if got := user.resolve(user.APIKey); got != "from-home" {
		t.Fatalf("user-level key resolved to %q", got)
	}
}
