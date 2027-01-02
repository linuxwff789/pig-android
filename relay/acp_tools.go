package main

import (
	"bytes"
	"encoding/json"
	"fmt"
	"strings"
	"time"
)

// acpToolEvent captures all fields of an ACP `tool_call` or `tool_call_update`
// notification, including inline `status`, `args`, `locations`, `rawOutput`,
// and `content` blocks (which AGY emits directly on `tool_call` during replay).
type acpToolEvent struct {
	ToolCallID string
	Name       string
	Kind       string
	Title      string
	Status     string
	HasInput   bool
	Args       json.RawMessage
	Text       string
	Diff       string
	Images     []frame
	ExitCode   *int
}

func (e acpToolEvent) isTerminal() bool {
	switch strings.ToLower(strings.TrimSpace(e.Status)) {
	case "completed", "failed", "error", "cancelled":
		return true
	default:
		return false
	}
}

func (e acpToolEvent) isError() bool {
	st := strings.ToLower(strings.TrimSpace(e.Status))
	return st == "failed" || st == "error"
}

func (e acpToolEvent) resolvedName(fallback string) string {
	if fallback != "" {
		return fallback
	}
	if e.Name != "" {
		return e.Name
	}
	if e.Kind != "" {
		return e.Kind
	}
	if e.Title != "" {
		return e.Title
	}
	return "tool"
}

func parseACPToolEvent(raw json.RawMessage) (acpToolEvent, bool) {
	var u struct {
		ToolCallID string          `json:"toolCallId"`
		Name       string          `json:"name"`
		Title      string          `json:"title"`
		Kind       string          `json:"kind"`
		Status     string          `json:"status"`
		RawInput   json.RawMessage `json:"rawInput"`
		Args       json.RawMessage `json:"args"`
		Locations  []struct {
			Path string `json:"path"`
		} `json:"locations"`
		RawOutput json.RawMessage `json:"rawOutput"`
		Content   []struct {
			Type     string `json:"type"`
			Text     string `json:"text"`
			Path     string `json:"path"`
			OldText  string `json:"oldText"`
			NewText  string `json:"newText"`
			Data     string `json:"data"`
			MimeType string `json:"mimeType"`
			Content  *struct {
				Type     string `json:"type"`
				Text     string `json:"text"`
				Data     string `json:"data"`
				MimeType string `json:"mimeType"`
			} `json:"content"`
		} `json:"content"`
	}
	if json.Unmarshal(raw, &u) != nil || u.ToolCallID == "" {
		return acpToolEvent{}, false
	}

	ev := acpToolEvent{
		ToolCallID: u.ToolCallID,
		Name:       strings.TrimSpace(u.Name),
		Kind:       strings.TrimSpace(u.Kind),
		Title:      strings.TrimSpace(u.Title),
		Status:     strings.TrimSpace(u.Status),
	}

	inputRaw := bytes.TrimSpace(u.RawInput)
	if len(inputRaw) == 0 || bytes.Equal(inputRaw, []byte("null")) || bytes.Equal(inputRaw, []byte("{}")) {
		alt := bytes.TrimSpace(u.Args)
		if len(alt) > 0 && !bytes.Equal(alt, []byte("null")) {
			inputRaw = alt
		}
	}
	locPath := ""
	for _, loc := range u.Locations {
		if strings.TrimSpace(loc.Path) != "" {
			locPath = strings.TrimSpace(loc.Path)
			break
		}
	}
	if len(inputRaw) > 0 && !bytes.Equal(inputRaw, []byte("null")) {
		ev.HasInput = true
		ev.Args = enrichToolArgsWithPath(normalizeToolArgs(inputRaw, ev.Title), locPath)
	} else if locPath != "" {
		ev.HasInput = true
		b, _ := json.Marshal(frame{"path": locPath, "title": ev.Title})
		ev.Args = b
	} else {
		ev.Args = normalizeToolArgs(nil, ev.Title)
	}

	var textBuf strings.Builder
	var diffBuf strings.Builder
	for _, c := range u.Content {
		switch c.Type {
		case "diff":
			if c.OldText != "" || c.NewText != "" {
				p := firstNonEmpty(c.Path, locPath)
				if diffBuf.Len() > 0 {
					diffBuf.WriteByte('\n')
				}
				diffBuf.WriteString(buildUnifiedDiff(p, c.OldText, c.NewText))
			}
		case "image":
			if c.Data != "" {
				ev.Images = append(ev.Images, frame{
					"type":     "image",
					"data":     c.Data,
					"mimeType": firstNonEmpty(c.MimeType, "image/png"),
				})
			}
		default:
			if c.Text != "" {
				textBuf.WriteString(c.Text)
			} else if c.Content != nil {
				if c.Content.Type == "image" && c.Content.Data != "" {
					ev.Images = append(ev.Images, frame{
						"type":     "image",
						"data":     c.Content.Data,
						"mimeType": firstNonEmpty(c.Content.MimeType, "image/png"),
					})
				} else if c.Content.Text != "" {
					textBuf.WriteString(c.Content.Text)
				}
			}
		}
	}

	rawOut := bytes.TrimSpace(u.RawOutput)
	if len(rawOut) > 0 && !bytes.Equal(rawOut, []byte("null")) && !bytes.Equal(rawOut, []byte("{}")) {
		var outObj struct {
			Output   string `json:"output"`
			ExitCode *int   `json:"exit_code"`
		}
		if json.Unmarshal(rawOut, &outObj) == nil && (outObj.Output != "" || outObj.ExitCode != nil) {
			ev.ExitCode = outObj.ExitCode
			if textBuf.Len() == 0 && outObj.Output != "" {
				textBuf.WriteString(outObj.Output)
			}
		} else if textBuf.Len() == 0 {
			var s string
			if json.Unmarshal(rawOut, &s) == nil {
				textBuf.WriteString(s)
			} else {
				textBuf.Write(rawOut)
			}
		}
	}

	ev.Text = textBuf.String()
	ev.Diff = diffBuf.String()
	return ev, true
}

func enrichToolArgsWithPath(args json.RawMessage, locPath string) json.RawMessage {
	if locPath == "" || len(args) == 0 || args[0] != '{' {
		return args
	}
	var obj map[string]any
	if json.Unmarshal(args, &obj) != nil || obj == nil {
		return args
	}
	for _, k := range []string{"path", "file_path", "Path", "FilePath"} {
		if v, ok := obj[k].(string); ok && strings.TrimSpace(v) != "" {
			return args
		}
	}
	obj["path"] = locPath
	if b, err := json.Marshal(obj); err == nil {
		return b
	}
	return args
}

// synthesizeDiffFromToolArgs derives a unified diff directly from tool
// arguments when an ACP agent or DSH history record did not supply a separate
// `type: "diff"` content block.
func synthesizeDiffFromToolArgs(toolName string, rawArgs json.RawMessage) string {
	trimmed := bytes.TrimSpace(rawArgs)
	if len(trimmed) == 0 || trimmed[0] != '{' {
		return ""
	}
	var obj map[string]any
	if json.Unmarshal(trimmed, &obj) != nil || len(obj) == 0 {
		return ""
	}

	lowName := strings.ToLower(strings.TrimSpace(toolName))

	// DSH `apply_patch` passes the complete patch in `input`.
	if lowName == "apply_patch" {
		if patch, ok := obj["input"].(string); ok && strings.TrimSpace(patch) != "" {
			return strings.TrimRight(patch, "\n")
		}
	}

	path := firstJSONString(obj, "path", "file_path", "Path", "FilePath", "TargetFile")

	// DSH `edit`: {file_path, old_string, new_string}
	oldStr, hasOld := obj["old_string"].(string)
	newStr, hasNew := obj["new_string"].(string)
	if hasOld || hasNew {
		if oldStr != "" || newStr != "" {
			return buildUnifiedDiff(path, oldStr, newStr)
		}
	}

	// AGY `edit_file` single edit: {Path, Target, Replacement}
	targetStr, hasTarget := obj["Target"].(string)
	replStr, hasRepl := obj["Replacement"].(string)
	if hasTarget || hasRepl {
		if targetStr != "" || replStr != "" {
			return buildUnifiedDiff(path, targetStr, replStr)
		}
	}

	// AGY `edit_file` multi edit: {Path, Edits: [{Target, Replacement}, ...]}
	if editsRaw, ok := obj["Edits"].([]any); ok && len(editsRaw) > 0 {
		var sb strings.Builder
		for _, item := range editsRaw {
			m, ok := item.(map[string]any)
			if !ok {
				continue
			}
			t, _ := m["Target"].(string)
			r, _ := m["Replacement"].(string)
			if t == "" && r == "" {
				continue
			}
			if sb.Len() > 0 {
				sb.WriteByte('\n')
			}
			sb.WriteString(buildUnifiedDiff(path, t, r))
		}
		if sb.Len() > 0 {
			return sb.String()
		}
	}

	// PiG `edit`: {path, edits: [{oldText, newText}, ...]}
	if editsRaw, ok := obj["edits"].([]any); ok && len(editsRaw) > 0 {
		var sb strings.Builder
		for _, item := range editsRaw {
			m, ok := item.(map[string]any)
			if !ok {
				continue
			}
			o := firstJSONString(m, "oldText", "old_string", "Target")
			n := firstJSONString(m, "newText", "new_string", "Replacement")
			if o == "" && n == "" {
				continue
			}
			if sb.Len() > 0 {
				sb.WriteByte('\n')
			}
			sb.WriteString(buildUnifiedDiff(path, o, n))
		}
		if sb.Len() > 0 {
			return sb.String()
		}
	}

	return ""
}

func firstJSONString(m map[string]any, keys ...string) string {
	for _, k := range keys {
		if v, ok := m[k].(string); ok && strings.TrimSpace(v) != "" {
			return v
		}
	}
	return ""
}

type diffOp struct {
	kind byte // ' ', '-', '+'
	line string
	oldN int // 1-based line number in old file
	newN int // 1-based line number in new file
}

// buildUnifiedDiff produces a real context-hunk unified diff suitable for
// Pig's DiffBlock, trimming unchanged prefix/suffix lines so whole-file ACP
// `type: "diff"` payloads render as clean, surgical hunks.
func buildUnifiedDiff(path, oldText, newText string) string {
	oldLines := splitNonEmptyLines(oldText)
	newLines := splitNonEmptyLines(newText)
	if len(oldLines) == 0 && len(newLines) == 0 {
		return ""
	}

	// Fast-trim matching prefix & suffix lines.
	prefix := 0
	for prefix < len(oldLines) && prefix < len(newLines) && oldLines[prefix] == newLines[prefix] {
		prefix++
	}
	suffix := 0
	for suffix < len(oldLines)-prefix && suffix < len(newLines)-prefix &&
		oldLines[len(oldLines)-1-suffix] == newLines[len(newLines)-1-suffix] {
		suffix++
	}
	if prefix == len(oldLines) && prefix == len(newLines) {
		return ""
	}

	midOld := oldLines[prefix : len(oldLines)-suffix]
	midNew := newLines[prefix : len(newLines)-suffix]

	var ops []diffOp
	// Keep up to 3 lines of leading context before the changed region.
	const ctxLines = 3
	leadStart := prefix - ctxLines
	if leadStart < 0 {
		leadStart = 0
	}
	for i := leadStart; i < prefix; i++ {
		ops = append(ops, diffOp{kind: ' ', line: oldLines[i], oldN: i + 1, newN: i + 1})
	}

	if len(midOld)*len(midNew) <= 400_000 {
		ops = append(ops, computeLCSOps(midOld, midNew, prefix+1, prefix+1)...)
	} else {
		for i, l := range midOld {
			ops = append(ops, diffOp{kind: '-', line: l, oldN: prefix + i + 1, newN: prefix + 1})
		}
		for i, l := range midNew {
			ops = append(ops, diffOp{kind: '+', line: l, oldN: prefix + len(midOld) + 1, newN: prefix + i + 1})
		}
	}

	tailCount := suffix
	if tailCount > ctxLines {
		tailCount = ctxLines
	}
	oldTailBase := len(oldLines) - suffix
	newTailBase := len(newLines) - suffix
	for i := 0; i < tailCount; i++ {
		ops = append(ops, diffOp{
			kind: ' ',
			line: oldLines[oldTailBase+i],
			oldN: oldTailBase + i + 1,
			newN: newTailBase + i + 1,
		})
	}

	var sb strings.Builder
	if path != "" {
		sb.WriteString("--- a/")
		sb.WriteString(path)
		sb.WriteByte('\n')
		sb.WriteString("+++ b/")
		sb.WriteString(path)
		sb.WriteByte('\n')
	}

	// Partition ops into hunks with at most `ctxLines` context around edits.
	writeHunks(&sb, ops, ctxLines)
	return strings.TrimRight(sb.String(), "\n")
}

func computeLCSOps(a, b []string, oldBase, newBase int) []diffOp {
	m, n := len(a), len(b)
	// DP table over suffix lengths (bottom-up).
	dp := make([][]int, m+1)
	for i := range dp {
		dp[i] = make([]int, n+1)
	}
	for i := m - 1; i >= 0; i-- {
		for j := n - 1; j >= 0; j-- {
			if a[i] == b[j] {
				dp[i][j] = dp[i+1][j+1] + 1
			} else if dp[i+1][j] >= dp[i][j+1] {
				dp[i][j] = dp[i+1][j]
			} else {
				dp[i][j] = dp[i][j+1]
			}
		}
	}
	ops := make([]diffOp, 0, m+n)
	i, j := 0, 0
	for i < m || j < n {
		if i < m && j < n && a[i] == b[j] {
			ops = append(ops, diffOp{kind: ' ', line: a[i], oldN: oldBase + i, newN: newBase + j})
			i++
			j++
		} else if i < m && (j == n || dp[i+1][j] >= dp[i][j+1]) {
			ops = append(ops, diffOp{kind: '-', line: a[i], oldN: oldBase + i, newN: newBase + j})
			i++
		} else {
			ops = append(ops, diffOp{kind: '+', line: b[j], oldN: oldBase + i, newN: newBase + j})
			j++
		}
	}
	return ops
}

func writeHunks(sb *strings.Builder, ops []diffOp, ctx int) {
	// Find indices of non-context ops.
	type span struct{ start, end int }
	var spans []span
	for i, op := range ops {
		if op.kind == ' ' {
			continue
		}
		lo := i - ctx
		if lo < 0 {
			lo = 0
		}
		hi := i + ctx + 1
		if hi > len(ops) {
			hi = len(ops)
		}
		if len(spans) > 0 && lo <= spans[len(spans)-1].end {
			if hi > spans[len(spans)-1].end {
				spans[len(spans)-1].end = hi
			}
		} else {
			spans = append(spans, span{lo, hi})
		}
	}
	for _, sp := range spans {
		slice := ops[sp.start:sp.end]
		if len(slice) == 0 {
			continue
		}
		oldStart := slice[0].oldN
		newStart := slice[0].newN
		oldCount, newCount := 0, 0
		for _, op := range slice {
			switch op.kind {
			case ' ':
				oldCount++
				newCount++
			case '-':
				oldCount++
			case '+':
				newCount++
			}
		}
		sb.WriteString(fmt.Sprintf("@@ -%d,%d +%d,%d @@\n", oldStart, oldCount, newStart, newCount))
		for _, op := range slice {
			sb.WriteByte(op.kind)
			sb.WriteString(op.line)
			sb.WriteByte('\n')
		}
	}
}

// acpPlanStep represents one checklist item from either ACP `sessionUpdate: "plan"`
// or plan-tracking tool calls such as AGY `update_steps` / DSH `todo_write`.
type acpPlanStep struct {
	Text   string `json:"text"`
	Done   bool   `json:"done"`
	Status string `json:"status,omitempty"`
}

func normalizePlanStepStatus(raw string, done bool) (string, bool) {
	st := strings.ToLower(strings.TrimSpace(raw))
	switch st {
	case "done", "completed", "complete", "finished":
		return "done", true
	case "in_progress", "running", "active", "working":
		return "in_progress", false
	case "failed", "error":
		return "failed", false
	case "skipped", "cancelled", "canceled":
		return "skipped", true
	case "pending", "todo", "queued":
		return "pending", false
	default:
		if done {
			return "done", true
		}
		return "pending", false
	}
}

// extractPlanStepsFromTool checks whether a tool call updates a task checklist
// (`update_steps`, `update_plan`, `todo_write`, `write_todos`) and extracts its
// ordered steps so Pig Android can render the native PlanCard progress widget.
func extractPlanStepsFromTool(toolName string, rawArgs json.RawMessage) (string, []acpPlanStep, bool) {
	low := strings.ToLower(strings.TrimSpace(toolName))
	switch low {
	case "update_steps", "update_plan", "todo_write", "write_todos", "plan_update":
	default:
		return "", nil, false
	}
	trimmed := bytes.TrimSpace(rawArgs)
	if len(trimmed) == 0 || trimmed[0] != '{' {
		return "", nil, false
	}
	var obj map[string]any
	if json.Unmarshal(trimmed, &obj) != nil {
		return "", nil, false
	}
	title := firstJSONString(obj, "title", "planTitle", "goal", "name")
	var rawList []any
	for _, key := range []string{"steps", "todos", "entries", "items"} {
		if arr, ok := obj[key].([]any); ok && len(arr) > 0 {
			rawList = arr
			break
		}
	}
	if len(rawList) == 0 {
		return "", nil, false
	}
	steps := make([]acpPlanStep, 0, len(rawList))
	for _, item := range rawList {
		switch v := item.(type) {
		case string:
			t := strings.TrimSpace(v)
			if t != "" {
				steps = append(steps, acpPlanStep{Text: t, Status: "pending"})
			}
		case map[string]any:
			t := strings.TrimSpace(firstJSONString(v, "title", "content", "text", "step", "description"))
			if t == "" {
				continue
			}
			doneBool, _ := v["done"].(bool)
			if !doneBool {
				doneBool, _ = v["completed"].(bool)
			}
			stStr := firstJSONString(v, "status", "state")
			st, done := normalizePlanStepStatus(stStr, doneBool)
			steps = append(steps, acpPlanStep{Text: t, Done: done, Status: st})
		}
	}
	if len(steps) == 0 {
		return "", nil, false
	}
	return title, steps, true
}

func buildPlanWidgetJSON(title string, steps []acpPlanStep) string {
	if strings.TrimSpace(title) == "" {
		title = "执行计划"
	}
	payload := map[string]any{
		"plan": map[string]any{
			"title": title,
			"steps": steps,
		},
	}
	b, err := json.Marshal(payload)
	if err != nil {
		return ""
	}
	return string(b)
}

func buildPlanStatusText(steps []acpPlanStep) string {
	if len(steps) == 0 {
		return ""
	}
	done := 0
	activeText := ""
	for _, st := range steps {
		if st.Done {
			done++
		} else if activeText == "" && st.Status == "in_progress" {
			activeText = st.Text
		}
	}
	if done == len(steps) {
		return fmt.Sprintf("📋 %d/%d · 已完成", done, len(steps))
	}
	if activeText == "" {
		for _, st := range steps {
			if !st.Done {
				activeText = st.Text
				break
			}
		}
	}
	if activeText != "" {
		return fmt.Sprintf("📋 %d/%d · %s", done, len(steps), truncateRunes(activeText, 28))
	}
	return fmt.Sprintf("📋 %d/%d", done, len(steps))
}

// acpTrackedTask represents a background command, scheduled timer/cron,
// subagent, or workflow tracked across an ACP session.
type acpTrackedTask struct {
	ID        string `json:"id"`
	Kind      string `json:"kind"`     // "subagent" | "task" | "schedule" | "workflow"
	Title     string `json:"title"`
	Subtitle  string `json:"subtitle,omitempty"`
	State     string `json:"state"`    // "running" | "done" | "failed"
	Meta      string `json:"meta,omitempty"`
	StartedAt int64  `json:"startedAt,omitempty"`
}

type acpTaskTracker struct {
	tasks map[string]*acpTrackedTask
	order []string
}

func newACPTaskTracker() *acpTaskTracker {
	return &acpTaskTracker{tasks: map[string]*acpTrackedTask{}}
}

func (t *acpTaskTracker) reset() {
	t.tasks = map[string]*acpTrackedTask{}
	t.order = nil
}

func (t *acpTaskTracker) upsert(item acpTrackedTask) {
	if item.ID == "" {
		return
	}
	if existing, ok := t.tasks[item.ID]; ok {
		if item.Kind != "" {
			existing.Kind = item.Kind
		}
		if item.Title != "" {
			existing.Title = item.Title
		}
		if item.Subtitle != "" {
			existing.Subtitle = item.Subtitle
		}
		if item.State != "" {
			existing.State = item.State
		}
		if item.Meta != "" {
			existing.Meta = item.Meta
		}
		return
	}
	cp := item
	if cp.StartedAt == 0 {
		cp.StartedAt = time.Now().UnixMilli()
	}
	t.tasks[cp.ID] = &cp
	t.order = append(t.order, cp.ID)
}

func (t *acpTaskTracker) onToolStart(callID, toolName string, rawArgs json.RawMessage) bool {
	if callID == "" {
		return false
	}
	low := strings.ToLower(strings.TrimSpace(toolName))
	var obj map[string]any
	if len(rawArgs) > 0 && rawArgs[0] == '{' {
		_ = json.Unmarshal(rawArgs, &obj)
	}
	switch low {
	case "invoke_subagent", "subagent":
		role := firstJSONString(obj, "Role", "label", "TypeName", "name")
		if role == "" {
			role = "子代理"
		}
		typ := firstJSONString(obj, "TypeName", "model")
		prompt := truncateRunes(firstJSONString(obj, "Prompt", "task"), 80)
		t.upsert(acpTrackedTask{
			ID:       callID,
			Kind:     "subagent",
			Title:    role,
			Subtitle: prompt,
			State:    "running",
			Meta:     firstNonEmpty(typ, "运行中"),
		})
		return true
	case "run_workflow":
		desc := firstJSONString(obj, "Description", "ScriptPath")
		if desc == "" {
			desc = "工作流"
		}
		t.upsert(acpTrackedTask{
			ID:       callID,
			Kind:     "workflow",
			Title:    truncateRunes(desc, 48),
			Subtitle: "工作流编排",
			State:    "running",
			Meta:     "运行中",
		})
		return true
	case "schedule":
		prompt := truncateRunes(firstJSONString(obj, "Prompt"), 56)
		if prompt == "" {
			prompt = "定时任务"
		}
		cron := firstJSONString(obj, "CronExpression")
		meta := cron
		if meta == "" {
			if sec := jsonInt64(obj, "DurationSeconds"); sec > 0 {
				meta = fmt.Sprintf("%ds", sec)
			} else {
				meta = "定时"
			}
		}
		t.upsert(acpTrackedTask{
			ID:       callID,
			Kind:     "schedule",
			Title:    prompt,
			Subtitle: "定时调度",
			State:    "running",
			Meta:     meta,
		})
		return true
	case "run_command", "execute", "bash":
		isDaemon, _ := obj["IsDaemon"].(bool)
		if isDaemon {
			title := firstJSONString(obj, "toolSummary", "CommandLine", "command")
			if title == "" {
				title = "后台常驻进程"
			}
			t.upsert(acpTrackedTask{
				ID:       callID,
				Kind:     "task",
				Title:    truncateRunes(strings.Split(title, "\n")[0], 48),
				Subtitle: "后台服务",
				State:    "running",
				Meta:     "常驻",
			})
			return true
		}
	case "job_output":
		jobID := firstJSONString(obj, "jobId", "job_id", "id")
		if jobID != "" {
			t.upsert(acpTrackedTask{
				ID:       jobID,
				Kind:     "task",
				Title:    jobID,
				Subtitle: "后台作业",
				State:    "running",
				Meta:     "查询中",
			})
			return true
		}
	case "manage_task":
		action := strings.ToLower(firstJSONString(obj, "Action", "action"))
		taskID := firstJSONString(obj, "TaskId", "taskId")
		if taskID != "" && action != "kill" {
			if _, exists := t.tasks[taskID]; !exists {
				t.upsert(acpTrackedTask{
					ID:       taskID,
					Kind:     "task",
					Title:    shortTaskTitle(taskID),
					Subtitle: taskID,
					State:    "running",
					Meta:     "后台运行",
				})
				return true
			}
		}
	}
	return false
}

// promoteActiveCommand registers an in-flight shell command as a tracked
// background/long-running task (e.g. AGY run_command still open after 2.5s or
// overlapped by another tool/message).
func (t *acpTaskTracker) promoteActiveCommand(callID, toolName string, rawArgs json.RawMessage) bool {
	if callID == "" {
		return false
	}
	low := strings.ToLower(strings.TrimSpace(toolName))
	if low != "run_command" && low != "execute" && low != "bash" {
		return false
	}
	if _, exists := t.tasks[callID]; exists {
		return false
	}
	var obj map[string]any
	if len(rawArgs) > 0 && rawArgs[0] == '{' {
		_ = json.Unmarshal(rawArgs, &obj)
	}
	summary := firstJSONString(obj, "toolSummary")
	cmd := strings.Split(firstJSONString(obj, "CommandLine", "command"), "\n")[0]
	title := firstNonEmpty(summary, cmd, "后台命令")
	subtitle := ""
	if summary != "" && cmd != "" && cmd != summary {
		subtitle = truncateRunes(cmd, 64)
	}
	t.upsert(acpTrackedTask{
		ID:       callID,
		Kind:     "task",
		Title:    truncateRunes(title, 48),
		Subtitle: subtitle,
		State:    "running",
		Meta:     "后台运行",
	})
	return true
}

func (t *acpTaskTracker) onToolUpdate(callID, toolName string, rawArgs json.RawMessage, output string) bool {
	low := strings.ToLower(strings.TrimSpace(toolName))
	if low != "run_command" && low != "execute" && low != "bash" {
		return false
	}
	taskID := extractPrefixedToken(output, "task id:")
	if taskID == "" && !strings.Contains(strings.ToLower(output), "running as a background task") {
		return false
	}
	changed := t.promoteActiveCommand(callID, toolName, rawArgs)
	if taskID != "" {
		if existing, ok := t.tasks[callID]; ok {
			if existing.Subtitle != taskID {
				existing.Subtitle = taskID
				changed = true
			}
			// Also mirror under taskID if manage_task later references it.
			if _, ok2 := t.tasks[taskID]; !ok2 && taskID != callID {
				delete(t.tasks, callID)
				existing.ID = taskID
				t.tasks[taskID] = existing
				for i, oid := range t.order {
					if oid == callID {
						t.order[i] = taskID
						break
					}
				}
				changed = true
			}
		}
	}
	return changed
}

func shortTaskTitle(taskID string) string {
	if idx := strings.LastIndex(taskID, "/"); idx >= 0 && idx+1 < len(taskID) {
		return taskID[idx+1:]
	}
	return truncateRunes(taskID, 36)
}

func (t *acpTaskTracker) onToolFinish(callID, toolName string, rawArgs json.RawMessage, output string, isErr bool) bool {
	low := strings.ToLower(strings.TrimSpace(toolName))
	var obj map[string]any
	if len(rawArgs) > 0 && rawArgs[0] == '{' {
		_ = json.Unmarshal(rawArgs, &obj)
	}
	switch low {
	case "run_command", "execute", "bash":
		if taskID := extractPrefixedToken(output, "task id:"); taskID != "" {
			title := firstJSONString(obj, "toolSummary", "CommandLine", "command")
			if title == "" {
				title = taskID
			}
			// Re-key from callID if it was already registered as daemon.
			delete(t.tasks, callID)
			t.upsert(acpTrackedTask{
				ID:       taskID,
				Kind:     "task",
				Title:    truncateRunes(strings.Split(title, "\n")[0], 48),
				Subtitle: taskID,
				State:    "running",
				Meta:     "后台运行",
			})
			return true
		}
		if existing, ok := t.tasks[callID]; ok {
			if isErr {
				existing.State = "failed"
				existing.Meta = "失败"
			} else {
				existing.State = "done"
				existing.Meta = "已完成"
			}
			return true
		}
	case "invoke_subagent":
		existing := t.tasks[callID]
		convID := extractPrefixedToken(output, "conversationId:")
		if convID == "" {
			convID = extractPrefixedToken(output, "conversation id:")
		}
		state := "running"
		meta := "后台运行"
		if isErr {
			state = "failed"
			meta = "失败"
		}
		if existing != nil {
			existing.State = state
			existing.Meta = meta
			if convID != "" && convID != callID {
				delete(t.tasks, callID)
				existing.ID = convID
				t.tasks[convID] = existing
				for i, oid := range t.order {
					if oid == callID {
						t.order[i] = convID
						break
					}
				}
			}
			return true
		}
	case "subagent":
		if existing, ok := t.tasks[callID]; ok {
			if isErr {
				existing.State = "failed"
				existing.Meta = "失败"
			} else {
				existing.State = "done"
				firstLine := strings.TrimSpace(strings.Split(output, "\n")[0])
				if strings.HasPrefix(firstLine, "timeout") || strings.HasPrefix(firstLine, "failed") {
					existing.State = "failed"
				}
				existing.Meta = "已完成"
			}
			return true
		}
	case "run_workflow":
		if existing, ok := t.tasks[callID]; ok {
			if isErr {
				existing.State = "failed"
				existing.Meta = "失败"
			} else if strings.Contains(strings.ToLower(output), "running in the background") {
				existing.State = "running"
				existing.Meta = "后台运行"
			} else {
				existing.State = "done"
				existing.Meta = "已完成"
			}
			return true
		}
	case "schedule":
		if existing, ok := t.tasks[callID]; ok {
			if isErr {
				existing.State = "failed"
				existing.Meta = "失败"
			} else {
				existing.State = "running"
			}
			return true
		}
	case "manage_task":
		action := strings.ToLower(firstJSONString(obj, "Action", "action"))
		taskID := firstJSONString(obj, "TaskId", "taskId")
		if taskID != "" {
			existing, ok := t.tasks[taskID]
			if !ok {
				// Find a command task whose subtitle holds this taskID.
				for _, cand := range t.tasks {
					if cand.Subtitle == taskID {
						existing = cand
						ok = true
						break
					}
				}
			}
			if !ok {
				t.upsert(acpTrackedTask{
					ID:       taskID,
					Kind:     "task",
					Title:    shortTaskTitle(taskID),
					Subtitle: taskID,
					State:    "running",
					Meta:     "后台运行",
				})
				existing = t.tasks[taskID]
			}
			if existing != nil {
				switch action {
				case "kill":
					existing.State = "done"
					existing.Meta = "已终止"
					return true
				case "status":
					lowOut := strings.ToLower(output)
					if strings.Contains(lowOut, "exited with code 0") || strings.Contains(lowOut, "status: done") || strings.Contains(lowOut, "completed") {
						existing.State = "done"
						existing.Meta = "已完成"
						return true
					}
					if strings.Contains(lowOut, "exited with code") || strings.Contains(lowOut, "failed") || strings.Contains(lowOut, "canceled") {
						existing.State = "failed"
						existing.Meta = "失败"
						return true
					}
					existing.State = "running"
					existing.Meta = "运行中"
					return true
				}
			}
		}
	case "manage_subagents":
		action := strings.ToLower(firstJSONString(obj, "Action", "action"))
		switch action {
		case "kill_all":
			changed := false
			for _, item := range t.tasks {
				if item.Kind == "subagent" && item.State == "running" {
					item.State = "done"
					item.Meta = "已结束"
					changed = true
				}
			}
			return changed
		case "kill":
			changed := false
			if ids, ok := obj["ConversationIds"].([]any); ok {
				for _, raw := range ids {
					if cid, ok := raw.(string); ok {
						if item, ok := t.tasks[cid]; ok {
							item.State = "done"
							item.Meta = "已结束"
							changed = true
						}
					}
				}
			}
			return changed
		}
	case "job_output":
		jobID := firstJSONString(obj, "jobId", "job_id", "id")
		if jobID != "" {
			if existing, ok := t.tasks[jobID]; ok {
				if isErr {
					existing.State = "failed"
					existing.Meta = "失败"
				} else {
					existing.State = "done"
					existing.Meta = "已读取"
				}
				return true
			}
		}
	}
	return false
}

func extractPrefixedToken(text, prefix string) string {
	low := strings.ToLower(text)
	idx := strings.Index(low, strings.ToLower(prefix))
	if idx < 0 {
		return ""
	}
	rest := strings.TrimSpace(text[idx+len(prefix):])
	fields := strings.Fields(rest)
	if len(fields) == 0 {
		return ""
	}
	return strings.Trim(fields[0], `"'.,;:)`)
}

func (t *acpTaskTracker) snapshot() []acpTrackedTask {
	if len(t.order) == 0 {
		return nil
	}
	// Only expose actively running background tasks / subagents; completed or
	// stopped items disappear from the live task card immediately.
	out := make([]acpTrackedTask, 0, len(t.order))
	for _, id := range t.order {
		if item, ok := t.tasks[id]; ok && item.State == "running" {
			out = append(out, *item)
		}
	}
	if len(out) > 12 {
		out = out[len(out)-12:]
	}
	return out
}

func (t *acpTaskTracker) widgetJSON() string {
	items := t.snapshot()
	if len(items) == 0 {
		return ""
	}
	b, err := json.Marshal(map[string]any{"tasks": items})
	if err != nil {
		return ""
	}
	return string(b)
}

func (t *acpTaskTracker) statusText() string {
	var subagents, tasks, schedules int
	for _, item := range t.tasks {
		if item.State != "running" {
			continue
		}
		switch item.Kind {
		case "subagent", "workflow":
			subagents++
		case "schedule":
			schedules++
		default:
			tasks++
		}
	}
	var parts []string
	if subagents > 0 {
		parts = append(parts, fmt.Sprintf("🤖 %d 子代理", subagents))
	}
	if tasks > 0 {
		parts = append(parts, fmt.Sprintf("⚙ %d 后台任务", tasks))
	}
	if schedules > 0 {
		parts = append(parts, fmt.Sprintf("⏰ %d 定时", schedules))
	}
	return strings.Join(parts, " · ")
}
