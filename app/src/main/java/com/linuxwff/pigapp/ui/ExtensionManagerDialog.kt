package com.linuxwff.pigapp.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.pointer.pointerInput
import com.linuxwff.pigapp.AppUiState
import com.linuxwff.pigapp.AppViewModel
import com.linuxwff.pigapp.ExtensionRow
import com.linuxwff.pigapp.I18n
import kotlinx.coroutines.launch

@Composable
private fun ImportExtensionDialog(
    busy: Boolean,
    onDismiss: () -> Unit,
    onInstallSource: (String) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    var link by remember { mutableStateOf("") }
    PackPageDialog(
        onDismissRequest = onDismiss,
        title = { Text(packText("ext.importLinkTitle", "从链接或路径安装插件")) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    packText(
                        "ext.importHint",
                        "PiG 侧会下载/安装并校验编译，随后自动重新加载。ZIP 或单文件扩展请用插件页的「文件管理器选文件」。",
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                )
                Text(
                    packText("ext.importLinkTitle", "从链接或路径安装"),
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = link,
                    onValueChange = { link = it },
                    enabled = !busy,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = {
                        Text(
                            "git:https://... / npm:@scope/pkg / https://...",
                            style = MaterialTheme.typography.labelSmall,
                        )
                    },
                )
                Text(
                    packText(
                        "ext.importLinkHint",
                        "支持 git:、npm:、https://、ssh://、git@ 链接，或 Termux 里的绝对目录路径。",
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onInstallSource(link) },
                enabled = !busy && link.isNotBlank(),
            ) {
                ButtonText(packText("ext.importLinkAction", "安装链接"))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                ButtonText(packText("dialog.cancel", "取消"))
            }
        },
    )
}

/**
 * Plugin screen: what pig actually loaded, plus the two actions that need the
 * Termux side (toggle a `settings.json` package entry, unregister one). Both are
 * followed by a reload, because pig only rebuilds its tool list on `/reload`.
 */
@Composable
@OptIn(ExperimentalLayoutApi::class)
internal fun ExtensionManagerDialog(
    ui: AppUiState,
    vm: AppViewModel,
    onDismiss: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    var confirmRemove by remember { mutableStateOf<ExtensionRow?>(null) }
    var deleteFiles by remember { mutableStateOf(false) }
    val extGroups = remember(ui.extensions) { pluginGroups(ui.extensions) }
    val extSections = remember(extGroups) {
        buildList {
            val packages = extGroups.filter { it.isPackage }
            if (packages.isNotEmpty()) add("packages" to packages)
            extGroups.filter { !it.isPackage }
                .groupBy { it.primary.kind }
                .forEach { (kind, list) -> add(kind to list) }
        }
    }
    val extLang = LocalLang.current
    val enabled = ui.extensions.count { it.enabled }
    val broken = ui.extensions.filter { it.health.isNotBlank() }
    var showImport by remember { mutableStateOf(false) }
    var page by remember { mutableStateOf("installed") }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(vm::importExtensionFile)
    }
    val dirPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        uri?.let(vm::importExtensionDir)
    }

    LaunchedEffect(ui.marketRemote) {
        if (ui.marketRemote && !ui.marketLoaded && !ui.marketLoading) vm.refreshMarket()
    }

    PackPageDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(ui.uiPack.theme.cornerRadius.dp),
        containerColor = scheme.surface,
        title = { Text(packText("ext.title", "插件")) },
        confirmButton = {
            TextButton(onClick = onDismiss) { ButtonText(packText("dialog.close", "关闭")) }
        },
        dismissButton = {
            TextButton(onClick = vm::reloadExtensions) {
                ButtonText(packText("ext.reload", "重新加载"))
            }
        },
        text = {
            Column(
                Modifier
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(
                        selected = page == "installed",
                        onClick = { page = "installed" },
                        label = { ButtonText(packText("ext.tabInstalled", "已安装")) },
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.weight(1f),
                    )
                    FilterChip(
                        selected = page == "market",
                        onClick = { page = "market" },
                        label = { ButtonText(packText("ext.tabMarket", "插件市场")) },
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.weight(1f),
                    )
                }
                if (page == "installed") {
                Text(
                    if (!ui.extensionsLoaded) {
                        packText("ext.loading", "正在读取…")
                    } else {
                        buildString {
                            append(
                                packText("ext.summary", "{on} 启用 · {off} 停用")
                                    .replace("{on}", enabled.toString())
                                    .replace("{off}", (ui.extensions.size - enabled).toString()),
                            )
                            if (broken.isNotEmpty()) {
                                append(" · ").append(
                                    packText("ext.broken", "{n} 异常")
                                        .replace("{n}", broken.size.toString()),
                                )
                            }
                        }
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = if (broken.isEmpty()) scheme.onSurfaceVariant else scheme.error,
                )
                ui.extensionsError?.let {
                    Text(it, style = MaterialTheme.typography.labelSmall, color = scheme.error)
                }
                if (ui.extImportRemote) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                vm.clearExtensionImportError()
                                filePicker.launch(arrayOf("*/*"))
                            },
                            enabled = !ui.extensionImportBusy,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape((ui.uiPack.theme.cornerRadius / 2).coerceAtLeast(8).dp),
                        ) {
                            Text(
                                packText("ext.importFileManager", "文件管理器选文件"),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        OutlinedButton(
                            onClick = {
                                vm.clearExtensionImportError()
                                dirPicker.launch(null)
                            },
                            enabled = !ui.extensionImportBusy,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape((ui.uiPack.theme.cornerRadius / 2).coerceAtLeast(8).dp),
                        ) {
                            Text(
                                packText("ext.importFolder", "选择文件夹"),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    OutlinedButton(
                        onClick = {
                            vm.clearExtensionImportError()
                            showImport = true
                        },
                        enabled = !ui.extensionImportBusy,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape((ui.uiPack.theme.cornerRadius / 2).coerceAtLeast(8).dp),
                    ) {
                        Text(packText("ext.importLinkButton", "从链接安装（git / npm / https / 路径）"))
                    }
                    Text(
                        packText("ext.importFileHint", "文件支持 .zip 或单文件扩展（.js / .ts / .mjs）；Go/Python 扩展请用文件夹或 ZIP。"),
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant,
                    )
                    if (ui.extensionImportBusy) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 2.dp,
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                ui.extensionImportLabel.ifBlank {
                                    packText("ext.importBusyLabel", "正在导入插件…")
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = scheme.onSurfaceVariant,
                            )
                        }
                    }
                    ui.extensionImportError?.let {
                        Text(
                            it,
                            style = MaterialTheme.typography.labelSmall,
                            color = scheme.error,
                        )
                    }
                } else {
                    Text(
                        packText(
                            "ext.importNeedRelayHint",
                            "需要新版 relay 才能从 App 导入插件：设置 → 连接 → 更新 relay",
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
                HorizontalDivider(color = scheme.outline.copy(alpha = 0.2f))
                Text(
                    packText("ext.safeMode", "安全模式"),
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = ui.safeMode == "all",
                        onClick = { vm.setSafeMode(if (ui.safeMode == "all") "" else "all") },
                        label = { ButtonText(packText("ext.safeAll", "全部扩展")) },
                    )
                    FilterChip(
                        selected = ui.safeMode == "user",
                        onClick = { vm.setSafeMode(if (ui.safeMode == "user") "" else "user") },
                        label = { ButtonText(packText("ext.safeUser", "仅用户扩展")) },
                    )
                }
                Text(
                    packText("ext.safeHint", "切换会重启 pig；生效后可在聊天页顶部退出"),
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                )
                extSections.forEach { (section, sectionGroups) ->
                    HorizontalDivider(color = scheme.outline.copy(alpha = 0.2f))
                    Text(
                        if (section == "packages") packText("ext.sectionPackages", "插件") else section,
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant,
                    )
                    sectionGroups.forEach { group ->
                        val row = group.primary
                        Column(Modifier.fillMaxWidth()) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        group.title,
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (group.rows.size > 1) {
                                        val counts = buildList {
                                            if (group.extensionCount > 0) {
                                                add(
                                                    packText("ext.groupExtCount", "{n} 个扩展")
                                                        .replace("{n}", group.extensionCount.toString()),
                                                )
                                            }
                                            if (group.skillCount > 0) {
                                                add(
                                                    packText("ext.groupSkillCount", "{n} 个技能")
                                                        .replace("{n}", group.skillCount.toString()),
                                                )
                                            }
                                        }.joinToString(" · ")
                                        Text(
                                            counts,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = scheme.primary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    val meta = buildList {
                                        if (row.version.isNotBlank()) add("v" + row.version.trimStart('v'))
                                        if (row.author.isNotBlank()) add(row.author)
                                        if (row.license.isNotBlank()) add(row.license)
                                    }.joinToString(" · ")
                                    if (meta.isNotBlank()) {
                                        Text(
                                            meta,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = scheme.primary,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    val description = if (extLang == I18n.EN) {
                                        row.descriptionEn.ifBlank { row.description }
                                    } else {
                                        row.description
                                    }
                                    if (description.isNotBlank()) {
                                        Text(
                                            description,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = scheme.onSurfaceVariant,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    if (group.rows.size <= 1) {
                                        Text(
                                            row.source,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = scheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                Switch(
                                    checked = group.enabled,
                                    onCheckedChange = { vm.setExtensionEnabled(row, it) },
                                )
                            }
                            if (group.rows.size > 1) {
                                group.rows.forEach { child ->
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            "· ${child.name}",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = scheme.onSurface,
                                            modifier = Modifier.weight(1f),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            if (child.kind == "extensions") {
                                                packText("ext.kindExtension", "扩展")
                                            } else {
                                                packText("ext.kindSkill", "技能")
                                            },
                                            style = MaterialTheme.typography.labelSmall,
                                            color = scheme.onSurfaceVariant,
                                        )
                                        if (!child.enabled) {
                                            Spacer(Modifier.width(6.dp))
                                            Text(
                                                packText("ext.disabledTag", "停用"),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = scheme.error,
                                            )
                                        }
                                    }
                                    if (child.health.isNotBlank()) {
                                        Text(
                                            child.health,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = scheme.error,
                                        )
                                    }
                                }
                                Text(
                                    row.source,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = scheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (row.health.isNotBlank()) {
                                Text(
                                    row.health,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = scheme.error,
                                )
                            }
                            FlowRow {
                                TextButton(onClick = { vm.copyText(row.path) }) {
                                    ButtonText(
                                        packText("ext.copyPath", "复制路径"),
                                        style = MaterialTheme.typography.labelSmall,
                                    )
                                }
                                if (!row.builtin) {
                                    TextButton(onClick = {
                                        deleteFiles = false
                                        confirmRemove = if (group.rows.size > 1) row.copy(name = group.title) else row
                                    }) {
                                        ButtonText(
                                            packText("ext.uninstall", "卸载"),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = scheme.error,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                } else {
                    if (!ui.marketRemote) {
                        Text(
                            packText("ext.marketNeedsRelay", "需要更新 relay 才能使用插件市场"),
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurfaceVariant,
                        )
                    } else {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    packText("ext.marketTitle", "插件市场"),
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    packText("ext.marketSubtitle", "从官方索引安装扩展与技能"),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = scheme.onSurfaceVariant,
                                )
                            }
                            TextButton(
                                onClick = { vm.refreshMarket(force = true) },
                                enabled = !ui.marketLoading,
                            ) {
                                ButtonText(
                                    packText("ext.marketRefresh", "刷新"),
                                    style = MaterialTheme.typography.labelSmall,
                                )
                            }
                        }
                        if (ui.marketLoading && ui.marketPlugins.isEmpty()) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(14.dp),
                                    strokeWidth = 2.dp,
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    packText("ext.marketLoading", "正在获取插件市场…"),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = scheme.onSurfaceVariant,
                                )
                            }
                        }
                        ui.marketError?.let {
                            Text(it, style = MaterialTheme.typography.labelSmall, color = scheme.error)
                        }
                        if (ui.marketLoaded && ui.marketPlugins.isEmpty() && ui.marketError == null) {
                            Text(
                                packText("ext.marketEmpty", "市场里还没有插件"),
                                style = MaterialTheme.typography.labelSmall,
                                color = scheme.onSurfaceVariant,
                            )
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            ui.marketPlugins.forEach { plugin ->
                                val installed = ui.extensions.firstOrNull { row ->
                                    row.kind == "extensions" &&
                                        (row.name.equals(plugin.id, ignoreCase = true) ||
                                            row.name.equals(plugin.name, ignoreCase = true))
                                }
                                val update = installed != null && versionIsNewer(plugin.version, installed.version)
                                val busy = ui.marketBusyPlugin == plugin.id
                                Surface(
                                    shape = RoundedCornerShape(
                                        (ui.uiPack.theme.cornerRadius / 2).coerceAtLeast(10).dp,
                                    ),
                                    color = scheme.surfaceVariant.copy(alpha = 0.35f),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Column(
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Column(
                                                modifier = Modifier.weight(1f),
                                                verticalArrangement = Arrangement.spacedBy(2.dp),
                                            ) {
                                                Text(
                                                    plugin.name,
                                                    style = MaterialTheme.typography.titleSmall,
                                                    fontWeight = FontWeight.SemiBold,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                                val meta = buildList {
                                                    if (plugin.version.isNotBlank()) add("v" + plugin.version.trimStart('v'))
                                                    if (plugin.author.isNotBlank()) add(plugin.author)
                                                    if (plugin.license.isNotBlank()) add(plugin.license)
                                                }.joinToString(" · ")
                                                if (meta.isNotBlank()) {
                                                    Text(
                                                        meta,
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = scheme.primary,
                                                        maxLines = 2,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                }
                                            }
                                            when {
                                                busy -> CircularProgressIndicator(
                                                    modifier = Modifier.size(18.dp),
                                                    strokeWidth = 2.dp,
                                                )
                                                installed == null || update -> OutlinedButton(
                                                    onClick = { vm.installMarketPlugin(plugin) },
                                                    enabled = ui.marketBusyPlugin.isBlank(),
                                                    shape = RoundedCornerShape(8.dp),
                                                ) {
                                                    ButtonText(
                                                        if (update) packText("ext.marketUpdate", "更新")
                                                        else packText("ext.marketInstall", "安装"),
                                                        style = MaterialTheme.typography.labelSmall,
                                                    )
                                                }
                                                else -> Text(
                                                    packText("ext.marketInstalled", "已安装"),
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = scheme.onSurfaceVariant,
                                                )
                                            }
                                        }
                                        val description = if (extLang == I18n.EN) {
                                            plugin.descriptionEn.ifBlank { plugin.description }
                                        } else {
                                            plugin.description
                                        }
                                        if (description.isNotBlank()) {
                                            Text(
                                                description,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = scheme.onSurfaceVariant,
                                                maxLines = 3,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        if (update && installed != null) {
                                            Text(
                                                packText("ext.marketUpdateHint", "已安装 v{v}，可更新")
                                                    .replace("{v}", installed.version.trimStart('v')),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = scheme.primary,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
    )

    if (showImport) {
        ImportExtensionDialog(
            busy = ui.extensionImportBusy,
            onDismiss = { showImport = false },
            onInstallSource = { link ->
                showImport = false
                vm.importExtensionSource(link)
            },
        )
    }

    confirmRemove?.let { row ->
        PackAlertDialog(
            onDismissRequest = { confirmRemove = null },
            shape = RoundedCornerShape(ui.uiPack.theme.cornerRadius.dp),
            containerColor = scheme.surface,
            title = {
                Text(packText("ext.uninstallTitle", "卸载 {name}").replace("{name}", row.name))
            },
            confirmButton = {
                TextButton(onClick = {
                    vm.uninstallExtension(row, deleteFiles)
                    confirmRemove = null
                }) { ButtonText(packText("ext.confirmUninstall", "卸载")) }
            },
            dismissButton = {
                TextButton(onClick = { confirmRemove = null }) {
                    ButtonText(packText("dialog.cancel", "取消"))
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        packText(
                            "ext.uninstallHint",
                            "会从 settings.json 的 packages 里移除；pig 重新加载后不再加载它。",
                        ),
                        style = MaterialTheme.typography.labelSmall,
                    )
                    if (row.deletable) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(
                                checked = deleteFiles,
                                onCheckedChange = { deleteFiles = it },
                            )
                            Text(
                                packText("ext.deleteFiles", "同时删除目录 {path}")
                                    .replace("{path}", row.path),
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                    } else {
                        Text(
                            packText(
                                "ext.keepFiles",
                                "目录不在 ~/.pig/agent/extensions 下：只移除配置，不删文件。",
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = scheme.onSurfaceVariant,
                        )
                    }
                }
            },
        )
    }
}

private fun versionIsNewer(candidate: String, installed: String): Boolean {
    if (installed.isBlank()) return false
    val a = candidate.trim().trimStart('v', 'V').split('.')
    val b = installed.trim().trimStart('v', 'V').split('.')
    for (i in 0 until maxOf(a.size, b.size)) {
        val x = a.getOrNull(i)?.toIntOrNull() ?: 0
        val y = b.getOrNull(i)?.toIntOrNull() ?: 0
        if (x != y) return x > y
    }
    return false
}
