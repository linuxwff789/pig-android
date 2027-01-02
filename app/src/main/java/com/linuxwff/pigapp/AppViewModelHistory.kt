package com.linuxwff.pigapp

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

internal fun AppViewModel.parseSearchHits(event: JSONObject): Pair<List<SearchHit>, Boolean> {
    val data = event.optJSONObject("data")
    val results = data?.optJSONArray("results") ?: JSONArray()
    val hits = ArrayList<SearchHit>(results.length())
    for (index in 0 until results.length()) {
        val item = results.optJSONObject(index) ?: continue
        val path = item.optString("path")
        if (path.isBlank()) continue
        hits.add(
            SearchHit(
                path = path,
                sessionId = item.optString("sessionId"),
                sessionName = item.optString("name"),
                messageId = item.optString("messageId"),
                role = item.optString("role"),
                snippet = item.optString("snippet"),
                at = item.optLong("at"),
                kind = item.optString("kind", "message"),
            ),
        )
    }
    return hits to (data?.optBoolean("hasMore") ?: false)
}

internal fun AppViewModel.applySearchResults(event: JSONObject) {
    val id = event.optString("id")
    if (id.isEmpty()) return
    val (hits, hasMore) = parseSearchHits(event)
    when (id) {
        searchRequestId -> {
            searchLoading = false
            searchHits = if (searchAppend) searchHits + hits else hits
            searchHasMore = hasMore
            searchOffset = searchHits.size
        }
        convRequestId -> {
            convLoading = false
            // Title hits carry no message; in the open conversation they
            // would jump to nowhere.
            val messageHits = hits.filter { it.kind != "title" }
            convHits = if (convAppend) convHits + messageHits else messageHits
            convHasMore = hasMore
            convOffset = convHits.size
            if (!convAppend) {
                convIndex = if (convHits.isEmpty()) -1 else 0
                // Jump to the first hit as the query settles, like a
                // browser find bar: the reader sees where it is before
                // paging through with the arrows.
                convHits.firstOrNull()?.let { openSearchHit(it) }
            }
        }
    }
}

internal fun AppViewModel.doSwitch(path: String) {
    if (path == ui.sessionFile) return
    if (client is RelayClient && !client.connected.value) {
        ui = ui.copy(
            status = if (ui.status == "switching") "" else ui.status,
            toast = str("backend.switchOffline", "未连接 relay，正在重连…"),
        )
        reconnect()
        return
    }
    sessionEpoch++
    val switchEpoch = sessionEpoch
    resetImageRequests()
    lastImageRepairAt = 0L
    markVisited(path)
    desiredSessionPath = path
    restorePending = false
    // An explicit switch wins over a new session still being created; the
    // prompts typed into that session belonged to it, not to this one.
    awaitingNewSession = false
    pendingNewSessionPrompts.clear()
    drafts.remove(pendingDraftKey)
    saveDrafts(force = true)
    toolPartialRaw.clear()
    resetTurnStats()
    userPickedModelForDraft = false
    val targetBackend = ui.sessions.firstOrNull { it.path == path }?.backend
        ?.takeIf { it.isNotBlank() }
        ?: ui.activeBackend
    ui = ui.copy(
        activeBackend = targetBackend,
        defaultModel = defaultModelForBackend(targetBackend),
        status = "switching",
        // Another conversation: the composer loads that session's draft.
        draftEpoch = ui.draftEpoch + 1,
        extensionStatuses = emptyMap(),
        pendingAgentRestart = false,
        // Widgets belong to the agent of the session that wrote them.
        widgets = emptyList(),
        dismissedWidgets = emptyMap(),
        usage = SessionUsage(),
    )
    // The relay parks the current agent and attaches/reads the target
    // session, so switching during a running turn (even across backends) is safe.
    client.send(
        JSONObject()
            .put("id", "switch-${nextId++}")
            .put("type", "switch_session")
            .put("sessionPath", path),
    )
    viewModelScope.launch {
        delay(6_000)
        if (sessionEpoch == switchEpoch && ui.status == "switching") {
            ui = ui.copy(status = "")
        }
    }
}

/** Move text typed into a conversation that had no session file onto the file
 *  it just gained. Called before `ui.sessionFile` changes, so the composer
 *  finds the text under the new key instead of resetting to empty. */
internal fun AppViewModel.adoptPendingDraft(target: String) {
    if (target.isBlank() || target == pendingDraftKey) return
    val pending = drafts[pendingDraftKey] ?: return
    if (drafts[target].isNullOrBlank()) drafts[target] = pending
    drafts.remove(pendingDraftKey)
    saveDrafts(force = true)
}

/** True once a get_state reply describes the session `new_session` created.
 *  Until then the reply may still be the old runtime's, and adopting it moved
 *  the draft (and the queued prompt) onto the conversation the user left. */
internal fun AppViewModel.newSessionSettled(sessionId: String, sessionFile: String): Boolean {
    if (System.currentTimeMillis() - newSessionAt > NEW_SESSION_SETTLE_MS) return true
    if (sessionId.isNotBlank() && newSessionFromId.isNotBlank() && sessionId != newSessionFromId) return true
    if (sessionFile.isNotBlank() && sessionFile != newSessionFromFile) return true
    // Nothing to confuse it with (the relay had no agent yet): a blank file is
    // the new session rather than the previous one.
    return newSessionFromFile.isBlank() && newSessionFromId.isBlank() && sessionFile.isBlank()
}

internal fun AppViewModel.forgetSessionDraft(path: String) {
    if (path.isBlank()) return
    drafts.remove(path)
    saveDrafts(force = true)
}

internal fun AppViewModel.saveDrafts(force: Boolean) {
    if (!force && System.currentTimeMillis() - draftsFlushedAt < 1500) return
    draftsFlushedAt = System.currentTimeMillis()
    if (drafts.isEmpty()) {
        prefs.edit().remove("drafts").apply()
        return
    }
    prefs.edit().putString("drafts", JSONObject(drafts as Map<*, *>).toString()).apply()
}

internal fun AppViewModel.saveWidgetSnapshots() {
    if (widgetSnapshots.isEmpty()) {
        prefs.edit().remove("widgetSnapshots").apply()
        return
    }
    val root = JSONObject()
    widgetSnapshots.forEach { (file, entry) -> root.put(file, entry) }
    prefs.edit().putString("widgetSnapshots", root.toString()).apply()
}

internal fun AppViewModel.loadWidgetSnapshots(): Map<String, JSONObject> {
    val raw = prefs.getString("widgetSnapshots", "").orEmpty()
    if (raw.isBlank()) return emptyMap()
    val root = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyMap()
    val out = LinkedHashMap<String, JSONObject>()
    root.keys().forEach { file ->
        val entry = root.optJSONObject(file)
        if (file.isNotBlank() && entry != null) out[file] = entry
    }
    return out
}

/** Cards to draw for [file] until an extension pushes again. Live frames win
 *  over the snapshot; frames that arrived before the file was known belong to
 *  the conversation that is being adopted. */
internal fun AppViewModel.widgetsForSession(file: String): List<AppWidget> {
    if (widgetsFile == file) return ui.widgets
    val snapshot = snapshotWidgets(file)
    if (ui.widgets.isEmpty()) {
        widgetsFile = file
        return snapshot
    }
    val merged = LinkedHashMap<String, AppWidget>()
    snapshot.forEach { merged[it.key] = it }
    ui.widgets.forEach { merged[it.key] = it }
    widgetsFile = file
    return merged.values.toList()
}

internal fun AppViewModel.snapshotWidgets(file: String): List<AppWidget> {
    val entry = widgetSnapshots[file] ?: return emptyList()
    val at = entry.optLong("at", 0L)
    if (at > 0 && System.currentTimeMillis() - at > WIDGET_SNAPSHOT_TTL_MS) return emptyList()
    val array = entry.optJSONArray("widgets") ?: return emptyList()
    val out = ArrayList<AppWidget>(array.length())
    for (index in 0 until array.length()) {
        val item = array.optJSONObject(index) ?: continue
        val key = item.optString("key", "")
        val lines = item.optJSONArray("lines")
        if (key.isBlank() || lines == null || lines.length() == 0) continue
        out.add(
            AppWidget(
                key = key,
                lines = (0 until lines.length()).map { lines.optString(it) },
                placement = if (item.optString("placement", "aboveEditor") == "belowEditor") {
                    "belowEditor"
                } else {
                    "aboveEditor"
                },
            ),
        )
    }
    return out
}

internal fun AppViewModel.loadDrafts(): Map<String, String> {
    val raw = prefs.getString("drafts", "").orEmpty()
    if (raw.isBlank()) return emptyMap()
    val json = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyMap()
    val out = LinkedHashMap<String, String>()
    json.keys().forEach { key ->
        val text = json.optString(key, "")
        if (key.isNotBlank() && text.isNotBlank()) out[key] = text
    }
    return out
}

/** Send prompts that were typed while the new session was starting. */
internal fun AppViewModel.flushPendingPrompts() {
    if (pendingNewSessionPrompts.isEmpty()) return
    val queued = pendingNewSessionPrompts.toList()
    pendingNewSessionPrompts.clear()
    queued.forEach { client.send(it) }
}

internal fun AppViewModel.handleSessions(event: JSONObject) {
    val visited = prefs.getStringSet("visitedSessions", emptySet()) ?: emptySet()
    val array = event.optJSONArray("sessions")
    val sessions = buildList {
        if (array != null) {
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                add(sessionInfo(item, visited))
            }
        }
    }
    ui = ui.copy(sessions = sessions, sessionsLoading = false)
}

/** One relay `sessions` entry, shared by the drawer and the archive list. */
internal fun AppViewModel.sessionInfo(item: JSONObject, visited: Set<String>): SessionInfo {
    val path = item.optString("path")
    return SessionInfo(
        path = path,
        id = item.optString("id"),
        cwd = item.optString("cwd"),
        name = item.optString("name"),
        preview = item.optString("preview"),
        updated = item.optLong("updated"),
        size = item.optLong("size"),
        backend = item.optString("backend", "pig").ifBlank { "pig" },
        live = item.optBoolean("live", false),
        busy = item.optBoolean("busy", false),
        visited = visited.contains(path),
        unsaved = item.optBoolean("unsaved", false),
    )
}

/**
 * Pure builder for [renderHistory]. Runs off the main thread: a long
 * session is tens of MB of JSON and walking it on the frame thread is what
 * made session switches stutter.
 */
internal fun AppViewModel.buildHistory(
    messages: org.json.JSONArray,
    pending: Map<String, String>,
    live: String?,
    notices: List<ChatMsg>,
    redactedLabel: String,
    historyStart: Int = 0,
): HistoryBuild {
    var out = mutableListOf<ChatMsg>()
    val firstMessageAt = if (messages.length() > 0) {
        parseMessageTime(messages.optJSONObject(0)?.optString("timestamp").orEmpty())
    } else {
        0L
    }
    val toolIds = mutableMapOf<String, String>()
    val toolMsgIds = HashMap<String, String>()
    val consumed = HashMap<String, String>()
    // id -> position in `out`, so a toolResult does not scan the whole
    // transcript. A long session has thousands of them.
    val indexById = HashMap<String, Int>()
    val lastInputRole = if (messages.length() > 0) {
        messages.optJSONObject(messages.length() - 1)?.optString("role")
    } else {
        null
    }
    var counter = 1
    // Per-user-turn summary accumulation for the history path.
    var turnOpen = false
    var turnUserAt = 0L
    var turnStartStamp = ""
    var turnSteps = 0
    var turnTokens = 0L
    var turnGenMs = 0L
    var turnEndAt = 0L
    var turnLastStop = ""
    fun closeTurn(complete: Boolean) {
        if (turnOpen && turnSteps > 0 && complete) {
            val wall = if (turnUserAt > 0 && turnEndAt > turnUserAt) turnEndAt - turnUserAt else 0L
            out.add(
                ChatMsg(
                    id = "sum-$turnStartStamp",
                    role = Role.SUMMARY,
                    at = turnEndAt.takeIf { it > 0 } ?: turnUserAt,
                    summary = TurnSummary(
                        durationMs = wall,
                        steps = turnSteps,
                        outputTokens = turnTokens,
                        generationMs = turnGenMs,
                    ),
                ),
            )
        }
        turnOpen = false
        turnUserAt = 0L
        turnStartStamp = ""
        turnSteps = 0
        turnTokens = 0L
        turnGenMs = 0L
        turnEndAt = 0L
        turnLastStop = ""
    }
    // Screenshots are decoded here (this runs on Dispatchers.Default) and
    // the pixel budget keeps a long session from holding hundreds of
    // bitmaps. The budget is spent newest-first: those are the messages on
    // screen, and loading an older page must not evict them.
    val imageBudget = ImageBudget(HISTORY_IMAGE_PIXEL_BUDGET)
    val decodedImages = HashMap<Int, DecodedImages>()
    for (index in messages.length() - 1 downTo 0) {
        val message = messages.optJSONObject(index) ?: continue
        if (!hasImages(message)) continue
        decodedImages[index] = decodeChatImages(
            message,
            imageBudget,
            message.optString("timestamp").takeIf { it.isNotBlank() },
        )
    }
    for (index in 0 until messages.length()) {
        val message = messages.optJSONObject(index) ?: continue
        // Ids come from the message timestamp, not from a counter: paging
        // prepends items, and stable keys keep tool cards expanded and
        // screenshots cached when a window grows.
        val stamp = message.optString("timestamp").ifBlank { "i${historyStart + index}" }
        val at = parseMessageTime(stamp)
        var slot = 0
        // Global transcript index in the id: two messages can share a
        // millisecond stamp, and paging prepends pages without changing the
        // indices of rows already on screen.
        fun itemId(): String = "h$stamp-${historyStart + index}-${slot++}"
        when (message.optString("role")) {
            "user" -> {
                closeTurn(true)
                if (at > 0) {
                    turnOpen = true
                    turnUserAt = at
                    turnStartStamp = stamp
                }
                val text = contentText(message)
                val decoded = decodedImages[index] ?: DecodedImages(emptyList(), 0)
                if (text.isNotBlank() || decoded.images.isNotEmpty()) {
                    out.add(
                        ChatMsg(
                            itemId(),
                            Role.USER,
                            text = text,
                            images = decoded.images,
                            imageRefs = decoded.refs,
                            imagesOmitted = decoded.omitted,
                            at = at,
                            sourceId = message.optString("id"),
                        ),
                    )
                }
            }
            "assistant" -> {
                if (turnOpen) {
                    turnSteps += 1
                    val usage = message.optJSONObject("usage")
                    val output = usage?.optLong("output", 0L) ?: 0L
                    if (output > 0) turnTokens += output
                    val duration = message.optLong("durationMs", 0L)
                    if (duration > 0) turnGenMs += duration
                    turnLastStop = message.optString("stopReason")
                    if (at > 0) turnEndAt = maxOf(turnEndAt, at + maxOf(duration, 0L))
                }
                val text = contentText(message)
                val thinkingParts = contentThinkingParts(message, redactedLabel)
                val thinking = thinkingParts.joinToString("\n\n")
                if (text.isNotBlank() || thinking.isNotBlank() || hasImages(message)) {
                    val decoded = decodedImages[index] ?: DecodedImages(emptyList(), 0)
                    out.add(
                        ChatMsg(
                            itemId(),
                            Role.ASSISTANT,
                            text = text,
                            thinking = thinking,
                            thinkingParts = thinkingParts,
                            images = decoded.images,
                            imageRefs = decoded.refs,
                            imagesOmitted = decoded.omitted,
                            at = at,
                            sourceId = message.optString("id"),
                        ),
                    )
                }
                // Pig stores failed turns as an assistant message with
                // errorMessage; without this they vanish on reload.
                val failure = failureText(message)
                if (failure.isNotBlank()) {
                    out.add(ChatMsg(itemId(), Role.NOTICE, text = failure, isError = true, at = at, sourceId = message.optString("id")))
                }
                val blocks = message.optJSONArray("content") ?: continue
                for (blockIndex in 0 until blocks.length()) {
                    val block = blocks.optJSONObject(blockIndex) ?: continue
                    if (block.optString("type") != "toolCall") continue
                    if (block.optString("name") in HIDDEN_TOOL_NAMES) continue
                    val callId = block.optString("id")
                    val id = itemId()
                    if (callId.isNotBlank()) {
                        toolIds[callId] = id
                        // Let live tool_execution_update/end events find the
                        // card after a reconnect.
                        toolMsgIds[callId] = id
                    }
                    val partial = if (callId.isBlank()) null else pending[callId]
                    if (partial != null) consumed[callId] = partial
                    indexById[id] = out.size
                    out.add(
                        ChatMsg(
                            id = id,
                            role = Role.TOOL,
                            toolName = block.optString("name", "tool"),
                            // Compact here: pretty-printing ~1800 argument
                            // objects per history load is wasted work; the
                            // tool card indents the ones it actually shows.
                            toolArgs = block.optJSONObject("arguments")?.toString() ?: "",
                            toolResult = partial ?: "",
                            running = partial != null,
                            at = at,
                            sourceId = message.optString("id"),
                        ),
                    )
                }
            }
            "bashExecution" -> {
                // `!` shell history from a Termux TUI session (and RPC
                // `bash` output persisted as a message). PiG 0.9.5 adds
                // fullOutputPath / fullOutputError when the output was
                // shortened and saved or could not be saved.
                val command = message.optString("command")
                val output = message.optString("output")
                val exit = message.optInt("exitCode", 0)
                val cancelled = message.optBoolean("cancelled", false)
                val truncated = message.optBoolean("truncated", false)
                val fullPath = message.optString("fullOutputPath")
                val fullError = message.optString("fullOutputError")
                if (command.isNotBlank() || output.isNotBlank()) {
                    val structured = JSONObject().put("exit_code", exit)
                    if (truncated) structured.put("truncated", true)
                    if (fullPath.isNotBlank()) structured.put("full_output_path", fullPath)
                    if (fullError.isNotBlank()) structured.put("full_output_error", fullError)
                    val meta = JSONObject().put("structured", structured)
                    val args = JSONObject().put("command", command).toString()
                    out.add(
                        ChatMsg(
                            id = itemId(),
                            role = Role.TOOL,
                            toolName = "bash",
                            toolArgs = args,
                            toolResult = if (output.isNotBlank()) output else if (cancelled) "[cancelled]" else "",
                            toolDetails = meta.toString(),
                            isError = exit != 0 && !cancelled,
                            at = at,
                            sourceId = message.optString("id"),
                        ),
                    )
                }
            }
            "toolResult" -> {
                if (turnOpen) {
                    val duration = message.optLong("durationMs", 0L)
                    if (at > 0) turnEndAt = maxOf(turnEndAt, at + maxOf(duration, 0L))
                }
                val text = contentText(message)
                val decoded = decodedImages[index] ?: DecodedImages(emptyList(), 0)
                val id = toolIds[message.optString("toolCallId")]
                val position = id?.let { indexById[it] } ?: -1
                val meta = JSONObject()
                message.optJSONObject("details")?.let { meta.put("details", it) }
                message.optJSONObject("structuredContent")?.let { meta.put("structured", it) }
                // pig records how long the call took next to the result.
                val durationMs = message.optLong("durationMs", 0L)
                if (position >= 0) {
                    out[position] = attachToolResult(
                        call = out[position],
                        text = text,
                        durationMs = durationMs,
                        isError = message.optBoolean("isError", false),
                        // The result is its own session row; a search hit on
                        // the output carries this id, not the call's.
                        resultSourceId = message.optString("id"),
                    ).copy(
                        toolDetails = meta.toString(),
                        images = decoded.images,
                        imageRefs = decoded.refs,
                        imagesOmitted = decoded.omitted,
                    )
                } else {
                    if (message.optString("toolName") in HIDDEN_TOOL_NAMES) continue
                    out.add(
                        ChatMsg(
                            id = itemId(),
                            role = Role.TOOL,
                            toolName = message.optString("toolName", "tool"),
                            toolResult = text,
                            toolDurationMs = durationMs,
                            isError = message.optBoolean("isError", false),
                            images = decoded.images,
                            imageRefs = decoded.refs,
                            imagesOmitted = decoded.omitted,
                            at = at,
                            sourceId = message.optString("id"),
                        ),
                    )
                }
            }
        }
    }
    // If the relay replayed an in-flight assistant message, put it back
    // after the history rebuild. Only the last input message can be the
    // partial assistant, so never overwrite an older completed bubble.
    var assistantId: String? = null
    var liveText: String? = null
    if (!live.isNullOrEmpty() && lastInputRole == "assistant") {
        val last = out.lastOrNull()
        if (last?.role == Role.ASSISTANT) {
            if (last.text.length > live.length) liveText = last.text
            out[out.lastIndex] = last.copy(text = if (last.text.length < live.length) live else last.text)
            assistantId = out.last().id
        } else {
            val id = "h${counter++}"
            out.add(
                ChatMsg(
                    id = id,
                    role = Role.ASSISTANT,
                    text = live,
                    at = System.currentTimeMillis(),
                ),
            )
            assistantId = id
        }
    }
    val lastRaw = if (messages.length() > 0) messages.optJSONObject(messages.length() - 1) else null
    val tailComplete = live == null &&
        lastRaw?.optString("role") == "assistant" &&
        lastRaw.optString("stopReason") != "toolUse"
    closeTurn(tailComplete)
    // App-recorded failures (relay/transport) are not in pig's file, so
    // replay them from the per-session log *at their timestamp*: appending
    // them all put every old error under the newest turn.
    out = mergeNotices(
        out,
        noticesForWindow(notices, historyStart, firstMessageAt),
    ).toMutableList()
    return HistoryBuild(out, toolMsgIds, consumed, assistantId, liveText)
}

internal fun AppViewModel.applyHistory(
    build: HistoryBuild,
    path: String = ui.sessionFile,
    window: Int = historyWindow,
    hasOlder: Boolean = ui.historyHasOlder,
) {
    toolMsgIds.clear()
    toolMsgIds.putAll(build.toolMsgIds)
    build.consumed.forEach { (callId, text) ->
        // A newer partial may have arrived while the history was built.
        if (pendingToolPartials[callId] == text) pendingToolPartials.remove(callId)
    }
    build.liveText?.let {
        liveBuffer.setLength(0)
        liveBuffer.append(it)
    }
    currentAssistant = build.assistantId
        // A rebuild during a live turn can come back without an unfinished
        // assistant message; keeping the id the stream is still writing to
        // stops the final message_end from losing its bubble.
        ?: currentAssistant?.takeIf { live -> build.items.any { it.id == live } }
    var items = build.items
    // The build used the text that existed when the request went out. Tokens
    // that arrived meanwhile are newer than that snapshot, so put them back
    // instead of letting the bubble drop back for a frame.
    if (liveActive) {
        val text = liveBuffer.toString()
        val thinking = liveThinkingValue()
        if (text.isNotEmpty() || thinking.isNotEmpty()) {
            val liveId = currentAssistant
            if (liveId != null && items.any { it.id == liveId }) {
                items = items.map {
                    if (it.id == liveId) it.copy(text = text, thinking = thinking) else it
                }
            } else {
                val freshId = liveId ?: "a${nextId++}"
                currentAssistant = freshId
                items = items + ChatMsg(
                    id = freshId,
                    role = Role.ASSISTANT,
                    text = text,
                    thinking = thinking,
                )
            }
        }
    }
    // Re-attach any still-running tools replayed by the relay that have not
    // yet been persisted into the session JSONL (common on ACP backends).
    if (pendingRunningTools.isNotEmpty()) {
        val extraTools = mutableListOf<ChatMsg>()
        pendingRunningTools.forEach { (callId, toolMsg) ->
            if (!toolMsgIds.containsKey(callId)) {
                toolMsgIds[callId] = toolMsg.id
                extraTools += toolMsg
            }
        }
        if (extraTools.isNotEmpty()) {
            items = items + extraTools
        }
    }
    messages = items
    pendingImageRefs.clear()
    rememberHistory(path, window, hasOlder)
    bindResumedAssistant()
}

internal fun AppViewModel.rememberHistory(path: String, window: Int, hasOlder: Boolean) {
    if (path.isBlank() || messages.isEmpty()) return
    synchronized(historyCache) {
        historyCache[path] = CachedHistory(messages, window, hasOlder)
        while (historyCache.size > HISTORY_CACHE_SESSIONS) {
            val oldest = historyCache.keys.firstOrNull() ?: break
            historyCache.remove(oldest)
        }
    }
}

/**
 * Puts a previously built transcript on screen while the fresh one is still
 * in flight, and restores the page size it was built with so the refresh
 * does not shrink what the reader already had.
 */
internal fun AppViewModel.showCachedHistory(path: String): Boolean {
    if (path.isBlank() || messages.isNotEmpty()) return false
    val cached = synchronized(historyCache) { historyCache[path] } ?: return false
    historyWindow = cached.window
    messages = cached.items
    ui = ui.copy(historyHasOlder = cached.hasOlder)
    return true
}
