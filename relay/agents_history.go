package main

import (
	"bufio"
	"bytes"
	"crypto/sha256"
	"encoding/json"
	"fmt"
	"io"
	"os"
)

func readSessionSummary(path string) (sid, provider, model, thinking string, count int) {
	if path == "" {
		return
	}
	f, err := os.Open(path)
	if err != nil {
		return
	}
	defer f.Close()
	sc := bufio.NewScanner(f)
	sc.Buffer(make([]byte, 64*1024), 32*1024*1024)
	for sc.Scan() {
		var e struct {
			Type          string `json:"type"`
			ID            string `json:"id"`
			Backend       string `json:"backend"`
			Provider      string `json:"provider"`
			ModelID       string `json:"modelId"`
			Model         string `json:"model"`
			ThinkingLevel string `json:"thinkingLevel"`
		}
		if json.Unmarshal(sc.Bytes(), &e) != nil {
			continue
		}
		switch e.Type {
		case "session":
			sid = e.ID
			if model == "" && e.Model != "" {
				provider = e.Backend
				model = e.Model
			}
			if thinking == "" && e.ThinkingLevel != "" {
				thinking = e.ThinkingLevel
			}
		case "model_change":
			if e.Provider != "" || e.ModelID != "" {
				provider, model = e.Provider, e.ModelID
			}
		case "thinking_level_change":
			if e.ThinkingLevel != "" {
				thinking = e.ThinkingLevel
			}
		case "message":
			count++
		}
	}
	return
}

func readSessionMessages(path string) []json.RawMessage {
	if path == "" {
		return []json.RawMessage{}
	}
	// Return the whole session. The app asks for the total once the reader
	// reaches the top; a fixed cap made the oldest turns unreachable.
	out, _ := scanMessages(path, 0)
	return out
}

// readMessagesFrom reads the messages appended after offset.
func readMessagesFrom(path string, offset int64) []json.RawMessage {
	out, err := scanMessages(path, offset)
	if err != nil {
		return nil
	}
	return out
}

// scanMessages reads message entries from offset and reports the new offset.
// The type check is done on the raw line: most session lines are metadata, and
// unmarshalling each of them just to drop it is the expensive part.
func scanMessages(path string, offset int64) ([]json.RawMessage, error) {
	f, err := os.Open(path)
	if err != nil {
		return nil, err
	}
	defer f.Close()
	if offset > 0 {
		info, statErr := f.Stat()
		if statErr != nil {
			return nil, statErr
		}
		if info.Size() < offset {
			return nil, io.ErrUnexpectedEOF
		}
		if _, err := f.Seek(offset, io.SeekStart); err != nil {
			return nil, err
		}
	}
	out := []json.RawMessage{}
	sc := bufio.NewScanner(f)
	sc.Buffer(make([]byte, 64*1024), 32*1024*1024)
	// Match the key, not a serialized spelling: pig writes compact JSON, but a
	// spaced `"type": "message"` (older files, hand edits) must not be dropped.
	messageMarker := []byte(`"message"`)
	for sc.Scan() {
		line := sc.Bytes()
		if !bytes.Contains(line, messageMarker) {
			continue
		}
		var e struct {
			Type      string          `json:"type"`
			ID        string          `json:"id"`
			Timestamp string          `json:"timestamp"`
			Message   json.RawMessage `json:"message"`
		}
		if json.Unmarshal(line, &e) == nil && e.Type == "message" && len(e.Message) > 0 {
			// The envelope id is the key the app's search hits point at. A
			// message object may carry pig's own id (which need not match the
			// session-file row), and tool payloads contain `"id":` strings, so
			// a byte-level "already present" check is wrong on both counts.
			// Overwrite deliberately: history and search must agree.
			message := e.Message
			if e.ID != "" || e.Timestamp != "" {
				var doc map[string]json.RawMessage
				if json.Unmarshal(message, &doc) == nil {
					changed := false
					if e.ID != "" {
						if encoded, err := json.Marshal(e.ID); err == nil {
							doc["id"] = encoded
							changed = true
						}
					}
					if e.Timestamp != "" {
						if encoded, err := json.Marshal(e.Timestamp); err == nil {
							doc["timestamp"] = encoded
							changed = true
						}
					}
					if changed {
						if encoded, err := json.Marshal(doc); err == nil {
							message = encoded
						}
					}
				}
			}
			out = append(out, message)
		}
	}
	return out, sc.Err()
}

func (s *session) syntheticState(id any) frame {
	path := s.activePathValue()
	sid, provider, model, thinking, count := readSessionSummary(path)
	backend := s.currentBackend()
	if path != "" {
		backend = backendForSessionPath(path)
	}
	contextWindow := 0
	var modes []acpModeInfo
	curMode := ""
	canFork := false
	if path != "" && backend != backendPiG {
		hdr := readACPSessionHeaderInfo(path)
		if hdr.ContextWindow > 0 {
			contextWindow = hdr.ContextWindow
		}
	}
	if backend != backendPiG {
		if meta := s.getACPMeta(backend); meta != nil {
			if model == "" && meta.CurrentModel.ID != "" {
				provider = meta.CurrentModel.Provider
				model = meta.CurrentModel.ID
			}
			if thinking == "" && meta.ThinkingLevel != "" {
				thinking = meta.ThinkingLevel
			}
			if contextWindow == 0 && meta.ContextWindow > 0 {
				contextWindow = meta.ContextWindow
			}
			if contextWindow == 0 && meta.CurrentModel.ContextWindow > 0 {
				contextWindow = meta.CurrentModel.ContextWindow
			}
			modes = meta.Modes
			curMode = meta.CurrentMode
			canFork = meta.CanFork
		}
		if contextWindow == 0 {
			contextWindow = defaultACPContextWindow(backend, model)
		}
	}
	if thinking == "" && backend == backendPiG {
		// PiG 0.8+ (Pi 1.6+) starts new sessions on "medium"; older files
		// without a thinking_level_change entry used to read as "off".
		thinking = "medium"
	}
	data := frame{
		"model": frame{
			"provider":      provider,
			"id":            model,
			"name":          model,
			"contextWindow": contextWindow,
		},
		"thinkingLevel": thinking,
		"isStreaming":   false,
		"isCompacting":  false,
		"sessionFile":   path,
		"sessionId":     sid,
		"backend":       backend,
		"messageCount":  count,
		// A lazy standby draft (path == "") is live/ready for input, not read-only.
		"live": path == "",
	}
	if len(modes) > 0 {
		data["availableModes"] = modes
		data["mode"] = curMode
	}
	if canFork {
		data["canFork"] = true
	}
	return frame{
		"type":        "response",
		"id":          id,
		"command":     "get_state",
		"success":     true,
		"sessionPath": path,
		"data":        data,
	}
}

func (s *session) syntheticMessages(id any) frame {
	limit, imageMode, before, limited := s.takeHistoryLimit(id)
	activePath := s.activePathValue()
	if activePath != "" && backendForSessionPath(activePath) != backendPiG {
		s.hydrateACPSession(activePath)
	}
	all := s.cachedMessages(activePath)
	if imageMode == "ref" {
		all = s.rewriteHistoryImages(all)
		s.rememberImageRefs(activePath, all)
	}
	start := 0
	end := len(all)
	window := all
	if limited {
		window, start = clipHistoryRange(all, limit, before)
		end = historyRangeEnd(len(all), before)
	}
	return frame{
		"type":        "response",
		"id":          id,
		"command":     "get_messages",
		"success":     true,
		"sessionPath": activePath,
		"data": frame{
			"messages":     window,
			"historyStart": start,
			"historyEnd":   end,
			"historyTotal": len(all),
		},
	}
}

// historyAlignSlack bounds how far a page may move back to reach the user
// message that opened its first turn.
const historyAlignSlack = 24

// maxStreamText caps the assistant text replayed to a reconnecting client.
// Anything longer is re-read from the session file by get_messages.
const maxStreamText = 1 << 20

// historyByteBudget bounds a history page by content, not only by message
// count. A single message can carry a few megabytes of base64 screenshots, so
// "the newest 200 messages" was not a bound on what crossed the socket and was
// parsed on the phone.
const historyByteBudget = 8 << 20

// historyRangeEnd clamps a cursor request to the stored transcript. A negative
// before means the newest page (the legacy growing-window path).
func historyRangeEnd(total, before int) int {
	if before < 0 || before > total {
		return total
	}
	return before
}

// clipHistory keeps the newest `limit` messages of a transcript.
func clipHistory(messages []json.RawMessage, limit int) ([]json.RawMessage, int) {
	return clipHistoryRange(messages, limit, -1)
}

// clipHistoryRange returns the page of at most `limit` messages ending before
// `before` (exclusive; negative means the transcript end). The window is moved
// back to the start of the turn that opened it, so a page does not begin with a
// tool result whose call sits on the previous page. Keeping the end fixed is
// what lets a byte-budgeted page still advance: the caller requests the next
// page with before=historyStart.
func clipHistoryRange(messages []json.RawMessage, limit, before int) ([]json.RawMessage, int) {
	total := len(messages)
	end := historyRangeEnd(total, before)
	if end == 0 {
		return []json.RawMessage{}, 0
	}
	start := 0
	if limit > 0 && end > limit {
		start = end - limit
	}
	// Byte budget: walk back from the end of this page while it still fits.
	// One message is always kept, even when it alone exceeds the budget.
	bytes := 0
	byteStart := end
	for i := end - 1; i >= start; i-- {
		if bytes+len(messages[i]) > historyByteBudget && i < end-1 {
			break
		}
		bytes += len(messages[i])
		byteStart = i
	}
	if byteStart > start {
		start = byteStart
	}
	// Move the window back to the user message that opened the turn, but do not
	// let the alignment blow past the byte budget (24 tool results can be
	// tens of megabytes).
	windowBytes := 0
	for i := start; i < end; i++ {
		windowBytes += len(messages[i])
	}
	for i := 0; i < historyAlignSlack && start > 0; i++ {
		if messageRole(messages[start]) == "user" {
			break
		}
		if windowBytes+len(messages[start-1]) > historyByteBudget*3/2 {
			break
		}
		start--
		windowBytes += len(messages[start])
	}
	return messages[start:end], start
}

// mergeHistory keeps the whole disk transcript and appends the messages pig
// has that are newer than the file (typically the partial assistant message of
// a running turn). Byte equality is enough: both sides carry pig's raw JSON.
func mergeHistory(disk, tail []json.RawMessage) []json.RawMessage {
	if len(disk) == 0 {
		return tail
	}
	if len(tail) == 0 {
		return disk
	}
	// Session files are append-only, so the runtime tail is almost always a
	// suffix of the file (or the whole file plus one streaming message).
	// Finding the common suffix first turns the common case into O(1) slice
	// returns instead of hashing every message of a 18 MB transcript.
	common := 0
	for common < len(disk) && common < len(tail) {
		if !bytes.Equal(disk[len(disk)-1-common], tail[len(tail)-1-common]) {
			break
		}
		common++
	}
	if common == len(tail) {
		return disk
	}
	if common == len(disk) {
		return tail
	}
	// Compaction can leave a tail whose head overlaps the middle of the file.
	// Only the unaligned parts need a content check, and a fixed-size digest
	// keeps multi-megabyte messages out of the map (string(message) copied
	// every message and held it for the life of the call).
	seen := make(map[[32]byte]bool, len(disk)+len(tail))
	out := make([]json.RawMessage, 0, len(disk)+len(tail)-common)
	// The disk row carries the session id the app's search hits point at; the
	// runtime tail for the same message does not, so a byte-level key kept
	// both and the transcript showed every recent turn twice. Key on the
	// message body and keep the disk copy (which has the id).
	add := func(message json.RawMessage, key []byte) {
		var sum [32]byte
		if len(key) > 0 {
			sum = sha256.Sum256(key)
		} else {
			sum = sha256.Sum256(message)
		}
		if seen[sum] {
			return
		}
		seen[sum] = true
		out = append(out, message)
	}
	for _, message := range disk[:len(disk)-common] {
		add(message, messageBodyKey(message))
	}
	for _, message := range tail {
		add(message, messageBodyKey(message))
	}
	return out
}

// messageBodyKey identifies a message by what it says rather than by its
// envelope, so the same turn read from the file and from the runtime's memory
// compares equal. Falls back to nil (raw bytes) for a row without a message
// object, which then dedupes only against an exact copy.
func messageBodyKey(raw json.RawMessage) []byte {
	// Rows are the message object itself (role/content/toolCallId/...), with
	// the session id written in by the relay on the disk path only. Drop the
	// two fields the sources disagree on and key on the rest.
	var body map[string]json.RawMessage
	if json.Unmarshal(raw, &body) != nil {
		return nil
	}
	delete(body, "id")
	delete(body, "timestamp")
	encoded, err := json.Marshal(body)
	if err != nil {
		return nil
	}
	return encoded
}

func messageRole(raw json.RawMessage) string {
	var head struct {
		Role string `json:"role"`
	}
	_ = json.Unmarshal(raw, &head)
	return head.Role
}

// wantHistory records the page size (and optional image mode) requested for a
// get_messages id. The reply is cut when it arrives, whoever produces it.
func (s *session) wantHistory(id any, limit int, imageMode string) {
	s.wantHistoryRange(id, limit, imageMode, -1)
}

// wantHistoryRange records a cursor page request too. before is an exclusive
// transcript index; negative asks for the newest page.
func (s *session) wantHistoryRange(id any, limit int, imageMode string, before int) {
	key := fmt.Sprint(id)
	s.historyMu.Lock()
	defer s.historyMu.Unlock()
	if s.historyLimits == nil || len(s.historyLimits) > 32 {
		s.historyLimits = map[string]int{}
		s.imageModes = map[string]string{}
		s.historyBefore = map[string]int{}
	}
	s.historyLimits[key] = limit
	if before >= 0 {
		if s.historyBefore == nil {
			s.historyBefore = map[string]int{}
		}
		s.historyBefore[key] = before
	} else {
		delete(s.historyBefore, key)
	}
	if imageMode == "ref" {
		if s.imageModes == nil {
			s.imageModes = map[string]string{}
		}
		s.imageModes[key] = imageMode
	} else {
		delete(s.imageModes, key)
	}
}

func (s *session) takeHistoryLimit(id any) (int, string, int, bool) {
	key := fmt.Sprint(id)
	s.historyMu.Lock()
	defer s.historyMu.Unlock()
	limit, ok := s.historyLimits[key]
	mode := s.imageModes[key]
	before, hasBefore := s.historyBefore[key]
	delete(s.historyLimits, key)
	delete(s.imageModes, key)
	delete(s.historyBefore, key)
	if !hasBefore {
		before = -1
	}
	return limit, mode, before, ok
}

// fitHistory trims a forwarded get_messages reply to the window the app asked
// for. pig answers with the whole transcript, screenshots included, so a
// 4000-message session would otherwise cross the socket as one ~18 MB line and
// be parsed in full on the phone.
func (s *session) fitHistory(payload []byte, paths ...string) []byte {
	head := payload
	if len(head) > 256 {
		head = head[:256]
	}
	if !bytes.Contains(head, []byte(`"command":"get_messages"`)) {
		return payload
	}
	// One pass into known fields: get_messages replies carry nothing else, and
	// decoding into maps would copy the whole payload twice more.
	var env struct {
		Type        string          `json:"type"`
		ID          json.RawMessage `json:"id"`
		Command     string          `json:"command"`
		Success     bool            `json:"success"`
		Error       string          `json:"error,omitempty"`
		SessionPath string          `json:"sessionPath,omitempty"`
		Data        struct {
			Messages []json.RawMessage `json:"messages"`
		} `json:"data"`
	}
	if err := json.Unmarshal(payload, &env); err != nil {
		return payload
	}
	var id any
	_ = json.Unmarshal(env.ID, &id)
	limit, imageMode, before, ok := s.takeHistoryLimit(id)
	if !ok || limit <= 0 {
		return payload
	}
	if !env.Success {
		return payload
	}
	messages := env.Data.Messages
	// pig's runtime may only hold the last context window after compaction,
	// while the session file still has every turn. Merge the disk transcript
	// under pig's tail so pulling history during a turn is not capped at what
	// the model currently remembers.
	path := s.activePathValue()
	if len(paths) > 0 {
		path = paths[0]
	}
	if path != "" {
		if disk := s.cachedMessages(path); len(disk) > len(messages) {
			messages = mergeHistory(disk, messages)
		}
	}
	if len(messages) == 0 {
		return payload
	}
	// Rewrite screenshots before clipping: otherwise the byte budget counts
	// multi-megabyte inline base64, pins the window to the same newest suffix
	// for every larger limit, and older pages can never be reached.
	if imageMode == "ref" {
		messages = s.rewriteHistoryImages(messages)
		s.rememberImageRefs(path, messages)
	}
	window, start := clipHistoryRange(messages, limit, before)
	end := historyRangeEnd(len(messages), before)
	out, err := json.Marshal(struct {
		Type        string          `json:"type"`
		ID          json.RawMessage `json:"id"`
		Command     string          `json:"command"`
		Success     bool            `json:"success"`
		Error       string          `json:"error,omitempty"`
		SessionPath string          `json:"sessionPath,omitempty"`
		Data        struct {
			Messages     []json.RawMessage `json:"messages"`
			HistoryStart int               `json:"historyStart"`
			HistoryEnd   int               `json:"historyEnd"`
			HistoryTotal int               `json:"historyTotal"`
		} `json:"data"`
	}{
		Type:        env.Type,
		ID:          env.ID,
		Command:     env.Command,
		Success:     env.Success,
		Error:       env.Error,
		SessionPath: env.SessionPath,
		Data: struct {
			Messages     []json.RawMessage `json:"messages"`
			HistoryStart int               `json:"historyStart"`
			HistoryEnd   int               `json:"historyEnd"`
			HistoryTotal int               `json:"historyTotal"`
		}{window, start, end, len(messages)},
	})
	if err != nil {
		return payload
	}
	return out
}

// msgCacheKeep bounds the cache: every entry can hold a few megabytes.
const msgCacheKeep = 4

// cachedMessages avoids re-reading multi-megabyte JSONL files when switching
// back and forth between history sessions.
//
// Session files are append-only, so when the file only grew we read the new
// tail instead of the whole thing. Without that every reconnect after a turn
// paid for the full 10-20 MB file scan.
func (s *session) cachedMessages(path string) []json.RawMessage {
	if path == "" {
		return []json.RawMessage{}
	}
	info, err := os.Stat(path)
	if err != nil {
		return []json.RawMessage{}
	}
	s.msgMu.Lock()
	entry, ok := s.msgCache[path]
	s.msgMu.Unlock()
	if ok && entry.size == info.Size() && entry.mod.Equal(info.ModTime()) {
		return entry.messages
	}
	var messages []json.RawMessage
	if ok && info.Size() > entry.size {
		messages = make([]json.RawMessage, 0, len(entry.messages)+16)
		messages = append(messages, entry.messages...)
		messages = append(messages, readMessagesFrom(path, entry.size)...)
	} else {
		messages = readSessionMessages(path)
	}
	s.msgMu.Lock()
	if len(s.msgCache) >= msgCacheKeep {
		for cachedPath := range s.msgCache {
			if cachedPath != path {
				delete(s.msgCache, cachedPath)
				break
			}
		}
	}
	s.msgCache[path] = msgCacheEntry{
		size:     info.Size(),
		mod:      info.ModTime(),
		messages: messages,
	}
	s.msgMu.Unlock()
	return messages
}
