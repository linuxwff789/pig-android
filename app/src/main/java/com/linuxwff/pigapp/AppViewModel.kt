package com.linuxwff.pigapp

import com.linuxwff.pigapp.WebDavBackupFlow.Restored
import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.provider.MediaStore
import android.provider.Settings
import android.util.Base64
import android.util.LruCache
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.util.UUID
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class AppViewModel @JvmOverloads constructor(
    app: Application,
    injectedClient: RelayConnection? = null,
) : AndroidViewModel(app) {
    internal val prefs = app.getSharedPreferences("pig", Context.MODE_PRIVATE)
    internal val notifications by lazy { SessionNotifications(getApplication()) }

    /** Version name of this APK, for the relay version check. */
    val appVersion: String = runCatching {
        app.packageManager.getPackageInfo(app.packageName, 0).versionName
    }.getOrNull().orEmpty()
    /**
     * Debug/CI builds carry 0.1.0 or a dev tag; comparing them with a release
     * relay would warn forever, so only release builds take part.
     */
    internal val versionChecksEnabled =
        (app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) == 0 &&
            Regex("""^\d+(\.\d+)*$""").matches(appVersion)
    internal var lastRelayWarnedVersion: String? = null
    /** A relay update is running; restart the relay when the installer returns. */
    internal var relayUpdatePending = false

    val port: Int = prefs.getInt("port", 8791)
    var token: String = prefs.getString("token", null) ?: newToken().also {
        prefs.edit().putString("token", it).apply()
    }
        internal set
    val cwd: String = prefs.getString("cwd", null) ?: "/data/data/com.termux/files/home"

    internal val client: RelayConnection = injectedClient ?: RelayClient("127.0.0.1", port, token)

    var ui by mutableStateOf(AppUiState())
        internal set

    /**
     * The transcript is the only state that changes at streaming rate (every
     * 50 ms). Keeping it inside [ui] made each such update produce a new
     * AppUiState and invalidate every composition that reads any field; on its
     * own it only invalidates the transcript.
     */
    var messages by mutableStateOf<List<ChatMsg>>(emptyList())
        internal set

    internal val windowPositions = mutableStateMapOf<String, WindowPos>()
    internal val dismissedWindows = mutableMapOf<String, String>() // pack path -> window id
    internal val knownWindows = mutableMapOf<String, AppWindow>() // window id -> last parsed definition
    internal var basePack: UiPack? = null
    internal var relayFiles: Map<String, String> = emptyMap()
    internal var relayAssets: Map<String, String> = emptyMap()
    internal var relayHashes: Map<String, String> = emptyMap()
    internal var relayHash: String = ""
    internal var packAssets: Map<String, String> = emptyMap()
    internal var packAssetHashes: Map<String, String> = emptyMap()
    internal val imageCache = mutableStateMapOf<String, ImageBitmap>()
    // Decoded transcript images served by hash. Pixel-budgeted, shared by every
    // message that references the same picture (the relay dedupes by content).
    internal val transcriptImages = object : LruCache<String, ChatImage>(HISTORY_IMAGE_CACHE_PIXELS) {
        override fun sizeOf(key: String, value: ChatImage): Int =
            value.bitmap.width * value.bitmap.height

        // The cache must be the only owner of a decoded picture. A message
        // that keeps its own ChatImage reference defeats the pixel budget:
        // evicting here would not free anything while a ChatMsg still holds
        // the bitmap. Drop the reference on eviction so the row re-fetches
        // from the hash cache (the bytes are on disk) when it scrolls back.
        override fun entryRemoved(
            evicted: Boolean,
            key: String,
            oldValue: ChatImage,
            newValue: ChatImage?,
        ) {
            if (!evicted) return
            val bitmap = oldValue.bitmap
            viewModelScope.launch {
                messages.filter { message -> message.images.any { it.bitmap === bitmap } }
                    .forEach { message ->
                        update(message.id) { it.copy(images = it.images.filterNot { image -> image.bitmap === bitmap }) }
                    }
            }
        }
    }
    internal val pendingImageRefs = HashMap<String, PendingImageRef>()
    internal var imageRepairJob: Job? = null
    internal var lastImageRepairAt = 0L

    /** Drop in-flight ref bookkeeping when the connection/session changes: a
     *  response that died with the old socket must not leave its refs marked
     *  pending forever. Rows rebuilt by the next get_messages request again. */
    internal fun resetImageRequests() {
        pendingImageRefs.clear()
        imageRepairJob?.cancel()
        imageRepairJob = null
    }

    /** History search results; the drawer renders them under the session list. */
    var searchHits by mutableStateOf<List<SearchHit>>(emptyList())
        internal set
    var searchLoading by mutableStateOf(false)
        internal set
    var searchHasMore by mutableStateOf(false)
        internal set
    internal var searchJob: Job? = null
    internal var searchRequestId = ""
    internal var searchOffset = 0
    internal var searchAppend = false

    /** In-conversation search, opened from the chat header. */
    var convQuery by mutableStateOf("")
        internal set
    var convHits by mutableStateOf<List<SearchHit>>(emptyList())
        internal set
    var convLoading by mutableStateOf(false)
        internal set
    var convHasMore by mutableStateOf(false)
        internal set
    /** Index of the hit the reader is on, for the "2 / 17" counter. */
    var convIndex by mutableStateOf(-1)
        internal set
    internal var convJob: Job? = null
    internal var convRequestId = ""
    internal var convOffset = 0
    internal var convAppend = false

    /**
     * A message the reader picked from search results. The chat list consumes
     * it, scrolls the row into view and clears it.
     */
    var locateMessageId by mutableStateOf<String?>(null)
        internal set
    /** Timestamp of the same hit: the fallback when the relay did not tag the
     *  message with its session-file id (older relays). */
    var locateMessageAt by mutableStateOf(0L)
        internal set

    // One image batch decodes at a time: a frame can hold ~12 MB of base64,
    // and decoding several concurrently multiplies the bitmap peak.
    internal val imageDataMu = Mutex()
    // key -> byteCount, access-ordered; a 1024 px ARGB bitmap is ~4 MB, so
    // counting entries (48) bounded pixels at ~192 MB instead of memory.
    internal val packImageLru = LinkedHashMap<String, Int>()
    internal var packImageBytes = 0
    internal val imageLoading = mutableSetOf<String>()
    internal val formValues = mutableStateMapOf<String, String>() // "windowId/fieldId" -> value

    var models by mutableStateOf<List<ModelInfo>>(emptyList())
        internal set
    var modelsLoading by mutableStateOf(false)
        internal set
    var showModelPicker by mutableStateOf(false)
        internal set

    internal var nextId = 1
    internal var lastStateRequestId = ""
    internal var lastMessagesRequestId = ""
    internal var lastMessagesRequestAt = 0L
    // True until this connection has loaded the transcript it should show.
    internal var needsHistory = false
    internal var historyHealTried = false
    /**
     * How many messages the current transcript asks for. History is a suffix of
     * the session: the first page is small, pulling at the top doubles it.
     */
    internal var historyWindow = HISTORY_PAGE
    /** First/last raw message indices currently held by the transcript. With
     *  cursor paging an older page is requested with before=historyLoadedStart
     *  so a byte-budgeted relay can walk backward page by page instead of
     *  always re-sending the same newest suffix. */
    internal var historyLoadedStart = 0
    internal var historyLoadedEnd = 0
    /** Relay advertises the `history_before` cursor extension in relay_hello. */
    internal var historyCursorRemote = false
    /** Limit sent with the latest get_messages request; committed to
     *  [historyWindow] only after that reply is applied, so a failed or
     *  superseded older-page request cannot leave the window advanced past the
     *  page actually on screen (which made every later pull a no-op). */
    internal var lastMessagesLimit = HISTORY_PAGE
    /** Exclusive end index sent with the latest get_messages, if any. */
    internal var lastMessagesBefore: Int? = null
    /** Backoff retries for a failed get_messages; reset by a successful one. */
    internal var historyRetries = 0
    internal var historyRetryJob: Job? = null
    /** Messages the relay says the whole session has; clamps the next page at
     *  the end so a 200-message pull never asks past the transcript. */
    internal var historyTotal = 0
    internal var lastCommandsAt = 0L
    internal var modelSwitchAccepted = false
    /** A `new_session` is in flight; the banner stays until it is ready. */
    internal var awaitingNewSession = false
    /** Session the user left when `new_session` was requested. pig swaps its
     *  runtime in place, so a `get_state` reply that still reports this one comes
     *  from the runtime being replaced, not from the new conversation. */
    internal var newSessionFromFile = ""
    internal var newSessionFromId = ""
    internal var newSessionAt = 0L
    /** Model the user picked while the new session was still starting. pig only
     *  replaces its runtime when `new_session` reaches it, so a `set_model` sent
     *  before that lands on the session being replaced and is lost. */
    internal var modelPickedWhileStarting = ""
    /** Session settings picked while new_session replaces the runtime. */
    internal val pendingSessionSettings = mutableListOf<JSONObject>()
    /** Prompts typed while the new session was still starting, in send order. */
    internal val pendingNewSessionPrompts = mutableListOf<JSONObject>()
    /** A toolbar/toggle reload arrived mid-turn; send it silently once idle. */
    internal var pendingSilentReload = false
    // Per-turn live metrics: reset at agent_start, finalized at agent_settled.
    internal var liveTurnActive = false
    internal var liveTurnStartAt = 0L
    internal var liveTurnSteps = 0
    internal var liveTurnOutputTokens = 0L
    internal var liveTurnGenerationMs = 0L
    /** Composer text per session, so switching away never loses a draft. */
    internal val drafts = LinkedHashMap<String, String>()
    internal var draftsFlushedAt = 0L
    /** Last cards each session showed, keyed by session file. setWidget is a
     *  push and no RPC asks for widgets again, so a client that was away for the
     *  push (or for the relay that cached it) would start with no card at all. */
    internal val widgetSnapshots = LinkedHashMap<String, JSONObject>()
    /** Session file the cards in [ui] belong to; "" while no frame arrived. */
    internal var widgetsFile = ""
    /** Connection-scoped attachment handed out by the host's `ui_view_attach`. */
    internal var viewAttachment: Long? = null
    /** Last `ui_view` delivery number applied for [viewAttachment]. */
    internal var viewSeq: Long = -1L
    /** Session identity the current attachment belongs to (sessionId or file). */
    internal var viewSessionKey = ""
    internal var viewAttachInFlight = false
    /** A reattach was requested while one was already in flight. */
    internal var viewAttachWanted = false
    internal var viewAttachPendingId = ""
    internal var viewAttachRetries = 0
    internal var viewResyncPendingId = ""
    internal var viewAttachJob: Job? = null
    /** Mounts of the attached client, keyed by `plugin + NUL + key`. */
    internal val viewMounts = LinkedHashMap<String, ExtViewMount>()
    /** Bindings already reported unsupported to the host (path bindings[i]). */
    internal val viewReportedBindings = LinkedHashSet<String>()
    /** Thinking level to restore once the pending set_model is confirmed. */
    internal var pendingThinkingRestore: String? = null
    /** `provider/model` -> last thinking level the user picked for it. */
    internal var thinkingByModel: Map<String, String> = emptyMap()
    internal val pendingRpcSources = mutableMapOf<String, String>()
    /** Requests that arrived while another dialog was open; answered in order. */
    internal val pendingUiRequests = ArrayDeque<UiRequest>()
    internal var currentAssistant: String? = null
    internal val toolMsgIds = mutableMapOf<String, String>()
    /** Tool calls that only update state (the plan card) and need no card. */
    internal val hiddenToolCalls = mutableSetOf<String>()

    internal var foreground = false
    /** True once the user picked a pack by hand, so relay pushes stop winning. */
    internal var packPinnedByUser = false
    internal var autoReconnectJob: kotlinx.coroutines.Job? = null
    internal var lastPongAt = 0L
    /** Throttles the "delta had no target" log. */
    internal var lastMissLogAt = 0L
    /** Set while a tail-verify request is in flight (one at a time). */
    internal var peekInFlight = false
    /** Id of that request, so its response is recognised in the dispatcher. */
    internal var lastPeekRequestId = ""
    /** Wakes the keepalive loop so a foreground switch re-evaluates its cadence. */
    internal val pingWake = Channel<Unit>(Channel.CONFLATED)
    internal var desiredSessionPath: String? = null
    /**
     * Bumped whenever the conversation being shown changes. A get_messages
     * reply is built off the main thread, so a new session / switch that
     * happens while it builds must invalidate it - otherwise the old
     * transcript is painted into the conversation that just opened.
     */
    internal var sessionEpoch = 0L
    /** Epoch at the time of the latest get_messages request. */
    internal var lastMessagesEpoch = 0L
    internal var restorePending = false
    internal var restoreChecked = false
    internal val liveBuffer = StringBuilder()
    internal val liveThinking = StringBuilder()
    // Rebuilding a multi-KB reasoning string 20×/s while only the answer text
    // streams is pure garbage: keep the last materialised value.
    internal var liveThinkingText = ""
    internal var liveThinkingDirty = false
    internal val toolPartialRaw = mutableMapOf<String, JSONObject>()
    internal var toolFlushScheduled = false
    internal var liveActive = false
    internal var liveFlushScheduled = false
    internal val pendingToolPartials = mutableMapOf<String, String>()
    /** Active running tools replayed by relay before they are persisted to history. */
    internal val pendingRunningTools = linkedMapOf<String, ChatMsg>()

    internal fun builtinCommands(pack: UiPack = ui.uiPack): List<UiCommand> = listOf(
        UiCommand("compact", I18n.t("commands.compact", "压缩上下文", pack)),
        UiCommand("new", I18n.t("commands.new", "新建会话", pack)),
        UiCommand("name", I18n.t("commands.name", "重命名会话：/name 名称", pack)),
        UiCommand(
            "thinking",
            I18n.t("commands.thinking", "思考档位：/thinking <级别>", pack),
        ),
        UiCommand(
            "mode",
            I18n.t("commands.mode", "运行模式：/mode <模式>", pack),
        ),
        UiCommand("model", I18n.t("commands.model", "选择模型", pack)),
        UiCommand("stop", I18n.t("commands.stop", "中止当前输出", pack)),
    )

    init {
        current = this
        AppLog.attach(getApplication<Application>())
        I18n.init(getApplication<Application>())
        // Re-apply the periodic WebDAV job from the stored config: an updated
        // APK may change its constraints/initial delay, and the old request
        // (enqueued by a version that connected alongside the app) must not
        // keep running with its previous shape.
        runCatching { WebDavScheduler.apply(getApplication(), WebDavConfig.from(prefs)) }
        ui = ui.copy(
            webdavReady = WebDavConfig.from(prefs).ready,
            lang = I18n.preference,
        )
        AppLog.fact("relay", "127.0.0.1:$port")
        ui = ui.copy(
            commands = builtinCommands(),
            avatarShadow = if (prefs.contains("avatarShadow")) {
                prefs.getBoolean("avatarShadow", false)
            } else {
                false
            },
            bubbleShadow = if (prefs.contains("bubbleShadow")) {
                prefs.getBoolean("bubbleShadow", true)
            } else {
                true
            },
            showTimestamps = prefs.getBoolean("showTimestamps", false),
            immersive = prefs.getBoolean("immersive", false),
            skinId = prefs.getString("skinId", "").orEmpty(),
            activePackId = initialPackId(),
            contextOverrides = loadContextOverrides(),
            collapsedWidgets = prefs.getStringSet("collapsedWidgets", emptySet())
                ?.toSet() ?: emptySet(),
            notifyDone = prefs.getBoolean("notifyDone", true),
            notifyAttention = prefs.getBoolean("notifyAttention", true),
            notifyError = prefs.getBoolean("notifyError", true),
            notifyCompacted = prefs.getBoolean("notifyCompacted", false),
            notifySound = prefs.getString("notifySound", "system") ?: "system",
            defaultModel = prefs.getString("defaultModel", "").orEmpty(),
            settingsSize = prefs.getString("settingsSize", "standard") ?: "standard",
        )
        thinkingByModel = loadThinkingLevels()
        dismissedWindows.putAll(loadDismissedWindows())
        drafts.putAll(loadDrafts())
        widgetSnapshots.putAll(loadWidgetSnapshots())
        // Upgrades from builds without `packPinned` treated any stored id as a
        // hand-made choice; a fresh install has no `activePackId` at all.
        val pinned = if (prefs.contains("packPinned")) {
            prefs.getBoolean("packPinned", false)
        } else {
            prefs.contains("activePackId")
        }
        packPinnedByUser = pinned && ui.activePackId.isNotBlank()
        refreshLocalPacks()
        // Restore a bundled or imported pack without waiting for the relay push.
        ui.activePackId.takeIf { it.isNotBlank() }?.let { id ->
            val loaded = loadPackFiles(id)
            if (loaded != null && loaded.first.isNotEmpty()) {
                applyPack(loaded.first, loaded.second, loaded.third, "local:$id", announce = false)
            }
        }
        viewModelScope.launch {
            client.connected.collect { connected ->
                ui = ui.copy(
                    connected = connected,
                    status = if (!connected && ui.status == "switching") "" else ui.status,
                )
                if (connected) {
                    lastPongAt = System.currentTimeMillis()
                    syncUiLanguage()
                } else if (
                    viewAttachment != null || viewAttachInFlight ||
                    viewAttachWanted || viewMounts.isNotEmpty()
                ) {
                    // The host ends an attachment with the connection; keep no
                    // stale extension UI around while the socket is down.
                    resetExtensionViews()
                }
                if (!connected) {
                    resetImageRequests()
                    if (!foreground && ui.keepAlive && !client.isConnecting &&
                        (ui.busy || ui.busyBackends.isNotEmpty())
                    ) {
                        viewModelScope.launch {
                            delay(3_000)
                            if (!foreground && ui.keepAlive &&
                                !client.connected.value && !client.isConnecting &&
                                (ui.busy || ui.busyBackends.isNotEmpty())
                            ) {
                                client.connect()
                            }
                        }
                    }
                }
            }
        }
        viewModelScope.launch {
            client.events.collect { event ->
                handle(event)
            }
        }
        // Termux reports the fate of every RUN_COMMAND through the PendingIntent
        // RelayLauncher attaches; a policy violation (fresh install, no
        // allow-external-apps) must surface instead of silently doing nothing.
        viewModelScope.launch {
            RunCommandFeedback.outcomes.collect { handleRunCommandOutcome(it) }
        }
        // Hold the partial wake lock only while a turn runs. Keeping it for the
        // whole service lifetime (the old behaviour) cost battery while idle and
        // stopped the device from reaching deep sleep; the foreground service
        // plus the loopback socket is what actually maintains the connection.
        viewModelScope.launch {
            snapshotFlow { ui.busy }.collect { busy ->
                KeepAliveService.setTurnActive(getApplication(), busy)
            }
        }
        // Loopback TCP has no keepalive: after the phone sleeps or the process
        // is frozen the socket can look alive while the relay is gone. Ping
        // periodically and drop the connection when the pongs stop. The relay is
        // on the same device, so a backgrounded app can back off to 30s instead
        // of waking the CPU every 4s for a round trip that never changes.
        viewModelScope.launch {
            while (true) {
                val interval = if (foreground) PING_FOREGROUND_MS else PING_BACKGROUND_MS
                // A foreground switch must not sit out the 30s background wait:
                // waking early re-reads the cadence instead of keeping a stale one.
                withTimeoutOrNull(interval) { pingWake.receive() }
                if (!client.connected.value) {
                    // While running in the background with KeepAlive enabled,
                    // reconnect the local relay socket if it dropped so done
                    // notifications are still delivered without reopening the app.
                    if (!foreground && ui.keepAlive && !client.isConnecting &&
                        (ui.busy || ui.busyBackends.isNotEmpty())
                    ) {
                        client.connect()
                    }
                    continue
                }
                val now = System.currentTimeMillis()
                // Judge a silent socket against the cadence that actually ran.
                // Sleeping 30s in the background and then applying the 12s
                // foreground limit declared a healthy socket dead, closed it and
                // re-ran the relay on every trip back to the app.
                val limit = maxOf(interval * 2, if (foreground) 12_000L else 90_000L)
                if (lastPongAt > 0 && now - lastPongAt > limit) {
                    lastPongAt = 0
                    client.close()
                    if (foreground) {
                        startAutoReconnect()
                    } else if (ui.keepAlive) {
                        // The keep-alive service exists to hold this connection
                        // while the app is away; not reconnecting here left the
                        // session silently dead and dropped its notifications.
                        client.connect()
                    }
                    continue
                }
                client.send(JSONObject().put("type", "relay_ping").put("id", "ping-${nextId++}"))
            }
        }
    }

    fun connect() {
        val ctx = getApplication<Application>()
        if (!RelayLauncher.hasPermission(ctx)) {
            ui = ui.copy(
                error = str(
                    "error.noPermission",
                    "没有 Termux RUN_COMMAND 权限。请在系统设置里允许本应用调用 Termux，然后点重连。",
                ),
            )
            return
        }
        // Uninstall + data restore replaces the prefs file while this process
        // keeps the token it generated at startup. Prefs is the durable copy
        // and also what the relay was launched with, so adopt it first.
        syncTokenFromPrefs()
        if (runBlockedByTermux) {
            // Every attempt would be refused before exec and Termux posts a
            // notification for each one; wait for the user (or onForeground).
            ui = ui.copy(
                connected = false,
                setup = true,
                setupHint = str(
                    "setup.blockedHint",
                    "Termux 的 allow-external-apps 还没开启，后台命令会被拒绝。" +
                        "点「复制命令」→「打开 Termux」→ 粘贴回车；装好回到这里会自动连接。",
                ),
            )
            return
        }
        val launchError = RelayLauncher.launch(ctx, port, token, cwd)
        if (launchError != null) {
            ui = ui.copy(
                error = str("error.relayLaunch", "无法启动 pig-relay：{error}")
                    .replace("{error}", launchError ?: ""),
                setup = true,
                setupHint = launchError,
            )
            return
        }
        ui = ui.copy(error = null)
        client.close()
        client.connect()
        viewModelScope.launch {
            // A leftover relay from an older install may still hold the port
            // and reject our token; it exits on the bad auth. Retry the launch
            // so the fresh relay can bind.
            repeat(3) {
                delay(1500)
                if (!client.connected.value && !runBlockedByTermux) {
                    RelayLauncher.launch(ctx, port, token, cwd)
                }
            }
        }
    }

    /**
     * Replace the relay process with the binary on disk. Needed after updating
     * the Termux side: the running relay keeps its old code until restarted.
     * The current pig is a child of the relay, so this waits for an idle turn.
     */
    fun restartRelay() {
        AppLog.event("vm", "restart relay requested")
        if (ui.busy || ui.status == "compacting") {
            ui = ui.copy(
                toast = str("toast.relayRestartBusy", "本轮结束后再重启 relay"),
            )
            return
        }
        val ctx = getApplication<Application>()
        val error = RelayLauncher.restart(ctx, port, token, cwd)
        if (error != null) {
            ui = ui.copy(
                toast = str("toast.relayRestartFailed", "重启 relay 失败：{error}")
                    .replace("{error}", error),
            )
            return
        }
        ui = ui.copy(
            connected = false,
            status = "restoring",
            toast = str("toast.relayRestarting", "relay 已重启，正在重连…"),
        )
        client.close()
        client.connect()
    }

    // ---- Backup, restore and uninstall ----------------------------------

    /**
     * Streams a backup into Download/Pig. Returns false on Android < 10, where
     * the caller has to ask through the system file picker instead.
     */
    fun exportBackupToDownload(includeSessions: Boolean, includeUi: Boolean): Boolean {
        val target = BackupExporter.create(
            getApplication(),
            BackupExporter.suggestedName(),
        ) ?: return false
        runBackupExport(target.uri, includeSessions, includeUi, target)
        return true
    }

    /** Export to a URI picked by the user (older Android, or a chosen folder). */
    fun exportBackupToUri(uri: Uri, includeSessions: Boolean, includeUi: Boolean) =
        runBackupExport(uri, includeSessions, includeUi, null)

    /**
     * Restores an archive the user picked. Destructive by nature: the settings
     * dialog confirms first, and the relay makes its own automatic backup of
     * `~/.pig` before extracting anything.
     */
    fun importBackup(uri: Uri, name: String) {
        val ctx = getApplication<Application>()
        startRestore(
            name = name,
            size = {
                runCatching {
                    ctx.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length }
                }.getOrNull() ?: -1L
            },
            open = {
                ctx.contentResolver.openInputStream(uri) ?: error(I18n.t("error.openBackup", "打不开备份文件"))
            },
        )
    }

    /**
     * Restores an archive from any stream. [open] is called on the IO thread so
     * a WebDAV download and a file picker share the same path.
     *
     * Returns false when the restore was refused before it started.
     */
    fun startRestore(name: String, size: () -> Long, open: () -> java.io.InputStream): Boolean {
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
        AppLog.event("backup", "restore start $name")
        ui = ui.copy(
            maintenanceBusy = true,
            maintenanceLabel = str("backup.importing", "正在恢复备份…"),
            maintenanceSent = 0,
            maintenanceTotal = 0,
        )
        viewModelScope.launch {
            var lastUi = 0L
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val bytes = runCatching { size() }.getOrDefault(-1L)
                    open().use { stream ->
                        client.restoreBackup(stream, name, bytes) { sent, total ->
                            // Runs on Dispatchers.IO; publish on Main (see the
                            // export callback above).
                            val now = System.currentTimeMillis()
                            if (now - lastUi > 400) {
                                lastUi = now
                                viewModelScope.launch {
                                    ui = ui.copy(
                                        maintenanceSent = sent,
                                        maintenanceTotal = total,
                                    )
                                }
                            }
                        }
                    }
                }
            }
            AppLog.event(
                "backup",
                "restore ${if (result.isSuccess) "ok" else "failed: " +
                    (result.exceptionOrNull()?.message ?: "?")}",
            )
            finishRestore(
                result.map {
                    Restored(
                        entries = it.optInt("entries"),
                        backup = it.optString("backup"),
                        warning = it.optString("warning"),
                        settingsFixed = it.optJSONArray("settingsFixed")?.length() ?: 0,
                        chain = 1,
                    )
                },
            )
        }
        return true
    }

    fun webDavConfig(): WebDavConfig = WebDavConfig.from(prefs)

    fun saveWebDav(config: WebDavConfig) {
        WebDavConfig.save(prefs, config)
        WebDavScheduler.apply(getApplication(), WebDavConfig.from(prefs))
        ui = ui.copy(
            webdavBusy = false,
            webdavReady = config.ready,
            webdavMessage = str("webdav.saved", "已保存"),
            webdavMessageError = false,
            toast = str("webdav.savedToast", "WebDAV 设置已保存"),
        )
    }

    /**
     * "Sync now" outside the dialog: one upload with the saved config. Same
     * path as the dialog button, so both report through the toast.
     */
    fun syncNowWebDav() {
        val config = WebDavConfig.from(prefs)
        AppLog.event(
            "webdav",
            "sync now tapped: ready=${config.ready} relay=${client.connected.value} " +
                "backupRemote=${ui.backupRemote} busy=${ui.webdavBusy}",
        )
        if (!config.ready) {
            val text = str("webdav.notConfigured", "先在设置里配置 WebDAV 服务器")
            ui = ui.copy(toast = text, webdavMessage = text, webdavMessageError = true)
            bubble(text)
            return
        }
        backupNowWebDav(config, notify = true)
    }

    fun testWebDav(config: WebDavConfig) = webDavRun {
        WebDavClient.test(config)
        str("webdav.testOk", "连接成功，目录可写")
    }

    /**
     * One manual upload. Scheduled runs live in [WebDavBackupWorker]: they open
     * their own relay connection because no UI is there to own one.
     */
    fun backupNowWebDav(
        config: WebDavConfig,
        notify: Boolean = false,
        forceFull: Boolean = false,
    ) {
        if (!client.connected.value || !ui.backupRemote) {
            val text = str(
                "backup.needRelay",
                "需要新版 relay 才能导出备份：重装 Termux 组件后重启 relay",
            )
            AppLog.event(
                "webdav",
                "backup skipped: relay=${client.connected.value} backupRemote=${ui.backupRemote}",
            )
            ui = ui.copy(toast = text, webdavMessage = text, webdavMessageError = true)
            if (notify) bubble(text)
            return
        }
        if (ui.webdavBusy || ui.maintenanceBusy) {
            AppLog.event("webdav", "backup skipped: busy=${ui.webdavBusy} maintenance=${ui.maintenanceBusy}")
            val text = str("webdav.busy", "处理中…")
            if (notify) bubble(text)
            return
        }
        AppLog.event("webdav", "backup start: ${webDavTarget(config)} dir=${config.dir} keep=${config.keep}")
        val started = str("webdav.uploading", "正在打包并上传…")
        ui = ui.copy(
            webdavBusy = true,
            webdavMessage = started,
            webdavMessageError = false,
        )
        // Instant confirmation that the tap landed, above the dialog.
        if (notify) bubble(started)
        viewModelScope.launch {
            val ctx = getApplication<Application>()
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    WebDavBackupFlow.upload(client, config, ctx.cacheDir, forceFull)
                }
            }
            ui = result.fold(
                onSuccess = { uploaded ->
                    val name = uploaded.name
                    val removed = uploaded.pruned
                    val extra = if (removed > 0) {
                        str("webdav.pruned", "，清理 {n} 个旧备份").replace("{n}", removed.toString())
                    } else {
                        ""
                    }
                    val kind = if (uploaded.kind == "inc") {
                        str("webdav.kindInc", "增量")
                    } else {
                        str("webdav.kindFull", "完整")
                    }
                    val message = str("webdav.uploaded", "已上传 {name}（{size}）{extra}")
                        .replace("{name}", name)
                        .replace("{size}", formatSize(uploaded.bytes))
                        .replace("{extra}", "（$kind）$extra")
                    AppLog.event("webdav", "backup ok: $name (${uploaded.bytes} bytes), pruned $removed")
                    if (notify) bubble(message)
                    ui.copy(
                        webdavBusy = false,
                        webdavMessage = message,
                        webdavMessageError = false,
                        toast = str("webdav.uploadedToast", "WebDAV 备份完成"),
                    )
                },
                onFailure = { error ->
                    val text = error.message ?: error.toString()
                    AppLog.event(
                        "webdav",
                        "backup failed: ${error.javaClass.simpleName}: ${error.message}",
                    )
                    // The dialog is often closed when "sync now" runs: the row
                    // status and the toast (or a real toast above the dialog)
                    // have to carry the reason.
                    if (notify) bubble(text)
                    ui.copy(
                        webdavBusy = false,
                        webdavMessage = text,
                        webdavMessageError = true,
                        toast = text,
                    )
                },
            )
            runCatching { withContext(Dispatchers.IO) { WebDavClient.listAll(config) } }
                .onSuccess { ui = ui.copy(webdavBackups = it) }
        }
    }

    fun loadWebDavBackups(config: WebDavConfig) {
        webDavRun {
            val list = WebDavClient.listAll(config)
            ui = ui.copy(webdavBackups = list)
            if (list.isEmpty()) {
                str("webdav.none", "远端还没有备份")
            } else {
                str("webdav.count", "找到 {n} 个备份").replace("{n}", list.size.toString())
            }
        }
    }

    /** Removes one archive from the server and drops it from the list. */
    fun deleteWebDav(config: WebDavConfig, name: String, folder: String = "") {
        webDavRun {
            // The delete itself must work when the index is unreadable; the
            // dependency check is a safety net, not a prerequisite.
            val index = runCatching { WebDavClient.readIndex(config, folder) }.getOrNull()
            val dependents = index?.entries?.filter { it.base == name }.orEmpty()
            if (dependents.isNotEmpty()) {
                throw IllegalStateException(
                    I18n.t("error.backupHasDependents", "有更新的增量备份依赖它：{names}")
                        .replace("{names}", dependents.joinToString { it.name }),
                )
            }
            AppLog.event("webdav", "delete $name folder=${folder.ifBlank { "main" }}")
            WebDavClient.delete(config, name, folder)
            if (index != null) {
                WebDavClient.writeIndex(
                    config,
                    index.copy(entries = index.entries.filterNot { it.name == name }),
                    folder,
                )
            }
            ui = ui.copy(
                webdavBackups = ui.webdavBackups.filterNot {
                    it.name == name && it.folder == folder
                },
            )
            str("webdav.deleted", "已删除 {name}").replace("{name}", name)
        }
    }

    /**
     * Restores a WebDAV archive. An increment is never restored alone: its
     * whole chain is downloaded concurrently (four at a time) and applied to
     * the relay oldest first, so the tree matches the moment that archive was
     * written.
     */
    fun restoreWebDav(config: WebDavConfig, name: String, folder: String = "") {
        // The name comes from the server's PROPFIND listing. Reject anything
        // that could escape cacheDir after URL-decoding.
        if (name.contains('/') || name.contains('\\') || name.contains("..")) {
            ui = ui.copy(
                webdavBusy = false,
                webdavMessage = I18n.t("webdav.invalidBackupName", "备份文件名不合法"),
                webdavMessageError = true,
            )
            return
        }
        if (ui.webdavBusy || ui.maintenanceBusy) return
        startChainRestore(config, name, folder)
    }

    /**
     * A scheduled upload on the live connection. Returns null when the app is
     * not attached to the relay; the background worker then waits or starts
     * the relay instead of opening a second connection (which would fight this
     * one for the relay's single client slot).
     */
    suspend fun scheduledWebDavBackup(config: WebDavConfig): String? {
        if (!client.connected.value || !ui.backupRemote) return null
        val ctx = getApplication<Application>()
        val uploaded = WebDavBackupFlow.upload(client, config, ctx.cacheDir)
        return uploaded.name
    }

    /**
     * Stops pig and the relay and deletes their binaries; [purgeData] also
     * removes `~/.pig`. The Termux result arrives through RunCommandFeedback.
     */
    fun uninstallPig(purgeData: Boolean) {
        if (ui.maintenanceBusy) {
            ui = ui.copy(toast = str("backup.busy", "已有备份任务在进行"))
            return
        }
        if (ui.busy || ui.status == "compacting") {
            ui = ui.copy(toast = str("backup.uninstallBusy", "本轮结束后再卸载"))
            return
        }
        val error = RelayLauncher.uninstall(getApplication(), purgeData, cwd)
        if (error != null) {
            ui = ui.copy(
                toast = str("backup.uninstallFailed", "卸载失败：{error}")
                    .replace("{error}", error),
            )
            return
        }
        uninstallPurge = purgeData
        AppLog.event("vm", "uninstall requested purge=$purgeData")
        ui = ui.copy(
            maintenanceBusy = true,
            maintenanceLabel = str("backup.uninstalling", "正在卸载…"),
            maintenanceSent = 0,
            maintenanceTotal = 0,
        )
        // The relay is about to die with its binary: stop reconnecting, or a
        // retry would race the deletion and relaunch a half-removed install.
        autoReconnectJob?.cancel()
        autoReconnectJob = null
        client.close()
    }

    internal var uninstallPurge = false

    /** Called from Activity.onResume: resume the relay/session after a lock or process freeze. */
    fun onForeground() {
        foreground = true
        // Coming back from Termux is the moment the user could have enabled
        // allow-external-apps, so allow one more launch attempt.
        runBlockedByTermux = false
        notifications.clear()
        if (liveActive) {
            val id = currentAssistant
            if (id != null) {
                update(id) { it.copy(text = liveBuffer.toString(), thinking = liveThinkingValue()) }
            }
        }
        if (toolPartialRaw.isNotEmpty()) {
            flushToolPartials()
        }
        val ctx = getApplication<Application>()
        if (prefs.getBoolean("keepalive", true)) {
            KeepAliveService.start(ctx)
        } else {
            KeepAliveService.stop(ctx)
        }
        if (!RelayLauncher.hasPermission(ctx)) {
            ui = ui.copy(
                error = str(
                    "error.noPermission",
                    "没有 Termux RUN_COMMAND 权限。请在系统设置里允许本应用调用 Termux，然后点重连。",
                ),
            )
            return
        }
        if (client.connected.value) {
            lastPongAt = System.currentTimeMillis()
            client.send(JSONObject().put("type", "relay_ping").put("id", "ping-${nextId++}"))
            pingWake.trySend(Unit)
            return
        }
        startAutoReconnect()
    }

    /** Called from Activity.onPause: stop retrying while the app is in the background. */
    fun onBackground() {
        foreground = false
        saveDrafts(force = true)
        autoReconnectJob?.cancel()
        autoReconnectJob = null
        // Switch the keepalive to its slow cadence now instead of after the
        // current foreground wait.
        pingWake.trySend(Unit)
    }

    internal fun startAutoReconnect() {
        if (autoReconnectJob?.isActive == true) return
        autoReconnectJob = viewModelScope.launch {
            // Give a still-running relay a chance to answer before asking Termux
            // to run another one: a duplicate exits with "address already in
            // use", posts a Termux notification, and the relaunch killed the
            // parked pig processes for no reason.
            var nextLaunch = System.currentTimeMillis() + RELAY_RELAUNCH_GRACE_MS
            while (foreground && !client.connected.value) {
                val ctx = getApplication<Application>()
                if (!RelayLauncher.hasPermission(ctx)) break
                if (runBlockedByTermux) break
                if (!client.isConnecting) connect()
                val now = System.currentTimeMillis()
                if (now >= nextLaunch) {
                    // The relay may have been killed with the app process; keep
                    // asking Termux to run it until the socket comes back.
                    RelayLauncher.launch(ctx, port, token, cwd)
                    nextLaunch = now + 8_000
                }
                delay(1_000)
            }
        }
    }

    /**
     * App-data restore (uninstall + restore, adb backup) can swap the prefs
     * file under a running process, leaving [token] stale. Prefs is the copy
     * the relay was launched with, so adopt it before reconnecting.
     */
    internal fun syncTokenFromPrefs() {
        val stored = prefs.getString("token", null)?.takeIf { it.isNotBlank() } ?: return
        if (stored == token) return
        token = stored
        client.token = stored
    }

    internal var lastTokenRecoveryAt = 0L
    /** Set when Termux refused RUN_COMMAND; stops the retry loop from spamming it. */
    internal var runBlockedByTermux = false
    internal var warnedMissingExtensions = ""
    internal var warnedIncompleteRelayPack = false

    internal fun isCommandRegistered(command: String): Boolean {
        val name = command.trim().removePrefix("/").substringBefore(' ').trim()
        if (name.isEmpty()) return false
        return ui.commands.any { it.name == name }
    }

    /**
     * `pig install` failures are only a one-line warning in pig's own stderr
     * ("Could not install: …"), after which the backend runs with built-ins
     * only. Say it in the app, once per set of missing commands.
     */
    internal fun warnMissingExtensions(missing: List<String>) {
        val key = missing.joinToString(",")
        if (key == warnedMissingExtensions) return
        warnedMissingExtensions = key
        AppLog.event("vm", "missing extension commands: ${missing.joinToString(",")}")
        val text = str(
            "error.extensionsMissing",
            "pig 的扩展没加载：{commands} 不可用。在 Termux 里运行 pig update" +
                "（缺 Go 先 pkg install golang），然后重启 relay。",
        ).replace("{commands}", missing.joinToString(" ") { "/$it" })
        ui = ui.copy(error = text, toast = text)
    }

    /**
     * `auth failed: bad token` means the relay listening on our port was
     * started with another secret (hand-run relay, or one left over from
     * before a reinstall). Try the copy on disk first; if that is already what
     * we sent, replace the relay process with one using our token.
     */
    internal fun recoverFromBadToken() {
        val now = System.currentTimeMillis()
        if (now - lastTokenRecoveryAt < 10_000) return
        lastTokenRecoveryAt = now
        val before = token
        syncTokenFromPrefs()
        if (token != before) {
            ui = ui.copy(error = null, setup = false, setupHint = null)
            client.close()
            client.connect()
            return
        }
        val ctx = getApplication<Application>()
        val error = RelayLauncher.restart(ctx, port, token, cwd)
        if (error != null) {
            ui = ui.copy(
                error = str("error.relayBadToken", "relay token 不一致，且无法重启 relay：{error}")
                    .replace("{error}", error),
                setup = true,
                setupHint = error,
            )
            return
        }
        ui = ui.copy(error = null, setup = false, setupHint = null)
        client.close()
        client.connect()
    }

    internal fun savedSession(): String? =
        prefs.getString("lastSessionFile", null)?.takeIf { it.isNotBlank() }

    internal fun rememberSession(path: String) {
        if (path.isBlank()) return
        if (savedSession() != path) prefs.edit().putString("lastSessionFile", path).apply()
        markVisited(path)
    }

    internal fun resetTurnStats() {
        liveTurnActive = false
        liveTurnStartAt = 0L
        liveTurnSteps = 0
        liveTurnOutputTokens = 0L
        liveTurnGenerationMs = 0L
    }

    internal fun beginTurnIfNeeded() {
        if (liveTurnActive) return
        liveTurnActive = true
        liveTurnStartAt = System.currentTimeMillis()
        liveTurnSteps = 0
        liveTurnOutputTokens = 0L
        liveTurnGenerationMs = 0L
    }

    internal fun accumulateTurnMessage(message: JSONObject) {
        if (message.optString("role") != "assistant") return
        beginTurnIfNeeded()
        liveTurnSteps += 1
        val output = message.optJSONObject("usage")?.optLong("output", 0L) ?: 0L
        if (output > 0) liveTurnOutputTokens += output
        val duration = message.optLong("durationMs", 0L)
        if (duration > 0) liveTurnGenerationMs += duration
    }

    internal fun finalizeTurnSummary() {
        if (!liveTurnActive) return
        val steps = liveTurnSteps
        val output = liveTurnOutputTokens
        val generation = liveTurnGenerationMs
        val wall = (System.currentTimeMillis() - liveTurnStartAt).coerceAtLeast(0L)
        val id = "sum-live-$liveTurnStartAt"
        resetTurnStats()
        if (steps <= 0) return
        // A history rebuild may already have inserted the same turn's footer.
        if (messages.lastOrNull()?.summary?.steps == steps &&
            messages.lastOrNull()?.summary?.outputTokens == output
        ) return
        append(
            ChatMsg(
                id = id,
                role = Role.SUMMARY,
                at = System.currentTimeMillis(),
                summary = TurnSummary(
                    durationMs = wall,
                    steps = steps,
                    outputTokens = output,
                    generationMs = generation,
                ),
            ),
        )
    }

    internal fun clearLive() {
        hiddenToolCalls.clear()
        liveActive = false
        liveBuffer.setLength(0)
        liveThinking.setLength(0)
        liveThinkingText = ""
        liveThinkingDirty = false
    }

    /** Debug entry point: drop session notifications without foregrounding. */
    fun clearNotifications() {
        notifications.clear()
    }

    fun setNotifySound(choice: String) {
        notifications.setSoundChoice(choice)
        ui = ui.copy(notifySound = notifications.soundChoice())
    }

    /** The app notification settings page: manage done/alerts channels, sound, banner & vibration. */
    fun openNotificationSettings() {
        val context = getApplication<Application>()
        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
    }

    fun setNotifyPref(name: String, enabled: Boolean) {
        prefs.edit().putBoolean(name, enabled).apply()
        ui = when (name) {
            "notifyDone" -> ui.copy(notifyDone = enabled)
            "notifyAttention" -> ui.copy(notifyAttention = enabled)
            "notifyError" -> ui.copy(notifyError = enabled)
            "notifyCompacted" -> ui.copy(notifyCompacted = enabled)
            else -> ui
        }
    }

    internal fun sessionLabel(): String =
        ui.sessions.firstOrNull { it.path == ui.sessionFile }?.name?.takeIf { it.isNotBlank() }
            ?: str("notification.session", "Pig 会话")

    /** First line of [text], clipped: a notification is not a transcript. */
    internal fun preview(text: String, max: Int = 160): String {
        val line = text.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
        return if (line.length > max) line.take(max - 1) + "…" else line
    }

    internal fun notifySession(kind: SessionNotifications.Kind, title: String, text: String) {
        if (foreground || text.isBlank()) return
        notifications.notify(kind, ui.sessionFile.ifBlank { ui.sessionId }, title, text)
    }

    internal fun markVisited(path: String) {
        if (path.isBlank()) return
        val current = prefs.getStringSet("visitedSessions", emptySet()) ?: emptySet()
        if (path in current) return
        val next = current + path
        if (next.size <= 400 || ui.sessions.isEmpty()) {
            prefs.edit().putStringSet("visitedSessions", next).apply()
            return
        }
        // Keep only sessions the list still knows about (plus the current one);
        // otherwise the set grows for the lifetime of the install.
        val known = ui.sessions.mapTo(mutableSetOf()) { it.path }
        known.add(path)
        if (ui.sessionFile.isNotBlank()) known.add(ui.sessionFile)
        prefs.edit()
            .putStringSet("visitedSessions", next.filterTo(mutableSetOf()) { it in known })
            .apply()
    }

    fun reconnect() {
        // An explicit retry, so lift the "Termux refused RUN_COMMAND" latch: the
        // user may have just enabled allow-external-apps in Termux.
        runBlockedByTermux = false
        client.close()
        connect()
    }

    /**
     * Reinstall the relay that belongs to this APK and activate it. The
     * installer pins the app's own tag, so it upgrades an old relay (and keeps
     * a newer one thanks to the script's version check).
     */
    fun updateRelay() {
        if (ui.installRunning) {
            ui = ui.copy(toast = str("relay.updateRunning", "安装或更新已经在进行"))
            return
        }
        if (ui.busy || ui.status == "compacting") {
            ui = ui.copy(toast = str("relay.updateBusy", "本轮结束后再更新 relay"))
            return
        }
        val ctx = getApplication<Application>()
        relayUpdatePending = true
        if (!RelayLauncher.hasPermission(ctx)) {
            // No RUN_COMMAND: hand over the command. The new relay reports the
            // installer's status file on its own once it is running.
            ui = ui.copy(setup = true)
            copyInstallCommandAndOpen()
            return
        }
        AppLog.event(
            "vm",
            "relay update requested (app $appVersion, relay ${ui.relayVersion.ifBlank { "unknown" }})",
        )
        bootstrap()
    }

    /** Dotted numeric compare; null when either side is not a release version. */
    fun bootstrap() {
        AppLog.event("vm", "install requested (bootstrap)")
        val error = RelayLauncher.bootstrap(getApplication(), cwd)
        runBlockedByTermux = false
        ui = ui.copy(
            setup = error == null,
            setupHint = error,
            installRunning = error == null,
            installStartedAt = if (error == null) System.currentTimeMillis() else ui.installStartedAt,
            toast = error ?: str("toast.setupStarted", "已在 Termux 里开始安装，完成前可以先看上面的进度"),
        )
    }

    /**
     * Fresh installs cannot use RUN_COMMAND at all, so the dialog hands the
     * install command to the user instead: copy here, paste in Termux. The
     * staged progress starts right away and ends when the relay answers.
     */
    fun copyInstallCommand() {
        val ctx = getApplication<Application>()
        val clipboard = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(
            ClipData.newPlainText("Pig install", RelayLauncher.installCommand(ctx)),
        )
        ui = ui.copy(
            installRunning = true,
            installStartedAt = System.currentTimeMillis(),
            setupHint = null,
            toast = str("toast.installCopied", "命令已复制：在 Termux 里粘贴并回车"),
        )
    }

    /** Copy the install one-liner, then bring Termux up so it is one paste away. */
    fun copyInstallCommandAndOpen() {
        copyInstallCommand()
        openTermux()
    }

    /**
     * Paste-in-the-terminal one-liner that only enables `allow-external-apps`.
     * Shown when Termux refused a RUN_COMMAND: until that switch is on nothing
     * else can run, and after it the app installs by itself with progress.
     */
    fun copyExternalAppsCommand() {
        val ctx = getApplication<Application>()
        val clipboard = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(
            ClipData.newPlainText("Pig termux", RelayLauncher.enableExternalAppsCommand()),
        )
        ui = ui.copy(toast = str("toast.externalAppsCopied", "命令已复制：在 Termux 里粘贴并回车"))
    }

    fun copyExternalAppsAndOpen() {
        copyExternalAppsCommand()
        openTermux()
    }

    fun dismissSetup() {
        ui = ui.copy(setup = false)
    }

    fun openTermux() {
        if (!RelayLauncher.openTermux(getApplication())) {
            RelayLauncher.openTermuxInstallPage(getApplication())
        }
    }

    fun openTermuxInstallPage() {
        RelayLauncher.openTermuxInstallPage(getApplication())
    }

    fun openAppSettings() {
        RelayLauncher.openAppSettings(getApplication())
    }

    /** Long-press on a tool chip: apply that mode to every tool card. */
    fun setToolMode(mode: String) {
        if (mode !in setOf("collapsed", "summary", "expanded")) return
        val label = when (mode) {
            "collapsed" -> str("tool.collapse", "收起")
            "expanded" -> str("tool.expand", "展开")
            else -> str("tool.summary", "摘要")
        }
        ui = ui.copy(toolMode = mode, toast = str("toast.toolModeAll", "已应用到全部工具：{mode}").replace("{mode}", label))
    }

    fun copyText(text: String) {
        if (text.isBlank()) return
        val manager = getApplication<Application>()
            .getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        manager.setPrimaryClip(ClipData.newPlainText("Pig", text))
        ui = ui.copy(toast = str("toast.copied", "已复制"))
    }

    fun setKeepAlive(enabled: Boolean) {
        prefs.edit().putBoolean("keepalive", enabled).apply()
        if (enabled) {
            KeepAliveService.start(getApplication())
        } else {
            KeepAliveService.stop(getApplication())
        }
        ui = ui.copy(
            keepAlive = enabled,
            toast = if (enabled) {
                str("toast.keepAliveOn", "后台保活已开启")
            } else {
                str("toast.keepAliveOff", "后台保活已关闭")
            },
        )
    }

    fun setAvatarShadow(enabled: Boolean) {
        prefs.edit().putBoolean("avatarShadow", enabled).apply()
        ui = ui.copy(avatarShadow = enabled)
    }

    fun setBubbleShadow(enabled: Boolean) {
        prefs.edit().putBoolean("bubbleShadow", enabled).apply()
        ui = ui.copy(bubbleShadow = enabled)
    }

    fun setShowTimestamps(enabled: Boolean) {
        prefs.edit().putBoolean("showTimestamps", enabled).apply()
        ui = ui.copy(showTimestamps = enabled)
    }

    fun setImmersive(enabled: Boolean) {
        prefs.edit().putBoolean("immersive", enabled).apply()
        ui = ui.copy(immersive = enabled)
    }

    internal val packsDir: File
        get() = File(getApplication<Application>().filesDir, "ui-packs")

    /**
     * Pack used on a fresh install: the bundled theme, so a new APK does not
     * look plain before Termux pushes anything. It steps aside for the first
     * relay push (see [packPinnedByUser]).
     */
    internal val defaultPackId get() = "${BUNDLED_PREFIX}compact"

    /** Rescan bundled + `files/ui-packs/` and refresh the manager list. */
    fun refreshLocalPacks() {
        val bundled = bundledPacks()
        val dir = packsDir
        val imported = if (!dir.isDirectory) {
            emptyList()
        } else {
            dir.listFiles()
                ?.filter { it.isDirectory }
                ?.mapNotNull { pack ->
                    val manifest = runCatching {
                        JSONObject(File(pack, "manifest.json").readText())
                    }.getOrNull() ?: return@mapNotNull null
                    var count = 0
                    pack.walkTopDown().forEach { if (it.isFile) count++ }
                    LocalPackInfo(
                        id = pack.name,
                        name = manifest.optString("name").ifBlank { pack.name },
                        version = manifest.optInt("version", 1),
                        files = count,
                        importedAt = pack.lastModified(),
                    )
                }
                ?.sortedBy { it.name.lowercase() }
                ?: emptyList()
        }
        val packs = bundled + imported
        ui = ui.copy(localPacks = packs)
        val active = prefs.getString("activePackId", "").orEmpty()
        if (active.isNotBlank() && packs.none { it.id == active }) {
            selectPack("")
        }
    }

    /** Switch the active pack: `""` = relay pack, a bundled id, or an imported pack id. */
    fun selectPack(id: String) {
        if (id == ui.activePackId) {
            // Tapping the already-active pack is how the user pins the
            // first-launch default against later relay pushes.
            if (id.isNotBlank() && !packPinnedByUser) {
                packPinnedByUser = true
                prefs.edit().putBoolean("packPinned", true).apply()
            }
            return
        }
        packPinnedByUser = id.isNotBlank()
        prefs.edit()
            .putString("activePackId", id)
            .putBoolean("packPinned", packPinnedByUser)
            .apply()
        if (id.isBlank()) {
            ui = ui.copy(activePackId = "")
            if (relayFiles.isNotEmpty()) {
                applyPackAsync(relayFiles, relayAssets, relayHashes, relayHash, announce = true)
            }
            return
        }
        val files = loadPackFiles(id)
        if (files == null || files.first.isEmpty()) {
            ui = ui.copy(toast = str("toast.skinMissing", "皮肤包不存在：{id}").replace("{id}", id))
            refreshLocalPacks()
            return
        }
        ui = ui.copy(activePackId = id)
        applyPackAsync(files.first, files.second, files.third, "local:$id", announce = true)
    }

    /** Delete an imported pack; if it is active, switch back to the relay pack first. */
    fun deletePack(id: String) {
        if (id.startsWith(BUNDLED_PREFIX)) {
            // Bundled packs are part of the APK; only the selection can change.
            ui = ui.copy(toast = str("pack.bundledReadOnly", "内置 pack 不能删除"))
            return
        }
        if (!Regex("^[a-zA-Z0-9\\u4e00-\\u9fa5._-]{1,64}$").matches(id) || id == "." || id == "..") {
            ui = ui.copy(toast = str("pack.deleteFailed", "删除失败：{error}").replace("{error}", id))
            return
        }
        val target = File(packsDir, id)
        if (!target.isDirectory) {
            refreshLocalPacks()
            ui = ui.copy(toast = str("toast.packDeleted", "已删除：{name}").replace("{name}", id))
            return
        }
        if (ui.activePackId == id) {
            selectPack("")
            if (relayFiles.isEmpty()) {
                ui = ui.copy(
                    uiPack = UiPack(),
                    uiPackHash = "",
                    uiPackFiles = 0,
                    skinId = "",
                    activePackId = "",
                )
            }
        }
        val name = ui.localPacks.firstOrNull { it.id == id }?.name ?: id
        val ok = runCatching { target.deleteRecursively() }.getOrDefault(false)
        refreshLocalPacks()
        ui = ui.copy(
            toast = if (ok) {
                str("toast.packDeleted", "已删除：{name}").replace("{name}", name)
            } else {
                str("pack.deleteFailed", "删除失败：{error}").replace("{error}", id)
            },
        )
    }

    /** Import a `.zip` exported from a UI pack directory. */
    fun importPackZip(uri: Uri) {
        val ctx = getApplication<Application>()
        viewModelScope.launch(Dispatchers.IO) {
            // A pack is a theme; it has no business expanding to gigabytes. A
            // small deflate bomb or a zip with a million entries would fill
            // /data before installPack ever runs. The staging directory is
            // removed on every path, including a rejected import.
            val staging = File(ctx.cacheDir, "pack-import-${System.nanoTime()}")
            val result = runCatching {
                staging.mkdirs()
                var entries = 0
                var total = 0L
                ctx.contentResolver.openInputStream(uri)?.use { input ->
                    ZipInputStream(input.buffered()).use { zip ->
                        var entry = zip.nextEntry
                        while (entry != null) {
                            val name = entry.name.replace('\\', '/')
                            if (!entry.isDirectory && name.isNotBlank() &&
                                !name.startsWith("/") && !name.split('/').contains("..")
                            ) {
                                entries++
                                if (entries > PACK_IMPORT_MAX_ENTRIES) {
                                    error(I18n.t("pack.tooManyEntries", "压缩包条目太多（上限 {max}）").replace("{max}", PACK_IMPORT_MAX_ENTRIES.toString()))
                                }
                                val target = File(staging, name)
                                target.parentFile?.mkdirs()
                                target.outputStream().use { out ->
                                    val buffer = ByteArray(64 * 1024)
                                    var fileBytes = 0L
                                    while (true) {
                                        val read = zip.read(buffer)
                                        if (read < 0) break
                                        fileBytes += read
                                        total += read
                                        if (fileBytes > PACK_IMPORT_MAX_FILE) {
                                            error(I18n.t("pack.entryTooLarge", "压缩包里有单个文件过大"))
                                        }
                                        if (total > PACK_IMPORT_MAX_BYTES) {
                                            error(
                                            I18n.t("pack.extractedTooLarge", "压缩包解压后过大（上限 {mb} MB）")
                                                .replace("{mb}", (PACK_IMPORT_MAX_BYTES / 1024 / 1024).toString()),
                                        )
                                        }
                                        out.write(buffer, 0, read)
                                    }
                                }
                            }
                            zip.closeEntry()
                            entry = zip.nextEntry
                        }
                    }
                } ?: error(I18n.t("pack.unreadable", "无法读取文件"))
                // Some exports wrap everything in one top-level directory.
                var root = staging
                val kids = staging.listFiles().orEmpty()
                if (kids.size == 1 && kids[0].isDirectory &&
                    !File(kids[0], "manifest.json").exists()
                ) {
                    root = kids[0]
                } else if (kids.size == 1 && kids[0].isDirectory) {
                    root = kids[0]
                }
                require(File(root, "manifest.json").isFile) { I18n.t("pack.noManifestInZip", "压缩包里没有 manifest.json") }
                installPack(root)
            }
            staging.deleteRecursively()
            withContext(Dispatchers.Main) {
                result.onSuccess { id ->
                    refreshLocalPacks()
                    selectPack(id)
                    ui = ui.copy(
                        toast = str("toast.packImported", "已导入皮肤包：{id}").replace("{id}", id),
                    )
                }.onFailure {
                    ui = ui.copy(
                        toast = str("toast.packImportFailed", "导入失败：{error}")
                            .replace("{error}", it.message ?: ""),
                    )
                }
            }
        }
    }

    /** Import a directory picked with the system folder chooser. */
    fun importPackTree(uri: Uri) {
        val ctx = getApplication<Application>()
        viewModelScope.launch(Dispatchers.IO) {
            val staging = File(ctx.cacheDir, "pack-import-${System.nanoTime()}")
            val result = runCatching {
                staging.mkdirs()
                copyDocumentTree(ctx, uri, staging)
                var root = staging
                val kids = staging.listFiles().orEmpty()
                if (kids.size == 1 && kids[0].isDirectory) root = kids[0]
                require(File(root, "manifest.json").isFile) { I18n.t("pack.noManifestInDir", "目录里没有 manifest.json") }
                installPack(root)
            }
            staging.deleteRecursively()
            withContext(Dispatchers.Main) {
                result.onSuccess { id ->
                    refreshLocalPacks()
                    selectPack(id)
                    ui = ui.copy(
                        toast = str("toast.packImported", "已导入皮肤包：{id}").replace("{id}", id),
                    )
                }.onFailure {
                    ui = ui.copy(
                        toast = str("toast.packImportFailed", "导入失败：{error}")
                            .replace("{error}", it.message ?: ""),
                    )
                }
            }
        }
    }

    /**
     * Raw files of [packId] (default: the pack currently in effect). The
     * editor always works on a draft; relay and bundled packs are marked
     * protected because the app cannot write back to `~/.pig/android-ui` or
     * the APK.
     */
    fun packEditorSource(packId: String? = null): PackEditorSource {
        val id = packId ?: ui.activePackId
        val (files, assets) = if (id.isBlank()) {
            relayFiles to relayAssets
        } else {
            loadPackFiles(id)?.let { it.first to it.second }
                ?: (emptyMap<String, String>() to emptyMap<String, String>())
        }
        val name = if (id.isBlank()) {
            ui.relayPackName.ifBlank { "Pig default" }
        } else {
            ui.localPacks.firstOrNull { it.id == id }?.name
                ?: if (id.startsWith(BUNDLED_PREFIX)) id.removePrefix(BUNDLED_PREFIX)
                else ui.uiPack.name
        }
        return PackEditorSource(
            id = id,
            name = name.ifBlank { "UI pack" },
            files = files,
            assets = assets,
            protected = id.isBlank() || id.startsWith(BUNDLED_PREFIX),
        )
    }

    /**
     * Apply an in-memory draft so the user sees edits live. Nothing is
     * persisted and the active pack id does not change; [restoreActivePack]
     * puts the real pack back when the editor closes without saving.
     */
    fun previewPackFiles(files: Map<String, String>) {
        if (files["manifest.json"].isNullOrBlank()) return
        val parsed = UiPackParser.parse(files).pack ?: return
        val skin = ui.skinId.takeIf { id -> parsed.skins.any { it.id == id } }
            ?: parsed.defaultSkin.takeIf { id -> parsed.skins.any { it.id == id } }
            ?: parsed.skins.firstOrNull()?.id.orEmpty()
        val immersive = if (prefs.contains("immersive")) {
            prefs.getBoolean("immersive", false)
        } else {
            parsed.layout.immersive
        }
        ui = ui.copy(
            uiPack = parsed.copy(fontFiles = basePack?.fontFiles.orEmpty()).withSkin(skin),
            skinId = skin,
            immersive = immersive,
        )
    }

    /** Re-apply the pack that was active before the editor started previewing. */
    fun restoreActivePack() {
        val id = ui.activePackId
        if (id.isBlank()) {
            if (relayFiles["manifest.json"].isNullOrBlank()) {
                ui = ui.copy(
                    uiPack = UiPack(),
                    uiPackHash = "",
                    skinId = "",
                    immersive = if (prefs.contains("immersive")) {
                        prefs.getBoolean("immersive", false)
                    } else {
                        UiPack().layout.immersive
                    },
                )
            } else {
                applyPackAsync(relayFiles, relayAssets, relayHashes, relayHash, announce = false)
            }
            return
        }
        val (files, assets, hashes) = loadPackFiles(id) ?: return
        applyPackAsync(files, assets, hashes, "local:$id", announce = false)
    }

    /**
     * Write the editor draft. An imported pack is updated in place when
     * [overwriteId] points at it; otherwise (protected relay/bundled source,
     * or "copy") a new local pack is created. The name in the save dialog is
     * canonical and is written into `manifest.json`.
     */
    fun saveEditorPack(
        name: String,
        files: Map<String, String>,
        assets: Map<String, String>,
        overwriteId: String? = null,
        onDone: (String?) -> Unit = {},
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val result = runCatching {
                val cleanName = name.trim().ifBlank { "UI pack" }.take(64)
                val canOverwrite = !overwriteId.isNullOrBlank() &&
                    !overwriteId.startsWith(BUNDLED_PREFIX)
                val id = if (canOverwrite) {
                    require(File(packsDir, overwriteId!!).isDirectory) { I18n.t("pack.notFound", "pack 不存在") }
                    overwriteId
                } else {
                    val base = slug(cleanName)
                    var candidate = base
                    var counter = 2
                    while (File(packsDir, candidate).exists()) {
                        candidate = "$base-$counter"
                        counter++
                    }
                    candidate
                }
                val dir = File(packsDir.apply { mkdirs() }, id)
                dir.mkdirs()

                val draft = files.toMutableMap()
                val manifest = runCatching {
                    JSONObject(draft["manifest.json"].orEmpty())
                }.getOrElse { JSONObject() }
                manifest.put("name", cleanName)
                if (!manifest.has("version")) manifest.put("version", 1)
                draft["manifest.json"] = manifest.toString(2)

                draft.forEach { (rel, text) ->
                    val file = safePackFile(dir, rel)
                    file.parentFile?.mkdirs()
                    file.writeText(text)
                }
                assets.forEach { (rel, encoded) ->
                    val bytes = runCatching {
                        Base64.decode(encoded, Base64.DEFAULT)
                    }.getOrNull() ?: return@forEach
                    val file = safePackFile(dir, rel)
                    file.parentFile?.mkdirs()
                    file.writeBytes(bytes)
                }
                // An in-place save must not keep files the draft no longer has.
                val keep = draft.keys + assets.keys
                dir.walkTopDown().forEach { file ->
                    if (!file.isFile) return@forEach
                    val rel = file.relativeTo(dir).path.replace('\\', '/')
                    if (rel !in keep) file.delete()
                }
                id
            }
            withContext(Dispatchers.Main) {
                result.onSuccess { id ->
                    refreshLocalPacks()
                    if (ui.activePackId == id) {
                        // selectPack() no-ops when the id is already active.
                        loadPackFiles(id)?.let { (f, a, h) ->
                            applyPackAsync(f, a, h, "local:$id", announce = false)
                        }
                    } else {
                        selectPack(id)
                    }
                    ui = ui.copy(
                        toast = str("toast.packSaved", "已保存 pack：{name}")
                            .replace("{name}", name.trim().ifBlank { "UI pack" }),
                    )
                    onDone(id)
                }.onFailure {
                    ui = ui.copy(
                        toast = str("toast.packSaveFailed", "保存失败：{error}")
                            .replace("{error}", it.message ?: ""),
                    )
                    onDone(null)
                }
            }
        }
    }

    /** Rename an imported pack's display name without moving its directory. */
    fun renamePack(id: String, newName: String) {
        val clean = newName.trim().take(64)
        if (clean.isBlank()) return
        if (id.isBlank() || id.startsWith(BUNDLED_PREFIX) || !PACK_ID_PATTERN.matches(id)) {
            ui = ui.copy(toast = str("pack.renameProtected", "内置 pack 不能重命名"))
            return
        }
        val dir = File(packsDir, id)
        if (!dir.isDirectory) {
            ui = ui.copy(toast = str("toast.packMissing", "pack 不存在：{name}").replace("{name}", id))
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val ok = runCatching {
                val file = File(dir, "manifest.json")
                val manifest = runCatching { JSONObject(file.readText()) }.getOrElse { JSONObject() }
                manifest.put("name", clean)
                if (!manifest.has("version")) manifest.put("version", 1)
                file.writeText(manifest.toString(2))
            }.isSuccess
            withContext(Dispatchers.Main) {
                refreshLocalPacks()
                if (ok && ui.activePackId == id) restoreActivePack()
                ui = ui.copy(
                    toast = if (ok) {
                        str("toast.packRenamed", "已重命名为：{name}").replace("{name}", clean)
                    } else {
                        str("toast.packRenameFailed", "重命名失败")
                    },
                )
            }
        }
    }

    /** Zip a pack (edited draft or imported pack) to a user-picked document. */
    fun exportPackZip(
        files: Map<String, String>,
        assets: Map<String, String>,
        uri: Uri,
    ) {
        val ctx = getApplication<Application>()
        viewModelScope.launch(Dispatchers.IO) {
            val result = runCatching {
                ctx.contentResolver.openOutputStream(uri)?.use { output ->
                    ZipOutputStream(output.buffered()).use { zip ->
                        files.forEach { (rel, text) ->
                            zip.putNextEntry(java.util.zip.ZipEntry(rel))
                            zip.write(text.toByteArray(Charsets.UTF_8))
                            zip.closeEntry()
                        }
                        assets.forEach { (rel, encoded) ->
                            val bytes = runCatching {
                                Base64.decode(encoded, Base64.DEFAULT)
                            }.getOrNull() ?: return@forEach
                            zip.putNextEntry(java.util.zip.ZipEntry(rel))
                            zip.write(bytes)
                            zip.closeEntry()
                        }
                    }
                } ?: error(I18n.t("pack.writeFailed", "无法写入"))
            }
            withContext(Dispatchers.Main) {
                ui = ui.copy(
                    toast = if (result.isSuccess) {
                        str("toast.packExported", "pack 已导出")
                    } else {
                        str("toast.packExportFailed", "导出失败：{error}")
                            .replace("{error}", result.exceptionOrNull()?.message ?: "")
                    },
                )
            }
        }
    }

    /** Switch to a `skins.json` entry; null/unknown ids are ignored. */
    fun selectSkin(id: String) {
        val base = basePack ?: return
        val skin = base.skins.firstOrNull { it.id == id } ?: return
        if (id == ui.skinId) return
        prefs.edit().putString("skinId", id).apply()
        ui = ui.copy(
            skinId = id,
            uiPack = base.withSkin(id),
            avatarShadow = if (prefs.contains("avatarShadow")) {
                ui.avatarShadow
            } else {
                skin.theme.avatarShadow
            },
            bubbleShadow = if (prefs.contains("bubbleShadow")) {
                ui.bubbleShadow
            } else {
                skin.theme.bubbleShadow
            },
            toast = str("toast.skinChanged", "已切换皮肤：{name}")
                .replace("{name}", skin.name),
        )
    }

    fun setWakeLock(enabled: Boolean) {
        prefs.edit().putBoolean("wakelock", enabled).apply()
        KeepAliveService.setWakeLock(getApplication(), enabled)
        ui = ui.copy(
            wakeLock = enabled,
            toast = if (enabled) {
                str("toast.wakeOn", "唤醒锁已开启（锁屏后 CPU 不休眠）")
            } else {
                str("toast.wakeOff", "唤醒锁已关闭")
            },
        )
    }

    fun openBatterySettings() {
        val ctx = getApplication<Application>()
        if (RelayLauncher.isIgnoringBatteryOptimizations(ctx)) {
            ui = ui.copy(toast = str("toast.batteryAllowed", "已在电池优化白名单里"))
            return
        }
        ui = ui.copy(
            toast = if (RelayLauncher.requestIgnoreBatteryOptimizations(ctx)) {
                str("toast.batteryRequest", "请在系统弹窗里选择「允许」")
            } else {
                str("toast.batteryManual", "无法直接请求，请在系统设置 → 电池里手动允许")
            },
        )
    }

    /** Handle `/name args`: built-ins map to RPC commands, extensions go through prompt. */
    internal fun runSlashCommand(text: String) {
        val command = text.removePrefix("/").substringBefore(' ').trim()
        val args = text.removePrefix("/$command").trim()
        if (command.isBlank()) {
            ui = ui.copy(toast = str("toast.emptyCommand", "命令不能为空"))
            return
        }
        when (command) {
            "compact", "compress" -> compact()
            "new", "new_session" -> newSession()
            "stop", "abort" -> abort()
            "model" -> openModelPicker()
            "name" -> {
                if (args.isBlank()) {
                    ui = ui.copy(toast = str("toast.usageName", "用法：/name 新名称"))
                } else {
                    append(ChatMsg(id = "u${nextId++}", role = Role.USER, text = text))
                    client.send(
                        JSONObject()
                            .put("id", "rename-${nextId++}")
                            .put("type", "set_session_name")
                            .put("name", args.take(80)),
                    )
                }
            }
            "thinking" -> {
                if (args.isBlank()) {
                    // Levels are model metadata: show what this model accepts
                    // instead of a hard-coded list that drifts (max/minimal).
                    val levels = ui.thinkingLevels.joinToString("|")
                        .ifBlank { "off|low|medium|high|max" }
                    ui = ui.copy(
                        toast = str("toast.thinkingStatus", "思考档位：{current} · 可选 {levels}")
                            .replace("{current}", ui.thinkingLevel.ifBlank { "—" })
                            .replace("{levels}", levels),
                    )
                } else {
                    append(ChatMsg(id = "u${nextId++}", role = Role.USER, text = text))
                    setThinkingLevel(args.trim().lowercase())
                }
            }
            "mode" -> {
                if (args.isBlank()) {
                    val modes = ui.availableModes.joinToString("|") { it.id }.ifBlank { "—" }
                    ui = ui.copy(
                        toast = str("toast.modeStatus", "运行模式：{current} · 可选 {modes}")
                            .replace("{current}", ui.agentMode.ifBlank { "—" })
                            .replace("{modes}", modes),
                    )
                } else {
                    append(ChatMsg(id = "u${nextId++}", role = Role.USER, text = text))
                    setAgentMode(args.trim().lowercase())
                }
            }
            else -> {
                val known = ui.commands.any { it.name == command }
                if (!known) {
                    ui = ui.copy(
                        toast = str("toast.unknownCommand", "未知命令 /{command}")
                            .replace("{command}", command),
                    )
                    return
                }
                append(ChatMsg(id = "u${nextId++}", role = Role.USER, text = text))
                val busy = agentBusyNow()
                val cmd = JSONObject()
                    .put("id", "cmd-${nextId++}")
                    .put("type", "prompt")
                    .put("message", text)
                // PiG rejects a second plain `prompt` while a turn is running
                // ("Agent is already processing"). Extension commands travel
                // through `prompt`; marking them followUp runs/queues them after
                // the current turn instead of failing silently.
                if (busy) cmd.put("streamingBehavior", "followUp")
                if (awaitingNewSession) pendingNewSessionPrompts += cmd else client.send(cmd)
                if (busy) {
                    ui = ui.copy(
                        toast = str("toast.commandQueued", "会话运行中：/{command} 将在本轮结束后执行")
                            .replace("{command}", command),
                    )
                }
                viewModelScope.launch {
                    delay(1_500)
                    refreshCommands(true)
                }
            }
        }
    }

    fun compact() {
        if (ui.busy) {
            ui = ui.copy(toast = str("toast.busyCompact", "当前还在输出，等结束再压缩"))
            return
        }
        append(ChatMsg(id = "u${nextId++}", role = Role.USER, text = "/compact"))
        ui = ui.copy(status = "compacting")
        client.send(JSONObject().put("id", "compact-${nextId++}").put("type", "compact"))
    }

    /**
     * Read picked images, downscale them and keep them for the next prompt.
     * Runs the decode off the main thread; a 12 MP photo is tens of MB of ARGB.
     */
    fun addAttachments(uris: List<Uri>) {
        if (uris.isEmpty()) return
        if (uris.size + ui.attachments.size > MAX_IMAGES_PER_MESSAGE) {
            ui = ui.copy(
                toast = str("toast.imageLimit", "每条消息最多 {n} 张图片")
                    .replace("{n}", MAX_IMAGES_PER_MESSAGE.toString()),
            )
        }
        val accepted = uris.take((MAX_IMAGES_PER_MESSAGE - ui.attachments.size).coerceAtLeast(0))
        if (accepted.isEmpty()) return
        viewModelScope.launch {
            val added = withContext(Dispatchers.IO) {
                accepted.mapNotNull { uri -> runCatching { encodeAttachment(uri) }.getOrNull() }
            }
            if (added.isEmpty()) {
                ui = ui.copy(toast = str("toast.imageUnreadable", "无法读取这张图片"))
                return@launch
            }
            ui = ui.copy(attachments = (ui.attachments + added).take(MAX_IMAGES_PER_MESSAGE))
            val current = models.firstOrNull { "${it.provider}/${it.id}" == ui.model }
            if (current != null && !current.images) {
                ui = ui.copy(
                    toast = str(
                        "toast.modelNoImages",
                        "当前模型不支持图片输入，pig 会忽略这张图",
                    ),
                )
            }
        }
    }

    fun removeAttachment(id: String) {
        ui = ui.copy(attachments = ui.attachments.filterNot { it.id == id })
    }

    fun clearAttachments() {
        ui = ui.copy(attachments = emptyList())
    }

    /**
     * Save a picture the viewer is showing. Q+ goes through MediaStore, which
     * needs no storage permission and makes it appear in the gallery under
     * Pictures/Pig. Older releases fall back to the app's external Pictures
     * directory (no WRITE_EXTERNAL_STORAGE prompt).
     */
    fun saveChatImage(image: ImageBitmap, mimeType: String) {
        viewModelScope.launch {
            val location = withContext(Dispatchers.IO) {
                runCatching { writeImage(image, mimeType) }.getOrNull()
            }
            ui = ui.copy(
                toast = if (location != null) {
                    str("toast.imageSaved", "已保存到 {path}").replace("{path}", location)
                } else {
                    str("toast.imageSaveFailed", "图片保存失败")
                },
            )
        }
    }

    /**
     * steer=true injects the message into the running turn (PiG `steer`);
     * steer=false queues it after the turn (`followUp`).
     *
     * Picked images travel as RPC `images` blocks; PiG accepts them on
     * `prompt`, `steer` and `follow_up` alike.
     *
     * Returns true when the prompt was accepted (sent or held for a starting
     * session).
     */
    fun sendPrompt(raw: String, steer: Boolean = true): Boolean {        val text = raw.trim()
        // No prompt text in the log: it is user content that can carry keys,
        // and the file is exportable. Length is enough to spot truncation.
        AppLog.event("prompt", "chars=${text.length}")
        val attachments = ui.attachments
        if (text.isEmpty() && attachments.isEmpty()) return false
        if (text.startsWith("/")) {
            runSlashCommand(text)
            return true
        }
        // A fresh backend has no providers/models. Do not turn that into a red
        // "pig error": point at the setup banner instead.
        if (ui.modelsLoaded && ui.availableModelCount == 0 && ui.model.isBlank()) {
            ui = ui.copy(
                providerSetupDismissed = false,
                toast = str(
                    "setup.noModelsToast",
                    "还没有可用模型：先添加供应商或导入备份",
                ),
            )
            return false
        }
        // First prompt in a fresh app process with no session yet: honour the
        // pinned default model before the turn starts. A restored transcript
        // keeps the model its session was using.
        if (ui.sessionId.isBlank() && !ui.busy) {
            if (!userPickedModelForDraft && ui.defaultModel.isNotBlank() && savedSession() == null) {
                applyDefaultModel()
            }
            // The session pig is about to create starts on its settings default;
            // keep the level the header is showing instead of silently resetting.
            if (ui.thinkingLevel.isNotBlank()) setThinkingLevel(ui.thinkingLevel)
        }
        val wasBusy = ui.busy
        // Remembered on the queued entry: taking the message back has to remove
        // this optimistic bubble, or the old text stays above the edited one.
        val bubbleId = "u${nextId++}"
        append(
            ChatMsg(
                id = bubbleId,
                role = Role.USER,
                text = text,
                images = attachments.map { ChatImage(it.bitmap, it.mimeType) },
            ),
        )
        currentAssistant = null
        markVisited(ui.sessionFile)
        ui = ui.copy(
            readOnly = false,
            pendingMessages = if (wasBusy) ui.pendingMessages + 1 else 0,
            // Shown immediately; pig's queue_update replaces it with the
            // authoritative lists (and knows about messages it consumed).
            queuedMessages = if (wasBusy) {
                ui.queuedMessages +
                    QueuedMessage(if (steer) "steer" else "followUp", text, bubbleId)
            } else {
                // Nothing streams, so nothing can still be waiting.
                emptyList()
            },
            attachments = emptyList(),
        )
        val command = JSONObject()
            .put("id", "p${nextId++}")
            .put("type", "prompt")
            .put("message", text)
        if (attachments.isNotEmpty()) {
            val array = JSONArray()
            attachments.forEach { image ->
                array.put(
                    JSONObject()
                        .put("type", "image")
                        .put("data", image.base64)
                        .put("mimeType", image.mimeType),
                )
            }
            command.put("images", array)
        }
        if (wasBusy) {
            command.put("streamingBehavior", if (steer) "steer" else "followUp")
        }
        if (awaitingNewSession) {
            // The session is still being created. Hold the prompt locally so it
            // cannot be processed against the old session (or dropped by a
            // relay that is not prewarmed yet); get_state flushes it in order.
            pendingNewSessionPrompts += command
        } else {
            client.send(command)
        }
        if (wasBusy) requestState()
        return true
    }

    fun abort() {
        // Stop is immediate for the UI even if the frame is dropped or the
        // reply is late; otherwise the spinner can outlive the stop button.
        finalizeTurnSummary()
        ui = ui.copy(busy = false, status = "", streamingId = null, pendingMessages = 0)
        client.send(JSONObject().put("id", "abort-${nextId++}").put("type", "abort"))
    }

    /**
     * Remove one queued message. pig only offers `clear_queue` (everything), so
     * the survivors are re-sent in order with `steer` / `follow_up`, which queue
     * them again without echoing them into the transcript.
     */
    fun removeQueued(target: QueuedMessage): Boolean {
        val rest = ui.queuedMessages.toMutableList()
        if (!rest.remove(target)) return false
        rewriteQueue(rest)
        // The prompt was appended optimistically when it was queued; pig never
        // processed it, so its bubble has to go too (taking a message back to
        // edit it otherwise leaves the old text above the new one).
        if (target.msgId.isNotBlank()) remove(target.msgId)
        ui = ui.copy(queuedMessages = rest, pendingMessages = rest.size)
        return true
    }

    /** Drop every queued steering and follow-up message. */
    fun clearQueued() {
        client.send(JSONObject().put("id", "q${nextId++}").put("type", "clear_queue"))
        val dropped = ui.queuedMessages.mapNotNull { it.msgId.takeIf(String::isNotBlank) }.toSet()
        if (dropped.isNotEmpty()) {
            messages = messages.filterNot { it.id in dropped }
        }
        ui = ui.copy(queuedMessages = emptyList(), pendingMessages = 0)
    }

    internal fun rewriteQueue(messages: List<QueuedMessage>) {
        client.send(JSONObject().put("id", "q${nextId++}").put("type", "clear_queue"))
        messages.forEach { message ->
            client.send(
                JSONObject()
                    .put("id", "q${nextId++}")
                    .put("type", if (message.isSteer) "steer" else "follow_up")
                    .put("message", message.text),
            )
        }
    }

    fun openModelPicker() {
        showModelPicker = true
        requestModels()
    }

    fun closeModelPicker() {
        showModelPicker = false
    }

    // ---- Native provider manager ----------------------------------------

    /** Opened by the UI pack's nav entry (`window: native:providers`). */
    fun openProviderManager() {
        ui = ui.copy(
            providerManagerOpen = true,
            providerMessage = "",
            providerMessageError = false,
        )
        requestProviders()
    }

    /** Hide the "no models yet" banner until models disappear again. */
    fun dismissProviderSetup() {
        ui = ui.copy(providerSetupDismissed = true)
    }

    fun closeProviderManager() {
        ui = ui.copy(
            providerManagerOpen = false,
            providerBusy = false,
            providerMessage = "",
        )
    }

    fun requestProviders() {
        if (!client.connected.value) {
            ui = ui.copy(
                providersLoading = false,
                providerMessage = str("provider.offline", "未连接 relay，无法读取供应商"),
                providerMessageError = true,
            )
            return
        }
        ui = ui.copy(providersLoading = true)
        client.send(
            JSONObject().put("id", "providers-${nextId++}").put("type", "relay_providers"),
        )
    }

    /**
     * Rewrites the provider model cache with concrete contextWindow/maxTokens.
     * Pig reads a missing size as zero and then sends max_completion_tokens: 1,
     * truncating every reply; the cache only self-heals when its 5 minute TTL
     * expires, so this makes the repair immediate.
     */
    fun refreshModelCache() {
        if (ui.providerBusy) return
        if (!client.connected.value) {
            ui = ui.copy(
                providerMessage = str("provider.offline", "未连接 relay，无法读取供应商"),
                providerMessageError = true,
            )
            return
        }
        ui = ui.copy(providerBusy = true)
        client.send(
            JSONObject()
                .put("id", "model-cache-${nextId++}")
                .put("type", "relay_model_cache_refresh"),
        )
    }

    /**
     * Fetches `{baseUrl}/models` without saving. The relay expands `$ENV` /
     * `!command` keys and sends the same headers the session would.
     */
    fun refreshProviderModels(draft: ProviderInfo, apiKey: String) {
        if (ui.providerBusy) return
        if (draft.baseUrl.isBlank()) {
            ui = ui.copy(
                providerMessage = str("provider.baseUrlRequired", "先填 Base URL"),
                providerMessageError = true,
            )
            return
        }
        val pid = draft.id.trim().lowercase()
        ui = ui.copy(
            providerBusy = true,
            providerModels = emptyList(),
            providerModelsFor = pid,
            providerModelsAt = 0,
            providerMessage = str("provider.fetching", "正在从 {url} 获取模型列表…")
                .replace("{url}", draft.baseUrl),
            providerMessageError = false,
        )
        client.send(
            JSONObject()
                .put("id", "provmodels-${nextId++}")
                .put("type", "relay_provider_models")
                .put(
                    "entry",
                    providerEntry(
                        draft = draft.copy(id = pid),
                        apiKey = apiKey,
                        clearKey = false,
                        all = draft.models,
                        selected = draft.models,
                        includeCache = false,
                    ),
                ),
        )
    }

    /**
     * Writes the provider and (for auto mode) caches [allModels]. [selected] is
     * the subset the user ticked; an empty selection is rejected for manual
     * mode before we touch the file.
     */
    fun saveProvider(
        draft: ProviderInfo,
        apiKey: String,
        clearKey: Boolean,
        allModels: List<ProviderModel>,
        selected: List<ProviderModel>,
    ) {
        if (ui.providerBusy) return
        val id = draft.id.trim().lowercase()
        if (id.isBlank() || draft.baseUrl.isBlank()) {
            ui = ui.copy(
                providerMessage = str("provider.idRequired", "ID 与 Base URL 必填"),
                providerMessageError = true,
            )
            return
        }
        if (!draft.auto && selected.isEmpty()) {
            ui = ui.copy(
                providerMessage = str("provider.selectRequired", "手动模式下至少选择一个模型"),
                providerMessageError = true,
            )
            return
        }
        ui = ui.copy(
            providerBusy = true,
            providerMessage = str("provider.saving", "正在保存…"),
            providerMessageError = false,
        )
        client.send(
            JSONObject()
                .put("id", "provsave-${nextId++}")
                .put("type", "relay_provider_save")
                .put(
                    "entry",
                    providerEntry(
                        draft = draft.copy(id = id),
                        apiKey = apiKey,
                        clearKey = clearKey,
                        all = allModels,
                        selected = selected,
                        includeCache = true,
                    ),
                ),
        )
    }

    fun deleteProvider(id: String) {
        if (ui.providerBusy || id.isBlank()) return
        ui = ui.copy(
            providerBusy = true,
            providerMessage = str("provider.deleting", "正在删除 {id}…").replace("{id}", id),
            providerMessageError = false,
        )
        client.send(
            JSONObject()
                .put("id", "provdel-${nextId++}")
                .put("type", "relay_provider_delete")
                .put("entry", JSONObject().put("id", id)),
        )
    }

    fun requestModels() {
        modelsLoading = true
        client.send(JSONObject().put("id", "models-${nextId++}").put("type", "get_available_models"))
        client.send(
            JSONObject().put("id", "levels-${nextId++}").put("type", "get_available_thinking_levels"),
        )
    }

    internal var userPickedModelForDraft = false

    fun selectModel(model: ModelInfo) {
        selectModelInternal(model, markUserPick = true)
    }

    internal fun selectModelInternal(model: ModelInfo, markUserPick: Boolean) {
        AppLog.event("model", "switch to ${model.provider}/${model.id}")
        if (markUserPick) userPickedModelForDraft = true
        // A new session is being created: remember the pick so it is re-sent
        // once the fresh runtime is up instead of dying with the old one.
        if (awaitingNewSession) modelPickedWhileStarting = "${model.provider}/${model.id}"
        modelSwitchAccepted = false
        // Restore the level this model was last used with. The set_model reply
        // sends it after the switch is confirmed, so it cannot be applied to
        // the previous model by mistake.
        // A model with no recorded level inherits the level the user is looking
        // at instead of falling back to pig's settings default (now "medium").
        pendingThinkingRestore = thinkingByModel["${model.provider}/${model.id}"]
            ?: ui.thinkingLevel.takeIf { it.isNotBlank() && it != "—" }
        ui = ui.copy(
            modelSwitchPending = true,
            pendingModel = "${model.provider}/${model.id}",
        )
        client.send(
            JSONObject()
                .put("id", "setmodel-${nextId++}")
                .put("type", "set_model")
                .put("provider", model.provider)
                .put("modelId", model.id),
        )
    }

    fun selectModelById(provider: String, id: String, markUserPick: Boolean = true) {
        val known = models.firstOrNull { it.provider == provider && it.id == id }
        selectModelInternal(
            known ?: ModelInfo(provider, id, id, 0, 0, false, false),
            markUserPick = markUserPick,
        )
    }

    internal fun defaultModelPrefKey(backend: String): String {
        val b = backend.trim().lowercase().ifBlank { "pig" }
        return if (b == "pig") "defaultModel" else "defaultModel_$b"
    }

    internal fun defaultModelForBackend(backend: String): String =
        prefs.getString(defaultModelPrefKey(backend), "").orEmpty()

    /**
     * Mark a model as the one every new session on the active backend starts
     * with. Tapping the star on the current default clears it; the running
     * session is left alone.
     */
    fun toggleDefaultModel(model: ModelInfo) {
        val key = "${model.provider}/${model.id}"
        val next = if (ui.defaultModel == key) "" else key
        setDefaultModelKey(next)
    }

    /** Clear the pinned default for the active backend without touching the running session. */
    fun clearDefaultModel() = setDefaultModelKey("")

    internal fun setDefaultModelKey(key: String) {
        val prefKey = defaultModelPrefKey(ui.activeBackend)
        ui = ui.copy(
            defaultModel = key,
            toast = if (key.isBlank()) {
                str("toast.defaultModelCleared", "已取消默认模型")
            } else {
                str("toast.defaultModelSet", "默认模型：{model}（新会话使用）")
                    .replace("{model}", key)
            },
        )
        prefs.edit().putString(prefKey, key).apply()
    }

    /** Applied right after new_session so the fresh session uses the active backend's pinned model. */
    internal fun applyDefaultModel() {
        val key = defaultModelForBackend(ui.activeBackend).trim()
        if (key.isBlank()) return
        val provider = key.substringBefore('/')
        val id = key.substringAfter('/', "")
        if (provider.isBlank() || id.isBlank()) return
        // Never send a model that does not belong to the active backend's
        // model list (e.g. a PiG provider/model onto AGY/DSH).
        if (models.isNotEmpty() && models.none { it.provider == provider && it.id == id }) return
        selectModelById(provider, id, markUserPick = false)
    }

    fun setSettingsSize(size: String) {
        if (size == ui.settingsSize) return
        prefs.edit().putString("settingsSize", size).apply()
        ui = ui.copy(settingsSize = size)
    }

    /**
     * Switch the interface language: "" follows the system, `zh` / `en` pin one.
     * `ui.lang` keeps the preference (so the settings dialog can show it) and
     * the theme resolves it to a concrete code for every composition.
     */
    fun setLang(pref: String) {
        val normalized = I18n.normalize(pref)
        if (normalized == ui.lang) return
        I18n.setPreference(getApplication(), normalized)
        ui = ui.copy(lang = normalized, commands = builtinCommands())
        syncUiLanguage()
    }

    /**
     * Relay writes `ui.language` into the agent's settings.json. Extensions read
     * it (extensions/<name>/i18n.go) so command output follows the app's language
     * without restarting pig.
     */
    internal fun syncUiLanguage() {
        if (!client.connected.value) return
        client.send(
            JSONObject()
                .put("id", "lang-${nextId++}")
                .put("type", "relay_settings")
                .put("set", JSONObject().put("ui.language", I18n.resolve(ui.lang))),
        )
    }

    /** Re-resolve the system language after the Activity is recreated. */
    fun syncSystemLocale() {
        if (I18n.preference != I18n.SYSTEM) return
        I18n.init(getApplication())
        // The concrete language may have changed with the system locale; the
        // extensions read it from settings.json.
        syncUiLanguage()
    }

    fun setThinkingLevel(level: String) {
        if (level.isBlank()) return
        // An explicit tap wins over the level the previous run of this model
        // remembered: the set_model reply applies that one afterwards and
        // would otherwise overwrite the user's choice a moment later.
        pendingThinkingRestore = null
        // While new_session is replacing the runtime, ui.model still names the
        // session being left. The same is true while a switch is in flight, so
        // remember the level under the model that is about to become current.
        val key = when {
            awaitingNewSession ->
                modelPickedWhileStarting.ifBlank { ui.defaultModel.ifBlank { ui.model } }
            ui.modelSwitchPending && ui.pendingModel.isNotBlank() -> ui.pendingModel
            else -> ui.model
        }
        if (key.isNotBlank() && key != "/") {
            thinkingByModel = thinkingByModel + (key to level)
            prefs.edit()
                .putString("thinkingByModel", JSONObject(thinkingByModel as Map<*, *>).toString())
                .apply()
        }
        sendSessionSetting(
            JSONObject()
                .put("id", "think-${nextId++}")
                .put("type", "set_thinking_level")
                .put("level", level),
        )
    }

    /**
     * Session-scoped settings must not reach the runtime that new_session is
     * about to replace: pig drops them with that process. Hold them until the
     * fresh runtime answers, then send them in order.
     */
    internal fun sendSessionSetting(frame: JSONObject) {
        if (awaitingNewSession) {
            pendingSessionSettings.add(frame)
        } else {
            client.send(frame)
        }
    }

    internal fun flushSessionSettings() {
        if (pendingSessionSettings.isEmpty()) return
        val queued = pendingSessionSettings.toList()
        pendingSessionSettings.clear()
        queued.forEach { client.send(it) }
    }

    /** `compaction.enabled`; PiG persists it to settings.json. */
    fun setAutoCompaction(enabled: Boolean) {
        ui = ui.copy(autoCompaction = enabled)
        sendSessionSetting(
            JSONObject()
                .put("id", "autocompact-${nextId++}")
                .put("type", "set_auto_compaction")
                .put("enabled", enabled),
        )
        ui = ui.copy(
            toast = if (enabled) {
                str("toast.autoCompactionOn", "已开启自动压缩")
            } else {
                str("toast.autoCompactionOff", "已关闭自动压缩，需要时用 /compact")
            },
        )
    }

    /** Session-scoped retry toggle; PiG does not expose its state back. */
    fun setAutoRetry(enabled: Boolean) {
        ui = ui.copy(autoRetry = enabled)
        sendSessionSetting(
            JSONObject()
                .put("id", "autoretry-${nextId++}")
                .put("type", "set_auto_retry")
                .put("enabled", enabled),
        )
        ui = ui.copy(
            toast = if (enabled) {
                str("toast.autoRetryOn", "已开启自动重试")
            } else {
                str("toast.autoRetryOff", "已关闭自动重试")
            },
        )
    }

    fun setQueueMode(followUp: Boolean, mode: String) {
        if (mode != "all" && mode != "one-at-a-time") return
        ui = if (followUp) ui.copy(followUpMode = mode) else ui.copy(steeringMode = mode)
        sendSessionSetting(
            JSONObject()
                .put("id", "queue-${nextId++}")
                .put("type", if (followUp) "set_follow_up_mode" else "set_steering_mode")
                .put("mode", mode),
        )
    }

    fun requestRelaySettings() {
        client.send(JSONObject().put("id", "settings-${nextId++}").put("type", "relay_settings"))
    }

    /** Show/hide reasoning blocks. Display-only, so no "new session" toast. */
    fun setHideThinkingBlock(hide: Boolean) {
        ui = ui.copy(hideThinkingBlock = hide)
        client.send(
            JSONObject()
                .put("id", "settings-set-${nextId++}")
                .put("type", "relay_settings")
                .put("set", JSONObject().put("hideThinkingBlock", hide)),
        )
    }

    /** Writes allow-listed keys into ~/.pig/agent/settings.json via the relay. */
    fun updateRelaySettings(vararg patch: Pair<String, Any>) {
        val set = JSONObject()
        patch.forEach { (key, value) -> set.put(key, value) }
        client.send(
            JSONObject()
                .put("id", "settings-set-${nextId++}")
                .put("type", "relay_settings")
                .put("set", set),
        )
        ui = ui.copy(
            compactionReserveTokens = (patch.toMap()["compaction.reserveTokens"] as? Int)
                ?: ui.compactionReserveTokens,
            compactionKeepRecentTokens =
                (patch.toMap()["compaction.keepRecentTokens"] as? Int)
                    ?: ui.compactionKeepRecentTokens,
            cacheWarming = (patch.toMap()["cacheWarming"] as? String) ?: ui.cacheWarming,
            retryMaxRetries = (patch.toMap()["retry.maxRetries"] as? Int)
                ?: ui.retryMaxRetries,
            hideThinkingBlock = (patch.toMap()["hideThinkingBlock"] as? Boolean)
                ?: ui.hideThinkingBlock,
            toast = str("toast.settingsSaved", "设置已保存，新会话生效"),
        )
    }

    /**
     * Auto-compaction threshold expressed as a share of the effective window.
     * PiG only knows `compaction.reserveTokens` (tokens held back), so the
     * percentage is converted here: reserve = window * (1 - percent).
     */
    fun setCompactionThreshold(percent: Int) {
        // PiG compares against the window it knows; while a pin has not reached
        // pig yet that is still the reported one, so prefer it over the display
        // value to avoid a reserve larger than the real window.
        val window = if (ui.contextWindowActual > 0) ui.contextWindowActual else ui.contextWindow
        if (window <= 0) {
            ui = ui.copy(
                toast = str("toast.contextUnknown", "未知上下文窗口，先切到一个可用会话"),
            )
            return
        }
        val pct = percent.coerceIn(10, 99)
        val reserve = ((window.toLong() * (100 - pct)) / 100).toInt().coerceAtLeast(1)
        updateRelaySettings("compaction.reserveTokens" to reserve)
    }

    fun requestSessions(force: Boolean = false) {
        ui = ui.copy(sessionsLoading = true)
        val frame = JSONObject().put("id", "sessions-${nextId++}").put("type", "relay_sessions")
        if (force) frame.put("force", true)
        client.send(frame)
    }

    /** Ask pig for the current context usage; refreshed on connect, session switch and after each turn. */
    internal fun str(key: String, fallback: String): String =
        I18n.t(key, fallback, ui.uiPack)

    /**
     * PiG reads models.json (and the provider catalog) once at start, so a pin
     * only becomes real when the agent process is replaced. The relay owns that
     * process: `relay_restart` stops it and reopens the same session file, which
     * keeps the transcript. Restart right away when idle, otherwise wait for the
     * running turn to settle.
     */
    internal fun applyPinLive() {
        if (restartInFlight) return
        // A running turn or a running compaction both write the session file:
        // wait for it to settle instead of pulling the process out from under it.
        if (ui.busy || ui.status == "compacting") {
            ui = ui.copy(pendingAgentRestart = true)
            return
        }
        restartAgent()
    }

    /**
     * Restart pig on demand. Installing or updating an extension only changes
     * settings.json; the running agent keeps its old set (`/reload` reuses the
     * startup inputs), so a restart is what makes new commands appear.
     */
    fun restartAgentNow() {
        if (ui.busy || ui.status == "compacting") {
            ui = ui.copy(
                pendingAgentRestart = true,
                toast = str("toast.restartQueued", "本轮结束后重启 pig"),
            )
            return
        }
        restartAgent()
    }

    internal fun restartAgent() {
        if (restartInFlight) return
        if (!client.connected.value) {
            // Nothing to restart; the pin is still written to models.json and
            // will be picked up by the next pig that starts.
            ui = ui.copy(
                pendingAgentRestart = false,
                toast = str("toast.restartOffline", "relay 未连接，上下文长度在下次连接后生效"),
            )
            return
        }
        restartInFlight = true
        ui = ui.copy(status = "restoring", pendingAgentRestart = false)
        client.send(
            JSONObject()
                .put("id", "restart-${nextId++}")
                .put("type", "relay_restart"),
        )
        // A relay that dies between the request and the reply must not wedge the
        // flag forever: without this every later pin would stay display-only.
        viewModelScope.launch {
            delay(8000)
            if (restartInFlight) {
                restartInFlight = false
                if (ui.status == "restoring") ui = ui.copy(status = "")
            }
        }
    }

    /** Public refresh for the statistics dialog. */
    fun refreshStats() = requestStats()

    internal fun requestStats() {
        client.send(JSONObject().put("id", "stats-${nextId++}").put("type", "get_session_stats"))
    }

    /** Load `provider/model -> thinking level` choices made in the picker. */
    internal fun loadThinkingLevels(): Map<String, String> {
        val raw = prefs.getString("thinkingByModel", "").orEmpty()
        if (raw.isBlank()) return emptyMap()
        val json = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyMap()
        val out = LinkedHashMap<String, String>()
        json.keys().forEach { key ->
            val level = json.optString(key, "")
            if (key.isNotBlank() && level.isNotBlank()) out[key] = level
        }
        return out
    }

    internal fun loadContextOverrides(): Map<String, Int> {
        val raw = prefs.getString("contextOverrides", "").orEmpty()
        if (raw.isBlank()) return emptyMap()
        val json = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyMap()
        val out = LinkedHashMap<String, Int>()
        json.keys().forEach { key ->
            val tokens = json.optInt(key, 0)
            if (tokens > 0) out[key] = tokens
        }
        return out
    }

    /** Context window actually used for the percentage: user override wins. */
    fun contextWindowFor(provider: String, id: String): Int =
        ui.contextOverrides["$provider/$id"] ?: 0

    internal fun effectiveContextWindow(reported: Int, key: String): Int =
        ui.contextOverrides[key]?.takeIf { it > 0 } ?: reported

    /**
     * Pin the context window for a model when the provider reports a wrong or
     * missing value. `tokens <= 0` clears the override.
     */
    fun setContextWindow(provider: String, id: String, tokens: Int) {
        val key = "$provider/$id"
        val map = ui.contextOverrides.toMutableMap()
        if (tokens > 0) map[key] = tokens else map.remove(key)
        ui = ui.copy(contextOverrides = map)
        prefs.edit()
            .putString("contextOverrides", JSONObject(map as Map<*, *>).toString())
            .apply()
        val window = effectiveContextWindow(
            ui.contextWindowActual.takeIf { it > 0 } ?: ui.contextWindow,
            ui.model,
        )
        ui = ui.copy(
            contextWindow = window,
            contextPercent = if (window > 0 && ui.contextTokens > 0) {
                ui.contextTokens * 100.0 / window
            } else {
                null
            },
        )
        requestStats()
        // Make the pin real for PiG too: pig reads models.json at start, so the
        // window applies to the next spawned agent instead of being display-only.
        val sent = client.connected.value
        if (sent) {
            client.send(
                JSONObject()
                    .put("id", "model-override-${nextId++}")
                    .put("type", "relay_model_override")
                    .put("provider", provider)
                    .put("model", id)
                    .put("contextWindow", tokens.coerceAtLeast(0)),
            )
        }
        ui = ui.copy(
            toast = when {
                !sent -> str(
                    "toast.contextWindowOffline",
                    "relay 未连接，上下文长度只在本机生效",
                )
                tokens > 0 -> str("toast.contextWindowSet", "上下文长度已设为 {tokens}")
                    .replace("{tokens}", formatTokenCount(tokens))
                else -> str("toast.contextWindowReset", "已恢复自动检测的上下文长度")
            },
        )
    }

    internal fun formatTokenCount(tokens: Int): String = when {
        tokens >= 1_000_000 -> "${tokens / 1_000_000}M"
        tokens >= 1000 -> "${tokens / 1000}K"
        else -> tokens.toString()
    }

    internal val readRpcs = setOf(
        "get_state",
        "get_session_stats",
        "get_commands",
        "get_available_models",
        "get_available_thinking_levels",
        "get_messages",
        "get_last_assistant_text",
        "get_entries",
        "get_tree",
        "get_extensions",
        "get_fork_messages",
    )

    internal val safeActionRpcs = setOf(
        "compact",
        "new_session",
        "abort",
        "set_model",
        "set_thinking_level",
        "cycle_model",
        "cycle_thinking_level",
        "clear_queue",
        "set_auto_compaction",
        "set_auto_retry",
        "abort_retry",
        "set_session_name",
    )

    /** Run a named `layout.actions` entry, asking for confirmation when declared. */
    fun runPackAction(name: String, windowId: String? = null) {
        val action = ui.uiPack.layout.actions[name] ?: run {
            ui = ui.copy(toast = str("pack.actionMissing", "没有这个 pack 动作：{name}").replace("{name}", name))
            return
        }
        if (action.rpc !in safeActionRpcs) {
            ui = ui.copy(
                toast = str("pack.actionDenied", "pack 不允许调用 {rpc}")
                    .replace("{rpc}", action.rpc),
            )
            return
        }
        if (action.confirm.isNotBlank()) {
            ui = ui.copy(
                pendingPackAction = PackActionRequest(
                    name = name,
                    message = action.confirm,
                    windowId = windowId,
                ),
            )
        } else {
            executePackAction(name, action, windowId)
        }
    }

    fun confirmPackAction() {
        val pending = ui.pendingPackAction ?: return
        val action = ui.uiPack.layout.actions[pending.name] ?: return
        ui = ui.copy(pendingPackAction = null)
        executePackAction(pending.name, action, pending.windowId)
    }

    fun cancelPackAction() {
        ui = ui.copy(pendingPackAction = null)
    }

    /** Refresh built-ins + extension commands; throttled unless forced. */
    fun refreshCommands(force: Boolean = false) {        val now = System.currentTimeMillis()
        if (!force && now - lastCommandsAt < 2_000) return
        lastCommandsAt = now
        client.send(JSONObject().put("id", "commands-${nextId++}").put("type", "get_commands"))
    }

    internal fun requestState() {
        val id = "state-${nextId++}"
        lastStateRequestId = id
        client.send(JSONObject().put("id", id).put("type", "get_state"))
    }

    fun refreshExtensions(force: Boolean = false) {
        client.send(
            JSONObject()
                .put("type", "relay_ext_status")
                .put("id", "ext-${nextId++}")
                .put("force", force),
        )
    }

    // ---- Plugin marketplace -------------------------------------------------

    fun refreshMarket(force: Boolean = false) {
        if (!ui.marketRemote) return
        ui = ui.copy(marketLoading = true, marketError = null)
        client.send(
            JSONObject()
                .put("type", "relay_market_index")
                .put("id", "market-${nextId++}")
                .put("force", force),
        )
    }

    fun installMarketPlugin(plugin: MarketPlugin) {
        if (!ui.marketRemote) return
        ui = ui.copy(
            marketBusyPlugin = plugin.id,
            marketError = null,
            toast = str("toast.marketInstalling", "正在安装 {name}…").replace("{name}", plugin.name),
        )
        client.send(
            JSONObject()
                .put("type", "relay_market_install")
                .put("id", "market-${nextId++}")
                .put("plugin", plugin.id),
        )
    }

    fun uninstallMarketPlugin(plugin: MarketPlugin) {
        if (!ui.marketRemote) return
        ui = ui.copy(marketBusyPlugin = plugin.id, marketError = null)
        client.send(
            JSONObject()
                .put("type", "relay_market_uninstall")
                .put("id", "market-${nextId++}")
                .put("plugin", plugin.id),
        )
    }

    /** Escapes a wedged installer; the relay then starts pig in safe mode. */
    fun skipInstall() {
        client.send(
            JSONObject()
                .put("type", "relay_install_skip")
                .put("id", "skip-${nextId++}"),
        )
    }

    fun setSafeMode(mode: String) {
        client.send(
            JSONObject()
                .put("type", "relay_safe_mode")
                .put("id", "safe-${nextId++}")
                .put("mode", mode),
        )
    }

    fun setExtensionEnabled(row: ExtensionRow, enabled: Boolean) {
        client.send(
            JSONObject()
                .put("type", "relay_ext_toggle")
                .put("id", "ext-${nextId++}")
                .put("source", row.source)
                // Ambient extensions share the source "auto"; the path is what
                // tells the relay which one to park.
                .put("path", row.path)
                .put("name", row.name)
                .put("enabled", enabled),
        )
    }

    fun uninstallExtension(row: ExtensionRow, deleteFiles: Boolean) {
        client.send(
            JSONObject()
                .put("type", "relay_ext_remove")
                .put("id", "ext-${nextId++}")
                .put("source", row.source)
                .put("delete", deleteFiles),
        )
    }

    /**
     * Reload extensions without echoing `/reload-runtime` into the transcript.
     * If a turn is running, queue it locally and send it after the agent
     * settles: PiG's `prompt` rejects a second prompt while busy.
     */
    fun reloadExtensions() {
        if (agentBusyNow()) {
            pendingSilentReload = true
            ui = ui.copy(
                toast = str("ext.reloadQueued", "当前会话还在运行，结束后自动重新加载插件"),
            )
            return
        }
        pendingSilentReload = false
        sendSilentPrompt("/reload-runtime")
    }

    fun clearExtensionImportError() {
        ui = ui.copy(extensionImportError = null)
    }

    /**
     * Import a plugin file chosen from the system file manager: a `.zip`
     * archive, or a single-file Node/TS extension (`.js`, `.ts`, `.mjs`)
     * packed into a one-entry ZIP so the relay has one import path.
     */
    fun importExtensionFile(uri: Uri) {
        if (ui.extensionImportBusy) {
            ui = ui.copy(toast = str("ext.importBusy", "已有插件导入在进行"))
            return
        }
        if (!client.connected.value || !ui.extImportRemote) {
            ui = ui.copy(toast = str("ext.importNeedRelay", "需要新版 relay 才能导入插件：设置 → 连接 → 更新 relay"))
            return
        }
        val ctx = getApplication<Application>()
        viewModelScope.launch(Dispatchers.IO) {
            withContext(Dispatchers.Main) { setExtensionImportState(true, str("ext.importReadingFile", "正在读取插件文件…")) }
            val result = runCatching {
                val name = extensionFileName(ctx, uri)
                val lower = name.lowercase()
                when {
                    lower.endsWith(".zip") -> {
                        val size = extensionZipSize(ctx, uri)
                        if (size > EXT_IMPORT_MAX_BYTES) {
                            error(str("ext.importTooLarge", "插件压缩包过大（上限 {mb} MB）")
                                .replace("{mb}", (EXT_IMPORT_MAX_BYTES / 1024 / 1024).toString()))
                        }
                        val input = ctx.contentResolver.openInputStream(uri)
                            ?: error(str("ext.importUnreadable", "无法读取文件"))
                        input.use { stream ->
                            client.importExtensionZip(stream, name, size) { _, _ -> }
                        }
                    }
                    lower.endsWith(".js") || lower.endsWith(".ts") || lower.endsWith(".mjs") -> {
                        val tempZip = File(ctx.cacheDir, "ext-single-${System.nanoTime()}.zip")
                        try {
                            ZipOutputStream(tempZip.outputStream().buffered()).use { zip ->
                                zip.putNextEntry(java.util.zip.ZipEntry(name))
                                val input = ctx.contentResolver.openInputStream(uri)
                                    ?: error(str("ext.importUnreadable", "无法读取文件"))
                                input.use { it.copyTo(zip, 64 * 1024) }
                                zip.closeEntry()
                            }
                            if (tempZip.length() > EXT_IMPORT_MAX_BYTES) {
                                error(str("ext.importTooLarge", "插件压缩包过大（上限 {mb} MB）")
                                    .replace("{mb}", (EXT_IMPORT_MAX_BYTES / 1024 / 1024).toString()))
                            }
                            withContext(Dispatchers.Main) {
                                setExtensionImportState(true, str("ext.importUploading", "正在上传插件压缩包…"))
                            }
                            tempZip.inputStream().use { stream ->
                                client.importExtensionZip(stream, name, tempZip.length()) { _, _ -> }
                            }
                        } finally {
                            tempZip.delete()
                        }
                    }
                    else -> error(
                        str(
                            "ext.importUnsupportedFile",
                            "请选择 .zip 压缩包或单文件扩展（.js / .ts / .mjs）；Go/Python 等扩展请选择文件夹或 ZIP",
                        ),
                    )
                }
            }
            finishExtensionImport(result)
        }
    }

    /** Import a plugin ZIP chosen with the system file picker. */
    fun importExtensionZip(uri: Uri) {
        if (ui.extensionImportBusy) {
            ui = ui.copy(toast = str("ext.importBusy", "已有插件导入在进行"))
            return
        }
        if (!client.connected.value || !ui.extImportRemote) {
            ui = ui.copy(toast = str("ext.importNeedRelay", "需要新版 relay 才能导入插件：设置 → 连接 → 更新 relay"))
            return
        }
        val ctx = getApplication<Application>()
        viewModelScope.launch(Dispatchers.IO) {
            withContext(Dispatchers.Main) { setExtensionImportState(true, str("ext.importUploading", "正在上传插件压缩包…")) }
            val result = runCatching {
                var name = extensionFileName(ctx, uri)
                if (!name.endsWith(".zip", ignoreCase = true)) name = "$name.zip"
                val size = extensionZipSize(ctx, uri)
                if (size > EXT_IMPORT_MAX_BYTES) {
                    error(str("ext.importTooLarge", "插件压缩包过大（上限 {mb} MB）")
                        .replace("{mb}", (EXT_IMPORT_MAX_BYTES / 1024 / 1024).toString()))
                }
                val input = ctx.contentResolver.openInputStream(uri)
                    ?: error(str("ext.importUnreadable", "无法读取文件"))
                input.use { stream ->
                    client.importExtensionZip(stream, name, size) { _, _ -> }
                }
            }
            finishExtensionImport(result)
        }
    }

    /** Import a plugin directory chosen with the system folder picker. */
    fun importExtensionDir(uri: Uri) {
        if (ui.extensionImportBusy) {
            ui = ui.copy(toast = str("ext.importBusy", "已有插件导入在进行"))
            return
        }
        if (!client.connected.value || !ui.extImportRemote) {
            ui = ui.copy(toast = str("ext.importNeedRelay", "需要新版 relay 才能导入插件：设置 → 连接 → 更新 relay"))
            return
        }
        val ctx = getApplication<Application>()
        viewModelScope.launch(Dispatchers.IO) {
            withContext(Dispatchers.Main) { setExtensionImportState(true, str("ext.importReadingDir", "正在读取插件目录…")) }
            val staging = File(ctx.cacheDir, "ext-import-${System.nanoTime()}")
            val zipFile = File(ctx.cacheDir, "ext-import-${System.nanoTime()}.zip")
            val result = runCatching {
                staging.mkdirs()
                copyDocumentTree(ctx, uri, staging)
                val dirName = extensionTreeName(ctx, uri)
                zipExtensionTree(staging, zipFile, dirName)
                if (zipFile.length() > EXT_IMPORT_MAX_BYTES) {
                    error(str("ext.importTooLarge", "插件压缩包过大（上限 {mb} MB）")
                        .replace("{mb}", (EXT_IMPORT_MAX_BYTES / 1024 / 1024).toString()))
                }
                withContext(Dispatchers.Main) {
                    setExtensionImportState(true, str("ext.importUploading", "正在上传插件压缩包…"))
                }
                zipFile.inputStream().use { stream ->
                    client.importExtensionZip(stream, "$dirName.zip", zipFile.length()) { _, _ -> }
                }
            }
            staging.deleteRecursively()
            zipFile.delete()
            finishExtensionImport(result)
        }
    }

    /** Install a plugin from a Git/npm/HTTPS link (or a Termux local path). */
    fun importExtensionSource(source: String) {
        val link = source.trim()
        if (link.isBlank()) {
            ui = ui.copy(toast = str("ext.importEmptySource", "请输入插件链接"))
            return
        }
        if (ui.extensionImportBusy) {
            ui = ui.copy(toast = str("ext.importBusy", "已有插件导入在进行"))
            return
        }
        if (!client.connected.value || !ui.extImportRemote) {
            ui = ui.copy(toast = str("ext.importNeedRelay", "需要新版 relay 才能导入插件：设置 → 连接 → 更新 relay"))
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            withContext(Dispatchers.Main) {
                setExtensionImportState(
                    true,
                    str("ext.importInstallingSource", "正在安装：{source}").replace("{source}", link.take(80)),
                )
            }
            val result = runCatching { client.importExtensionSource(link) }
            finishExtensionImport(result)
        }
    }

    /**
     * Manual fallback, fired by "at the bottom, keep dragging up": ask for just
     * the tail of the transcript and repair the last assistant bubble if pig has
     * text this screen never received. One request per gesture; the caller owns
     * re-arming.
     */
    fun verifyLastAssistant() {
        if (!client.connected.value || peekInFlight) return
        peekInFlight = true
        val id = "peek-${nextId++}"
        lastPeekRequestId = id
        AppLog.event("stream", "verify requested")
        client.send(
            JSONObject()
                .put("id", id)
                .put("type", "get_messages")
                .put("limit", TAIL_VERIFY_LIMIT),
        )
    }

    internal fun requestMessages(limit: Int = historyWindow, before: Int? = null) {
        val id = "msgs-${nextId++}"
        lastMessagesRequestId = id
        lastMessagesRequestAt = System.currentTimeMillis()
        lastMessagesLimit = limit
        lastMessagesBefore = before
        lastMessagesEpoch = sessionEpoch
        ui = ui.copy(historyLoading = true)
        val request = JSONObject()
            .put("id", id)
            .put("type", "get_messages")
            // The relay answers with a window of messages plus
            // historyStart/historyEnd/historyTotal. Newer relays also accept
            // before=<index> to page backward past the byte budget; older
            // relays ignore it and use the legacy growing limit below.
            .put("limit", limit)
            // Ask for image hashes instead of inline base64. An older
            // relay ignores the field and sends base64 as before.
            .put("imageMode", "ref")
        if (before != null) request.put("before", before)
        client.send(request)
    }

    /**
     * Decode the images of a message the reader can actually see. The row calls
     * this when it enters composition; the relay serves the bytes by hash and
     * the decoded bitmaps stay in a pixel-budgeted cache.
     */
    fun requestImageRefs(message: ChatMsg) {
        if (message.imageRefs.isEmpty()) return
        // A ref already in flight is not requested again: every partial batch
        // recomposes the row, and re-requesting would double the wire and the
        // decode queue. The message still joins the pending set so it is
        // updated when the bytes arrive.
        val toRequest = ArrayList<ImageRef>()
        message.imageRefs.forEach { ref ->
            // The relay already said it cannot serve this one; re-asking on
            // every recomposition would just spin (see handleImageData).
            if (ref.ref in message.failedRefs) return@forEach
            val cached = transcriptImages.get(ref.ref)
            if (cached == null) {
                var fresh = false
                val pending = pendingImageRefs.getOrPut(ref.ref) {
                    fresh = true
                    PendingImageRef(mutableSetOf(), ref.mimeType)
                }
                pending.messageIds.add(message.id)
                if (fresh) toRequest.add(ref)
            } else if (message.images.none { it.bitmap === cached.bitmap }) {
                update(message.id) { it.copy(images = it.images + cached) }
            }
        }
        if (toRequest.isEmpty()) return
        // Older relays ignore this frame's type (they only know the pig ones),
        // but they also never send refs, so this path is unreachable there.
        toRequest.map { it.ref }.chunked(MAX_IMAGE_REFS_PER_REQUEST).forEach { chunk ->
            val refs = JSONArray()
            chunk.forEach { refs.put(it) }
            client.send(
                JSONObject()
                    .put("id", "img-${nextId++}")
                    .put("type", "relay_image_get")
                    .put("refs", refs),
            )
        }
    }

    /**
     * Full-text search over the session store. The drawer filters the session
     * list locally by name/preview; this finds a phrase from any turn.
     * [more] appends the next page instead of replacing the list.
     */
    fun searchMessages(query: String, more: Boolean = false) {
        val q = query.trim()
        if (q.length < 2) {
            searchJob?.cancel()
            searchLoading = false
            searchHits = emptyList()
            searchHasMore = false
            searchOffset = 0
            return
        }
        if (more && (searchLoading || !searchHasMore)) return
        searchJob?.cancel()
        searchLoading = true
        searchAppend = more
        if (!more) searchOffset = 0
        searchJob = viewModelScope.launch {
            // One scan per pause, not per keystroke: the relay reads whole
            // session files.
            if (!more) delay(350)
            if (!client.connected.value) {
                searchLoading = false
                return@launch
            }
            val id = "search-${nextId++}"
            searchRequestId = id
            client.send(
                JSONObject()
                    .put("id", id)
                    .put("type", "relay_search")
                    .put("query", q)
                    .put("offset", searchOffset)
                    .put("limit", SEARCH_PAGE),
            )
        }
    }

    /** Drop the result list (the drawer closed or the query was cleared). */
    fun clearSearch() {
        searchJob?.cancel()
        searchLoading = false
        searchHits = emptyList()
        searchHasMore = false
        searchOffset = 0
        searchRequestId = ""
    }

    /** In-conversation search panel: query, results and cursor. */
    fun searchConversation(query: String, more: Boolean = false) {
        convQuery = query
        val q = query.trim()
        if (q.length < 2) {
            convJob?.cancel()
            convLoading = false
            convHits = emptyList()
            convHasMore = false
            convOffset = 0
            convIndex = -1
            return
        }
        if (more && (convLoading || !convHasMore)) return
        convJob?.cancel()
        convLoading = true
        convAppend = more
        if (!more) {
            convOffset = 0
            convIndex = -1
        }
        convJob = viewModelScope.launch {
            if (!more) delay(300)
            if (!client.connected.value) {
                convLoading = false
                return@launch
            }
            // A new session has no file yet; there is nothing to scan.
            if (ui.sessionFile.isBlank()) {
                convLoading = false
                convHits = emptyList()
                convHasMore = false
                return@launch
            }
            val id = "convsearch-${nextId++}"
            convRequestId = id
            client.send(
                JSONObject()
                    .put("id", id)
                    .put("type", "relay_search")
                    .put("query", q)
                    .put("path", ui.sessionFile)
                    .put("offset", convOffset)
                    .put("limit", SEARCH_PAGE),
            )
        }
    }

    /** Close the panel: stop the scan and forget the query. */
    fun clearConversationSearch() {
        convJob?.cancel()
        convQuery = ""
        convLoading = false
        convHits = emptyList()
        convHasMore = false
        convOffset = 0
        convIndex = -1
    }

    /**
     * Close the panel and land on the hit the reader stopped at: the dialog
     * covers the transcript, so the reveal has to happen once it is gone.
     */
    /**
     * Close the panel and stop highlighting. The view is left where it is:
     * re-locating the last hit here yanked the reader back to an old message
     * after they had already scrolled somewhere else, which looked like the
     * transcript had reordered itself.
     */
    fun closeConversationSearch() {
        clearConversationSearch()
    }

    /** Jump to the previous/next hit in the open conversation. */
    fun stepConversationHit(delta: Int) {
        if (convHits.isEmpty()) return
        val next = (convIndex + delta).coerceIn(0, convHits.lastIndex)
        convIndex = next
        convHits.getOrNull(next)?.let { openSearchHit(it) }
    }

    /** Open one specific hit from the conversation panel. */
    fun openConversationHit(hit: SearchHit) {
        val index = convHits.indexOf(hit)
        if (index >= 0) convIndex = index
        openSearchHit(hit)
    }

    /** Open the session holding a hit and reveal the message in it. */
    fun openSearchHit(hit: SearchHit) {
        locateMessageId = hit.messageId.takeIf { it.isNotBlank() }
        locateMessageAt = hit.at
        if (hit.path.isNotBlank() && hit.path != ui.sessionFile) {
            switchSession(hit.path)
        }
    }

    fun clearLocate() {
        locateMessageId = null
        locateMessageAt = 0L
    }

    /** Cached decoded bytes for an extension `ui_view` image node hash. */
    fun cachedViewImage(ref: String): ImageBitmap? {
        if (ref.isBlank()) return null
        return transcriptImages.get(ref)?.bitmap
    }

    /**
     * Decode an inline `ui_view` image node with the same decoder and
     * pixel-budgeted bitmap cache as transcript `ImageRef` images.
     *
     * Both carriers name image bytes by the lowercase SHA-256 of the bytes, so
     * a picture seen in a transcript and in a panel shares one decoded bitmap.
     * Decoding shares [imageDataMu] with relay image batches: one big bitmap
     * decode at a time bounds the peak on small devices.
     */
    suspend fun loadViewImage(ref: String, mimeType: String, data: String): ImageBitmap? {
        if (ref.isBlank() || data.isBlank()) return null
        transcriptImages.get(ref)?.let { return it.bitmap }
        return imageDataMu.withLock {
            transcriptImages.get(ref)?.let { return@withLock it.bitmap }
            val image = withContext(Dispatchers.Default) {
                decodeChatImage(
                    data,
                    mimeType,
                    maxSourcePixels = VIEW_IMAGE_MAX_SOURCE_PIXELS,
                )
            } ?: return@withLock null
            transcriptImages.put(ref, image)
            image.bitmap
        }
    }

    /** Pull the next older page; the transcript stays a suffix of the session. */
    fun loadOlderHistory() {
        if (ui.historyLoading || !ui.historyHasOlder) return
        // One page per pull: 200 older messages, not the whole session at
        // once. The relay returns a suffix of that size and the existing list
        // grows in place.
        if (historyCursorRemote) {
            val before = historyLoadedStart
            if (before <= 0) return
            ui = ui.copy(historyLoadingOlder = true)
            requestMessages(HISTORY_PAGE, before)
            return
        }
        val target = olderHistoryTarget(historyWindow, historyTotal)
        if (target <= historyWindow) return
        ui = ui.copy(historyLoadingOlder = true)
        requestMessages(target)
    }

    /** Retry button on the "reading history" screen. */
    fun reloadHistory() {
        ui = ui.copy(historyLoading = false, historyLoadingOlder = false)
        requestMessages()
    }

    fun switchSession(path: String) {
        if (path == ui.sessionFile) {
            ui = ui.copy(toast = str("toast.sameSession", "已经是当前会话"))
            return
        }
        doSwitch(path)
    }

    fun confirmSwitch() {
        val session = ui.pendingSwitch ?: return
        ui = ui.copy(pendingSwitch = null)
        doSwitch(session.path)
    }

    fun cancelSwitch() {
        ui = ui.copy(pendingSwitch = null)
    }

    fun newSession() {
        if (awaitingNewSession) {
            // A second tap used to clear the prompts already typed into the
            // conversation that is still being created.
            ui = ui.copy(toast = str("toast.newSessionStarting", "新会话正在启动…"))
            return
        }
        // Any history build still in flight belongs to the session being left.
        sessionEpoch++
        pendingSessionSettings.clear()
        // A get_state reply that still reports this session describes the runtime
        // pig is replacing; the draft and the queued prompt must not follow it.
        newSessionFromFile = ui.sessionFile
        newSessionFromId = ui.sessionId
        newSessionAt = System.currentTimeMillis()
        // The new conversation starts empty. Text kept under the placeholder key
        // belongs to a conversation that never got a file, so it has no key of
        // its own to live under and would leak into this one.
        drafts.remove(pendingDraftKey)
        saveDrafts(force = true)
        currentAssistant = null
        toolPartialRaw.clear()
        resetImageRequests()
        lastImageRepairAt = 0L
        clearLive()
        resetTurnStats()
        pendingToolPartials.clear()
        pendingRunningTools.clear()
        warnedMissingExtensions = ""
        userPickedModelForDraft = false
        prefs.edit().remove("lastSessionFile").apply()
        desiredSessionPath = null
        restorePending = false
        needsHistory = false
        historyHealTried = false
        historyWindow = HISTORY_PAGE
        historyLoadedStart = 0
        historyLoadedEnd = 0
        lastMessagesBefore = null
        historyTotal = 0
        // Open the new conversation right away so the user can start typing;
        // pig creates the session in the background and the queued prompt runs
        // as soon as it is ready. The banner explains the wait.
        awaitingNewSession = true
        pendingNewSessionPrompts.clear()
        messages = emptyList()
        ui = ui.copy(
            readOnly = false,
            busy = false,
            streamingId = null,
            status = "starting",
            pendingMessages = 0,
            historyHasOlder = false,
            historyLoading = false,
            historyLoadingOlder = false,
            sessionId = "",
            sessionFile = "",
            extensionStatuses = emptyMap(),
            pendingAgentRestart = false,
            widgets = emptyList(),
            dismissedWidgets = emptyMap(),
            contextPercent = null,
            contextTokens = 0,
            // Even when the storage key stays the placeholder (a conversation
            // that never got a file), the composer must start empty.
            draftEpoch = ui.draftEpoch + 1,
            contextWindowActual = 0,
            contextCompacted = false,
            cacheHitRate = null,
            usage = SessionUsage(),
            cacheReadTokens = 0,
            cacheInputTokens = 0,
        )
        modelPickedWhileStarting = ""
        // A fresh session comes up on pig's settings default ("medium" now), which
        // silently dropped the level the user was watching. Queue it so it lands
        // on the runtime that replaces this one, in the same order as any other
        // session setting (flushed when pig answers new_session).
        val carryLevel = ui.thinkingLevel.trim()
        if (carryLevel.isNotBlank()) {
            sendSessionSetting(
                JSONObject()
                    .put("id", "think-carry-${nextId++}")
                    .put("type", "set_thinking_level")
                    .put("level", carryLevel),
            )
        }
        client.send(
            JSONObject()
                .put("type", "new_session")
                .put("backend", ui.activeBackend.ifBlank { "pig" }),
        )
        // New sessions always start on the model pinned in the picker, but
        // `new_session` only takes effect when pig answers it (it swaps the
        // runtime in place). Sending set_model here applied it to the session
        // being replaced, and the fresh runtime came up on the settings default
        // - which is what applyDefaultModel() now waits for (see handleResponse).
    }

    /** Switch the active agent backend (`pig`, `agy`, `dsh`). Any running turn on
     *  the previous backend stays parked and keeps executing in the background. */
    fun selectBackend(id: String) {
        val target = id.trim().lowercase()
        if (target.isBlank()) return
        if (ui.status == "compacting") {
            ui = ui.copy(
                toast = str("backend.switchCompacting", "正在压缩上下文，稍后再切换后端"),
            )
            return
        }
        if (client is RelayClient && !client.connected.value) {
            ui = ui.copy(
                status = if (ui.status == "switching") "" else ui.status,
                toast = str("backend.switchOffline", "未连接 relay，正在重连…"),
            )
            reconnect()
            return
        }
        val info = ui.backends.firstOrNull { it.id == target }
        if (info != null && !info.available) {
            ui = ui.copy(
                toast = str("backend.unavailableToast", "{name} 未安装或不可用")
                    .replace("{name}", info.name),
            )
            return
        }
        if (target == ui.activeBackend && ui.status != "switching") {
            return
        }
        sessionEpoch++
        val switchEpoch = sessionEpoch
        pendingSessionSettings.clear()
        drafts.remove(pendingDraftKey)
        saveDrafts(force = true)
        currentAssistant = null
        toolPartialRaw.clear()
        resetImageRequests()
        lastImageRepairAt = 0L
        clearLive()
        resetTurnStats()
        pendingToolPartials.clear()
        pendingRunningTools.clear()
        warnedMissingExtensions = ""
        userPickedModelForDraft = false
        prefs.edit().remove("lastSessionFile").apply()
        desiredSessionPath = null
        restorePending = false
        awaitingNewSession = false
        pendingNewSessionPrompts.clear()
        needsHistory = false
        historyHealTried = false
        historyWindow = HISTORY_PAGE
        historyLoadedStart = 0
        historyLoadedEnd = 0
        lastMessagesBefore = null
        historyTotal = 0
        messages = emptyList()
        models = emptyList()
        ui = ui.copy(
            activeBackend = target,
            defaultModel = defaultModelForBackend(target),
            error = null,
            readOnly = false,
            busy = false,
            streamingId = null,
            status = "switching",
            pendingMessages = 0,
            historyHasOlder = false,
            historyLoading = false,
            historyLoadingOlder = false,
            sessionId = "",
            sessionFile = "",
            model = "",
            thinkingLevel = "",
            thinkingLevels = emptyList(),
            agentMode = "",
            availableModes = emptyList(),
            availableModelCount = 0,
            modelsLoaded = false,
            extensionStatuses = emptyMap(),
            pendingAgentRestart = false,
            widgets = emptyList(),
            dismissedWidgets = emptyMap(),
            contextPercent = null,
            contextTokens = 0,
            contextWindowActual = 0,
            contextCompacted = false,
            cacheHitRate = null,
            usage = SessionUsage(),
            cacheReadTokens = 0,
            cacheInputTokens = 0,
            draftEpoch = ui.draftEpoch + 1,
        )
        client.send(
            JSONObject()
                .put("type", "relay_backend_select")
                .put("id", "backend-${nextId++}")
                .put("backend", target),
        )
        viewModelScope.launch {
            delay(6_000)
            if (sessionEpoch == switchEpoch && ui.status == "switching") {
                ui = ui.copy(
                    status = "",
                    toast = str("backend.switchTimeout", "切换超时，请检查 relay 连接后重试"),
                )
            }
        }
    }

    /** Toggle per-backend auto-approve (skip tool permission dialog on ACP backends). */
    fun setBackendAutoApprove(id: String, enabled: Boolean) {
        val target = id.trim().lowercase()
        ui = ui.copy(
            backends = ui.backends.map {
                if (it.id == target) it.copy(autoApprove = enabled) else it
            },
        )
        client.send(
            JSONObject()
                .put("type", "relay_backends")
                .put("id", "backends-${nextId++}")
                .put("backend", target)
                .put("autoApprove", enabled),
        )
    }

    /** Override or clear (empty string) the launch binary path for a backend in backends.json. */
    fun setBackendCommand(id: String, command: String) {
        val target = id.trim().lowercase()
        val trimmed = command.trim()
        ui = ui.copy(
            backends = ui.backends.map {
                if (it.id == target) it.copy(commandOverride = trimmed) else it
            },
            toast = if (trimmed.isBlank()) {
                str("backend.commandResetToast", "已恢复自动探测命令")
            } else {
                str("backend.commandSavedToast", "已保存自定义命令")
            },
        )
        client.send(
            JSONObject()
                .put("type", "relay_backends")
                .put("id", "backends-${nextId++}")
                .put("backend", target)
                .put("command", trimmed),
        )
    }

    fun refreshBackends() {
        client.send(
            JSONObject()
                .put("type", "relay_backends")
                .put("id", "backends-${nextId++}"),
        )
    }

    /** Fetch AGY account quota usage (`agy usage --json`) through the relay. */
    fun requestAgyUsage(force: Boolean = false) {
        if (client is RelayClient && !client.connected.value) {
            ui = ui.copy(
                agyUsageLoading = false,
                agyUsageError = str("backend.usageOffline", "未连接 relay，无法查询 AGY 用量"),
            )
            return
        }
        ui = ui.copy(agyUsageLoading = true, agyUsageError = null)
        client.send(
            JSONObject()
                .put("type", "relay_backend_usage")
                .put("id", "usage-${nextId++}")
                .put("backend", "agy")
                .put("force", force),
        )
    }

    /** Inspect AGY installation/auth/workspace readiness (`action=status`). */
    fun requestAgyInitStatus() = sendAgyInitAction("status")

    /** Run one-tap AGY initialization (`agy install`, trust workspace, Chinese rule, warm models). */
    fun runAgyInit() = sendAgyInitAction("init")

    /** Run `agy update` via relay and re-check status. */
    fun runAgyUpdate() = sendAgyInitAction("update")

    /** Query DSH profile, providers, plugins, MCP servers, engine params & AGENTS.md. */
    fun requestDshConfig() = sendDshConfigAction("status", null)

    /** Install or initialize official @deepseek-ai/dsh with prebuilt Android ARM64 native addons. */
    fun installDsh() = sendDshConfigAction("install", null)

    /** Update official @deepseek-ai/dsh to latest while preserving user providers & keys. */
    fun updateDsh() = sendDshConfigAction("update", null)

    /** Clean reinstall ~/opt/dsh-termux from scratch using official npm + GitHub prebuilds. */
    fun reinstallDsh() = sendDshConfigAction("reinstall", null)

    fun syncDshFromWeb() = sendDshConfigAction("sync_from_web", null)

    fun syncDshToWeb() = sendDshConfigAction("sync_to_web", null)

    fun importDshFromPig(providerId: String = "", syncWeb: Boolean = true) =
        sendDshConfigAction(
            "import_from_pig",
            JSONObject()
                .put("providerId", providerId)
                .put("syncWeb", syncWeb),
        )

    fun saveDshProvider(
        id: String,
        displayName: String,
        api: String,
        baseUrl: String,
        apiKeyEnv: String,
        apiKey: String,
        models: List<String>,
        syncWeb: Boolean,
    ) = sendDshConfigAction(
        "save_provider",
        JSONObject()
            .put("id", id.trim())
            .put("displayName", displayName.trim())
            .put("api", api.trim())
            .put("baseUrl", baseUrl.trim())
            .put("apiKeyEnv", apiKeyEnv.trim())
            .put("apiKey", apiKey.trim())
            .put("models", JSONArray(models.map { it.trim() }.filter { it.isNotEmpty() }))
            .put("syncWeb", syncWeb),
    )

    fun deleteDshProvider(id: String, syncWeb: Boolean = true) =
        sendDshConfigAction(
            "delete_provider",
            JSONObject().put("id", id.trim()).put("syncWeb", syncWeb),
        )

    fun fetchDshProviderModels(baseUrl: String, apiKey: String, apiKeyEnv: String) =
        sendDshConfigAction(
            "fetch_models",
            JSONObject()
                .put("baseUrl", baseUrl.trim())
                .put("apiKey", apiKey.trim())
                .put("apiKeyEnv", apiKeyEnv.trim()),
        )

    fun setDshDefaultModel(
        provider: String,
        model: String,
        reasoningEffort: String,
        syncWeb: Boolean = true,
    ) = sendDshConfigAction(
        "set_default_model",
        JSONObject()
            .put("provider", provider.trim())
            .put("model", model.trim())
            .put("reasoningEffort", reasoningEffort.trim())
            .put("syncWeb", syncWeb),
    )

    fun toggleDshPlugin(name: String, enabled: Boolean, syncWeb: Boolean = true) =
        sendDshConfigAction(
            "toggle_plugin",
            JSONObject()
                .put("name", name.trim())
                .put("enabled", enabled)
                .put("syncWeb", syncWeb),
        )

    fun installDshPlugin(spec: String) =
        sendDshConfigAction("install_plugin", JSONObject().put("spec", spec.trim()))

    fun removeDshPlugin(name: String, syncWeb: Boolean = true) =
        sendDshConfigAction(
            "remove_plugin",
            JSONObject().put("name", name.trim()).put("syncWeb", syncWeb),
        )

    fun saveDshMcpServer(
        name: String,
        transport: String,
        url: String,
        command: String,
        args: List<String>,
        enabled: Boolean,
        syncWeb: Boolean = true,
    ) = sendDshConfigAction(
        "save_mcp",
        JSONObject()
            .put("name", name.trim())
            .put("transport", transport.trim())
            .put("url", url.trim())
            .put("command", command.trim())
            .put("args", JSONArray(args))
            .put("enabled", enabled)
            .put("syncWeb", syncWeb),
    )

    fun deleteDshMcpServer(name: String, syncWeb: Boolean = true) =
        sendDshConfigAction(
            "delete_mcp",
            JSONObject().put("name", name.trim()).put("syncWeb", syncWeb),
        )

    fun importDshMcpJson(rawJson: String, syncWeb: Boolean = true) =
        sendDshConfigAction(
            "import_mcp_json",
            JSONObject().put("rawJson", rawJson).put("syncWeb", syncWeb),
        )

    fun saveDshEngineParams(
        subagentMaxDepth: Int,
        maxParallelToolCalls: Int,
        shellTimeoutMs: Int,
        searchProvider: String,
        syncWeb: Boolean = true,
    ) = sendDshConfigAction(
        "save_engine_params",
        JSONObject()
            .put("subagentMaxDepth", subagentMaxDepth)
            .put("maxParallelToolCalls", maxParallelToolCalls)
            .put("shellTimeoutMs", shellTimeoutMs)
            .put("searchProvider", searchProvider.trim())
            .put("syncWeb", syncWeb),
    )

    fun saveDshAgentsMd(content: String) =
        sendDshConfigAction("save_agents_md", JSONObject().put("content", content))

    private fun sendDshConfigAction(action: String, payload: JSONObject?) {
        if (client is RelayClient && !client.connected.value) {
            ui = ui.copy(
                dshConfigBusy = false,
                dshConfigError = str("backend.dshConfigOffline", "未连接 relay，无法读写 DSH 配置"),
            )
            return
        }
        ui = ui.copy(dshConfigBusy = true, dshConfigError = null)
        val frame = JSONObject()
            .put("type", "relay_dsh_config")
            .put("id", "dsh-cfg-${nextId++}")
            .put("action", action)
        if (payload != null) frame.put("payload", payload)
        client.send(frame)
    }

    private fun sendAgyInitAction(action: String) {
        if (client is RelayClient && !client.connected.value) {
            ui = ui.copy(
                agyInitBusy = false,
                agyInitError = str("backend.initOffline", "未连接 relay，无法初始化 AGY"),
            )
            return
        }
        ui = ui.copy(agyInitBusy = true, agyInitError = null)
        client.send(
            JSONObject()
                .put("type", "relay_backend_init")
                .put("id", "init-${nextId++}")
                .put("backend", "agy")
                .put("action", action),
        )
    }

    /** Launch `agy login` in foreground Termux so the user can complete OAuth sign-in. */
    fun openAgyLoginInTermux() {
        val ctx = getApplication<Application>()
        val agyBin = ui.backends.firstOrNull { it.id == "agy" }?.command.orEmpty().ifBlank { "agy" }
        val err = RelayLauncher.loginAgy(ctx, cwd, agyBin)
        if (err != null) {
            ui = ui.copy(
                agyInitError = err,
                toast = err,
            )
        } else {
            ui = ui.copy(
                toast = str("backend.agyLoginOpened", "已在 Termux 打开 agy login，完成授权后返回点「检测」或「一键初始化」"),
            )
        }
    }

    /** Switch ACP session mode (e.g. AGY `default`, `accept-edits`, `plan`). */
    fun setAgentMode(modeId: String) {
        val target = modeId.trim()
        if (target.isBlank()) return
        client.send(
            JSONObject()
                .put("id", "mode-${nextId++}")
                .put("type", "set_mode")
                .put("modeId", target),
        )
    }

    /** Fork an ACP session (AGY `session/fork`) into a new branch and open it. */
    fun forkSession(session: SessionInfo) {
        if (session.path.isBlank()) return
        client.send(
            JSONObject()
                .put("id", "fork-${nextId++}")
                .put("type", "relay_session_fork")
                .put("path", session.path),
        )
    }

    /** Composer key for the session that is being created but has no file yet. */
    internal val pendingDraftKey = "\u0000pending"

    /** Key the composer should store its text under right now. It is never
     *  empty: a conversation without a session file yet keeps its text under the
     *  placeholder key, and [adoptPendingDraft] hands it over once pig reports
     *  the file. An empty key dropped whatever the user typed. */
    fun draftKey(): String = ui.sessionFile.ifBlank { pendingDraftKey }

    fun draftText(key: String): String = if (key.isEmpty()) "" else drafts[key].orEmpty()

    fun setDraft(key: String, text: String) {
        if (key.isEmpty()) return
        val current = drafts[key].orEmpty()
        if (current == text) return
        if (text.isBlank()) drafts.remove(key) else drafts[key] = text
        while (drafts.size > 30) {
            drafts.remove(drafts.keys.first())
        }
        saveDrafts(force = false)
    }

    /** Remember the cards the session that owns [file] shows. An empty list
     *  drops the entry, so a cleared card is not resurrected later. */
    internal fun rememberWidgets(file: String = ui.sessionFile) {
        if (file.isBlank()) return
        val widgets = ui.widgets
        if (widgets.isEmpty()) {
            if (widgetSnapshots.remove(file) != null) saveWidgetSnapshots()
            return
        }
        val array = JSONArray()
        widgets.forEach { widget ->
            array.put(
                JSONObject()
                    .put("key", widget.key)
                    .put("lines", JSONArray(widget.lines))
                    .put("placement", widget.placement),
            )
        }
        widgetSnapshots.remove(file)
        widgetSnapshots[file] = JSONObject()
            .put("at", System.currentTimeMillis())
            .put("widgets", array)
        while (widgetSnapshots.size > WIDGET_SNAPSHOT_SESSIONS) {
            widgetSnapshots.remove(widgetSnapshots.keys.first())
        }
        saveWidgetSnapshots()
    }

    /** Rename a session: the live pig renames the current one, the relay appends
     *  a session_info entry for any other file. */
    fun renameSession(session: SessionInfo, name: String) {
        val clean = name.trim().replace(Regex("[\\r\\n]+"), " ").take(80)
        val current = session.path == ui.sessionFile
        if (current && client.connected.value) {
            client.send(
                JSONObject()
                    .put("id", "rename-${nextId++}")
                    .put("type", "set_session_name")
                    .put("name", clean),
            )
        } else {
            client.send(
                JSONObject()
                    .put("id", "rename-${nextId++}")
                    .put("type", "relay_session_rename")
                    .put("path", session.path)
                    .put("name", clean),
            )
        }
        ui = ui.copy(sessions = ui.sessions.map { if (it.path == session.path) it.copy(name = clean) else it })
    }

    /** True while this session is producing a turn (or has queued turns). */
    fun isSessionRunning(session: SessionInfo): Boolean {
        if (session.path == ui.sessionFile) {
            return ui.busy || ui.streamingId != null || ui.pendingMessages > 0 ||
                ui.status == "thinking" || ui.status == "working" || ui.status == "compacting"
        }
        return session.busy
    }

    fun deleteSession(session: SessionInfo): Boolean {
        if (isSessionRunning(session)) return false
        client.send(
            JSONObject()
                .put("id", "delete-${nextId++}")
                .put("type", "relay_session_delete")
                .put("path", session.path),
        )
        return true
    }

    /** Moves a session out of the drawer without deleting the file. */
    fun archiveSession(session: SessionInfo): Boolean {
        if (isSessionRunning(session)) return false
        client.send(
            JSONObject()
                .put("id", "archive-${nextId++}")
                .put("type", "relay_session_archive")
                .put("path", session.path),
        )
        return true
    }

    fun loadArchivedSessions() {
        client.send(JSONObject().put("id", "archived-${nextId++}").put("type", "relay_archived_sessions"))
    }

    fun restoreArchived(session: SessionInfo) {
        client.send(
            JSONObject()
                .put("id", "restore-${nextId++}")
                .put("type", "relay_session_restore")
                .put("path", session.path),
        )
    }

    fun purgeArchived(session: SessionInfo) {
        client.send(
            JSONObject()
                .put("id", "purge-${nextId++}")
                .put("type", "relay_session_purge")
                .put("path", session.path),
        )
    }

    fun clearLocal() {
        messages = emptyList()
        ui = ui.copy(extensionStatuses = emptyMap())
    }

    /**
     * Hide a widget until the extension sends different content. There is no
     * reply channel for widgets, so this is local-only by design: an extension
     * cannot be told that its card was dismissed.
     */
    fun dismissWidget(key: String) {
        val widget = ui.widgets.firstOrNull { it.key == key } ?: return
        ui = ui.copy(
            widgets = ui.widgets.filterNot { it.key == key },
            dismissedWidgets = ui.dismissedWidgets + (key to widget.lines.joinToString("\n")),
        )
        rememberWidgets(widgetsFile.ifBlank { ui.sessionFile })
    }

    /** Collapse/expand a widget card. Stored in prefs so it survives a restart. */
    fun toggleWidgetCollapsed(key: String) {
        if (key.isBlank()) return
        val next = if (key in ui.collapsedWidgets) {
            ui.collapsedWidgets - key
        } else {
            ui.collapsedWidgets + key
        }
        ui = ui.copy(collapsedWidgets = next)
        prefs.edit().putStringSet("collapsedWidgets", next).apply()
    }

    fun injectWindow(text: String) {
        val result = AppUiParser.parseWindow(text)
        val window = result.window
        if (window == null) {
            ui = ui.copy(
                windowError = result.warnings.firstOrNull()
                    ?: str("error.invalidWindow", "窗口无效"),
            )
            return
        }
        val existing = ui.windows.any { it.id == window.id }
        val windows = if (existing) {
            ui.windows.map { if (it.id == window.id) window else it }
        } else {
            ui.windows + window
        }
        ui = ui.copy(windows = windows, windowError = result.warnings.firstOrNull())
    }

    fun closeWindow(id: String, force: Boolean = false) {
        val window = ui.windows.firstOrNull { it.id == id } ?: return
        // Back / sheet swipe honour `dismissible`; an explicit pack action
        // (builtin:close) passes force and can always close its own window.
        if (!window.dismissible && !force) return
        if (window.source != "debug") {
            dismissedWindows[window.source] = window.id
            trimDismissedWindows()
            saveDismissedWindows()
        }
        windowPositions.remove(id)
        ui = ui.copy(windows = ui.windows.filterNot { it.id == id })
    }

    fun closeTopWindow() {
        ui.windows.lastOrNull()?.let { closeWindow(it.id) }
    }

    fun focusWindow(id: String) {
        val window = ui.windows.firstOrNull { it.id == id } ?: return
        if (ui.windows.lastOrNull()?.id == id) return
        ui = ui.copy(windows = ui.windows.filterNot { it.id == id } + window)
    }

    fun positionOf(id: String): WindowPos {
        windowPositions[id]?.let { return it }
        val index = ui.windows.indexOfFirst { it.id == id }.coerceAtLeast(0)
        return WindowPos(16f + (index % 5) * 14f, 96f + (index % 5) * 18f)
    }

    fun moveWindow(id: String, dx: Float, dy: Float, maxX: Float, maxY: Float) {
        val current = positionOf(id)
        windowPositions[id] = WindowPos(
            (current.x + dx).coerceIn(0f, maxX),
            (current.y + dy).coerceIn(0f, maxY),
        )
    }

    fun handleWindowAction(windowId: String, action: String) {
        if (action.startsWith("pack:")) {
            runPackAction(action.removePrefix("pack:"), windowId)
            return
        }
        when {
            action == "builtin:close" -> closeWindow(windowId, force = true)
            action.startsWith("builtin:copy:") -> {
                val value = action.removePrefix("builtin:copy:")
                val clipboard = getApplication<Application>()
                    .getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("Pig", value))
                ui = ui.copy(toast = str("toast.copied", "已复制"))
            }
            action.startsWith("ext:") -> {
                val command = action.removePrefix("ext:").trim()
                AppLog.event("action", "window $windowId -> $command")
                if (command.isEmpty()) {
                    ui = ui.copy(toast = str("toast.extMissingCommand", "ext 动作缺少命令名"))
                    return
                }
                // Sending an unregistered slash command makes pig treat it as a
                // chat message; say what is actually wrong instead. Until the
                // first get_commands reply the list is empty, and blocking on
                // that would make a working extension look missing.
                if (ui.commands.isNotEmpty() && !isCommandRegistered(command)) {
                    warnMissingExtensions(listOf(command.substringBefore(' ')))
                    return
                }
                val payload = formPayload(windowId)
                val message = if (payload == null) "/$command" else "/$command $payload"
                val busy = agentBusyNow()
                val cmd = JSONObject()
                    .put("id", "act-${nextId++}")
                    .put("type", "prompt")
                    .put("message", message)
                if (busy) cmd.put("streamingBehavior", "followUp")
                if (awaitingNewSession) pendingNewSessionPrompts += cmd else client.send(cmd)
                ui = ui.copy(
                    toast = if (busy) {
                        str("toast.commandQueued", "会话运行中：/{command} 将在本轮结束后执行")
                            .replace("{command}", command)
                    } else {
                        str("toast.commandSent", "已发送 /{command}")
                            .replace("{command}", command)
                    },
                )
            }
            action.isBlank() -> Unit
            else -> ui = ui.copy(
                toast = str("toast.unknownAction", "未知动作: {action}")
                    .replace("{action}", action),
            )
        }
    }

    /**
     * Opens a drawer entry's window. The last parsed definition is cached, so a
     * window the user closed can be reopened without waiting for a pack push;
     * the command is still sent to refresh its contents from the extension.
     */
    /** Opens a cached pack window by id, regardless of autoOpen/nav. */
    fun openWindowById(id: String) {
        if (id.isBlank()) return
        refreshDataSources("window_open")
        dismissedWindows.entries.removeAll { it.value == id }
        val existing = ui.windows.firstOrNull { it.id == id }
        if (existing != null) {
            focusWindow(id)
            return
        }
        val cached = knownWindows[id] ?: run {
            ui = ui.copy(
                toast = str("toast.noWindow", "还没有窗口 {id}")
                    .replace("{id}", id),
            )
            return
        }
        ui = ui.copy(windows = ui.windows + cached)
    }

    fun openNavItem(item: NavItem) {
        // `native:providers` is rendered by the app; the pack owns the entry
        // (label, icon, placement), not the UI. `providers` is the value older
        // provider-ui releases wrote, kept for installs that have not synced
        // their nav.json yet.
        if (item.window == "native:providers" || item.window == "providers") {
            openProviderManager()
            return
        }
        if (item.action.startsWith("pack:")) {
            runPackAction(item.action.removePrefix("pack:"), null)
            refreshDataSources("window_open")
            return
        }
        dismissedWindows.entries.removeAll { it.value == item.window }
        refreshDataSources("window_open")
        if (ui.windows.none { it.id == item.window }) {
            knownWindows[item.window]?.let { cached ->
                windowPositions.remove(item.window)
                ui = ui.copy(windows = ui.windows + cached)
            }
        }
        if (item.command.isNotBlank()) {
            if (!ui.connected) {
                ui = ui.copy(
                    toast = str("toast.notConnectedRefresh", "未连接 relay，无法刷新 {label}")
                        .replace("{label}", item.label),
                )
                return
            }
            if (ui.commands.isNotEmpty() && !isCommandRegistered(item.command)) {
                warnMissingExtensions(listOf(item.command.substringBefore(' ')))
                return
            }
            client.send(
                JSONObject()
                    .put("id", "nav-${nextId++}")
                    .put("type", "prompt")
                    .put("message", "/${item.command}"),
            )
            ui = ui.copy(
                toast = str("toast.openedWindow", "已打开 {label}")
                    .replace("{label}", item.label),
            )
        } else if (knownWindows[item.window] == null) {
            ui = ui.copy(
                toast = str("toast.noWindowFor", "还没有 {label} 窗口")
                    .replace("{label}", item.label),
            )
        }
    }

    fun dismissError() {
        ui = ui.copy(error = null)
    }

    fun consumeToast() {
        ui = ui.copy(toast = null)
    }

    /** Hide the dialog without answering: the request stays pending. */
    fun hidePending() {
        if (ui.pending != null) ui = ui.copy(pendingHidden = true)
    }

    fun showPending() {
        if (ui.pending != null) ui = ui.copy(pendingHidden = false)
    }

    fun answer(value: String? = null, confirmed: Boolean? = null, cancelled: Boolean = false) {
        val pending = ui.pending ?: return
        val response = JSONObject().put("type", "extension_ui_response").put("id", pending.id)
        when {
            cancelled -> response.put("cancelled", true)
            confirmed != null -> response.put("confirmed", confirmed)
            else -> response.put("value", value ?: "")
        }
        client.send(response)
        val next = pendingUiRequests.removeFirstOrNull()
        ui = ui.copy(
            pending = next,
            pendingHidden = next == null && ui.pendingHidden,
            pendingQueue = pendingUiRequests.size,
        )
    }

    fun handleDebugEvent(text: String) {
        val event = runCatching { JSONObject(text) }.getOrNull()
        if (event == null) {
            ui = ui.copy(toast = "debug event 不是 JSON")
            return
        }
        handle(event)
    }

    fun assetHash(path: String): String = packAssetHashes[path] ?: ""

    fun cachedImage(path: String, hash: String): ImageBitmap? = imageCache["$path@$hash"]

    fun loadImage(path: String, hash: String) {
        if (path.isBlank()) return
        val key = "$path@$hash"
        if (imageCache.containsKey(key) || !imageLoading.add(key)) return
        val encoded = packAssets[path]
        if (encoded == null || encoded.length > PACK_ASSET_MAX_B64_CHARS) {
            imageLoading.remove(key)
            return
        }
        viewModelScope.launch {
            val image = withContext(Dispatchers.Default) {
                runCatching {
                    val bytes = Base64.decode(encoded, Base64.DEFAULT)
                    // A 3000x3000 PNG is ~36 MB decoded; sample it down before
                    // it reaches the composition cache.
                    decodeSampledImage(bytes, PACK_IMAGE_MAX_DIM)?.asImageBitmap()
                }.getOrNull()
            }
            imageLoading.remove(key)
            if (image != null) {
                val bytes = runCatching { image.asAndroidBitmap().byteCount }.getOrDefault(0)
                imageCache[key] = image
                packImageLru.remove(key)
                packImageLru[key] = bytes
                packImageBytes += bytes
                while ((packImageBytes > PACK_IMAGE_CACHE_BYTES ||
                        packImageLru.size > PACK_IMAGE_CACHE_ENTRIES) &&
                    packImageLru.size > 1
                ) {
                    val oldest = packImageLru.keys.firstOrNull() ?: break
                    packImageBytes -= packImageLru.remove(oldest) ?: 0
                    if (oldest != key) imageCache.remove(oldest)
                }
                if (packImageBytes < 0) packImageBytes = 0
            }
        }
    }

    /**
     * Form state is namespaced by the pack hash: switching packs must not
     * reuse a value from a field that happens to share the window/field id.
     */
    internal fun formKey(windowId: String, fieldId: String): String =
        "${ui.uiPackHash}/$windowId/$fieldId"

    fun formValue(windowId: String, fieldId: String, fallback: String): String =
        formValues[formKey(windowId, fieldId)] ?: fallback

    fun setFormValue(windowId: String, fieldId: String, value: String) {
        if (fieldId.isBlank()) return
        formValues[formKey(windowId, fieldId)] = value
    }

    fun formPayload(windowId: String): String? {
        val window = ui.windows.firstOrNull { it.id == windowId } ?: return null
        val fields = mutableListOf<UiNode>()
        collectFields(window.body, fields)
        if (fields.isEmpty()) return null
        val values = JSONObject()
        fields.forEach { node ->
            val stored = formValues[formKey(windowId, node.fieldId)]
            val value = stored ?: when (node.type) {
                "toggle" -> node.checked.toString()
                // The select UI shows the first option when nothing was picked;
                // submitting initialValue (usually "") sent an empty choice.
                "select" -> node.options.firstOrNull()?.value ?: node.initialValue
                else -> node.initialValue
            }
            values.put(node.fieldId, value)
        }
        return values.toString()
    }

    internal fun collectFields(node: UiNode, out: MutableList<UiNode>) {
        if (node.type == "textfield" || node.type == "select" || node.type == "toggle") out.add(node)
        node.children.forEach { collectFields(it, out) }
    }

    internal fun append(message: ChatMsg) {
        messages = messages + message
    }

    /** True between `relay_restart` and its `relay_restarted` reply. */
    internal var restartInFlight = false
    /** The next relay_restarted toast should talk about providers, not ctx pins. */
    internal var providerRestartPending = false

    /** Notices retired in this process; a history render must not bring them back. */
    internal val resolvedNotices = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    /** Errors written by the app itself (relay/transport), kept per session. */
    internal val noticesDir: File
        get() = File(getApplication<Application>().filesDir, "notices")

    internal fun noticeKey(): String? {
        val session = ui.sessionFile.ifBlank { ui.sessionId }
        if (session.isBlank()) return null
        return session.substringAfterLast('/').removeSuffix(".jsonl").ifBlank { null }
    }

    /**
     * A failure is part of the transcript, not a toast: append it as a notice
     * and keep it on disk so a restart or a session switch still shows it.
     */
    /** Extension errors repeat per event; show each distinct one once. */
    internal val recentExtensionErrors = ArrayDeque<String>()

    internal fun showExtensionError(text: String) {
        if (recentExtensionErrors.contains(text)) return
        recentExtensionErrors.addLast(text)
        while (recentExtensionErrors.size > 50) recentExtensionErrors.removeFirst()
        AppLog.event("extension", text)
        appendNotice(text)
        ui = ui.copy(toast = text.take(300))
    }

    internal var lastRelayToastAt = 0L
    internal var lastRelayToastText = ""

    /** A relay/pig line: always into the log, failures also onto the screen. */
    internal fun handleRelayLog(source: String, level: String, message: String, replay: Boolean) {
        if (message.isBlank()) return
        AppLog.event(if (source == "pig") "pig" else "relay", message)
        if (replay || level != "error") return
        toastRelayError(source, message)
    }

    internal fun toastRelayError(source: String, message: String) {
        if (message.isBlank()) return
        // Relay versions before 1.1.63 logged a deliberate stop (session
        // switch, deleted session, idle park) as an error exit. The process
        // ending is the point, not a failure.
        if (message.contains("pig stopped") ||
            message.contains("code=143") ||
            message.contains("code=0 err=<nil>") ||
            message.contains("acp client exited: code=0") ||
            message.contains("signal: terminated") ||
            message.contains("Initialized Android local timezone") ||
            message.contains("logging before google.Init: I") ||
            message.contains("logging before google.Init: W")
        ) {
            return
        }
        val now = System.currentTimeMillis()
        if (message == lastRelayToastText || now - lastRelayToastAt < 3_000) return
        lastRelayToastAt = now
        lastRelayToastText = message
        val prefix = if (source == "pig") "pig" else "relay"
        ui = ui.copy(toast = "$prefix: ${message.take(300)}")
    }

    internal fun appendNotice(text: String) {
        if (text.isBlank()) return
        AppLog.event("notice", text)
        append(
            ChatMsg(
                id = "n${nextId++}",
                role = Role.NOTICE,
                text = text,
                isError = true,
                at = System.currentTimeMillis(),
            ),
        )
        noticesCache = null
        val key = noticeKey() ?: return
        val record = JSONObject()
            .put("text", text)
            .put("ts", System.currentTimeMillis())
            .toString() + "\n"
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                noticesDir.mkdirs()
                File(noticesDir, "$key.jsonl").appendText(record)
            }
        }
    }

    /**
     * Drop a notice that stopped being true (e.g. an old relay rejected the
     * model-override frame and the notice is now stale). Removes it from the
     * transcript and from the on-disk log so it stops replaying.
     */
    internal fun resolveNotice(text: String) {
        if (text.isBlank()) return
        // The stored text was produced with whatever pack was active back then,
        // so match on the stable part rather than the current wording.
        val markers = listOf(text, "上下文长度仅在本机生效").filter { it.isNotBlank() }
        fun stale(candidate: String) = candidate.isNotBlank() && markers.any { candidate.contains(it) }
        resolvedNotices.addAll(markers)
        noticesCache = null
        messages = messages.filterNot { it.role == Role.NOTICE && stale(it.text) }
        val key = noticeKey() ?: return
        val file = File(noticesDir, "$key.jsonl")
        if (!file.isFile) return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val kept = file.readLines().filterNot { line ->
                    stale(runCatching { JSONObject(line).optString("text") }.getOrDefault(""))
                }
                if (kept.isEmpty()) file.delete() else file.writeText(kept.joinToString("\n", postfix = "\n"))
            }
        }
    }

    /** Per-session cache: a history render must not hit the disk. */
    @Volatile
    internal var noticesCache: Pair<String, List<ChatMsg>>? = null

    /** Notices written earlier for the current session, oldest first. */
    internal fun readNotices(): List<ChatMsg> {
        val key = noticeKey() ?: return emptyList()
        noticesCache?.let { (cachedKey, cached) -> if (cachedKey == key) return cached }
        val file = File(noticesDir, "$key.jsonl")
        if (!file.isFile) return emptyList()
        val loaded = runCatching {
            file.useLines { lines ->
                lines.mapIndexedNotNull { index, line ->
                    val item = runCatching { JSONObject(line) }.getOrNull()
                        ?: return@mapIndexedNotNull null
                    val text = item.optString("text")
                    if (text.isBlank() || text in resolvedNotices) {
                        null
                    } else {
                        ChatMsg(
                            id = "n${item.optLong("ts")}-$index",
                            role = Role.NOTICE,
                            text = text,
                            isError = true,
                            at = item.optLong("ts"),
                        )
                    }
                }.toList()
            }
        }.getOrDefault(emptyList())
        noticesCache = key to loaded
        return loaded
    }

    internal fun update(id: String, block: (ChatMsg) -> ChatMsg) {
        var found = false
        val next = messages.map {
            if (it.id == id) {
                found = true
                block(it)
            } else {
                it
            }
        }
        if (!found) {
            // A delta whose bubble was replaced by a history rebuild used to
            // vanish without a trace, which is what a stream stuck on its last
            // snapshot looks like. Leave a throttled line in app.log instead.
            val now = System.currentTimeMillis()
            if (now - lastMissLogAt > 2_000) {
                lastMissLogAt = now
                AppLog.event("stream", "update missed id=$id streaming=${ui.streamingId}")
            }
            return
        }
        messages = next
    }

    internal fun remove(id: String) {
        messages = messages.filterNot { it.id == id }
    }

    /** Raise an intent of a mounted extension view. */
    fun raiseViewIntent(
        mount: ExtViewMount,
        intentName: String,
        nodeKey: String?,
        arg: JSONObject,
    ) {
        val attachment = viewAttachment ?: return
        val request = JSONObject()
            .put("id", "view-intent-${nextId++}")
            .put("type", "ui_view_intent")
            .put("attachment", attachment)
            .put("plugin", mount.plugin)
            .put(
                "mount",
                JSONObject()
                    .put("key", mount.key)
                    .put("epoch", mount.epoch)
                    .put("rev", mount.rev),
            )
            .put("intent", intentName)
            .put("arg", arg)
        if (!nodeKey.isNullOrBlank()) request.put("nodeKey", nodeKey)
        AppLog.event("view", "intent ${mount.plugin}/${mount.key} $intentName")
        client.send(request)
    }

    /** Access-ordered LRU: newest last, and switching back to a session revives it. */
    internal val historyCache = LinkedHashMap<String, CachedHistory>(8, 0.75f, true)

    /** Parse and apply a pack (relay push or an imported local pack). */
    /** Serializes pack applications: a slower older push must not win. */
    internal var packApplyGeneration = 0

    /**
     * Screenshots already decoded, shared by rebuilds and by page growth so an
     * older page does not pay for base64 + JPEG again. Keyed by
     * `message timestamp#block index`; the size is in pixels.
     */
    internal val historyImageCache =
        object : LruCache<String, ChatImage>(HISTORY_IMAGE_CACHE_PIXELS) {
            override fun sizeOf(key: String, value: ChatImage): Int =
                value.bitmap.width * value.bitmap.height
        }

    override fun onCleared() {
        if (current === this) current = null
        windowPositions.clear()
        formValues.clear()
        // The Activity may be destroyed while the keep-alive service keeps the
        // process alive. Close the socket so a later ViewModel cannot end up
        // with a second relay connection; onResume reconnects and restores the
        // session file.
        client.close()
        // Do not stop KeepAliveService here: the Activity can be destroyed by
        // the system while the user expects the background session to stay
        // connected. The service follows the user's setting (onForeground).
        super.onCleared()
    }

    internal fun newToken(): String = UUID.randomUUID().toString().replace("-", "")

    companion object {
        @Volatile
        var current: AppViewModel? = null
            private set

        /** UI-pack / built-in string lookup for services and launchers outside a composition. */
        fun packString(key: String, fallback: String): String =
            I18n.t(key, fallback, current?.ui?.uiPack)
    }
}
