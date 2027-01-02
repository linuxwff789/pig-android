package com.linuxwff.pigapp.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.linuxwff.pigapp.AgyInitState
import com.linuxwff.pigapp.AgyUsageBucket
import com.linuxwff.pigapp.AgyUsageState
import com.linuxwff.pigapp.AppUiState
import com.linuxwff.pigapp.AppViewModel
import com.linuxwff.pigapp.BackendInfo
import com.linuxwff.pigapp.PIG_COMPAT_VERSION
import com.linuxwff.pigapp.compareVersionNames
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

@Composable
internal fun AgentSettingsTab(
    vm: AppViewModel,
    ui: AppUiState,
    onDismiss: () -> Unit,
    onOpenStats: () -> Unit,
    onOpenExtensions: () -> Unit,
    onOpenWebDav: () -> Unit,
    onRequestExportBackup: () -> Unit,
    onRequestImportBackup: () -> Unit,
    onRequestUninstall: () -> Unit,
    onEditCompactionThreshold: (Int) -> Unit,
) {
    val backends = remember(ui.backends) {
        if (ui.backends.isNotEmpty()) {
            ui.backends
        } else {
            listOf(
                BackendInfo(
                    id = "pig",
                    name = "PiG",
                    description = "Native PiG coding agent",
                    available = true,
                    supportsImages = true,
                    protocol = "pig-rpc",
                ),
            )
        }
    }
    var viewedAgent by rememberSaveable {
        mutableStateOf(ui.activeBackend.ifBlank { "pig" })
    }
    if (backends.none { it.id == viewedAgent }) {
        viewedAgent = backends.first().id
    }
    var editingCommandFor by remember { mutableStateOf<BackendInfo?>(null) }

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (backends.size > 1) {
            SettingsAgentSelector(
                backends = backends,
                selectedId = viewedAgent,
                activeBackend = ui.activeBackend,
                onPick = { viewedAgent = it },
            )
        }

        AnimatedContent(
            targetState = viewedAgent,
            transitionSpec = {
                fadeIn(tween(180)) togetherWith fadeOut(tween(120))
            },
            label = "agentSettingsPane",
        ) { agentId ->
            val info = backends.firstOrNull { it.id == agentId } ?: backends.first()
            if (agentId == "pig") {
                PiGAgentSettingsPane(
                    vm = vm,
                    ui = ui,
                    info = info,
                    onDismiss = onDismiss,
                    onOpenStats = onOpenStats,
                    onOpenExtensions = onOpenExtensions,
                    onOpenWebDav = onOpenWebDav,
                    onRequestExportBackup = onRequestExportBackup,
                    onRequestImportBackup = onRequestImportBackup,
                    onRequestUninstall = onRequestUninstall,
                    onEditCompactionThreshold = onEditCompactionThreshold,
                )
            } else {
                ACPAgentSettingsPane(
                    vm = vm,
                    ui = ui,
                    info = info,
                    onDismiss = onDismiss,
                    onOpenStats = onOpenStats,
                    onEditCommand = { editingCommandFor = info },
                )
            }
        }
    }

    editingCommandFor?.let { target ->
        BackendCommandDialog(
            backend = target,
            onSave = { cmd ->
                vm.setBackendCommand(target.id, cmd)
                editingCommandFor = null
            },
            onDismiss = { editingCommandFor = null },
        )
    }
}

@Composable
private fun SettingsAgentSelector(
    backends: List<BackendInfo>,
    selectedId: String,
    activeBackend: String,
    onPick: (String) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val surfaces = LocalPigSurfaces.current
    GlassSurface(
        tier = GlassTier.Pill,
        shape = CircleShape,
        elevation = 0.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            backends.forEach { backend ->
                val selected = backend.id == selectedId
                val isActive = backend.id == activeBackend
                val fill = if (selected) scheme.primary else Color.Transparent
                val textColor = when {
                    selected -> scheme.onPrimary
                    backend.available -> scheme.onSurface
                    else -> scheme.onSurfaceVariant.copy(alpha = 0.55f)
                }
                val dotColor = when {
                    selected -> scheme.onPrimary
                    isActive -> scheme.primary
                    backend.available -> scheme.tertiary
                    else -> scheme.onSurfaceVariant.copy(alpha = 0.35f)
                }
                Box(
                    Modifier
                        .weight(1f)
                        .clip(CircleShape)
                        .background(fill)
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
                        .pigPressable(onClick = { onPick(backend.id) })
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        Box(
                            Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(dotColor),
                        )
                        Spacer(Modifier.width(5.dp))
                        Text(
                            backend.name,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            color = textColor,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PiGAgentSettingsPane(
    vm: AppViewModel,
    ui: AppUiState,
    info: BackendInfo,
    onDismiss: () -> Unit,
    onOpenStats: () -> Unit,
    onOpenExtensions: () -> Unit,
    onOpenWebDav: () -> Unit,
    onRequestExportBackup: () -> Unit,
    onRequestImportBackup: () -> Unit,
    onRequestUninstall: () -> Unit,
    onEditCompactionThreshold: (Int) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val isActive = ui.activeBackend.ifBlank { "pig" } == "pig"
    val pigCompat = ui.pigCompatVersion.ifBlank { PIG_COMPAT_VERSION }
    val pigInstalled = ui.pigVersion.ifBlank {
        if (ui.connected) packText("settings.pigVersionUnknown", "未检测到") else packText("settings.offline", "离线")
    }
    val pigOutdated = compareVersionNames(ui.pigVersion, pigCompat)?.let { it < 0 } == true

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        // Hero card
        SettingsHeroCard(accentColor = scheme.primary) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BrandAvatar(36.dp, shadow = false)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "PiG",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = scheme.onSurface,
                        )
                        Spacer(Modifier.width(6.dp))
                        SettingsStatusPill(
                            label = "PiG RPC",
                            color = scheme.primary,
                        )
                        Spacer(Modifier.width(5.dp))
                        SettingsStatusPill(
                            label = if (isActive) {
                                packText("backend.active", "当前")
                            } else if (info.available) {
                                packText("backend.available", "可用")
                            } else {
                                packText("backend.unavailable", "未安装")
                            },
                            color = if (isActive || info.available) scheme.tertiary else scheme.onSurfaceVariant,
                            dot = true,
                        )
                    }
                    Spacer(Modifier.height(2.dp))
                    Text(
                        packText("settings.pigVersion", "pig 版本 {version} · 适配版本 {compat}")
                            .replace("{version}", pigInstalled)
                            .replace("{compat}", pigCompat),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (pigOutdated) scheme.error else scheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (ui.supportsBackends && !isActive && info.available) {
                    SettingsPillButton(
                        label = packText("backend.use", "切换"),
                        enabled = !ui.busy,
                        filled = true,
                        onClick = {
                            vm.selectBackend("pig")
                            onDismiss()
                        },
                    )
                }
            }
        }

        // Core PiG management
        SettingsGroupCard(title = packText("backend.pigCore", "PiG 核心与扩展")) {
            SettingsActionRow(
                icon = Icons.Default.Code,
                iconTint = scheme.primary,
                title = packText("settings.providerManager", "模型供应商"),
                subtitle = packText("settings.providerManagerHint", "添加/编辑自定义端点，刷新模型列表并选择要启用的模型"),
                actionLabel = packText("settings.providerManagerAction", "管理"),
                enabled = ui.connected,
                onClick = {
                    onDismiss()
                    vm.openProviderManager()
                },
            )
            SettingsInlineDivider()
            SettingsActionRow(
                icon = Icons.Default.Build,
                iconTint = scheme.secondary,
                title = packText("settings.plugins", "插件"),
                subtitle = packText("settings.pluginsHint", "已加载的扩展与技能：健康状态、启用/停用、卸载（改完自动重载）"),
                actionLabel = packText("settings.manage", "管理"),
                onClick = onOpenExtensions,
            )
            SettingsInlineDivider()
            SettingsActionRow(
                icon = Icons.Default.Star,
                iconTint = scheme.tertiary,
                title = packText("settings.usage", "使用统计"),
                subtitle = packText("settings.usageHint", "本会话的 token、缓存命中与费用（来自 pig 的会话统计）"),
                actionLabel = packText("settings.view", "查看"),
                onClick = onOpenStats,
            )
            SettingsInlineDivider()
            SettingsActionRow(
                icon = Icons.Default.AutoAwesome,
                iconTint = scheme.primary,
                title = packText("settings.compact", "压缩上下文"),
                subtitle = packText("settings.compactHint", "发送 /compact，减少上下文占用"),
                actionLabel = packText("settings.compactAction", "压缩"),
                enabled = ui.connected && isActive,
                onClick = vm::compact,
            )
            SettingsInlineDivider()
            SettingsActionRow(
                icon = Icons.Default.Refresh,
                iconTint = scheme.secondary,
                title = packText("settings.restartPig", "重启 pig"),
                subtitle = packText("settings.restartPigHint", "安装或更新扩展后，重启才会加载新命令；运行中会等本轮结束"),
                actionLabel = packText("settings.restartAction", "重启"),
                enabled = ui.connected && isActive,
                onClick = vm::restartAgentNow,
            )

            val settingsNav = ui.uiPack.nav.filter { it.placement == "settings" }
            settingsNav.forEach { item ->
                SettingsInlineDivider()
                SettingsActionRow(
                    icon = navIcon(item.icon),
                    iconTint = scheme.primary,
                    title = packNavLabel(item),
                    subtitle = item.command.ifBlank { item.window },
                    actionLabel = packText("settings.view", "查看"),
                    onClick = {
                        onDismiss()
                        vm.openNavItem(item)
                    },
                )
            }
        }

        // PiG session behavior
        SettingsGroupCard(title = packText("settings.section.session", "会话行为")) {
            SettingsToggleRow(
                icon = Icons.Default.AutoAwesome,
                iconTint = scheme.primary,
                title = packText("settings.autoCompaction", "自动压缩上下文"),
                subtitle = packText(
                    "settings.autoCompactionHint",
                    "上下文接近窗口上限时自动总结旧消息；关闭后需要手动 /compact",
                ),
                checked = ui.autoCompaction,
                onCheckedChange = vm::setAutoCompaction,
            )
            SettingsInlineDivider()
            SettingsToggleRow(
                icon = Icons.Default.Refresh,
                iconTint = scheme.secondary,
                title = packText("settings.autoRetry", "自动重试"),
                subtitle = packText(
                    "settings.autoRetryHint",
                    "请求失败时按退避策略重试，仅对当前会话生效",
                ),
                checked = ui.autoRetry,
                onCheckedChange = vm::setAutoRetry,
            )
            SettingsInlineDivider()
            SettingsToggleRow(
                icon = Icons.Default.Visibility,
                iconTint = scheme.tertiary,
                title = packText("settings.showThinking", "显示思考过程"),
                subtitle = packText(
                    "settings.showThinkingHint",
                    "在回答上方折叠显示模型的可见思考内容（写入 settings.json 的 hideThinkingBlock）",
                ),
                checked = !ui.hideThinkingBlock,
                onCheckedChange = { vm.setHideThinkingBlock(!it) },
            )
            SettingsInlineDivider()
            SettingsChipRow(
                icon = Icons.Default.Terminal,
                iconTint = scheme.primary,
                title = packText("settings.steering", "打断消息"),
                subtitle = packText(
                    "settings.steeringHint",
                    "运行中发送的消息：逐条等当前步骤结束，或一次性全部塞入",
                ),
                value = ui.steeringMode,
                options = listOf(
                    "one-at-a-time" to packText("settings.queueOne", "逐条"),
                    "all" to packText("settings.queueAll", "全部"),
                ),
                onPick = { vm.setQueueMode(followUp = false, mode = it) },
            )
            SettingsInlineDivider()
            SettingsChipRow(
                icon = Icons.Default.History,
                iconTint = scheme.secondary,
                title = packText("settings.followUp", "追问消息"),
                subtitle = packText(
                    "settings.followUpHint",
                    "本轮结束后再处理的排队消息的发送方式",
                ),
                value = ui.followUpMode,
                options = listOf(
                    "one-at-a-time" to packText("settings.queueOne", "逐条"),
                    "all" to packText("settings.queueAll", "全部"),
                ),
                onPick = { vm.setQueueMode(followUp = true, mode = it) },
            )
        }

        // PiG compaction & retry tuning
        SettingsGroupCard(title = packText("settings.section.tuning", "压缩与重试")) {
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
            val basisWindow = if (ui.contextWindowActual > 0) ui.contextWindowActual else ctxWindow
            val reserveTokens = ui.compactionReserveTokens
            val thresholdPct = if (basisWindow > 0 && reserveTokens in 1 until basisWindow) {
                ((basisWindow - reserveTokens) * 100.0 / basisWindow).roundToInt()
            } else {
                0
            }
            val pendingPin = ctxWindow > 0 && basisWindow > 0 && ctxWindow != basisWindow
            val presets = listOf(50, 55, 60, 65, 70, 75, 80)
            SettingsChipRow(
                icon = Icons.Default.Settings,
                iconTint = scheme.primary,
                title = packText("settings.compactionThreshold", "自动压缩阈值"),
                subtitle = if (basisWindow > 0 && reserveTokens in 1 until basisWindow) {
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
                    packText("settings.compactionThresholdUnknown", "需要先拿到上下文窗口和当前的预留值")
                },
                value = if (thresholdPct !in presets && thresholdPct > 0) "custom" else thresholdPct.toString(),
                enabled = ui.settingsRemote,
                options = buildList {
                    presets.forEach { pct -> add(pct.toString() to "$pct%") }
                    add(
                        "custom" to if (thresholdPct in 1..99 && thresholdPct !in presets) {
                            packText("settings.compactionThresholdCustomShort", "{percent}%（自定义）")
                                .replace("{percent}", thresholdPct.toString())
                        } else {
                            packText("settings.compactionThresholdCustomChip", "自定义…")
                        },
                    )
                },
                onPick = { picked ->
                    if (picked == "custom") {
                        onEditCompactionThreshold(if (thresholdPct in 1..99) thresholdPct else 80)
                    } else {
                        vm.setCompactionThreshold(picked.toIntOrNull() ?: 80)
                    }
                },
            )
            SettingsInlineDivider()
            SettingsNumberRow(
                icon = Icons.Default.Edit,
                iconTint = scheme.secondary,
                title = packText("settings.reserveTokens", "压缩预留 tokens"),
                hint = packText("settings.reserveTokensHint", "上下文用到「窗口 − 预留」时触发自动压缩，默认 16384"),
                value = ui.compactionReserveTokens,
                enabled = ui.settingsRemote,
                onSet = { vm.updateRelaySettings("compaction.reserveTokens" to it) },
            )
            SettingsInlineDivider()
            SettingsNumberRow(
                icon = Icons.Default.Edit,
                iconTint = scheme.tertiary,
                title = packText("settings.keepRecentTokens", "压缩后保留最近 tokens"),
                hint = packText("settings.keepRecentTokensHint", "摘要时原样保留的最近上下文，默认 20000"),
                value = ui.compactionKeepRecentTokens,
                enabled = ui.settingsRemote,
                onSet = { vm.updateRelaySettings("compaction.keepRecentTokens" to it) },
            )
            SettingsInlineDivider()
            SettingsNumberRow(
                icon = Icons.Default.Refresh,
                iconTint = scheme.primary,
                title = packText("settings.retryMax", "自动重试次数"),
                hint = packText("settings.retryMaxHint", "默认 3 次，退避基数 2s"),
                value = ui.retryMaxRetries,
                enabled = ui.settingsRemote,
                onSet = { vm.updateRelaySettings("retry.maxRetries" to it) },
            )
            SettingsInlineDivider()
            SettingsChipRow(
                icon = Icons.Default.Star,
                iconTint = scheme.secondary,
                title = packText("settings.cacheWarming", "缓存保温"),
                subtitle = packText(
                    "settings.cacheWarmingHint",
                    "默认 idle：空闲时也会定时发送计费请求保持 prompt 缓存。off 关闭 · idle 仅空闲时 · streaming 输出时也保持",
                ),
                value = ui.cacheWarming,
                enabled = ui.settingsRemote,
                options = listOf(
                    "off" to packText("settings.warmingOff", "关闭"),
                    "idle" to packText("settings.warmingIdle", "空闲"),
                    "streaming" to packText("settings.warmingStreaming", "始终"),
                ),
                onPick = { vm.updateRelaySettings("cacheWarming" to it) },
            )
        }

        // PiG backup & maintenance (~/.pig)
        SettingsGroupCard(title = packText("settings.section.maintenance", "备份与维护")) {
            SettingsActionRow(
                icon = Icons.Default.Upload,
                iconTint = scheme.primary,
                title = packText("settings.backupExport", "导出备份"),
                subtitle = packText(
                    "settings.backupExportHint",
                    "打包 ~/.pig：密钥、模型、设置、扩展、会话与 UI pack；文件含明文密钥，请妥善保管",
                ),
                actionLabel = packText("settings.backupExportAction", "导出"),
                enabled = ui.backupRemote && !ui.maintenanceBusy,
                onClick = onRequestExportBackup,
            )
            SettingsInlineDivider()
            SettingsActionRow(
                icon = Icons.Default.Download,
                iconTint = scheme.secondary,
                title = packText("settings.backupImport", "导入备份"),
                subtitle = packText(
                    "settings.backupImportHint",
                    "从 .tar.gz 恢复覆盖 ~/.pig；恢复前自动备份现有数据，之后重启 pig",
                ),
                actionLabel = packText("settings.backupImportAction", "导入"),
                enabled = ui.backupRemote && !ui.maintenanceBusy,
                onClick = onRequestImportBackup,
            )
            SettingsInlineDivider()
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SettingsIconBadge(Icons.Default.Save, scheme.tertiary)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        packText("settings.webdav", "WebDAV 备份"),
                        style = MaterialTheme.typography.bodyMedium,
                        color = scheme.onSurface,
                    )
                    Text(
                        packText("settings.webdavHint", "把同一份备份上传到 WebDAV；可以每天定时上传并保留最近几份"),
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.width(8.dp))
                if (ui.webdavReady) {
                    SettingsPillButton(
                        label = if (ui.webdavBusy) {
                            packText("webdav.syncBusy", "同步中…")
                        } else {
                            packText("webdav.sync", "立即同步")
                        },
                        enabled = !ui.webdavBusy && !ui.maintenanceBusy,
                        onClick = { vm.syncNowWebDav() },
                    )
                    Spacer(Modifier.width(6.dp))
                }
                SettingsPillButton(
                    label = packText("settings.webdavAction", "配置"),
                    onClick = onOpenWebDav,
                )
            }
            if (ui.webdavBusy || ui.webdavMessage.isNotBlank()) {
                Text(
                    if (ui.webdavBusy) packText("webdav.working", "正在打包并上传…") else ui.webdavMessage,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (ui.webdavMessageError && !ui.webdavBusy) scheme.error else scheme.onSurfaceVariant,
                )
            }
            SettingsInlineDivider()
            SettingsActionRow(
                icon = Icons.Default.Delete,
                iconTint = scheme.error,
                title = packText("settings.uninstall", "卸载 pig 与 pig-relay"),
                subtitle = packText("settings.uninstallHint", "停止进程并删除 Termux 里的二进制；~/.pig 数据默认保留"),
                actionLabel = packText("settings.uninstallAction", "卸载"),
                enabled = !ui.maintenanceBusy,
                destructive = true,
                onClick = onRequestUninstall,
            )
            if (!ui.backupRemote && ui.connected) {
                Text(
                    packText("settings.backupNeedsRelay", "备份需要新版 relay：在 Termux 重跑安装命令，再点「重启 relay」。"),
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
                        progress = { if (total > 0) (sent.toFloat() / total).coerceIn(0f, 1f) else 0f },
                        modifier = Modifier.fillMaxWidth(),
                        color = scheme.primary,
                        trackColor = scheme.surfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun ACPAgentSettingsPane(
    vm: AppViewModel,
    ui: AppUiState,
    info: BackendInfo,
    onDismiss: () -> Unit,
    onOpenStats: () -> Unit,
    onEditCommand: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val isAgy = info.id == "agy"
    val accent = if (isAgy) scheme.primary else scheme.secondary
    val isActive = ui.activeBackend == info.id
    val sessionCount = remember(ui.sessions, info.id) {
        ui.sessions.count { it.backend == info.id }
    }
    LaunchedEffect(isAgy, info.id, info.available, ui.connected) {
        if (ui.connected) {
            if (isAgy) {
                if (ui.agyInit == null && !ui.agyInitBusy) {
                    vm.requestAgyInitStatus()
                }
                if (info.available && ui.agyUsage == null && !ui.agyUsageLoading) {
                    vm.requestAgyUsage(force = false)
                }
            } else if (info.id == "dsh") {
                if (ui.dshConfig == null && !ui.dshConfigBusy) {
                    vm.requestDshConfig()
                }
            }
        }
    }
    val capabilities = remember(info.id, info.supportsImages) {
        buildList {
            add("ACP v1")
            add(if (isAgy) "思考过程" else "推理思考")
            if (info.supportsImages) add("图片输入")
            add("工具调用")
            add(if (isAgy) "session/load 历史" else "跨工作区历史")
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        // Hero card
        SettingsHeroCard(accentColor = accent) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SettingsIconBadge(
                    icon = if (isAgy) Icons.Default.AutoAwesome else Icons.Default.Terminal,
                    tint = accent,
                    size = 38.dp,
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            when {
                                isAgy && !ui.agyInit?.version.isNullOrBlank() ->
                                    "${info.name} v${ui.agyInit!!.version}"
                                info.id == "dsh" && !ui.dshConfig?.version.isNullOrBlank() ->
                                    "${info.name} v${ui.dshConfig!!.version}"
                                else -> info.name
                            },
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = scheme.onSurface,
                        )
                        Spacer(Modifier.width(6.dp))
                        SettingsStatusPill(
                            label = if (isActive) {
                                packText("backend.active", "当前")
                            } else if (info.available) {
                                packText("backend.available", "可用")
                            } else {
                                packText("backend.unavailable", "未安装")
                            },
                            color = if (info.available) scheme.tertiary else scheme.error,
                            dot = true,
                        )
                    }
                    if (info.description.isNotBlank()) {
                        Spacer(Modifier.height(2.dp))
                        Text(
                            info.description,
                            style = MaterialTheme.typography.labelSmall,
                            color = scheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (!isActive && info.available) {
                    SettingsPillButton(
                        label = packText("backend.use", "切换"),
                        enabled = ui.status != "compacting",
                        filled = true,
                        onClick = {
                            vm.selectBackend(info.id)
                            onDismiss()
                        },
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                capabilities.forEach { cap ->
                    SettingsStatusPill(label = cap, color = accent)
                }
            }
            if (info.command.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    info.command,
                    fontFamily = packCodeFont(),
                    fontSize = 11.sp,
                    color = scheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        // AGY initialization & environment setup card
        if (isAgy) {
            AgyInitCard(
                state = ui.agyInit,
                busy = ui.agyInitBusy,
                error = ui.agyInitError,
                connected = ui.connected,
                onCheck = vm::requestAgyInitStatus,
                onInit = vm::runAgyInit,
                onLogin = vm::openAgyLoginInTermux,
                onUpdate = vm::runAgyUpdate,
            )
        }

        // AGY account quota usage card
        if (isAgy) {
            AgyUsageCard(
                usage = ui.agyUsage,
                loading = ui.agyUsageLoading,
                error = ui.agyUsageError,
                available = info.available,
                connected = ui.connected,
                onRefresh = { vm.requestAgyUsage(force = true) },
                onOpenSessionStats = onOpenStats,
            )
        }

        // DSH full settings section (profile sync, providers, plugins, MCP, engine params, AGENTS.md)
        if (info.id == "dsh") {
            DshSettingsSection(
                vm = vm,
                ui = ui,
                available = info.available,
            )
        }

        // Permissions & runtime (unified compact card)
        SettingsGroupCard(title = packText("backend.sectionPermissionsAndRuntime", "权限与运行")) {
            SettingsToggleRow(
                icon = Icons.Default.Lock,
                iconTint = if (info.autoApprove) scheme.error else accent,
                title = packText("backend.autoApprove", "{name} 自动授权工具调用")
                    .replace("{name}", info.name),
                subtitle = if (isAgy) {
                    packText(
                        "backend.agyAutoApproveHint",
                        "开启后以 --dangerously-skip-permissions 免弹窗自动允许工具调用；关闭时走原生审批卡片",
                    )
                } else {
                    packText(
                        "backend.dshAutoApproveHint",
                        "开启后自动批准 session/request_permission；关闭时弹出原生审批卡片",
                    )
                },
                checked = info.autoApprove,
                onCheckedChange = { vm.setBackendAutoApprove(info.id, it) },
            )
            if (info.autoApprove) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(scheme.error.copy(alpha = 0.10f))
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    androidx.compose.material3.Icon(
                        Icons.Default.Warning,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp),
                        tint = scheme.error,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        packText("backend.autoApproveWarning", "自动授权已开启，工具调用将直接执行而不再弹窗确认"),
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.error,
                    )
                }
            }
            SettingsInlineDivider()
            SettingsActionRow(
                icon = Icons.Default.Terminal,
                iconTint = accent,
                title = packText("backend.command", "自定义启动命令"),
                subtitle = info.commandOverride.ifBlank {
                    packText("backend.commandAuto", "自动探测：{path}")
                        .replace(
                            "{path}",
                            info.command.ifBlank { packText("backend.unavailable", "未安装") },
                        )
                },
                actionLabel = packText("a11y.edit", "编辑"),
                onClick = onEditCommand,
            )
            SettingsInlineDivider()
            SettingsActionRow(
                icon = Icons.Default.History,
                iconTint = scheme.tertiary,
                title = packText("backend.syncHistory", "同步历史会话"),
                subtitle = packText("backend.syncHistoryHint", "当前已发现 {n} 条 {name} 历史会话；点击立即重新扫描")
                    .replace("{n}", sessionCount.toString())
                    .replace("{name}", info.name),
                actionLabel = if (ui.sessionsLoading) {
                    packText("webdav.syncBusy", "同步中…")
                } else {
                    packText("backend.syncNow", "立即同步")
                },
                enabled = ui.connected && !ui.sessionsLoading,
                onClick = { vm.requestSessions(force = true) },
            )
            SettingsInlineDivider()
            SettingsActionRow(
                icon = Icons.Default.Refresh,
                iconTint = scheme.secondary,
                title = packText("backend.restartAgent", "重启 {name} 进程").replace("{name}", info.name),
                subtitle = if (isActive) {
                    packText("backend.restartActiveHint", "结束当前 {name} ACP 子进程并重新拉起").replace("{name}", info.name)
                } else {
                    packText("backend.restartInactiveHint", "仅当 {name} 为当前激活后端时可用").replace("{name}", info.name)
                },
                actionLabel = packText("settings.restartAction", "重启"),
                enabled = ui.connected && isActive && !ui.busy,
                onClick = vm::restartAgentNow,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AgyInitCard(
    state: AgyInitState?,
    busy: Boolean,
    error: String?,
    connected: Boolean,
    onCheck: () -> Unit,
    onInit: () -> Unit,
    onLogin: () -> Unit,
    onUpdate: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val allReady = state != null &&
        state.installed &&
        state.signedIn &&
        state.workspaceTrusted &&
        state.chineseRuleReady &&
        state.metadataReady
    SettingsGroupCard(title = packText("backend.agyInitTitle", "AGY 初始化与环境")) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SettingsIconBadge(
                icon = Icons.Default.Build,
                tint = if (allReady) scheme.tertiary else scheme.primary,
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    if (allReady) {
                        packText("backend.agyReady", "环境已就绪")
                    } else {
                        packText("backend.agyInitHeader", "一键初始化 AGY 环境")
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = scheme.onSurface,
                )
                Text(
                    when {
                        busy -> packText("backend.agyInitWorking", "正在执行环境检测 / 初始化…")
                        state == null -> packText("backend.agyInitHint", "配置 PATH、信任工作区、中文规则并预热模型列表")
                        !state.installed -> packText("backend.agyNotInstalled", "未找到 agy，请先在 Termux 安装 Antigravity CLI")
                        !state.signedIn -> packText("backend.agyNotSignedIn", "尚未登录 Google 账号，点击下方「登录账号」授权")
                        state.account.isNotBlank() -> state.account
                        else -> packText("backend.agySignedIn", "AGY 账号已登录")
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (state != null && (!state.installed || !state.signedIn)) {
                        scheme.error
                    } else {
                        scheme.onSurfaceVariant
                    },
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            SettingsPillButton(
                label = if (busy) {
                    packText("backend.agyInitBusy", "处理中…")
                } else {
                    packText("backend.agyInitBtn", "一键初始化")
                },
                enabled = connected && !busy,
                filled = !allReady,
                onClick = onInit,
            )
        }

        if (busy) {
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(3.dp)
                    .clip(CircleShape),
                color = scheme.primary,
                trackColor = scheme.surfaceVariant,
            )
        }

        if (state != null) {
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                SettingsStatusPill(
                    label = if (state.installed) {
                        if (state.version.isNotBlank()) "CLI v${state.version}" else "CLI 已安装"
                    } else {
                        "CLI 未安装"
                    },
                    color = if (state.installed) scheme.tertiary else scheme.error,
                    dot = true,
                )
                SettingsStatusPill(
                    label = if (state.signedIn) "已登录" else "未登录",
                    color = if (state.signedIn) scheme.tertiary else scheme.error,
                    dot = true,
                )
                SettingsStatusPill(
                    label = if (state.workspaceTrusted) "工作区已信任" else "待信任工作区",
                    color = if (state.workspaceTrusted) scheme.tertiary else scheme.secondary,
                    dot = true,
                )
                SettingsStatusPill(
                    label = if (state.chineseRuleReady) "中文思考已配" else "未配中文规则",
                    color = if (state.chineseRuleReady) scheme.tertiary else scheme.secondary,
                    dot = true,
                )
                SettingsStatusPill(
                    label = if (state.metadataReady) "${state.modelCount} 个模型" else "模型待预热",
                    color = if (state.metadataReady) scheme.primary else scheme.secondary,
                    dot = true,
                )
            }
        }

        if (!error.isNullOrBlank()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(scheme.error.copy(alpha = 0.10f))
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                androidx.compose.material3.Icon(
                    Icons.Default.Warning,
                    contentDescription = null,
                    modifier = Modifier.size(15.dp),
                    tint = scheme.error,
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    error,
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.error,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        if (state != null && state.steps.isNotEmpty()) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(scheme.surfaceVariant.copy(alpha = 0.35f))
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                state.steps.forEach { step ->
                    Text(
                        step,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (step.startsWith("⚠")) scheme.secondary else scheme.onSurfaceVariant,
                    )
                }
            }
        }

        SettingsInlineDivider()
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SettingsPillButton(
                label = if (state?.signedIn == true) {
                    packText("backend.agyRelogin", "重新登录")
                } else {
                    packText("backend.agyLogin", "登录账号")
                },
                enabled = !busy,
                filled = state?.signedIn == false,
                onClick = onLogin,
            )
            SettingsPillButton(
                label = packText("backend.agyCheck", "重新检测"),
                enabled = connected && !busy,
                filled = false,
                onClick = onCheck,
            )
            SettingsPillButton(
                label = packText("backend.agyUpdate", "更新 CLI"),
                enabled = connected && !busy && (state?.installed != false),
                filled = false,
                onClick = onUpdate,
            )
        }
    }
}

@Composable
private fun AgyUsageCard(
    usage: AgyUsageState?,
    loading: Boolean,
    error: String?,
    available: Boolean,
    connected: Boolean,
    onRefresh: () -> Unit,
    onOpenSessionStats: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val updatedLabel = remember(usage?.fetchedAt) {
        val ts = usage?.fetchedAt ?: 0L
        if (ts <= 0L) "" else {
            runCatching {
                DateTimeFormatter.ofPattern("HH:mm:ss")
                    .withZone(ZoneId.systemDefault())
                    .format(Instant.ofEpochMilli(ts)) + " 更新"
            }.getOrDefault("")
        }
    }
    SettingsGroupCard(title = packText("backend.agyUsageTitle", "AGY 账号配额与用量")) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SettingsIconBadge(icon = Icons.Default.AutoAwesome, tint = scheme.primary)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    packText("backend.agyQuota", "模型配额余量"),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = scheme.onSurface,
                )
                Text(
                    when {
                        loading -> packText("backend.agyUsageLoading", "正在查询 AGY 账号配额…")
                        updatedLabel.isNotBlank() -> updatedLabel
                        !available -> packText("backend.unavailable", "AGY 未安装")
                        else -> packText("backend.agyUsageHint", "点击刷新查询 5 小时与每周剩余配额")
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            SettingsPillButton(
                label = if (loading) {
                    packText("backend.agyUsageBusy", "查询中…")
                } else {
                    packText("backend.agyUsageRefresh", "刷新")
                },
                enabled = connected && available && !loading,
                filled = usage == null,
                onClick = onRefresh,
            )
        }

        if (loading && usage == null) {
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(3.dp)
                    .clip(CircleShape),
                color = scheme.primary,
                trackColor = scheme.surfaceVariant,
            )
        }

        if (!error.isNullOrBlank()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(scheme.error.copy(alpha = 0.10f))
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                androidx.compose.material3.Icon(
                    Icons.Default.Warning,
                    contentDescription = null,
                    modifier = Modifier.size(15.dp),
                    tint = scheme.error,
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    error,
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.error,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        if (usage != null && usage.groups.isNotEmpty()) {
            usage.groups.forEachIndexed { idx, group ->
                if (idx > 0) SettingsInlineDivider()
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            group.name,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = scheme.onSurface,
                        )
                        if (group.description.isNotBlank()) {
                            Text(
                                group.description.removePrefix("Models within this group:").trim(),
                                style = MaterialTheme.typography.labelSmall,
                                color = scheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    group.buckets.forEach { bucket ->
                        AgyQuotaBucketRow(bucket)
                    }
                }
            }
        } else if (usage != null && usage.rawText.isNotBlank()) {
            Text(
                usage.rawText,
                fontFamily = packCodeFont(),
                fontSize = 11.sp,
                color = scheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        SettingsInlineDivider()
        SettingsActionRow(
            icon = Icons.Default.Visibility,
            iconTint = scheme.tertiary,
            title = packText("settings.usage", "本会话 Token 统计"),
            subtitle = packText("backend.agySessionStatsHint", "查看当前会话的输入/输出 Token 与缓存命中率"),
            actionLabel = packText("settings.viewAction", "查看"),
            onClick = onOpenSessionStats,
        )
    }
}

@Composable
private fun AgyQuotaBucketRow(bucket: AgyUsageBucket) {
    val scheme = MaterialTheme.colorScheme
    val pct = (bucket.remainingFraction * 100.0).roundToInt().coerceIn(0, 100)
    val barColor = when {
        pct >= 50 -> scheme.tertiary
        pct >= 20 -> scheme.secondary
        else -> scheme.error
    }
    val label = when (bucket.window.lowercase()) {
        "5h" -> "5 小时限额剩余"
        "weekly" -> "每周限额剩余"
        else -> bucket.name.ifBlank { bucket.id }
    }
    val resetLabel = remember(bucket.resetTime) { formatAgyResetTime(bucket.resetTime) }
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(scheme.surfaceVariant.copy(alpha = 0.35f))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                label,
                style = MaterialTheme.typography.labelMedium,
                color = scheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            Text(
                "$pct%",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = barColor,
            )
        }
        LinearProgressIndicator(
            progress = { bucket.remainingFraction.toFloat().coerceIn(0f, 1f) },
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(CircleShape),
            color = barColor,
            trackColor = scheme.outline.copy(alpha = 0.22f),
        )
        if (resetLabel.isNotBlank()) {
            Text(
                resetLabel,
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant,
            )
        }
    }
}

internal fun formatAgyResetTime(iso: String): String {
    val trimmed = iso.trim()
    if (trimmed.isEmpty()) return ""
    return runCatching {
        val target = Instant.parse(trimmed)
        val local = DateTimeFormatter.ofPattern("MM-dd HH:mm")
            .withZone(ZoneId.systemDefault())
            .format(target)
        val remain = Duration.between(Instant.now(), target)
        if (remain.isNegative || remain.isZero) {
            "刷新时间：$local"
        } else {
            val days = remain.toDays()
            val hours = remain.toHours() % 24
            val mins = remain.toMinutes() % 60
            val rel = buildString {
                if (days > 0) append("${days}天")
                if (hours > 0) append("${hours}小时")
                if (days == 0L && mins > 0) append("${mins}分钟")
            }.ifBlank { "即将" }
            "$local 刷新（${rel}后）"
        }
    }.getOrDefault(trimmed)
}

@Composable
private fun BackendCommandDialog(
    backend: BackendInfo,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    var text by remember(backend.id, backend.commandOverride) { mutableStateOf(backend.commandOverride) }
    PackAlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(22.dp),
        containerColor = scheme.surface,
        title = {
            Text(
                packText("backend.commandDialogTitle", "{name} 启动命令")
                    .replace("{name}", backend.name),
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    packText(
                        "backend.commandDialogHint",
                        "指定可执行文件绝对路径或 PATH 内的命令名；留空则恢复自动探测。写入 ~/.pig/agent/backends.json。",
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    singleLine = true,
                    placeholder = {
                        Text(
                            backend.command.ifBlank { if (backend.id == "agy") "agy" else "dsh-termux" },
                            style = MaterialTheme.typography.bodySmall,
                        )
                    },
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = scheme.primary.copy(alpha = 0.7f),
                        unfocusedBorderColor = scheme.outline.copy(alpha = 0.45f),
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(text) }) {
                ButtonText(packText("dialog.save", "保存"))
            }
        },
        dismissButton = {
            Row {
                if (backend.commandOverride.isNotBlank()) {
                    TextButton(onClick = { onSave("") }) {
                        ButtonText(packText("backend.commandReset", "恢复自动"))
                    }
                }
                TextButton(onClick = onDismiss) {
                    ButtonText(packText("dialog.cancel", "取消"))
                }
            }
        },
    )
}
