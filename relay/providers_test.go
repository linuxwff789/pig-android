package main

import (
	"bufio"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"testing"
)

// The same guarantee for the save path: the key is persisted with the bang
// kept, so neither the auto-fetch after the save nor the auth sync at the
// next start runs it.
func TestSavedProviderKeyNeverRunsShell(t *testing.T) {
	home := t.TempDir()
	s := testSession(t, home)
	if err := os.MkdirAll(filepath.Join(home, ".pig", "agent"), 0o700); err != nil {
		t.Fatal(err)
	}
	marker := filepath.Join(t.TempDir(), "pwned")
	var gotAuth string
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		gotAuth = r.Header.Get("Authorization")
		_, _ = w.Write([]byte(`{"data":[{"id":"m"}]}`))
	}))
	defer server.Close()

	s.saveProvider("save-bang", map[string]any{
		"id":      "x",
		"name":    "X",
		"baseUrl": server.URL + "/v1",
		"api":     "openai-completions",
		"apiKey":  "!touch " + marker,
		"auto":    true,
	})
	if _, err := os.Stat(marker); err == nil {
		t.Fatal("a saved apiKey executed a shell command")
	}
	if want := "Bearer !touch " + marker; gotAuth != want {
		t.Fatalf("Authorization = %q, want %q", gotAuth, want)
	}
	configPath, _, _ := s.providerPaths()
	store, err := readJSONObjectFile(configPath)
	if err != nil {
		t.Fatal(err)
	}
	def, _ := providerMapOf(store)["x"].(map[string]any)
	if def == nil || def["apiKey"] != "$!touch "+marker {
		t.Fatalf("stored key = %#v, want the literal escape", def)
	}
	if got := expandProviderValue(providerString(def, "apiKey")); got != "!touch "+marker {
		t.Fatalf("stored key expands to %q, want the literal bang", got)
	}
}

func TestSaveAutoFetchesModelsWhenCacheIsMissing(t *testing.T) {
	home := t.TempDir()
	s := testSession(t, home)
	if err := os.MkdirAll(filepath.Join(home, ".pig", "agent"), 0o700); err != nil {
		t.Fatal(err)
	}
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != "/v1/models" {
			http.NotFound(w, r)
			return
		}
		if r.Header.Get("Authorization") != "Bearer sk-test" {
			w.WriteHeader(http.StatusUnauthorized)
			return
		}
		_, _ = w.Write([]byte(`{"data":[{"id":"a","context_length":1000},{"id":"b"}]}`))
	}))
	defer server.Close()

	s.saveProvider("save-1", map[string]any{
		"id":      "x",
		"name":    "X",
		"baseUrl": server.URL + "/v1",
		"api":     "openai-completions",
		"apiKey":  "sk-test",
		"auto":    true,
	})

	configPath, cachePath, _ := s.providerPaths()
	if _, err := os.Stat(configPath); err != nil {
		t.Fatalf("provider config not written: %v", err)
	}
	cache, err := readJSONObjectFile(cachePath)
	if err != nil {
		t.Fatal(err)
	}
	entry, _ := cache["x"].(map[string]any)
	if entry == nil {
		t.Fatalf("cache entry missing: %v", cache)
	}
	models, _ := entry["models"].([]any)
	if len(models) != 2 {
		t.Fatalf("models = %v, want 2", models)
	}
}

// A provider draft arrives over the socket. Its apiKey must be used literally:
// `!command` is only honoured for a file the user wrote under ~/.pig.
func TestDraftProviderKeyNeverRunsShell(t *testing.T) {
	s, reader := testSessionWithConn(t)
	marker := filepath.Join(t.TempDir(), "pwned")
	var gotAuth string
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		gotAuth = r.Header.Get("Authorization")
		_, _ = w.Write([]byte(`{"data":[{"id":"m"}]}`))
	}))
	defer server.Close()

	go s.sendProviderModels("refresh-1", map[string]any{
		"id":      "x",
		"baseUrl": server.URL + "/v1",
		"api":     "openai-completions",
		"apiKey":  "!touch " + marker,
	})
	frame := readJSONFrame(t, reader)
	if frame["type"] != "relay_provider_models" {
		t.Fatalf("frame = %v", frame)
	}
	if _, err := os.Stat(marker); err == nil {
		t.Fatal("a draft apiKey executed a shell command")
	}
	if want := "Bearer !touch " + marker; gotAuth != want {
		t.Fatalf("Authorization = %q, want %q", gotAuth, want)
	}
}

// Clicking refresh must leave the new list in the shared cache, so the next
// pig start (or the next open of the provider screen) sees it without a save
// or waiting out the 5-minute TTL.
func TestProviderRefreshPersistsCache(t *testing.T) {
	home := t.TempDir()
	s := testSession(t, home)
	agentDir := filepath.Join(home, ".pig", "agent")
	if err := os.MkdirAll(agentDir, 0o700); err != nil {
		t.Fatal(err)
	}
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		_, _ = w.Write([]byte(`{"data":[{"id":"a","context_length":1000},{"id":"b"}]}`))
	}))
	defer server.Close()
	base := server.URL + "/v1"
	writeFile(t, filepath.Join(agentDir, "custom-endpoints.json"),
		`{"providers":{"x":{"name":"X","baseUrl":"`+base+`","api":"openai-completions","models":"auto"}}}`)
	writeFile(t, filepath.Join(agentDir, "custom-endpoints.cache.json"),
		`{"x":{"fetchedAt":1,"models":[{"id":"old"}]}}`)

	serverConn, client := net.Pipe()
	defer serverConn.Close()
	defer client.Close()
	s.conn = serverConn
	s.out = &connWriter{conn: serverConn}
	s.connGen = 1
	reader := bufio.NewReader(client)

	go s.sendProviderModels("refresh-1", map[string]any{
		"id":      "x",
		"baseUrl": base,
		"api":     "openai-completions",
		"models":  "auto",
	})
	frame := readJSONFrame(t, reader)
	if frame["type"] != "relay_provider_models" {
		t.Fatalf("frame = %v", frame)
	}
	if frame["cacheUpdated"] != true {
		t.Fatalf("cacheUpdated = %v, want true", frame["cacheUpdated"])
	}
	cache, err := readJSONObjectFile(filepath.Join(agentDir, "custom-endpoints.cache.json"))
	if err != nil {
		t.Fatal(err)
	}
	entry, _ := cache["x"].(map[string]any)
	models, _ := entry["models"].([]any)
	if len(models) != 2 {
		t.Fatalf("cached models = %v, want 2", models)
	}

	// A second refresh of the same list must not ask the app to restart pig.
	go s.sendProviderModels("refresh-2", map[string]any{
		"id":      "x",
		"baseUrl": base,
		"api":     "openai-completions",
		"models":  "auto",
	})
	frame = readJSONFrame(t, reader)
	if frame["cacheUpdated"] != false {
		t.Fatalf("second cacheUpdated = %v, want false", frame["cacheUpdated"])
	}
}

func TestLiteralProviderValueKeepsDollarExpansion(t *testing.T) {
	t.Setenv("PIG_TEST_KEY", "sk-env")
	got := expandProviderValue(literalProviderValue("$PIG_TEST_KEY"))
	if got != "sk-env" {
		t.Fatalf("env expansion = %q", got)
	}
	if got := expandProviderValue(literalProviderValue("!echo hi")); got != "!echo hi" {
		t.Fatalf("literal bang = %q", got)
	}
	if got := expandProviderValue("!echo hi"); got != "hi" {
		t.Fatalf("stored bang should still expand: %q", got)
	}
}

func TestProviderShellOutputIsCapped(t *testing.T) {
	// printf is a shell builtin, so this does not depend on PATH or on which
	// coreutils the device has.
	// Zero-padded, so TrimSpace keeps every byte and the length is measurable.
	got := providerRunShell(`printf '%070000d' 1`)
	if len(got) != providerShellMaxOutput {
		t.Fatalf("output = %d bytes, want exactly the %d-byte cap", len(got), providerShellMaxOutput)
	}
}
