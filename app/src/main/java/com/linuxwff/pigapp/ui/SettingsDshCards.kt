package com.linuxwff.pigapp.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.linuxwff.pigapp.AppUiState
import com.linuxwff.pigapp.AppViewModel
import com.linuxwff.pigapp.DshConfigState
import com.linuxwff.pigapp.DshEngineParams
import com.linuxwff.pigapp.DshMcpServerInfo
import com.linuxwff.pigapp.DshPigProviderOption
import com.linuxwff.pigapp.DshProviderInfo

private enum class DshSubSheet {
    PROVIDERS,
    PLUGINS,
    MCP,
    ENGINE,
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DshSettingsSection(
    vm: AppViewModel,
    ui: AppUiState,
    available: Boolean,
) {
    val cfg = ui.dshConfig
    val busy = ui.dshConfigBusy
    val connected = ui.connected
    val scheme = MaterialTheme.colorScheme

    var activeSheet by remember { mutableStateOf<DshSubSheet?>(null) }
    var editingProvider by remember { mutableStateOf<DshProviderInfo?>(null) }
    var addingProvider by remember { mutableStateOf(false) }
    var showPigImportDialog by remember { mutableStateOf(false) }
    var showDefaultModelDialog by remember { mutableStateOf(false) }
    var showInstallPluginDialog by remember { mutableStateOf(false) }
    var editingMcp by remember { mutableStateOf<DshMcpServerInfo?>(null) }
    var addingMcp by remember { mutableStateOf(false) }
    var showImportMcpJsonDialog by remember { mutableStateOf(false) }
    var showReinstallConfirm by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        // 1. Compact DSH Environment, Install & Profile Card
        DshEnvironmentCard(
            cfg = cfg,
            busy = busy,
            error = ui.dshConfigError,
            connected = connected,
            available = available,
            onRefresh = vm::requestDshConfig,
            onInstall = vm::installDsh,
            onUpdate = vm::updateDsh,
            onRequestReinstall = { showReinstallConfirm = true },
            onSyncFromWeb = vm::syncDshFromWeb,
            onSyncToWeb = vm::syncDshToWeb,
        )

        // 2. Clean dsh-Go style Hub Card: 4 navigation rows opening spacious sub-sheets
        SettingsGroupCard(title = packText("backend.dshHubTitle", "DSH 配置中心")) {
            val providerSummary = when {
                cfg == null -> "管理自定义供应商、模型拉取与默认模型"
                cfg.providers.isEmpty() -> "未配置自定义供应商（可添加或从 PiG 一键导入）"
                else -> buildString {
                    append(cfg.providers.joinToString("、") { it.displayName.ifBlank { it.id } })
                    if (cfg.defaultModel.isNotBlank()) {
                        append(" · 默认 ")
                        append(cfg.defaultModel)
                    }
                }
            }
            SettingsNavRow(
                icon = Icons.Default.Star,
                iconTint = scheme.primary,
                title = "模型供应商与默认模型",
                subtitle = providerSummary,
                badge = cfg?.let { "${it.providers.size} 渠道" }.orEmpty(),
                enabled = connected,
                onClick = { activeSheet = DshSubSheet.PROVIDERS },
            )
            SettingsInlineDivider()

            val enabledPlugins = cfg?.plugins?.count { it.enabledInAcp } ?: 0
            val totalPlugins = cfg?.plugins?.size ?: 0
            val pluginSummary = when {
                cfg == null -> "管理本地与 npm 插件的启用状态"
                totalPlugins == 0 -> "未安装自定义插件，点击安装或同步"
                else -> cfg.plugins.joinToString("、") { it.name }
            }
            SettingsNavRow(
                icon = Icons.Default.Build,
                iconTint = scheme.secondary,
                title = "插件管理",
                subtitle = pluginSummary,
                badge = if (cfg != null) "$enabledPlugins/$totalPlugins" else "",
                enabled = connected,
                onClick = { activeSheet = DshSubSheet.PLUGINS },
            )
            SettingsInlineDivider()

            val mcpCount = cfg?.mcpServers?.size ?: 0
            val mcpSummary = when {
                cfg == null -> "管理 HTTP 与 stdio MCP 工具服务"
                mcpCount == 0 -> "尚未配置 MCP 服务器（支持 JSON 一键导入）"
                else -> cfg.mcpServers.joinToString("、") { it.name }
            }
            SettingsNavRow(
                icon = Icons.Default.Code,
                iconTint = scheme.tertiary,
                title = "MCP 服务器",
                subtitle = mcpSummary,
                badge = if (cfg != null) "$mcpCount 个" else "",
                enabled = connected,
                onClick = { activeSheet = DshSubSheet.MCP },
            )
            SettingsInlineDivider()

            val ep = cfg?.engineParams ?: DshEngineParams()
            SettingsNavRow(
                icon = Icons.Default.Settings,
                iconTint = scheme.primary,
                title = "引擎参数与全局指令",
                subtitle = "子代理 ${ep.subagentMaxDepth} 层 · 并行 ${ep.maxParallelToolCalls} · Shell ${ep.shellTimeoutMs / 1000}s" +
                    if (!cfg?.agentsMd.isNullOrBlank()) " · 已配 AGENTS.md" else "",
                enabled = connected,
                onClick = { activeSheet = DshSubSheet.ENGINE },
            )
        }
    }

    // ── Secondary Sub-Sheets ──────────────────────────────────────────────────

    when (activeSheet) {
        DshSubSheet.PROVIDERS -> DshProvidersSubSheet(
            cfg = cfg,
            busy = busy,
            connected = connected,
            onDismiss = { activeSheet = null },
            onAdd = { addingProvider = true },
            onEdit = { editingProvider = it },
            onDelete = { vm.deleteDshProvider(it.id, syncWeb = true) },
            onImportFromPig = { showPigImportDialog = true },
            onEditDefault = { showDefaultModelDialog = true },
        )

        DshSubSheet.PLUGINS -> DshPluginsSubSheet(
            cfg = cfg,
            busy = busy,
            connected = connected,
            onDismiss = { activeSheet = null },
            onTogglePlugin = { name, enabled -> vm.toggleDshPlugin(name, enabled, syncWeb = true) },
            onRemovePlugin = { name -> vm.removeDshPlugin(name, syncWeb = true) },
            onInstallPlugin = { showInstallPluginDialog = true },
        )

        DshSubSheet.MCP -> DshMcpSubSheet(
            cfg = cfg,
            busy = busy,
            connected = connected,
            onDismiss = { activeSheet = null },
            onAddMcp = { addingMcp = true },
            onEditMcp = { editingMcp = it },
            onDeleteMcp = { vm.deleteDshMcpServer(it.name, syncWeb = true) },
            onImportMcpJson = { showImportMcpJsonDialog = true },
        )

        DshSubSheet.ENGINE -> DshEngineSubSheet(
            cfg = cfg,
            busy = busy,
            connected = connected,
            onDismiss = { activeSheet = null },
            onSaveParams = { depth, parallel, timeoutMs, search, syncWeb ->
                vm.saveDshEngineParams(depth, parallel, timeoutMs, search, syncWeb)
            },
            onSaveAgentsMd = vm::saveDshAgentsMd,
        )

        null -> Unit
    }

    // ── Editor Dialogs ────────────────────────────────────────────────────────

    if (addingProvider || editingProvider != null) {
        DshProviderEditorDialog(
            initial = editingProvider,
            fetchedModels = ui.dshFetchedModels,
            fetchedModelsEpoch = ui.dshFetchedModelsEpoch,
            busy = busy,
            onFetchModels = vm::fetchDshProviderModels,
            onSave = { id, name, api, url, keyEnv, key, models, syncWeb ->
                vm.saveDshProvider(id, name, api, url, keyEnv, key, models, syncWeb)
                addingProvider = false
                editingProvider = null
            },
            onDismiss = {
                addingProvider = false
                editingProvider = null
            },
        )
    }

    if (showPigImportDialog && cfg != null) {
        DshImportPigProviderDialog(
            pigProviders = cfg.pigProviders,
            onImport = { pid, syncWeb ->
                vm.importDshFromPig(pid, syncWeb)
                showPigImportDialog = false
            },
            onDismiss = { showPigImportDialog = false },
        )
    }

    if (showDefaultModelDialog && cfg != null) {
        DshDefaultModelDialog(
            cfg = cfg,
            onSave = { provider, model, reasoning, syncWeb ->
                vm.setDshDefaultModel(provider, model, reasoning, syncWeb)
                showDefaultModelDialog = false
            },
            onDismiss = { showDefaultModelDialog = false },
        )
    }

    if (showInstallPluginDialog) {
        DshInstallPluginDialog(
            onInstall = { spec ->
                vm.installDshPlugin(spec)
                showInstallPluginDialog = false
            },
            onDismiss = { showInstallPluginDialog = false },
        )
    }

    if (addingMcp || editingMcp != null) {
        DshMcpEditorDialog(
            initial = editingMcp,
            onSave = { name, transport, url, command, args, enabled, syncWeb ->
                vm.saveDshMcpServer(name, transport, url, command, args, enabled, syncWeb)
                addingMcp = false
                editingMcp = null
            },
            onDismiss = {
                addingMcp = false
                editingMcp = null
            },
        )
    }

    if (showImportMcpJsonDialog) {
        DshImportMcpJsonDialog(
            onImport = { raw, syncWeb ->
                vm.importDshMcpJson(raw, syncWeb)
                showImportMcpJsonDialog = false
            },
            onDismiss = { showImportMcpJsonDialog = false },
        )
    }

    if (showReinstallConfirm) {
        AlertDialog(
            onDismissRequest = { showReinstallConfirm = false },
            title = { Text("全新重装 DSH？") },
            text = {
                Text("将清空 ~/opt/dsh-termux 并从官方 npm 重新拉取最新版 @deepseek-ai/dsh，自动叠加 GitHub Android ARM64 预编译依赖并验证 ACP 握手（~/.dsh 配置与已保存的 API Key 环境变量会保留）。")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showReinstallConfirm = false
                        vm.reinstallDsh()
                    },
                ) { Text("确认重装") }
            },
            dismissButton = {
                TextButton(onClick = { showReinstallConfirm = false }) { Text("取消") }
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DshEnvironmentCard(
    cfg: DshConfigState?,
    busy: Boolean,
    error: String?,
    connected: Boolean,
    available: Boolean,
    onRefresh: () -> Unit,
    onInstall: () -> Unit,
    onUpdate: () -> Unit,
    onRequestReinstall: () -> Unit,
    onSyncFromWeb: () -> Unit,
    onSyncToWeb: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val installed = cfg?.installed ?: available
    var showSteps by remember(cfg?.initSteps) { mutableStateOf(!cfg?.initSteps.isNullOrEmpty()) }

    SettingsGroupCard(title = packText("backend.dshEnvTitle", "DSH 安装与环境")) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SettingsIconBadge(icon = Icons.Default.Terminal, tint = scheme.secondary, size = 32.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    when {
                        busy -> "正在执行 DSH 安装 / 配置操作…"
                        cfg == null -> if (available) "读取 DSH 环境中…" else "尚未安装 DSH"
                        !cfg.installed -> "尚未安装 DSH（支持一键安装）"
                        cfg.profilesInSync -> "DSH 环境就绪"
                        else -> "DSH 就绪 · ACP / Web 配置待同步"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = scheme.onSurface,
                )
                Text(
                    if (cfg != null && cfg.installed) {
                        "官方 npm 本体 + GitHub ARM64 预编译依赖"
                    } else {
                        "本体从 npm 官方源拉取，原生依赖免编译自动安装"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            SettingsPillButton(
                label = if (busy) "处理中…" else "检测",
                enabled = connected && !busy,
                filled = false,
                onClick = onRefresh,
            )
        }

        if (cfg != null) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (cfg.nodeVersion.isNotBlank()) {
                    SettingsStatusPill(label = "Node ${cfg.nodeVersion}", color = scheme.tertiary)
                }
                if (cfg.version.isNotBlank()) {
                    SettingsStatusPill(label = "DSH v${cfg.version}", color = scheme.secondary)
                } else {
                    SettingsStatusPill(label = "未安装", color = scheme.error)
                }
                if (cfg.installed && cfg.webProviderCount > 0) {
                    SettingsStatusPill(
                        label = if (cfg.profilesInSync) "✓ Web/ACP 同步" else "⚠ Web/ACP 差异",
                        color = if (cfg.profilesInSync) scheme.tertiary else scheme.error,
                    )
                }
            }
        }

        if (cfg != null && cfg.initSteps.isNotEmpty() && showSteps) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(scheme.surfaceVariant.copy(alpha = 0.35f))
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        "执行日志",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = scheme.onSurface,
                    )
                    TextButton(onClick = { showSteps = false }) { Text("收起") }
                }
                cfg.initSteps.forEach { step ->
                    Text(
                        step,
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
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
                Icon(Icons.Default.Warning, null, Modifier.size(15.dp), tint = scheme.error)
                Spacer(Modifier.width(8.dp))
                Text(error, style = MaterialTheme.typography.labelSmall, color = scheme.error)
            }
        }

        SettingsInlineDivider()
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (!installed) {
                SettingsPillButton(
                    label = "一键安装并初始化 DSH",
                    enabled = connected && !busy,
                    filled = true,
                    onClick = onInstall,
                )
            } else {
                SettingsPillButton(
                    label = "更新 DSH",
                    enabled = connected && !busy,
                    filled = false,
                    onClick = onUpdate,
                )
                SettingsPillButton(
                    label = "全新重装",
                    enabled = connected && !busy,
                    filled = false,
                    onClick = onRequestReinstall,
                )
                if (cfg != null && cfg.webProviderCount > 0) {
                    SettingsPillButton(
                        label = "从 Web 同步",
                        enabled = connected && !busy,
                        filled = !cfg.profilesInSync,
                        onClick = onSyncFromWeb,
                    )
                }
                SettingsPillButton(
                    label = "同步到 Web",
                    enabled = connected && !busy,
                    filled = false,
                    onClick = onSyncToWeb,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DshProvidersSubSheet(
    cfg: DshConfigState?,
    busy: Boolean,
    connected: Boolean,
    onDismiss: () -> Unit,
    onAdd: () -> Unit,
    onEdit: (DshProviderInfo) -> Unit,
    onDelete: (DshProviderInfo) -> Unit,
    onImportFromPig: () -> Unit,
    onEditDefault: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val providers = cfg?.providers.orEmpty()
    SettingsSubSheetDialog(
        title = "DSH 模型供应商",
        subtitle = "${providers.size} 个自定义渠道 · 写入 ~/.dsh/profiles/acp",
        onDismiss = onDismiss,
        headerAction = {
            SettingsPillButton(
                label = "+ 添加",
                enabled = connected && !busy,
                filled = true,
                onClick = onAdd,
            )
        },
    ) {
        SettingsGroupCard(title = "新对话默认模型") {
            SettingsActionRow(
                icon = Icons.Default.Star,
                iconTint = scheme.primary,
                title = if (cfg != null && cfg.defaultModel.isNotBlank()) cfg.defaultModel else "DSH 内置默认",
                subtitle = if (cfg != null && cfg.defaultModel.isNotBlank()) {
                    val p = cfg.defaultProvider.ifBlank { "default" }
                    val r = cfg.defaultReasoning.ifBlank { "high" }
                    "供应商: $p · 思考强度: $r"
                } else {
                    "deepseek-official / deepseek-v4-flash"
                },
                actionLabel = "修改",
                enabled = connected && !busy && cfg != null,
                onClick = onEditDefault,
            )
        }

        SettingsGroupCard(title = "已配置供应商 (${providers.size})") {
            if (providers.isEmpty()) {
                Text(
                    "还没有自定义供应商。可点右上角「+ 添加」手动填写，或直接从 PiG 一键导入现有渠道。",
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                )
            } else {
                providers.forEachIndexed { idx, p ->
                    if (idx > 0) SettingsInlineDivider()
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                                itemVerticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    p.displayName.ifBlank { p.id },
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = scheme.onSurface,
                                )
                                SettingsStatusPill(label = "${p.models.size} 模型", color = scheme.secondary)
                                SettingsStatusPill(
                                    label = if (p.hasApiKey) "Key 就绪" else "未配 Key",
                                    color = if (p.hasApiKey) scheme.tertiary else scheme.error,
                                )
                            }
                            Spacer(Modifier.height(3.dp))
                            Text(
                                "${p.api} · ${p.baseUrl}",
                                fontFamily = packCodeFont(),
                                fontSize = 11.sp,
                                color = scheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        IconButton(onClick = { onEdit(p) }, enabled = connected && !busy) {
                            Icon(Icons.Default.Edit, "编辑", Modifier.size(18.dp), tint = scheme.primary)
                        }
                        IconButton(onClick = { onDelete(p) }, enabled = connected && !busy) {
                            Icon(Icons.Default.Delete, "删除", Modifier.size(18.dp), tint = scheme.error)
                        }
                    }
                }
            }

            if (cfg != null && cfg.pigProviders.isNotEmpty()) {
                SettingsInlineDivider()
                SettingsActionRow(
                    icon = Icons.Default.Terminal,
                    iconTint = scheme.tertiary,
                    title = "从 PiG 一键导入供应商",
                    subtitle = "发现 ${cfg.pigProviders.size} 个 PiG 供应商（${cfg.pigProviders.joinToString("、") { it.id }}）",
                    actionLabel = "导入",
                    enabled = connected && !busy,
                    onClick = onImportFromPig,
                )
            }
        }
    }
}

@Composable
private fun DshPluginsSubSheet(
    cfg: DshConfigState?,
    busy: Boolean,
    connected: Boolean,
    onDismiss: () -> Unit,
    onTogglePlugin: (String, Boolean) -> Unit,
    onRemovePlugin: (String) -> Unit,
    onInstallPlugin: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val plugins = cfg?.plugins.orEmpty()
    SettingsSubSheetDialog(
        title = "DSH 插件管理",
        subtitle = "已启用 ${plugins.count { it.enabledInAcp }} / 共 ${plugins.size} 个插件",
        onDismiss = onDismiss,
        headerAction = {
            SettingsPillButton(
                label = "+ 安装",
                enabled = connected && !busy,
                filled = true,
                onClick = onInstallPlugin,
            )
        },
    ) {
        SettingsGroupCard(title = "已发现插件") {
            if (plugins.isEmpty()) {
                Text(
                    "~/.dsh/plugins 为空，且 ACP Profile 未安装自定义插件。可点右上角「+ 安装」通过 npm 包名或本地路径添加。",
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                )
            } else {
                plugins.forEachIndexed { idx, pl ->
                    if (idx > 0) SettingsInlineDivider()
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    pl.name,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                    color = scheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Spacer(Modifier.width(6.dp))
                                SettingsStatusPill(
                                    label = if (pl.source == "local") "本地" else "npm",
                                    color = scheme.secondary,
                                )
                                if (pl.enabledInWeb) {
                                    Spacer(Modifier.width(4.dp))
                                    SettingsStatusPill(label = "Web", color = scheme.tertiary)
                                }
                            }
                            if (pl.version.isNotBlank()) {
                                Text(
                                    pl.version,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = scheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        Switch(
                            checked = pl.enabledInAcp,
                            enabled = connected && !busy,
                            onCheckedChange = { onTogglePlugin(pl.name, it) },
                        )
                        IconButton(onClick = { onRemovePlugin(pl.name) }, enabled = connected && !busy) {
                            Icon(Icons.Default.Delete, "移除", Modifier.size(18.dp), tint = scheme.error)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DshMcpSubSheet(
    cfg: DshConfigState?,
    busy: Boolean,
    connected: Boolean,
    onDismiss: () -> Unit,
    onAddMcp: () -> Unit,
    onEditMcp: (DshMcpServerInfo) -> Unit,
    onDeleteMcp: (DshMcpServerInfo) -> Unit,
    onImportMcpJson: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val servers = cfg?.mcpServers.orEmpty()
    SettingsSubSheetDialog(
        title = "DSH MCP 服务器",
        subtitle = "已配置 ${servers.size} 个 MCP（mcp-manager.servers）",
        onDismiss = onDismiss,
        headerAction = {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                SettingsPillButton(
                    label = "导入 JSON",
                    enabled = connected && !busy,
                    filled = false,
                    onClick = onImportMcpJson,
                )
                SettingsPillButton(
                    label = "+ 添加",
                    enabled = connected && !busy,
                    filled = true,
                    onClick = onAddMcp,
                )
            }
        },
    ) {
        SettingsGroupCard(title = "MCP 列表") {
            if (servers.isEmpty()) {
                Text(
                    "尚未配置 MCP 服务器。支持 streamable-http 与 stdio 类型，也可直接点右上角「导入 JSON」粘贴标准 mcpServers 配置。",
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                )
            } else {
                servers.forEachIndexed { idx, s ->
                    if (idx > 0) SettingsInlineDivider()
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    s.name,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                    color = scheme.onSurface,
                                )
                                Spacer(Modifier.width(6.dp))
                                SettingsStatusPill(
                                    label = if (s.transport == "streamable-http") "HTTP" else "stdio",
                                    color = scheme.primary,
                                )
                                if (!s.enabled) {
                                    Spacer(Modifier.width(4.dp))
                                    SettingsStatusPill(label = "已禁用", color = scheme.error)
                                }
                            }
                            Text(
                                if (s.transport == "streamable-http") s.url else "${s.command} ${s.args.joinToString(" ")}".trim(),
                                fontFamily = packCodeFont(),
                                fontSize = 11.sp,
                                color = scheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        IconButton(onClick = { onEditMcp(s) }, enabled = connected && !busy) {
                            Icon(Icons.Default.Edit, "编辑", Modifier.size(18.dp), tint = scheme.primary)
                        }
                        IconButton(onClick = { onDeleteMcp(s) }, enabled = connected && !busy) {
                            Icon(Icons.Default.Delete, "删除", Modifier.size(18.dp), tint = scheme.error)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DshEngineSubSheet(
    cfg: DshConfigState?,
    busy: Boolean,
    connected: Boolean,
    onDismiss: () -> Unit,
    onSaveParams: (depth: Int, parallel: Int, timeoutMs: Int, searchProvider: String, syncWeb: Boolean) -> Unit,
    onSaveAgentsMd: (String) -> Unit,
) {
    val initial = cfg?.engineParams ?: DshEngineParams()
    var depthText by remember(initial) { mutableStateOf(initial.subagentMaxDepth.toString()) }
    var parallelText by remember(initial) { mutableStateOf(initial.maxParallelToolCalls.toString()) }
    var timeoutSecText by remember(initial) { mutableStateOf((initial.shellTimeoutMs / 1000).coerceAtLeast(5).toString()) }
    var searchProvider by remember(initial) { mutableStateOf(initial.searchProvider) }
    var syncWeb by remember { mutableStateOf(true) }
    var agentsMd by remember(cfg?.agentsMd) { mutableStateOf(cfg?.agentsMd.orEmpty()) }

    SettingsSubSheetDialog(
        title = "DSH 引擎参数与全局指令",
        subtitle = "运行上限配置与 ~/.dsh/AGENTS.md",
        onDismiss = onDismiss,
    ) {
        SettingsGroupCard(title = "引擎运行参数") {
            OutlinedTextField(
                value = depthText,
                onValueChange = { depthText = it.filter { ch -> ch.isDigit() } },
                label = { Text("子代理最大递归深度（subagent.maxDepth）") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = parallelText,
                onValueChange = { parallelText = it.filter { ch -> ch.isDigit() } },
                label = { Text("最大并行工具数（agent-loop.maxParallelToolCalls）") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = timeoutSecText,
                onValueChange = { timeoutSecText = it.filter { ch -> ch.isDigit() } },
                label = { Text("Shell 命令超时（秒，bash-sandbox.timeoutMs）") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = searchProvider,
                onValueChange = { searchProvider = it },
                label = { Text("联网搜索源（web.searchProvider，留空默认）") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("同时同步到 Web Profile", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                Switch(checked = syncWeb, onCheckedChange = { syncWeb = it })
            }
            SettingsPillButton(
                label = if (busy) "保存中…" else "保存引擎参数",
                enabled = connected && !busy,
                filled = true,
                onClick = {
                    val d = depthText.toIntOrNull()?.coerceIn(0, 10) ?: 2
                    val p = parallelText.toIntOrNull()?.coerceIn(1, 32) ?: 8
                    val ms = (timeoutSecText.toIntOrNull()?.coerceIn(5, 600) ?: 60) * 1000
                    onSaveParams(d, p, ms, searchProvider, syncWeb)
                },
            )
        }

        SettingsGroupCard(title = "全局指令（~/.dsh/AGENTS.md）") {
            OutlinedTextField(
                value = agentsMd,
                onValueChange = { agentsMd = it },
                minLines = 6,
                maxLines = 14,
                placeholder = { Text("输入希望 DSH 始终遵守的全局中文规则、代码规范或回复偏好…") },
                modifier = Modifier.fillMaxWidth(),
            )
            SettingsPillButton(
                label = if (busy) "保存中…" else "保存 AGENTS.md",
                enabled = connected && !busy,
                filled = true,
                onClick = { onSaveAgentsMd(agentsMd) },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DshProviderEditorDialog(
    initial: DshProviderInfo?,
    fetchedModels: List<String>,
    fetchedModelsEpoch: Int,
    busy: Boolean,
    onFetchModels: (baseUrl: String, apiKey: String, apiKeyEnv: String) -> Unit,
    onSave: (
        id: String,
        displayName: String,
        api: String,
        baseUrl: String,
        apiKeyEnv: String,
        apiKey: String,
        models: List<String>,
        syncWeb: Boolean,
    ) -> Unit,
    onDismiss: () -> Unit,
) {
    var id by remember(initial) { mutableStateOf(initial?.id.orEmpty()) }
    var displayName by remember(initial) { mutableStateOf(initial?.displayName.orEmpty()) }
    var api by remember(initial) { mutableStateOf(initial?.api?.ifBlank { "openai-completions" } ?: "openai-completions") }
    var baseUrl by remember(initial) { mutableStateOf(initial?.baseUrl.orEmpty()) }
    var apiKeyEnv by remember(initial) { mutableStateOf(initial?.apiKeyEnv.orEmpty()) }
    var apiKey by remember(initial) { mutableStateOf("") }
    var modelsText by remember(initial) { mutableStateOf(initial?.models?.joinToString("\n").orEmpty()) }
    var syncWeb by remember { mutableStateOf(true) }
    var handledEpoch by remember { mutableStateOf(fetchedModelsEpoch) }

    LaunchedEffect(fetchedModelsEpoch) {
        if (fetchedModelsEpoch > handledEpoch && fetchedModels.isNotEmpty()) {
            handledEpoch = fetchedModelsEpoch
            modelsText = fetchedModels.joinToString("\n")
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "添加 DSH 供应商" else "编辑供应商：${initial.id}") },
        text = {
            Column(
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = id,
                    onValueChange = { id = it },
                    enabled = initial == null,
                    label = { Text("供应商 ID（如 eu / deepseek）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = displayName,
                    onValueChange = { displayName = it },
                    label = { Text("显示名称（可选）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    listOf("openai-completions", "openai-responses", "anthropic-messages").forEach { opt ->
                        SettingsPillButton(
                            label = opt,
                            filled = api == opt,
                            onClick = { api = opt },
                        )
                    }
                }
                OutlinedTextField(
                    value = baseUrl,
                    onValueChange = { baseUrl = it },
                    label = { Text("Base URL（如 https://.../v1）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = apiKeyEnv,
                    onValueChange = { apiKeyEnv = it },
                    label = { Text("环境变量名（如 EU_API_KEY，留空自动生成）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it },
                    label = {
                        Text(
                            if (initial?.hasApiKey == true) "API Key（留空保持不变）" else "API Key",
                        )
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("模型列表（每行一个模型 ID）", style = MaterialTheme.typography.labelSmall)
                    SettingsPillButton(
                        label = if (busy) "拉取中…" else "拉取模型",
                        enabled = !busy && baseUrl.isNotBlank(),
                        filled = false,
                        onClick = { onFetchModels(baseUrl, apiKey, apiKeyEnv) },
                    )
                }
                OutlinedTextField(
                    value = modelsText,
                    onValueChange = { modelsText = it },
                    minLines = 4,
                    maxLines = 8,
                    placeholder = { Text("deepseek-v4.1-flash\ngpt-5.4") },
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("同时同步到 Web Profile", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    Switch(checked = syncWeb, onCheckedChange = { syncWeb = it })
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = id.isNotBlank() && baseUrl.isNotBlank(),
                onClick = {
                    val models = modelsText.lines().map { it.trim() }.filter { it.isNotEmpty() }
                    onSave(id, displayName.ifBlank { id }, api, baseUrl, apiKeyEnv, apiKey, models, syncWeb)
                },
            ) {
                Text("保存")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

@Composable
private fun DshImportPigProviderDialog(
    pigProviders: List<DshPigProviderOption>,
    onImport: (providerId: String, syncWeb: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    var syncWeb by remember { mutableStateOf(true) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("从 PiG 导入供应商到 DSH") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "读取 ~/.pig/agent/custom-endpoints.json，自动写入 DSH ACP Profile（并写入 API Key）：",
                    style = MaterialTheme.typography.labelSmall,
                )
                pigProviders.forEach { p ->
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(p.id, fontWeight = FontWeight.SemiBold)
                            Text(
                                "${p.baseUrl} (${p.modelCount} 模型)",
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        SettingsPillButton(
                            label = "导入",
                            filled = false,
                            onClick = { onImport(p.id, syncWeb) },
                        )
                    }
                }
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("同时同步到 Web Profile", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    Switch(checked = syncWeb, onCheckedChange = { syncWeb = it })
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onImport("", syncWeb) }) { Text("全部导入") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
        },
    )
}

@Composable
private fun DshDefaultModelDialog(
    cfg: DshConfigState,
    onSave: (provider: String, model: String, reasoning: String, syncWeb: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    var provider by remember { mutableStateOf(cfg.defaultProvider) }
    var model by remember { mutableStateOf(cfg.defaultModel) }
    var reasoning by remember { mutableStateOf(cfg.defaultReasoning.ifBlank { "high" }) }
    var syncWeb by remember { mutableStateOf(true) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("DSH 默认模型设置") },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = provider,
                    onValueChange = { provider = it },
                    label = { Text("供应商 ID（如 eu / deepseek-official）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = model,
                    onValueChange = { model = it },
                    label = { Text("模型 ID") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text("思考强度", style = MaterialTheme.typography.labelSmall)
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    listOf("off", "low", "high", "max").forEach { lv ->
                        SettingsPillButton(
                            label = lv,
                            filled = reasoning == lv,
                            onClick = { reasoning = lv },
                        )
                    }
                }
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("同时同步到 Web Profile", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    Switch(checked = syncWeb, onCheckedChange = { syncWeb = it })
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = model.isNotBlank(),
                onClick = { onSave(provider, model, reasoning, syncWeb) },
            ) { Text("保存") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

@Composable
private fun DshInstallPluginDialog(
    onInstall: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var spec by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("安装 DSH 插件") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "调用 dsh plugin --profile acp add 安装 npm 包或本地插件目录 / .tgz 归档：",
                    style = MaterialTheme.typography.labelSmall,
                )
                OutlinedTextField(
                    value = spec,
                    onValueChange = { spec = it },
                    label = { Text("包名或路径") },
                    placeholder = { Text("@scope/plugin 或 /path/to/plugin") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(enabled = spec.isNotBlank(), onClick = { onInstall(spec) }) { Text("安装") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

@Composable
private fun DshMcpEditorDialog(
    initial: DshMcpServerInfo?,
    onSave: (
        name: String,
        transport: String,
        url: String,
        command: String,
        args: List<String>,
        enabled: Boolean,
        syncWeb: Boolean,
    ) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by remember(initial) { mutableStateOf(initial?.name.orEmpty()) }
    var transport by remember(initial) { mutableStateOf(initial?.transport?.ifBlank { "streamable-http" } ?: "streamable-http") }
    var url by remember(initial) { mutableStateOf(initial?.url.orEmpty()) }
    var command by remember(initial) { mutableStateOf(initial?.command.orEmpty()) }
    var argsText by remember(initial) { mutableStateOf(initial?.args?.joinToString(" ").orEmpty()) }
    var enabled by remember(initial) { mutableStateOf(initial?.enabled ?: true) }
    var syncWeb by remember { mutableStateOf(true) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "添加 MCP 服务器" else "编辑 MCP：${initial.name}") },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    enabled = initial == null,
                    label = { Text("名称（字母/数字/-/_）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    SettingsPillButton(
                        label = "HTTP (streamable-http)",
                        filled = transport == "streamable-http",
                        onClick = { transport = "streamable-http" },
                    )
                    SettingsPillButton(
                        label = "stdio",
                        filled = transport == "stdio",
                        onClick = { transport = "stdio" },
                    )
                }
                if (transport == "streamable-http") {
                    OutlinedTextField(
                        value = url,
                        onValueChange = { url = it },
                        label = { Text("Server URL") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    OutlinedTextField(
                        value = command,
                        onValueChange = { command = it },
                        label = { Text("Command（如 npx）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = argsText,
                        onValueChange = { argsText = it },
                        label = { Text("参数（空格分隔）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("启用此服务器", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    Switch(checked = enabled, onCheckedChange = { enabled = it })
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("同时同步到 Web Profile", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    Switch(checked = syncWeb, onCheckedChange = { syncWeb = it })
                }
            }
        },
        confirmButton = {
            val valid = name.isNotBlank() && if (transport == "streamable-http") url.isNotBlank() else command.isNotBlank()
            TextButton(
                enabled = valid,
                onClick = {
                    val args = argsText.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
                    onSave(name, transport, url, command, args, enabled, syncWeb)
                },
            ) { Text("保存") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

@Composable
private fun DshImportMcpJsonDialog(
    onImport: (String, Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    var rawJson by remember { mutableStateOf("") }
    var syncWeb by remember { mutableStateOf(true) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("粘贴 JSON 导入 MCP") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = rawJson,
                    onValueChange = { rawJson = it },
                    minLines = 5,
                    maxLines = 10,
                    placeholder = { Text("{\"mcpServers\": {\"docs\": {\"url\": \"https://example.com/mcp\"}}}") },
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("同时同步到 Web Profile", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    Switch(checked = syncWeb, onCheckedChange = { syncWeb = it })
                }
            }
        },
        confirmButton = {
            TextButton(enabled = rawJson.isNotBlank(), onClick = { onImport(rawJson, syncWeb) }) { Text("导入") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}
