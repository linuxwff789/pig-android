package main

import (
	"bufio"
	"bytes"
	"encoding/json"
	"net"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"testing"
	"time"
)

func writeSession(t *testing.T, path string, entries []string) {
	writeSessionFile(t, path, entries)
}

func writeSessionFile(t *testing.T, path string, entries []string) {
	if t != nil {
		t.Helper()
	}
	f, err := os.OpenFile(path, os.O_CREATE|os.O_WRONLY|os.O_APPEND, 0o600)
	if err != nil {
		if t != nil {
			t.Fatal(err)
		}
		panic(err)
	}
	defer f.Close()
	for _, entry := range entries {
		if _, err := f.WriteString(entry + "\n"); err != nil {
			if t != nil {
				t.Fatal(err)
			}
			panic(err)
		}
	}
}

func TestScanMessagesSkipsMetadata(t *testing.T) {
	path := filepath.Join(t.TempDir(), "session.jsonl")
	writeSession(t, path, []string{
		`{"type":"session","id":"s1"}`,
		`{"type":"model_change","provider":"eu"}`,
		`{"type":"message","message":{"role":"user","content":"hi"}}`,
		`{"type":"message","message":{"role":"assistant","content":[{"type":"text","text":"there"}]}}`,
		// Spaced JSON must not be skipped by the raw-line prefilter.
		`{"type": "message", "message": {"role": "user", "content": "spaced"}}`,
	})
	messages := readSessionMessages(path)
	if len(messages) != 3 {
		t.Fatalf("want 3 messages, got %d", len(messages))
	}
}

func TestCachedMessagesReadsOnlyTheTail(t *testing.T) {
	path := filepath.Join(t.TempDir(), "session.jsonl")
	s := &session{msgCache: map[string]msgCacheEntry{}}
	head := []string{
		`{"type":"session","id":"s1"}`,
		`{"type":"message","message":{"role":"user","content":"one"}}`,
		`{"type":"message","message":{"role":"assistant","content":[{"type":"text","text":"two"}]}}`,
	}
	writeSession(t, path, head)
	first := s.cachedMessages(path)
	if len(first) != 2 {
		t.Fatalf("first read: want 2, got %d", len(first))
	}

	// Append a whole turn, then ask again: the cache must return the same
	// result as a full scan of the final file.
	writeSession(t, path, []string{
		`{"type":"message","message":{"role":"user","content":"three"}}`,
		`{"type":"message","message":{"role":"assistant","content":[{"type":"text","text":"four"}]}}`,
	})
	merged := s.cachedMessages(path)
	full := readSessionMessages(path)
	if len(merged) != len(full) || len(merged) != 4 {
		t.Fatalf("incremental=%d full=%d (want 4)", len(merged), len(full))
	}
	for i := range full {
		if string(merged[i]) != string(full[i]) {
			t.Fatalf("message %d differs: %s vs %s", i, merged[i], full[i])
		}
	}
}

func TestCachedMessagesRebuildsWhenFileShrinks(t *testing.T) {
	dir := t.TempDir()
	path := filepath.Join(dir, "session.jsonl")
	s := &session{msgCache: map[string]msgCacheEntry{}}
	writeSession(t, path, []string{
		`{"type":"message","message":{"role":"user","content":"a"}}`,
		`{"type":"message","message":{"role":"user","content":"b"}}`,
	})
	if got := len(s.cachedMessages(path)); got != 2 {
		t.Fatalf("want 2, got %d", got)
	}
	// A rewrite to a shorter file must not be served from the stale cache.
	if err := os.WriteFile(path, []byte(`{"type":"message","message":{"role":"user","content":"c"}}`+"\n"), 0o600); err != nil {
		t.Fatal(err)
	}
	if got := len(s.cachedMessages(path)); got != 1 {
		t.Fatalf("after shrink: want 1, got %d", got)
	}
}

// BenchmarkHistoryLoad measures the real-world case: a multi-MB session that
// grows by one entry. Set PIG_BENCH_SESSION to a session JSONL path.
func BenchmarkHistoryLoad(b *testing.B) {
	source := os.Getenv("PIG_BENCH_SESSION")
	if source == "" {
		b.Skip("set PIG_BENCH_SESSION to a session file")
	}
	data, err := os.ReadFile(source)
	if err != nil {
		b.Skip(err)
	}
	dir := b.TempDir()
	path := filepath.Join(dir, "session.jsonl")
	if err := os.WriteFile(path, data, 0o600); err != nil {
		b.Fatal(err)
	}
	s := &session{msgCache: map[string]msgCacheEntry{}}
	b.Run("full", func(b *testing.B) {
		for i := 0; i < b.N; i++ {
			readSessionMessages(path)
		}
	})
	b.Run("fit", func(b *testing.B) {
		msgs := readSessionMessages(path)
		raw, err := json.Marshal(msgs)
		if err != nil {
			b.Fatal(err)
		}
		payload := []byte(`{"type":"response","id":"m1","command":"get_messages","success":true,"data":{"messages":` +
			string(raw) + `}}`)
		s := &session{historyLimits: map[string]int{}}
		b.SetBytes(int64(len(payload)))
		for i := 0; i < b.N; i++ {
			s.wantHistory("m1", 40, "")
			s.fitHistory(payload)
		}
	})
	b.Run("incremental", func(b *testing.B) {
		for i := 0; i < b.N; i++ {
			s.cachedMessages(path) // warm cache, then one new line
			writeSessionFile(nil, path, []string{`{"type":"message","message":{"role":"user","content":"x"}}`})
		}
	})
}

func historyEntries(roles ...string) []json.RawMessage {
	out := make([]json.RawMessage, 0, len(roles))
	for i, role := range roles {
		out = append(out, json.RawMessage(
			`{"role":"`+role+`","content":"`+strconv.Itoa(i)+`"}`,
		))
	}
	return out
}

func TestClipHistoryKeepsTheNewestMessages(t *testing.T) {
	all := historyEntries("user", "assistant", "user", "assistant")
	window, start := clipHistory(all, 2)
	if start != 2 {
		t.Fatalf("start: want 2, got %d", start)
	}
	if len(window) != 2 || messageRole(window[0]) != "user" {
		t.Fatalf("window: want [user assistant], got %d entries starting with %q",
			len(window), messageRole(window[0]))
	}
}

func TestClipHistoryStartsAtATurnBoundary(t *testing.T) {
	// The naive cut would land on a tool result; the page moves back to the
	// user message that opened the turn.
	all := historyEntries("user", "assistant", "user", "assistant",
		"toolResult", "toolResult", "assistant")
	window, start := clipHistory(all, 3)
	if start != 2 {
		t.Fatalf("start: want 2, got %d", start)
	}
	if len(window) != 5 {
		t.Fatalf("window: want 5, got %d", len(window))
	}
}

func TestClipHistoryLeavesShortTranscriptsAlone(t *testing.T) {
	all := historyEntries("user", "assistant")
	window, start := clipHistory(all, 40)
	if start != 0 || len(window) != 2 {
		t.Fatalf("want the whole transcript, got start=%d len=%d", start, len(window))
	}
}

func TestFitHistoryTrimsForwardedReply(t *testing.T) {
	s := &session{historyLimits: map[string]int{}}
	all := historyEntries("user", "assistant", "user", "assistant")
	raw, err := json.Marshal(all)
	if err != nil {
		t.Fatal(err)
	}
	payload := []byte(`{"type":"response","id":"msgs-7","command":"get_messages","success":true,` +
		`"data":{"messages":` + string(raw) + `}}`)
	s.wantHistory("msgs-7", 2, "")
	out := s.fitHistory(payload)
	var env struct {
		Data struct {
			Messages     []json.RawMessage `json:"messages"`
			HistoryStart int               `json:"historyStart"`
			HistoryTotal int               `json:"historyTotal"`
		} `json:"data"`
	}
	if err := json.Unmarshal(out, &env); err != nil {
		t.Fatal(err)
	}
	if env.Data.HistoryStart != 2 || env.Data.HistoryTotal != 4 || len(env.Data.Messages) != 2 {
		t.Fatalf("want start=2 total=4 len=2, got start=%d total=%d len=%d",
			env.Data.HistoryStart, env.Data.HistoryTotal, len(env.Data.Messages))
	}
	// The limit is consumed: a reply for another id passes through untouched.
	if again := s.fitHistory(payload); !bytes.Equal(again, payload) {
		t.Fatal("a reply without a recorded limit must not be rewritten")
	}
}

func TestSyntheticMessagesPages(t *testing.T) {
	path := filepath.Join(t.TempDir(), "session.jsonl")
	entries := make([]string, 0, 12)
	for i := 0; i < 4; i++ {
		entries = append(entries,
			`{"type":"message","message":{"role":"user","content":"u`+strconv.Itoa(i)+`"}}`,
			`{"type":"message","message":{"role":"assistant","content":"a`+strconv.Itoa(i)+`"}}`,
			`{"type":"message","message":{"role":"toolResult","toolCallId":"c`+strconv.Itoa(i)+`","content":"t"}}`,
		)
	}
	writeSession(t, path, entries)
	s := &session{
		msgCache:      map[string]msgCacheEntry{},
		historyLimits: map[string]int{},
		activePath:    path,
	}
	// No agent attached: answered from the disk cache.
	s.wantHistory("m1", 3, "")
	reply := s.syntheticMessages("m1")
	data := reply["data"].(frame)
	window := data["messages"].([]json.RawMessage)
	start := data["historyStart"].(int)
	total := data["historyTotal"].(int)
	if total != 12 {
		t.Fatalf("total: want 12, got %d", total)
	}
	// The window is moved back to the user message that opened the turn.
	if messageRole(window[0]) != "user" {
		t.Fatalf("window must start at a user message, got %q", messageRole(window[0]))
	}
	if len(window) != total-start {
		t.Fatalf("len=%d does not match start=%d total=%d", len(window), start, total)
	}
	if start == 0 {
		t.Fatal("a 3-message page of 12 must report older messages")
	}
}

// A reconnecting client cannot ask for widgets or status lines: the host pushes
// each one once. The relay keeps the last frame per key (including the clear
// form) and replays them, so a restarted app still gets its cards back.
func TestReplayAgentRestoresWidgetsStatusAndTitle(t *testing.T) {
	server, client := net.Pipe()
	defer server.Close()
	defer client.Close()
	s := &session{out: &connWriter{conn: server}}
	a := &agentProc{
		activeTools: map[string]toolProgress{},
		pendingUI:   map[string]json.RawMessage{},
		widgets:     map[string]json.RawMessage{},
		statuses:    map[string]json.RawMessage{},
	}
	frames := []string{
		`{"type":"extension_ui_request","id":"t","method":"setTitle","title":"pig"}`,
		`{"type":"extension_ui_request","id":"w","method":"setWidget","widgetKey":"plan","widgetLines":["{\"plan\":{}}"],"widgetPlacement":"aboveEditor"}`,
		`{"type":"extension_ui_request","id":"s","method":"setStatus","statusKey":"plan","statusText":"\u23f8 plan"}`,
	}
	for _, frame := range frames {
		a.trackFrame(s, []byte(frame))
	}

	lines := make(chan string, 8)
	go func() {
		scanner := bufio.NewScanner(client)
		for scanner.Scan() {
			lines <- scanner.Text()
		}
		close(lines)
	}()
	s.replayAgent(a)

	want := []string{`"method":"setTitle"`, `"method":"setWidget"`, `"method":"setStatus"`}
	for index, marker := range want {
		select {
		case line := <-lines:
			if !strings.Contains(line, marker) {
				t.Fatalf("frame %d = %s, want %s", index, line, marker)
			}
		case <-time.After(2 * time.Second):
			t.Fatalf("frame %d (%s) was not replayed", index, marker)
		}
	}
}

func TestTrackFrameForgetsClearedWidgetAndStatus(t *testing.T) {
	s := &session{}
	a := &agentProc{
		activeTools: map[string]toolProgress{},
		pendingUI:   map[string]json.RawMessage{},
		widgets:     map[string]json.RawMessage{},
		statuses:    map[string]json.RawMessage{},
	}
	a.trackFrame(s, []byte(`{"type":"extension_ui_request","method":"setWidget","widgetKey":"plan","widgetLines":["a"]}`))
	a.trackFrame(s, []byte(`{"type":"extension_ui_request","method":"setStatus","statusKey":"plan","statusText":"x"}`))
	a.trackFrame(s, []byte(`{"type":"extension_ui_request","method":"setTitle","title":"t"}`))
	if len(a.widgets) != 1 || len(a.statuses) != 1 || a.title == nil {
		t.Fatalf("frames not remembered: %d widgets, %d statuses, title=%v", len(a.widgets), len(a.statuses), a.title)
	}

	a.trackFrame(s, []byte(`{"type":"extension_ui_request","method":"setWidget","widgetKey":"plan","widgetLines":[]}`))
	a.trackFrame(s, []byte(`{"type":"extension_ui_request","method":"setStatus","statusKey":"plan"}`))
	a.trackFrame(s, []byte(`{"type":"extension_ui_request","method":"setStatus","statusKey":"other","statusText":""}`))
	a.trackFrame(s, []byte(`{"type":"extension_ui_request","method":"setTitle","title":""}`))
	if len(a.widgets) != 0 || len(a.statuses) != 0 || a.title != nil {
		t.Fatalf("cleared frames survived: %d widgets, %d statuses, title=%v", len(a.widgets), len(a.statuses), a.title)
	}
}

// A turn that ends while no client is attached loses the frame that says so, and
// the app then keeps that bubble in its streaming branch until something forces a
// transcript reload. The relay keeps the last transition frame that nobody
// received and replays it once, on the next attach.
func TestReplayAgentReplaysUndeliveredTurnEnd(t *testing.T) {
	server, client := net.Pipe()
	defer server.Close()
	defer client.Close()
	s := &session{out: &connWriter{conn: server}}
	a := &agentProc{
		activeTools: map[string]toolProgress{},
		pendingUI:   map[string]json.RawMessage{},
		widgets:     map[string]json.RawMessage{},
		statuses:    map[string]json.RawMessage{},
	}
	a.rememberEnd("message_end", []byte(`{"type":"message_end","message":{"role":"assistant","content":[{"type":"text","text":"done"}]}}`))
	// Only transition frames count, and only the last one is kept.
	a.rememberEnd("tool_execution_update", []byte(`{"type":"tool_execution_update"}`))

	lines := make(chan string, 4)
	go func() {
		scanner := bufio.NewScanner(client)
		for scanner.Scan() {
			lines <- scanner.Text()
		}
		close(lines)
	}()
	s.replayAgent(a)

	select {
	case line := <-lines:
		if !strings.Contains(line, `"type":"message_end"`) || !strings.Contains(line, `"text":"done"`) {
			t.Fatalf("replayed %s, want the cached message_end", line)
		}
	case <-time.After(2 * time.Second):
		t.Fatal("the undelivered message_end was not replayed")
	}

	a.mu.Lock()
	left := a.lastEnd
	a.mu.Unlock()
	if left != nil {
		t.Fatalf("the cached frame was replayed twice: %s", left)
	}
}

func TestTransitionFrameOnlyCoversStateChanges(t *testing.T) {
	for _, kind := range []string{"message_end", "agent_end", "agent_settled"} {
		if !transitionFrame(kind) {
			t.Fatalf("%s must be replayed when it was missed", kind)
		}
	}
	for _, kind := range []string{"", "message_start", "message_update", "tool_execution_end", "relay_pong"} {
		if transitionFrame(kind) {
			t.Fatalf("%s must not be cached", kind)
		}
	}
}

func TestMergeHistoryUsesTheAppendOnlyFastPath(t *testing.T) {
	disk := historyEntries("user", "assistant", "user", "assistant")

	// The runtime still holds a suffix of the file: nothing new to append.
	if got := mergeHistory(disk, disk[2:]); len(got) != len(disk) {
		t.Fatalf("suffix tail: got %d messages, want %d", len(got), len(disk))
	}

	// The runtime holds the whole file plus the partial message of a running
	// turn.
	partial := json.RawMessage(`{"role":"assistant","content":"partial"}`)
	if got := mergeHistory(disk, append(append([]json.RawMessage{}, disk...), partial)); len(got) != len(disk)+1 {
		t.Fatalf("grown tail: got %d messages, want %d", len(got), len(disk)+1)
	}

	// Compaction leaves a tail whose head overlaps the middle of the file: the
	// unaligned parts are deduplicated, the order is disk then tail.
	tail := append(append([]json.RawMessage{}, disk[2:]...), partial)
	got := mergeHistory(disk, tail)
	if len(got) != len(disk)+1 {
		t.Fatalf("overlapping tail: got %d messages, want %d", len(got), len(disk)+1)
	}
	if messageRole(got[len(got)-1]) != "assistant" {
		t.Fatalf("last message = %q", messageRole(got[len(got)-1]))
	}
}

func TestClipHistoryHonoursTheByteBudget(t *testing.T) {
	big := make([]json.RawMessage, 0, 4)
	payload := bytes.Repeat([]byte("x"), 5<<20)
	for i := 0; i < 4; i++ {
		big = append(big, json.RawMessage(`{"role":"user","content":"`+string(payload)+`"}`))
	}
	window, _ := clipHistory(big, 4)
	if len(window) != 1 {
		t.Fatalf("window = %d messages (%d bytes), want 1", len(window), len(window[0]))
	}
}

func TestListSessionsCachesMetaAndReturnsCopies(t *testing.T) {
	dir := t.TempDir()
	project := filepath.Join(dir, "project")
	if err := os.MkdirAll(project, 0o700); err != nil {
		t.Fatal(err)
	}
	path := filepath.Join(project, "s1.jsonl")
	if err := os.WriteFile(path, []byte(`{"id":"s1","cwd":"/home"}`+"\n"), 0o600); err != nil {
		t.Fatal(err)
	}
	cache := &sessionMetaCache{}
	first := listSessions(dir, cache)
	if len(first) != 1 || first[0]["id"] != "s1" {
		t.Fatalf("first list = %v", first)
	}
	first[0]["live"] = true
	second := listSessions(dir, cache)
	if _, ok := second[0]["live"]; ok {
		t.Fatal("cached metadata was mutated by the caller")
	}
	// A changed file must be re-read, not served from the cache.
	if err := os.WriteFile(path, []byte(`{"id":"s2","cwd":"/home"}`+"\n"), 0o600); err != nil {
		t.Fatal(err)
	}
	later := time.Now().Add(2 * time.Second)
	if err := os.Chtimes(path, later, later); err != nil {
		t.Fatal(err)
	}
	third := listSessions(dir, cache)
	if third[0]["id"] != "s2" {
		t.Fatalf("after rewrite id = %v, want s2", third[0]["id"])
	}
}

func TestSafeModeRoundTrip(t *testing.T) {
	home := t.TempDir()
	if got := readSafeMode(home); got != "" {
		t.Fatalf("fresh safe mode = %q", got)
	}
	s := &session{cwd: home}
	if err := s.writeSafeMode("all"); err != nil {
		t.Fatal(err)
	}
	if got := readSafeMode(home); got != "all" {
		t.Fatalf("safe mode = %q", got)
	}
	if err := os.WriteFile(safeModePath(home), []byte(`{"mode":"weird"}`), 0o600); err != nil {
		t.Fatal(err)
	}
	if got := readSafeMode(home); got != "" {
		t.Fatalf("invalid safe mode = %q", got)
	}
	if err := s.writeSafeMode(""); err != nil {
		t.Fatal(err)
	}
	if got := readSafeMode(home); got != "" {
		t.Fatalf("cleared safe mode = %q", got)
	}
}

func TestSafeModeArgs(t *testing.T) {
	s := &session{}
	if got := s.safeModeArgs(); got != nil {
		t.Fatalf("normal args = %v", got)
	}
	s.safeMode = "all"
	args := strings.Join(s.safeModeArgs(), " ")
	for _, want := range []string{"--no-extensions", "--no-skills", "--no-context-files"} {
		if !strings.Contains(args, want) {
			t.Fatalf("all-mode args %q missing %s", args, want)
		}
	}
}

func TestFitHistoryCursorPagesPastByteBudget(t *testing.T) {
	s, _ := testSessionWithConn(t)
	path := filepath.Join(s.sessionsDir, "p", "huge.jsonl")
	if err := os.MkdirAll(filepath.Dir(path), 0o700); err != nil {
		t.Fatal(err)
	}
	body := strings.Repeat("x", 5<<20)
	entries := []string{
		`{"type":"message","message":{"role":"user","content":"` + body + `"}}`,
		`{"type":"message","message":{"role":"user","content":"` + body + `"}}`,
		`{"type":"message","message":{"role":"user","content":"` + body + `"}}`,
	}
	writeSessionFile(t, path, entries)
	s.activePath = path

	page := func(id string, limit int, before int) (start, end, n int) {
		if before >= 0 {
			s.wantHistoryRange(id, limit, "", before)
		} else {
			s.wantHistory(id, limit, "")
		}
		payload := []byte(`{"type":"response","id":"` + id + `","command":"get_messages","success":true,"data":{"messages":[]}}`)
		out := s.fitHistory(payload, path)
		var env struct {
			Data struct {
				Messages     []json.RawMessage `json:"messages"`
				HistoryStart int               `json:"historyStart"`
				HistoryEnd   int               `json:"historyEnd"`
				HistoryTotal int               `json:"historyTotal"`
			} `json:"data"`
		}
		if err := json.Unmarshal(out, &env); err != nil {
			t.Fatal(err)
		}
		if env.Data.HistoryTotal != 3 {
			t.Fatalf("total = %d, want 3", env.Data.HistoryTotal)
		}
		return env.Data.HistoryStart, env.Data.HistoryEnd, len(env.Data.Messages)
	}

	start, end, n := page("p1", 4, -1)
	if start != 2 || end != 3 || n != 1 {
		t.Fatalf("newest page: start=%d end=%d n=%d, want 2/3/1", start, end, n)
	}
	start, end, n = page("p2", 4, start)
	if start != 1 || end != 2 || n != 1 {
		t.Fatalf("second page: start=%d end=%d n=%d, want 1/2/1", start, end, n)
	}
	start, end, n = page("p3", 4, start)
	if start != 0 || end != 1 || n != 1 {
		t.Fatalf("third page: start=%d end=%d n=%d, want 0/1/1", start, end, n)
	}
}
