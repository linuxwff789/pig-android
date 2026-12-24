package main

import (
	"bufio"
	"bytes"
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func imageMessage(data string) json.RawMessage {
	return json.RawMessage(`{"role":"user","timestamp":"2026-01-01T00:00:00.000Z","content":[` +
		`{"type":"text","text":"look"},` +
		`{"type":"image","data":"` + data + `","mimeType":"image/png"}]}`)
}

func TestRewriteHistoryImagesStoresRefsByHash(t *testing.T) {
	s := newTestSession(t)
	raw := []byte("hello-image")
	data := base64.StdEncoding.EncodeToString(raw)
	sum := sha256.Sum256(raw)
	wantRef := hex.EncodeToString(sum[:])

	out := s.rewriteHistoryImages([]json.RawMessage{imageMessage(data)})
	if len(out) != 1 {
		t.Fatalf("messages = %d", len(out))
	}
	if strings.Contains(string(out[0]), `"data"`) {
		t.Fatalf("inline base64 survived: %s", out[0])
	}
	var doc struct {
		Content []struct {
			Type     string `json:"type"`
			Ref      string `json:"ref"`
			MimeType string `json:"mimeType"`
			Bytes    int    `json:"bytes"`
		} `json:"content"`
	}
	if err := json.Unmarshal(out[0], &doc); err != nil {
		t.Fatal(err)
	}
	var img *struct {
		Type     string `json:"type"`
		Ref      string `json:"ref"`
		MimeType string `json:"mimeType"`
		Bytes    int    `json:"bytes"`
	}
	for i := range doc.Content {
		if doc.Content[i].Type == "image" {
			img = &doc.Content[i]
		}
	}
	if img == nil || img.Ref != wantRef {
		t.Fatalf("image block = %+v, want ref %s", img, wantRef)
	}
	if img.Bytes != len(raw) || img.MimeType != "image/png" {
		t.Fatalf("metadata = %+v", img)
	}
	stored, err := os.ReadFile(filepath.Join(s.imageCacheDir(), wantRef))
	if err != nil || string(stored) != string(raw) {
		t.Fatalf("cache file: %v %q", err, stored)
	}
}

func TestRewriteHistoryImagesLeavesPlainMessagesByteIdentical(t *testing.T) {
	s := newTestSession(t)
	plain := json.RawMessage(`{"role":"assistant","content":"no picture here","usage":{"input":1}}`)
	out := s.rewriteHistoryImages([]json.RawMessage{plain})
	if string(out[0]) != string(plain) {
		t.Fatalf("message changed: %s", out[0])
	}
}

func TestSendImagesRejectsTraversalAndAnswersKnownRefs(t *testing.T) {
	s, reader := testSessionWithConn(t)
	raw := []byte("refbytes")
	sum := sha256.Sum256(raw)
	ref := hex.EncodeToString(sum[:])
	if err := os.MkdirAll(s.imageCacheDir(), 0o700); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(s.imageCacheDir(), ref), raw, 0o600); err != nil {
		t.Fatal(err)
	}
	go s.sendImages("img-1", []string{"../../../etc/passwd", ref})
	frame := readJSONFrame(t, reader)
	if frame["type"] != "relay_image_data" {
		t.Fatalf("frame = %v", frame)
	}
	images, _ := frame["images"].([]any)
	if len(images) != 1 {
		t.Fatalf("images = %v", images)
	}
	entry, _ := images[0].(map[string]any)
	if entry["ref"] != ref {
		t.Fatalf("entry = %v", entry)
	}
	if got, err := base64.StdEncoding.DecodeString(entry["data"].(string)); err != nil || string(got) != string(raw) {
		t.Fatalf("data = %v %v", entry["data"], err)
	}
}

func TestSendImagesSplitsLargeBatches(t *testing.T) {
	s, reader := testSessionWithConn(t)
	if err := os.MkdirAll(s.imageCacheDir(), 0o700); err != nil {
		t.Fatal(err)
	}
	// Two medium pictures (~4.4 MB of base64 each) cannot share one frame
	// (8.8 > 8 MB budget); one big picture (~7.3 MB) always gets its own.
	sizes := []int{3_300_000, 3_300_000, 5_500_000}
	refs := make([]string, len(sizes))
	for i, size := range sizes {
		raw := make([]byte, size)
		raw[0] = byte(i + 1) // distinct content hashes
		sum := sha256.Sum256(raw)
		refs[i] = hex.EncodeToString(sum[:])
		if err := os.WriteFile(filepath.Join(s.imageCacheDir(), refs[i]), raw, 0o600); err != nil {
			t.Fatal(err)
		}
	}
	go s.sendImages("img-split", refs)
	var got [][]string
	for i := 0; i < len(sizes); i++ {
		frame := readJSONFrame(t, reader)
		if frame["type"] != "relay_image_data" || frame["id"] != "img-split" {
			t.Fatalf("frame %d = %v id=%v", i, frame["type"], frame["id"])
		}
		images, _ := frame["images"].([]any)
		if len(images) != 1 {
			t.Fatalf("frame %d carries %d images, want 1", i, len(images))
		}
		entry, _ := images[0].(map[string]any)
		got = append(got, []string{entry["ref"].(string)})
	}
	want := [][]string{{refs[0]}, {refs[1]}, {refs[2]}}
	if fmt.Sprint(got) != fmt.Sprint(want) {
		t.Fatalf("batches = %v, want %v", got, want)
	}
}

func TestSendImagesReportsMissingRefs(t *testing.T) {
	s, reader := testSessionWithConn(t)
	if err := os.MkdirAll(s.imageCacheDir(), 0o700); err != nil {
		t.Fatal(err)
	}
	raw := []byte("present")
	sum := sha256.Sum256(raw)
	ref := hex.EncodeToString(sum[:])
	if err := os.WriteFile(filepath.Join(s.imageCacheDir(), ref), raw, 0o600); err != nil {
		t.Fatal(err)
	}
	absent := strings.Repeat("b", 64)
	go s.sendImages("img-miss", []string{ref, absent})
	frame := readJSONFrame(t, reader)
	images, _ := frame["images"].([]any)
	if len(images) != 1 {
		t.Fatalf("images = %v", images)
	}
	missing, _ := frame["missing"].([]any)
	if len(missing) != 1 || missing[0] != absent {
		t.Fatalf("missing = %v, want [%s]", missing, absent)
	}
}

func TestSendImagesAnswersOnlyMissing(t *testing.T) {
	s, reader := testSessionWithConn(t)
	// No cache file at all: the answer must still be sent, otherwise the app
	// waits for a frame that never arrives.
	go s.sendImages("img-gone", []string{strings.Repeat("c", 64)})
	frame := readJSONFrame(t, reader)
	if frame["type"] != "relay_image_data" {
		t.Fatalf("frame = %v", frame)
	}
	missing, _ := frame["missing"].([]any)
	if len(missing) != 1 {
		t.Fatalf("missing = %v", missing)
	}
	if images, ok := frame["images"].([]any); ok && len(images) != 0 {
		t.Fatalf("images = %v, want none", images)
	}
}

func TestStoreImageLeavesDecodeOversizedBlockInline(t *testing.T) {
	s := newTestSession(t)
	// The app refuses base64 above 8,000,000 characters, so a ref the app
	// cannot decode must never replace the inline block.
	raw := make([]byte, maxImageRefBytes+1)
	data := base64.StdEncoding.EncodeToString(raw)
	if _, ok := s.storeImage(data, "image/png"); ok {
		t.Fatal("oversized image was stored as a ref")
	}
	out := s.rewriteHistoryImages([]json.RawMessage{imageMessage(data)})
	if !strings.Contains(string(out[0]), `"data"`) {
		t.Fatalf("oversized inline block was dropped")
	}
}

func TestValidImageRef(t *testing.T) {
	if !validImageRef(strings.Repeat("a", 64)) {
		t.Fatal("64 hex chars should be valid")
	}
	for _, bad := range []string{"", "../../etc/passwd", strings.Repeat("g", 64), strings.Repeat("a", 63)} {
		if validImageRef(bad) {
			t.Fatalf("%q accepted", bad)
		}
	}
}

func TestFitHistoryRefModeRewritesWindowOnly(t *testing.T) {
	s, _ := testSessionWithConn(t)
	path := filepath.Join(s.sessionsDir, "p", "s.jsonl")
	data := base64.StdEncoding.EncodeToString([]byte("img"))
	writeFile(t, path, `{"type":"message","message":`+string(imageMessage(data))+`}`+"\n")
	s.activePath = path
	s.wantHistory("h1", 10, "ref")
	payload := []byte(`{"type":"response","id":"h1","command":"get_messages","success":true,"data":{"messages":[]}}`)
	out := s.fitHistory(payload, path)
	if strings.Contains(string(out), `"data":"`+data) {
		t.Fatalf("base64 survived ref mode: %s", out)
	}
	if !strings.Contains(string(out), `"ref"`) {
		t.Fatalf("no ref in reply: %s", out)
	}
}

func TestSendImagesSmallBatchStaysOneFrame(t *testing.T) {
	s, reader := testSessionWithConn(t)
	if err := os.MkdirAll(s.imageCacheDir(), 0o700); err != nil {
		t.Fatal(err)
	}
	refs := make([]string, 2)
	for i := range refs {
		raw := []byte{byte(i + 1), 2, 3}
		sum := sha256.Sum256(raw)
		refs[i] = hex.EncodeToString(sum[:])
		if err := os.WriteFile(filepath.Join(s.imageCacheDir(), refs[i]), raw, 0o600); err != nil {
			t.Fatal(err)
		}
	}
	go s.sendImages("img-small", refs)
	frame := readJSONFrame(t, reader)
	images, _ := frame["images"].([]any)
	if len(images) != 2 {
		t.Fatalf("images = %d, want 2 in a single frame", len(images))
	}
}

func TestPruneImageCacheDropsOldestFirst(t *testing.T) {
	s := newTestSession(t)
	dir := s.imageCacheDir()
	if err := os.MkdirAll(dir, 0o700); err != nil {
		t.Fatal(err)
	}
	// Three 100-byte files with distinct ages.
	for i, name := range []string{"old", "mid", "new"} {
		path := filepath.Join(dir, name)
		if err := os.WriteFile(path, make([]byte, 100), 0o600); err != nil {
			t.Fatal(err)
		}
		stamp := time.Now().Add(time.Duration(i-3) * time.Hour)
		if err := os.Chtimes(path, stamp, stamp); err != nil {
			t.Fatal(err)
		}
	}
	// Budget 250 bytes: prune to 200, which can only drop the oldest file.
	s.pruneImageCacheTo(250)
	if _, err := os.Stat(filepath.Join(dir, "old")); !os.IsNotExist(err) {
		t.Fatal("oldest file survived pruning")
	}
	for _, name := range []string{"mid", "new"} {
		if _, err := os.Stat(filepath.Join(dir, name)); err != nil {
			t.Fatalf("%s was pruned: %v", name, err)
		}
	}
}

func TestPruneImageCacheLeavesSmallCacheAlone(t *testing.T) {
	s := newTestSession(t)
	dir := s.imageCacheDir()
	if err := os.MkdirAll(dir, 0o700); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(dir, "one"), make([]byte, 10), 0o600); err != nil {
		t.Fatal(err)
	}
	s.pruneImageCacheTo(1 << 20)
	if _, err := os.Stat(filepath.Join(dir, "one")); err != nil {
		t.Fatalf("small cache was pruned: %v", err)
	}
}

var _ = bufio.NewReader

func TestFitHistoryRefModePagesPastInlineImageBudget(t *testing.T) {
	s, _ := testSessionWithConn(t)
	path := filepath.Join(s.sessionsDir, "p", "big.jsonl")
	if err := os.MkdirAll(filepath.Dir(path), 0o700); err != nil {
		t.Fatal(err)
	}
	// Ten 1 MB screenshots inline exceed the 8 MB raw-frame budget; with refs
	// rewritten before clipping, the whole transcript must stay reachable.
	raw := bytes.Repeat([]byte{0x5a}, 1<<20)
	data := base64.StdEncoding.EncodeToString(raw)
	entries := make([]string, 0, 70)
	for i := 0; i < 30; i++ {
		entries = append(entries, `{"type":"message","message":{"role":"user","content":"early`+fmt.Sprint(i)+`"}}`)
	}
	for i := 0; i < 10; i++ {
		msg := string(imageMessage(data))
		entries = append(entries, `{"type":"message","message":`+msg+`}`)
	}
	for i := 0; i < 30; i++ {
		entries = append(entries, `{"type":"message","message":{"role":"user","content":"late`+fmt.Sprint(i)+`"}}`)
	}
	writeSessionFile(t, path, entries)
	s.activePath = path

	var got struct {
		Data struct {
			Messages     []json.RawMessage `json:"messages"`
			HistoryStart int               `json:"historyStart"`
			HistoryTotal int               `json:"historyTotal"`
		} `json:"data"`
	}
	page := func(id string, limit int) []byte {
		s.wantHistory(id, limit, "ref")
		payload := []byte(`{"type":"response","id":"` + id + `","command":"get_messages","success":true,"data":{"messages":[]}}`)
		out := s.fitHistory(payload, path)
		got = struct {
			Data struct {
				Messages     []json.RawMessage `json:"messages"`
				HistoryStart int               `json:"historyStart"`
				HistoryTotal int               `json:"historyTotal"`
			} `json:"data"`
		}{}
		if err := json.Unmarshal(out, &got); err != nil {
			t.Fatal(err)
		}
		if strings.Contains(string(out), data) {
			t.Fatal("inline base64 survived ref mode")
		}
		return out
	}
	page("h-first", 40)
	if got.Data.HistoryTotal != 70 || got.Data.HistoryStart != 30 || len(got.Data.Messages) != 40 {
		t.Fatalf("first page: start=%d total=%d len=%d, want 30/70/40",
			got.Data.HistoryStart, got.Data.HistoryTotal, len(got.Data.Messages))
	}
	page("h-all", 70)
	if got.Data.HistoryStart != 0 || len(got.Data.Messages) != 70 {
		t.Fatalf("later page: start=%d len=%d, want 0/70",
			got.Data.HistoryStart, len(got.Data.Messages))
	}
}

func resetRewriteCacheForTest() {
	rewriteCacheMu.Lock()
	rewriteCache = map[[32]byte]json.RawMessage{}
	rewriteCacheMu.Unlock()
}

func TestImageSendRehydratesPrunedBlob(t *testing.T) {
	s, reader := testSessionWithConn(t)
	path := filepath.Join(s.sessionsDir, "p", "r.jsonl")
	raw := []byte("rehydrate-me")
	data := base64.StdEncoding.EncodeToString(raw)
	writeFile(t, path, `{"type":"message","message":`+string(imageMessage(data))+`}`+"\n")
	s.activePath = path
	sum := sha256.Sum256(raw)
	ref := hex.EncodeToString(sum[:])

	s.wantHistory("h-rehydrate", 10, "ref")
	payload := []byte(`{"type":"response","id":"h-rehydrate","command":"get_messages","success":true,"data":{"messages":[]}}`)
	out := s.fitHistory(payload, path)
	if !strings.Contains(string(out), `"ref":"`+ref+`"`) {
		t.Fatalf("fitHistory did not return ref %s: %s", ref, out)
	}
	// Simulate the LRU prune deleting the blob.
	if err := os.Remove(filepath.Join(s.imageCacheDir(), ref)); err != nil {
		t.Fatal(err)
	}
	go s.sendImages("img-rehydrate", []string{ref})
	frame := readJSONFrame(t, reader)
	if missing, _ := frame["missing"].([]any); len(missing) != 0 {
		t.Fatalf("blob was reported missing: %v", frame["missing"])
	}
	images, _ := frame["images"].([]any)
	if len(images) != 1 {
		t.Fatalf("images = %v, want the rehydrated blob", frame["images"])
	}
	if _, err := os.Stat(filepath.Join(s.imageCacheDir(), ref)); err != nil {
		t.Fatalf("blob was not recreated on disk: %v", err)
	}
}

func TestRewriteCachePersistsAcrossRestart(t *testing.T) {
	s := newTestSession(t)
	resetRewriteCacheForTest()
	t.Cleanup(resetRewriteCacheForTest)
	data := base64.StdEncoding.EncodeToString([]byte("persisted-image"))
	rawMsg := imageMessage(data)
	first := s.rewriteHistoryImages([]json.RawMessage{rawMsg})
	if len(first) != 1 || !strings.Contains(string(first[0]), `"ref"`) {
		t.Fatalf("rewrite produced no ref: %s", first)
	}
	if _, err := os.Stat(s.imageRefCacheDir()); err != nil {
		t.Fatalf("rewrite cache dir missing: %v", err)
	}
	// Drop the blob and the in-memory cache: the next rewrite must come from
	// the persisted image-refs cache, not re-decode and re-create the blob.
	entries, err := os.ReadDir(s.imageCacheDir())
	if err != nil {
		t.Fatal(err)
	}
	for _, entry := range entries {
		if err := os.Remove(filepath.Join(s.imageCacheDir(), entry.Name())); err != nil {
			t.Fatal(err)
		}
	}
	resetRewriteCacheForTest()
	second := s.rewriteHistoryImages([]json.RawMessage{rawMsg})
	if !bytes.Equal(first[0], second[0]) {
		t.Fatalf("rewritten message changed after restart:\nfirst:  %s\nsecond: %s", first[0], second[0])
	}
	entries, _ = os.ReadDir(s.imageCacheDir())
	if len(entries) != 0 {
		t.Fatalf("disk rewrite cache missed and re-created %d blob(s)", len(entries))
	}
}

func TestImageCacheLimitIsConfigurable(t *testing.T) {
	t.Setenv("PIG_IMAGE_CACHE_MB", "2.5")
	if got, want := imageCacheLimitBytes(), int64(2.5*1024*1024); got != want {
		t.Fatalf("limit = %d, want %d", got, want)
	}
	t.Setenv("PIG_IMAGE_CACHE_MB", "")
	if got := imageCacheLimitBytes(); got != maxImageCacheBytes {
		t.Fatalf("default limit = %d, want %d", got, maxImageCacheBytes)
	}
}

func TestServingTouchesBlobForLruPrune(t *testing.T) {
	s, reader := testSessionWithConn(t)
	dir := s.imageCacheDir()
	if err := os.MkdirAll(dir, 0o700); err != nil {
		t.Fatal(err)
	}
	names := []string{"old", "mid", "new"}
	refs := make([]string, len(names))
	for i := range names {
		raw := bytes.Repeat([]byte{byte(i + 1)}, 100)
		sum := sha256.Sum256(raw)
		ref := hex.EncodeToString(sum[:])
		refs[i] = ref
		path := filepath.Join(dir, ref)
		if err := os.WriteFile(path, raw, 0o600); err != nil {
			t.Fatal(err)
		}
		stamp := time.Now().Add(time.Duration(i-3) * time.Hour)
		if err := os.Chtimes(path, stamp, stamp); err != nil {
			t.Fatal(err)
		}
	}
	go s.sendImages("img-touch", []string{refs[0]})
	_ = readJSONFrame(t, reader)
	// Budget 250 bytes: prune to 200 removes one file. The served "old" file
	// was touched and must survive; "mid" is now the least recently used.
	s.pruneImageCacheTo(250)
	if _, err := os.Stat(filepath.Join(dir, refs[0])); err != nil {
		t.Fatal("served blob was pruned despite being touched")
	}
	if _, err := os.Stat(filepath.Join(dir, refs[1])); !os.IsNotExist(err) {
		t.Fatal("least recently used blob survived pruning")
	}
}
