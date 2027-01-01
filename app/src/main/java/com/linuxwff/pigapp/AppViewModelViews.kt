package com.linuxwff.pigapp

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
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
import java.io.File
import java.util.zip.ZipOutputStream

/**
 * Plugin screen: one status frame carries every row, so the app never runs
 * `pig status` itself (it cannot read ~/.pig) and never spawns a second pig.
 */
internal fun AppViewModel.handleExtensionStatus(event: JSONObject) {
    val status = event.optJSONObject("status")
    val items = status?.optJSONObject("resources")?.optJSONArray("items")
    val rows = buildList {
        if (items != null) {
            for (index in 0 until items.length()) {
                val item = items.optJSONObject(index) ?: continue
                val source = item.optString("source")
                if (source.isBlank()) continue
                add(
                    ExtensionRow(
                        kind = item.optString("kind").ifBlank { "extensions" },
                        name = item.optString("name").ifBlank { source.substringAfterLast('/') },
                        path = item.optString("path"),
                        source = source,
                        enabled = item.optBoolean("enabled", true),
                        health = item.optString("health"),
                        builtin = item.optBoolean("builtin", false),
                        deletable = item.optBoolean("deletable", false),
                        description = item.optString("description"),
                        descriptionEn = item.optString("descriptionEn"),
                        version = item.optString("version"),
                        author = item.optString("author"),
                        homepage = item.optString("homepage"),
                        license = item.optString("license"),
                    ),
                )
            }
        }
    }
    ui = ui.copy(
        extensions = rows,
        extensionsLoaded = true,
        extensionsHealthy = status?.optBoolean("healthy", true) ?: true,
        extensionsError = null,
    )
}

/** True while PiG will refuse a plain prompt (streaming or compacting). */
internal fun AppViewModel.agentBusyNow(): Boolean =
    ui.busy || ui.streamingId != null || ui.status == "compacting" || ui.pendingMessages > 0

/**
 * Send a slash command through pig's `prompt` without adding a user bubble.
 * Used for internal maintenance commands such as /reload-runtime.
 */
internal fun AppViewModel.sendSilentPrompt(message: String, behavior: String? = null): String {
    val id = "cmd-${nextId++}"
    val cmd = JSONObject()
        .put("id", id)
        .put("type", "prompt")
        .put("message", message)
    if (!behavior.isNullOrBlank()) cmd.put("streamingBehavior", behavior)
    if (awaitingNewSession) pendingNewSessionPrompts += cmd else client.send(cmd)
    return id
}

internal fun AppViewModel.flushPendingReload() {
    if (!pendingSilentReload || agentBusyNow()) return
    pendingSilentReload = false
    sendSilentPrompt("/reload-runtime")
}

// ---- Plugin import (ZIP / directory / source link) -------------------

internal fun AppViewModel.setExtensionImportState(busy: Boolean, label: String = "", error: String? = null) {
    ui = ui.copy(
        extensionImportBusy = busy,
        extensionImportLabel = label,
        extensionImportError = error,
    )
}

internal suspend fun AppViewModel.finishExtensionImport(result: Result<JSONObject>) {
    withContext(Dispatchers.Main) {
        result.onSuccess { data ->
            val kind = data.optString("kind")
            val name = data.optString("name").ifBlank { data.optString("source") }
            val message = when (kind) {
                "package" -> str("ext.importedPackage", "已导入 Package：{name}").replace("{name}", name)
                "extension" -> str("ext.importedExtension", "已导入扩展：{name}").replace("{name}", name)
                else -> str("ext.importedSource", "已安装：{name}").replace("{name}", name)
            }
            ui = ui.copy(
                extensionImportBusy = false,
                extensionImportLabel = "",
                extensionImportError = null,
                extensionsError = null,
                toast = message,
            )
            refreshExtensions(force = true)
            reloadExtensions()
        }.onFailure { error ->
            val message = error.message ?: error.toString()
            ui = ui.copy(
                extensionImportBusy = false,
                extensionImportLabel = "",
                extensionImportError = message,
                extensionsError = message,
                toast = str("toast.extImportFailed", "插件导入失败：{error}")
                    .replace("{error}", message.take(160)),
            )
        }
    }
}

internal fun AppViewModel.extensionFileName(ctx: Context, uri: Uri): String {
    var name = uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { null } ?: "plugin.zip"
    runCatching {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0) cursor.getString(index)?.takeIf { it.isNotBlank() }?.let { name = it }
            }
        }
    }
    return name
}

internal fun AppViewModel.extensionZipSize(ctx: Context, uri: Uri): Long {
    var size = -1L
    runCatching {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val index = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (index >= 0 && !cursor.isNull(index)) size = cursor.getLong(index)
            }
        }
    }
    return size
}

internal fun AppViewModel.extensionTreeName(ctx: Context, uri: Uri): String {
    val treeId = runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull().orEmpty()
    val fromId = treeId.substringAfterLast('/').substringAfterLast(':')
    if (fromId.isNotBlank()) return fromId
    var name = ""
    runCatching {
        val rootUri = DocumentsContract.buildDocumentUriUsingTree(uri, treeId)
        ctx.contentResolver.query(
            rootUri,
            arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
            null,
            null,
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val index = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                if (index >= 0) name = cursor.getString(index) ?: ""
            }
        }
    }
    return name.trim().ifBlank { "plugin" }
}

internal fun AppViewModel.zipExtensionTree(root: File, target: File, top: String) {
    ZipOutputStream(target.outputStream().buffered()).use { zip ->
        var entries = 0
        fun walk(dir: File, prefix: String) {
            dir.listFiles().orEmpty().sortedBy { it.name }.forEach { file ->
                if (file.name == ".DS_Store") return@forEach
                val entry = if (prefix.isBlank()) file.name else "$prefix/${file.name}"
                if (file.isDirectory) {
                    walk(file, entry)
                } else {
                    entries++
                    if (entries > PACK_IMPORT_MAX_ENTRIES) {
                        error(I18n.t("ext.tooManyFiles", "目录里的文件太多（上限 {max}）")
                            .replace("{max}", PACK_IMPORT_MAX_ENTRIES.toString()))
                    }
                    zip.putNextEntry(java.util.zip.ZipEntry(entry))
                    file.inputStream().use { it.copyTo(zip) }
                    zip.closeEntry()
                }
            }
        }
        walk(root, top)
    }
}

/** `ui_view_*` carrier support (PiG 0.9.5, docs/ui-view-carrier.md). */
internal fun AppViewModel.viewMountId(plugin: String, key: String): String = "$plugin\u0000$key"

internal fun AppViewModel.viewAbilities(): JSONObject {
    val limits = JSONObject()
        .put("nodes", 512)
        .put("depth", 16)
        .put("snapshotBytes", 262144)
        .put("textBytes", 65536)
        .put("mounts", 16)
        .put("intentArgBytes", 4096)
    return JSONObject()
        .put("slots", JSONArray().put("panel").put("dialog"))
        .put(
            "nodes",
            JSONArray()
                .put("vstack").put("hstack").put("container").put("box")
                .put("text").put("truncated-text").put("markdown").put("lines")
                .put("spacer").put("dynamic-border")
                .put("select-list").put("settings-list").put("input").put("editor")
                .put("mouse-region").put("scroll-view").put("grid").put("image"),
        )
        .put("markdown", true)
        .put("imageFormats", JSONArray().put("png").put("jpeg").put("gif").put("webp"))
        .put("limits", limits)
        .put("input", JSONObject().put("keyboard", false).put("pointer", true).put("text", true))
}

internal fun AppViewModel.publishExtensionViews() {
    val next = viewMounts.values.toList()
    if (ui.extViews != next) ui = ui.copy(extViews = next)
}

internal fun AppViewModel.resetExtensionViews(keepSessionKey: Boolean = false) {
    viewAttachJob?.cancel()
    viewAttachJob = null
    viewAttachment = null
    viewSeq = -1L
    viewAttachInFlight = false
    viewAttachWanted = false
    viewAttachPendingId = ""
    viewAttachRetries = 0
    viewResyncPendingId = ""
    viewReportedBindings.clear()
    if (!keepSessionKey) viewSessionKey = ""
    if (viewMounts.isNotEmpty()) {
        viewMounts.clear()
        publishExtensionViews()
    } else if (ui.extViews.isNotEmpty()) {
        publishExtensionViews()
    }
}

internal fun AppViewModel.requestViewAttach(delayMs: Long = 120L) {
    if (!client.connected.value) return
    viewAttachWanted = true
    viewAttachJob?.cancel()
    viewAttachJob = viewModelScope.launch {
        delay(delayMs)
        driveViewAttach()
    }
}

internal fun AppViewModel.driveViewAttach() {
    if (!client.connected.value) {
        viewAttachWanted = false
        return
    }
    if (viewAttachInFlight || !viewAttachWanted) return
    viewAttachWanted = false
    viewAttachment?.let { old ->
        // Detach before reattaching: the connection allows one attachment
        // at a time and a pig runtime switch invalidates the old number.
        viewAttachment = null
        viewSeq = -1L
        viewMounts.clear()
        publishExtensionViews()
        client.send(
            JSONObject()
                .put("id", "view-detach-${nextId++}")
                .put("type", "ui_view_detach")
                .put("attachment", old),
        )
    }
    val id = "view-attach-${nextId++}"
    viewAttachPendingId = id
    viewAttachInFlight = true
    AppLog.event("view", "attach requested id=$id")
    client.send(
        JSONObject()
            .put("id", id)
            .put("type", "ui_view_attach")
            .put("abilities", viewAbilities()),
    )
}

internal fun AppViewModel.requestViewResync() {
    val attachment = viewAttachment ?: return
    if (viewResyncPendingId.isNotBlank()) return
    val id = "view-resync-${nextId++}"
    viewResyncPendingId = id
    AppLog.event("view", "resync requested attachment=$attachment")
    client.send(
        JSONObject()
            .put("id", id)
            .put("type", "ui_view_resync")
            .put("attachment", attachment),
    )
}

internal fun AppViewModel.publishViewSnapshot(snapshot: JSONObject?) {
    if (snapshot == null) return
    val plugin = snapshot.optString("plugin").trim()
    val mount = snapshot.optJSONObject("mount") ?: return
    val key = mount.optString("key").trim()
    if (plugin.isEmpty() || key.isEmpty()) return
    val id = viewMountId(plugin, key)
    val state = snapshot.optString("state")
    val slot = snapshot.optString("slot")
    val gone = state == "finished" || state == "removed" || state == "broken"
    if (gone || (slot != "panel" && slot != "dialog")) {
        if (viewMounts.remove(id) != null) publishExtensionViews()
        return
    }
    // Reinsert so an updated dialog becomes the topmost one.
    viewMounts.remove(id)
    val epoch = mount.optLong("epoch")
    viewMounts[id] = ExtViewMount(
        plugin = plugin,
        key = key,
        slot = slot,
        epoch = epoch,
        rev = mount.optLong("rev"),
        state = state,
        title = snapshot.optString("title"),
        snapshot = snapshot,
    )
    publishExtensionViews()
    reportUnsupportedViewBindings(plugin, key, epoch, snapshot)
}

/**
 * We render bindings as touch buttons, but do not honor key/gesture
 * bindings themselves; the carrier asks clients to leave an unsupported
 * notice for each one (once per mount incarnation/binding).
 */
internal fun AppViewModel.reportUnsupportedViewBindings(
    plugin: String,
    key: String,
    epoch: Long,
    snapshot: JSONObject,
) {
    val attachment = viewAttachment ?: return
    val bindings = snapshot.optJSONArray("bindings") ?: return
    for (i in 0 until bindings.length()) {
        val binding = bindings.optJSONObject(i) ?: continue
        val signature = listOf(
            binding.optString("key"),
            binding.optString("gesture"),
            binding.optString("intent"),
            binding.optString("name"),
        ).joinToString("\u0000")
        val token = "$plugin\u0000$key\u0000$epoch\u0000$i\u0000$signature"
        if (!viewReportedBindings.add(token)) continue
        if (viewReportedBindings.size > 256) {
            val it = viewReportedBindings.iterator()
            if (it.hasNext()) {
                it.next()
                it.remove()
            }
        }
        client.send(
            JSONObject()
                .put("id", "view-report-${nextId++}")
                .put("type", "ui_view_report")
                .put("attachment", attachment)
                .put("plugin", plugin)
                .put(
                    "mount",
                    JSONObject().put("key", key).put("epoch", epoch),
                )
                .put(
                    "notice",
                    JSONObject()
                        .put("code", "unsupported")
                        .put("severity", "info")
                        .put("path", "bindings[$i]"),
                ),
        )
    }
}

internal fun AppViewModel.applyViewSnapshots(snapshots: JSONArray?) {
    viewMounts.clear()
    if (snapshots != null) {
        for (i in 0 until snapshots.length()) {
            publishViewSnapshot(snapshots.optJSONObject(i))
        }
    }
    publishExtensionViews()
}

internal fun AppViewModel.handleUiViewEvent(event: JSONObject) {
    val attachment = event.optLong("attachment", -1L)
    if (attachment != viewAttachment) return
    if (viewResyncPendingId.isNotBlank()) return
    val seq = event.optLong("seq", -1L)
    if (seq < 0 || seq <= viewSeq) return
    if (viewSeq >= 0 && seq != viewSeq + 1L) {
        requestViewResync()
        return
    }
    viewSeq = seq
    publishViewSnapshot(event.optJSONObject("snapshot"))
}

internal fun AppViewModel.handleUiViewGap(event: JSONObject) {
    val attachment = event.optLong("attachment", -1L)
    if (attachment != viewAttachment) return
    requestViewResync()
}

internal fun AppViewModel.jsonLong(value: Any?): Long? = when (value) {
    is Number -> value.toLong()
    is String -> value.toLongOrNull()
    else -> null
}

internal fun AppViewModel.handleUiViewResponse(event: JSONObject): Boolean {
    val command = event.optString("command")
    val id = event.optString("id")
    val success = event.optBoolean("success", true)
    val data = event.optJSONObject("data")
    when (command) {
        "ui_view_attach" -> {
            if (id != viewAttachPendingId) return true
            viewAttachInFlight = false
            viewAttachPendingId = ""
            if (success) {
                val attachment = jsonLong(data?.opt("attachment"))
                if (attachment != null) {
                    viewAttachment = attachment
                    viewSeq = data?.optLong("seq", 0L) ?: 0L
                    viewAttachRetries = 0
                    applyViewSnapshots(data?.optJSONArray("snapshots"))
                } else {
                    AppLog.event("view", "attach reply missing attachment")
                }
                if (viewAttachWanted) driveViewAttach()
            } else {
                val code = event.optString("code")
                val error = event.optString("error")
                AppLog.event("view", "attach failed code=$code error=${error.take(160)}")
                if (error.contains("install in progress") && viewAttachRetries < 20) {
                    viewAttachRetries++
                    requestViewAttach(3000)
                } else if (viewAttachWanted) {
                    driveViewAttach()
                }
            }
        }
        "ui_view_resync" -> {
            if (id != viewResyncPendingId) return true
            viewResyncPendingId = ""
            if (success && data != null) {
                viewSeq = data.optLong("seq", viewSeq)
                applyViewSnapshots(data.optJSONArray("snapshots"))
            } else {
                AppLog.event("view", "resync failed code=${event.optString("code")}")
                if (event.optString("code") == "stale") {
                    viewAttachment = null
                    viewSeq = -1L
                    viewMounts.clear()
                    publishExtensionViews()
                    requestViewAttach(50)
                }
            }
        }
        "ui_view_intent" -> {
            if (!success) {
                AppLog.event("view", "intent rejected code=${event.optString("code")}")
            } else if (data != null) {
                val outcome = data.optString("outcome")
                if (outcome != "done") {
                    val error = data.optString("error").ifBlank { outcome }
                    AppLog.event("view", "intent $outcome $error")
                    if (outcome == "failed" || outcome == "refused" || outcome == "timeout") {
                        ui = ui.copy(
                            toast = str("toast.viewIntentFailed", "扩展操作失败：{error}")
                                .replace("{error}", error),
                        )
                    }
                }
            }
        }
        "ui_view_detach" -> {
            if (!success && event.optString("code") != "stale") {
                AppLog.event("view", "detach failed code=${event.optString("code")}")
            }
        }
        "ui_view_abilities", "ui_view_report", "ui_view_intent_cancel" -> {}
    }
    return true
}
