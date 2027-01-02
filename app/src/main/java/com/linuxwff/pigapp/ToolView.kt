package com.linuxwff.pigapp

import org.json.JSONObject

data class ToolPresentation(
    val headline: String,
    val metrics: String,
    val summary: String,
    val expanded: String,
    val diff: String = "",
    val running: Boolean = false,
    val error: Boolean = false,
)

/**
 * Turns a tool's raw args/result into the three views the card needs:
 * a headline (path/command), metrics (lines/bytes/diff counts), a short
 * summary and the full detail. Supports PiG, AGY, and DSH tool schemas and
 * never leaves an expanded card blank when args or output exist.
 */
fun toolPresentation(
    name: String?,
    argsJson: String,
    result: String,
    detailsJson: String,
    isError: Boolean,
    running: Boolean,
    text: (String, String) -> String = { _, fallback -> fallback },
): ToolPresentation {
    val tool = name ?: "tool"
    val kind = canonicalToolKind(tool)
    val args = runCatching { JSONObject(argsJson) }.getOrNull()
    val meta = runCatching { JSONObject(detailsJson) }.getOrNull()
    val details = meta?.optJSONObject("details")
    val structured = meta?.optJSONObject("structured")

    if (running) {
        val preview = when (kind) {
            "bash" -> firstArg(args, "command", "CommandLine").let { if (it.isNotBlank()) "$ $it" else prettyArgs(argsJson) }
            else -> prettyArgs(argsJson)
        }
        return ToolPresentation(
            headline = headlineFor(tool, kind, args),
            metrics = text("tool.running", "运行中…"),
            summary = "",
            expanded = preview,
            running = true,
        )
    }

    return when (kind) {
        "write" -> {
            val path = firstArg(args, "path", "file_path", "Path", "FilePath", "TargetFile")
            val content = firstArg(args, "content", "Content", "CodeContent")
            val diff = details?.optString("diff").orEmpty()
            val body = content.ifBlank { result }.ifBlank { prettyArgs(argsJson) }
            if (content.isBlank() && diff.isNotBlank()) {
                val (added, removed) = diffStats(diff)
                ToolPresentation(
                    headline = path.ifBlank { tool },
                    metrics = text("tool.metrics.diff", "+{added} −{removed}")
                        .replace("{added}", added.toString())
                        .replace("{removed}", removed.toString()),
                    summary = diff.lineSequence().take(8).joinToString("\n"),
                    expanded = diff,
                    diff = diff,
                    error = isError,
                )
            } else {
                ToolPresentation(
                    headline = path.ifBlank { tool },
                    metrics = text("tool.metrics.linesBytes", "{count} 行 · {bytes}")
                        .replace("{count}", lineCount(body).toString())
                        .replace("{bytes}", formatBytes(body.toByteArray(Charsets.UTF_8).size)),
                    summary = body.lineSequence().take(4).joinToString("\n"),
                    expanded = body,
                    error = isError,
                )
            }
        }

        "edit" -> {
            val path = firstArg(args, "path", "file_path", "Path", "FilePath", "TargetFile")
            val diff = details?.optString("diff").orEmpty()
                .ifBlank { synthesizeEditDiff(path, args) }
            val (added, removed) = diffStats(diff)
            val fallback = editStats(args, text)
            val body = diff
                .ifBlank { fallback.second }
                .ifBlank { result }
                .ifBlank { prettyArgs(argsJson) }
            val metrics = when {
                diff.isNotBlank() -> text("tool.metrics.diff", "+{added} −{removed}")
                    .replace("{added}", added.toString())
                    .replace("{removed}", removed.toString())
                fallback.first.isNotBlank() -> fallback.first
                body.isNotBlank() -> text("tool.metrics.lines", "{count} 行")
                    .replace("{count}", lineCount(body).toString())
                else -> ""
            }
            ToolPresentation(
                headline = path.ifBlank { firstArg(args, "title") }.ifBlank { tool },
                metrics = metrics,
                summary = body.lineSequence().take(8).joinToString("\n"),
                expanded = body,
                diff = diff,
                error = isError,
            )
        }

        "apply_patch" -> {
            val patch = details?.optString("diff").orEmpty()
                .ifBlank { firstArg(args, "input", "patch", "diff") }
            val path = extractPatchPath(patch)
                .ifBlank { firstArg(args, "path", "file_path", "Path") }
            val body = patch.ifBlank { result }.ifBlank { prettyArgs(argsJson) }
            val (added, removed) = diffStats(patch)
            ToolPresentation(
                headline = path.ifBlank { tool },
                metrics = if (patch.isNotBlank()) {
                    text("tool.metrics.diff", "+{added} −{removed}")
                        .replace("{added}", added.toString())
                        .replace("{removed}", removed.toString())
                } else {
                    text("tool.metrics.lines", "{count} 行")
                        .replace("{count}", lineCount(body).toString())
                },
                summary = body.lineSequence().take(8).joinToString("\n"),
                expanded = body,
                diff = patch,
                error = isError,
            )
        }

        "read" -> {
            val path = firstArg(args, "path", "file_path", "Path", "FilePath")
            val rangeSuffix = lineRangeSuffix(args)
            val headline = if (path.isNotBlank()) path + rangeSuffix else tool
            val body = result.ifBlank { prettyArgs(argsJson) }
            ToolPresentation(
                headline = headline,
                metrics = text("tool.metrics.lines", "{count} 行")
                    .replace("{count}", lineCount(body).toString()),
                summary = body.lineSequence().take(4).joinToString("\n"),
                expanded = body,
                error = isError,
            )
        }

        "bash" -> {
            val command = firstArg(args, "command", "CommandLine", "cmd")
            val exit = structured?.optInt("exit_code", 0) ?: 0
            val truncated = structured?.optBoolean("truncated", false) == true
            val fullPath = structured?.optString("full_output_path").orEmpty()
            val fullError = structured?.optString("full_output_error").orEmpty()
            ToolPresentation(
                headline = command.lineSequence().firstOrNull().orEmpty()
                    .ifBlank { firstArg(args, "toolSummary", "title") }
                    .ifBlank { tool },
                metrics = text("tool.metrics.exit", "exit {code} · {count} 行")
                    .replace("{code}", exit.toString())
                    .replace("{count}", lineCount(result).toString()) +
                    if (truncated) " · " + text("tool.metrics.truncated", "已截断") else "",
                summary = result.lineSequence()
                    .filter { it.isNotBlank() }
                    .take(4)
                    .joinToString("\n")
                    .ifBlank { if (command.isNotBlank()) "$ $command" else "" },
                expanded = buildString {
                    if (command.isNotBlank()) {
                        append("$ $command")
                        if (result.isNotBlank()) append("\n")
                    }
                    if (result.isNotBlank()) {
                        append(result)
                    } else if (command.isBlank()) {
                        append(prettyArgs(argsJson))
                    }
                    if (fullPath.isNotBlank()) {
                        append("\n").append(
                            text("tool.fullOutputPath", "完整输出：{path}")
                                .replace("{path}", fullPath),
                        )
                    }
                    if (fullError.isNotBlank()) {
                        append("\n").append(
                            text("tool.fullOutputError", "完整输出保存失败：{error}")
                                .replace("{error}", fullError),
                        )
                    }
                },
                error = isError,
            )
        }

        "search" -> {
            val pattern = firstArg(args, "pattern", "Query", "query", "Pattern")
            val path = firstArg(args, "path", "SearchPath", "SearchDirectory", "Path", "file_path")
            val body = result.ifBlank { prettyArgs(argsJson) }
            ToolPresentation(
                headline = listOf(pattern, path)
                    .filter { it.isNotBlank() }
                    .joinToString("  ")
                    .ifBlank { tool },
                metrics = text("tool.metrics.lines", "{count} 行")
                    .replace("{count}", lineCount(body).toString()),
                summary = body.lineSequence().take(6).joinToString("\n"),
                expanded = body,
                error = isError,
            )
        }

        "plan" -> {
            val stepsArr = args?.optJSONArray("steps")
                ?: args?.optJSONArray("todos")
                ?: args?.optJSONArray("entries")
            val lines = mutableListOf<String>()
            var done = 0
            var activeTitle = ""
            if (stepsArr != null) {
                for (i in 0 until stepsArr.length()) {
                    val item = stepsArr.optJSONObject(i) ?: continue
                    val title = firstArg(item, "title", "content", "text", "step")
                    if (title.isBlank()) continue
                    val st = firstArg(item, "status", "state").lowercase()
                    val isDone = st in setOf("done", "completed", "skipped") || item.optBoolean("done", false)
                    val mark = when {
                        st == "failed" || st == "error" -> "✕"
                        isDone -> "☑"
                        st == "in_progress" || st == "running" -> "▸"
                        else -> "☐"
                    }
                    if (isDone) done++ else if (activeTitle.isBlank() && (st == "in_progress" || st == "running")) {
                        activeTitle = title
                    }
                    lines += "$mark $title"
                }
            }
            val total = lines.size
            val body = lines.joinToString("\n").ifBlank { result.ifBlank { prettyArgs(argsJson) } }
            ToolPresentation(
                headline = activeTitle.ifBlank { firstArg(args, "title") }.ifBlank { "执行计划" },
                metrics = if (total > 0) "$done/$total 已完成" else "",
                summary = lines.take(5).joinToString("\n").ifBlank { body.lineSequence().take(4).joinToString("\n") },
                expanded = body,
                error = isError,
            )
        }

        "subagent" -> {
            val role = firstArg(args, "Role", "label", "Description")
            val typ = firstArg(args, "TypeName", "model", "Action", "Recipient")
            val headline = listOf(role, typ).filter { it.isNotBlank() }.joinToString(" · ").ifBlank { tool }
            val prompt = firstArg(args, "Prompt", "task", "Message")
            val firstResultLine = result.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty()
            val metrics = when {
                firstResultLine.startsWith("done ·") ||
                    firstResultLine.startsWith("timeout ·") ||
                    firstResultLine.startsWith("failed ·") -> firstResultLine.take(48)
                result.isNotBlank() -> text("tool.metrics.lines", "{count} 行")
                    .replace("{count}", lineCount(result).toString())
                else -> "子代理"
            }
            val body = buildString {
                if (prompt.isNotBlank()) {
                    append("委派任务：\n").append(prompt)
                    if (result.isNotBlank()) append("\n\n结果：\n")
                }
                if (result.isNotBlank()) {
                    append(result)
                } else if (prompt.isBlank()) {
                    append(prettyArgs(argsJson))
                }
            }
            ToolPresentation(
                headline = headline,
                metrics = metrics,
                summary = result.ifBlank { prompt }.lineSequence().take(4).joinToString("\n"),
                expanded = body,
                error = isError,
            )
        }

        "bg_task" -> {
            val action = firstArg(args, "Action", "action")
            val taskId = firstArg(args, "TaskId", "jobId", "job_id")
            val cron = firstArg(args, "CronExpression")
            val dur = args?.optInt("DurationSeconds", 0) ?: 0
            val prompt = firstArg(args, "Prompt")
            val headline = when {
                prompt.isNotBlank() && cron.isNotBlank() -> "定时 $cron · ${prompt.take(40)}"
                prompt.isNotBlank() && dur > 0 -> "定时 ${dur}s · ${prompt.take(40)}"
                action.isNotBlank() && taskId.isNotBlank() -> "$action · $taskId"
                taskId.isNotBlank() -> taskId
                action.isNotBlank() -> action
                else -> tool
            }
            val body = buildString {
                if (prompt.isNotBlank()) {
                    append("任务内容：\n").append(prompt)
                    if (result.isNotBlank()) append("\n\n结果：\n")
                }
                if (result.isNotBlank()) {
                    append(result)
                } else if (prompt.isBlank()) {
                    append(prettyArgs(argsJson))
                }
            }
            ToolPresentation(
                headline = headline,
                metrics = text("tool.metrics.lines", "{count} 行")
                    .replace("{count}", lineCount(body).toString()),
                summary = result.ifBlank { prompt }.lineSequence().take(4).joinToString("\n"),
                expanded = body,
                error = isError,
            )
        }

        else -> {
            val diff = details?.optString("diff").orEmpty()
                .ifBlank { synthesizeEditDiff(firstArg(args, "path", "file_path", "Path"), args) }
            if (diff.isNotBlank()) {
                val (added, removed) = diffStats(diff)
                ToolPresentation(
                    headline = headlineFor(tool, kind, args).ifBlank { tool },
                    metrics = text("tool.metrics.diff", "+{added} −{removed}")
                        .replace("{added}", added.toString())
                        .replace("{removed}", removed.toString()),
                    summary = diff.lineSequence().take(8).joinToString("\n"),
                    expanded = diff,
                    diff = diff,
                    error = isError,
                )
            } else {
                val body = result.ifBlank { prettyArgs(argsJson) }
                ToolPresentation(
                    headline = headlineFor(tool, kind, args).ifBlank { tool },
                    metrics = text("tool.metrics.lines", "{count} 行")
                        .replace("{count}", lineCount(body).toString()),
                    summary = body.lineSequence().take(4).joinToString("\n"),
                    // History stores args compactly; indent only the card that shows
                    // them (a handful of visible cards, not 1800 per session load).
                    expanded = body,
                    error = isError,
                )
            }
        }
    }
}

private fun canonicalToolKind(name: String): String = when (name.lowercase()) {
    "write", "write_file", "write_to_file", "create_file" -> "write"
    "edit", "edit_file", "replace_file_content", "multi_replace_file_content" -> "edit"
    "apply_patch" -> "apply_patch"
    "read", "read_file", "view_file" -> "read"
    "bash", "execute", "run_command", "shell" -> "bash"
    "grep", "glob", "ls", "find", "grep_search", "find_by_name", "list_dir" -> "search"
    "update_steps", "update_plan", "todo_write", "write_todos", "plan_update" -> "plan"
    "subagent", "invoke_subagent", "manage_subagents", "send_message", "run_workflow" -> "subagent"
    "manage_task", "schedule", "job_output" -> "bg_task"
    else -> name.lowercase()
}

private fun firstArg(args: JSONObject?, vararg keys: String): String {
    if (args == null) return ""
    for (key in keys) {
        if (!args.has(key) || args.isNull(key)) continue
        val v = args.optString(key).orEmpty()
        if (v.isNotBlank()) return v
    }
    return ""
}

private fun lineRangeSuffix(args: JSONObject?): String {
    if (args == null) return ""
    val start = args.optInt("StartLine", args.optInt("offset", 0))
    val end = args.optInt("EndLine", 0)
    return when {
        start > 0 && end >= start -> ":$start-$end"
        start > 0 -> ":$start"
        else -> ""
    }
}

private fun extractPatchPath(patch: String): String {
    if (patch.isBlank()) return ""
    for (line in patch.lineSequence()) {
        val trimmed = line.trim()
        for (prefix in listOf("*** Update File:", "*** Add File:", "*** Delete File:", "+++ b/", "+++ ")) {
            if (trimmed.startsWith(prefix)) {
                val p = trimmed.removePrefix(prefix).trim()
                if (p.isNotBlank() && p != "/dev/null") return p
            }
        }
    }
    return ""
}

/** Synthesizes a compact unified diff from PiG, AGY, or DSH edit arguments. */
private fun synthesizeEditDiff(path: String, args: JSONObject?): String {
    if (args == null) return ""
    val pairs = mutableListOf<Pair<String, String>>()

    // DSH edit: {file_path, old_string, new_string}
    if (args.has("old_string") || args.has("new_string")) {
        val oldText = args.optString("old_string").orEmpty()
        val newText = args.optString("new_string").orEmpty()
        if (oldText.isNotEmpty() || newText.isNotEmpty()) {
            pairs += oldText to newText
        }
    }

    // AGY edit_file single: {Path, Target, Replacement}
    if (pairs.isEmpty() && (args.has("Target") || args.has("Replacement"))) {
        val oldText = args.optString("Target").orEmpty()
        val newText = args.optString("Replacement").orEmpty()
        if (oldText.isNotEmpty() || newText.isNotEmpty()) {
            pairs += oldText to newText
        }
    }

    // AGY edit_file multi: {Path, Edits: [{Target, Replacement}, ...]}
    if (pairs.isEmpty()) {
        val agyEdits = args.optJSONArray("Edits")
        if (agyEdits != null) {
            for (i in 0 until agyEdits.length()) {
                val item = agyEdits.optJSONObject(i) ?: continue
                val oldText = item.optString("Target").orEmpty()
                val newText = item.optString("Replacement").orEmpty()
                if (oldText.isNotEmpty() || newText.isNotEmpty()) {
                    pairs += oldText to newText
                }
            }
        }
    }

    // PiG edit: {path, edits: [{oldText, newText}, ...]}
    if (pairs.isEmpty()) {
        val pigEdits = args.optJSONArray("edits")
        if (pigEdits != null) {
            for (i in 0 until pigEdits.length()) {
                val item = pigEdits.optJSONObject(i) ?: continue
                val oldText = firstArg(item, "oldText", "old_string", "Target")
                val newText = firstArg(item, "newText", "new_string", "Replacement")
                if (oldText.isNotEmpty() || newText.isNotEmpty()) {
                    pairs += oldText to newText
                }
            }
        }
    }

    if (pairs.isEmpty()) return ""
    return buildString {
        if (path.isNotBlank()) {
            append("--- a/").append(path).append('\n')
            append("+++ b/").append(path).append('\n')
        }
        pairs.forEachIndexed { idx, (oldText, newText) ->
            if (idx > 0) append('\n')
            val oldLines = if (oldText.isEmpty()) emptyList() else oldText.trimEnd('\n').split('\n')
            val newLines = if (newText.isEmpty()) emptyList() else newText.trimEnd('\n').split('\n')
            append("@@ -1,${oldLines.size} +1,${newLines.size} @@\n")
            oldLines.forEach { append('-').append(it).append('\n') }
            newLines.forEach { append('+').append(it).append('\n') }
        }
    }.trimEnd('\n')
}

/** Indent JSON for display; keep pathological blobs as they are. */
private fun prettyArgs(raw: String): String {
    if (raw.isBlank() || raw.length > 64 * 1024) return raw
    return runCatching { JSONObject(raw).toString(2) }.getOrDefault(raw)
}

private fun headlineFor(tool: String, kind: String, args: JSONObject?): String = when (kind) {
    "write", "edit", "read" -> firstArg(args, "path", "file_path", "Path", "FilePath", "title")
    "apply_patch" -> extractPatchPath(firstArg(args, "input", "patch")).ifBlank {
        firstArg(args, "path", "file_path", "Path", "title")
    }
    "bash" -> firstArg(args, "command", "CommandLine", "cmd").lineSequence().firstOrNull().orEmpty()
        .ifBlank { firstArg(args, "toolSummary", "title") }
    else -> firstArg(args, "path", "file_path", "Path", "title", "Query", "url")
}

private fun editStats(
    args: JSONObject?,
    text: (String, String) -> String,
): Pair<String, String> {
    val edits = args?.optJSONArray("edits") ?: args?.optJSONArray("Edits") ?: return "" to ""
    var added = 0
    var removed = 0
    val preview = StringBuilder()
    for (index in 0 until edits.length()) {
        val edit = edits.optJSONObject(index) ?: continue
        val oldText = firstArg(edit, "oldText", "old_string", "Target")
        val newText = firstArg(edit, "newText", "new_string", "Replacement")
        removed += lineCount(oldText)
        added += lineCount(newText)
        if (preview.isNotEmpty()) preview.append('\n')
        preview.append("- ").append(oldText.lineSequence().firstOrNull().orEmpty())
        preview.append('\n').append("+ ").append(newText.lineSequence().firstOrNull().orEmpty())
    }
    return text("tool.metrics.diff", "+{added} −{removed}")
        .replace("{added}", added.toString())
        .replace("{removed}", removed.toString()) to preview.toString()
}

private fun diffStats(diff: String): Pair<Int, Int> {
    var added = 0
    var removed = 0
    diff.lineSequence().forEach { line ->
        when {
            line.startsWith("+") && !line.startsWith("+++") -> added++
            line.startsWith("-") && !line.startsWith("---") -> removed++
        }
    }
    return added to removed
}

fun lineCount(text: String): Int {
    if (text.isEmpty()) return 0
    val newlines = text.count { it == '\n' }
    return if (text.endsWith('\n')) newlines else newlines + 1
}

private fun formatBytes(bytes: Int): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "%.1f KB".format(bytes / 1024f)
    else -> "%.1f MB".format(bytes / (1024f * 1024f))
}
