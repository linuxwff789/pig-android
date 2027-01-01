package com.linuxwff.pigapp.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlin.math.roundToInt
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.pointer.pointerInput
import com.linuxwff.pigapp.AppLog
import com.linuxwff.pigapp.AppUiState
import com.linuxwff.pigapp.AppViewModel
import com.linuxwff.pigapp.BackupExporter
import com.linuxwff.pigapp.I18n
import com.linuxwff.pigapp.LogExporter
import com.linuxwff.pigapp.truncateForClipboard
import com.linuxwff.pigapp.PIG_COMPAT_VERSION
import com.linuxwff.pigapp.RelayLauncher
import com.linuxwff.pigapp.UpdateChecker
import com.linuxwff.pigapp.compareVersionNames
import com.linuxwff.pigapp.UpdateInfo
import com.linuxwff.pigapp.UiSettingsLayout
import com.linuxwff.pigapp.resolve
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun SetupDialog(ui: AppUiState, vm: AppViewModel) {
    val context = LocalContext.current
    val command = RelayLauncher.installCommand(context)
    val enableCommand = RelayLauncher.enableExternalAppsCommand()
    val termuxInstalled = RelayLauncher.isTermuxInstalled(context)
    val permitted = RelayLauncher.hasPermission(context)
    val scheme = MaterialTheme.colorScheme
    // Termux works in its own sandbox: the only progress the app can honestly
    // show is time-based staging plus the moment the relay answers.
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(ui.installRunning) {
        while (ui.installRunning) {
            now = System.currentTimeMillis()
            delay(1000)
        }
    }
    val elapsed = if (ui.installRunning && ui.installStartedAt > 0) {
        ((now - ui.installStartedAt) / 1000).coerceAtLeast(0)
    } else {
        0
    }
    // The same installer serves the first install and a relay update; keep the
    // title honest about which one is running.
    val updatingRelay = ui.installRunning && ui.relayVersion.isNotBlank()
    val stage = when {
        elapsed < 45 -> packText("setup.stageStart", "正在下载安装脚本（会先换国内源）")
        elapsed < 150 -> packText("setup.stagePig", "正在安装 pig")
        elapsed < 360 -> packText(
            "setup.stageGo",
            "正在安装 Go 并构建扩展（最慢的一步，约 100MB）",
        )
        elapsed < 720 -> packText("setup.stageLong", "还在构建扩展；Termux 窗口里能看到实时日志")
        else -> packText(
            "setup.stageStuck",
            "超过 12 分钟还没连上：去 Termux 看看是不是报错了，可以点「重试」。",
        )
    }
    PackAlertDialog(
        onDismissRequest = vm::dismissSetup,
        shape = RoundedCornerShape(24.dp),
        containerColor = scheme.surface,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                BrandAvatar(30.dp)
                Spacer(Modifier.width(10.dp))
                Text(
                    if (updatingRelay) {
                        packText("setup.titleUpdate", "正在更新 relay")
                    } else {
                        packText("setup.title", "Termux 后端还没准备好")
                    },
                )
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (ui.installRunning) {
                    if (ui.installTotal > 0) {
                        // The relay forwards the installer's own stage file, so
                        // this is real progress instead of a guessed timeline.
                        LinearProgressIndicator(
                            progress = {
                                (ui.installStep.toFloat() / ui.installTotal)
                                    .coerceIn(0f, 1f)
                            },
                            modifier = Modifier.fillMaxWidth(),
                            color = scheme.primary,
                            trackColor = scheme.surfaceVariant,
                        )
                        Text(
                            packText("setup.installStage", "步骤 {step}/{total} · {message}")
                                .replace("{step}", ui.installStep.toString())
                                .replace("{total}", ui.installTotal.toString())
                                .replace("{message}", ui.installMessage),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    } else {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth(),
                            color = scheme.primary,
                            trackColor = scheme.surfaceVariant,
                        )
                    }
                    Text(
                        packText("setup.installElapsed", "安装中 · 已 {seconds}s").replace(
                            "{seconds}",
                            elapsed.toString(),
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    // Before the relay exists (mirror/pig/Go) only the
                    // time-based hint is honest; later the real stage is shown.
                    if (ui.installTotal == 0) {
                        Text(
                            stage,
                            style = MaterialTheme.typography.labelSmall,
                            color = scheme.onSurfaceVariant,
                        )
                    }
                    Text(
                        packText(
                            "setup.installAutoConnect",
                            "装好后这里会自动连上，不用再点重试。",
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant,
                    )
                    Text(
                        packText(
                            "setup.safeStartHint",
                            "安装卡住、或扩展导致 pig 起不来时用：不等安装完成，先以安全模式进入。保留内置扩展（自定义供应商、密钥打码仍可用），只停用户扩展。",
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = vm::skipInstall) {
                            ButtonText(
                                packText("setup.safeStart", "安全模式启动"),
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                    }
                }
                Text(
                    packText("setup.intro", "Pig App 只是前端：pig 和 pig-relay 要装在 Termux 里。"),
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (ui.termuxBlocked) {
                    // Termux refuses everything until this switch is on; it is
                    // the only step the app cannot do for the user, so it gets
                    // the shortest possible command of its own.
                    Text(
                        packText(
                            "setup.enableTitle",
                            "1. 让 Termux 允许 App 执行命令（只需一次）",
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        packText(
                            "setup.enableHint",
                            "全新 Termux 默认关闭 allow-external-apps，App 的后台命令会被直接拒绝。在 Termux 里跑这一行：",
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant,
                    )
                    Surface(
                        color = scheme.surfaceVariant.copy(alpha = 0.6f),
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, scheme.outline.copy(alpha = 0.5f)),
                    ) {
                        SelectionContainer {
                            Text(
                                enableCommand,
                                fontFamily = packCodeFont(),
                                fontSize = 11.sp,
                                modifier = Modifier.padding(10.dp),
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = vm::copyExternalAppsAndOpen) {
                            ButtonText(packText("setup.enableAndOpen", "复制并打开 Termux"))
                        }
                        TextButton(onClick = vm::copyExternalAppsCommand) {
                            ButtonText(packText("setup.copyOnly", "只复制"))
                        }
                    }
                    Text(
                        packText(
                            "setup.enableThen",
                            "2. 粘贴回车后回到这里，点「一键安装」；它会显示进度并自动连接。",
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        packText(
                            "setup.installOrManual",
                            "也可以直接在 Termux 里跑下面这条，它会一并开启开关：",
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant,
                    )
                } else if (!termuxInstalled) {
                    Text(
                        packText("setup.installTermuxStep", "1. 先从 F-Droid 安装 Termux（Play 版已停更）"),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        packText(
                            "setup.openTermuxStep",
                            "2. 打开 Termux，运行下方命令；装完再回 App 授权并重试。",
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                } else {
                    Text(
                        packText("setup.stepCopy", "1. 点「复制命令」"),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        packText("setup.stepPaste", "2. 点「打开 Termux」，粘贴并回车"),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        packText("setup.stepWait", "3. 装完回到这里，会自动连接"),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                Surface(
                    color = scheme.surfaceVariant.copy(alpha = 0.6f),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, scheme.outline.copy(alpha = 0.5f)),
                ) {
                    SelectionContainer {
                        Text(
                            command,
                            fontFamily = packCodeFont(),
                            fontSize = 11.sp,
                            modifier = Modifier.padding(10.dp),
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (termuxInstalled && !ui.termuxBlocked) {
                        TextButton(onClick = vm::copyInstallCommandAndOpen) {
                            ButtonText(packText("setup.copyAndOpen", "复制命令并打开 Termux"))
                        }
                        TextButton(onClick = vm::openTermux) {
                            ButtonText(packText("setup.openTermux", "打开 Termux"))
                        }
                    }
                }
                Text(
                    packText(
                        "setup.scriptHint",
                        "脚本会开启 allow-external-apps、安装 pig 和 pig-relay。全新 Termux 必须先手动跑一次，之后才能一键安装。",
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                )
                ui.setupHint?.let {
                    SelectionContainer {
                        Text(
                            it,
                            style = MaterialTheme.typography.labelSmall,
                            color = scheme.error,
                        )
                    }
                }
            }
        },
        confirmButton = {
            when {
                !termuxInstalled -> TextButton(onClick = vm::openTermuxInstallPage) {
                    ButtonText(packText("setup.installTermux", "安装 Termux"))
                }
                !permitted -> TextButton(onClick = vm::openAppSettings) {
                    ButtonText(packText("setup.permissions", "权限设置"))
                }
                ui.termuxBlocked -> TextButton(onClick = vm::copyExternalAppsAndOpen) {
                    ButtonText(packText("setup.enableAndOpen", "复制并打开 Termux"))
                }
                else -> TextButton(onClick = { vm.bootstrap() }) {
                    ButtonText(packText("setup.oneClick", "一键安装"))
                }
            }
        },
        dismissButton = {
            Row {
                TextButton(onClick = {
                    vm.dismissSetup()
                    vm.reconnect()
                }) { ButtonText(packText("setup.retry", "重试")) }
                TextButton(onClick = vm::dismissSetup) {
                    ButtonText(packText("setup.later", "稍后"))
                }
            }
        },
    )
}

/** Cumulative counters for the whole session file, straight from pig. */
@Composable
internal fun StatsDialog(
    ui: AppUiState,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val usage = ui.usage
    val cacheRate = usage.cacheRate
    PackPageDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(ui.uiPack.theme.cornerRadius.dp),
        containerColor = scheme.surface,
        title = { Text(packText("stats.title", "使用统计")) },
        text = {
            Column(
                Modifier
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                StatRow(
                    packText("stats.messages", "消息"),
                    packText(
                        "stats.messagesValue",
                        "用户 {user} · 助手 {assistant} · 工具 {tools}/{results} · 合计 {total}",
                    )
                        .replace("{user}", usage.userMessages.toString())
                        .replace("{assistant}", usage.assistantMessages.toString())
                        .replace("{tools}", usage.toolCalls.toString())
                        .replace("{results}", usage.toolResults.toString())
                        .replace("{total}", usage.totalMessages.toString()),
                )
                StatRow(
                    packText("stats.tokens", "Tokens"),
                    packText("stats.tokensValue", "输入 {input} · 输出 {output} · 合计 {total}")
                        .replace("{input}", statCount(usage.input))
                        .replace("{output}", statCount(usage.output))
                        .replace("{total}", statCount(usage.total)),
                )
                StatRow(
                    packText("stats.cache", "缓存"),
                    packText("stats.cacheValue", "读 {read} · 写 {write} · 命中 {rate}%")
                        .replace("{read}", statCount(usage.cacheRead))
                        .replace("{write}", statCount(usage.cacheWrite))
                        .replace("{rate}", cacheRate?.let { "%.0f".format(it) } ?: "—"),
                )
                StatRow(
                    packText("stats.cost", "费用"),
                    statCost(usage.cost),
                )
                StatRow(
                    packText("stats.context", "上下文"),
                    packText("stats.contextValue", "{used} / {window} · {percent}%")
                        .replace("{used}", formatTokens(ui.contextTokens))
                        .replace(
                            "{window}",
                            if (ui.contextWindow > 0) formatTokens(ui.contextWindow) else "—",
                        )
                        .replace(
                            "{percent}",
                            ui.contextPercent?.let { "%.1f".format(it) } ?: "—",
                        ),
                )
                ContextMap(ui)
                ContextCards(usage = ui.usage, contextTokens = ui.contextTokens, contextWindow = ui.contextWindow)
                Text(
                    packText(
                        "stats.hint",
                        "数字来自 pig 的会话统计，覆盖整个会话文件，不受当前已加载历史窗口的限制。",
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                ButtonText(packText("stats.close", "关闭"))
            }
        },
        dismissButton = {
            TextButton(onClick = onRefresh) {
                ButtonText(packText("stats.refresh", "刷新"))
            }
        },
    )
}

/**
 * The context map: one bar showing how much of the window the conversation
 * fills, with the used / free split and the compaction marker.
 */
@Composable
private fun ContextMap(ui: AppUiState) {
    val scheme = MaterialTheme.colorScheme
    val window = ui.contextWindow
    val used = ui.contextTokens.coerceAtLeast(0)
    val fraction = if (window > 0) (used.toFloat() / window).coerceIn(0f, 1f) else 0f
    val animated by animateFloatAsState(
        targetValue = fraction,
        animationSpec = tween(durationMillis = 500, easing = FastOutSlowInEasing),
        label = "contextMap",
    )
    val hot = fraction >= 0.85f
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                packText("stats.contextMap", "上下文地图"),
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            if (ui.contextCompacted) {
                Text(
                    packText("stats.contextCompacted", "已压缩"),
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.tertiary,
                )
            }
        }
        Box(
            Modifier
                .fillMaxWidth()
                .height(11.dp)
                .clip(CircleShape)
                .background(scheme.surfaceVariant),
        ) {
            if (animated > 0f) {
                Box(
                    Modifier
                        .fillMaxWidth(animated)
                        .fillMaxHeight()
                        .clip(CircleShape)
                        .background(
                            Brush.horizontalGradient(
                                listOf(
                                    if (hot) scheme.error else scheme.primary,
                                    if (hot) scheme.error else scheme.tertiary,
                                ),
                            ),
                        ),
                )
            }
        }
        Row(Modifier.fillMaxWidth()) {
            Text(
                packText("stats.contextUsed", "已用 {used}")
                    .replace("{used}", formatTokens(used)),
                style = MaterialTheme.typography.labelSmall,
                color = if (hot) scheme.error else scheme.primary,
                modifier = Modifier.weight(1f),
            )
            Text(
                packText("stats.contextFree", "剩余 {free}")
                    .replace(
                        "{free}",
                        formatTokens((window - used).coerceAtLeast(0)),
                    ),
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun StatRow(label: String, value: String) {
    val scheme = MaterialTheme.colorScheme
    Column {
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = scheme.onSurfaceVariant,
        )
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

private fun statCount(tokens: Long): String = when {
    tokens >= 1_000_000 -> "%.1f".format(tokens / 1_000_000.0).removeSuffix(".0") + "M"
    tokens >= 1000 -> "%.1f".format(tokens / 1000.0).removeSuffix(".0") + "K"
    else -> tokens.toString()
}

private fun statCost(cost: Double): String =
    if (cost <= 0.0) "—" else "\$" + "%.4f".format(cost).trimEnd('0').trimEnd('.')

/** The Chinese labels the app shipped before packs could declare their own sizes. */
private fun builtinSettingsSizeLabel(id: String): String? = when (id) {
    "compact" -> "紧凑"
    "standard" -> "标准"
    "large" -> "大"
    "full" -> "全屏"
    else -> null
}

@Composable
internal fun SettingsDialog(
    vm: AppViewModel,
    ui: AppUiState,
    onOpenPacks: () -> Unit,
    onOpenStats: () -> Unit,
    onOpenExtensions: () -> Unit,
    onOpenWebDav: () -> Unit,
    onOpenArchive: () -> Unit,
    onDismiss: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val context = LocalContext.current
    var batteryOk by remember { mutableStateOf(RelayLauncher.isIgnoringBatteryOptimizations(context)) }
    /** Non-null opens the custom auto-compaction threshold editor. */
    var thresholdEditor by remember { mutableStateOf<Int?>(null) }
    var updateChecking by remember { mutableStateOf(false) }
    var updateStatus by remember { mutableStateOf("") }
    var updateFailed by remember { mutableStateOf(false) }
    var updateInfo by remember { mutableStateOf<UpdateInfo?>(null) }
    val updateScope = rememberCoroutineScope()
    val appVersion = remember(context) {
        runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull().orEmpty()
    }
    // packText is @Composable; onClick/coroutine bodies may not call it, so
    // resolve the update messages once here.
    val msgUpdating = packText("settings.updateChecking", "正在检查…")
    val msgAvailable = packText("settings.updateAvailable", "发现新版本 {tag}（当前 {current}）")
    val msgLatest = packText("settings.updateLatest", "已是最新版本（{version}）")
    val msgFailed = packText("settings.updateFailed", "检查失败：{error}")
    val msgCopied = packText(
        "settings.updateCommandCopied",
        "已复制 Termux 更新命令，粘贴到 Termux 执行",
    )
    var showLogs by remember { mutableStateOf(false) }
    var exportingLog by remember { mutableStateOf(false) }
    var logStatus by remember { mutableStateOf("") }
    var logFailed by remember { mutableStateOf(false) }
    var pendingLog by remember { mutableStateOf<String?>(null) }
    val logScope = rememberCoroutineScope()
    val msgLogExporting = packText("settings.logsExporting", "导出中…")
    val msgLogSaved = packText("settings.logsSaved", "已保存到 {path}")
    val msgLogFailed = packText("settings.logsFailed", "导出失败：{error}")
    val msgLogCancelled = packText("settings.logsCancelled", "已取消导出")
    // Android 10+ writes to Download/Pig without a permission; below that the
    // system file picker is the only way onto "sdcard" without asking for
    // WRITE_EXTERNAL_STORAGE.
    val logSaver = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain"),
    ) { uri ->
        val text = pendingLog
        pendingLog = null
        exportingLog = false
        if (text == null || uri == null) {
            logStatus = msgLogCancelled
            return@rememberLauncherForActivityResult
        }
        val result = runCatching {
            context.contentResolver.openOutputStream(uri)?.use {
                it.write(text.toByteArray(Charsets.UTF_8))
            } ?: error(I18n.t("error.writeLocation", "无法写入所选位置"))
        }
        logFailed = result.isFailure
        logStatus = result.fold(
            onSuccess = {
                msgLogSaved.replace("{path}", uri.lastPathSegment ?: uri.toString())
            },
            onFailure = { error ->
                msgLogFailed.replace("{error}", error.message ?: error.toString())
            },
        )
    }
    // ---- Backup / restore / uninstall -----------------------------------
    var exportDialog by remember { mutableStateOf(false) }
    var uninstallDialog by remember { mutableStateOf(false) }
    // Android < 10 cannot write Download/Pig without a permission: remember the
    // choices while the system save picker is open.
    var pendingExport by remember { mutableStateOf<Pair<Boolean, Boolean>?>(null) }
    var pendingImport by remember { mutableStateOf<Pair<Uri, String>?>(null) }
    val backupSaver = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(BackupExporter.MIME),
    ) { uri ->
        val spec = pendingExport
        pendingExport = null
        if (uri != null && spec != null) vm.exportBackupToUri(uri, spec.first, spec.second)
    }
    val backupPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) pendingImport = uri to displayName(context, uri)
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                batteryOk = RelayLauncher.isIgnoringBatteryOptimizations(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    // Geometry comes from the UI pack: `layout/chat.json` → `settings`. The app
    // only remembers which preset the user picked.
    val settingsLayout = ui.uiPack.layout.settings
    val size = settingsLayout.resolve(ui.settingsSize)
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(8.dp),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth(size.width)
                    .fillMaxHeight(size.height),
                shape = RoundedCornerShape(ui.uiPack.theme.cornerRadius.dp),
                color = scheme.surface,
                tonalElevation = 6.dp,
            ) {
                Column(Modifier.fillMaxSize()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 20.dp, end = 8.dp, top = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            packText("settings.title", "设置"),
                            style = MaterialTheme.typography.titleLarge,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(onClick = onDismiss) {
                            Icon(
                                Icons.Default.Close,
                                contentDescription = packText("a11y.close", "关闭"),
                            )
                        }
                    }
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 20.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                    var settingsTab by rememberSaveable { mutableIntStateOf(0) }
                    ScrollableTabRow(
                        selectedTabIndex = settingsTab,
                        edgePadding = 12.dp,
                        containerColor = scheme.surface,
                        divider = {},
                    ) {
                        Tab(
                            selected = settingsTab == 0,
                            onClick = { settingsTab = 0 },
                            text = { Text(packText("settings.tab.general", "常规"), style = MaterialTheme.typography.labelMedium, maxLines = 1) },
                        )
                        Tab(
                            selected = settingsTab == 1,
                            onClick = { settingsTab = 1 },
                            text = { Text(packText("settings.tab.session", "会话"), style = MaterialTheme.typography.labelMedium, maxLines = 1) },
                        )
                        Tab(
                            selected = settingsTab == 2,
                            onClick = { settingsTab = 2 },
                            text = { Text(packText("settings.tab.data", "数据"), style = MaterialTheme.typography.labelMedium, maxLines = 1) },
                        )
                        Tab(
                            selected = settingsTab == 3,
                            onClick = { settingsTab = 3 },
                            text = { Text(packText("settings.tab.about", "关于"), style = MaterialTheme.typography.labelMedium, maxLines = 1) },
                        )
                    }
                    if (settingsTab == 0) {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                SettingsSection(
                                    settings = ui.uiPack.layout.settings,
                                    title = packText("settings.section.appearance", "外观与语言"),
                                ) {
                                            if (settingsLayout.showSizeSwitcher && settingsLayout.sizes.size > 1) {
                                                Column {
                                                    Text(
                                                        packText("settings.window", "窗口大小"),
                                                        style = MaterialTheme.typography.bodyMedium,
                                                    )
                                                    Text(
                                                        packText(
                                                            "settings.windowHint",
                                                            "由 UI pack 提供的尺寸；选项会记住，内容仍然可以滚动",
                                                        ),
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = scheme.onSurfaceVariant,
                                                    )
                                                    Spacer(Modifier.height(6.dp))
                                                    Row(
                                                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                    ) {
                                                        settingsLayout.sizes.forEach { preset ->
                                                            FilterChip(
                                                                selected = ui.settingsSize == preset.id,
                                                                onClick = { vm.setSettingsSize(preset.id) },
                                                                label = {
                                                                    // Packs usually repeat the built-in Chinese
                                                                    // label; translate those. A label the author
                                                                    // wrote themselves stays as-is.
                                                                    val builtin = builtinSettingsSizeLabel(preset.id)
                                                                    val text = if (
                                                                        preset.label.isBlank() ||
                                                                        preset.label == builtin
                                                                    ) {
                                                                        packText(
                                                                            "settings.size.${preset.id}",
                                                                            builtin ?: preset.id,
                                                                        )
                                                                    } else {
                                                                        preset.label
                                                                    }
                                                                    Text(text)
                                                                },
                                                                shape = packChipShape(),
                                                                colors = packChipColors(),
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                            Column {
                                                Text(
                                                    packText("settings.language", "语言"),
                                                    style = MaterialTheme.typography.bodyMedium,
                                                )
                                                Text(
                                                    packText(
                                                        "settings.languageHint",
                                                        "跟随系统；系统语言不是中文时使用英文",
                                                    ),
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = scheme.onSurfaceVariant,
                                                )
                                                Spacer(Modifier.height(6.dp))
                                                Row(
                                                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                ) {
                                                    listOf(
                                                        I18n.SYSTEM to packText("settings.langSystem", "跟随系统"),
                                                        I18n.ZH to packText("settings.langZh", "简体中文"),
                                                        I18n.EN to packText("settings.langEn", "English"),
                                                    ).forEach { (id, label) ->
                                                        FilterChip(
                                                            selected = ui.lang == id,
                                                            onClick = { vm.setLang(id) },
                                                            label = { Text(label) },
                                                            shape = packChipShape(),
                                                            colors = packChipColors(),
                                                        )
                                                    }
                                                }
                                            }
                                }
                                SettingsSection(
                                    settings = ui.uiPack.layout.settings,
                                    title = packText("settings.section.connection", "连接"),
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Column(Modifier.weight(1f)) {
                                            Text(
                                                if (ui.connected) packText("settings.connected", "已连接") else packText("settings.offline", "离线"),
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = if (ui.connected) scheme.onSurface else scheme.error,
                                            )
                                            Text(
                                                ui.model.ifBlank { packText("header.noModel", "无模型") },
                                                style = MaterialTheme.typography.labelSmall,
                                                color = scheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        TextButton(onClick = vm::reconnect) { ButtonText(packText("settings.reconnect", "重连 relay")) }
                                    }
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Column(Modifier.weight(1f)) {
                                            Text(
                                                packText("settings.restartRelay", "重启 relay"),
                                                style = MaterialTheme.typography.bodyMedium,
                                            )
                                            Text(
                                                packText(
                                                    "settings.restartRelayHint",
                                                    "更新 Termux 组件后使用；会结束当前 pig 进程并重连",
                                                ),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = scheme.onSurfaceVariant,
                                            )
                                        }
                                        TextButton(
                                            enabled = !ui.busy && ui.status != "compacting",
                                            onClick = vm::restartRelay,
                                        ) {
                                            ButtonText(packText("settings.restartRelayAction", "重启"))
                                        }
                                    }
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Column(Modifier.weight(1f)) {
                                            Text(
                                                packText("settings.relayVersion", "relay 版本"),
                                                style = MaterialTheme.typography.bodyMedium,
                                            )
                                            Text(
                                                buildString {
                                                    append(
                                                        ui.relayVersion.ifBlank {
                                                            if (ui.connected) {
                                                                packText("settings.relayOld", "旧版（无版本号）")
                                                            } else {
                                                                "—"
                                                            }
                                                        },
                                                    )
                                                    append(" · App ")
                                                    append(appVersion.ifBlank { "?" })
                                                },
                                                style = MaterialTheme.typography.labelSmall,
                                                color = when {
                                                    ui.relayOutdated -> scheme.error
                                                    ui.relayAhead -> scheme.primary
                                                    else -> scheme.onSurfaceVariant
                                                },
                                            )
                                        }
                                        if (ui.relayOutdated && ui.connected) {
                                            TextButton(
                                                enabled = !ui.installRunning && !ui.busy &&
                                                    ui.status != "compacting",
                                                onClick = {
                                                    onDismiss()
                                                    vm.updateRelay()
                                                },
                                            ) {
                                                ButtonText(packText("settings.relayUpdate", "更新 relay"))
                                            }
                                        }
                                    }
                                    if (ui.relayOutdated) {
                                        Text(
                                            packText(
                                                "settings.relayOutdatedHint",
                                                "relay 与 App 版本不一致：备份、供应商、安装进度等功能可能不可用。" +
                                                    "更新会重跑安装脚本（先编译扩展），完成后自动重启 relay。",
                                            ),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = scheme.error,
                                        )
                                    }
                                    if (ui.relayAhead) {
                                        Text(
                                            packText(
                                                "settings.relayAheadHint",
                                                "relay 比 App 新；建议更新 App（关于 → 检查更新）。不会把 relay 降级。",
                                            ),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = scheme.primary,
                                        )
                                    }
                                    // Always available, even when the UI pack has no nav entry or a
                                    // local pack replaced it: this is the way to configure a fresh
                                    // backend.
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Column(Modifier.weight(1f)) {
                                            Text(
                                                packText("settings.providerManager", "模型供应商"),
                                                style = MaterialTheme.typography.bodyMedium,
                                            )
                                            Text(
                                                packText(
                                                    "settings.providerManagerHint",
                                                    "添加/编辑自定义端点，刷新模型列表并选择要启用的模型",
                                                ),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = scheme.onSurfaceVariant,
                                            )
                                        }
                                        TextButton(
                                            enabled = ui.connected,
                                            onClick = {
                                                onDismiss()
                                                vm.openProviderManager()
                                            },
                                        ) {
                                            ButtonText(packText("settings.providerManagerAction", "管理"))
                                        }
                                    }
                                }
                                if (ui.supportsBackends && ui.backends.isNotEmpty()) {
                                    SettingsSection(
                                        settings = ui.uiPack.layout.settings,
                                        title = packText("backend.title", "Agent 后端"),
                                    ) {
                                        Text(
                                            packText(
                                                "backend.hint",
                                                "在 PiG、AGY 与 DSH 之间切换；AGY 与 DSH 通过标准 ACP v1 协议运行",
                                            ),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = scheme.onSurfaceVariant,
                                        )
                                        ui.backends.forEach { backend ->
                                            val active = backend.id == ui.activeBackend
                                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                ) {
                                                    Column(Modifier.weight(1f)) {
                                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                                            Text(
                                                                backend.name,
                                                                style = MaterialTheme.typography.bodyMedium,
                                                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                                                color = if (active) scheme.primary else scheme.onSurface,
                                                            )
                                                            Spacer(Modifier.width(6.dp))
                                                            Text(
                                                                if (backend.available) {
                                                                    packText("backend.available", "可用")
                                                                } else {
                                                                    packText("backend.unavailable", "未安装")
                                                                },
                                                                style = MaterialTheme.typography.labelSmall,
                                                                color = if (backend.available) scheme.tertiary else scheme.onSurfaceVariant,
                                                            )
                                                        }
                                                        if (backend.description.isNotBlank()) {
                                                            Text(
                                                                backend.description,
                                                                style = MaterialTheme.typography.labelSmall,
                                                                color = scheme.onSurfaceVariant,
                                                            )
                                                        }
                                                    }
                                                    TextButton(
                                                        enabled = backend.available && !active && !ui.busy,
                                                        onClick = {
                                                            vm.selectBackend(backend.id)
                                                            onDismiss()
                                                        },
                                                    ) {
                                                        ButtonText(
                                                            if (active) {
                                                                packText("backend.active", "当前")
                                                            } else {
                                                                packText("backend.use", "切换")
                                                            },
                                                        )
                                                    }
                                                }
                                                if (backend.protocol == "acp/1") {
                                                    SettingToggle(
                                                        title = packText("backend.autoApprove", "{name} 自动授权工具调用")
                                                            .replace("{name}", backend.name),
                                                        subtitle = packText(
                                                            "backend.autoApproveHint",
                                                            "开启后免弹窗自动允许工具调用；关闭时弹出原生审批卡片",
                                                        ),
                                                        checked = backend.autoApprove,
                                                        onCheckedChange = { vm.setBackendAutoApprove(backend.id, it) },
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                    }
                    if (settingsTab == 1) {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                SettingsSection(
                                    settings = ui.uiPack.layout.settings,
                                    title = packText("settings.section.session", "会话行为"),
                                ) {
                                    SettingToggle(
                                        title = packText("settings.autoCompaction", "自动压缩上下文"),
                                        subtitle = packText(
                                            "settings.autoCompactionHint",
                                            "上下文接近窗口上限时自动总结旧消息；关闭后需要手动 /compact",
                                        ),
                                        checked = ui.autoCompaction,
                                        onCheckedChange = vm::setAutoCompaction,
                                    )
                                    SettingToggle(
                                        title = packText("settings.autoRetry", "自动重试"),
                                        subtitle = packText(
                                            "settings.autoRetryHint",
                                            "请求失败时按退避策略重试，仅对当前会话生效",
                                        ),
                                        checked = ui.autoRetry,
                                        onCheckedChange = vm::setAutoRetry,
                                    )
                                    QueueModeRow(
                                        title = packText("settings.steering", "打断消息"),
                                        hint = packText(
                                            "settings.steeringHint",
                                            "运行中发送的消息：逐条等当前步骤结束，或一次性全部塞入",
                                        ),
                                        value = ui.steeringMode,
                                        onPick = { vm.setQueueMode(followUp = false, mode = it) },
                                    )
                                    QueueModeRow(
                                        title = packText("settings.followUp", "追问消息"),
                                        hint = packText(
                                            "settings.followUpHint",
                                            "本轮结束后再处理的排队消息的发送方式",
                                        ),
                                        value = ui.followUpMode,
                                        onPick = { vm.setQueueMode(followUp = true, mode = it) },
                                    )
                                    SettingToggle(
                                        title = packText("settings.notifyDone", "回复完成通知"),
                                        subtitle = packText(
                                            "settings.notifyDoneHint",
                                            "App 在后台时，本轮结束后发一条通知",
                                        ),
                                        checked = ui.notifyDone,
                                        onCheckedChange = { vm.setNotifyPref("notifyDone", it) },
                                    )
                                    SettingToggle(
                                        title = packText("settings.notifyAttention", "需要操作 / 消息提醒"),
                                        subtitle = packText(
                                            "settings.notifyAttentionHint",
                                            "扩展等待确认或选择、扩展发出警告时提醒",
                                        ),
                                        checked = ui.notifyAttention,
                                        onCheckedChange = { vm.setNotifyPref("notifyAttention", it) },
                                    )
                                    SettingToggle(
                                        title = packText("settings.notifyError", "出错提醒"),
                                        subtitle = packText(
                                            "settings.notifyErrorHint",
                                            "请求失败、连接错误时提醒",
                                        ),
                                        checked = ui.notifyError,
                                        onCheckedChange = { vm.setNotifyPref("notifyError", it) },
                                    )
                                    SettingToggle(
                                        title = packText("settings.notifyCompacted", "压缩完成通知"),
                                        subtitle = packText(
                                            "settings.notifyCompactedHint",
                                            "自动压缩结束时静默提醒（默认关闭）",
                                        ),
                                        checked = ui.notifyCompacted,
                                        onCheckedChange = { vm.setNotifyPref("notifyCompacted", it) },
                                    )
                                    Column {
                                        Text(
                                            packText("settings.notifySound", "通知提示音"),
                                            style = MaterialTheme.typography.bodyMedium,
                                        )
                                        Text(
                                            packText(
                                                "settings.notifySoundHint",
                                                "Android 把提示音绑定在渠道上；改这里会换一个同名渠道。更多选项在系统设置里。",
                                            ),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = scheme.onSurfaceVariant,
                                        )
                                        Spacer(Modifier.height(6.dp))
                                        Row(
                                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            listOf(
                                                "system" to packText("settings.soundSystem", "系统默认"),
                                                "silent" to packText("settings.soundSilent", "静音"),
                                                "alarm" to packText("settings.soundAlarm", "闹钟"),
                                                "ringtone" to packText("settings.soundRingtone", "铃声"),
                                            ).forEach { (value, label) ->
                                                FilterChip(
                                                    selected = ui.notifySound == value,
                                                    onClick = { vm.setNotifySound(value) },
                                                    label = { Text(label) },
                                                    shape = packChipShape(),
                                                    colors = packChipColors(),
                                                )
                                            }
                                        }
                                        TextButton(onClick = vm::openNotificationSettings) {
                                            ButtonText(
                                                packText("settings.notifySettings", "打开系统通知设置…"),
                                                style = MaterialTheme.typography.labelSmall,
                                            )
                                        }
                                    }
                                    SettingToggle(
                                        title = packText("settings.showThinking", "显示思考过程"),
                                        subtitle = packText(
                                            "settings.showThinkingHint",
                                            "在回答上方折叠显示模型的可见思考内容（写入 settings.json 的 hideThinkingBlock）",
                                        ),
                                        checked = !ui.hideThinkingBlock,
                                        onCheckedChange = { vm.setHideThinkingBlock(!it) },
                                    )
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Column(Modifier.weight(1f)) {
                                            Text(
                                                packText("settings.restartPig", "重启 pig"),
                                                style = MaterialTheme.typography.bodyMedium,
                                            )
                                            Text(
                                                packText(
                                                    "settings.restartPigHint",
                                                    "安装或更新扩展后，重启才会加载新命令；运行中会等本轮结束",
                                                ),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = scheme.onSurfaceVariant,
                                            )
                                        }
                                        TextButton(onClick = vm::restartAgentNow) {
                                            ButtonText(packText("settings.restartAction", "重启"))
                                        }
                                    }
                                }
                                SettingsSection(
                                    settings = ui.uiPack.layout.settings,
                                    title = packText("settings.section.tuning", "压缩与重试"),
                                ) {
                                    if (!ui.settingsRemote) {
                                        Text(
                                            packText(
                                                "settings.tuningUnsupported",
                                                "这些数值写在 ~/.pig/agent/settings.json，需要新版 relay 才能读写",
                                            ),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = scheme.onSurfaceVariant,
                                        )
                                    }
                                    val ctxWindow = ui.contextWindow
                                    val basisWindow = if (ui.contextWindowActual > 0) {
                                        ui.contextWindowActual
                                    } else {
                                        ctxWindow
                                    }
                                    val reserveTokens = ui.compactionReserveTokens
                                    val thresholdPct = if (basisWindow > 0 && reserveTokens in 1 until basisWindow) {
                                        ((basisWindow - reserveTokens) * 100.0 / basisWindow).roundToInt()
                                    } else {
                                        0
                                    }
                                    val pendingPin = ctxWindow > 0 && basisWindow > 0 && ctxWindow != basisWindow
                                    QueueModeRow(
                                        title = packText("settings.compactionThreshold", "自动压缩阈值"),
                                        hint = if (basisWindow > 0 && reserveTokens in 1 until basisWindow) {
                                            packText(
                                                "settings.compactionThresholdHint",
                                                "上下文用到 {percent}%（{used} / {window}）时自动总结，预留 {reserve}{pending}",
                                            )
                                                .replace("{percent}", thresholdPct.toString())
                                                .replace("{used}", formatTokens(basisWindow - reserveTokens))
                                                .replace("{window}", formatTokens(basisWindow))
                                                .replace("{reserve}", formatTokens(reserveTokens))
                                                .replace(
                                                    "{pending}",
                                                    if (pendingPin) {
                                                        packText(
                                                            "settings.compactionThresholdPending",
                                                            " · PiG 仍是 {actual}，重启后按 {pinned} 生效",
                                                        )
                                                            .replace("{actual}", formatTokens(basisWindow))
                                                            .replace("{pinned}", formatTokens(ctxWindow))
                                                    } else {
                                                        ""
                                                    },
                                                )
                                        } else {
                                            packText(
                                                "settings.compactionThresholdUnknown",
                                                "需要先拿到上下文窗口和当前的预留值",
                                            )
                                        },
                                        value = if (thresholdPct !in listOf(50, 55, 60, 65, 70, 75, 80) && thresholdPct > 0) {
                                            "custom"
                                        } else {
                                            thresholdPct.toString()
                                        },
                                        onPick = if (ui.settingsRemote) {
                                            { picked ->
                                                if (picked == "custom") {
                                                    thresholdEditor = if (thresholdPct in 1..99) thresholdPct else 80
                                                } else {
                                                    vm.setCompactionThreshold(picked.toIntOrNull() ?: 80)
                                                }
                                            }
                                        } else {
                                            {}
                                        },
                                        options = buildList {
                                            listOf(50, 55, 60, 65, 70, 75, 80).forEach { pct ->
                                                add(pct.toString() to "$pct%")
                                            }
                                            add(
                                                "custom" to if (thresholdPct in 1..99 &&
                                                    thresholdPct !in listOf(50, 55, 60, 65, 70, 75, 80)
                                                ) {
                                                    packText(
                                                        "settings.compactionThresholdCustomShort",
                                                        "{percent}%（自定义）",
                                                    ).replace("{percent}", thresholdPct.toString())
                                                } else {
                                                    packText("settings.compactionThresholdCustomChip", "自定义…")
                                                },
                                            )
                                        },
                                    )
                                    SettingNumberRow(
                                        title = packText("settings.reserveTokens", "压缩预留 tokens"),
                                        hint = packText(
                                            "settings.reserveTokensHint",
                                            "上下文用到「窗口 − 预留」时触发自动压缩，默认 16384",
                                        ),
                                        value = ui.compactionReserveTokens,
                                        enabled = ui.settingsRemote,
                                        onSet = { vm.updateRelaySettings("compaction.reserveTokens" to it) },
                                    )
                                    SettingNumberRow(
                                        title = packText("settings.keepRecentTokens", "压缩后保留最近 tokens"),
                                        hint = packText(
                                            "settings.keepRecentTokensHint",
                                            "摘要时原样保留的最近上下文，默认 20000",
                                        ),
                                        value = ui.compactionKeepRecentTokens,
                                        enabled = ui.settingsRemote,
                                        onSet = { vm.updateRelaySettings("compaction.keepRecentTokens" to it) },
                                    )
                                    SettingNumberRow(
                                        title = packText("settings.retryMax", "自动重试次数"),
                                        hint = packText("settings.retryMaxHint", "默认 3 次，退避基数 2s"),
                                        value = ui.retryMaxRetries,
                                        enabled = ui.settingsRemote,
                                        onSet = { vm.updateRelaySettings("retry.maxRetries" to it) },
                                    )
                                    QueueModeRow(
                                        title = packText("settings.cacheWarming", "缓存保温"),
                                        hint = packText(
                                            "settings.cacheWarmingHint",
                                            "默认 idle：空闲时也会定时发送计费请求保持 prompt 缓存。off 关闭 · idle 仅空闲时 · streaming 输出时也保持",
                                        ),
                                        value = ui.cacheWarming,
                                        onPick = if (ui.settingsRemote) {
                                            { vm.updateRelaySettings("cacheWarming" to it) }
                                        } else {
                                            {}
                                        },
                                        options = listOf(
                                            "off" to packText("settings.warmingOff", "关闭"),
                                            "idle" to packText("settings.warmingIdle", "空闲"),
                                            "streaming" to packText("settings.warmingStreaming", "始终"),
                                        ),
                                    )
                                }
                            }
                    }
                    if (settingsTab == 2) {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                SettingsSection(
                                    settings = ui.uiPack.layout.settings,
                                    title = packText("settings.section.display", "显示与后台"),
                                ) {
                                    SettingToggle(
                                        title = packText("settings.keepAlive", "后台保活"),
                                        subtitle = packText("settings.keepAliveHint", "前台服务，锁屏后保持与 Termux 的连接"),
                                        checked = ui.keepAlive,
                                        onCheckedChange = vm::setKeepAlive,
                                    )
                                    SettingToggle(
                                        title = packText("settings.wakeLock", "唤醒锁"),
                                        subtitle = packText("settings.wakeLockHint", "只在执行任务时让 CPU 不休眠（空闲时自动释放）"),
                                        checked = ui.wakeLock,
                                        onCheckedChange = vm::setWakeLock,
                                    )
                                    SettingToggle(
                                        title = packText("settings.avatarShadow", "消息头像阴影"),
                                        subtitle = packText("settings.avatarShadowHint", "关闭可减少每条消息的绘制开销"),
                                        checked = ui.avatarShadow,
                                        onCheckedChange = vm::setAvatarShadow,
                                    )
                                    SettingToggle(
                                        title = packText("settings.bubbleShadow", "气泡阴影"),
                                        subtitle = packText("settings.bubbleShadowHint", "用户消息气泡的投影，默认跟随 UI pack"),
                                        checked = ui.bubbleShadow,
                                        onCheckedChange = vm::setBubbleShadow,
                                    )
                                    SettingToggle(
                                        title = packText("settings.immersive", "沉浸模式"),
                                        subtitle = packText(
                                            "settings.immersiveHint",
                                            "隐藏状态栏和导航栏；从屏幕边缘滑动可临时唤出",
                                        ),
                                        checked = ui.immersive,
                                        onCheckedChange = vm::setImmersive,
                                    )
                                    SettingToggle(
                                        title = packText("settings.showTimestamps", "显示消息时间"),
                                        subtitle = packText(
                                            "settings.showTimestampsHint",
                                            "在每条消息上显示时间；今天的只显示时分，更早的带日期",
                                        ),
                                        checked = ui.showTimestamps,
                                        onCheckedChange = vm::setShowTimestamps,
                                    )
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Column(Modifier.weight(1f)) {
                                            Text(packText("settings.battery", "电池优化"), style = MaterialTheme.typography.bodyMedium)
                                            Text(
                                                if (batteryOk) packText("settings.batteryAllowed", "已允许后台运行") else packText("settings.batteryMissing", "未加入白名单，系统可能随时清理"),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = if (batteryOk) scheme.tertiary else scheme.error,
                                            )
                                        }
                                        TextButton(onClick = vm::openBatterySettings) {
                                            ButtonText(if (batteryOk) packText("settings.batteryView", "查看") else packText("settings.batteryGo", "去设置"))
                                        }
                                    }
                                    Text(
                                        packText("settings.termuxWake", "Termux 端的 termux-wake-lock 由 App 在连接时自动获取。"),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = scheme.onSurfaceVariant,
                                    )
                                }
                                SettingsSection(
                                    settings = ui.uiPack.layout.settings,
                                    title = packText("settings.section.data", "数据与扩展"),
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Column(Modifier.weight(1f)) {
                                            Text(
                                                packText("settings.plugins", "插件"),
                                                style = MaterialTheme.typography.bodyMedium,
                                            )
                                            Text(
                                                packText(
                                                    "settings.pluginsHint",
                                                    "已加载的扩展与技能：健康状态、启用/停用、卸载（改完自动重载）",
                                                ),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = scheme.onSurfaceVariant,
                                            )
                                        }
                                        TextButton(onClick = onOpenExtensions) {
                                            ButtonText(packText("settings.manage", "管理"))
                                        }
                                    }
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Column(Modifier.weight(1f)) {
                                            Text(
                                                packText("settings.usage", "使用统计"),
                                                style = MaterialTheme.typography.bodyMedium,
                                            )
                                            Text(
                                                packText(
                                                    "settings.usageHint",
                                                    "本会话的 token、缓存命中与费用（来自 pig 的会话统计）",
                                                ),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = scheme.onSurfaceVariant,
                                            )
                                        }
                                        TextButton(onClick = onOpenStats) {
                                            ButtonText(packText("settings.view", "查看"))
                                        }
                                    }
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Column(Modifier.weight(1f)) {
                                            Text(
                                                packText("settings.archive", "会话归档"),
                                                style = MaterialTheme.typography.bodyMedium,
                                            )
                                            Text(
                                                packText(
                                                    "settings.archiveHint",
                                                    "归档的会话从列表里移走但不删除，可随时恢复或永久删除",
                                                ),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = scheme.onSurfaceVariant,
                                            )
                                        }
                                        TextButton(onClick = onOpenArchive) {
                                            ButtonText(packText("settings.manage", "管理"))
                                        }
                                    }
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Column(Modifier.weight(1f)) {
                                            Text(packText("settings.clearLocal", "清空本地记录"), style = MaterialTheme.typography.bodyMedium)
                                            Text(
                                                packText("settings.clearLocalHint", "只清空当前 App 显示的 transcript，不影响会话文件"),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = scheme.onSurfaceVariant,
                                            )
                                        }
                                        TextButton(onClick = vm::clearLocal) {
                                            ButtonText(packText("settings.clear", "清空"), color = scheme.error)
                                        }
                                    }
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Column(Modifier.weight(1f)) {
                                            Text(
                                                packText("settings.compact", "压缩上下文"),
                                                style = MaterialTheme.typography.bodyMedium,
                                            )
                                            Text(
                                                packText("settings.compactHint", "发送 /compact，减少上下文占用"),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = scheme.onSurfaceVariant,
                                            )
                                        }
                                        TextButton(onClick = vm::compact) {
                                            ButtonText(packText("settings.compactAction", "压缩"))
                                        }
                                    }

                                    if (ui.uiPack.layout.showSkinSwitcher &&
                                        ui.uiPack.layout.skinSwitcherPlacement in setOf("settings", "both") &&
                                        ui.uiPack.skins.isNotEmpty()
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Icon(
                                                packIcon("skin", "palette"),
                                                contentDescription = null,
                                                modifier = Modifier.size(14.dp),
                                                tint = scheme.onSurfaceVariant,
                                            )
                                            Spacer(Modifier.width(5.dp))
                                            Text(
                                                packText("skin.title", "皮肤"),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = scheme.onSurfaceVariant,
                                            )
                                        }
                                        SkinSwitcher(
                                            skins = ui.uiPack.skins,
                                            selectedId = ui.skinId,
                                            style = ui.uiPack.layout.skinSwitcherStyle,
                                            cornerRadius = ui.uiPack.theme.cornerRadius,
                                            onPick = vm::selectSkin,
                                        )
                                    }

                                    // A pack may hide the settings entry for styling, but it must
                                    // never be able to lock the user out of the manager: there is
                                    // then no in-app way to switch back to another pack.
                                    val packManagerInSettings = ui.uiPack.layout.showPackManager &&
                                        ui.uiPack.layout.packManagerPlacement in setOf("settings", "both")
                                    if (packManagerInSettings) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Icon(
                                                packIcon("folder", "folder"),
                                                contentDescription = null,
                                                modifier = Modifier.size(14.dp),
                                                tint = scheme.onSurfaceVariant,
                                            )
                                            Spacer(Modifier.width(5.dp))
                                            Text(
                                                packText("pack.title", "UI pack"),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = scheme.onSurfaceVariant,
                                            )
                                        }
                                        OutlinedButton(
                                            onClick = onOpenPacks,
                                            modifier = Modifier.fillMaxWidth(),
                                            shape = RoundedCornerShape(
                                                (ui.uiPack.theme.cornerRadius / 2).coerceAtLeast(8).dp,
                                            ),
                                        ) {
                                            Text(
                                                packText("pack.manage", "UI pack 管理"),
                                                modifier = Modifier.weight(1f),
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                if (ui.activePackId.isBlank()) {
                                                    packText("pack.builtin", "内置")
                                                } else {
                                                    ui.uiPack.name
                                                },
                                                style = MaterialTheme.typography.labelSmall,
                                                color = scheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    } else {
                                        OutlinedButton(
                                            onClick = onOpenPacks,
                                            modifier = Modifier.fillMaxWidth(),
                                            shape = RoundedCornerShape(
                                                (ui.uiPack.theme.cornerRadius / 2).coerceAtLeast(8).dp,
                                            ),
                                        ) {
                                            Icon(
                                                packIcon("folder", "folder"),
                                                contentDescription = null,
                                                modifier = Modifier.size(16.dp),
                                            )
                                            Spacer(Modifier.width(8.dp))
                                            Text(
                                                packText("pack.manageFallback", "UI pack 管理"),
                                                modifier = Modifier.weight(1f),
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }

                                    val settingsNav = ui.uiPack.nav.filter { it.placement == "settings" }
                                    if (settingsNav.isNotEmpty()) {
                                        Text(packText("settings.extensions", "扩展"), style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
                                        settingsNav.forEach { item ->
                                            OutlinedButton(
                                                onClick = {
                                                    onDismiss()
                                                    vm.openNavItem(item)
                                                },
                                                modifier = Modifier.fillMaxWidth(),
                                                shape = RoundedCornerShape(
                                                    (ui.uiPack.theme.cornerRadius / 2).coerceAtLeast(8).dp,
                                                ),
                                            ) {
                                                Icon(
                                                    navIcon(item.icon),
                                                    contentDescription = null,
                                                    modifier = Modifier.size(16.dp),
                                                )
                                                Spacer(Modifier.width(8.dp))
                                                // The pack's label is often the Chinese default; look it up
                                                // by id so a built-in entry follows the interface language,
                                                // while a hand-written label stays untouched.
                                                Text(
                                                    packNavLabel(item),
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                        }
                                    }
                                }
                                SettingsSection(
                                    settings = ui.uiPack.layout.settings,
                                    title = packText("settings.section.maintenance", "备份与维护"),
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Column(Modifier.weight(1f)) {
                                            Text(
                                                packText("settings.backupExport", "导出备份"),
                                                style = MaterialTheme.typography.bodyMedium,
                                            )
                                            Text(
                                                packText(
                                                    "settings.backupExportHint",
                                                    "打包 ~/.pig：密钥、模型、设置、扩展、会话与 UI pack；文件含明文密钥，请妥善保管",
                                                ),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = scheme.onSurfaceVariant,
                                            )
                                        }
                                        TextButton(
                                            enabled = ui.backupRemote && !ui.maintenanceBusy,
                                            onClick = { exportDialog = true },
                                        ) {
                                            ButtonText(packText("settings.backupExportAction", "导出"))
                                        }
                                    }
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Column(Modifier.weight(1f)) {
                                            Text(
                                                packText("settings.backupImport", "导入备份"),
                                                style = MaterialTheme.typography.bodyMedium,
                                            )
                                            Text(
                                                packText(
                                                    "settings.backupImportHint",
                                                    "从 .tar.gz 恢复覆盖 ~/.pig；恢复前自动备份现有数据，之后重启 pig",
                                                ),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = scheme.onSurfaceVariant,
                                            )
                                        }
                                        TextButton(
                                            enabled = ui.backupRemote && !ui.maintenanceBusy,
                                            onClick = { runCatching { backupPicker.launch(arrayOf("*/*")) } },
                                        ) {
                                            ButtonText(packText("settings.backupImportAction", "导入"))
                                        }
                                    }
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Column(Modifier.weight(1f)) {
                                            Text(
                                                packText("settings.webdav", "WebDAV 备份"),
                                                style = MaterialTheme.typography.bodyMedium,
                                            )
                                            Text(
                                                packText(
                                                    "settings.webdavHint",
                                                    "把同一份备份上传到 WebDAV；可以每天定时上传并保留最近几份",
                                                ),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = scheme.onSurfaceVariant,
                                            )
                                        }
                                        if (ui.webdavReady) {
                                            TextButton(
                                                enabled = !ui.webdavBusy && !ui.maintenanceBusy,
                                                onClick = { vm.syncNowWebDav() },
                                            ) {
                                                ButtonText(
                                                    if (ui.webdavBusy) {
                                                        packText("webdav.syncBusy", "同步中…")
                                                    } else {
                                                        packText("webdav.sync", "立即同步")
                                                    },
                                                )
                                            }
                                        }
                                        TextButton(onClick = onOpenWebDav) {
                                            ButtonText(packText("settings.webdavAction", "配置"))
                                        }
                                    }
                                    // Result of "sync now" must be readable right here: the
                                    // snackbar sits in the activity window and this dialog covers it.
                                    if (ui.webdavBusy || ui.webdavMessage.isNotBlank()) {
                                        Text(
                                            if (ui.webdavBusy) {
                                                packText("webdav.working", "正在打包并上传…")
                                            } else {
                                                ui.webdavMessage
                                            },
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (ui.webdavMessageError && !ui.webdavBusy) {
                                                scheme.error
                                            } else {
                                                scheme.onSurfaceVariant
                                            },
                                        )
                                    }
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Column(Modifier.weight(1f)) {
                                            Text(
                                                packText("settings.uninstall", "卸载 pig 与 pig-relay"),
                                                style = MaterialTheme.typography.bodyMedium,
                                            )
                                            Text(
                                                packText(
                                                    "settings.uninstallHint",
                                                    "停止进程并删除 Termux 里的二进制；~/.pig 数据默认保留",
                                                ),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = scheme.onSurfaceVariant,
                                            )
                                        }
                                        TextButton(
                                            enabled = !ui.maintenanceBusy,
                                            onClick = { uninstallDialog = true },
                                        ) {
                                            ButtonText(
                                                packText("settings.uninstallAction", "卸载"),
                                                color = scheme.error,
                                            )
                                        }
                                    }
                                    if (!ui.backupRemote && ui.connected) {
                                        Text(
                                            packText(
                                                "settings.backupNeedsRelay",
                                                "备份需要新版 relay：在 Termux 重跑安装命令，再点上面的「重启 relay」。",
                                            ),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = scheme.error,
                                        )
                                    }
                                    if (ui.maintenanceBusy) {
                                        val total = ui.maintenanceTotal
                                        val sent = ui.maintenanceSent
                                        Column {
                                            Text(
                                                buildString {
                                                    append(ui.maintenanceLabel)
                                                    if (sent > 0) {
                                                        append(" · ")
                                                        append(formatBytes(sent))
                                                        if (total > 0) {
                                                            append(" / ")
                                                            append(formatBytes(total))
                                                        }
                                                    }
                                                },
                                                style = MaterialTheme.typography.labelSmall,
                                                color = scheme.onSurfaceVariant,
                                            )
                                            Spacer(Modifier.height(6.dp))
                                            LinearProgressIndicator(
                                                progress = {
                                                    if (total > 0) {
                                                        (sent.toFloat() / total).coerceIn(0f, 1f)
                                                    } else {
                                                        0f
                                                    }
                                                },
                                                modifier = Modifier.fillMaxWidth(),
                                                color = scheme.primary,
                                                trackColor = scheme.surfaceVariant,
                                            )
                                        }
                                    }
                                }
                            }
                    }
                    if (settingsTab == 3) {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                SettingsSection(
                                    settings = ui.uiPack.layout.settings,
                                    title = packText("settings.section.about", "关于"),
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Column(Modifier.weight(1f)) {
                                            val pigCompat = ui.pigCompatVersion.ifBlank { PIG_COMPAT_VERSION }
                                            val pigInstalled = ui.pigVersion.ifBlank {
                                                if (ui.connected) {
                                                    packText("settings.pigVersionUnknown", "未检测到")
                                                } else {
                                                    packText("settings.offline", "离线")
                                                }
                                            }
                                            val pigOutdated = compareVersionNames(ui.pigVersion, pigCompat)
                                                ?.let { it < 0 } == true
                                            Text(
                                                packText("settings.appVersion", "Pig Android {version}")
                                                    .replace("{version}", appVersion.ifBlank { "?" }),
                                                style = MaterialTheme.typography.bodyMedium,
                                            )
                                            Text(
                                                packText("settings.appVersionHint", "App 版本 · relay {relay} · pig 在 Termux 里运行")
                                                    .replace(
                                                        "{relay}",
                                                        ui.relayVersion.ifBlank {
                                                            if (ui.connected) {
                                                                packText("settings.relayOld", "旧版（无版本号）")
                                                            } else {
                                                                packText("settings.offline", "离线")
                                                            }
                                                        },
                                                    ),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = scheme.onSurfaceVariant,
                                            )
                                            Text(
                                                packText("settings.pigVersion", "pig 版本 {version} · 适配版本 {compat}")
                                                    .replace("{version}", pigInstalled)
                                                    .replace(
                                                        "{compat}",
                                                        pigCompat + if (pigOutdated) {
                                                            packText("settings.pigVersionOld", "（建议升级）")
                                                        } else {
                                                            ""
                                                        },
                                                    ) +
                                                    if (ui.pigPiVersion.isNotBlank()) {
                                                        " · " + packText("settings.pigPiVersion", "上游 Pi {version}")
                                                            .replace("{version}", ui.pigPiVersion)
                                                    } else {
                                                        ""
                                                    },
                                                style = MaterialTheme.typography.labelSmall,
                                                color = if (pigOutdated) scheme.error else scheme.onSurfaceVariant,
                                            )
                                        }
                                        TextButton(
                                            enabled = !updateChecking,
                                            onClick = {
                                                updateChecking = true
                                                updateFailed = false
                                                updateStatus = msgUpdating
                                                updateScope.launch {
                                                    UpdateChecker.check(appVersion)
                                                        .onSuccess { info ->
                                                            updateFailed = false
                                                            if (info.newer) {
                                                                updateStatus = msgAvailable
                                                                    .replace("{tag}", info.tag)
                                                                    .replace("{current}", appVersion)
                                                                updateInfo = info
                                                            } else {
                                                                updateStatus = msgLatest
                                                                    .replace("{version}", appVersion)
                                                            }
                                                        }
                                                        .onFailure { error ->
                                                            updateFailed = true
                                                            updateStatus = msgFailed
                                                                .replace("{error}", error.message ?: error.toString())
                                                        }
                                                    updateChecking = false
                                                }
                                            },
                                        ) {
                                            ButtonText(
                                                if (updateChecking) {
                                                    packText("settings.updateCheckingShort", "检查中…")
                                                } else {
                                                    packText("settings.checkUpdate", "检查更新")
                                                },
                                            )
                                        }
                                    }
                                    if (updateStatus.isNotBlank()) {
                                        Text(
                                            updateStatus,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (updateFailed) scheme.error else scheme.primary,
                                        )
                                    }
                                    Row(
                                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                                    ) {
                                        TextButton(
                                            onClick = {
                                                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE)
                                                    as ClipboardManager
                                                clipboard.setPrimaryClip(
                                                    ClipData.newPlainText("Pig update", UpdateChecker.INSTALL_COMMAND),
                                                )
                                                updateStatus = msgCopied
                                            },
                                        ) {
                                            ButtonText(
                                                packText("settings.copyInstall", "复制 Termux 更新命令"),
                                                style = MaterialTheme.typography.labelSmall,
                                            )
                                        }
                                        TextButton(
                                            onClick = {
                                                runCatching {
                                                    context.startActivity(
                                                        Intent(Intent.ACTION_VIEW, Uri.parse(UpdateChecker.RELEASES_URL))
                                                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                                    )
                                                }
                                            },
                                        ) {
                                            ButtonText(
                                                packText("settings.github", "GitHub 发布页"),
                                                style = MaterialTheme.typography.labelSmall,
                                            )
                                        }
                                    }
 
                                Text(
                                    packText(
                                        "settings.updateTermuxHint",
                                        "App 检查的是 GitHub 最新 Release；pig / pig-relay 用上面的安装命令在 Termux 里更新，更新后到设置顶部点「重启 relay」。",
                                    ),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = scheme.onSurfaceVariant,
                                )
                                Text(
                                    packText("settings.packInfo", "UI pack: {name} v{version} · {files} files")
                                        .replace("{name}", ui.uiPack.name)
                                        .replace("{version}", ui.uiPack.version.toString())
                                        .replace("{files}", ui.uiPackFiles.toString()),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = scheme.onSurfaceVariant,
                                )
                                Text(
                                    packText("settings.packHash", "{hash} · cwd {cwd}")
                                        .replace(
                                            "{hash}",
                                            ui.uiPackHash.take(8).ifBlank { packText("settings.noPack", "no pack") },
                                        )
                                        .replace("{cwd}", vm.cwd),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = scheme.onSurfaceVariant.copy(alpha = 0.8f),
                                )
                                if (ui.sessionId.isNotBlank()) {
                                    Text(
                                        packText("settings.sessionInfo", "会话 {id} · {file}")
                                            .replace("{id}", ui.sessionId.take(8))
                                            .replace("{file}", ui.sessionFile.substringAfterLast('/')),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = scheme.onSurfaceVariant.copy(alpha = 0.8f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                ui.uiPackError?.let {
                                    Text(it, style = MaterialTheme.typography.labelSmall, color = scheme.error)
                                }
                                }
                            }
                    }
                    }
                    HorizontalDivider(color = scheme.outline.copy(alpha = 0.2f))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                packText("settings.logs", "诊断日志"),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Text(
                                packText(
                                    "settings.logsHint",
                                    "连接、帧、安装结果和错误；导出到 Download/Pig（token 与密钥已打码）",
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                color = scheme.onSurfaceVariant,
                            )
                        }
                        TextButton(onClick = { showLogs = true }) {
                            ButtonText(packText("settings.logsView", "查看"))
                        }
                        TextButton(
                            enabled = !exportingLog,
                            onClick = {
                                if (exportingLog) return@TextButton
                                exportingLog = true
                                logFailed = false
                                logStatus = msgLogExporting
                                val app = context.applicationContext
                                val name = AppLog.suggestedName()
                                logScope.launch {
                                    val text = withContext(Dispatchers.IO) { AppLog.exportText(app) }
                                    val saved = withContext(Dispatchers.IO) {
                                        LogExporter.direct(app, text, name)
                                    }
                                    if (saved != null) {
                                        exportingLog = false
                                        logStatus = msgLogSaved.replace("{path}", saved.location)
                                    } else {
                                        pendingLog = text
                                        runCatching { logSaver.launch(name) }.onFailure { error ->
                                            exportingLog = false
                                            logFailed = true
                                            logStatus = msgLogFailed.replace(
                                                "{error}",
                                                error.message ?: error.toString(),
                                            )
                                        }
                                    }
                                }
                            },
                        ) {
                            ButtonText(
                                if (exportingLog) {
                                    msgLogExporting
                                } else {
                                    packText("settings.logsExport", "导出")
                                },
                            )
                        }
                    }
                    if (logStatus.isNotBlank()) {
                        Text(
                            logStatus,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (logFailed) scheme.error else scheme.primary,
                        )
                    }
                    HorizontalDivider(color = scheme.outline.copy(alpha = 0.2f))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        TextButton(onClick = onDismiss) {
                            ButtonText(packText("settings.done", "完成"))
                        }
                    }
                }
            }
        }
    }
    thresholdEditor?.let { current ->
        CompactionThresholdDialog(
            initial = current,
            onSave = { percent ->
                vm.setCompactionThreshold(percent)
                thresholdEditor = null
            },
            onDismiss = { thresholdEditor = null },
        )
    }
    if (showLogs) LogDialog(onDismiss = { showLogs = false })
    updateInfo?.let { info ->
        UpdateDialog(
            info = info,
            currentVersion = appVersion,
            onOpen = {
                runCatching {
                    context.startActivity(
                        Intent(Intent.ACTION_VIEW, Uri.parse(info.url))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                }
            },
            onDismiss = { updateInfo = null },
        )
    }
    if (exportDialog) {
        BackupExportDialog(
            onStart = { sessions, uiPack ->
                exportDialog = false
                if (!vm.exportBackupToDownload(sessions, uiPack)) {
                    // Android < 10: ask for a target through the system picker.
                    pendingExport = sessions to uiPack
                    runCatching { backupSaver.launch(BackupExporter.suggestedName()) }
                        .onFailure { pendingExport = null }
                }
            },
            onDismiss = { exportDialog = false },
        )
    }
    pendingImport?.let { (uri, name) ->
        BackupImportDialog(
            fileName = name,
            onConfirm = {
                pendingImport = null
                vm.importBackup(uri, name)
            },
            onDismiss = { pendingImport = null },
        )
    }
    if (uninstallDialog) {
        UninstallDialog(
            onConfirm = { purge ->
                uninstallDialog = false
                vm.uninstallPig(purge)
            },
            onDismiss = { uninstallDialog = false },
        )
    }
}

@Composable
private fun BackupExportDialog(
    onStart: (sessions: Boolean, uiPack: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    var sessions by remember { mutableStateOf(true) }
    var uiPack by remember { mutableStateOf(true) }
    PackAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(packText("backup.exportTitle", "导出备份")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    packText(
                        "backup.exportBody",
                        "备份包含 ~/.pig 下的配置、扩展、密钥、模型列表、UI pack 与会话。",
                    ),
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    packText(
                        "backup.exportSecrets",
                        "⚠ 备份里有明文 API key 与令牌。只保存到你信任的位置，不要随手分享。",
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.error,
                )
                SettingToggle(
                    title = packText("backup.includeSessions", "包含会话记录"),
                    subtitle = packText(
                        "backup.includeSessionsHint",
                        "占备份的大部分体积；关掉只备份配置与密钥",
                    ),
                    checked = sessions,
                    onCheckedChange = { sessions = it },
                )
                SettingToggle(
                    title = packText("backup.includeUi", "包含 UI pack"),
                    subtitle = packText("backup.includeUiHint", "主题、布局、皮肤与图标"),
                    checked = uiPack,
                    onCheckedChange = { uiPack = it },
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onStart(sessions, uiPack) }) {
                ButtonText(packText("backup.exportAction", "导出"))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                ButtonText(packText("dialog.cancel", "取消"))
            }
        },
    )
}

@Composable
private fun BackupImportDialog(
    fileName: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    PackAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(packText("backup.importTitle", "导入备份")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    fileName,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    packText(
                        "backup.importBody",
                        "备份中的文件会覆盖 ~/.pig 下的同名文件；备份里没有的现有会话会保留。",
                    ),
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    packText(
                        "backup.importAuto",
                        "恢复前 relay 会先把当前 ~/.pig 打包到 ~/.pig/backups/；恢复后 pig 用新配置重新启动。",
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                ButtonText(packText("backup.importAction", "恢复"), color = scheme.error)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                ButtonText(packText("dialog.cancel", "取消"))
            }
        },
    )
}

@Composable
private fun UninstallDialog(
    onConfirm: (purgeData: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    var purge by remember { mutableStateOf(false) }
    PackAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(packText("backup.uninstallTitle", "卸载 pig 与 pig-relay")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    packText(
                        "backup.uninstallBody",
                        "会停止正在运行的 pig 和 relay，并删除 Termux 里的 pig、pig-relay 二进制。",
                    ),
                    style = MaterialTheme.typography.bodySmall,
                )
                SettingToggle(
                    title = packText("backup.uninstallPurge", "同时删除 ~/.pig 数据"),
                    subtitle = packText(
                        "backup.uninstallPurgeHint",
                        "配置、密钥、模型、会话和 UI pack 全部删除；删除前会自动备份到 " +
                            "~/pig-before-uninstall-*.tar.gz（不含 cache/docs），备份失败则不删",
                    ),
                    checked = purge,
                    onCheckedChange = { purge = it },
                )
                Text(
                    packText(
                        "backup.uninstallKeep",
                        "不勾选时数据保留；勾选时先自动备份，备份成功才会删除。",
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (purge) scheme.error else scheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(purge) }) {
                ButtonText(packText("backup.uninstallAction", "卸载"), color = scheme.error)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                ButtonText(packText("dialog.cancel", "取消"))
            }
        },
    )
}

/** Display name of a picked document, for the import confirmation. */
private fun displayName(context: Context, uri: Uri): String {
    val queried = runCatching {
        context.contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null,
        )?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
    }.getOrNull()
    return queried ?: uri.lastPathSegment ?: "pig-backup.tar.gz"
}

private fun formatBytes(bytes: Long): String = when {
    bytes >= 1L shl 30 -> "%.1f".format(bytes / (1L shl 30).toFloat()).removeSuffix(".0") + " GB"
    bytes >= 1L shl 20 -> "%.1f".format(bytes / (1L shl 20).toFloat()).removeSuffix(".0") + " MB"
    bytes >= 1024 -> "${bytes / 1024} KB"
    else -> "$bytes B"
}

/**
 * Live tail of the relay/pig log. It refreshes every second so a failure that
 * happens *now* shows up without reconnecting - the app cannot read logcat, and
 * these lines only exist on the relay's side.
 */
@Composable
private fun LogDialog(onDismiss: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val context = LocalContext.current
    val emptyText = packText("settings.logsEmpty", "还没有日志")
    var text by remember { mutableStateOf(AppLog.tail(400)) }
    LaunchedEffect(Unit) {
        while (true) {
            text = AppLog.tail(400)
            delay(1000)
        }
    }
    PackPageDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(22.dp),
        containerColor = scheme.surface,
        title = { Text(packText("settings.logsTitle", "诊断日志 · 最近 400 行")) },
        text = {
            Box(
                Modifier
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                SelectionContainer {
                    Text(
                        text.ifBlank { emptyText },
                        fontFamily = packCodeFont(),
                        fontSize = 10.sp,
                        color = scheme.onSurface,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                ButtonText(packText("settings.close", "关闭"))
            }
        },
        dismissButton = {
            TextButton(
                onClick = {
                    val clipboard = context
                        .getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("Pig log", truncateForClipboard(AppLog.snapshot())))
                },
            ) {
                ButtonText(packText("settings.logsCopy", "复制全部"))
            }
        },
    )
}

@Composable
private fun UpdateDialog(
    info: UpdateInfo,
    currentVersion: String,
    onOpen: () -> Unit,
    onDismiss: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    PackPageDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(22.dp),
        containerColor = scheme.surface,
        title = { Text(packText("settings.updateDialogTitle", "发现新版本 {tag}").replace("{tag}", info.tag)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    packText("settings.updateDialogCurrent", "当前版本 {current} → {latest}")
                        .replace("{current}", currentVersion.ifBlank { "?" })
                        .replace("{latest}", info.version),
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                )
                if (info.notes.isNotBlank()) {
                    SelectionContainer {
                        Text(
                            info.notes,
                            style = MaterialTheme.typography.labelSmall,
                            color = scheme.onSurfaceVariant,
                            modifier = Modifier
                                .heightIn(max = 280.dp)
                                .verticalScroll(rememberScrollState()),
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onOpen(); onDismiss() }) {
                ButtonText(packText("settings.updateOpen", "打开下载页"))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { ButtonText(packText("settings.updateLater", "稍后")) }
        },
    )
}

@Composable
private fun CompactionThresholdDialog(
    initial: Int,
    onSave: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    var text by remember { mutableStateOf(initial.toString()) }
    val percent = text.filter { it.isDigit() }.take(2).toIntOrNull()
    PackAlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(22.dp),
        containerColor = scheme.surface,
        title = { Text(packText("settings.compactionThresholdCustom", "自定义压缩阈值")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    packText(
                        "settings.compactionThresholdCustomHint",
                        "上下文用到这个比例时自动总结旧消息。预留 tokens 由「窗口 × (1 − 比例)」换算，范围 1–99%。",
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = text,
                    onValueChange = { input ->
                        text = input.filter { it.isDigit() }.take(2)
                    },
                    singleLine = true,
                    label = { Text("%") },
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = scheme.primary.copy(alpha = 0.7f),
                        unfocusedBorderColor = scheme.outline.copy(alpha = 0.5f),
                    ),
                )
                Text(
                    if (percent in 1..99) {
                        packText("settings.compactionThresholdCustomValue", "= {value}%")
                            .replace("{value}", percent.toString())
                    } else {
                        packText("settings.compactionThresholdCustomInvalid", "请输入 1–99 之间的整数")
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (percent in 1..99) scheme.primary else scheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = percent in 1..99,
                onClick = { percent?.let(onSave) },
            ) {
                ButtonText(packText("dialog.save", "保存"))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { ButtonText(packText("dialog.cancel", "取消")) }
        },
    )
}

@Composable
private fun QueueModeRow(
    title: String,
    hint: String,
    value: String,
    onPick: (String) -> Unit,
    options: List<Pair<String, String>>? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val chips = options ?: listOf(
        "one-at-a-time" to packText("settings.queueOne", "逐条"),
        "all" to packText("settings.queueAll", "全部"),
    )
    Column {
        Text(title, style = MaterialTheme.typography.bodyMedium)
        Text(
            hint,
            style = MaterialTheme.typography.labelSmall,
            color = scheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(6.dp))
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            chips.forEach { (mode, label) ->
                FilterChip(
                    selected = value == mode,
                    onClick = { onPick(mode) },
                    label = { Text(label) },
                    shape = packChipShape(),
                    colors = packChipColors(),
                )
            }
        }
    }
}

@Composable
private fun SettingNumberRow(
    title: String,
    hint: String,
    value: Int,
    enabled: Boolean,
    onSet: (Int) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    var editing by remember { mutableStateOf(false) }
    var text by remember(value) { mutableStateOf(if (value > 0) value.toString() else "") }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(
                hint,
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant,
            )
        }
        TextButton(onClick = { if (enabled) editing = true }, enabled = enabled) {
            Text(
                if (value > 0) formatTokens(value) else "—",
                color = if (enabled) scheme.primary else scheme.onSurfaceVariant,
            )
        }
    }
    if (editing) {
        PackAlertDialog(
            onDismissRequest = { editing = false },
            title = { Text(title) },
            text = {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    text.toIntOrNull()?.takeIf { it > 0 }?.let(onSet)
                    editing = false
                }) { Text(packText("dialog.save", "保存")) }
            },
            dismissButton = {
                TextButton(onClick = { editing = false }) {
                    Text(packText("dialog.cancel", "取消"))
                }
            },
        )
    }
}

/**
 * One titled group of settings rows. The old layout was a single list with a
 * hairline every few rows; the card gives each group a visible edge so the eye
 * can skip between them instead of counting dividers.
 */
@Composable
private fun SettingsSection(
    title: String,
    settings: UiSettingsLayout,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val surfaces = LocalPigSurfaces.current
    val radius = (if (settings.cardRadius > 0) settings.cardRadius else 14).coerceAtLeast(8)
    val shape = RoundedCornerShape(radius.dp)
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = settings.cardInset.dp),
        shape = shape,
        color = surfaces.cardFill,
        border = BorderStroke(0.75.dp, surfaces.hairline),
        tonalElevation = 0.dp,
    ) {
        Column(
            Modifier.padding(
                start = settings.cardPaddingH.dp,
                end = settings.cardPaddingH.dp,
                top = settings.cardPaddingV.dp,
                bottom = settings.cardPaddingV.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = packColor(settings.sectionColor),
            )
            content()
        }
    }
}

@Composable
private fun SettingToggle(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(
                subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
