package com.linuxwff.pigapp.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.linuxwff.pigapp.AppUiState
import com.linuxwff.pigapp.AppViewModel
import com.linuxwff.pigapp.I18n
import com.linuxwff.pigapp.PIG_COMPAT_VERSION
import com.linuxwff.pigapp.UpdateChecker
import com.linuxwff.pigapp.compareVersionNames

@Composable
internal fun AppearanceSettingsTab(
    vm: AppViewModel,
    ui: AppUiState,
    onOpenPacks: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val settingsLayout = ui.uiPack.layout.settings

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        // Theme & UI Pack
        SettingsGroupCard(title = packText("settings.section.theme", "主题与皮肤")) {
            if (ui.uiPack.skins.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        SettingsIconBadge(Icons.Default.Palette, scheme.primary)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                packText("skin.title", "皮肤"),
                                style = MaterialTheme.typography.bodyMedium,
                                color = scheme.onSurface,
                            )
                            Text(
                                packText("settings.skinHint", "实时切换 Mist Glass 雾面明暗与色彩预设"),
                                style = MaterialTheme.typography.labelSmall,
                                color = scheme.onSurfaceVariant,
                            )
                        }
                    }
                    SkinSwitcher(
                        skins = ui.uiPack.skins,
                        selectedId = ui.skinId,
                        style = "chips",
                        cornerRadius = ui.uiPack.theme.cornerRadius,
                        onPick = vm::selectSkin,
                    )
                }
                SettingsInlineDivider()
            }
            SettingsActionRow(
                icon = Icons.Default.FolderOpen,
                iconTint = scheme.secondary,
                title = packText("pack.manage", "UI pack 管理"),
                subtitle = if (ui.activePackId.isBlank()) {
                    packText("pack.builtinPack", "内置 pack") + " · ${ui.uiPack.name} v${ui.uiPack.version}"
                } else {
                    "${ui.uiPack.name} v${ui.uiPack.version}"
                },
                actionLabel = packText("settings.manage", "管理"),
                onClick = onOpenPacks,
            )
        }

        // Interface & Layout
        SettingsGroupCard(title = packText("settings.section.appearance", "外观与语言")) {
            SettingsChipRow(
                icon = Icons.Default.Settings,
                iconTint = scheme.primary,
                title = packText("settings.language", "语言"),
                subtitle = packText("settings.languageHint", "跟随系统；系统语言不是中文时使用英文"),
                value = ui.lang,
                options = listOf(
                    I18n.SYSTEM to packText("settings.langSystem", "跟随系统"),
                    I18n.ZH to packText("settings.langZh", "简体中文"),
                    I18n.EN to packText("settings.langEn", "English"),
                ),
                onPick = vm::setLang,
            )
            if (settingsLayout.showSizeSwitcher && settingsLayout.sizes.size > 1) {
                SettingsInlineDivider()
                SettingsChipRow(
                    icon = Icons.Default.AutoAwesome,
                    iconTint = scheme.secondary,
                    title = packText("settings.window", "窗口大小"),
                    subtitle = packText("settings.windowHint", "由 UI pack 提供的尺寸；选项会记住，内容仍然可以滚动"),
                    value = ui.settingsSize,
                    options = settingsLayout.sizes.map { preset ->
                        val builtin = builtinSettingsSizeLabel(preset.id)
                        val label = if (preset.label.isBlank() || preset.label == builtin) {
                            packText("settings.size.${preset.id}", builtin ?: preset.id)
                        } else {
                            preset.label
                        }
                        preset.id to label
                    },
                    onPick = vm::setSettingsSize,
                )
            }
            SettingsInlineDivider()
            SettingsToggleRow(
                icon = Icons.Default.History,
                iconTint = scheme.tertiary,
                title = packText("settings.showTimestamps", "显示消息时间"),
                subtitle = packText("settings.showTimestampsHint", "在每条消息上显示时间；今天的只显示时分，更早的带日期"),
                checked = ui.showTimestamps,
                onCheckedChange = vm::setShowTimestamps,
            )
            SettingsInlineDivider()
            SettingsToggleRow(
                icon = Icons.Default.Visibility,
                iconTint = scheme.primary,
                title = packText("settings.immersive", "沉浸模式"),
                subtitle = packText("settings.immersiveHint", "隐藏状态栏和导航栏；从屏幕边缘滑动可临时唤出"),
                checked = ui.immersive,
                onCheckedChange = vm::setImmersive,
            )
            SettingsInlineDivider()
            SettingsToggleRow(
                icon = Icons.Default.Star,
                iconTint = scheme.secondary,
                title = packText("settings.bubbleShadow", "气泡阴影"),
                subtitle = packText("settings.bubbleShadowHint", "用户消息气泡的投影，默认跟随 UI pack"),
                checked = ui.bubbleShadow,
                onCheckedChange = vm::setBubbleShadow,
            )
            SettingsInlineDivider()
            SettingsToggleRow(
                icon = Icons.Default.Palette,
                iconTint = scheme.tertiary,
                title = packText("settings.avatarShadow", "消息头像阴影"),
                subtitle = packText("settings.avatarShadowHint", "关闭可减少每条消息的绘制开销"),
                checked = ui.avatarShadow,
                onCheckedChange = vm::setAvatarShadow,
            )
        }
    }
}

@Composable
internal fun GeneralSettingsTab(
    vm: AppViewModel,
    ui: AppUiState,
    appVersion: String,
    batteryOk: Boolean,
    onOpenArchive: () -> Unit,
    onDismiss: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val relayColor = if (ui.connected) scheme.tertiary else scheme.error

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        // Relay Connection Hero Card
        SettingsHeroCard(accentColor = relayColor) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BreathingStatusDot(connected = ui.connected, busy = ui.busy, size = 10.dp)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            if (ui.connected) packText("settings.connected", "已连接") else packText("settings.offline", "离线"),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = if (ui.connected) scheme.onSurface else scheme.error,
                        )
                        Spacer(Modifier.width(8.dp))
                        SettingsStatusPill(
                            label = "relay " + ui.relayVersion.ifBlank {
                                if (ui.connected) packText("settings.relayOld", "旧版") else "—"
                            },
                            color = when {
                                ui.relayOutdated -> scheme.error
                                ui.relayAhead -> scheme.primary
                                else -> scheme.onSurfaceVariant
                            },
                        )
                    }
                    Spacer(Modifier.height(2.dp))
                    Text(
                        ui.model.ifBlank { packText("header.noModel", "无模型") } +
                            " · App ${appVersion.ifBlank { "?" }}",
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SettingsPillButton(
                    label = packText("settings.reconnect", "重连 relay"),
                    filled = !ui.connected,
                    onClick = vm::reconnect,
                )
                SettingsPillButton(
                    label = packText("settings.restartRelay", "重启 relay"),
                    enabled = !ui.busy && ui.status != "compacting",
                    onClick = vm::restartRelay,
                )
                if (ui.relayOutdated && ui.connected) {
                    SettingsPillButton(
                        label = packText("settings.relayUpdate", "更新 relay"),
                        filled = true,
                        enabled = !ui.installRunning && !ui.busy && ui.status != "compacting",
                        onClick = {
                            onDismiss()
                            vm.updateRelay()
                        },
                    )
                }
            }
            if (ui.relayOutdated) {
                Spacer(Modifier.height(8.dp))
                Text(
                    packText(
                        "settings.relayOutdatedHint",
                        "relay 与 App 版本不一致：备份、供应商、安装进度等功能可能不可用。",
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.error,
                )
            }
            if (ui.relayAhead) {
                Spacer(Modifier.height(8.dp))
                Text(
                    packText(
                        "settings.relayAheadHint",
                        "relay 比 App 新；建议更新 App（关于 → 检查更新）。不会把 relay 降级。",
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.primary,
                )
            }
        }

        // Background & Keep-alive
        SettingsGroupCard(title = packText("settings.section.background", "后台与保活")) {
            SettingsToggleRow(
                icon = Icons.Default.Lock,
                iconTint = scheme.primary,
                title = packText("settings.keepAlive", "后台保活"),
                subtitle = packText("settings.keepAliveHint", "前台服务，锁屏后保持与 Termux 的连接"),
                checked = ui.keepAlive,
                onCheckedChange = vm::setKeepAlive,
            )
            SettingsInlineDivider()
            SettingsToggleRow(
                icon = Icons.Default.AutoAwesome,
                iconTint = scheme.secondary,
                title = packText("settings.wakeLock", "唤醒锁"),
                subtitle = packText("settings.wakeLockHint", "只在执行任务时让 CPU 不休眠（空闲时自动释放）"),
                checked = ui.wakeLock,
                onCheckedChange = vm::setWakeLock,
            )
            SettingsInlineDivider()
            SettingsActionRow(
                icon = Icons.Default.Build,
                iconTint = if (batteryOk) scheme.tertiary else scheme.error,
                title = packText("settings.battery", "电池优化"),
                subtitle = if (batteryOk) {
                    packText("settings.batteryAllowed", "已允许后台运行")
                } else {
                    packText("settings.batteryMissing", "未加入白名单，系统可能随时清理")
                },
                actionLabel = if (batteryOk) {
                    packText("settings.batteryView", "查看")
                } else {
                    packText("settings.batteryGo", "去设置")
                },
                onClick = vm::openBatterySettings,
            )
            Text(
                packText("settings.termuxWake", "Termux 端的 termux-wake-lock 由 App 在连接时自动获取。"),
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant,
            )
        }

        // Notifications
        SettingsGroupCard(title = packText("settings.section.notifications", "消息通知")) {
            SettingsToggleRow(
                icon = Icons.Default.Info,
                iconTint = scheme.primary,
                title = packText("settings.notifyDone", "回复完成通知"),
                subtitle = packText("settings.notifyDoneHint", "App 在后台时，本轮结束后发一条通知"),
                checked = ui.notifyDone,
                onCheckedChange = { vm.setNotifyPref("notifyDone", it) },
            )
            SettingsInlineDivider()
            SettingsToggleRow(
                icon = Icons.Default.Warning,
                iconTint = scheme.secondary,
                title = packText("settings.notifyAttention", "需要操作 / 消息提醒"),
                subtitle = packText("settings.notifyAttentionHint", "扩展等待确认或选择、扩展发出警告时提醒"),
                checked = ui.notifyAttention,
                onCheckedChange = { vm.setNotifyPref("notifyAttention", it) },
            )
            SettingsInlineDivider()
            SettingsToggleRow(
                icon = Icons.Default.Warning,
                iconTint = scheme.error,
                title = packText("settings.notifyError", "出错提醒"),
                subtitle = packText("settings.notifyErrorHint", "请求失败、连接错误时提醒"),
                checked = ui.notifyError,
                onCheckedChange = { vm.setNotifyPref("notifyError", it) },
            )
            SettingsInlineDivider()
            SettingsToggleRow(
                icon = Icons.Default.AutoAwesome,
                iconTint = scheme.tertiary,
                title = packText("settings.notifyCompacted", "压缩完成通知"),
                subtitle = packText("settings.notifyCompactedHint", "自动压缩结束时静默提醒（默认关闭）"),
                checked = ui.notifyCompacted,
                onCheckedChange = { vm.setNotifyPref("notifyCompacted", it) },
            )
            SettingsInlineDivider()
            SettingsChipRow(
                icon = Icons.Default.Settings,
                iconTint = scheme.primary,
                title = packText("settings.notifySound", "通知提示音"),
                subtitle = packText(
                    "settings.notifySoundHint",
                    "Android 把提示音绑定在渠道上；改这里会换一个同名渠道。更多选项在系统设置里。",
                ),
                value = ui.notifySound,
                options = listOf(
                    "system" to packText("settings.soundSystem", "系统默认"),
                    "silent" to packText("settings.soundSilent", "静音"),
                    "alarm" to packText("settings.soundAlarm", "闹钟"),
                    "ringtone" to packText("settings.soundRingtone", "铃声"),
                ),
                onPick = vm::setNotifySound,
            )
            SettingsPillButton(
                label = packText("settings.notifySettings", "打开系统通知设置…"),
                onClick = vm::openNotificationSettings,
            )
        }

        // Global session utilities
        SettingsGroupCard(title = packText("settings.section.sessionTools", "会话工具")) {
            SettingsActionRow(
                icon = Icons.Default.FolderOpen,
                iconTint = scheme.primary,
                title = packText("settings.archive", "会话归档"),
                subtitle = packText("settings.archiveHint", "归档的会话从列表里移走但不删除，可随时恢复或永久删除"),
                actionLabel = packText("settings.manage", "管理"),
                onClick = onOpenArchive,
            )
            SettingsInlineDivider()
            SettingsActionRow(
                icon = Icons.Default.Delete,
                iconTint = scheme.error,
                title = packText("settings.clearLocal", "清空本地记录"),
                subtitle = packText("settings.clearLocalHint", "只清空当前 App 显示的 transcript，不影响会话文件"),
                actionLabel = packText("settings.clear", "清空"),
                destructive = true,
                onClick = vm::clearLocal,
            )
        }
    }
}

@Composable
internal fun AboutSettingsTab(
    vm: AppViewModel,
    ui: AppUiState,
    appVersion: String,
    updateChecking: Boolean,
    updateStatus: String,
    updateFailed: Boolean,
    onCheckUpdate: () -> Unit,
    onCopyInstallCommand: () -> Unit,
    exportingLog: Boolean,
    logStatus: String,
    logFailed: Boolean,
    onShowLogs: () -> Unit,
    onExportLogs: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val context = LocalContext.current
    val pigCompat = ui.pigCompatVersion.ifBlank { PIG_COMPAT_VERSION }
    val pigInstalled = ui.pigVersion.ifBlank {
        if (ui.connected) packText("settings.pigVersionUnknown", "未检测到") else packText("settings.offline", "离线")
    }
    val pigOutdated = compareVersionNames(ui.pigVersion, pigCompat)?.let { it < 0 } == true

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        // Version Hero Card
        SettingsHeroCard(accentColor = scheme.primary) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BrandAvatar(42.dp, shadow = false)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        packText("settings.appVersion", "Pig Android {version}")
                            .replace("{version}", appVersion.ifBlank { "?" }),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = scheme.onSurface,
                    )
                    Spacer(Modifier.height(2.dp))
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
                    Spacer(Modifier.height(2.dp))
                    Text(
                        packText("settings.pigVersion", "pig 版本 {version} · 适配版本 {compat}")
                            .replace("{version}", pigInstalled)
                            .replace(
                                "{compat}",
                                pigCompat + if (pigOutdated) packText("settings.pigVersionOld", "（建议升级）") else "",
                            ) + if (ui.pigPiVersion.isNotBlank()) {
                            " · " + packText("settings.pigPiVersion", "上游 Pi {version}")
                                .replace("{version}", ui.pigPiVersion)
                        } else {
                            ""
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = if (pigOutdated) scheme.error else scheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SettingsPillButton(
                    label = if (updateChecking) {
                        packText("settings.updateCheckingShort", "检查中…")
                    } else {
                        packText("settings.checkUpdate", "检查更新")
                    },
                    enabled = !updateChecking,
                    filled = true,
                    onClick = onCheckUpdate,
                )
                SettingsPillButton(
                    label = packText("settings.copyInstall", "复制 Termux 更新命令"),
                    onClick = {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        clipboard.setPrimaryClip(ClipData.newPlainText("Pig update", UpdateChecker.INSTALL_COMMAND))
                        onCopyInstallCommand()
                    },
                )
                SettingsPillButton(
                    label = packText("settings.github", "GitHub 发布页"),
                    onClick = {
                        runCatching {
                            context.startActivity(
                                Intent(Intent.ACTION_VIEW, Uri.parse(UpdateChecker.RELEASES_URL))
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                            )
                        }
                    },
                )
            }
            if (updateStatus.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    updateStatus,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (updateFailed) scheme.error else scheme.primary,
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                packText(
                    "settings.updateTermuxHint",
                    "App 检查的是 GitHub 最新 Release；pig / pig-relay 用上面的安装命令在 Termux 里更新，更新后到设置里点「重启 relay」。",
                ),
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant,
            )
        }

        // Diagnostics Logs
        SettingsGroupCard(title = packText("settings.logs", "诊断日志")) {
            SettingsActionRow(
                icon = Icons.Default.Terminal,
                iconTint = scheme.primary,
                title = packText("settings.logsView", "查看"),
                subtitle = packText(
                    "settings.logsHint",
                    "连接、帧、安装结果和错误；导出到 Download/Pig（token 与密钥已打码）",
                ),
                actionLabel = packText("settings.logsView", "查看"),
                onClick = onShowLogs,
            )
            SettingsInlineDivider()
            SettingsActionRow(
                icon = Icons.Default.Download,
                iconTint = scheme.secondary,
                title = packText("settings.logsExport", "导出"),
                subtitle = logStatus.ifBlank {
                    packText("settings.logsExportHint", "导出完整诊断日志以便排查连接或后端问题")
                },
                actionLabel = if (exportingLog) {
                    packText("settings.logsExporting", "导出中…")
                } else {
                    packText("settings.logsExport", "导出")
                },
                enabled = !exportingLog,
                onClick = onExportLogs,
            )
            if (logStatus.isNotBlank() && logFailed) {
                Text(
                    logStatus,
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.error,
                )
            }
        }

        // Environment Info
        SettingsGroupCard(title = packText("settings.section.environment", "当前环境")) {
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
                    .replace("{hash}", ui.uiPackHash.take(8).ifBlank { packText("settings.noPack", "no pack") })
                    .replace("{cwd}", vm.cwd),
                fontFamily = packCodeFont(),
                fontSize = 11.sp,
                color = scheme.onSurfaceVariant.copy(alpha = 0.85f),
            )
            if (ui.sessionId.isNotBlank()) {
                Text(
                    packText("settings.sessionInfo", "会话 {id} · {file}")
                        .replace("{id}", ui.sessionId.take(8))
                        .replace("{file}", ui.sessionFile.substringAfterLast('/')),
                    fontFamily = packCodeFont(),
                    fontSize = 11.sp,
                    color = scheme.onSurfaceVariant.copy(alpha = 0.85f),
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
