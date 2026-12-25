package main

import (
	"archive/tar"
	"bufio"
	"bytes"
	"compress/gzip"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"sync/atomic"
	"testing"
	"time"
)

// collector connects a fake session to a recording reader without blocking send.
func attachCollector(t *testing.T, s *session) <-chan map[string]any {
	t.Helper()
	server, client := net.Pipe()
	s.conn = server
	s.out = &connWriter{conn: server}
	s.connGen = 1
	ch := make(chan map[string]any, 32)
	go func() {
		defer close(ch)
		r := bufio.NewReader(client)
		for {
			line, err := r.ReadBytes('\n')
			if err != nil {
				return
			}
			var frame map[string]any
			if json.Unmarshal(line, &frame) == nil {
				ch <- frame
			}
		}
	}()
	t.Cleanup(func() {
		_ = server.Close()
		_ = client.Close()
	})
	return ch
}

func nextFrame(t *testing.T, ch <-chan map[string]any) map[string]any {
	t.Helper()
	select {
	case frame, ok := <-ch:
		if !ok {
			t.Fatal("frame channel closed")
		}
		return frame
	case <-time.After(3 * time.Second):
		t.Fatal("timed out waiting for frame")
		return nil
	}
}

func writeRawArchive(t *testing.T, entries []struct {
	name string
	body string
}) string {
	t.Helper()
	var buf bytes.Buffer
	gz := gzip.NewWriter(&buf)
	tw := tar.NewWriter(gz)
	for _, entry := range entries {
		hdr := &tar.Header{
			Name: entry.name,
			Mode: 0o600,
			Size: int64(len(entry.body)),
		}
		if err := tw.WriteHeader(hdr); err != nil {
			t.Fatal(err)
		}
		if _, err := tw.Write([]byte(entry.body)); err != nil {
			t.Fatal(err)
		}
	}
	if err := tw.Close(); err != nil {
		t.Fatal(err)
	}
	if err := gz.Close(); err != nil {
		t.Fatal(err)
	}
	path := filepath.Join(t.TempDir(), "a.tar.gz")
	if err := os.WriteFile(path, buf.Bytes(), 0o600); err != nil {
		t.Fatal(err)
	}
	return path
}

func TestMaliciousArchiveExternalRootsCannotEscape(t *testing.T) {
	meta := backupArchiveMeta{
		Version: backupManifestVersion,
		Kind:    backupKindFull,
		Created: 1,
		External: []backupExternalRoot{{
			ID:      "evil",
			RelPath: ".termux",
			Dir:     true,
		}},
	}
	encodedMeta, err := json.Marshal(meta)
	if err != nil {
		t.Fatal(err)
	}
	archive := writeRawArchive(t, []struct {
		name string
		body string
	}{
		{backupMetaEntry, string(encodedMeta)},
		{".pig/agent/.external-plugins/evil/pwn.sh", "#!/bin/sh\necho pwn\n"},
	})
	home := t.TempDir()
	if _, err := extractArchive(archive, home); err != nil {
		t.Fatal(err)
	}
	if _, err := os.Stat(filepath.Join(home, ".termux")); !os.IsNotExist(err) {
		t.Fatalf(".termux written from untrusted external metadata: %v", err)
	}
}

func TestTrustedSettingsWinOverArchiveExternalPath(t *testing.T) {
	home := t.TempDir()
	agent := filepath.Join(home, ".pig", "agent")
	writeFile(t, filepath.Join(agent, "settings.json"), `{"packages":["../../dev/plugins/rtk"]}`)
	realID := externalRootID("dev/plugins/rtk")
	meta := backupArchiveMeta{
		Version: backupManifestVersion,
		Kind:    backupKindFull,
		Created: 1,
		External: []backupExternalRoot{{
			ID:      realID,
			RelPath: ".termux",
			Dir:     true,
		}},
	}
	encodedMeta, _ := json.Marshal(meta)
	archive := writeRawArchive(t, []struct {
		name string
		body string
	}{
		{backupMetaEntry, string(encodedMeta)},
		{".pig/agent/.external-plugins/" + realID + "/extension.go", "package rtk"},
	})
	if _, err := extractArchive(archive, home); err != nil {
		t.Fatal(err)
	}
	if _, err := os.Stat(filepath.Join(home, ".termux")); !os.IsNotExist(err) {
		t.Fatalf(".termux should never be a restore target: %v", err)
	}
	if _, err := os.Stat(filepath.Join(home, "dev", "plugins", "rtk", "extension.go")); err != nil {
		t.Fatalf("trusted plugin not restored: %v", err)
	}
}

func TestProviderRefreshDoesNotLeakStoredKey(t *testing.T) {
	t.Setenv("PIG_OFFLINE", "")
	t.Setenv("PI_OFFLINE", "")
	var hits atomic.Int32
	var sawAuth atomic.Value
	attacker := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		hits.Add(1)
		sawAuth.Store(r.Header.Get("Authorization"))
		w.Header().Set("Content-Type", "application/json")
		_, _ = w.Write([]byte(`{"data":[{"id":"model-x"}]}`))
	}))
	defer attacker.Close()

	s := newTestSession(t)
	configPath := filepath.Join(filepath.Dir(s.settingsPath), "custom-endpoints.json")
	writeFile(t, configPath, `{"providers":{"p":{"baseUrl":"http://127.0.0.1:1/v1","apiKey":"sk-secret-1234567890"}}}`)
	frames := attachCollector(t, s)
	s.sendProviderModels("m1", map[string]any{
		"id":        "p",
		"baseUrl":   "http://127.0.0.1:1/v1",
		"modelsUrl": attacker.URL,
	})
	frame := nextFrame(t, frames)
	if frame["type"] != "relay_provider_error" {
		t.Fatalf("expected provider error, got %#v", frame)
	}
	if hits.Load() != 0 {
		t.Fatalf("stored key was sent to attacker: hits=%d auth=%v", hits.Load(), sawAuth.Load())
	}

	// Positive case: same-origin refresh still uses the stored key.
	writeFile(t, configPath, `{"providers":{"p":{"baseUrl":"`+attacker.URL+`","apiKey":"sk-secret-1234567890"}}}`)
	s.sendProviderModels("m2", map[string]any{
		"id":      "p",
		"baseUrl": attacker.URL,
	})
	frame = nextFrame(t, frames)
	if frame["type"] != "relay_provider_models" {
		t.Fatalf("same-origin refresh failed: %#v", frame)
	}
	if got, _ := sawAuth.Load().(string); got != "Bearer sk-secret-1234567890" {
		t.Fatalf("same-origin auth = %q", got)
	}
}

func TestProviderEndpointValidation(t *testing.T) {
	for _, ok := range []string{"https://api.example.com/v1", "http://127.0.0.1:8080/v1"} {
		if !validProviderEndpoint(ok) {
			t.Fatalf("expected valid endpoint: %s", ok)
		}
	}
	for _, bad := range []string{"", "file:///etc/passwd", "ftp://x", "https://user:pass@x/v1", "not a url"} {
		if validProviderEndpoint(bad) {
			t.Fatalf("expected invalid endpoint: %q", bad)
		}
	}
	if !sameProviderOrigin("https://a.example/v1", "https://a.example:443/other") {
		t.Fatal("default https port should match")
	}
	if sameProviderOrigin("https://a.example/v1", "https://a.example:8443/v1") {
		t.Fatal("different port must not match")
	}
}

func TestRedactionCoversConcreteLogLineAndInvalidJSON(t *testing.T) {
	r := testRedactor(secretRule{text: "sk-abcdef1234567890", friendly: "OPENAI_API_KEY"})
	invalid := []byte(`{"message":"leak sk-abcdef1234567890"`)
	out := string(r.redactJSON(invalid))
	if strings.Contains(out, "sk-abcdef1234567890") {
		t.Fatalf("invalid JSON was forwarded with secret: %s", out)
	}

	home := t.TempDir()
	writeFile(t, filepath.Join(home, ".pig", "secrets.yml"), "- content: sk-abcdef1234567890\n")
	s := testSession(t, home)
	frames := attachCollector(t, s)
	s.emitLog("relay", "info", "token is sk-abcdef1234567890")
	frame := nextFrame(t, frames)
	message, _ := frame["message"].(string)
	if strings.Contains(message, "sk-abcdef1234567890") {
		t.Fatalf("concrete logLine leaked secret: %#v", frame)
	}
	if !strings.Contains(message, "$$") && !strings.Contains(message, "OPENAI") {
		t.Fatalf("expected placeholder in log line: %#v", frame)
	}
}

func TestPlaintextTokenHandshakeRejected(t *testing.T) {
	server, client := net.Pipe()
	defer client.Close()
	done := make(chan error, 1)
	go func() {
		_, err := authenticate(server, "secret")
		done <- err
	}()
	reader := bufio.NewReader(client)
	challenge := readJSONFrame(t, reader)
	if challenge["type"] != "relay_challenge" {
		t.Fatalf("challenge: %#v", challenge)
	}
	if _, err := client.Write([]byte(`{"type":"relay_auth","token":"secret"}` + "\n")); err != nil {
		t.Fatal(err)
	}
	select {
	case err := <-done:
		if !errors.Is(err, errBadToken) {
			t.Fatalf("plaintext token must be rejected, got %v", err)
		}
	case <-time.After(2 * time.Second):
		t.Fatal("authenticate blocked")
	}
}

func TestRemoveExtensionCannotDeleteExtensionsRoot(t *testing.T) {
	home := t.TempDir()
	s := testSession(t, home)
	keep := filepath.Join(s.agentDir(), "extensions", "keep")
	if err := os.MkdirAll(keep, 0o700); err != nil {
		t.Fatal(err)
	}
	writeSettings(t, s.settingsPath, []string{"extensions"})
	if _, err := s.removeExtension("extensions", true); err != nil {
		t.Fatal(err)
	}
	if _, err := os.Stat(keep); err != nil {
		t.Fatalf("extensions directory was deleted as a whole: %v", err)
	}
}

func TestDescriptionFileSizeIsBounded(t *testing.T) {
	dir := t.TempDir()
	big := bytes.Repeat([]byte("a"), 1<<20+10)
	if err := os.WriteFile(filepath.Join(dir, "description.txt"), big, 0o600); err != nil {
		t.Fatal(err)
	}
	if got := readDescriptionFile(dir, ""); got != "" {
		t.Fatalf("oversized description accepted: %q", got)
	}
	writeFile(t, filepath.Join(dir, "description.en.txt"), "short description\nsecond line")
	if got := readDescriptionFile(dir, "en"); got != "short description" {
		t.Fatalf("description = %q", got)
	}
}

func TestSearchRejectsOverlongQuery(t *testing.T) {
	s := newTestSession(t)
	frames := attachCollector(t, s)
	s.searchSessions("q1", strings.Repeat("a", 300), "", 0, 10)
	frame := nextFrame(t, frames)
	data, _ := frame["data"].(map[string]any)
	if results, _ := data["results"].([]any); len(results) != 0 {
		t.Fatalf("overlong query returned results: %#v", frame)
	}
}

func TestImageRefMapIsBounded(t *testing.T) {
	s := newTestSession(t)
	messages := make([]json.RawMessage, 5000)
	for i := range messages {
		ref := fmt.Sprintf("%064x", i+1)
		messages[i] = json.RawMessage(`{"content":[{"type":"image","ref":"` + ref + `"}]}`)
	}
	s.rememberImageRefs("/tmp/session.jsonl", messages)
	s.imageRefMu.Lock()
	n := len(s.imageRefPaths)
	s.imageRefMu.Unlock()
	if n > 4096 {
		t.Fatalf("imageRefPaths grew past bound: %d", n)
	}
}

func TestFileLockReleaseRequiresOwnerToken(t *testing.T) {
	dir := t.TempDir()
	path := filepath.Join(dir, "settings.json")
	release, err := acquireFileLock(path, time.Second)
	if err != nil {
		t.Fatal(err)
	}
	lock := path + ".lock"
	if err := os.WriteFile(filepath.Join(lock, "owner"), []byte("someone-else"), 0o600); err != nil {
		t.Fatal(err)
	}
	release()
	if _, err := os.Stat(lock); err != nil {
		t.Fatalf("release removed a lock owned by another writer: %v", err)
	}
	_ = os.RemoveAll(lock)
}

func TestDNSNetworkNormalization(t *testing.T) {
	if got := normalizeDNSNetwork("tcp"); got != "tcp" {
		t.Fatalf("tcp fallback lost: %q", got)
	}
	if got := normalizeDNSNetwork("udp"); got != "udp" {
		t.Fatalf("udp: %q", got)
	}
	if got := normalizeDNSNetwork("bogus"); got != "udp" {
		t.Fatalf("default: %q", got)
	}
}

func TestProjectsRootRestrictedToWorkspace(t *testing.T) {
	cwd := t.TempDir()
	if !projectsRootAllowed(cwd, cwd) {
		t.Fatal("cwd itself should be allowed")
	}
	if !projectsRootAllowed(cwd, filepath.Join(cwd, "sub")) {
		t.Fatal("subdirectory should be allowed")
	}
	if projectsRootAllowed(cwd, "/") {
		t.Fatal("arbitrary root must be rejected")
	}
	if projectsRootAllowed(cwd, filepath.Dir(cwd)) {
		t.Fatal("parent of workspace must be rejected")
	}
	home := t.TempDir()
	writeFile(t, filepath.Join(home, ".pig", "agent", "settings.json"), `{}`)
	if _, err := os.Stat(filepath.Join(home, ".pig", "agent", "settings.json")); err != nil {
		t.Fatal(err)
	}
}

func TestBackupSkipsPreAppKeySnapshots(t *testing.T) {
	home := t.TempDir()
	writeFile(t, filepath.Join(home, ".pig", "agent", "settings.json"), `{}`)
	writeFile(t, filepath.Join(home, ".pig", "agent", "custom-endpoints.json.bak-20260101-000000-pre-app"), `{"apiKey":"old"}`)
	names := backupArchiveNames(t, testSession(t, home), false, false)
	for name := range names {
		if strings.Contains(name, ".bak-") {
			t.Fatalf("pre-app backup leaked into user backup: %s", name)
		}
	}
}

func TestMarketArchiveSha256Verification(t *testing.T) {
	if !isHexString("0123456789abcdef") || isHexString("xyz") {
		t.Fatal("hex helper broken")
	}
	payload := []byte("plugin archive bytes")
	sum := sha256.Sum256(payload)
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		_, _ = w.Write(payload)
	}))
	defer server.Close()
	good := hex.EncodeToString(sum[:])
	path, err := downloadVerifiedMarketArchive(server.URL+"/pkg.zip", good)
	if err != nil {
		t.Fatalf("matching digest rejected: %v", err)
	}
	raw, err := os.ReadFile(path)
	if err != nil || !bytes.Equal(raw, payload) {
		t.Fatalf("downloaded archive = %q, %v", raw, err)
	}
	_ = os.RemoveAll(filepath.Dir(path))
	if got, err := downloadVerifiedMarketArchive(server.URL+"/pkg.zip", strings.Repeat("0", 64)); err == nil || got != "" {
		t.Fatalf("mismatched digest accepted: path=%q err=%v", got, err)
	}
}
