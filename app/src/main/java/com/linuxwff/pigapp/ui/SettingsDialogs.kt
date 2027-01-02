package com.linuxwff.pigapp.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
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
import androidx.compose.runtime.CompositionLocalProvider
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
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
                val statsHint = if (ui.activeBackend == "pig") {
                    packText(
                        "stats.hint",
                        "数字来自 pig 的会话统计，覆盖整个会话文件，不受当前已加载历史窗口的限制。",
                    )
                } else {
                    val bLabel = ui.backends.firstOrNull { it.id == ui.activeBackend }?.name
                        ?: ui.activeBackend.uppercase()
                    "数字来自 $bLabel（ACP）会话实时上报与本地镜像统计。"
                }
                Text(
                    statsHint,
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
internal fun builtinSettingsSizeLabel(id: String): String? = when (id) {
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
    val runUpdateCheck: () -> Unit = {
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
                        updateStatus = msgLatest.replace("{version}", appVersion)
                    }
                }
                .onFailure { error ->
                    updateFailed = true
                    updateStatus = msgFailed.replace("{error}", error.message ?: error.toString())
                }
            updateChecking = false
        }
    }
    val runExportLogs: () -> Unit = {
        if (!exportingLog) {
            exportingLog = true
            logFailed = false
            logStatus = msgLogExporting
            val app = context.applicationContext
            val name = AppLog.suggestedName()
            logScope.launch {
                val exported = withContext(Dispatchers.IO) { AppLog.exportText(app) }
                val saved = withContext(Dispatchers.IO) { LogExporter.direct(app, exported, name) }
                if (saved != null) {
                    exportingLog = false
                    logStatus = msgLogSaved.replace("{path}", saved.location)
                } else {
                    pendingLog = exported
                    runCatching { logSaver.launch(name) }.onFailure { error ->
                        exportingLog = false
                        logFailed = true
                        logStatus = msgLogFailed.replace("{error}", error.message ?: error.toString())
                    }
                }
            }
        }
    }

    val sheetCorner = ui.uiPack.theme.cornerRadius.coerceAtLeast(22)
    val surfaces = LocalPigSurfaces.current
    var settingsTab by rememberSaveable { mutableIntStateOf(0) }
    val activeBackendLabel = when (ui.activeBackend) {
        "agy" -> "AGY"
        "dsh" -> "DSH"
        else -> "PiG"
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(6.dp),
            contentAlignment = Alignment.Center,
        ) {
            GlassSurface(
                tier = GlassTier.Sheet,
                shape = RoundedCornerShape(sheetCorner.dp),
                elevation = 12.dp,
                contentColor = scheme.onSurface,
                modifier = Modifier
                    .fillMaxWidth(size.width.coerceAtLeast(0.95f))
                    .fillMaxHeight(size.height.coerceAtLeast(0.90f)),
            ) {
                Column(Modifier.fillMaxSize()) {
                    // Compact Mist Glass header
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 18.dp, end = 12.dp, top = 14.dp, bottom = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                packText("settings.title", "设置"),
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold,
                                color = scheme.onSurface,
                            )
                            Spacer(Modifier.height(2.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                BreathingStatusDot(
                                    connected = ui.connected,
                                    busy = ui.busy,
                                    size = 6.dp,
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    "$activeBackendLabel · " + if (ui.connected) {
                                        packText("settings.connected", "已连接")
                                    } else {
                                        packText("settings.offline", "离线")
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = scheme.onSurfaceVariant,
                                )
                            }
                        }
                        GlassSurface(
                            tier = GlassTier.Pill,
                            shape = CircleShape,
                            elevation = 0.dp,
                            onClick = onDismiss,
                            modifier = Modifier.size(36.dp),
                        ) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Icon(
                                    Icons.Default.Close,
                                    contentDescription = packText("a11y.close", "关闭"),
                                    modifier = Modifier.size(18.dp),
                                    tint = scheme.onSurface,
                                )
                            }
                        }
                    }

                    // Top-level Mist Glass segmented navigation bar
                    Box(Modifier.padding(horizontal = 16.dp, vertical = 2.dp)) {
                        SettingsSegmentedTabs(
                            selectedIndex = settingsTab,
                            labels = listOf(
                                packText("settings.tab.agent", "Agent"),
                                packText("settings.tab.appearance", "外观"),
                                packText("settings.tab.common", "通用"),
                                packText("settings.tab.about", "关于"),
                            ),
                            icons = listOf(
                                Icons.Default.AutoAwesome,
                                Icons.Default.Palette,
                                Icons.Default.Settings,
                                Icons.Default.Info,
                            ),
                            onSelect = { settingsTab = it },
                        )
                    }

                    Spacer(Modifier.height(10.dp))
                    HorizontalDivider(thickness = 0.5.dp, color = surfaces.hairline)

                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                    ) {
                        AnimatedContent(
                            targetState = settingsTab,
                            transitionSpec = {
                                fadeIn(tween(180)) togetherWith fadeOut(tween(120))
                            },
                            label = "settingsTabContent",
                        ) { tab ->
                            when (tab) {
                                0 -> AgentSettingsTab(
                                    vm = vm,
                                    ui = ui,
                                    onDismiss = onDismiss,
                                    onOpenStats = onOpenStats,
                                    onOpenExtensions = onOpenExtensions,
                                    onOpenWebDav = onOpenWebDav,
                                    onRequestExportBackup = { exportDialog = true },
                                    onRequestImportBackup = {
                                        runCatching { backupPicker.launch(arrayOf("*/*")) }
                                    },
                                    onRequestUninstall = { uninstallDialog = true },
                                    onEditCompactionThreshold = { thresholdEditor = it },
                                )
                                1 -> AppearanceSettingsTab(
                                    vm = vm,
                                    ui = ui,
                                    onOpenPacks = onOpenPacks,
                                )
                                2 -> GeneralSettingsTab(
                                    vm = vm,
                                    ui = ui,
                                    appVersion = appVersion,
                                    batteryOk = batteryOk,
                                    onOpenArchive = onOpenArchive,
                                    onDismiss = onDismiss,
                                )
                                else -> AboutSettingsTab(
                                    vm = vm,
                                    ui = ui,
                                    appVersion = appVersion,
                                    updateChecking = updateChecking,
                                    updateStatus = updateStatus,
                                    updateFailed = updateFailed,
                                    onCheckUpdate = runUpdateCheck,
                                    onCopyInstallCommand = { updateStatus = msgCopied },
                                    exportingLog = exportingLog,
                                    logStatus = logStatus,
                                    logFailed = logFailed,
                                    onShowLogs = { showLogs = true },
                                    onExportLogs = runExportLogs,
                                )
                            }
                        }
                        Spacer(Modifier.height(12.dp))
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

internal fun formatBytes(bytes: Long): String = when {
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
internal fun SettingsSegmentedTabs(
    selectedIndex: Int,
    labels: List<String>,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    icons: List<ImageVector> = emptyList(),
) {
    val scheme = MaterialTheme.colorScheme
    val surfaces = LocalPigSurfaces.current
    GlassSurface(
        tier = GlassTier.Pill,
        shape = CircleShape,
        elevation = 0.dp,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            labels.forEachIndexed { idx, label ->
                val selected = idx == selectedIndex
                val fg = if (selected) scheme.onPrimary else scheme.onSurface
                Box(
                    Modifier
                        .weight(1f)
                        .clip(CircleShape)
                        .background(if (selected) scheme.primary else Color.Transparent)
                        .then(
                            if (selected) {
                                Modifier.border(
                                    0.75.dp,
                                    surfaces.rimHighlight.copy(alpha = 0.25f),
                                    CircleShape,
                                )
                            } else {
                                Modifier
                            },
                        )
                        .pigPressable(onClick = { onSelect(idx) })
                        .padding(horizontal = 6.dp, vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        icons.getOrNull(idx)?.let { icon ->
                            Icon(
                                icon,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp),
                                tint = fg.copy(alpha = if (selected) 1f else 0.78f),
                            )
                            Spacer(Modifier.width(4.dp))
                        }
                        Text(
                            label,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            color = fg,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun SettingsNavRow(
    icon: ImageVector,
    iconTint: Color,
    title: String,
    subtitle: String,
    badge: String = "",
    badgeColor: Color = iconTint,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .pigPressable(enabled = enabled, onClick = onClick)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SettingsIconBadge(icon, iconTint, size = 32.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = if (enabled) scheme.onSurface else scheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle.isNotBlank()) {
                Spacer(Modifier.height(1.dp))
                Text(
                    subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (badge.isNotBlank()) {
            Spacer(Modifier.width(8.dp))
            SettingsStatusPill(label = badge, color = badgeColor)
        }
        Spacer(Modifier.width(4.dp))
        Icon(
            Icons.Default.ChevronRight,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
            tint = scheme.onSurfaceVariant.copy(alpha = if (enabled) 0.75f else 0.35f),
        )
    }
}

@Composable
internal fun SettingsSubSheetDialog(
    title: String,
    subtitle: String = "",
    onDismiss: () -> Unit,
    headerAction: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val surfaces = LocalPigSurfaces.current
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(6.dp),
            contentAlignment = Alignment.Center,
        ) {
            GlassSurface(
                tier = GlassTier.Sheet,
                shape = RoundedCornerShape(22.dp),
                elevation = 14.dp,
                contentColor = scheme.onSurface,
                modifier = Modifier
                    .fillMaxWidth(0.95f)
                    .fillMaxHeight(0.88f),
            ) {
                Column(Modifier.fillMaxSize()) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(start = 10.dp, end = 12.dp, top = 12.dp, bottom = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        GlassSurface(
                            tier = GlassTier.Pill,
                            shape = CircleShape,
                            elevation = 0.dp,
                            onClick = onDismiss,
                            modifier = Modifier.size(34.dp),
                        ) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Icon(
                                    Icons.Default.ArrowBack,
                                    contentDescription = "返回",
                                    modifier = Modifier.size(17.dp),
                                    tint = scheme.onSurface,
                                )
                            }
                        }
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                title,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = scheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (subtitle.isNotBlank()) {
                                Text(
                                    subtitle,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = scheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        headerAction?.invoke()
                    }
                    HorizontalDivider(thickness = 0.5.dp, color = surfaces.hairline)
                    Column(
                        Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        content = content,
                    )
                }
            }
        }
    }
}

@Composable
internal fun SettingsHeroCard(
    accentColor: Color,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val surfaces = LocalPigSurfaces.current
    val scheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(18.dp)
    GlassSurface(
        tier = GlassTier.Card,
        shape = shape,
        elevation = 0.dp,
        borderColor = accentColor.copy(alpha = if (surfaces.isDark) 0.30f else 0.22f),
        contentColor = scheme.onSurface,
        modifier = modifier.fillMaxWidth(),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .background(
                    Brush.linearGradient(
                        listOf(
                            accentColor.copy(alpha = if (surfaces.isDark) 0.14f else 0.08f),
                            Color.Transparent,
                        ),
                    ),
                ),
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                content = content,
            )
        }
    }
}

@Composable
internal fun SettingsGroupCard(
    title: String,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Column(modifier = modifier.fillMaxWidth()) {
        Text(
            title,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = scheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 6.dp, bottom = 7.dp),
        )
        GlassSurface(
            tier = GlassTier.Card,
            shape = RoundedCornerShape(16.dp),
            elevation = 0.dp,
            contentColor = scheme.onSurface,
            modifier = Modifier.fillMaxWidth(),
        ) {
            CompositionLocalProvider(LocalContentColor provides scheme.onSurface) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    content = content,
                )
            }
        }
    }
}

@Composable
internal fun SettingsInlineDivider() {
    HorizontalDivider(
        thickness = 0.5.dp,
        color = LocalPigSurfaces.current.hairline,
    )
}

@Composable
internal fun SettingsIconBadge(
    icon: ImageVector,
    tint: Color,
    size: androidx.compose.ui.unit.Dp = 30.dp,
) {
    Box(
        Modifier
            .size(size)
            .clip(RoundedCornerShape(9.dp))
            .background(tint.copy(alpha = 0.15f)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            icon,
            contentDescription = null,
            modifier = Modifier.size((size.value * 0.53f).dp),
            tint = tint,
        )
    }
}

@Composable
internal fun SettingsStatusPill(
    label: String,
    color: Color,
    dot: Boolean = false,
) {
    Row(
        Modifier
            .clip(CircleShape)
            .background(color.copy(alpha = 0.14f))
            .padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (dot) {
            Box(
                Modifier
                    .size(5.dp)
                    .clip(CircleShape)
                    .background(color),
            )
            Spacer(Modifier.width(4.dp))
        }
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Medium,
            color = color,
            maxLines = 1,
        )
    }
}

@Composable
internal fun SettingsPillButton(
    label: String,
    enabled: Boolean = true,
    filled: Boolean = false,
    destructive: Boolean = false,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val surfaces = LocalPigSurfaces.current
    val fill = when {
        !enabled -> surfaces.pillFill.copy(alpha = 0.45f)
        destructive -> scheme.error.copy(alpha = 0.14f)
        filled -> scheme.primary
        else -> surfaces.pillFill
    }
    val textColor = when {
        !enabled -> scheme.onSurfaceVariant.copy(alpha = 0.55f)
        destructive -> scheme.error
        filled -> scheme.onPrimary
        else -> scheme.onSurface
    }
    Box(
        Modifier
            .clip(CircleShape)
            .background(fill)
            .border(
                0.75.dp,
                if (destructive && enabled) scheme.error.copy(alpha = 0.32f) else surfaces.hairline,
                CircleShape,
            )
            .pigPressable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Medium,
            color = textColor,
            maxLines = 1,
        )
    }
}

@Composable
internal fun SettingsActionRow(
    icon: ImageVector,
    iconTint: Color,
    title: String,
    subtitle: String,
    actionLabel: String,
    enabled: Boolean = true,
    destructive: Boolean = false,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SettingsIconBadge(icon, iconTint)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyMedium,
                color = scheme.onSurface,
            )
            if (subtitle.isNotBlank()) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        SettingsPillButton(
            label = actionLabel,
            enabled = enabled,
            destructive = destructive,
            onClick = onClick,
        )
    }
}

@Composable
internal fun SettingsToggleRow(
    icon: ImageVector,
    iconTint: Color,
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SettingsIconBadge(icon, iconTint)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyMedium,
                color = scheme.onSurface,
            )
            if (subtitle.isNotBlank()) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
        )
    }
}

@Composable
internal fun SettingsChipRow(
    icon: ImageVector,
    iconTint: Color,
    title: String,
    subtitle: String,
    value: String,
    options: List<Pair<String, String>>,
    enabled: Boolean = true,
    onPick: (String) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val surfaces = LocalPigSurfaces.current
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SettingsIconBadge(icon, iconTint)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    style = MaterialTheme.typography.bodyMedium,
                    color = scheme.onSurface,
                )
                if (subtitle.isNotBlank()) {
                    Text(
                        subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            options.forEach { (id, label) ->
                val selected = value == id
                Box(
                    Modifier
                        .clip(CircleShape)
                        .background(
                            when {
                                selected -> scheme.primary
                                else -> surfaces.pillFill
                            },
                        )
                        .border(
                            0.75.dp,
                            if (selected) surfaces.rimHighlight.copy(alpha = 0.25f) else surfaces.hairline,
                            CircleShape,
                        )
                        .pigPressable(enabled = enabled, onClick = { onPick(id) })
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        label,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        color = when {
                            selected -> scheme.onPrimary
                            enabled -> scheme.onSurface
                            else -> scheme.onSurfaceVariant.copy(alpha = 0.55f)
                        },
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
internal fun SettingsNumberRow(
    icon: ImageVector,
    iconTint: Color,
    title: String,
    hint: String,
    value: Int,
    enabled: Boolean,
    onSet: (Int) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    var editing by remember { mutableStateOf(false) }
    var text by remember(value) { mutableStateOf(if (value > 0) value.toString() else "") }
    SettingsActionRow(
        icon = icon,
        iconTint = iconTint,
        title = title,
        subtitle = hint,
        actionLabel = if (value > 0) formatTokens(value) else "—",
        enabled = enabled,
        onClick = { if (enabled) editing = true },
    )
    if (editing) {
        PackAlertDialog(
            onDismissRequest = { editing = false },
            shape = RoundedCornerShape(22.dp),
            containerColor = scheme.surface,
            title = { Text(title) },
            text = {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = scheme.primary.copy(alpha = 0.7f),
                        unfocusedBorderColor = scheme.outline.copy(alpha = 0.45f),
                    ),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    text.toIntOrNull()?.takeIf { it > 0 }?.let(onSet)
                    editing = false
                }) { ButtonText(packText("dialog.save", "保存")) }
            },
            dismissButton = {
                TextButton(onClick = { editing = false }) {
                    ButtonText(packText("dialog.cancel", "取消"))
                }
            },
        )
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
