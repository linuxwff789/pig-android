package main

import (
	"encoding/json"
	"os"
	"os/exec"
	"path/filepath"
	"testing"
)

func writeSettings(t *testing.T, path string, packages []string) {
	t.Helper()
	doc := map[string]any{
		"defaultModel": "m",
		"packages":     packages,
	}
	encoded, err := json.Marshal(doc)
	if err != nil {
		t.Fatal(err)
	}
	writeFile(t, path, string(encoded))
}

func readPackages(t *testing.T, path string) []string {
	t.Helper()
	raw, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	var doc struct {
		Packages []string `json:"packages"`
	}
	if err := json.Unmarshal(raw, &doc); err != nil {
		t.Fatal(err)
	}
	return doc.Packages
}

func TestSetExtensionEnabledStashesRemovedEntry(t *testing.T) {
	home := t.TempDir()
	s := testSession(t, home)
	writeSettings(t, s.settingsPath, []string{"a", "b"})

	if err := s.setExtensionEnabled("a", "", "", false); err != nil {
		t.Fatal(err)
	}
	if got := readPackages(t, s.settingsPath); len(got) != 1 || got[0] != "b" {
		t.Fatalf("packages after disable = %v", got)
	}
	if stash := s.readStash(); len(stash) != 1 || stash[0] != "a" {
		t.Fatalf("stash after disable = %v", stash)
	}

	if err := s.setExtensionEnabled("a", "", "", true); err != nil {
		t.Fatal(err)
	}
	got := readPackages(t, s.settingsPath)
	if len(got) != 2 || got[0] != "b" || got[1] != "a" {
		t.Fatalf("packages after enable = %v", got)
	}
	if stash := s.readStash(); len(stash) != 0 {
		t.Fatalf("stash after enable = %v", stash)
	}
}

func TestSetExtensionEnabledKeepsUnknownSettings(t *testing.T) {
	home := t.TempDir()
	s := testSession(t, home)
	writeSettings(t, s.settingsPath, []string{"a"})
	if err := s.setExtensionEnabled("a", "", "", false); err != nil {
		t.Fatal(err)
	}
	raw, err := os.ReadFile(s.settingsPath)
	if err != nil {
		t.Fatal(err)
	}
	var doc map[string]any
	if err := json.Unmarshal(raw, &doc); err != nil {
		t.Fatal(err)
	}
	if doc["defaultModel"] != "m" {
		t.Fatalf("unrelated settings were dropped: %v", doc)
	}
}

func TestRemoveExtensionDeletesOnlyInsideExtensionsDir(t *testing.T) {
	home := t.TempDir()
	s := testSession(t, home)
	inside := filepath.Join(s.agentDir(), "extensions", "mine")
	if err := os.MkdirAll(inside, 0o700); err != nil {
		t.Fatal(err)
	}
	outside := filepath.Join(home, "checkout")
	if err := os.MkdirAll(outside, 0o700); err != nil {
		t.Fatal(err)
	}
	writeSettings(t, s.settingsPath, []string{"extensions/mine", "../../checkout"})

	if _, err := s.removeExtension("extensions/mine", true); err != nil {
		t.Fatal(err)
	}
	if _, err := os.Stat(inside); !os.IsNotExist(err) {
		t.Fatalf("extension dir should have been deleted, stat err = %v", err)
	}

	if _, err := s.removeExtension("../../checkout", true); err != nil {
		t.Fatal(err)
	}
	if _, err := os.Stat(outside); err != nil {
		t.Fatalf("a source checkout outside pig must survive: %v", err)
	}
	if got := readPackages(t, s.settingsPath); len(got) != 0 {
		t.Fatalf("packages after removals = %v", got)
	}
}

func TestRemoveExtensionRefusesBuiltin(t *testing.T) {
	home := t.TempDir()
	s := testSession(t, home)
	writeSettings(t, s.settingsPath, []string{"pigkit/codegraph"})
	if _, err := s.removeExtension("pigkit/codegraph", false); err == nil {
		t.Fatal("a built-in extension must not be removable")
	}
}

func TestResolveSourcePath(t *testing.T) {
	agent := "/home/u/.pig/agent"
	if got := resolveSourcePath(agent, "extensions/plan"); got != filepath.Join(agent, "extensions/plan") {
		t.Fatalf("relative source = %q", got)
	}
	for _, spec := range []string{"pigkit/x", "npm:foo", "git+https://x", "@scope/pkg"} {
		if got := resolveSourcePath(agent, spec); got != "" {
			t.Fatalf("%s should not resolve to a directory, got %q", spec, got)
		}
	}
}

// Integration check against the real binary: it catches a renamed field in
// `pig status --json` that a fake fixture would happily keep passing. CI has no
// pig, so it skips there.
func TestExtensionStatusDecodesRealOutput(t *testing.T) {
	pigBin, err := exec.LookPath("pig")
	if err != nil {
		t.Skip("pig is not installed here")
	}
	home := t.TempDir()
	s := &session{
		cwd:          home,
		pigBin:       pigBin,
		settingsPath: filepath.Join(home, ".pig", "agent", "settings.json"),
	}
	status, err := s.extensionStatus(true)
	if err != nil {
		t.Fatalf("status failed: %v", err)
	}
	if len(status.Resources.Items) == 0 {
		t.Skip("no resources installed for this user")
	}
	for _, item := range status.Resources.Items {
		if item.Kind == "" || item.Name == "" || item.Source == "" {
			t.Fatalf("row lost its identity: %+v", item)
		}
		if item.Builtin && item.Deletable {
			t.Fatalf("a built-in must not be deletable: %+v", item)
		}
	}
}

// The embedded installer runs on every relay start. A package the user
// disabled is parked in the stash; re-adding it there made the toggle look
// broken after a restart.
func TestRegisterPigkitPackagesSkipsDisabledEntries(t *testing.T) {
	home := t.TempDir()
	s := testSession(t, home)
	writeSettings(t, s.settingsPath, []string{"pigkit/model-speed"})
	if err := s.writeStash([]string{"pigkit/codegraph"}); err != nil {
		t.Fatal(err)
	}
	target := filepath.Join(s.agentDir(), "pigkit")
	if err := s.registerPigkitPackages(s.agentDir(), target, []string{
		"codegraph", "model-speed", "questionnaire",
	}); err != nil {
		t.Fatal(err)
	}
	got := readPackages(t, s.settingsPath)
	if indexOf(got, "pigkit/codegraph") >= 0 {
		t.Fatalf("disabled package resurrected: %v", got)
	}
	if indexOf(got, "pigkit/questionnaire") < 0 {
		t.Fatalf("missing newly managed package: %v", got)
	}
	if len(got) != 2 {
		t.Fatalf("packages = %v, want model-speed + questionnaire", got)
	}
}

func TestFailedExtensionSourceMapsEmbeddedPackage(t *testing.T) {
	home := t.TempDir()
	s := testSession(t, home)
	writeSettings(t, s.settingsPath, []string{"pigkit/codegraph", "pigkit/model-speed"})
	path := filepath.Join(s.agentDir(), "pigkit", "codegraph")
	stderr := "Error: Failed to load extension \"" + path + "\": go build failed\nHint: Start without extensions"
	source, ok := s.failedExtensionSource(stderr)
	if !ok || source != "pigkit/codegraph" {
		t.Fatalf("source = %q, ok = %v; want pigkit/codegraph", source, ok)
	}
}

func TestFailedExtensionSourceMapsAbsolutePackage(t *testing.T) {
	home := t.TempDir()
	s := testSession(t, home)
	dir := filepath.Join(home, "checkout", "rtk")
	writeSettings(t, s.settingsPath, []string{dir})
	source, ok := s.failedExtensionSource("Failed to load extension \"" + dir + "\": nope")
	if !ok || source != dir {
		t.Fatalf("source = %q, ok = %v; want %q", source, ok, dir)
	}
}

func TestFailedExtensionSourceIgnoresUnrelatedStderr(t *testing.T) {
	home := t.TempDir()
	s := testSession(t, home)
	writeSettings(t, s.settingsPath, []string{"pigkit/codegraph"})
	if source, ok := s.failedExtensionSource("pig crashed: signal killed"); ok {
		t.Fatalf("unexpected source %q", source)
	}
}

// pig has no settings switch for an ambient extension; the app's toggle parks
// the directory so it stops loading, and restores it on re-enable.
func TestDisableAmbientExtensionMovesItsDirectory(t *testing.T) {
	home := t.TempDir()
	s := testSession(t, home)
	dir := filepath.Join(s.agentDir(), "extensions", "plan")
	writeFile(t, filepath.Join(dir, "extension.go"), "package plan\n")
	writeSettings(t, s.settingsPath, []string{dir})

	if err := s.setExtensionEnabled("auto", dir, "plan", false); err != nil {
		t.Fatal(err)
	}
	if _, err := os.Stat(dir); !os.IsNotExist(err) {
		t.Fatalf("directory still present: %v", err)
	}
	parked := filepath.Join(s.agentDir(), ".disabled", "extensions", "plan", "extension.go")
	if _, err := os.Stat(parked); err != nil {
		t.Fatalf("parked copy missing: %v", err)
	}
	if stash := s.readStash(); indexOf(stash, "auto:extensions:plan") < 0 {
		t.Fatalf("stash = %v", stash)
	}
	if got := readPackages(t, s.settingsPath); len(got) != 0 {
		t.Fatalf("packages = %v, want the moved entry dropped", got)
	}

	if err := s.setExtensionEnabled("auto", dir, "plan", true); err != nil {
		t.Fatal(err)
	}
	if _, err := os.Stat(filepath.Join(dir, "extension.go")); err != nil {
		t.Fatalf("not restored: %v", err)
	}
	if stash := s.readStash(); indexOf(stash, "auto:extensions:plan") >= 0 {
		t.Fatalf("stash = %v", stash)
	}
}

// A parked package disappears from `pig status`, so the app would lose the row
// that could switch it back on.
func TestAppendDisabledResourcesListsParkedEntries(t *testing.T) {
	home := t.TempDir()
	s := testSession(t, home)
	if err := s.writeStash([]string{
		"pigkit/codegraph",
		"auto:extensions:plan",
		filepath.Join(home, "checkout", "rtk"),
	}); err != nil {
		t.Fatal(err)
	}
	var status pigStatus
	s.appendDisabledResources(&status)
	if status.Resources.Disabled != 3 {
		t.Fatalf("disabled = %d, want 3", status.Resources.Disabled)
	}
	byName := map[string]extResource{}
	for _, item := range status.Resources.Items {
		byName[item.Name] = item
	}
	if item, ok := byName["codegraph"]; !ok || item.Source != "pigkit/codegraph" || item.Enabled {
		t.Fatalf("codegraph row = %+v", item)
	}
	if item, ok := byName["plan"]; !ok || item.Source != "auto" || item.Kind != "extensions" {
		t.Fatalf("plan row = %+v", item)
	}
	if item, ok := byName["rtk"]; !ok || item.Source != filepath.Join(home, "checkout", "rtk") {
		t.Fatalf("rtk row = %+v", item)
	}
}

func TestBuiltinExtensionDescriptions(t *testing.T) {
	for _, source := range []string{"pigkit/secrets", "pigkit/i18n", "plan"} {
		item := &extResource{Source: source}
		describeExtension(item)
		if item.Description == "" || item.DescriptionEn == "" {
			t.Fatalf("%s has no description: %+v", source, item)
		}
	}
}

func TestUserExtensionDescriptionFile(t *testing.T) {
	dir := t.TempDir()
	if err := os.WriteFile(filepath.Join(dir, "description.txt"), []byte("做一件事\n第二行会被忽略"), 0o600); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(dir, "description.en.txt"), []byte("Does one thing"), 0o600); err != nil {
		t.Fatal(err)
	}
	item := &extResource{Source: "my/ext", Path: dir}
	describeExtension(item)
	if item.Description != "做一件事" {
		t.Fatalf("zh description = %q", item.Description)
	}
	if item.DescriptionEn != "Does one thing" {
		t.Fatalf("en description = %q", item.DescriptionEn)
	}
}

func TestExtensionMetadataFromPackageJSON(t *testing.T) {
	home := t.TempDir()
	root := filepath.Join(home, "checkout", "pkg")
	ext := filepath.Join(root, "extensions", "sample")
	if err := os.MkdirAll(ext, 0o700); err != nil {
		t.Fatal(err)
	}
	writeFile(t, filepath.Join(root, "package.json"), `{
		"name": "@me/sample-pkg",
		"version": "2.3.4",
		"description": "Sample description",
		"author": {"name": "Tester"},
		"license": "MIT",
		"repository": {"url": "https://github.com/me/sample"}
	}`)
	item := &extResource{Source: root, Path: ext}
	extensionMetadata(item, filepath.Join(home, ".pig", "agent"))
	if item.Version != "2.3.4" || item.Author != "Tester" ||
		item.License != "MIT" || item.Homepage != "https://github.com/me/sample" ||
		item.Description != "Sample description" {
		t.Fatalf("metadata = %+v", item)
	}

	// Package source relative to the agent directory is resolved too.
	agent := filepath.Join(home, ".pig", "agent")
	rel := "../../checkout/pkg"
	item2 := &extResource{Source: rel, Path: ext}
	extensionMetadata(item2, agent)
	if item2.Version != "2.3.4" {
		t.Fatalf("relative package version = %q", item2.Version)
	}

	builtin := &extResource{Source: "pigkit/model-speed", Path: filepath.Join(agent, "pigkit", "model-speed")}
	extensionMetadata(builtin, agent)
	if builtin.Version == "" {
		t.Fatal("builtin version should follow relay build version")
	}
}
