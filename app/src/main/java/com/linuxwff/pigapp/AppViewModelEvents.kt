package com.linuxwff.pigapp

import android.util.Log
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

/**
 * Termux's answer to a RUN_COMMAND. The only actionable failure on a fresh
 * install is `allow-external-apps=false`: Termux refuses before exec, so the
 * app used to keep retrying without ever telling the user why.
 */
internal fun AppViewModel.handleRunCommandOutcome(outcome: RunCommandOutcome) {
    AppLog.event(
        "termux",
        "runcommand kind=${outcome.kind} exit=${outcome.exitCode} " +
            "err=${outcome.errmsg.take(300)} stderr=${outcome.stderr.take(300)}",
    )
    if (outcome.blockedByTermux) {
        runBlockedByTermux = true
        autoReconnectJob?.cancel()
        autoReconnectJob = null
        ui = ui.copy(
            connected = false,
            installRunning = false,
            // A refused RUN_COMMAND never produces the kind-specific
            // outcome below, so an in-flight backup/uninstall would keep
            // this flag (and its banner) forever.
            maintenanceBusy = false,
            maintenanceSent = 0,
            maintenanceTotal = 0,
            termuxBlocked = true,
            setup = true,
            error = str(
                "error.externalAppsBlocked",
                "Termux 拦截了后台命令：需要先在 Termux 里执行一次安装命令",
            ),
            setupHint = str(
                "setup.blockedHint",
                "Termux 的 allow-external-apps 还没开启，后台命令会被拒绝。" +
                    "点「复制命令」→「打开 Termux」→ 粘贴回车；装好回到这里会自动连接。",
            ),
        )
        return
    }
    when (outcome.kind) {
        RunCommandReceiver.KIND_BOOTSTRAP -> {
            ui = ui.copy(termuxBlocked = false)
            if (outcome.failed) {
                relayUpdatePending = false
                ui = ui.copy(
                    installRunning = false,
                    setup = true,
                    setupHint = outcome.summary().ifBlank {
                        str("setup.installFailed", "安装命令失败，请到 Termux 里看输出")
                    },
                )
            } else {
                ui = ui.copy(
                    installRunning = false,
                    installStep = 0,
                    installTotal = 0,
                    toast = str("toast.installDone", "Termux 安装完成，正在连接…"),
                )
                if (relayUpdatePending) {
                    // The script already compiled the extensions with
                    // `--prepare`; replace the old relay process so the app
                    // talks to the matching version.
                    relayUpdatePending = false
                    restartRelay()
                } else {
                    reconnect()
                }
            }
        }
        RunCommandReceiver.KIND_RELAY, RunCommandReceiver.KIND_RESTART -> {
            // Pig ran, so the Termux switch is on (possibly just enabled).
            ui = ui.copy(termuxBlocked = false)
            // While the installer is still running the binary legitimately
            // does not exist yet: keep the progress bar, not an error.
            if (outcome.missingBinary && !ui.installRunning) {
                ui = ui.copy(
                    installRunning = false,
                    setup = true,
                    setupHint = str(
                        "setup.relayMissing",
                        "Termux 里还没有 pig-relay：先跑一次安装命令。",
                    ),
                )
            }
            // Any other failure here is expected while the install is still
            // running; the dialog already explains what to do.
        }
        RunCommandReceiver.KIND_UNINSTALL -> {
            ui = ui.copy(
                maintenanceBusy = false,
                maintenanceSent = 0,
                maintenanceTotal = 0,
            )
            if (outcome.failed) {
                ui = ui.copy(
                    toast = str("backup.uninstallFailed", "卸载失败：{error}")
                        .replace(
                            "{error}",
                            outcome.summary().ifBlank { "unknown error" },
                        ),
                )
                // The binaries are still there: let the normal reconnect
                // path bring the relay back.
                reconnect()
            } else {
                val backup = outcome.stdout.lineSequence()
                    .map { it.trim() }
                    .firstOrNull { it.startsWith("backup=") }
                    ?.removePrefix("backup=")
                    ?.takeIf { it.isNotBlank() }
                AppLog.event(
                    "termux",
                    "uninstall done purge=$uninstallPurge backup=${backup ?: "none"}",
                )
                val deleted = when {
                    !uninstallPurge -> ""
                    backup != null -> I18n.t("uninstall.deletedWithBackup", "，~/.pig 已删除（备份：{name}）")
                        .replace("{name}", backup.substringAfterLast('/'))
                    else -> I18n.t("uninstall.deletedData", "，并删除了 ~/.pig 数据")
                }
                ui = ui.copy(
                    connected = false,
                    setup = true,
                    setupHint = str(
                        "setup.uninstalled",
                        "已从 Termux 卸载 pig 与 pig-relay{data}。" +
                            "要重新安装：点「复制命令」或「一键安装」。",
                    ).replace("{data}", deleted),
                    toast = if (backup != null) {
                        str("toast.uninstalledBackup", "已卸载；数据备份在 {name}")
                            .replace("{name}", backup.substringAfterLast('/'))
                    } else {
                        str("toast.uninstalled", "已卸载 pig 与 pig-relay")
                    },
                )
            }
        }
    }
}

internal fun AppViewModel.handle(event: JSONObject) {
    // Any frame proves the socket is alive, not just a pong. Streaming used
    // to leave lastPongAt behind whenever a pong raced a large frame.
    lastPongAt = System.currentTimeMillis()
    when (val type = event.optString("type")) {
        "ui_view" -> {
            handleUiViewEvent(event)
            return
        }
        "ui_view_gap" -> {
            handleUiViewGap(event)
            return
        }
        "relay_safe_mode_ok" -> {
            ui = ui.copy(safeMode = event.optString("mode"))
        }
        "relay_hello" -> {
            // A relay from before 1.1.34 has no backup frames; hide the
            // buttons instead of letting them fail with "unknown frame".
            var backupRemote = false
            var providerRemote = false
            var installStatusRemote = false
            var archiveRemote = false
            var extImportRemote = false
            var marketRemote = false
            var historyBeforeRemote = false
            var supportsBackends = false
            event.optJSONArray("features")?.let { features ->
                for (i in 0 until features.length()) {
                    when (features.optString(i)) {
                        "backup" -> backupRemote = true
                        "providers" -> providerRemote = true
                        "install" -> installStatusRemote = true
                        "archive" -> archiveRemote = true
                        "ext_import" -> extImportRemote = true
                        "market" -> marketRemote = true
                        "history_before" -> historyBeforeRemote = true
                        "backends" -> supportsBackends = true
                    }
                }
            }
            val backends = parseBackends(event.optJSONArray("backends"))
            val activeBackend = event.optString("activeBackend")
                .ifBlank { ui.activeBackend.ifBlank { "pig" } }
            val busyBackends = event.optJSONArray("busyBackends").stringValues().toSet()
            historyCursorRemote = historyBeforeRemote
            resetImageRequests()
            lastImageRepairAt = 0L
            // A new relay sends `relay_install` before this hello. While
            // the installer is running the setup dialog has to stay open;
            // an old relay cannot report stages, so its hello closes it.
            val stillInstalling = installStatusRemote &&
                event.optBoolean("installing", ui.installRunning)
            val relayVersion = event.optString("version").trim()
            val versionCompare = if (versionChecksEnabled) {
                compareVersionNames(relayVersion, appVersion)
            } else {
                null
            }
            // No `version` at all means a relay from before 1.1.27: it is
            // certainly older than this app. A `dev-...` relay is not
            // comparable and gets no nag.
            val relayOutdated = versionChecksEnabled &&
                (versionCompare?.let { it < 0 } ?: relayVersion.isBlank())
            val relayAhead = versionCompare != null && versionCompare > 0
            ui = ui.copy(
                error = null,
                setup = stillInstalling,
                setupHint = if (stillInstalling) ui.setupHint else null,
                installRunning = stillInstalling,
                termuxBlocked = false,
                backupRemote = backupRemote,
                providerRemote = providerRemote,
                installStatusRemote = installStatusRemote,
                archiveRemote = archiveRemote,
                extImportRemote = extImportRemote,
                marketRemote = marketRemote,
                supportsBackends = supportsBackends,
                backends = backends,
                activeBackend = activeBackend,
                defaultModel = defaultModelForBackend(activeBackend),
                busyBackends = busyBackends,
                status = if (ui.status == "switching") "" else ui.status,
                relayVersion = relayVersion,
                pigVersion = event.optString("pigVersion").trim(),
                pigPiVersion = event.optString("pigPiVersion").trim(),
                pigCompatVersion = event.optString("pigCompatVersion").trim(),
                safeMode = event.optString("safeMode"),
                relayOutdated = relayOutdated,
                relayAhead = relayAhead,
                modelsLoaded = false,
            )
            when {
                relayOutdated && lastRelayWarnedVersion != relayVersion -> {
                    lastRelayWarnedVersion = relayVersion
                    ui = ui.copy(
                        toast = str(
                            "relay.outdatedToast",
                            "relay {relay} 比 App {app} 旧：到设置 → 连接点「更新 relay」",
                        )
                            .replace(
                                "{relay}",
                                relayVersion.ifBlank {
                                    str("relay.oldUnknown", "（旧版）")
                                },
                            )
                            .replace("{app}", appVersion),
                    )
                }
                relayAhead && lastRelayWarnedVersion != relayVersion -> {
                    lastRelayWarnedVersion = relayVersion
                    ui = ui.copy(
                        toast = str(
                            "relay.aheadToast",
                            "relay {relay} 比 App {app} 新：建议更新 App（不会降级 relay）",
                        ).replace("{relay}", relayVersion)
                            .replace("{app}", appVersion),
                    )
                }
                !relayOutdated && !relayAhead -> {
                    // Matched (or a dev build): the update is settled.
                    lastRelayWarnedVersion = null
                    relayUpdatePending = false
                }
            }
            warnedMissingExtensions = ""
            warnedIncompleteRelayPack = false
            // A new socket is a new carrier connection: start from no
            // attachment and let the host send every current mount.
            resetExtensionViews()
            requestViewAttach(120)
            AppLog.event(
                "vm",
                "relay hello: protocol=${event.optString("protocol")} " +
                    "version=${event.optString("version")} " +
                    "cwd=${event.optString("cwd")} ui=${event.optString("uiDir")} " +
                    "pigPid=${event.optInt("pigPid")} " +
                    "backup=$backupRemote install=$installStatusRemote",
            )
            lastPongAt = System.currentTimeMillis()
            restoreChecked = false
            restorePending = false
            desiredSessionPath = null
            // A freshly restarted relay has no session attached yet, so it
            // answers get_messages with an empty history. Wait for
            // get_state to settle the session (and restore it if needed)
            // before asking for messages, otherwise that empty answer
            // would wipe the transcript we are showing.
            needsHistory = true
            historyHealTried = false
            // A reconnect must not re-download the history window the
            // reader had pulled open before the socket dropped; a cached
            // transcript restores its own page size below.
            historyWindow = HISTORY_PAGE
            historyLoadedStart = 0
            historyLoadedEnd = 0
            lastMessagesBefore = null
            historyTotal = 0
            restartInFlight = false
            // A reconnect may have swallowed the `new_session` frame: the
            // relay is then still attached to the previous session, and
            // flushing now would deliver the queued prompt and the pending
            // session settings there. Nothing has been sent yet, so the new
            // conversation is still empty - asking for it again cannot lose
            // anything. The get_state reply handler flushes once it has
            // confirmed the runtime actually changed (see settledNow).
            if (awaitingNewSession) {
                newSessionAt = System.currentTimeMillis()
                client.send(
                    JSONObject()
                        .put("type", "new_session")
                        .put("backend", activeBackend),
                )
            } else {
                flushPendingPrompts()
                flushSessionSettings()
            }
            clearLive()
            resetTurnStats()
            ui = ui.copy(
                streamingId = null,
                pendingMessages = 0,
                // Nothing on screen yet: say we are reading it rather than
                // showing the "no messages" empty state.
                historyLoading = messages.isEmpty(),
            )
            pendingToolPartials.clear()
            pendingRunningTools.clear()
            // The relay may have kept the previous pig alive (mid-turn
            // reconnect). Ask it what it is doing before switching sessions.
            requestState()
            requestStats()
            requestSessions()
            requestRelaySettings()
            refreshCommands(true)
            refreshDataSources("connect")
            client.send(JSONObject().put("type", "relay_ui"))
        }
        "relay_pong" -> lastPongAt = System.currentTimeMillis()
        "relay_backends" -> {
            val list = parseBackends(event.optJSONArray("backends"))
            val active = event.optString("activeBackend")
                .ifBlank { ui.activeBackend.ifBlank { "pig" } }
            val busySet = event.optJSONArray("busyBackends").stringValues().toSet()
            ui = ui.copy(
                supportsBackends = true,
                backends = if (list.isNotEmpty()) list else ui.backends,
                activeBackend = active,
                defaultModel = defaultModelForBackend(active),
                busyBackends = busySet,
            )
        }
        "relay_backend_init" -> {
            val backend = event.optString("backend", "agy").lowercase()
            if (backend == "agy") {
                val action = event.optString("action", "status")
                val err = event.optString("error").trim()
                val statusObj = event.optJSONObject("status")
                val parsed = statusObj?.let { parseAgyInitStatus(it) }
                ui = ui.copy(
                    agyInit = parsed ?: ui.agyInit,
                    agyInitBusy = false,
                    agyInitError = err.takeIf { it.isNotBlank() },
                    toast = when {
                        err.isNotBlank() && action != "status" -> err
                        action == "init" && parsed?.signedIn == true ->
                            str("backend.agyInitDone", "AGY 初始化完成")
                        action == "update" ->
                            str("backend.agyUpdateDone", "AGY 更新检查完成")
                        else -> ui.toast
                    },
                )
                if (action == "init" || action == "update") {
                    refreshBackends()
                    if (parsed?.signedIn == true) {
                        requestSessions(force = true)
                        requestAgyUsage(force = false)
                    }
                }
            }
        }
        "relay_dsh_config" -> {
            val action = event.optString("action", "status")
            val ok = event.optBoolean("ok", true)
            val msg = event.optString("message").trim()
            val err = event.optString("error").trim()
            val parsed = event.optJSONObject("config")?.let { parseDshConfigState(it) }
            val fetched = mutableListOf<String>()
            event.optJSONArray("models")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val m = arr.optString(i).trim()
                    if (m.isNotEmpty()) fetched += m
                }
            }
            val updatedFetch = action == "fetch_models" && ok
            ui = ui.copy(
                dshConfig = parsed ?: ui.dshConfig,
                dshConfigBusy = false,
                dshConfigError = if (!ok && err.isNotBlank()) err else null,
                dshFetchedModels = if (updatedFetch) fetched else ui.dshFetchedModels,
                dshFetchedModelsEpoch = if (updatedFetch) ui.dshFetchedModelsEpoch + 1 else ui.dshFetchedModelsEpoch,
                toast = when {
                    !ok && err.isNotBlank() -> err
                    action != "status" && msg.isNotBlank() -> msg
                    else -> ui.toast
                },
            )
            if (ok && action !in setOf("status", "fetch_models", "save_agents_md")) {
                refreshBackends()
                if (ui.activeBackend == "dsh") {
                    requestModels()
                }
            }
        }
        "relay_backend_usage" -> {
            val backend = event.optString("backend", "agy").lowercase()
            if (backend == "agy") {
                val err = event.optString("error").trim()
                val usageObj = event.optJSONObject("usage")
                if (err.isNotBlank() && usageObj == null) {
                    ui = ui.copy(
                        agyUsageLoading = false,
                        agyUsageError = err,
                    )
                } else {
                    val parsed = usageObj?.let { parseAgyUsage(it) }
                    ui = ui.copy(
                        agyUsage = parsed ?: ui.agyUsage,
                        agyUsageLoading = false,
                        agyUsageError = err.takeIf { it.isNotBlank() },
                    )
                }
            }
        }
        "relay_backend_selected" -> {
            val list = parseBackends(event.optJSONArray("backends"))
            val active = event.optString("activeBackend")
                .ifBlank { event.optString("backend", ui.activeBackend) }
                .ifBlank { "pig" }
            val sessionPath = event.optString("sessionPath")
            val isBusy = event.optBoolean("busy", false)
            val busySet = event.optJSONArray("busyBackends").stringValues().toSet()
            if (sessionPath.isNotBlank()) {
                desiredSessionPath = sessionPath
                prefs.edit().putString("lastSessionFile", sessionPath).apply()
            }
            ui = ui.copy(
                supportsBackends = true,
                backends = if (list.isNotEmpty()) list else ui.backends,
                activeBackend = active,
                defaultModel = defaultModelForBackend(active),
                busyBackends = busySet,
                sessionFile = sessionPath,
                busy = isBusy,
                status = "",
                historyLoading = sessionPath.isNotBlank() && messages.isEmpty(),
                draftEpoch = ui.draftEpoch + 1,
            )
            requestState()
            if (sessionPath.isNotBlank()) {
                requestMessages()
            }
            requestModels()
            requestSessions()
            requestStats()
            refreshCommands(true)
        }
        "relay_session_done" -> {
            val backend = event.optString("backend").trim().lowercase()
            val sessionPath = event.optString("sessionPath")
            val summary = event.optString("preview").trim()
            val busySet = event.optJSONArray("busyBackends").stringValues().toSet()
            ui = ui.copy(busyBackends = busySet)
            if (ui.notifyDone) {
                val agentLabel = when (backend) {
                    "agy" -> "AGY"
                    "dsh" -> "DSH"
                    else -> "PiG"
                }
                val sessionTitle = ui.sessions.firstOrNull { it.path == sessionPath }?.name
                    ?.takeIf { it.isNotBlank() }
                    ?: agentLabel
                val body = preview(summary).ifBlank {
                    str("notification.doneFallback", "本轮回复已完成")
                }
                if (!foreground) {
                    notifications.notify(
                        SessionNotifications.Kind.DONE,
                        sessionPath.ifBlank { backend.ifBlank { "pig" } },
                        str("notification.done", "回复完成") + " · " + sessionTitle,
                        body,
                    )
                } else if (sessionPath.isBlank() || sessionPath != ui.sessionFile) {
                    ui = ui.copy(
                        toast = "$agentLabel ${str("notification.done", "回复完成")}：$body",
                    )
                }
            }
            requestSessions()
        }
        "relay_resume" -> handleResumeEvent(event)
        "relay_tool" -> handleRelayTool(event)
        "relay_client_error" -> {
            val message = event.optString("message")
            ui = ui.copy(
                error = message,
                setup = true,
                setupHint = message,
                historyLoading = false,
                historyLoadingOlder = false,
            )
        }
        "relay_error" -> {
            val message = event.optString("message", "relay error")
            // A bad token is recovered silently below; don't notify.
            if (ui.notifyError && !message.startsWith("unknown relay frame") &&
                !message.contains("bad token")
            ) {
                notifySession(
                    SessionNotifications.Kind.ERROR,
                    str("notification.error", "出错了") + " · " + sessionLabel(),
                    preview(message),
                )
            }
            if (message.contains("relay_restart")) {
                restartInFlight = false
                ui = ui.copy(status = "")
                appendNotice(
                    str("toast.restartUnsupported", "relay 版本过旧，无法重启 pig；上下文长度在重启后生效"),
                )
            } else if (message.contains("relay_settings")) {
                // Relay older than the settings frame: keep the tuning
                // section read-only instead of surfacing a connection error.
                ui = ui.copy(settingsRemote = false)
            } else if (message.contains("relay_model_override")) {
                // Older relay: the pin stays display-only; say so once, in
                // the transcript.
                appendNotice(str("toast.contextWindowLocalOnly", "relay 版本过旧，上下文长度仅在本机生效"))
            } else if (message.contains("relay_provider")) {
                // Older relay: the native manager cannot read or write the
                // provider file; keep the hint visible in the manager.
                ui = ui.copy(
                    providerRemote = false,
                    providerBusy = false,
                    providerMessage = str(
                        "provider.needRelay",
                        "需要新版 relay 才能管理供应商：重装 Termux 组件后重启 relay",
                    ),
                    providerMessageError = true,
                )
            } else if (message.contains("relay_backend_init")) {
                ui = ui.copy(
                    agyInitBusy = false,
                    agyInitError = str(
                        "backend.initNeedRelay",
                        "需要新版 relay 才能执行 AGY 初始化，请更新并重启 relay",
                    ),
                )
            } else if (message.contains("relay_dsh_config")) {
                ui = ui.copy(
                    dshConfigBusy = false,
                    dshConfigError = str(
                        "backend.dshConfigNeedRelay",
                        "需要新版 relay 才能管理 DSH 配置，请更新并重启 relay",
                    ),
                )
            } else if (message.contains("relay_backend_usage")) {
                ui = ui.copy(
                    agyUsageLoading = false,
                    agyUsageError = str(
                        "backend.usageNeedRelay",
                        "需要新版 relay 才能查询 AGY 用量，请更新并重启 relay",
                    ),
                )
            } else if (message.contains("bad token")) {
                recoverFromBadToken()
            } else {
                // Not every relay_error means "the backend is missing":
                // a failed get_available_models after a session switch used
                // to open the setup dialog with a misleading hint.
                val backend = !ui.connected ||
                    message.contains("install", ignoreCase = true) ||
                    message.contains("cannot start pig", ignoreCase = true)
                ui = ui.copy(
                    error = message,
                    setup = backend,
                    setupHint = if (backend) message else null,
                    status = if (ui.status == "switching") "" else ui.status,
                    historyLoading = false,
                    historyLoadingOlder = false,
                )
            }
        }
        "relay_exit" -> {
            val code = event.optInt("code")
            val reason = event.optString("reason").ifBlank {
                val tail = event.optJSONArray("stderr")
                if (tail != null && tail.length() > 0) {
                    tail.optString(tail.length() - 1)
                } else {
                    ""
                }
            }
            AppLog.event("relay", "pig exit code=$code reason=$reason")
            // pig 0.7+ exits 143 on SIGTERM and can exit 0 on its own when
            // an extension calls ctx.shutdown(). Reconnecting after a
            // requested shutdown would immediately spawn pig again (and
            // loop if the extension asks again), and the red "exited" error
            // makes a clean stop look like a crash.
            val requestedStop = code == 0
            val exitText = if (requestedStop) {
                str("notice.pigStopped", "pig 已停止")
            } else if (code == 143 || code == 129) {
                str("notice.pigTerminated", "pig 已停止（code {code}），正在重连…")
                    .replace("{code}", code.toString())
            } else {
                str("error.relayExited", "pig 已退出（code {code}），正在重连…")
                    .replace("{code}", code.toString())
            } +
                if (reason.isBlank()) "" else "\n$reason"
            ui = ui.copy(
                busy = false,
                status = "",
                error = if (requestedStop) null else exitText,
                toast = if (requestedStop) exitText else ui.toast,
                streamingId = null,
                pendingMessages = 0,
                historyLoading = false,
                historyLoadingOlder = false,
            )
            lastPongAt = 0
            clearLive()
            pendingToolPartials.clear()
            resetExtensionViews()
            client.close()
            if (!requestedStop) {
                if (foreground) {
                    startAutoReconnect()
                } else if (ui.keepAlive) {
                    // The keep-alive service exists to stay attached while the
                    // app is away: without this a pig crash in the background
                    // left the session silently dead until the next onResume.
                    client.connect()
                }
            }
        }
        "relay_image_data" -> handleImageData(event)
        "relay_log" -> handleRelayLog(
            event.optString("source", "relay"),
            event.optString("level", "info"),
            event.optString("message"),
            replay = false,
        )
        "relay_logs" -> {
            // Buffered lines the relay produced before this client connected
            // (a failed extension build, a pig crash at startup).
            val lines = event.optJSONArray("lines") ?: JSONArray()
            var lastError: JSONObject? = null
            for (index in 0 until lines.length()) {
                val line = lines.optJSONObject(index) ?: continue
                if (line.optString("level") == "error") lastError = line
                handleRelayLog(
                    line.optString("source", "relay"),
                    line.optString("level", "info"),
                    line.optString("message"),
                    replay = true,
                )
            }
            // One toast for the newest failure, not one per replayed line.
            lastError?.let {
                toastRelayError(it.optString("source", "relay"), it.optString("message"))
            }
        }
        "relay_install" -> {
            val state = event.optString("state")
            val step = event.optInt("step")
            val total = event.optInt("total")
            val message = event.optString("message")
            when (state) {
                "running" -> ui = ui.copy(
                    installRunning = true,
                    setup = true,
                    installStep = step,
                    installTotal = total,
                    installMessage = message,
                    setupHint = null,
                )
                "done" -> {
                    ui = ui.copy(
                        installRunning = false,
                        setup = false,
                        setupHint = null,
                        installStep = if (total > 0) total else step,
                        installTotal = total,
                        installMessage = message,
                    )
                    // Agent RPCs sent during the install were dropped by
                    // the gate; ask again now that pig may start.
                    requestState()
                    viewAttachRetries = 0
                    requestViewAttach(300)
                    requestStats()
                    requestSessions()
                    requestModels()
                    refreshCommands(true)
                    AppLog.event("install", "relay reports done ($step/$total)")
                }
                "error" -> {
                    val text = message.ifBlank {
                        str("setup.installFailed", "安装命令失败，请到 Termux 里看输出")
                    }
                    ui = ui.copy(
                        installRunning = false,
                        installStep = step,
                        installTotal = total,
                        installMessage = message,
                        setup = true,
                        setupHint = text,
                        error = text,
                        toast = text,
                    )
                    AppLog.event("install", "relay reports error: $text")
                }
            }
        }
        "relay_ui_pack" -> handleUiPack(event)
        "relay_settings" -> {
            val settings = event.optJSONObject("settings") ?: JSONObject()
            val compaction = settings.optJSONObject("compaction") ?: JSONObject()
            val retry = settings.optJSONObject("retry") ?: JSONObject()
            ui = ui.copy(
                settingsRemote = true,
                compactionReserveTokens = compaction.optInt("reserveTokens", 0),
                compactionKeepRecentTokens = compaction.optInt("keepRecentTokens", 0),
                // PiG 0.8 turned cache warming on by default ("idle");
                // an absent key means that, not "unset".
                cacheWarming = settings.optString("cacheWarming", "").ifBlank { "idle" },
                retryMaxRetries = retry.optInt("maxRetries", 0),
                hideThinkingBlock = settings.optBoolean("hideThinkingBlock", false),
            )
        }
        "relay_settings_error" -> {
            ui = ui.copy(
                settingsRemote = false,
                toast = str("toast.settingsUnsupported", "relay 版本过旧，无法读写 settings.json"),
            )
        }
        "relay_model_override" -> {
            // The optimistic toast from setContextWindow already covered it,
            // and the relay proved it understands the frame: retire any
            // "relay 版本过旧" notice left over from an older relay.
            resolveNotice(str("toast.contextWindowLocalOnly", "relay 版本过旧，上下文长度仅在本机生效"))
            applyPinLive()
        }
        "relay_model_cache_refreshed" -> {
            val fixed = event.optInt("fixed", 0)
            ui = ui.copy(
                providerBusy = false,
                toast = if (fixed > 0) {
                    str("provider.cacheRepaired", "已修复 {n} 个模型，正在重启 pig")
                        .replace("{n}", fixed.toString())
                } else {
                    str("provider.cacheAlreadyOk", "模型缓存已是最新，正在重启 pig")
                },
            )
            requestProviders()
            restartAgentNow()
        }
        "relay_restarted" -> {
            // Pig was restarted by us (or by the relay's own button): it now
            // reads models.json, so a pinned window is live. pid 0 means the
            // relay had no agent to replace — do not claim it applied.
            val pid = event.optInt("pid", 0)
            restartInFlight = false
            ui = ui.copy(
                status = "",
                busy = false,
                pendingAgentRestart = false,
                // The replaced process took its status lines with it.
                extensionStatuses = emptyMap(),
                toast = when {
                    providerRestartPending ->
                        str("provider.restarted", "已重启 pig，供应商配置已生效")
                    pid > 0 -> str("toast.agentRestarted", "已重启 pig，新的上下文长度生效")
                    else -> str("toast.restartIdle", "没有正在运行的 pig，下次启动时按新长度执行")
                },
            )
            requestState()
            requestStats()
            refreshCommands()
            // A provider save or a models.json edit also only becomes live
            // with this restart: refresh the list the picker shows.
            requestModels()
            resetExtensionViews(keepSessionKey = true)
            requestViewAttach(100)
            providerRestartPending = false
        }
        "relay_model_override_error" -> {
            val message = event.optString("message").takeIf { it.isNotBlank() }
                ?: str("toast.contextWindowLocalOnly", "relay 版本过旧，上下文长度仅在本机生效")
            // setContextWindow already showed an optimistic "已设为 …" toast;
            // replace it so the screen does not claim a pin the relay refused.
            ui = ui.copy(toast = message)
            appendNotice(message)
        }
        "relay_providers" -> {
            val list = mutableListOf<ProviderInfo>()
            event.optJSONArray("providers")?.let { array ->
                for (index in 0 until array.length()) {
                    array.optJSONObject(index)?.let { list += parseProvider(it) }
                }
            }
            val fileIds = mutableListOf<String>()
            event.optJSONArray("modelsProviders")?.let { array ->
                for (index in 0 until array.length()) {
                    fileIds += array.optString(index)
                }
            }
            ui = ui.copy(
                providers = list,
                providersModelsFile = fileIds,
                providersPath = event.optString("path"),
                providersLoading = false,
                providersOffline = event.optBoolean("offline"),
            )
        }
        "relay_provider_models" -> {
            val models = parseProviderModels(event.optJSONArray("models"))
            ui = ui.copy(
                providerBusy = false,
                providerModels = models,
                providerModelsFor = event.optString("provider"),
                providerModelsAt = event.optLong("fetchedAt"),
                providerMessage = str("provider.fetched", "已获取 {n} 个模型")
                    .replace("{n}", models.size.toString()),
                providerMessageError = false,
            )
            // The relay already wrote the refreshed list into the shared
            // cache. The running pig still answers from the registry it
            // loaded at start, so restart it when the ids actually changed.
            if (event.optBoolean("cacheUpdated")) {
                requestProviders()
                restartAgentNow()
            }
        }
        "relay_provider_saved" -> {
            val provider = event.optJSONObject("provider")?.let { parseProvider(it) }
            val warning = event.optString("warning")
            val next = ui.providers.filterNot { it.id == provider?.id } +
                listOfNotNull(provider)
            ui = ui.copy(
                providers = next.sortedBy { it.id },
                providerEpoch = ui.providerEpoch + 1,
                providerBusy = false,
                providerMessage = warning.ifBlank {
                    str("provider.saved", "已保存 {id}，重启 pig 后生效")
                        .replace("{id}", provider?.id ?: "")
                },
                providerMessageError = warning.isNotBlank(),
                toast = warning.ifBlank {
                    str("provider.savedToast", "供应商已保存，正在重启 pig…")
                },
            )
            AppLog.event("provider", "saved ${provider?.id} auto=${provider?.auto}")
            providerRestartPending = true
            restartAgentNow()
            requestProviders()
        }
        "relay_provider_deleted" -> {
            val id = event.optString("provider")
            ui = ui.copy(
                providers = ui.providers.filterNot { it.id == id },
                providerEpoch = ui.providerEpoch + 1,
                providerBusy = false,
                providerMessage = str("provider.deleted", "已删除 {id}，重启 pig 后生效")
                    .replace("{id}", id),
                providerMessageError = false,
                toast = str("provider.deletedToast", "已删除供应商 {id}")
                    .replace("{id}", id),
            )
            AppLog.event("provider", "deleted $id")
            providerRestartPending = true
            restartAgentNow()
            requestProviders()
        }
        "relay_provider_error" -> {
            val message = event.optString("message").ifBlank {
                str("provider.failed", "供应商操作失败")
            }
            // A refresh can fail transiently; saving retries the fetch and
            // the extension fetches again when pig restarts, so point the
            // user at the next step instead of dead-ending.
            val hint = if (event.optString("op") == "refresh") {
                str(
                    "provider.refreshHint",
                    "可以先保存：保存时会再抓一次，pig 启动后也会重试",
                )
            } else {
                ""
            }
            ui = ui.copy(
                providerBusy = false,
                providerMessage = if (hint.isBlank()) message else "$message\n$hint",
                providerMessageError = true,
                toast = message,
            )
            AppLog.event("provider", "error: ${event.optString("op")} $message")
        }
        "relay_sessions" -> handleSessions(event)
        "relay_ext_status" -> handleExtensionStatus(event)
        "relay_ext_changed" -> {
            val removed = event.optBoolean("removed", false)
            val autoDisabled = event.optBoolean("autoDisabled", false)
            val source = event.optString("source")
            AppLog.event(
                "ext",
                if (removed) "removed $source" else "toggled $source enabled=${event.optBoolean("enabled", true)}",
            )
            ui = ui.copy(
                toast = when {
                    removed -> str("toast.extRemoved", "已卸载 {name}").replace("{name}", source)
                    autoDisabled -> str("toast.extAutoDisabled", "已自动禁用 {name}：编译失败")
                        .replace("{name}", source)
                    else -> str("toast.extToggled", "已更新 {name}").replace("{name}", source)
                },
            )
            refreshExtensions(force = true)
            // pig only rebuilds its tool list on reload, so a toggle that is
            // not followed by one looks like it did nothing. An auto-disabled
            // package already restarted the agent on the relay side.
            if (!autoDisabled) reloadExtensions()
        }
        "relay_ext_error" -> {
            val message = event.optString("message")
            AppLog.event("ext", "error: $message")
            ui = ui.copy(extensionsError = message, toast = message)
        }
        "relay_market_index" -> {
            val array = event.optJSONArray("plugins") ?: JSONArray()
            val plugins = buildList {
                for (index in 0 until array.length()) {
                    val item = array.optJSONObject(index) ?: continue
                    val id = item.optString("id").trim()
                    val name = item.optString("name").trim()
                    val source = item.optString("source").trim()
                    if (id.isEmpty() || name.isEmpty() || source.isEmpty()) continue
                    val tags = mutableListOf<String>()
                    item.optJSONArray("tags")?.let { tagArray ->
                        for (t in 0 until tagArray.length()) {
                            tagArray.optString(t).takeIf { it.isNotBlank() }?.let(tags::add)
                        }
                    }
                    add(
                        MarketPlugin(
                            id = id,
                            name = name,
                            version = item.optString("version"),
                            description = item.optString("description"),
                            descriptionEn = item.optString("descriptionEn"),
                            source = source,
                            author = item.optString("author"),
                            homepage = item.optString("homepage"),
                            license = item.optString("license"),
                            tags = tags,
                        ),
                    )
                }
            }
            ui = ui.copy(
                marketPlugins = plugins,
                marketLoaded = true,
                marketLoading = false,
                marketError = null,
            )
        }
        "relay_market_error" -> {
            val message = event.optString("message").ifBlank {
                str("market.failed", "插件市场操作失败")
            }
            AppLog.event("market", "error: $message")
            ui = ui.copy(
                marketLoading = false,
                marketBusyPlugin = "",
                marketError = message,
                toast = message,
            )
        }
        "relay_market_done" -> {
            val action = event.optString("action")
            val name = event.optString("name").ifBlank { event.optString("plugin") }
            val version = event.optString("version")
            val message = when (action) {
                "uninstall" -> str("toast.marketUninstalled", "已卸载 {name}").replace("{name}", name)
                else -> {
                    val base = str("toast.marketInstalled", "已安装 {name}").replace("{name}", name)
                    if (version.isBlank()) base else "$base · v${version.trimStart('v')}"
                }
            }
            ui = ui.copy(
                marketBusyPlugin = "",
                marketError = null,
                toast = message,
            )
            refreshExtensions(force = true)
            if (action != "uninstall") reloadExtensions()
        }
        "relay_archived_sessions" -> {
            val array = event.optJSONArray("sessions") ?: JSONArray()
            val visited = prefs.getStringSet("visitedSessions", emptySet()) ?: emptySet()
            val list = buildList {
                for (index in 0 until array.length()) {
                    val item = array.optJSONObject(index) ?: continue
                    add(sessionInfo(item, visited))
                }
            }
            ui = ui.copy(archivedSessions = list)
        }
        "relay_session_archived" -> {
            val path = event.optString("path")
            val wasCurrent = path.isNotBlank() && path == ui.sessionFile
            if (wasCurrent) forgetSessionDraft(path)
            ui = ui.copy(
                sessions = ui.sessions.filterNot { it.path == path },
                toast = str("toast.archived", "会话已归档"),
            )
            loadArchivedSessions()
            requestSessions()
            if (wasCurrent) newSession()
        }
        "relay_session_restored" -> {
            ui = ui.copy(toast = str("toast.restoredFromArchive", "已恢复到会话列表"))
            loadArchivedSessions()
            requestSessions()
        }
        "relay_session_purged" -> {
            val path = event.optString("path")
            ui = ui.copy(
                archivedSessions = ui.archivedSessions.filterNot { it.path == path },
                toast = str("toast.purged", "归档已永久删除"),
            )
            loadArchivedSessions()
        }
        "relay_session_renamed" -> {
            val path = event.optString("path")
            val name = event.optString("name")
            ui = ui.copy(
                sessions = ui.sessions.map { if (it.path == path) it.copy(name = name) else it },
                toast = str("toast.renamed", "会话已重命名"),
            )
            requestSessions()
        }
        "relay_session_forked" -> {
            val newPath = event.optString("path")
            ui = ui.copy(toast = str("toast.forked", "已创建分叉会话"))
            requestSessions()
            if (newPath.isNotBlank()) doSwitch(newPath)
        }
        "relay_session_deleted" -> {
            val path = event.optString("path")
            val wasCurrent = path.isNotBlank() && path == ui.sessionFile
            if (savedSession() == path) prefs.edit().remove("lastSessionFile").apply()
            if (wasCurrent) forgetSessionDraft(path)
            ui = ui.copy(
                sessions = ui.sessions.filterNot { it.path == path },
                toast = str("toast.deleted", "会话已删除"),
            )
            requestSessions()
            if (wasCurrent) newSession()
        }
        "relay_session_error" -> {
            val message = event.optString("message", str("toast.sessionError", "会话操作失败"))
            AppLog.event("session", "relay_session_error: $message")
            ui = ui.copy(toast = message)
            // The list is stale in every case worth reporting (a delete or
            // rename that the relay refused).
            requestSessions()
        }
        "response" -> handleResponse(event)
        "queue_update" -> {
            // The only place pig reports *what* is queued (get_state has a
            // bare count), and the only way to tell steering from follow-up.
            val steering = event.optJSONArray("steering").stringValues()
            val followUp = event.optJSONArray("followUp").stringValues()
            // pig replies with text only; keep the bubble id of the message
            // we queued under that text so it can still be taken back.
            val previous = ui.queuedMessages
            // Two identical texts are legal (send the same thing twice);
            // without consumed each copy adopts the same bubble id and the
            // second one can no longer be removed from the transcript.
            val consumed = mutableSetOf<String>()
            fun adopt(kind: String, text: String): QueuedMessage {
                val known = previous.firstOrNull {
                    it.msgId.isNotBlank() && it.msgId !in consumed &&
                        (it.text == text || it.text.trim() == text.trim())
                }
                return if (known != null) {
                    consumed.add(known.msgId)
                    QueuedMessage(kind, text, known.msgId)
                } else {
                    QueuedMessage(kind, text)
                }
            }
            ui = ui.copy(
                queuedMessages = steering.map { adopt("steer", it) } +
                    followUp.map { adopt("followUp", it) },
                pendingMessages = steering.size + followUp.size,
            )
        }
        "agent_start" -> {
            if (awaitingNewSession) return
            beginTurnIfNeeded()
            val nextStatuses = ui.extensionStatuses.toMutableMap()
            nextStatuses.remove("model-speed")
            val planText = nextStatuses["plan"].orEmpty()
            if (planText.contains("已完成") || planText.contains("Done", ignoreCase = true)) {
                nextStatuses.remove("plan")
            }
            ui = ui.copy(
                busy = true,
                status = "thinking",
                turnStartedAt = System.currentTimeMillis(),
                extensionStatuses = nextStatuses,
            )
            // A just-started pig is when the model list becomes readable
            // again after the relay restarted without an agent.
            if (models.isEmpty()) requestModels()
            // A blank session with no pig attached earlier deferred its
            // view attachment; a fresh pig process has no attachment yet.
            if (viewAttachment == null && !viewAttachInFlight) {
                viewAttachRetries = 0
                requestViewAttach(80)
            }
        }
        "turn_start" -> {
            if (awaitingNewSession) return
            ui = ui.copy(status = "working")
        }
        "agent_end", "agent_settled" -> {
            if (awaitingNewSession) return
            // One line per turn: it says whether the bubble was still marked
            // streaming when the turn closed, which is what tells a dropped
            // message_end apart from a lost agent_end.
            AppLog.event(
                "stream",
                "$type streaming=${ui.streamingId ?: "-"} busy=${ui.busy}",
            )
            if (type == "agent_settled") finalizeTurnSummary()
            val liveSnapshot = liveBuffer.toString().trim()
            ui = ui.copy(
                busy = false,
                status = "",
                streamingId = null,
                turnStartedAt = 0L,
                pendingMessages = 0,
                queuedMessages = emptyList(),
            )
            clearLive()
            pendingToolPartials.clear()
            pendingRunningTools.clear()
            requestStats()
            refreshCommands()
            refreshDataSources("agent_end")
            flushPendingReload()
            if (type == "agent_settled" && !event.optBoolean("aborted", false) && ui.notifyDone) {
                val last = liveSnapshot.ifBlank {
                    messages.lastOrNull { it.role == Role.ASSISTANT }?.text.orEmpty()
                }
                val body = preview(last).ifBlank {
                    str("notification.doneFallback", "本轮回复已完成")
                }
                val agentTag = when (ui.activeBackend) {
                    "agy" -> "AGY"
                    "dsh" -> "DSH"
                    else -> ""
                }
                val title = buildString {
                    append(str("notification.done", "回复完成"))
                    if (agentTag.isNotBlank()) append(" · ").append(agentTag)
                    val label = sessionLabel()
                    if (label.isNotBlank()) append(" · ").append(label)
                }
                notifySession(
                    SessionNotifications.Kind.DONE,
                    title,
                    body,
                )
            }
            if (ui.pendingAgentRestart) {
                // Let pig finish flushing the session file before the relay
                // replaces the process.
                viewModelScope.launch {
                    delay(700)
                    if (ui.pendingAgentRestart) restartAgent()
                }
            }
        }
        "message_start" -> if (!awaitingNewSession) handleMessageStart(event.optJSONObject("message"))
        "message_update" -> if (!awaitingNewSession) handleMessageUpdate(event)
        "message_end" -> if (!awaitingNewSession) handleMessageEnd(event.optJSONObject("message"))
        "tool_execution_start" -> if (!awaitingNewSession) handleToolStart(event)
        "tool_execution_update" -> if (!awaitingNewSession) handleToolUpdate(event)
        "tool_execution_end" -> if (!awaitingNewSession) handleToolEnd(event)
        "extension_ui_request" -> handleUiRequest(event)
        "thinking_level_changed" -> {
            // pig also changes the level on its own (cycle_thinking_level,
            // extensions); without this the header keeps the old value.
            val level = event.optString("level")
            if (level.isNotBlank()) ui = ui.copy(thinkingLevel = level)
        }
        "mode_changed" -> {
            val mode = event.optString("mode")
            if (mode.isNotBlank()) ui = ui.copy(agentMode = mode)
        }
        "stats_update" -> {
            event.optJSONObject("data")?.let { applySessionStats(it) }
        }
        "commands_updated" -> {
            applyCommandsArray(event.optJSONArray("commands"), checkMissing = false)
        }
        "compaction_start" -> ui = ui.copy(status = "compacting")
        "compaction_end" -> {
            ui = ui.copy(status = "", contextCompacted = true)
            requestStats()
            refreshDataSources("compaction_end")
            flushPendingReload()
            if (ui.notifyCompacted) {
                notifySession(
                    SessionNotifications.Kind.COMPACTED,
                    str("notification.compacted", "上下文已压缩"),
                    sessionLabel(),
                )
            }
            if (ui.pendingAgentRestart) {
                viewModelScope.launch {
                    delay(700)
                    if (ui.pendingAgentRestart) restartAgent()
                }
            }
        }
        "extension_error" -> {
            // An extension threw. pig reports it on this channel instead of
            // failing the turn, and nothing else in the app would show it.
            val message = listOf("message", "error", "text", "reason")
                .map { event.optString(it) }
                .firstOrNull { it.isNotBlank() }
                ?: event.toString().take(400)
            val source = listOf("extension", "extensionName", "name", "source")
                .map { event.optString(it) }
                .firstOrNull { it.isNotBlank() }
            val text = if (source == null) {
                str("error.extension", "扩展出错：{message}").replace("{message}", message)
            } else {
                str("error.extensionNamed", "扩展 {name} 出错：{message}")
                    .replace("{name}", source)
                    .replace("{message}", message)
            }
            showExtensionError(text)
        }
        "session_info_changed" -> {
            // An extension renamed the session (or cleared the name).
            val name = event.optString("name")
            AppLog.event("vm", "session name changed: ${name.ifBlank { "(cleared)" }}")
            val current = ui.sessionFile.ifBlank { ui.sessionId }
            if (current.isNotBlank()) {
                ui = ui.copy(
                    sessions = ui.sessions.map {
                        if (it.path == current || it.id == ui.sessionId) {
                            it.copy(name = name)
                        } else {
                            it
                        }
                    },
                )
            }
            requestSessions()
        }
        "summarization_retry_scheduled", "summarization_retry_attempt_start" -> {
            AppLog.event("vm", "summarization retry ($type)")
            ui = ui.copy(status = "summarizing")
        }
        "summarization_retry_finished" -> {
            AppLog.event("vm", "summarization retry finished")
            ui = ui.copy(status = "")
        }
        "error" -> {
            val message = event.optString("message", event.optString("error", "unknown error"))
            appendNotice(message)
            ui = ui.copy(busy = false, status = "")
            if (ui.notifyError) {
                notifySession(
                    SessionNotifications.Kind.ERROR,
                    str("notification.error", "出错了") + " · " + sessionLabel(),
                    preview(message),
                )
            }
        }
        else -> if (type.startsWith("auto_retry")) ui = ui.copy(status = "retrying")
    }
}

internal fun parseBackends(array: JSONArray?): List<BackendInfo> {
    if (array == null) return emptyList()
    return buildList {
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: continue
            val id = item.optString("id").trim()
            if (id.isBlank()) continue
            add(
                BackendInfo(
                    id = id,
                    name = item.optString("name").ifBlank { id.uppercase() },
                    description = item.optString("description"),
                    available = item.optBoolean("available", true),
                    command = item.optString("command"),
                    commandOverride = item.optString("commandOverride"),
                    supportsImages = item.optBoolean("supportsImages", true),
                    autoApprove = item.optBoolean("autoApprove", false),
                    protocol = item.optString("protocol"),
                ),
            )
        }
    }
}

internal fun parseAgentModes(array: JSONArray?): List<AgentModeInfo> {
    if (array == null) return emptyList()
    return buildList {
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: continue
            val id = item.optString("id").trim()
            if (id.isBlank()) continue
            add(
                AgentModeInfo(
                    id = id,
                    name = item.optString("name").ifBlank { id },
                    description = item.optString("description"),
                ),
            )
        }
    }
}

internal fun AppViewModel.handleResponse(event: JSONObject) {
    val responseCommand = event.optString("command")
    // View carrier replies carry their own success/code semantics and must
    // not go through the RPC failure banner or stale-filter paths below.
    if (responseCommand.startsWith("ui_view_") && handleUiViewResponse(event)) return
    val responseId = event.optString("id")
    // Search is answered by the relay itself and has no session state to
    // reconcile, so it must not go through the get_messages filters below.
    if (responseCommand == "relay_search") {
        applySearchResults(event)
        return
    }
    // The manual tail verify rides on get_messages but must not touch the
    // transcript window, so it is answered here before any of that filtering.
    if (responseId.isNotBlank() && responseId == lastPeekRequestId) {
        lastPeekRequestId = ""
        if (event.optBoolean("success", true)) {
            event.optJSONObject("data")?.let { applyTailVerify(it) }
        } else {
            peekInFlight = false
        }
        return
    }
    // The relay loads a restored session into its prewarmed pig before the
    // first prompt; that switch is internal, not the user's switch.
    if (responseId.startsWith("standby-")) return
    val isSourceRequest = pendingRpcSources.containsKey(responseId)
    if (!isSourceRequest && responseCommand == "get_state" &&
        responseId.isNotBlank() && responseId != lastStateRequestId
    ) {
        return
    }
    if (!isSourceRequest && responseCommand == "get_messages" &&
        responseId.isNotBlank() && responseId != lastMessagesRequestId
    ) {
        return
    }
    val taggedPath = event.optString("sessionPath")
    if (taggedPath.isNotBlank() && responseCommand in setOf("get_messages", "get_session_stats")) {
        val expected = desiredSessionPath ?: ui.sessionFile
        if (expected.isNotBlank() && taggedPath != expected) return
        // A new session has no file yet, so a reply tagged with the session
        // the user just left is the runtime being replaced answering late.
        if (expected.isBlank() && awaitingNewSession && taggedPath == newSessionFromFile) return
    }
    if (!event.optBoolean("success", true)) {
        pendingRpcSources.remove(responseId)
        val command = event.optString("command")
        if (command == "get_messages") {
            // Don't leave the "reading history" spinner up over a failure.
            ui = ui.copy(historyLoading = false, historyLoadingOlder = false)
            scheduleHistoryRetry(responseId)
        }
        if (command == "set_model") {
            modelSwitchAccepted = false
            pendingThinkingRestore = null
            ui = ui.copy(
                modelSwitchPending = false,
                pendingModel = "",
                toast = str("toast.modelSwitchFailed", "模型切换失败"),
            )
        }
        if (command == "new_session") {
            // The replacement failed: the prompt the user already typed is
            // delivered to whatever session is active instead of vanishing.
            ui = ui.copy(
                status = "",
                toast = str("toast.newSessionFailed", "新建会话失败"),
            )
            awaitingNewSession = false
            flushPendingPrompts()
        }
        if (command == "switch_session" && restorePending) {
            // The remembered session was deleted; fall back to a fresh one.
            restorePending = false
            desiredSessionPath = null
            prefs.edit().remove("lastSessionFile").apply()
            ui = ui.copy(status = "")
            requestState()
            requestStats()
            append(
                ChatMsg(
                    id = "n${nextId++}",
                    role = Role.NOTICE,
                    text = str("toast.previousMissing", "上次会话已不存在，已开始新会话"),
                ),
            )
            return
        }
        if (command == "switch_session") {
            desiredSessionPath = null
            ui = ui.copy(status = "")
            // Never leave the transcript empty after a failed switch:
            // reload whatever the pig is still working on.
            requestState()
            requestMessages()
            requestStats()
        }
        appendNotice("${event.optString("command")} failed: ${event.optString("error")}")
        return
    }
    val command = event.optString("command")
    // These commands carry no data but still change UI state.
    if (command == "abort") {
        // Stopping is immediate for the UI even if pig's agent_end arrives
        // later; a spinner that outlives the stop is the classic symptom.
        ui = ui.copy(busy = false, status = "", streamingId = null, pendingMessages = 0)
        flushPendingReload()
        return
    }
    if (command == "compact" && !event.optBoolean("success", true)) {
        ui = ui.copy(status = "", toast = str("toast.compactFailed", "压缩失败"))
        return
    }
    if (command == "set_thinking_level") {
        val level = event.optJSONObject("data")?.optString("level").orEmpty()
        if (responseId.startsWith("think-auto-")) {
            // Restoring a remembered level: refresh state, but keep the
            // "model switched" toast from being overwritten.
            if (level.isNotBlank()) ui = ui.copy(thinkingLevel = level)
            requestState()
            return
        }
        requestState()
        if (level.isNotBlank()) {
            ui = ui.copy(
                toast = str("toast.thinkingChanged", "思考档位：{level}")
                    .replace("{level}", level),
            )
        }
        return
    }
    if (command == "set_mode") {
        val mode = event.optJSONObject("data")?.optString("mode").orEmpty()
        if (mode.isNotBlank()) {
            val label = ui.availableModes.firstOrNull { it.id == mode }?.name ?: mode
            ui = ui.copy(
                agentMode = mode,
                toast = str("toast.modeChanged", "运行模式：{mode}").replace("{mode}", label),
            )
        }
        return
    }
    if (command == "set_session_name") {
        requestSessions()
        return
    }
    if (command == "switch_session" || command == "new_session") {
        if (command == "new_session" && awaitingNewSession &&
            event.optJSONObject("data")?.optBoolean("cancelled") != true
        ) {
            // pig answers new_session once it has replaced its runtime, so
            // the model belongs to the fresh session now. Anything sent
            // before this point was applied to the session being replaced.
            val picked = modelPickedWhileStarting
            modelPickedWhileStarting = ""
            if (picked.isNotBlank()) {
                val provider = picked.substringBefore('/')
                val id = picked.substringAfter('/', "")
                if (provider.isNotBlank() && id.isNotBlank()) selectModelById(provider, id)
            } else {
                applyDefaultModel()
            }
            // set_model was sent first (same ordered send queue); the
            // level/toggles now land on the fresh runtime.
            flushSessionSettings()
        }
        if (command == "new_session") {
            // A new session supersedes the remembered one; the next
            // get_state response remembers its file instead.
            prefs.edit().remove("lastSessionFile").apply()
            desiredSessionPath = null
            restorePending = false
        }
        // The old transcript stays on screen (with the "starting" banner)
        // until get_state describes the session that replaced it; switching
        // history is a file read, so it can be cleared right away.
        sessionEpoch++
        val switchingToFile = command == "switch_session"
        historyWindow = HISTORY_PAGE
        historyLoadedStart = 0
        historyLoadedEnd = 0
        lastMessagesBefore = null
        historyTotal = 0
        // Paint the transcript built last time immediately; the fresh copy
        // is requested right below and replaces it in place (stable ids, so
        // nothing visibly changes).
        val cachedShown = switchingToFile &&
            desiredSessionPath?.let { showCachedHistory(it) } == true
        if (switchingToFile && !cachedShown) messages = emptyList()
        ui = ui.copy(
            historyHasOlder = if (cachedShown) ui.historyHasOlder else false,
            historyLoading = switchingToFile,
            historyLoadingOlder = false,
            status = if (switchingToFile || ui.status == "starting" ||
                ui.status == "switching"
            ) {
                ui.status
            } else {
                ""
            },
            streamingId = null,
            pendingMessages = 0,
            contextPercent = if (switchingToFile) null else ui.contextPercent,
            contextTokens = if (switchingToFile) 0 else ui.contextTokens,
            contextWindowActual = if (switchingToFile) 0 else ui.contextWindowActual,
            contextCompacted = if (switchingToFile) false else ui.contextCompacted,
            cacheHitRate = if (switchingToFile) null else ui.cacheHitRate,
            usage = if (switchingToFile) SessionUsage() else ui.usage,
            cacheReadTokens = if (switchingToFile) 0 else ui.cacheReadTokens,
            cacheInputTokens = if (switchingToFile) 0 else ui.cacheInputTokens,
        )
        clearLive()
        resetTurnStats()
        pendingToolPartials.clear()
        historyHealTried = false
        needsHistory = false
        requestState()
        if (switchingToFile) requestMessages()
        requestStats()
        requestSessions()
        // The relay starts pig for this session, and the picker may have
        // been opened while it was still down.
        requestModels()
        refreshCommands(true)
        refreshDataSources("session_switch")
        return
    }
    val data = event.optJSONObject("data") ?: run {
        pendingRpcSources.remove(responseId)
        return
    }
    storeRpcData(command, pendingRpcSources.remove(responseId), data)
    when (command) {
        "get_state" -> {
            val wasModelSwitch = ui.modelSwitchPending && modelSwitchAccepted
            val pendingModel = ui.pendingModel
            val model = data.optJSONObject("model")
            val label = listOfNotNull(
                model?.optString("provider")?.takeIf { it.isNotBlank() },
                model?.optString("id")?.takeIf { it.isNotBlank() },
            ).joinToString("/")
            val reportedSessionId = data.optString("sessionId", "")
            val reportedFile = data.optString("sessionFile", ui.sessionFile)
            val streaming = data.optBoolean("isStreaming", false)
            val live = data.optBoolean("live", true)
            // While a new session is being created, a reply that still
            // describes the session being replaced must not be adopted as the
            // new conversation, or its draft follows the wrong file. The same
            // reply can arrive late, after the new session settled, so a
            // straggler is ignored for as long as no switch is in flight.
            val straggler = desiredSessionPath == null && !restorePending &&
                reportedFile.isNotBlank() && reportedFile == newSessionFromFile &&
                ui.sessionFile.isNotBlank() && ui.sessionFile != reportedFile
            val settledNow = !straggler &&
                (!awaitingNewSession || newSessionSettled(reportedSessionId, reportedFile))
            val sessionId = if (settledNow) reportedSessionId else ui.sessionId
            val sessionFile = if (settledNow) reportedFile else ui.sessionFile
            val switched = sessionId.isNotBlank() &&
                ui.sessionId.isNotBlank() &&
                sessionId != ui.sessionId
            if (switched && !liveActive) {
                currentAssistant = null
                // A get_state reply that reports the file we just asked to
                // switch to is only confirming that switch; the history
                // request sent by its response is already in flight. Bumping
                // the epoch here used to invalidate that request, and the
                // build was dropped without clearing historyLoading — the
                // spinner stayed until the user pressed retry.
                val confirmingSwitch = isSwitchConfirmation(desiredSessionPath, reportedFile)
                if (!confirmingSwitch) {
                    // pig switched sessions on its own (a command inside the
                    // session): fetch the new transcript, and supersede any
                    // old request even if one is still marked loading.
                    sessionEpoch++
                    historyWindow = HISTORY_PAGE
                    historyLoadedStart = 0
                    historyLoadedEnd = 0
                    lastMessagesBefore = null
                    historyTotal = 0
                    requestMessages()
                }
            }
            // The reply to the get_state issued after new_session means the
            // backend is ready: the transcript shown above is already the
            // new one (the user may have typed into it), so only the banner
            // goes away. A reply from the runtime being replaced does not
            // count, or the queued prompt would run in the old session.
            if (switched) messages = emptyList()
            if (awaitingNewSession && settledNow) {
                awaitingNewSession = false
                if (!liveActive) currentAssistant = null
                adoptPendingDraft(sessionFile)
                flushPendingPrompts()
                // Session-scoped settings (thinking level, compaction) were
                // held while the runtime was being replaced; they belong to
                // the runtime that now owns the new session.
                flushSessionSettings()
            }
            // A conversation that opened without any session file kept its
            // draft under the placeholder key; adopt the file as soon as pig
            // reports one, so the composer key change keeps the text.
            if (ui.sessionFile.isBlank() && sessionFile.isNotBlank()) {
                adoptPendingDraft(sessionFile)
            }
            // A different session file is a different conversation, so the
            // composer has to load its draft. A conversation that is only now
            // getting the file it did not have keeps what is typed.
            val conversationChanged = sessionFile.isNotBlank() &&
                ui.sessionFile.isNotBlank() && sessionFile != ui.sessionFile
            // Another conversation also brings its own cards. Never overwrite
            // fresh cards the relay just replayed on reconnect (when
            // ui.sessionFile was blank) with a stale local disk snapshot.
            val restoredWidgets = if (
                sessionFile.isNotBlank() &&
                (conversationChanged || (ui.sessionFile.isBlank() && ui.widgets.isEmpty()))
            ) {
                widgetsForSession(sessionFile)
            } else {
                ui.widgets
            }
            var status = ui.status
            var toast = ui.toast
            if ((status == "starting" && settledNow) || status == "switching") status = ""

            if (!restoreChecked && settledNow) {
                restoreChecked = true
                val saved = savedSession()
                if (saved != null && (sessionFile.isBlank() || sessionFile != saved)) {
                    if (streaming) {
                        // The pig is still producing on another session;
                        // attach to the live turn instead of switching.
                        toast = str("toast.attached", "已接上正在运行的会话")
                    } else {
                        restorePending = true
                        desiredSessionPath = saved
                        sessionEpoch++
                        ui = ui.copy(status = "restoring")
                        client.send(
                            JSONObject()
                                .put("id", "switch-${nextId++}")
                                .put("type", "switch_session")
                                .put("sessionPath", saved),
                        )
                        return
                    }
                } else if (saved != null && sessionFile == saved) {
                    toast = str("toast.restored", "已恢复上次会话")
                }
            }

            if (restorePending && sessionFile.isNotBlank() && sessionFile == desiredSessionPath) {
                restorePending = false
                desiredSessionPath = null
                status = ""
                toast = str("toast.restored", "已恢复上次会话")
            }
            if (!restorePending && sessionFile.isNotBlank()) {
                rememberSession(sessionFile)
                if (sessionFile == desiredSessionPath) desiredSessionPath = null
            }
            if (needsHistory && !restorePending && sessionFile.isNotBlank()) {
                needsHistory = false
                requestMessages()
            }
            // Recovery: the relay reports a session with messages but the
            // transcript is empty (a lost or dropped history reply).
            // Not while a new session is starting: that reply may still
            // describe the session being replaced, and its messageCount
            // would pull the old transcript into the empty conversation.
            if (!historyHealTried && !restorePending && !awaitingNewSession &&
                messages.isEmpty() && data.optInt("messageCount", -1) > 0 &&
                System.currentTimeMillis() - lastMessagesRequestAt > 2500
            ) {
                historyHealTried = true
                requestMessages()
            }

            if (!live) {
                // Shown by the static read-only banner; the status bar is
                // reserved for real activity (and its spinner).
                status = ""
            }
            // pig reports a bare queue size here, never its contents.
            val pendingQueued = data.optInt("pendingMessageCount", ui.pendingMessages)
            val reportedBackend = data.optString("backend").trim()
            val reportedModes = parseAgentModes(data.optJSONArray("availableModes"))
            val reportedMode = data.optString("mode").trim()
            val reportedWin = model?.optInt("contextWindow", 0)?.takeIf { it > 0 }
                ?: ui.contextWindow
            val resolvedWindow = effectiveContextWindow(reportedWin, label)
            val resolvedPercent = when {
                label.isNotBlank() && ui.contextOverrides[label] != null &&
                    ui.contextTokens > 0 && effectiveContextWindow(0, label) > 0 ->
                    ui.contextTokens * 100.0 / effectiveContextWindow(0, label)
                ui.contextPercent != null -> ui.contextPercent
                resolvedWindow > 0 -> ui.contextTokens * 100.0 / resolvedWindow
                else -> null
            }
            ui = ui.copy(
                activeBackend = if (reportedBackend.isNotBlank()) reportedBackend else ui.activeBackend,
                agentMode = if (reportedMode.isNotBlank() || data.has("availableModes")) {
                    reportedMode
                } else {
                    ui.agentMode
                },
                availableModes = if (data.has("availableModes")) reportedModes else ui.availableModes,
                model = label,
                sessionId = sessionId,
                sessionFile = sessionFile,
                draftEpoch = if (conversationChanged) ui.draftEpoch + 1 else ui.draftEpoch,
                widgets = restoredWidgets,
                // No session attached: no history is coming, so don't leave
                // the reader on the "reading history" spinner.
                historyLoading = if (sessionFile.isBlank()) false else ui.historyLoading,
                busy = streaming,
                readOnly = !live,
                // A new session already cleared the list when it opened;
                // anything on screen here was typed into it.

                contextWindow = resolvedWindow,
                contextPercent = resolvedPercent,
                contextTokens = ui.contextTokens,
                thinkingLevel = data.optString("thinkingLevel", ui.thinkingLevel),
                pendingMessages = pendingQueued,
                // A zero count means nothing waits; a non-zero count with an
                // empty list is a reconnect, where the contents are unknown.
                queuedMessages = if (pendingQueued == 0) emptyList() else ui.queuedMessages,
                autoCompaction = data.optBoolean(
                    "autoCompactionEnabled",
                    ui.autoCompaction,
                ),
                // Retry is session-scoped and not reported by get_state.
                autoRetry = if (switched) true else ui.autoRetry,
                steeringMode = data.optString("steeringMode", ui.steeringMode),
                followUpMode = data.optString("followUpMode", ui.followUpMode),
                status = status,
                toast = toast,
            )
            val viewKey = sessionId.ifBlank { sessionFile }
            if (viewKey != viewSessionKey && (viewKey.isNotBlank() || viewSessionKey.isNotBlank())) {
                viewSessionKey = viewKey
                viewAttachRetries = 0
                requestViewAttach(120)
            }
            if (wasModelSwitch) {
                val actual = listOfNotNull(
                    model?.optString("provider")?.takeIf { it.isNotBlank() },
                    model?.optString("id")?.takeIf { it.isNotBlank() },
                ).joinToString("/")
                ui = ui.copy(
                    modelSwitchPending = false,
                    pendingModel = "",
                    toast = if (actual.isNotBlank() && actual == pendingModel) {
                        str("toast.modelSwitched", "模型已切换：{model}")
                            .replace("{model}", actual)
                    } else {
                        str("toast.modelSwitchedActual", "已切换，实际模型：{model}")
                            .replace("{model}", actual.ifBlank { ui.model })
                    },
                )
            }
            if (streaming) bindResumedAssistant()
        }
        "get_session_stats" -> {
            val hasPayload = data.has("contextUsage") || data.has("tokens")
            if (ui.readOnly && !hasPayload) return
            applySessionStats(data)
        }
        "get_messages" -> data.optJSONArray("messages")?.let { history ->
            // A new session is being created and the fresh one has no file
            // yet: a transcript that names a file (or none) cannot be it.
            // Keeping it out leaves the conversation the user just opened
            // empty instead of showing the session they left.
            if (awaitingNewSession && history.length() > 0 &&
                (taggedPath.isBlank() || taggedPath == newSessionFromFile)
            ) {
                return@let
            }
            val historyStart = data.optInt("historyStart", 0)
            val historyEnd = data.optInt("historyEnd", historyStart + history.length())
            historyTotal = maxOf(data.optInt("historyTotal", 0), history.length())
            val foreignEmpty = history.length() == 0 && messages.isNotEmpty() &&
                (taggedPath.isBlank() || taggedPath == ui.sessionFile)
            if (foreignEmpty) {
                // The relay has no session attached yet; keep what is on
                // screen and retry once get_state tells us the session.
                needsHistory = true
            } else {
                needsHistory = false
                historyHealTried = true
                historyRetries = 0
                historyRetryJob?.cancel()
                val requestId = responseId
                val epochAtRequest = lastMessagesEpoch
                val windowAtRequest = lastMessagesLimit
                val beforeAtRequest = lastMessagesBefore
                val olderPage = beforeAtRequest != null
                val existingFirstAt = messages.firstOrNull()?.at?.takeIf { it > 0 }
                val pending = pendingToolPartials.toMap()
                val liveAtRequest = liveActive
                val live = if (liveAtRequest) liveBuffer.toString() else null
                val redacted = str("chat.thinkingRedacted", "（提供方已隐藏思考内容）")
                val startedAt = System.nanoTime()
                viewModelScope.launch {
                    val notices = withContext(Dispatchers.IO) { readNotices() }
                    val build = withContext(Dispatchers.Default) {
                        val pageNotices = if (olderPage && existingFirstAt != null) {
                            notices.filter { it.at in 1L until existingFirstAt }
                        } else {
                            notices
                        }
                        buildHistory(
                            history,
                            if (olderPage) emptyMap() else pending,
                            if (olderPage) null else live,
                            pageNotices,
                            redacted,
                            historyStart,
                        )
                    }
                    Log.i(
                        "PigPerf",
                        "history build ${(System.nanoTime() - startedAt) / 1_000_000}ms, " +
                            "${build.items.size} items, window $windowAtRequest",
                    )
                    // A newer get_messages (session switch, heal) may have
                    // been issued while this one was building.
                    if (requestId.isNotBlank() && requestId != lastMessagesRequestId) {
                        AppLog.event("vm", "history superseded by a newer request")
                        return@launch
                    }
                    // The user opened/created another session while this
                    // transcript was building: it belongs to the old one.
                    if (epochAtRequest != sessionEpoch) {
                        AppLog.event(
                            "vm",
                            "history dropped: epoch $epochAtRequest -> $sessionEpoch",
                        )
                        return@launch
                    }
                    if (olderPage) {
                        // An older page is a self-contained set of turns
                        // (the relay aligns its start to a user message),
                        // so prepend its items without rebuilding or
                        // disturbing the live suffix / current assistant.
                        toolMsgIds.putAll(build.toolMsgIds)
                        messages = build.items + messages
                        historyLoadedStart = historyStart
                        if (historyLoadedEnd == 0) historyLoadedEnd = beforeAtRequest ?: historyEnd
                        historyWindow = maxOf(
                            HISTORY_PAGE,
                            historyLoadedEnd - historyLoadedStart,
                        )
                        val path = taggedPath.ifBlank { ui.sessionFile }
                        rememberHistory(path, historyWindow, historyStart > 0)
                        ui = ui.copy(
                            historyHasOlder = historyStart > 0,
                            historyLoading = false,
                            historyLoadingOlder = false,
                        )
                        return@launch
                    }
                    // A turn started while the history was building: its
                    // messages are not in `build`, so replacing the list
                    // would drop them.
                    if (!liveAtRequest && liveActive) return@launch
                    historyLoadedStart = historyStart
                    historyLoadedEnd = historyEnd
                    historyWindow = if (historyCursorRemote) {
                        maxOf(HISTORY_PAGE, historyEnd - historyStart)
                    } else {
                        windowAtRequest
                    }
                    ui = ui.copy(
                        historyHasOlder = historyStart > 0,
                        historyLoading = false,
                        historyLoadingOlder = false,
                    )
                    applyHistory(
                        build,
                        taggedPath.ifBlank { ui.sessionFile },
                        historyWindow,
                        historyStart > 0,
                    )
                }
            }
        }
        "get_commands" -> {
            applyCommandsArray(data.optJSONArray("commands"), checkMissing = ui.activeBackend == "pig")
        }
        "get_available_models" -> {
            val array = data.optJSONArray("models")
            // 100+ models with capabilities; parsing this in the event loop
            // is a visible stall right when the picker opens.
            viewModelScope.launch {
                val list = withContext(Dispatchers.Default) {
                    if (array == null) {
                        emptyList()
                    } else {
                        (0 until array.length())
                            .mapNotNull { index -> array.optJSONObject(index)?.let { modelInfo(it) } }
                            .sortedWith(compareBy({ it.provider }, { it.id }))
                    }
                }
                models = list
                modelsLoading = false
                AppLog.event("models", "${list.size} available")
                ui = ui.copy(
                    availableModelCount = list.size,
                    modelsLoaded = true,
                    // Once models exist the setup banner has done its job;
                    // if they disappear later it may show again.
                    providerSetupDismissed = if (list.isEmpty()) {
                        ui.providerSetupDismissed
                    } else {
                        false
                    },
                )
            }
        }
        "get_available_thinking_levels" -> {
            val levels = data.optJSONArray("levels")
            ui = ui.copy(
                thinkingLevels = if (levels == null) {
                    emptyList()
                } else {
                    (0 until levels.length()).map { levels.optString(it) }
                },
            )
        }
        "set_model" -> {
            modelSwitchAccepted = true
            val provider = data.optString("provider", ui.model.substringBefore('/'))
            val id = data.optString("id", ui.model.substringAfter('/'))
            ui = ui.copy(
                model = "$provider/$id",
                contextWindow = effectiveContextWindow(
                    data.optInt("contextWindow", 0).takeIf { it > 0 } ?: ui.contextWindow,
                    "$provider/$id",
                ),
            )
            // Apply this model's remembered thinking level only after the
            // switch is confirmed, so it cannot land on the old model.
            val restore = pendingThinkingRestore
            pendingThinkingRestore = null
            if (!restore.isNullOrBlank()) {
                client.send(
                    JSONObject()
                        .put("id", "think-auto-${nextId++}")
                        .put("type", "set_thinking_level")
                        .put("level", restore),
                )
            }
            client.send(
                JSONObject().put("id", "levels-${nextId++}")
                    .put("type", "get_available_thinking_levels"),
            )
            requestState()
            requestStats()
        }
    }
}

internal fun AppViewModel.applySessionStats(data: JSONObject) {
    val usage = data.optJSONObject("contextUsage")
    val rawPercent = usage?.opt("percent")
    val hasContext = usage != null &&
        rawPercent != null && rawPercent != JSONObject.NULL &&
        usage.opt("tokens") != null && usage.opt("tokens") != JSONObject.NULL
    ui = if (hasContext) {
        val tokens = usage!!.optInt("tokens")
        val actual = usage.optInt("contextWindow", 0).takeIf { it > 0 }
            ?: ui.contextWindowActual.takeIf { it > 0 }
            ?: ui.contextWindow
        val window = effectiveContextWindow(actual, ui.model)
        val override = ui.contextOverrides[ui.model]?.takeIf { it > 0 }
        ui.copy(
            contextPercent = if (override != null && window > 0) {
                tokens * 100.0 / window
            } else {
                usage.optDouble("percent")
            },
            contextTokens = tokens,
            contextWindow = window,
            contextWindowActual = actual,
            contextCompacted = false,
        )
    } else if (data.has("contextUsage")) {
        // PiG returns null contextUsage right after compaction; don't
        // render that as 0% or keep the stale pre-compaction token count.
        ui.copy(
            contextPercent = null,
            contextTokens = 0,
            contextCompacted = ui.contextCompacted,
        )
    } else {
        ui
    }
    val totals = data.optJSONObject("tokens")
    if (totals != null) {
        val input = totals.optLong("input")
        val cacheRead = totals.optLong("cacheRead")
        val cacheWrite = totals.optLong("cacheWrite")
        val denominator = input + cacheRead + cacheWrite
        val sessionUsage = SessionUsage(
            input = input,
            output = totals.optLong("output"),
            cacheRead = cacheRead,
            cacheWrite = cacheWrite,
            total = totals.optLong("total"),
            cost = data.optDouble("cost", 0.0),
            userMessages = data.optInt("userMessages", 0),
            assistantMessages = data.optInt("assistantMessages", 0),
            toolCalls = data.optInt("toolCalls", 0),
            toolResults = data.optInt("toolResults", 0),
            totalMessages = data.optInt("totalMessages", 0),
        )
        ui = ui.copy(
            usage = sessionUsage,
            cacheReadTokens = cacheRead,
            cacheInputTokens = input + cacheWrite,
            cacheHitRate = if (denominator > 0) {
                cacheRead * 100.0 / denominator
            } else {
                null
            },
        )
    }
}

internal fun AppViewModel.applyCommandsArray(array: org.json.JSONArray?, checkMissing: Boolean) {
    val list = buildList {
        addAll(builtinCommands())
        if (array != null) {
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                val name = item.optString("name").trim().removePrefix("/")
                if (name.isBlank()) continue
                add(UiCommand(name, item.optString("description").take(200)))
            }
        }
    }.distinctBy { it.name }
    AppLog.event("cmds", "${list.size}: " + list.joinToString(" ") { it.name })
    ui = ui.copy(commands = list)
    if (!checkMissing || ui.activeBackend != "pig") return
    // The UI pack's own buttons (nav.json, windows) call extension
    // commands. pig degrades to built-ins silently when its packages
    // cannot be installed, and then "/provider-ui" is sent as a
    // chat message (pig answers "No API key found").
    val missing = ui.uiPack.nav
        .map { it.command.substringBefore(' ').trim() }
        .filter { it.isNotBlank() && list.none { c -> c.name == it } }
        .distinct()
    if (missing.isNotEmpty()) {
        warnMissingExtensions(missing)
    } else if (warnedMissingExtensions.isNotEmpty()) {
        warnedMissingExtensions = ""
        if (ui.error?.contains("扩展没加载") == true || ui.error?.contains("extensions") == true) {
            ui = ui.copy(error = null)
        }
    }
}

internal fun parseAgyUsage(obj: JSONObject): AgyUsageState {
    val groups = mutableListOf<AgyUsageGroup>()
    obj.optJSONArray("groups")?.let { arr ->
        for (i in 0 until arr.length()) {
            val g = arr.optJSONObject(i) ?: continue
            val buckets = mutableListOf<AgyUsageBucket>()
            g.optJSONArray("buckets")?.let { bArr ->
                for (j in 0 until bArr.length()) {
                    val b = bArr.optJSONObject(j) ?: continue
                    val frac = b.optDouble("remainingFraction", Double.NaN).let { v ->
                        if (v.isNaN()) b.optDouble("remaining_fraction", 0.0) else v
                    }.coerceIn(0.0, 1.0)
                    buckets += AgyUsageBucket(
                        id = b.optString("id"),
                        name = b.optString("name"),
                        description = b.optString("description"),
                        window = b.optString("window"),
                        remainingFraction = frac,
                        resetTime = b.optString("resetTime").ifBlank { b.optString("reset_time") },
                    )
                }
            }
            groups += AgyUsageGroup(
                name = g.optString("name"),
                description = g.optString("description"),
                buckets = buckets,
            )
        }
    }
    return AgyUsageState(
        description = obj.optString("description"),
        groups = groups,
        rawText = obj.optString("rawText"),
        fetchedAt = obj.optLong("fetchedAt", 0L),
    )
}

internal fun parseAgyInitStatus(obj: JSONObject): AgyInitState {
    val steps = mutableListOf<String>()
    obj.optJSONArray("steps")?.let { arr ->
        for (i in 0 until arr.length()) {
            val s = arr.optString(i).trim()
            if (s.isNotEmpty()) steps += s
        }
    }
    return AgyInitState(
        installed = obj.optBoolean("installed", false),
        binaryPath = obj.optString("binaryPath"),
        version = obj.optString("version"),
        signedIn = obj.optBoolean("signedIn", false),
        account = obj.optString("account"),
        workspaceTrusted = obj.optBoolean("workspaceTrusted", false),
        chineseRuleReady = obj.optBoolean("chineseRuleReady", false),
        metadataReady = obj.optBoolean("metadataReady", false),
        modelCount = obj.optInt("modelCount", 0),
        steps = steps,
    )
}

internal fun parseDshConfigState(obj: JSONObject): DshConfigState {
    val providers = mutableListOf<DshProviderInfo>()
    obj.optJSONArray("providers")?.let { arr ->
        for (i in 0 until arr.length()) {
            val p = arr.optJSONObject(i) ?: continue
            val models = mutableListOf<String>()
            p.optJSONArray("models")?.let { mArr ->
                for (j in 0 until mArr.length()) {
                    val m = mArr.optString(j).trim()
                    if (m.isNotEmpty()) models += m
                }
            }
            providers += DshProviderInfo(
                id = p.optString("id"),
                displayName = p.optString("displayName").ifBlank { p.optString("id") },
                api = p.optString("api", "openai-completions"),
                baseUrl = p.optString("baseUrl"),
                apiKeyEnv = p.optString("apiKeyEnv"),
                hasApiKey = p.optBoolean("hasApiKey", false),
                models = models,
            )
        }
    }
    val plugins = mutableListOf<DshPluginInfo>()
    obj.optJSONArray("plugins")?.let { arr ->
        for (i in 0 until arr.length()) {
            val pl = arr.optJSONObject(i) ?: continue
            plugins += DshPluginInfo(
                name = pl.optString("name"),
                version = pl.optString("version"),
                source = pl.optString("source", "local"),
                path = pl.optString("path"),
                enabledInAcp = pl.optBoolean("enabledInAcp", false),
                enabledInWeb = pl.optBoolean("enabledInWeb", false),
            )
        }
    }
    val mcpServers = mutableListOf<DshMcpServerInfo>()
    obj.optJSONArray("mcpServers")?.let { arr ->
        for (i in 0 until arr.length()) {
            val s = arr.optJSONObject(i) ?: continue
            val args = mutableListOf<String>()
            s.optJSONArray("args")?.let { aArr ->
                for (j in 0 until aArr.length()) {
                    args += aArr.optString(j)
                }
            }
            mcpServers += DshMcpServerInfo(
                name = s.optString("name"),
                transport = s.optString("transport", "streamable-http"),
                url = s.optString("url"),
                command = s.optString("command"),
                args = args,
                enabled = s.optBoolean("enabled", true),
            )
        }
    }
    val epObj = obj.optJSONObject("engineParams")
    val engineParams = DshEngineParams(
        subagentMaxDepth = epObj?.optInt("subagentMaxDepth", 2) ?: 2,
        maxParallelToolCalls = epObj?.optInt("maxParallelToolCalls", 8) ?: 8,
        shellTimeoutMs = epObj?.optInt("shellTimeoutMs", 60000) ?: 60000,
        searchProvider = epObj?.optString("searchProvider").orEmpty(),
    )
    val pigProviders = mutableListOf<DshPigProviderOption>()
    obj.optJSONArray("pigProviders")?.let { arr ->
        for (i in 0 until arr.length()) {
            val p = arr.optJSONObject(i) ?: continue
            pigProviders += DshPigProviderOption(
                id = p.optString("id"),
                baseUrl = p.optString("baseUrl"),
                api = p.optString("api", "openai-completions"),
                modelCount = p.optInt("modelCount", 0),
            )
        }
    }
    val initSteps = mutableListOf<String>()
    obj.optJSONArray("initSteps")?.let { arr ->
        for (i in 0 until arr.length()) {
            val s = arr.optString(i).trim()
            if (s.isNotEmpty()) initSteps += s
        }
    }
    return DshConfigState(
        installed = obj.optBoolean("installed", false),
        command = obj.optString("command"),
        version = obj.optString("version"),
        nodeVersion = obj.optString("nodeVersion"),
        dshHome = obj.optString("dshHome"),
        webProviderCount = obj.optInt("webProviderCount", 0),
        acpProviderCount = obj.optInt("acpProviderCount", 0),
        webPluginCount = obj.optInt("webPluginCount", 0),
        acpPluginCount = obj.optInt("acpPluginCount", 0),
        profilesInSync = obj.optBoolean("profilesInSync", true),
        defaultProvider = obj.optString("defaultProvider"),
        defaultModel = obj.optString("defaultModel"),
        defaultReasoning = obj.optString("defaultReasoning"),
        providers = providers,
        plugins = plugins,
        mcpServers = mcpServers,
        engineParams = engineParams,
        agentsMd = obj.optString("agentsMd"),
        pigProviders = pigProviders,
        initSteps = initSteps,
    )
}
