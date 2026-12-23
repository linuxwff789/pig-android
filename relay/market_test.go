package main

import (
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"testing"
)

func TestMarketSourceAllowed(t *testing.T) {
	allowed := []string{
		"git:https://github.com/linuxwff789/pig-extensions.git#subdirectory=extensions/rtk",
		"https://example.com/plugin.zip",
		"npm:@scope/plugin",
	}
	for _, source := range allowed {
		if !marketSourceAllowed(source) {
			t.Fatalf("%q should be allowed", source)
		}
	}
	denied := []string{
		"/home/me/extensions/rtk",
		"~/extensions/rtk",
		"git:file:///etc/passwd",
		"javascript:alert(1)",
		"-e",
	}
	for _, source := range denied {
		if marketSourceAllowed(source) {
			t.Fatalf("%q should be denied", source)
		}
	}
}

func TestMarketIndexFetchFiltersAndCaches(t *testing.T) {
	hits := 0
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		hits++
		_ = json.NewEncoder(w).Encode(marketIndex{
			Schema: 1,
			Name:   "test market",
			Plugins: []marketPlugin{
				{ID: "rtk", Name: "rtk", Version: "0.2.0", Source: "git:https://example.com/repo.git#subdirectory=rtk"},
				{ID: "bad", Name: "bad", Version: "1.0.0", Source: "/tmp/local-plugin"},
			},
		})
	}))
	defer server.Close()
	t.Setenv("PIG_MARKET_URL", server.URL)

	home := t.TempDir()
	s := testSession(t, home)
	index, source, err := s.fetchMarketIndex(true)
	if err != nil {
		t.Fatal(err)
	}
	if source != server.URL {
		t.Fatalf("source = %q", source)
	}
	if len(index.Plugins) != 1 || index.Plugins[0].ID != "rtk" {
		t.Fatalf("plugins = %+v", index.Plugins)
	}
	// The second read is served from the in-memory cache.
	if _, _, err := s.fetchMarketIndex(false); err != nil {
		t.Fatal(err)
	}
	if hits != 1 {
		t.Fatalf("server hits = %d, want 1", hits)
	}
	plugin, err := s.findMarketPlugin("rtk")
	if err != nil || plugin.Version != "0.2.0" {
		t.Fatalf("findMarketPlugin = %+v, %v", plugin, err)
	}
	if _, err := s.findMarketPlugin("missing"); err == nil {
		t.Fatal("missing plugin did not fail")
	}
}

func TestWriteMarketState(t *testing.T) {
	home := t.TempDir()
	s := testSession(t, home)
	if err := os.MkdirAll(s.agentDir(), 0o755); err != nil {
		t.Fatal(err)
	}
	plugin := &marketPlugin{ID: "rtk", Version: "0.2.0", Source: "git:https://example.com/repo.git#subdirectory=rtk"}
	if err := s.writeMarketState(plugin); err != nil {
		t.Fatal(err)
	}
	raw, err := os.ReadFile(filepath.Join(s.agentDir(), "market-state.json"))
	if err != nil {
		t.Fatal(err)
	}
	var state map[string]map[string]any
	if err := json.Unmarshal(raw, &state); err != nil {
		t.Fatal(err)
	}
	if state["rtk"]["version"] != "0.2.0" {
		t.Fatalf("state = %+v", state)
	}
}

func TestMarketFramesIndexAndInstall(t *testing.T) {
	hits := 0
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		hits++
		_ = json.NewEncoder(w).Encode(marketIndex{
			Schema: 1,
			Plugins: []marketPlugin{{
				ID: "rtk", Name: "rtk", Version: "0.2.0",
				Source: "https://example.com/rtk.zip",
			}},
		})
	}))
	defer server.Close()
	t.Setenv("PIG_MARKET_URL", server.URL)

	s, reader := testSessionWithConn(t)
	fakePig := filepath.Join(t.TempDir(), "pig")
	if err := os.WriteFile(fakePig, []byte("#!/bin/sh\nexit 0\n"), 0o755); err != nil {
		t.Fatal(err)
	}
	s.pigBin = fakePig

	go s.handleClientLine([]byte(`{"type":"relay_market_index","id":"m1"}`))
	indexFrame := readJSONFrame(t, reader)
	if indexFrame["type"] != "relay_market_index" || indexFrame["id"] != "m1" {
		t.Fatalf("index frame: %#v", indexFrame)
	}

	go s.handleClientLine([]byte(`{"type":"relay_market_install","id":"m2","plugin":"rtk"}`))
	doneFrame := readJSONFrame(t, reader)
	if doneFrame["type"] != "relay_market_done" || doneFrame["action"] != "install" || doneFrame["plugin"] != "rtk" {
		t.Fatalf("install frame: %#v", doneFrame)
	}
	if _, err := os.Stat(filepath.Join(s.agentDir(), "market-state.json")); err != nil {
		t.Fatalf("market state not written: %v", err)
	}
}
