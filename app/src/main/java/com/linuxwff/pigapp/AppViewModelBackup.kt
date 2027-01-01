package com.linuxwff.pigapp

import com.linuxwff.pigapp.WebDavBackupFlow.Restored
import android.app.Application
import android.net.Uri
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

internal fun AppViewModel.runBackupExport(
    uri: Uri,
    includeSessions: Boolean,
    includeUi: Boolean,
    target: BackupExporter.Target?,
) {
    if (ui.maintenanceBusy) {
        ui = ui.copy(toast = str("backup.busy", "已有备份任务在进行"))
        target?.finish(false)
        return
    }
    if (!client.connected.value || !ui.backupRemote) {
        ui = ui.copy(
            toast = str(
                "backup.needRelay",
                "需要新版 relay 才能导出备份：重装 Termux 组件后重启 relay",
            ),
        )
        target?.finish(false)
        return
    }
    AppLog.event("backup", "export start sessions=$includeSessions ui=$includeUi")
    ui = ui.copy(
        maintenanceBusy = true,
        maintenanceLabel = str("backup.exporting", "正在导出备份…"),
        maintenanceSent = 0,
        maintenanceTotal = 0,
    )
    viewModelScope.launch {
        val ctx = getApplication<Application>()
        var lastUi = 0L
        val result = runCatching {
            withContext(Dispatchers.IO) {
                ctx.contentResolver.openOutputStream(uri)?.use { out ->
                    client.exportBackup(out, includeSessions, includeUi) { sent ->
                        // Called from the relay reader thread. Compose state
                        // must be published on Main, or this read-modify-
                        // write reverts what the main thread wrote meanwhile.
                        // Four updates per second is plenty.
                        val now = System.currentTimeMillis()
                        if (now - lastUi > 400) {
                            lastUi = now
                            viewModelScope.launch { ui = ui.copy(maintenanceSent = sent) }
                        }
                    }
                } ?: error(I18n.t("error.openOutput", "打不开输出流"))
            }
        }
        target?.finish(result.isSuccess)
        AppLog.event(
            "backup",
            "export ${if (result.isSuccess) "ok" else "failed: " +
                (result.exceptionOrNull()?.message ?: "?")}",
        )
        ui = result.fold(
            onSuccess = { done ->
                val includes = done.optJSONObject("includes")
                // Older relays do not send `includes`; assume the config is
                // there rather than claiming it is missing.
                val hasModels = includes == null ||
                    includes.optBoolean("models") || includes.optBoolean("providers")
                val suffix = if (hasModels) {
                    str("backup.exportedConfig", "（含密钥与模型配置）")
                } else {
                    str("backup.exportedNoModels", "（未发现模型/供应商配置）")
                }
                ui.copy(
                    maintenanceBusy = false,
                    maintenanceSent = 0,
                    maintenanceTotal = 0,
                    toast = str(
                        "backup.exported",
                        "备份完成：{entries} 个文件、{size} → {path}{config}",
                    )
                        .replace("{entries}", done.optInt("entries").toString())
                        .replace("{size}", formatSize(done.optLong("bytes")))
                        .replace(
                            "{path}",
                            target?.location ?: uri.lastPathSegment ?: uri.toString(),
                        )
                        .replace("{config}", suffix),
                )
            },
            onFailure = { error ->
                ui.copy(
                    maintenanceBusy = false,
                    maintenanceSent = 0,
                    maintenanceTotal = 0,
                    toast = str("backup.exportFailed", "导出失败：{error}")
                        .replace("{error}", error.message ?: error.toString()),
                )
            },
        )
    }
}

/**
 * Downloads the chain of [name] concurrently, then applies its links to the
 * relay oldest first. The first link does the automatic backup and stops
 * the agents; the relay skips both for the rest.
 */
internal fun AppViewModel.startChainRestore(config: WebDavConfig, name: String, folder: String = ""): Boolean {
    if (ui.maintenanceBusy) {
        ui = ui.copy(toast = str("backup.busy", "已有备份任务在进行"))
        return false
    }
    if (!client.connected.value || !ui.backupRemote) {
        ui = ui.copy(
            toast = str(
                "backup.needRelay",
                "需要新版 relay 才能导出备份：重装 Termux 组件后重启 relay",
            ),
        )
        return false
    }
    AppLog.event(
        "backup",
        "chain restore start $name folder=${folder.ifBlank { "main" }} dir=${config.dir}",
    )
    ui = ui.copy(
        maintenanceBusy = true,
        maintenanceLabel = str("backup.importing", "正在恢复备份…"),
        maintenanceSent = 0,
        maintenanceTotal = 0,
        webdavBusy = false,
        webdavMessage = str("webdav.downloading", "正在下载 {name}…")
            .replace("{name}", name),
        webdavMessageError = false,
    )
    viewModelScope.launch {
        var lastUi = 0L
        val result = runCatching {
            withContext(Dispatchers.IO) {
                WebDavBackupFlow.restore(
                    client,
                    config,
                    name,
                    getApplication<Application>().cacheDir,
                    folder = folder,
                ) { _, done, total ->
                    val now = System.currentTimeMillis()
                    if (now - lastUi > 400) {
                        lastUi = now
                        viewModelScope.launch {
                            ui = ui.copy(
                                maintenanceSent = done,
                                maintenanceTotal = total,
                            )
                        }
                    }
                }
            }
        }
        ui = ui.copy(webdavMessage = "")
        finishRestore(result)
    }
    return true
}

/** Shared post-restore state handling for local files and WebDAV chains. */
internal fun AppViewModel.finishRestore(result: Result<Restored>) {
    AppLog.event(
        "backup",
        "restore ${if (result.isSuccess) "ok" else "failed: " +
            (result.exceptionOrNull()?.message ?: "?")}",
    )
    result.fold(
        onSuccess = { done ->
            val warning = done.warning
            val fixed = done.settingsFixed
            val base = str(
                "backup.imported",
                "已恢复 {entries} 个文件；原数据备份在 {backup}",
            )
                .replace("{entries}", done.entries.toString())
                .replace(
                    "{backup}",
                    done.backup.ifBlank { "~/.pig/backups" },
                )
            val extra = when {
                warning.isNotBlank() -> "\n$warning"
                fixed > 0 -> str(
                    "backup.importedFixed",
                    "；已自动移除 {n} 个冲突的扩展配置（保留 relay 内置副本）",
                ).replace("{n}", fixed.toString())
                else -> ""
            }
            ui = ui.copy(
                maintenanceBusy = false,
                maintenanceSent = 0,
                maintenanceTotal = 0,
                toast = base + extra,
            )
            // The relay stopped its pig processes; a fresh connection
            // loads the restored settings, models and UI pack.
            client.close()
            client.connect()
        },
        onFailure = { error ->
            ui = ui.copy(
                maintenanceBusy = false,
                maintenanceSent = 0,
                maintenanceTotal = 0,
                toast = str("backup.importFailed", "恢复失败：{error}")
                    .replace("{error}", error.message ?: error.toString()) +
                    str(
                        "backup.importFailedHint",
                        "\n若已开始应用，原数据备份在 ~/.pig/backups",
                    ),
            )
            // RelayClient closes the socket on a failed restore so the
            // relay abandons its busy transfer; bring the transcript
            // connection back instead of leaving the app offline.
            if (!client.connected.value) reconnect()
        },
    )
}

// ---- WebDAV backup ---------------------------------------------------

/**
 * Feedback that also shows above a dialog: the snackbar lives in the
 * activity window, so a message raised while settings is open is dimmed
 * behind it and looks like nothing happened.
 */
internal fun AppViewModel.bubble(text: String) {
    runCatching {
        android.widget.Toast.makeText(getApplication(), text, android.widget.Toast.LENGTH_LONG)
            .show()
    }
}

/** Scheme + host + port only: no credentials, no path, no query. */
internal fun AppViewModel.webDavTarget(config: WebDavConfig): String = runCatching {
    val url = java.net.URL(config.url.trim())
    val port = if (url.port > 0) ":${url.port}" else ""
    "${url.protocol}://${url.host}$port"
}.getOrDefault("<invalid url>")

internal fun AppViewModel.webDavRun(block: suspend () -> String) {
    if (ui.webdavBusy) {
        AppLog.event("webdav", "run skipped: busy")
        return
    }
    ui = ui.copy(
        webdavBusy = true,
        webdavMessage = str("webdav.busy", "处理中…"),
        webdavMessageError = false,
    )
    viewModelScope.launch {
        val result = runCatching { withContext(Dispatchers.IO) { block() } }
        AppLog.event(
            "webdav",
            result.fold(
                onSuccess = { "ok: $it" },
                onFailure = { "failed: ${it.javaClass.simpleName}: ${it.message}" },
            ),
        )
        ui = result.fold(
            onSuccess = {
                ui.copy(webdavBusy = false, webdavMessage = it, webdavMessageError = false)
            },
            onFailure = {
                ui.copy(
                    webdavBusy = false,
                    webdavMessage = it.message ?: it.toString(),
                    webdavMessageError = true,
                )
            },
        )
    }
}

internal fun AppViewModel.formatSize(bytes: Long): String = when {
    bytes >= 1L shl 30 ->
        "%.1f".format(bytes / (1L shl 30).toFloat()).removeSuffix(".0") + " GB"
    bytes >= 1L shl 20 ->
        "%.1f".format(bytes / (1L shl 20).toFloat()).removeSuffix(".0") + " MB"
    bytes >= 1024 -> "${bytes / 1024} KB"
    else -> "$bytes B"
}

internal fun AppViewModel.providerEntry(
    draft: ProviderInfo,
    apiKey: String,
    clearKey: Boolean,
    all: List<ProviderModel>,
    selected: List<ProviderModel>,
    includeCache: Boolean,
): JSONObject {
    val entry = JSONObject()
        .put("id", draft.id.trim().lowercase())
        .put("name", draft.name.trim())
        .put("baseUrl", draft.baseUrl.trim())
        .put("api", draft.api.ifBlank { "openai-completions" })
        .put("modelsUrl", draft.modelsUrl.trim())
        .put("auto", draft.auto)
        .put("models", providerModelsJson(if (draft.auto) all else selected))
    if (apiKey.isNotBlank()) entry.put("apiKey", apiKey)
    if (clearKey) entry.put("clearKey", true)
    if (includeCache) entry.put("cacheModels", providerModelsJson(all))
    return entry
}

internal fun AppViewModel.providerModelsJson(models: List<ProviderModel>): JSONArray {
    val array = JSONArray()
    models.forEach { model ->
        val item = JSONObject()
            .put("id", model.id)
            .put("name", model.name.ifBlank { model.id })
        // 0 means "unknown". Writing it makes pig treat the model as
        // zero-sized and truncate every reply after one token, so omit
        // the field and let relay/pig fill in their defaults.
        if (model.contextWindow > 0) item.put("contextWindow", model.contextWindow)
        if (model.maxTokens > 0) item.put("maxTokens", model.maxTokens)
        array.put(item)
    }
    return array
}

internal fun AppViewModel.parseProviderModels(array: JSONArray?): List<ProviderModel> {
    if (array == null) return emptyList()
    val out = mutableListOf<ProviderModel>()
    for (i in 0 until array.length()) {
        val item = array.optJSONObject(i) ?: continue
        val id = item.optString("id").ifBlank { item.optString("name") }
        if (id.isBlank()) continue
        out += ProviderModel(
            id = id,
            name = item.optString("name").ifBlank { id },
            contextWindow = item.optInt("contextWindow"),
            maxTokens = item.optInt("maxTokens"),
        )
    }
    return out
}

internal fun AppViewModel.parseProvider(json: JSONObject): ProviderInfo = ProviderInfo(
    id = json.optString("id"),
    name = json.optString("name").ifBlank { json.optString("id") },
    baseUrl = json.optString("baseUrl"),
    api = json.optString("api").ifBlank { "openai-completions" },
    hasKey = json.optBoolean("hasKey"),
    auto = json.optBoolean("auto", true),
    modelsUrl = json.optString("modelsUrl"),
    models = parseProviderModels(json.optJSONArray("models")),
    cachedModels = parseProviderModels(json.optJSONArray("cachedModels")),
    fetchedAt = json.optLong("fetchedAt"),
)

internal fun AppViewModel.modelInfo(json: JSONObject): ModelInfo {
    val input = json.optJSONArray("input")
    val images = input != null && (0 until input.length()).any { input.optString(it) == "image" }
    val id = json.optString("id")
    // PiG 0.7+ lists OpenRouter's :nitro/:floor routing variants next to
    // the base model. Only those two suffixes are variants: Ollama model
    // ids legitimately contain a colon (qwen2.5-coder:7b).
    val variant = when {
        id.endsWith(":nitro") -> "nitro"
        id.endsWith(":floor") -> "floor"
        else -> ""
    }
    return ModelInfo(
        provider = json.optString("provider"),
        id = id,
        name = json.optString("name", id),
        contextWindow = json.optInt("contextWindow", 0),
        maxTokens = json.optInt("maxTokens", 0),
        reasoning = json.optBoolean("reasoning", false),
        images = images,
        variant = variant,
    )
}
