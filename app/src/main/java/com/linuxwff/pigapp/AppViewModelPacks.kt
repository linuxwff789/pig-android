package com.linuxwff.pigapp

import android.app.Application
import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.graphics.Bitmap
import android.provider.DocumentsContract
import android.util.Base64
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.File

internal fun AppViewModel.initialPackId(): String {
    prefs.getString("activePackId", null)?.let { return it }
    val bundled = bundledPacks().any { it.id == defaultPackId }
    return if (bundled) defaultPackId else ""
}

internal fun AppViewModel.loadPackFiles(id: String): Triple<Map<String, String>, Map<String, String>, Map<String, String>>? =
    if (id.startsWith(BUNDLED_PREFIX)) {
        runCatching {
            readPackAssets("${BUNDLED_PACK_ROOT}/${id.removePrefix(BUNDLED_PREFIX)}")
        }.getOrNull()
    } else {
        runCatching { readPackDir(File(packsDir, id)) }.getOrNull()
    }

/** The packs compiled into the APK, read straight out of `assets/`. */
internal fun AppViewModel.bundledPacks(): List<LocalPackInfo> {
    val manager = getApplication<Application>().assets
    val ids = runCatching {
        manager.list(BUNDLED_PACK_ROOT)?.filter { id ->
            !id.startsWith(".") &&
                runCatching { manager.open("${BUNDLED_PACK_ROOT}/$id/manifest.json").close() }.isSuccess
        } ?: emptyList()
    }.getOrDefault(emptyList())
    return ids.mapNotNull { id ->
        val manifest = runCatching {
            manager.open("${BUNDLED_PACK_ROOT}/$id/manifest.json").use { input ->
                JSONObject(input.readBytes().toString(Charsets.UTF_8))
            }
        }.getOrNull() ?: return@mapNotNull null
        LocalPackInfo(
            id = "$BUNDLED_PREFIX$id",
            name = manifest.optString("name").ifBlank { id },
            version = manifest.optInt("version", 1),
            files = countAssetFiles("${BUNDLED_PACK_ROOT}/$id"),
            bundled = true,
        )
    }.sortedBy { it.name.lowercase() }
}

internal fun AppViewModel.countAssetFiles(path: String): Int {
    val children = runCatching { getApplication<Application>().assets.list(path) }
        .getOrNull().orEmpty()
    if (children.isEmpty()) return 1
    return children.sumOf { countAssetFiles("$path/$it") }
}

/** Copy a staging pack into `files/ui-packs/<slug>` and return the id. */
internal fun AppViewModel.installPack(root: File): String {
    val manifest = runCatching {
        JSONObject(File(root, "manifest.json").readText())
    }.getOrNull()
    val base = slug(manifest?.optString("name").orEmpty().ifBlank { root.name })
    var id = base
    var counter = 2
    while (File(packsDir, id).exists()) {
        id = "$base-$counter"
        counter++
    }
    val target = File(packsDir, id)
    target.mkdirs()
    root.copyRecursively(target, overwrite = true)
    root.deleteRecursively()
    return id
}

internal fun AppViewModel.slug(raw: String): String {
    val cleaned = raw.trim().lowercase()
        .replace(Regex("[^a-z0-9\\u4e00-\\u9fa5._-]+"), "-")
        .trim('-', '.', '_')
    return cleaned.ifBlank { "pack-${System.currentTimeMillis()}" }.take(48)
}

// ------------------------------------------------------------------
// In-app UI pack editor
// ------------------------------------------------------------------

/** Reject absolute paths, `..`, and anything that escapes the pack root. */
internal fun AppViewModel.safePackFile(root: File, rel: String): File {
    val clean = rel.replace('\\', '/').trimStart('/')
    require(clean.isNotBlank() && clean.split('/').none { it == ".." || it.isBlank() }) {
        I18n.t("pack.invalidPath", "非法文件路径：{path}").replace("{path}", rel)
    }
    val file = File(root, clean)
    require(file.canonicalPath.startsWith(root.canonicalPath + File.separator)) {
        I18n.t("pack.invalidPath", "非法文件路径：{path}").replace("{path}", rel)
    }
    return file
}

/** Read a pack directory: text files + base64 assets + asset hashes. */
internal fun AppViewModel.readPackDir(dir: File): Triple<Map<String, String>, Map<String, String>, Map<String, String>> {
    val files = mutableMapOf<String, String>()
    val assets = mutableMapOf<String, String>()
    val hashes = mutableMapOf<String, String>()
    if (!dir.isDirectory) return Triple(files, assets, hashes)
    dir.walkTopDown().forEach { file ->
        if (!file.isFile) return@forEach
        val rel = file.relativeTo(dir).path.replace('\\', '/')
        if (rel.split('/').any { it.startsWith(".") }) return@forEach
        if (file.length() > 512 * 1024) return@forEach
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return@forEach
        if (rel.startsWith("assets/")) {
            assets[rel] = Base64.encodeToString(bytes, Base64.NO_WRAP)
            hashes[rel] = java.security.MessageDigest.getInstance("SHA-256")
                .digest(bytes)
                .joinToString("") { "%02x".format(it) }
        } else {
            val text = bytes.toString(Charsets.UTF_8)
            if (text.indexOf('\u0000') < 0) files[rel] = text
        }
    }
    return Triple(files, assets, hashes)
}

/** Same shape as [readPackDir], but for a pack compiled into `assets/`. */
internal fun AppViewModel.readPackAssets(
    path: String,
): Triple<Map<String, String>, Map<String, String>, Map<String, String>> {
    val files = mutableMapOf<String, String>()
    val assets = mutableMapOf<String, String>()
    val hashes = mutableMapOf<String, String>()
    val manager = getApplication<Application>().assets

    fun walk(rel: String) {
        val dirPath = if (rel.isEmpty()) path else "$path/$rel"
        val children = runCatching { manager.list(dirPath) }.getOrNull()
        if (children != null && children.isNotEmpty()) {
            children.sorted().forEach { walk(if (rel.isEmpty()) it else "$rel/$it") }
            return
        }
        if (rel.isEmpty() || rel.split('/').any { it.startsWith(".") }) return
        val bytes = runCatching { manager.open("$path/$rel").use { it.readBytes() } }
            .getOrNull() ?: return
        if (bytes.size > 512 * 1024) return
        if (rel.startsWith("assets/")) {
            assets[rel] = Base64.encodeToString(bytes, Base64.NO_WRAP)
            hashes[rel] = java.security.MessageDigest.getInstance("SHA-256")
                .digest(bytes)
                .joinToString("") { "%02x".format(it) }
        } else {
            val text = bytes.toString(Charsets.UTF_8)
            if (text.indexOf('\u0000') < 0) files[rel] = text
        }
    }

    walk("")
    return Triple(files, assets, hashes)
}

/**
 * A SAF display name is supplied by whichever DocumentsProvider answered,
 * not by us. `../..` in it used to walk out of the staging directory, and
 * a deep or self-referencing provider tree recursed without a limit.
 */
internal fun AppViewModel.safeImportName(raw: String): Boolean {
    val name = raw.trim()
    return name.isNotEmpty() && name != "." && name != ".." &&
        !name.contains('/') && !name.contains('\\') && !name.contains('\u0000')
}

/** Recursively copy a SAF document tree into `target`, with hard limits. */
internal fun AppViewModel.copyDocumentTree(ctx: Context, treeUri: Uri, target: File) {
    val resolver = ctx.contentResolver
    val rootId = DocumentsContract.getTreeDocumentId(treeUri)
    val rootUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootId)
    var entries = 0
    var total = 0L
    fun walk(docUri: Uri, dir: File, depth: Int) {
        if (depth > PACK_IMPORT_MAX_DEPTH) error(I18n.t("pack.tooDeep", "目录层级过深（上限 {max} 层）").replace("{max}", PACK_IMPORT_MAX_DEPTH.toString()))
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, DocumentsContract.getDocumentId(docUri))
        resolver.query(
            childrenUri,
            arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
            ),
            null,
            null,
            null,
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                val id = cursor.getString(0)
                val name = cursor.getString(1) ?: continue
                if (!safeImportName(name)) continue
                val mime = cursor.getString(2).orEmpty()
                val childUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, id)
                if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                    val sub = File(dir, name)
                    sub.mkdirs()
                    walk(childUri, sub, depth + 1)
                } else {
                    entries++
                    if (entries > PACK_IMPORT_MAX_ENTRIES) {
                        error(I18n.t("pack.tooManyFiles", "目录里的文件太多（上限 {max}）").replace("{max}", PACK_IMPORT_MAX_ENTRIES.toString()))
                    }
                    try {
                        resolver.openInputStream(childUri)?.use { input ->
                            File(dir, name).outputStream().use { out ->
                                val buffer = ByteArray(64 * 1024)
                                var fileBytes = 0L
                                while (true) {
                                    val read = input.read(buffer)
                                    if (read < 0) break
                                    fileBytes += read
                                    total += read
                                    if (fileBytes > PACK_IMPORT_MAX_FILE) {
                                        error(I18n.t("pack.fileTooLarge", "目录里有单个文件过大"))
                                    }
                                    if (total > PACK_IMPORT_MAX_BYTES) {
                                        error(
                                        I18n.t("pack.dirTooLarge", "目录内容过大（上限 {mb} MB）")
                                            .replace("{mb}", (PACK_IMPORT_MAX_BYTES / 1024 / 1024).toString()),
                                    )
                                    }
                                    out.write(buffer, 0, read)
                                }
                            }
                        }
                    } catch (error: java.io.IOException) {
                        // A provider may refuse one child; keep the rest.
                    }
                }
            }
        }
    }
    walk(rootUri, target, 0)
}

/**
 * Builds an RPC frame from pack-supplied params. `type` and `id` are
 * reserved: a pack could otherwise declare an allow-listed RPC and sneak
 * `{"type":"relay_session_purge"}` in through `params`, which would let an
 * imported or relay-pushed pack run any relay command without confirmation.
 */
internal fun AppViewModel.packRpcRequest(id: String, rpc: String, params: JSONObject?): JSONObject {
    val request = JSONObject()
    params?.let {
        val keys = it.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (key == "type" || key == "id") continue
            request.put(key, it.opt(key))
        }
    }
    return request.put("id", id).put("type", rpc)
}

/** Ask the sources declared in `layout.dataSources` that subscribe to [trigger]. */
internal fun AppViewModel.refreshDataSources(trigger: String) {
    if (!client.connected.value) return
    ui.uiPack.layout.dataSources.forEach { (name, source) ->
        if (trigger in source.refresh && source.rpc in readRpcs) {
            val id = "src-${nextId++}"
            pendingRpcSources[id] = name
            client.send(packRpcRequest(id, source.rpc, source.params))
        }
    }
}

internal fun AppViewModel.executePackAction(name: String, action: UiAction, windowId: String?) {
    val params = resolveActionParams(action.params, windowId)
    when (action.rpc) {
        "compact" -> compact()
        "new_session" -> newSession()
        "abort" -> abort()
        "set_model" -> {
            val provider = params.optString("provider")
            val modelId = params.optString("modelId")
            if (provider.isBlank() || modelId.isBlank()) {
                ui = ui.copy(toast = str("pack.actionNeedsModel", "set_model 需要 provider 和 modelId"))
            } else {
                selectModelById(provider, modelId)
            }
        }
        "set_thinking_level" -> {
            val level = params.optString("level")
            if (level.isBlank()) {
                ui = ui.copy(toast = str("pack.actionNeedsLevel", "set_thinking_level 需要 level"))
            } else {
                setThinkingLevel(level)
            }
        }
        "set_session_name" -> {
            val value = params.optString("name").take(80)
            client.send(
                JSONObject()
                    .put("id", "pack-name-${nextId++}")
                    .put("type", "set_session_name")
                    .put("name", value),
            )
        }
        else -> {
            client.send(packRpcRequest("pack-${nextId++}", action.rpc, params))
            requestState()
            requestStats()
        }
    }
}

/** Substitute `{{form.id}}` and `{{state.path}}` in action params. */
internal fun AppViewModel.resolveActionParams(params: JSONObject?, windowId: String?): JSONObject {
    val out = JSONObject()
    if (params == null) return out
    val keys = params.keys()
    while (keys.hasNext()) {
        val key = keys.next()
        var value = params.optString(key)
        Regex("\\{\\{form\\.([a-zA-Z0-9_-]+)\\}\\}").findAll(value).forEach { match ->
            val field = match.groupValues[1]
            val form = if (windowId != null) {
                formValues[formKey(windowId, field)].orEmpty()
            } else {
                ""
            }
            value = value.replace(match.value, form)
        }
        Regex("\\{\\{state\\.([a-zA-Z0-9_.]+)\\}\\}").findAll(value).forEach { match ->
            val path = "state.${match.groupValues[1]}"
            val resolved = resolveRpcPath(ui.rpcData, path)?.toString().orEmpty()
            value = value.replace(match.value, resolved)
        }
        out.put(key, value)
    }
    return out
}

internal fun AppViewModel.storeRpcData(command: String, sourceName: String?, data: JSONObject) {
    var stored = data
    if (command == "get_session_stats") {
        stored = JSONObject(data.toString())
        val totals = stored.optJSONObject("tokens")
        if (totals != null) {
            val denominator = totals.optLong("input") +
                totals.optLong("cacheRead") + totals.optLong("cacheWrite")
            if (denominator > 0) {
                stored.put("cacheHitRate", totals.optLong("cacheRead") * 100.0 / denominator)
            }
        }
    }
    val alias = rpcAlias(command)
    var next = ui.rpcData
    if (alias != null) next = next + (alias to stored)
    if (sourceName != null) next = next + (sourceName to stored)
    if (alias != null || sourceName != null) ui = ui.copy(rpcData = next)
}

internal fun AppViewModel.rpcAlias(command: String): String? = when (command) {
    "get_state" -> "state"
    "get_session_stats" -> "stats"
    "get_commands" -> "commands"
    "get_available_models" -> "models"
    "get_available_thinking_levels" -> "thinkingLevels"
    "get_last_assistant_text" -> "lastAssistantText"
    "get_entries" -> "entries"
    "get_tree" -> "tree"
    "get_extensions" -> "extensions"
    "get_fork_messages" -> "forkMessages"
    else -> null
}

internal fun AppViewModel.trimDismissedWindows() {
    while (dismissedWindows.size > 200) {
        val oldest = dismissedWindows.keys.firstOrNull() ?: break
        dismissedWindows.remove(oldest)
    }
}

internal fun AppViewModel.saveDismissedWindows() {
    prefs.edit()
        .putString("dismissedWindows", JSONObject(dismissedWindows as Map<*, *>).toString())
        .apply()
}

internal fun AppViewModel.loadDismissedWindows(): Map<String, String> = runCatching {
    val raw = prefs.getString("dismissedWindows", "").orEmpty()
    if (raw.isBlank()) return emptyMap()
    val objectValue = JSONObject(raw)
    buildMap {
        objectValue.keys().forEach { key ->
            val value = objectValue.optString(key)
            if (value.isNotBlank()) put(key, value)
        }
    }
}.getOrDefault(emptyMap())

internal fun AppViewModel.handleWidget(event: JSONObject) {
    val key = event.optString("widgetKey", "widget").ifBlank { "widget" }
    val lines = event.optJSONArray("widgetLines")
    val placement = if (event.optString("widgetPlacement", "aboveEditor") == "belowEditor") {
        "belowEditor"
    } else {
        "aboveEditor"
    }
    // Frames that arrive while a switch is in flight already belong to the
    // target session, whose file the next get_state reports.
    val owner = desiredSessionPath ?: ui.sessionFile
    val next = ui.widgets.filterNot { it.key == key }.toMutableList()
    val dismissed = ui.dismissedWidgets.toMutableMap()
    // An empty list means "remove": RPC mode reports a cleared widget as an
    // empty widgetLines array rather than omitting the field.
    if (lines != null && lines.length() > 0) {
        val items = (0 until lines.length()).map { lines.optString(it) }
        val content = items.joinToString("\n")
        // A dismissed card stays hidden until the extension says something
        // new; hiding it must not swallow the next update.
        if (dismissed[key] == content) {
            ui = ui.copy(widgets = next, dismissedWidgets = dismissed)
            widgetsFile = owner
            rememberWidgets(owner)
            return
        }
        dismissed.remove(key)
        next.add(AppWidget(key = key, lines = items, placement = placement))
    } else {
        dismissed.remove(key)
    }
    ui = ui.copy(widgets = next, dismissedWidgets = dismissed)
    widgetsFile = owner
    rememberWidgets(owner)
}

internal fun AppViewModel.decodeSampledImage(bytes: ByteArray, maxDim: Int): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxDim) {
        sample *= 2
    }
    return BitmapFactory.decodeByteArray(
        bytes,
        0,
        bytes.size,
        BitmapFactory.Options().apply { inSampleSize = sample },
    )
}

/**
 * Derives pack-backed windows from `windows/<id>.json` and reconciles them with
 * the current list: add, update in place (position/z preserved), remove when
 * the file disappears, keep the last good window when a file fails to parse,
 * and honor the dismissed set.
 */
internal fun AppViewModel.reconcileWindows(files: Map<String, String>, onDemand: Set<String> = emptySet()) {
    val windowFiles = files.filterKeys { it.startsWith("windows/") && it.endsWith(".json") }
    val parsed = mutableListOf<AppWindow>()
    val failedPaths = mutableSetOf<String>()
    val warnings = mutableListOf<String>()
    var duplicate: String? = null

    windowFiles.toSortedMap().forEach { (path, text) ->
        val result = AppUiParser.parseWindow(text, source = path)
        val window = result.window
        if (window == null) {
            failedPaths.add(path)
            warnings.add("$path: ${result.warnings.firstOrNull() ?: "invalid"}")
        } else {
            parsed.add(window)
        }
    }

    val byId = LinkedHashMap<String, AppWindow>()
    parsed.forEach { window ->
        if (byId.containsKey(window.id)) duplicate = "重复窗口 id: ${window.id}"
        byId[window.id] = window
    }

    val next = mutableListOf<AppWindow>()
    val placed = mutableSetOf<String>()

    ui.windows.forEach { current ->
        if (current.source == "debug") {
            if (!byId.containsKey(current.id)) {
                next.add(current)
                placed.add(current.id)
            }
            return@forEach
        }
        if (current.source !in windowFiles) return@forEach
        val updated = byId[current.id]
        when {
            updated != null -> {
                next.add(updated)
                placed.add(updated.id)
            }
            current.source in failedPaths -> {
                next.add(current)
                placed.add(current.id)
            }
        }
    }

    parsed.forEach { window ->
        if (window.id in placed) return@forEach
        if (!window.autoOpen) return@forEach
        if (window.id in onDemand) return@forEach
        val dismissedId = dismissedWindows[window.source]
        if (dismissedId == window.id) return@forEach
        if (dismissedId != null) {
            dismissedWindows.remove(window.source)
            saveDismissedWindows()
        }
        next.add(window)
        placed.add(window.id)
    }

    // Do not prune tombstones against the files present in this push: the
    // relay may briefly omit a file while re-seeding, and dropping the
    // tombstone resurrects a window the user closed. applyPack prunes on
    // a real pack change instead.
    knownWindows.entries.removeAll { it.value.source !in windowFiles.keys }
    parsed.forEach { knownWindows[it.id] = it }
    val ids = next.map { it.id }.toSet()
    windowPositions.keys.toList().forEach { if (it !in ids) windowPositions.remove(it) }

    ui = ui.copy(windows = next, windowError = warnings.firstOrNull() ?: duplicate)
}

internal fun AppViewModel.handleUiPack(event: JSONObject) {
    val filesObject = event.optJSONObject("files") ?: JSONObject()
    val files = buildMap {
        val keys = filesObject.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            put(key, filesObject.optString(key, ""))
        }
    }
    val assetsObject = event.optJSONObject("assets") ?: JSONObject()
    val assets = filterPackAssets(buildMap {
        val keys = assetsObject.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            put(key, assetsObject.optString(key, ""))
        }
    })
    val hashesObject = event.optJSONObject("assetHashes") ?: JSONObject()
    val hashes = buildMap {
        val keys = hashesObject.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            put(key, hashesObject.optString(key, ""))
        }
    }
    val hash = event.optString("hash")
    relayFiles = files
    relayAssets = assets
    relayHashes = hashes
    relayHash = hash
    // A relay images before it seeded a default pack (or a ui dir where
    // only extensions have written something) pushes files without
    // manifest.json. Older app versions turned that into the red
    // "UI pack 未应用: manifest.json 缺失" toast on every fresh install;
    // keeping the current theme is the honest answer.
    if (files["manifest.json"].isNullOrBlank()) {
        if (files.isNotEmpty() && !warnedIncompleteRelayPack) {
            warnedIncompleteRelayPack = true
            ui = ui.copy(
                toast = str(
                    "toast.packIncomplete",
                    "relay 没有提供 manifest.json（relay 版本过旧），继续使用当前主题",
                ),
            )
        }
        return
    }
    val relayName = runCatching {
        JSONObject(files["manifest.json"].orEmpty()).optString("name")
    }.getOrNull().orEmpty()
    ui = ui.copy(relayPackName = relayName.ifBlank { ui.relayPackName })
    // provider-ui rewrites this window after every save/refresh; the new
    // provider is only usable once the app asks for the model list again.
    if (files.containsKey("windows/providers.json")) requestModels()
    // A pack the user picked by hand outranks the relay; the default
    // bundled theme steps aside so Termux keeps driving the look.
    if (packPinnedByUser) return
    if (ui.activePackId.isNotBlank()) {
        ui = ui.copy(activePackId = "")
        prefs.edit().putString("activePackId", "").apply()
    }
    // attach() pushes the same pack on every reconnect; re-parsing it and
    // re-materialising its fonts each time is wasted work.
    if (hash.isNotBlank() && hash == ui.uiPackHash && ui.uiPackFiles == files.size) return
    applyPackAsync(files, assets, hashes, hash, announce = true)
}

/** Decode pack fonts under `assets/` into the app cache and map asset -> file. */
internal fun AppViewModel.materializeFonts(assets: Map<String, String>): Map<String, String> {
    if (assets.isEmpty()) return emptyMap()
    val ctx = getApplication<Application>()
    val dir = File(ctx.cacheDir, "ui-fonts").apply { mkdirs() }
    val out = mutableMapOf<String, String>()
    assets.forEach { (path, encoded) ->
        val lower = path.lowercase()
        if (!lower.endsWith(".ttf") && !lower.endsWith(".otf") && !lower.endsWith(".ttc")) {
            return@forEach
        }
        if (encoded.length > PACK_ASSET_MAX_B64_CHARS) return@forEach
        val bytes = runCatching {
            Base64.decode(encoded, Base64.NO_WRAP)
        }.getOrNull() ?: return@forEach
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(it) }
            .take(16)
        val name = path.substringAfterLast('/').replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val file = File(dir, "$digest-$name")
        if (!file.exists()) runCatching { file.writeBytes(bytes) }
        out[path] = file.absolutePath
    }
    return out
}

internal fun AppViewModel.applyPackAsync(
    files: Map<String, String>,
    assets: Map<String, String>,
    hashes: Map<String, String>,
    hash: String,
    announce: Boolean,
) {
    val generation = ++packApplyGeneration
    viewModelScope.launch {
        // base64 + SHA-256 + font writes and JSON pack parsing are
        // milliseconds per file but a pack can carry many; never do that
        // on the main thread.
        val (fonts, navIds, parsedResult) = withContext(Dispatchers.Default) {
            Triple(
                materializeFonts(assets),
                UiPackParser.navWindowIds(files),
                UiPackParser.parse(files),
            )
        }
        if (generation != packApplyGeneration) return@launch
        applyPack(files, assets, hashes, hash, announce, fonts, navIds, parsedResult)
    }
}

internal fun AppViewModel.applyPack(
    files: Map<String, String>,
    assets: Map<String, String>,
    hashes: Map<String, String>,
    hash: String,
    announce: Boolean,
    preparedFonts: Map<String, String>? = null,
    preparedNavIds: Set<String>? = null,
    preparedResult: UiPackParser.Result? = null,
) {
    packAssets = assets
    packAssetHashes = hashes
    val validImages = hashes.map { (path, hash) -> "$path@$hash" }.toSet()
    imageCache.keys.toList().forEach { if (it !in validImages) imageCache.remove(it) }
    imageLoading.retainAll(validImages)

    reconcileWindows(files, preparedNavIds ?: UiPackParser.navWindowIds(files))

    val result = preparedResult ?: UiPackParser.parse(files)
    val parsed = result.pack
    if (parsed == null) {
        val message = result.warnings.firstOrNull() ?: "unknown error"
        AppLog.event("pack", "rejected: $message (${files.size} files)")
        ui = ui.copy(
            uiPackError = message,
            toast = str("error.packNotApplied", "UI pack 未应用: {error}")
                .replace("{error}", message),
        )
        return
    }
    val pack = parsed.copy(fontFiles = preparedFonts ?: materializeFonts(assets))
    basePack = pack
    AppLog.event(
        "pack",
        "applied ${pack.name} v${pack.version} · ${files.size} files · hash=${hash.take(12)}" +
            if (result.warnings.isEmpty()) "" else " · warnings: ${result.warnings.joinToString("; ")}",
    )
    AppLog.fact("pack", "${pack.name} v${pack.version} (${files.size} files)")
    val preferredSkin = prefs.getString("skinId", "").orEmpty()
    val skinId = pack.skins.firstOrNull { it.id == preferredSkin }?.id
        ?: pack.defaultSkin.takeIf { id -> pack.skins.any { it.id == id } }
        ?: pack.skins.firstOrNull()?.id
        ?: ""
    if (skinId.isNotBlank()) prefs.edit().putString("skinId", skinId).apply()
    val resolvedPack = pack.withSkin(skinId)
    val changed = ui.uiPackHash.isNotEmpty() && hash != ui.uiPackHash
    if (changed) {
        dismissedWindows.keys.retainAll(files.keys)
        trimDismissedWindows()
        saveDismissedWindows()
        formValues.keys.toList().forEach { if (!it.startsWith("$hash/")) formValues.remove(it) }
    }
    // UI pack provides defaults; an explicit user toggle wins.
    val avatarShadow = if (prefs.contains("avatarShadow")) {
        prefs.getBoolean("avatarShadow", false)
    } else {
        resolvedPack.theme.avatarShadow
    }
    val bubbleShadow = if (prefs.contains("bubbleShadow")) {
        prefs.getBoolean("bubbleShadow", true)
    } else {
        resolvedPack.theme.bubbleShadow
    }
    val immersive = if (prefs.contains("immersive")) {
        prefs.getBoolean("immersive", false)
    } else {
        resolvedPack.layout.immersive
    }
    ui = ui.copy(
        uiPack = resolvedPack,
        uiPackHash = hash,
        immersive = immersive,
        uiPackFiles = files.size,
        skinId = skinId,
        assetCount = assets.size,
        avatarShadow = avatarShadow,
        bubbleShadow = bubbleShadow,
        uiPackError = result.warnings.firstOrNull(),
        commands = builtinCommands(resolvedPack) + ui.commands.filter { command ->
            builtinCommands(resolvedPack).none { it.name == command.name }
        },
        toast = when {
            announce && changed -> str("toast.packApplied", "UI pack 已应用: {name} v{version}")
                .replace("{name}", pack.name)
                .replace("{version}", pack.version.toString())
            result.warnings.isNotEmpty() -> result.warnings.joinToString("; ")
            else -> ui.toast
        },
    )
    refreshDataSources("pack_load")
}
