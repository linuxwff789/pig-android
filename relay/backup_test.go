package main

import (
	"archive/tar"
	"bytes"
	"compress/gzip"
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"os"
	"path/filepath"
	"strings"
	"sync/atomic"
	"testing"
)

func testSession(t *testing.T, home string) *session {
	t.Helper()
	agent := filepath.Join(home, ".pig", "agent")
	ui := filepath.Join(home, ".pig", "android-ui")
	return newSession("token", home, ui, filepath.Join(agent, "sessions"), "/bin/true")
}

func writeFile(t *testing.T, path, body string) {
	t.Helper()
	if err := os.MkdirAll(filepath.Dir(path), 0o700); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(path, []byte(body), 0o600); err != nil {
		t.Fatal(err)
	}
}

func TestBackupRoundTrip(t *testing.T) {
	home := t.TempDir()
	writeFile(t, filepath.Join(home, ".pig", "agent", "models.json"), `{"providers":{}}`)
	writeFile(t, filepath.Join(home, ".pig", "agent", "auth.json"), `{"key":"sk-test"}`)
	writeFile(t, filepath.Join(home, ".pig", "agent", "sessions", "proj", "s1.jsonl"), `{"id":"s1"}`)
	writeFile(t, filepath.Join(home, ".pig", "state", "pig-standard", "login.json"), `{"user":"u"}`)
	writeFile(t, filepath.Join(home, ".pig", "android-ui", "theme", "base.json"), `{"name":"base"}`)
	writeFile(t, filepath.Join(home, ".pig", "agent", "crash-output", "boom.txt"), "skip me")
	writeFile(t, filepath.Join(home, ".pig", "agent", "exit.log"), "skip me too")

	s := testSession(t, home)
	var buf bytes.Buffer
	entries, err := s.newBackupFilter(true, true).write(&buf)
	if err != nil {
		t.Fatalf("write: %v", err)
	}
	if entries != 5 {
		t.Fatalf("entries = %d, want 5", entries)
	}

	var names []string
	gz, err := gzip.NewReader(bytes.NewReader(buf.Bytes()))
	if err != nil {
		t.Fatal(err)
	}
	tr := tar.NewReader(gz)
	for {
		hdr, err := tr.Next()
		if err != nil {
			break
		}
		names = append(names, hdr.Name)
	}
	joined := strings.Join(names, "\n")
	if strings.Contains(joined, "crash-output") || strings.Contains(joined, "exit.log") {
		t.Fatalf("excluded files present: %s", joined)
	}
	if !strings.Contains(joined, ".pig/agent/auth.json") {
		t.Fatalf("auth.json missing (secrets must be backed up): %s", joined)
	}

	// Restore into a fresh home and compare.
	home2 := t.TempDir()
	if err := os.WriteFile(filepath.Join(home2, "archive.tar.gz"), buf.Bytes(), 0o600); err != nil {
		t.Fatal(err)
	}
	if _, err := extractArchive(filepath.Join(home2, "archive.tar.gz"), home2); err != nil {
		t.Fatalf("extract: %v", err)
	}
	for _, rel := range []string{
		".pig/agent/models.json",
		".pig/agent/auth.json",
		".pig/agent/sessions/proj/s1.jsonl",
		".pig/state/pig-standard/login.json",
		".pig/android-ui/theme/base.json",
	} {
		got, err := os.ReadFile(filepath.Join(home2, rel))
		if err != nil {
			t.Fatalf("%s: %v", rel, err)
		}
		if len(got) == 0 {
			t.Fatalf("%s is empty", rel)
		}
	}
}

func TestBackupWithoutSessions(t *testing.T) {
	home := t.TempDir()
	writeFile(t, filepath.Join(home, ".pig", "agent", "settings.json"), `{}`)
	writeFile(t, filepath.Join(home, ".pig", "agent", "sessions", "proj", "s1.jsonl"), `{"id":"s1"}`)
	s := testSession(t, home)
	var buf bytes.Buffer
	if _, err := s.newBackupFilter(false, false).write(&buf); err != nil {
		t.Fatal(err)
	}
	gz, err := gzip.NewReader(bytes.NewReader(buf.Bytes()))
	if err != nil {
		t.Fatal(err)
	}
	tr := tar.NewReader(gz)
	for {
		hdr, err := tr.Next()
		if err != nil {
			break
		}
		if strings.HasPrefix(hdr.Name, ".pig/agent/sessions/") || strings.HasPrefix(hdr.Name, ".pig/android-ui/") {
			t.Fatalf("unexpected entry %q", hdr.Name)
		}
	}
}

func TestExtractRejectsTraversal(t *testing.T) {
	home := t.TempDir()
	var buf bytes.Buffer
	gz := gzip.NewWriter(&buf)
	tw := tar.NewWriter(gz)
	add := func(name, body string) {
		hdr := &tar.Header{Name: name, Mode: 0o600, Size: int64(len(body)), Typeflag: tar.TypeReg}
		if err := tw.WriteHeader(hdr); err != nil {
			t.Fatal(err)
		}
		if _, err := tw.Write([]byte(body)); err != nil {
			t.Fatal(err)
		}
	}
	add("../escape.txt", "no")
	add(".pig/../../escape2.txt", "no")
	add("/tmp/escape3.txt", "no")
	add("other/escape4.txt", "no")
	add(".pig/agent/ok.json", "yes")
	if err := tw.Close(); err != nil {
		t.Fatal(err)
	}
	if err := gz.Close(); err != nil {
		t.Fatal(err)
	}
	archive := filepath.Join(home, "a.tar.gz")
	if err := os.WriteFile(archive, buf.Bytes(), 0o600); err != nil {
		t.Fatal(err)
	}
	entries, err := extractArchive(archive, home)
	if err != nil {
		t.Fatalf("extract: %v", err)
	}
	if entries != 1 {
		t.Fatalf("entries = %d, want 1", entries)
	}
	for _, p := range []string{
		filepath.Join(home, "..", "escape.txt"),
		filepath.Join(home, "..", "escape2.txt"),
		filepath.Join(home, "other", "escape4.txt"),
	} {
		if _, err := os.Stat(p); err == nil {
			t.Fatalf("traversal entry written: %s", p)
		}
	}
	if _, err := os.Stat("/tmp/escape3.txt"); err == nil {
		t.Fatal("absolute entry written")
	}
	if _, err := os.Stat(filepath.Join(home, ".pig", "agent", "ok.json")); err != nil {
		t.Fatalf("legitimate entry missing: %v", err)
	}
}

func TestChunkWriterSplitsAndChecksums(t *testing.T) {
	var frames []frame
	var cancel atomic.Bool
	w := &chunkWriter{
		send: func(v any) error {
			frames = append(frames, v.(frame))
			return nil
		},
		id:     "b1",
		cancel: &cancel,
		sha:    sha256.New(),
	}
	payload := bytes.Repeat([]byte("abcdef"), (backupChunkSize/6)*2+10)
	if _, err := w.Write(payload); err != nil {
		t.Fatal(err)
	}
	if err := w.Close(); err != nil {
		t.Fatal(err)
	}
	if len(frames) != 3 {
		t.Fatalf("chunks = %d, want 3", len(frames))
	}
	var joined []byte
	for _, f := range frames {
		chunk, err := base64.StdEncoding.DecodeString(f["data"].(string))
		if err != nil {
			t.Fatal(err)
		}
		joined = append(joined, chunk...)
	}
	if !bytes.Equal(joined, payload) {
		t.Fatal("chunk payload mismatch")
	}
	sum := sha256.Sum256(payload)
	if w.checksum() != hex.EncodeToString(sum[:]) {
		t.Fatal("checksum mismatch")
	}

	cancel.Store(true)
	if _, err := w.Write([]byte("x")); err == nil {
		t.Fatal("expected cancellation error")
	}
}

func TestSanitizeRestoredSettings(t *testing.T) {
	home := t.TempDir()
	agent := filepath.Join(home, ".pig", "agent")
	writeFile(t, filepath.Join(agent, "extensions", "plan", ".embedded-hash"), "relay")
	settings := filepath.Join(agent, "settings.json")
	writeFile(t, settings, `{"packages":["pigkit/model-speed",`+
		`"../../dev/pig-android/extensions/plan",`+
		`"../../dev/pig-android/extensions/rtk"]}`)

	removed, warning := sanitizeRestoredSettings(home)
	if warning != "" {
		t.Fatalf("unexpected warning: %s", warning)
	}
	if len(removed) != 1 || removed[0] != "../../dev/pig-android/extensions/plan" {
		t.Fatalf("removed = %v", removed)
	}
	data, err := os.ReadFile(settings)
	if err != nil {
		t.Fatal(err)
	}
	var got struct {
		Packages []string `json:"packages"`
	}
	if err := json.Unmarshal(data, &got); err != nil {
		t.Fatal(err)
	}
	joined := strings.Join(got.Packages, "\n")
	if strings.Contains(joined, "dev/pig-android/extensions/plan") {
		t.Fatalf("checkout plan still present: %v", got.Packages)
	}
	for _, want := range []string{"pigkit/model-speed", "../../dev/pig-android/extensions/rtk", "extensions/plan"} {
		if !strings.Contains(joined, want) {
			t.Fatalf("%q missing from %v", want, got.Packages)
		}
	}

	// Without the relay's embedded copy there is nothing to conflict with.
	other := t.TempDir()
	otherAgent := filepath.Join(other, ".pig", "agent")
	otherSettings := filepath.Join(otherAgent, "settings.json")
	writeFile(t, otherSettings, `{"packages":["../../dev/pig-android/extensions/plan"]}`)
	removed, warning = sanitizeRestoredSettings(other)
	if len(removed) != 0 || warning != "" {
		t.Fatalf("unexpected change without embedded plan: %v %q", removed, warning)
	}
}

func TestBackupIncludesAllInstalledPlugins(t *testing.T) {
	home := t.TempDir()
	agent := filepath.Join(home, ".pig", "agent")
	// Relay-managed pigkit root + one managed package, plus a user package
	// sitting next to it. Every plugin file must be backed up now so a restore
	// reproduces the plugin set exactly.
	writeFile(t, filepath.Join(agent, "pigkit", "go.mod"), "module example.com/pigkit\n")
	writeFile(t, filepath.Join(agent, "pigkit", ".embedded-hash"), "relay")
	writeFile(t, filepath.Join(agent, "pigkit", "managed", "extension.go"), "package managed")
	writeFile(t, filepath.Join(agent, "pigkit", "managed", ".embedded-hash"), "relay")
	writeFile(t, filepath.Join(agent, "pigkit", "mine", "extension.go"), "package mine")
	writeFile(t, filepath.Join(agent, "extensions", "plan", "extension.go"), "package plan")
	writeFile(t, filepath.Join(agent, "extensions", "plan", ".embedded-hash"), "relay")
	writeFile(t, filepath.Join(agent, "extensions", "pi-permission-system", "config.json"), "{}")

	s := testSession(t, home)
	var buf bytes.Buffer
	if _, err := s.newBackupFilter(true, true).write(&buf); err != nil {
		t.Fatal(err)
	}
	gz, err := gzip.NewReader(bytes.NewReader(buf.Bytes()))
	if err != nil {
		t.Fatal(err)
	}
	tr := tar.NewReader(gz)
	var names []string
	for {
		hdr, err := tr.Next()
		if err != nil {
			break
		}
		names = append(names, hdr.Name)
	}
	joined := strings.Join(names, "\n")
	for _, want := range []string{
		".pig/agent/pigkit/mine/extension.go",
		".pig/agent/pigkit/managed/extension.go",
		".pig/agent/pigkit/managed/.embedded-hash",
		".pig/agent/pigkit/go.mod",
		".pig/agent/pigkit/.embedded-hash",
		".pig/agent/extensions/plan/extension.go",
		".pig/agent/extensions/plan/.embedded-hash",
		".pig/agent/extensions/pi-permission-system/config.json",
	} {
		if !strings.Contains(joined, want) {
			t.Fatalf("%q missing from archive:\n%s", want, joined)
		}
	}
}

func TestExternalPluginBackupRestore(t *testing.T) {
	home := t.TempDir()
	agent := filepath.Join(home, ".pig", "agent")
	extDir := filepath.Join(home, "dev", "plugins", "rtk")
	writeFile(t, filepath.Join(extDir, "extension.go"), "package rtk")
	writeFile(t, filepath.Join(extDir, "go.mod"), "module rtk")
	// node_modules is skipped from the snapshot and must survive a restore.
	writeFile(t, filepath.Join(extDir, "node_modules", "x.js"), "ignored")
	writeFile(t, filepath.Join(agent, "settings.json"), `{"packages":["../../dev/plugins/rtk"]}`)

	s := testSession(t, home)
	filter := s.newBackupFilter(true, true)
	manifest, _, _ := filter.buildManifest(nil)
	if _, ok := manifest.Files[".pig/agent/.external-plugins/rtk-"+externalRootID("dev/plugins/rtk")[len("rtk-"):]+"/extension.go"]; !ok && len(manifest.Files) == 0 {
		t.Fatal("no files in manifest")
	}
	var buf bytes.Buffer
	if _, _, err := filter.writePackage(&buf, backupArchiveMeta{
		Version: backupManifestVersion, Kind: backupKindFull, Created: 1,
		External: filter.externalMeta(),
	}, nil); err != nil {
		t.Fatal(err)
	}

	// Restore on a fresh device; the plugin must return to its original path.
	home2 := t.TempDir()
	archive := filepath.Join(home2, "a.tar.gz")
	if err := os.WriteFile(archive, buf.Bytes(), 0o600); err != nil {
		t.Fatal(err)
	}
	if _, err := extractArchive(archive, home2); err != nil {
		t.Fatal(err)
	}
	for _, rel := range []string{"dev/plugins/rtk/extension.go", "dev/plugins/rtk/go.mod"} {
		if _, err := os.Stat(filepath.Join(home2, rel)); err != nil {
			t.Fatalf("restored external plugin file %s missing: %v", rel, err)
		}
	}
	if _, err := os.Stat(filepath.Join(home2, "dev/plugins/rtk/node_modules/x.js")); !os.IsNotExist(err) {
		t.Fatalf("skipped node_modules unexpectedly restored")
	}
}

func backupArchiveNames(t *testing.T, s *session, sessions, ui bool) map[string]bool {
	t.Helper()
	var buf bytes.Buffer
	if _, err := s.newBackupFilter(sessions, ui).write(&buf); err != nil {
		t.Fatalf("write: %v", err)
	}
	gz, err := gzip.NewReader(bytes.NewReader(buf.Bytes()))
	if err != nil {
		t.Fatal(err)
	}
	names := map[string]bool{}
	tr := tar.NewReader(gz)
	for {
		hdr, err := tr.Next()
		if err != nil {
			break
		}
		names[hdr.Name] = true
	}
	return names
}

// A config file next to ~/.pig/agent (where secrets.yml lives) must be saved,
// while the pig binary, caches and shipped docs are not.
func TestBackupTakesWholePigTree(t *testing.T) {
	home := t.TempDir()
	writeFile(t, filepath.Join(home, ".pig", "secrets.yml"), "content: sk-live-1234567890")
	writeFile(t, filepath.Join(home, ".pig", "pig.bak-1.0.0"), "binary")
	writeFile(t, filepath.Join(home, ".pig", "cache", "big.bin"), "cache")
	writeFile(t, filepath.Join(home, ".pig", "docs", "readme.md"), "docs")
	writeFile(t, filepath.Join(home, ".pig", "backup", "old.tar.zst"), "backup")
	writeFile(t, filepath.Join(home, ".pig", "agent", "settings.json"), "{}")

	names := backupArchiveNames(t, testSession(t, home), false, false)
	if !names[".pig/secrets.yml"] {
		t.Fatalf("secrets.yml missing: %v", names)
	}
	if !names[".pig/agent/settings.json"] {
		t.Fatalf("agent settings missing: %v", names)
	}
	for _, bad := range []string{".pig/pig.bak-1.0.0", ".pig/cache/big.bin", ".pig/docs/readme.md", ".pig/backup/old.tar.zst"} {
		if names[bad] {
			t.Fatalf("%s should be excluded: %v", bad, names)
		}
	}
}
