package com.linuxwff.pigapp

import android.app.Application
import android.graphics.BitmapFactory
import android.net.Uri
import android.content.ContentValues
import android.graphics.Bitmap
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File

internal fun AppViewModel.writeImage(image: ImageBitmap, mimeType: String): String {
    val bitmap = image.asAndroidBitmap()
    val jpeg = mimeType.contains("jpeg", true) || mimeType.contains("jpg", true)
    val format = if (jpeg) Bitmap.CompressFormat.JPEG else Bitmap.CompressFormat.PNG
    val name = "pig-" + System.currentTimeMillis() + if (jpeg) ".jpg" else ".png"
    val app = getApplication<Application>()
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, if (jpeg) "image/jpeg" else "image/png")
            put(
                MediaStore.Images.Media.RELATIVE_PATH,
                Environment.DIRECTORY_PICTURES + "/Pig",
            )
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val resolver = app.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: error("MediaStore insert failed")
        try {
            resolver.openOutputStream(uri)?.use { out ->
                bitmap.compress(format, 95, out)
            } ?: error("MediaStore open failed")
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
        return "Pictures/Pig/$name"
    }
    val dir = File(app.getExternalFilesDir(Environment.DIRECTORY_PICTURES), "Pig")
    dir.mkdirs()
    val file = File(dir, name)
    file.outputStream().use { out -> bitmap.compress(format, 95, out) }
    return file.absolutePath
}

/** Downscale + recompress a picked image so the prompt and session stay small. */
internal fun AppViewModel.encodeAttachment(uri: Uri): PendingImage? {
    val bytes = try {
        getApplication<Application>().contentResolver.openInputStream(uri)?.use { input ->
            readBoundedAttachment(input, MAX_ATTACHMENT_BYTES)
        }
    } catch (e: Exception) {
        Log.w("PigImages", "read ${uri.authority}: ${e.message}")
        null
    } ?: return null
    if (bytes.isEmpty()) return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= UPLOAD_IMAGE_MAX_DIM) {
        sample *= 2
    }
    val decoded = BitmapFactory.decodeByteArray(
        bytes,
        0,
        bytes.size,
        BitmapFactory.Options().apply { inSampleSize = sample },
    ) ?: return null
    val longest = maxOf(decoded.width, decoded.height)
    val scaled = if (longest > UPLOAD_IMAGE_MAX_DIM) {
        val scale = UPLOAD_IMAGE_MAX_DIM.toFloat() / longest
        Bitmap.createScaledBitmap(
            decoded,
            (decoded.width * scale).toInt().coerceAtLeast(1),
            (decoded.height * scale).toInt().coerceAtLeast(1),
            true,
        )
    } else {
        decoded
    }
    val alpha = scaled.hasAlpha()
    var quality = 86
    var encoded = compressImage(scaled, alpha, quality)
    while (!alpha && encoded.size > UPLOAD_IMAGE_MAX_BYTES && quality > 50) {
        quality -= 12
        encoded = compressImage(scaled, alpha, quality)
    }
    val mime = if (alpha) "image/png" else "image/jpeg"
    return PendingImage(
        id = "img${nextId++}",
        mimeType = mime,
        base64 = Base64.encodeToString(encoded, Base64.NO_WRAP),
        bitmap = scaled.asImageBitmap(),
    )
}

internal fun AppViewModel.compressImage(bitmap: Bitmap, png: Boolean, quality: Int): ByteArray {
    val out = ByteArrayOutputStream()
    bitmap.compress(if (png) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, quality, out)
    return out.toByteArray()
}

internal fun AppViewModel.applyTailVerify(data: JSONObject) {
    peekInFlight = false
    val entries = data.optJSONArray("messages") ?: return
    var latest: JSONObject? = null
    for (index in entries.length() - 1 downTo 0) {
        val entry = entries.optJSONObject(index) ?: continue
        if (entry.optString("role") == "assistant") {
            latest = entry
            break
        }
    }
    val tail = latest?.let { contentText(it) }.orEmpty()
    if (tail.isBlank()) return
    val target = messages.lastOrNull { it.role == Role.ASSISTANT } ?: return
    // Only ever lengthens: a shorter or different tail means the screen is
    // showing a newer turn than the one pig just described.
    if (tail.length <= target.text.length) return
    if (!tail.startsWith(target.text)) {
        AppLog.event("stream", "verify skipped: tail is a different message")
        return
    }
    val added = tail.length - target.text.length
    AppLog.event("stream", "manual repair +$added chars")
    val thinkingParts = latest?.let { contentThinkingParts(it, str("chat.thinkingRedacted", "（提供方已隐藏思考内容）")) }.orEmpty()
    val thinking = thinkingParts.joinToString("\n\n")
    update(target.id) {
        it.copy(
            text = tail,
            thinking = thinking.ifBlank { it.thinking },
            thinkingParts = thinkingParts.ifEmpty { it.thinkingParts },
        )
    }
    ui = ui.copy(toast = str("toast.repaired", "已补全 {n} 字").replace("{n}", added.toString()))
}

/**
 * A failed get_messages used to leave the transcript empty until something
 * else happened to issue a new request (a turn ending, a reconnect). Retry
 * a few times with backoff, but never for a request a newer one replaced.
 */
internal fun AppViewModel.scheduleHistoryRetry(failedId: String) {
    if (failedId.isBlank() || failedId != lastMessagesRequestId) return
    if (historyRetries >= HISTORY_RETRIES) return
    historyRetries++
    historyRetryJob?.cancel()
    historyRetryJob = viewModelScope.launch {
        delay(500L * historyRetries)
        if (!client.connected.value) return@launch
        if (failedId != lastMessagesRequestId) return@launch
        requestMessages(lastMessagesLimit, lastMessagesBefore)
    }
}

/**
 * A ref the relay could not serve usually means the cache was evicted and
 * the relay failed to rehydrate it. Re-read the history once so
 * rewriteHistoryImages re-extracts the inline base64 and rows get fresh
 * refs; throttled so a genuinely broken image cannot loop.
 */
internal fun AppViewModel.scheduleImageRepair() {
    if (!client.connected.value || ui.historyLoading || awaitingNewSession) return
    val now = System.currentTimeMillis()
    if (now - lastImageRepairAt < IMAGE_REPAIR_COOLDOWN_MS) return
    lastImageRepairAt = now
    imageRepairJob?.cancel()
    imageRepairJob = viewModelScope.launch {
        delay(250)
        if (!client.connected.value || ui.historyLoading || awaitingNewSession) return@launch
        AppLog.event("images", "repairing missing refs via get_messages")
        requestMessages(historyWindow)
    }
}

internal fun AppViewModel.handleImageData(event: JSONObject) {
    val images = event.optJSONArray("images")
    val failed = event.optJSONArray("missing")
    // A ref the relay cannot serve is dropped from the pending set and
    // marked on the message: without that the row would keep re-asking
    // and spin on "loading" forever (a 6–8 MB picture used to land here).
    val dead = ArrayList<String>()
    for (index in 0 until (failed?.length() ?: 0)) {
        val ref = failed?.optString(index)
        if (!ref.isNullOrBlank()) dead.add(ref)
    }
    if (dead.isNotEmpty()) {
        val touched = HashSet<String>()
        dead.forEach { ref -> pendingImageRefs.remove(ref)?.messageIds?.let(touched::addAll) }
        touched.forEach { id ->
            update(id) { it.copy(failedRefs = it.failedRefs + dead) }
        }
        AppLog.event("images", "relay reported ${dead.size} unavailable ref(s)")
        scheduleImageRepair()
    }
    if (images == null || images.length() == 0) return
    val entries = ArrayList<Pair<String, String>>(images.length())
    for (index in 0 until images.length()) {
        val entry = images.optJSONObject(index) ?: continue
        val ref = entry.optString("ref")
        val data = entry.optString("data")
        if (ref.isBlank() || data.isBlank()) continue
        entries.add(ref to data)
    }
    if (entries.isEmpty()) return
    viewModelScope.launch {
        imageDataMu.withLock {
            // One budget per answer: pictures that do not fit are decoded
            // at a lower resolution rather than at full size, because
            // eight 4 MP screenshots at once would be ~128 MB of bitmaps.
            val budget = ImageBudget(IMAGE_REF_PIXEL_BUDGET)
            val decoded = withContext(Dispatchers.Default) {
                entries.mapNotNull { (ref, data) ->
                    val mime = pendingImageRefs[ref]?.mimeType ?: "image/png"
                    decodeChatImage(data, mime, budget, fitBudget = true)?.let { ref to it }
                }
            }
            decoded.forEach { (ref, image) -> transcriptImages.put(ref, image) }
            val decodedRefs = decoded.mapTo(HashSet()) { (ref, _) -> ref }
            val touched = HashSet<String>()
            decoded.forEach { (ref, _) ->
                pendingImageRefs.remove(ref)?.messageIds?.let(touched::addAll)
            }
            touched.forEach { id ->
                update(id) { message ->
                    val refImages = message.imageRefs.mapNotNull { ref ->
                        transcriptImages.get(ref.ref)
                    }
                    // A message whose image blocks were only partly
                    // rewritten keeps the rest inline; rebuilding from
                    // imageRefs alone used to drop those.
                    val inline = message.images.filter { image ->
                        refImages.none { it.bitmap === image.bitmap }
                    }
                    message.copy(
                        images = inline + refImages,
                        failedRefs = if (message.failedRefs.isEmpty()) {
                            message.failedRefs
                        } else {
                            message.failedRefs - decodedRefs
                        },
                    )
                }
            }
        }
    }
}

internal fun AppViewModel.handleMessageStart(message: JSONObject?) {
    if (message == null || message.optString("role") != "assistant") return
    val text = contentText(message)
    val thinkingParts = contentThinkingParts(message, str("chat.thinkingRedacted", "（提供方已隐藏思考内容）"))
    val thinking = thinkingParts.joinToString("\n\n")
    liveBuffer.setLength(0)
    liveBuffer.append(text)
    liveThinking.setLength(0)
    liveThinking.append(thinking)
    liveThinkingText = thinking
    liveThinkingDirty = false
    liveActive = true
    val id = currentAssistant ?: "a${nextId++}".also {
        currentAssistant = it
        append(
            ChatMsg(
                id = it,
                role = Role.ASSISTANT,
                text = text,
                thinking = thinking,
                thinkingParts = thinkingParts,
            ),
        )
    }
    update(id) { it.copy(text = text, thinking = thinking) }
    ui = ui.copy(streamingId = id)
}

internal fun AppViewModel.handleMessageUpdate(event: JSONObject?) {
    if (event == null) return
    val update = event.optJSONObject("assistantMessageEvent") ?: return
    when (update.optString("type")) {
        "thinking_delta" -> {
            val delta = update.optString("delta", "")
            if (delta.isEmpty()) return
            liveThinking.append(delta)
            liveThinkingDirty = true
            if (ui.busy && ui.status != "thinking") {
                ui = ui.copy(status = "thinking")
            }
            if (currentAssistant == null) {
                currentAssistant = "a${nextId++}".also {
                    append(ChatMsg(id = it, role = Role.ASSISTANT))
                    ui = ui.copy(streamingId = it)
                }
            }
            liveActive = true
            scheduleLiveFlush()
            return
        }
        "thinking_end" -> {
            // The end event carries the complete block; trust it over the
            // accumulated deltas (providers can rewrite earlier text).
            val content = update.optString("content", "")
            if (content.isNotEmpty()) {
                liveThinking.setLength(0)
                liveThinking.append(content)
                liveThinkingDirty = true
                liveActive = true
                scheduleLiveFlush()
            }
            return
        }
        "text_delta" -> Unit
        else -> return
    }
    val delta = update.optString("delta", "")
    if (delta.isEmpty()) return
    // liveText holds the text including the prefix replayed by relay_resume,
    // so replacing the bubble is safe after a mid-stream reconnect.
    liveBuffer.append(delta)
    liveActive = true
    if (ui.busy && ui.status != "writing") {
        ui = ui.copy(status = "writing")
    }
    if (currentAssistant == null) {
        currentAssistant = "a${nextId++}".also {
            append(ChatMsg(id = it, role = Role.ASSISTANT))
            ui = ui.copy(streamingId = it)
        }
    }
    scheduleLiveFlush()
}

/**
 * Deltas arrive at token speed; recomposing (and re-parsing Markdown) for
 * each one is what made scrolling drop frames. Coalesce to ~20 fps.
 */
internal fun AppViewModel.scheduleLiveFlush() {
    // Compose is not drawing while the app is in the background; rebuilding
    // the message list every 50ms only allocates. liveText keeps growing and
    // onForeground flushes it once.
    if (!foreground) return
    if (liveFlushScheduled) return
    liveFlushScheduled = true
    viewModelScope.launch {
        delay(50)
        liveFlushScheduled = false
        if (!liveActive) return@launch
        val text = liveBuffer.toString()
        val thinking = liveThinkingValue()
        val id = currentAssistant ?: return@launch
        update(id) { it.copy(text = text, thinking = thinking) }
    }
}

/** Materialise the reasoning buffer only when it actually changed. */
internal fun AppViewModel.liveThinkingValue(): String {
    if (liveThinkingDirty) {
        liveThinkingText = liveThinking.toString()
        liveThinkingDirty = false
    }
    return liveThinkingText
}

/** Relay replayed the assistant text/thinking/phase that was in flight before reconnect. */
internal fun AppViewModel.handleResumeEvent(event: JSONObject) {
    val text = event.optString("text", "")
    val thinking = event.optString("thinking", "")
    val rawStatus = event.optString("status", "")
    val startedAt = event.optLong("startedAt", 0L)
    val isBusy = event.optBoolean("busy", text.isNotEmpty() || thinking.isNotEmpty())
    if (text.isNotEmpty() || thinking.isNotEmpty()) {
        liveBuffer.setLength(0)
        liveBuffer.append(text)
        liveThinking.setLength(0)
        liveThinking.append(thinking)
        liveThinkingDirty = true
        liveActive = true
        val id = currentAssistant ?: "a${nextId++}".also {
            currentAssistant = it
            append(ChatMsg(id = it, role = Role.ASSISTANT))
        }
        update(id) { it.copy(text = text, thinking = thinking) }
        ui = ui.copy(streamingId = id)
    }
    val nextStatus = when {
        rawStatus.startsWith("tool:") -> toolActivityStatus(rawStatus.removePrefix("tool:"), null)
        rawStatus.isNotBlank() -> rawStatus
        ui.status.isNotBlank() -> ui.status
        isBusy -> "thinking"
        else -> ""
    }
    ui = ui.copy(
        busy = isBusy || ui.busy,
        status = nextStatus,
        turnStartedAt = if (startedAt > 0L) startedAt else ui.turnStartedAt,
    )
}

/** Relay replayed a tool that is still running (arrives before get_messages). */
internal fun AppViewModel.handleRelayTool(event: JSONObject) {
    val callId = event.optString("toolCallId")
    if (callId.isEmpty()) return
    val name = event.optString("toolName").ifBlank { "tool" }
    if (name in HIDDEN_TOOL_NAMES) {
        hiddenToolCalls.add(callId)
        return
    }
    val argsJson = event.optJSONObject("args")?.toString().orEmpty()
    val partial = event.optJSONObject("partialResult")?.let { contentText(it) } ?: ""
    val id = toolMsgIds[callId]
    if (id == null) {
        if (partial.isNotEmpty()) pendingToolPartials[callId] = partial
        val msgId = "t${nextId++}"
        val msg = ChatMsg(
            id = msgId,
            role = Role.TOOL,
            toolName = name,
            toolArgs = argsJson,
            toolResult = partial,
            running = true,
        )
        toolMsgIds[callId] = msgId
        pendingRunningTools[callId] = msg
        append(msg)
        val argsObj = event.optJSONObject("args")
        ui = ui.copy(
            busy = true,
            status = toolActivityStatus(name, argsObj),
        )
        return
    }
    update(id) {
        val updated = it.copy(
            running = true,
            toolArgs = argsJson.ifBlank { it.toolArgs },
            toolResult = partial.ifBlank { it.toolResult },
            toolName = name.ifBlank { it.toolName ?: "tool" },
        )
        pendingRunningTools[callId] = updated
        updated
    }
}

/** Reattach a reconnecting client to the assistant message that is still streaming. */
internal fun AppViewModel.bindResumedAssistant() {
    if (!ui.busy || currentAssistant != null) return
    val last = messages.lastOrNull() ?: return
    if (last.role == Role.ASSISTANT) {
        currentAssistant = last.id
        ui = ui.copy(streamingId = last.id)
    }
}

internal fun AppViewModel.handleMessageEnd(message: JSONObject?) {
    if (message == null || message.optString("role") != "assistant") return
    accumulateTurnMessage(message)
    // A failed turn is stored as an assistant message with errorMessage and
    // reported right here. History reload already turns it into a notice
    // (see buildHistory), but nothing did it live: the failure showed up
    // only after the next reconnect, when the transcript was read again.
    val failure = failureText(message)
    if (failure.isNotBlank()) {
        val tail = messages.lastOrNull()
        if (tail?.role != Role.NOTICE || tail.text != failure) appendNotice(failure)
        ui = ui.copy(busy = false, status = "", streamingId = null)
    }
    val id = currentAssistant
        ?: ui.streamingId
        ?: messages.lastOrNull {
            it.role == Role.ASSISTANT && it.text.isBlank() && it.thinking.isBlank()
        }?.id
    if (id == null) {
        // The bubble this frame belongs to is gone: a history rebuild that ran
        // while the turn streamed replaced it. Dropping the frame left the last
        // streamed snapshot on screen forever (raw, unfinished Markdown), so
        // adopt the text into a fresh message instead; the next history read
        // reconciles the ids.
        val orphanText = contentText(message)
        if (orphanText.isBlank()) {
            AppLog.event("stream", "message_end had no bubble (no text)")
            clearLive()
            return
        }
        AppLog.event("stream", "message_end had no bubble; adopted ${orphanText.length} chars")
        // A replayed message_end can arrive after a resync put the same text
        // on screen; adopting it again would show the answer twice.
        if (messages.lastOrNull { it.role == Role.ASSISTANT }?.text == orphanText) {
            currentAssistant = null
            clearLive()
            ui = ui.copy(streamingId = null)
            return
        }
        val adopted = "a${nextId++}"
        val orphanThinkingParts = contentThinkingParts(message, str("chat.thinkingRedacted", "（提供方已隐藏思考内容）"))
        append(
            ChatMsg(
                id = adopted,
                role = Role.ASSISTANT,
                text = orphanText,
                thinking = orphanThinkingParts.joinToString("\n\n"),
                thinkingParts = orphanThinkingParts,
            ),
        )
        attachImages(adopted, message)
        currentAssistant = null
        clearLive()
        ui = ui.copy(streamingId = null)
        return
    }
    val text = contentText(message)
    val thinkingParts = contentThinkingParts(message, str("chat.thinkingRedacted", "（提供方已隐藏思考内容）"))
    val thinking = thinkingParts.joinToString("\n\n")
    update(id) {
        it.copy(
            text = text.ifBlank { it.text },
            thinking = thinking.ifBlank { it.thinking },
            thinkingParts = thinkingParts.ifEmpty { it.thinkingParts },
        )
    }
    attachImages(id, message)
    // Some upstreams (DeepSeek "thinking" models behind proxies) answer with
    // reasoning even at level off. Remember that, so the picker can say so
    // instead of leaving the header looking wrong.
    val level = message.optString("thinkingLevel")
    if (level == "off") {
        val reasoning = message.optJSONObject("usage")?.optInt("reasoning", 0) ?: 0
        ui = ui.copy(upstreamIgnoresOff = reasoning > 0)
    } else if (level.isNotBlank()) {
        ui = ui.copy(upstreamIgnoresOff = false)
    }
    // Tool-call-only assistant messages have no text; the tool card is the
    // visible representation, so drop the empty bubble. An image-only
    // assistant message still has something to show.
    val finished = messages.firstOrNull { it.id == id }
    if (finished != null && finished.text.isBlank() && finished.thinking.isBlank() &&
        finished.images.isEmpty() && !hasImages(message)
    ) {
        remove(id)
    }
    currentAssistant = null
    clearLive()
    ui = ui.copy(streamingId = null)
}

/**
 * What a failed turn should show. pig's `errorMessage` is short and vague
 * ("Connection error."); the useful cause is in `diagnostics`, which history
 * reload never used. Both paths go through here so the live notice and the
 * replayed one are the same text and do not stack up after a reconnect.
 */
internal fun AppViewModel.failureText(message: JSONObject): String {
    val base = message.optString("errorMessage").trim()
    if (base.isBlank()) return ""
    var cause = ""
    val diagnostics = message.optJSONArray("diagnostics") ?: JSONArray()
    for (index in 0 until diagnostics.length()) {
        if (cause.isNotBlank()) break
        val entry = diagnostics.optJSONObject(index) ?: continue
        val error = entry.optJSONObject("error")
        val text = error?.optString("message").orEmpty()
            .ifBlank { entry.optString("message") }
            .trim()
        if (text.isBlank()) continue
        val code = error?.optString("code").orEmpty().trim()
        cause = if (code.isBlank() || text.contains(code)) text else "$text ($code)"
    }
    return when {
        cause.isBlank() || cause == base -> base
        else -> "$base — $cause"
    }
}

internal fun AppViewModel.handleToolStart(event: JSONObject) {
    val callId = event.optString("toolCallId")
    if (callId.isEmpty()) return
    val name = event.optString("toolName", "tool")
    if (name in HIDDEN_TOOL_NAMES) {
        // plan_done only moves the plan widget; a transcript card for every
        // step would bury the actual work.
        hiddenToolCalls.add(callId)
        return
    }
    val argsObj = event.optJSONObject("args")
    val id = "t${nextId++}"
    toolMsgIds[callId] = id
    if (ui.busy) {
        ui = ui.copy(status = toolActivityStatus(name, argsObj))
    }
    append(
        ChatMsg(
            id = id,
            role = Role.TOOL,
            toolName = name,
            toolArgs = argsObj?.toString(2) ?: "",
            running = true,
            // Live cards need a start time too: the card shows elapsed time
            // while the tool runs and the clock label once it ends.
            at = System.currentTimeMillis(),
        ),
    )
}

internal fun toolActivityStatus(toolName: String, args: JSONObject?): String {
    val low = toolName.lowercase()
    fun basePath(): String {
        val raw = listOf("path", "file_path", "Path", "FilePath", "TargetFile")
            .firstNotNullOfOrNull { k -> args?.optString(k)?.takeIf { it.isNotBlank() } }
            .orEmpty()
        return raw.substringAfterLast('/').substringAfterLast('\\').take(26)
    }
    val label = when (low) {
        "read", "read_file", "view_file" -> basePath().let { if (it.isNotBlank()) "读取 $it" else "读取文件" }
        "edit", "edit_file", "replace_file_content", "multi_replace_file_content", "apply_patch" ->
            basePath().let { if (it.isNotBlank()) "编辑 $it" else "编辑文件" }
        "write", "write_file", "write_to_file", "create_file" ->
            basePath().let { if (it.isNotBlank()) "写入 $it" else "写入文件" }
        "bash", "execute", "run_command", "shell" -> {
            val summary = args?.optString("toolSummary").orEmpty().trim().take(24)
            if (summary.isNotBlank()) summary else "运行命令"
        }
        "update_steps", "update_plan", "todo_write", "write_todos", "plan_update" -> "更新计划进度"
        "grep", "glob", "ls", "find", "grep_search", "find_by_name", "list_dir" -> "搜索文件"
        "search_web", "web_search", "web_fetch" -> "检索网页"
        else -> "调用 $toolName"
    }
    return "tool:$label"
}

/**
 * Bash and long-running tools stream their output. Applying every frame
 * meant parsing the whole partial result and copying the message list at
 * event rate; keep the newest raw payload and render at ~20 fps instead.
 */
internal fun AppViewModel.handleToolUpdate(event: JSONObject) {
    val callId = event.optString("toolCallId")
    if (callId.isEmpty() || callId in hiddenToolCalls) return
    val partial = event.optJSONObject("partialResult") ?: return
    toolPartialRaw[callId] = partial
    scheduleToolFlush()
}

internal fun AppViewModel.scheduleToolFlush() {
    if (!foreground) return
    if (toolFlushScheduled) return
    toolFlushScheduled = true
    viewModelScope.launch {
        delay(50)
        toolFlushScheduled = false
        flushToolPartials()
    }
}

internal fun AppViewModel.flushToolPartials() {
    if (toolPartialRaw.isEmpty()) return
    val raw = toolPartialRaw.toMap()
    toolPartialRaw.clear()
    val byMessage = HashMap<String, String>(raw.size)
    raw.forEach { (callId, partial) ->
        val text = contentText(partial)
        if (text.isEmpty()) return@forEach
        pendingToolPartials[callId] = text
        toolMsgIds[callId]?.let { byMessage[it] = text }
    }
    if (byMessage.isEmpty()) return
    messages = messages.map { message ->
        byMessage[message.id]?.let { message.copy(toolResult = it) } ?: message
    }
}

internal fun AppViewModel.handleToolEnd(event: JSONObject) {
    val callId = event.optString("toolCallId")
    pendingRunningTools.remove(callId)
    if (hiddenToolCalls.remove(callId)) return
    val id = toolMsgIds.remove(callId) ?: return
    val resultObject = event.optJSONObject("result")
    val result = contentText(resultObject)
    val meta = JSONObject()
    resultObject?.optJSONObject("details")?.let { meta.put("details", it) }
    (resultObject?.optJSONObject("structuredContent") ?: resultObject?.optJSONObject("structured"))
        ?.let { meta.put("structured", it) }
    update(id) {
        it.copy(
            running = false,
            toolResult = result.ifBlank { it.toolResult },
            toolDetails = meta.toString(),
            toolDurationMs = event.optLong("durationMs", 0L).takeIf { ms -> ms > 0 }
                ?: it.toolDurationMs,
            isError = event.optBoolean("isError", false),
        )
    }
    // Tools such as `read` on an image, screenshots and image models
    // return image blocks next to the text summary.
    attachImages(id, resultObject)
    if (ui.busy) {
        val nextRunning = messages.lastOrNull { it.role == Role.TOOL && it.running }
        val nextStatus = if (nextRunning != null) {
            val nextArgs = runCatching { JSONObject(nextRunning.toolArgs) }.getOrNull()
            toolActivityStatus(nextRunning.toolName ?: "tool", nextArgs)
        } else {
            "working"
        }
        if (ui.status != nextStatus) ui = ui.copy(status = nextStatus)
    }
}

internal fun AppViewModel.handleUiRequest(event: JSONObject) {
    val method = event.optString("method")
    when (method) {
        "confirm", "select", "input", "editor" -> {
            val options = event.optJSONArray("options")?.let { array ->
                (0 until array.length()).map { array.optString(it) }
            } ?: emptyList()
            if (ui.notifyAttention) {
                notifySession(
                    SessionNotifications.Kind.ATTENTION,
                    str("notification.attention", "需要你的操作") + " · " + sessionLabel(),
                    preview(
                        event.optString("title").ifBlank {
                            event.optString("message")
                        }.ifBlank { str("notification.attentionBody", "扩展正在等待输入") },
                    ),
                )
            }
            val request = UiRequest(
                id = event.optString("id"),
                method = method,
                title = event.optString("title", ""),
                message = event.optString("message", "").takeIf { it.isNotBlank() },
                options = options,
                placeholder = event.optString("placeholder", "").takeIf { it.isNotBlank() },
                prefill = event.optString("prefill", ""),
            )
            if (ui.pending != null) {
                // One slot used to overwrite the older request, whose id
                // was then never answered and the tool call stalled until
                // its timeout.
                pendingUiRequests.addLast(request)
            } else {
                ui = ui.copy(
                    pending = request,
                    // A new request always surfaces, even after the user hid
                    // the previous one by tapping the chat.
                    pendingHidden = false,
                    pendingQueue = pendingUiRequests.size,
                )
            }
        }
        "notify" -> {
            val message = event.optString("message", "")
            ui = ui.copy(toast = message)
            val kind = when (event.optString("notifyType")) {
                "error" -> SessionNotifications.Kind.ERROR
                "warning" -> SessionNotifications.Kind.ATTENTION
                else -> SessionNotifications.Kind.INFO
            }
            val enabled = when (kind) {
                SessionNotifications.Kind.ERROR -> ui.notifyError
                SessionNotifications.Kind.ATTENTION -> ui.notifyAttention
                else -> ui.notifyDone
            }
            if (enabled) {
                notifySession(
                    kind,
                    sessionLabel(),
                    preview(message),
                )
            }
        }
        "setStatus" -> {
            // Protocol: a status line is keyed, and an empty text clears
            // only that key. Keeping them apart from the activity status
            // lets "工作中" and an extension's rate coexist.
            val key = event.optString("statusKey", "status").ifBlank { "status" }
            val text = event.optString("statusText", "")
            val next = ui.extensionStatuses.toMutableMap()
            if (text.isBlank()) next.remove(key) else next[key] = text
            ui = ui.copy(extensionStatuses = next)
        }
        "setTitle" -> ui = ui.copy(
            titleOverride = event.optString("title", "").takeIf { it.isNotBlank() },
        )
        "setWidget" -> handleWidget(event)
        else -> Unit // setWidget/setTitle/set_editor_text are not rendered in M0.
    }
}

/**
 * Reasoning blocks of an assistant message. A redacted block keeps its
 * signature only, so say so instead of rendering an empty section.
 */
/**
 * Reasoning blocks in their original order. Keeping the boundaries lets the
 * transcript fold each block separately, so a search hit inside one of them
 * stays findable instead of disappearing into one merged paragraph.
 */
internal fun AppViewModel.contentThinkingParts(object0: JSONObject?, redactedLabel: String): List<String> {
    if (object0 == null) return emptyList()
    val blocks = object0.optJSONArray("content") ?: return emptyList()
    val out = ArrayList<String>()
    for (index in 0 until blocks.length()) {
        val block = blocks.optJSONObject(index) ?: continue
        if (block.optString("type") != "thinking") continue
        if (block.optBoolean("redacted", false)) {
            out.add(redactedLabel)
            continue
        }
        val text = block.optString("thinking", "")
        if (text.isNotBlank()) out.add(text)
    }
    return out
}

// ─── Images ──────────────────────────────────────────────────────────

internal fun AppViewModel.imageBlocks(message: JSONObject?): List<ImageBlock> {
    val blocks = message?.optJSONArray("content") ?: return emptyList()
    val out = ArrayList<ImageBlock>()
    for (index in 0 until blocks.length()) {
        val block = blocks.optJSONObject(index) ?: continue
        if (block.optString("type") != "image") continue
        val data = block.optString("data")
        val ref = block.optString("ref")
        if (data.isEmpty() && ref.isEmpty()) continue
        out.add(
            ImageBlock(
                data.ifEmpty { null },
                ref.ifEmpty { null },
                block.optString("mimeType", "image/png"),
            ),
        )
    }
    return out
}

internal fun AppViewModel.hasImages(message: JSONObject?): Boolean {
    val blocks = message?.optJSONArray("content") ?: return false
    for (index in 0 until blocks.length()) {
        if (blocks.optJSONObject(index)?.optString("type") == "image") return true
    }
    return false
}

/**
 * Decode a pig image block. Images above [MAX_IMAGE_B64_CHARS] and images
 * that would blow [budget] are skipped (and reported as omitted).
 */
internal fun AppViewModel.decodeChatImage(
    base64: String,
    mimeType: String,
    budget: ImageBudget? = null,
    fitBudget: Boolean = false,
    maxSourcePixels: Long = 0L,
): ChatImage? {
    if (base64.isEmpty() || base64.length > MAX_IMAGE_B64_CHARS) return null
    // Once the page budget is spent, don't even decode the bytes.
    if (budget != null && budget.pixels <= 0) return null
    val bytes = runCatching { Base64.decode(base64, Base64.DEFAULT) }.getOrNull() ?: return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    if (maxSourcePixels > 0 &&
        bounds.outWidth.toLong() * bounds.outHeight > maxSourcePixels
    ) {
        return null
    }
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= TRANSCRIPT_IMAGE_MAX_DIM) {
        sample *= 2
    }
    var pixels = (bounds.outWidth / sample).toLong() * (bounds.outHeight / sample)
    if (budget != null && pixels > budget.pixels) {
        if (!fitBudget) return null
        // Downsample further instead of dropping the picture: a visible
        // image at a lower resolution beats an empty slot, and the budget
        // still bounds the total bitmap memory of one answer.
        while (pixels > budget.pixels && sample < 32) {
            sample *= 2
            pixels = (bounds.outWidth / sample).toLong() * (bounds.outHeight / sample)
        }
        if (pixels > budget.pixels) return null
    }
    val bitmap = BitmapFactory.decodeByteArray(
        bytes,
        0,
        bytes.size,
        BitmapFactory.Options().apply { inSampleSize = sample },
    ) ?: return null
    if (budget != null) budget.pixels -= bitmap.width.toLong() * bitmap.height
    return ChatImage(bitmap.asImageBitmap(), mimeType.ifBlank { "image/png" })
}

internal fun AppViewModel.decodeChatImages(
    message: JSONObject?,
    budget: ImageBudget? = null,
    cacheKey: String? = null,
): DecodedImages {
    val blocks = imageBlocks(message)
    var omitted = (blocks.size - MAX_IMAGES_PER_MESSAGE).coerceAtLeast(0)
    val images = ArrayList<ChatImage>()
    val refs = ArrayList<ImageRef>()
    blocks.take(MAX_IMAGES_PER_MESSAGE).forEachIndexed { index, block ->
        if (block.ref != null) {
            // The relay stored the bytes; the row decodes it when it becomes
            // visible (see requestImageRefs).
            refs.add(ImageRef(block.ref, block.mimeType))
            transcriptImages.get(block.ref)?.let { images.add(it) }
            return@forEachIndexed
        }
        val data = block.data ?: return@forEachIndexed
        val key = cacheKey?.let { "$it#$index" }
        val cached = key?.let { historyImageCache.get(it) }
        if (cached != null) {
            // Already decoded and accounted for; don't charge the budget.
            images.add(cached)
            return@forEachIndexed
        }
        val image = decodeChatImage(data, block.mimeType, budget)
        if (image == null) {
            omitted++
        } else {
            images.add(image)
            if (key != null) historyImageCache.put(key, image)
        }
    }
    return DecodedImages(images, omitted, refs)
}

/** Decode off the main thread, then attach to an already-rendered message. */
internal fun AppViewModel.attachImages(id: String, message: JSONObject?) {
    if (!hasImages(message)) return
    viewModelScope.launch {
        val decoded = withContext(Dispatchers.Default) {
            decodeChatImages(
                message,
                ImageBudget(HISTORY_IMAGE_PIXEL_BUDGET),
                message?.optString("timestamp")?.takeIf { it.isNotBlank() },
            )
        }
        if (decoded.images.isEmpty() && decoded.omitted == 0) return@launch
        update(id) { it.copy(images = decoded.images, imagesOmitted = decoded.omitted) }
    }
}

internal fun AppViewModel.contentText(object0: JSONObject?): String {
    if (object0 == null) return ""
    val blocks = object0.optJSONArray("content") ?: return object0.optString("text", "")
    val builder = StringBuilder()
    for (index in 0 until blocks.length()) {
        val block = blocks.optJSONObject(index) ?: continue
        if (block.optString("type") == "text") builder.append(block.optString("text", ""))
    }
    return builder.toString()
}
