package com.linuxwff.pigapp.ui

import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Create
import androidx.compose.material.icons.filled.Lock
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.pointer.pointerInput
import com.linuxwff.pigapp.AppUiState
import com.linuxwff.pigapp.AppViewModel
import com.linuxwff.pigapp.LocalPackInfo
import com.linuxwff.pigapp.NavItem
import com.linuxwff.pigapp.SessionInfo
import com.linuxwff.pigapp.UiSkin
import kotlinx.coroutines.launch

/** Built-in nav labels the relay's pack ships; a custom label stays as written. */
private fun builtinNavLabel(id: String): String? = when (id) {
    "providers" -> "模型供应商"
    else -> null
}

/** Localise a pack nav entry: known ids follow the interface language. */
@Composable
internal fun packNavLabel(item: NavItem): String {
    val builtin = builtinNavLabel(item.id)
    return if (item.label.isBlank() || item.label == builtin) {
        packText("nav.${item.id}", builtin ?: item.label)
    } else {
        item.label
    }
}

@Composable
internal fun DrawerContent(
    vm: AppViewModel,
    ui: AppUiState,
    onClose: () -> Unit,
    onSettings: () -> Unit,
    onOpenPacks: () -> Unit,
    onOpenArchive: () -> Unit,
    open: Boolean,
) {
    val scheme = MaterialTheme.colorScheme
    val corner = ui.uiPack.theme.cornerRadius
    val appearance = ui.uiPack.layout.drawer
    val modules = appearance.modules
    val buttonCorner = if (appearance.buttonRadius >= 0) appearance.buttonRadius else corner
    // 46 dp is the Material minimum for a comfortable row; the shipped pack
    // used 34, which made the drawer buttons hard to hit.
    val buttonIcon = appearance.buttonIconSize.coerceAtLeast(18)
    val buttonHeight = Modifier.heightIn(min = appearance.buttonHeight.coerceAtLeast(46).dp)
    val components = packComponents()
    var sessionQuery by remember { mutableStateOf("") }
    var renameTarget by remember { mutableStateOf<SessionInfo?>(null) }
    var renameText by remember { mutableStateOf("") }
    var deleteTarget by remember { mutableStateOf<SessionInfo?>(null) }
    var runningTarget by remember { mutableStateOf<SessionInfo?>(null) }
    var runningArchive by remember { mutableStateOf(false) }
    // The drawer keeps its composition while closed, so a list left scrolled in a
    // previous visit looked like it opened "somewhere in the middle". Every
    // opening starts at the top, where the running sessions are.
    val sessionListState = rememberLazyListState()
    LaunchedEffect(open) {
        if (open) {
            sessionListState.scrollToItem(0)
        } else {
            // Do not leave a stale query and its hits for the next visit.
            sessionQuery = ""
            vm.clearSearch()
        }
    }
    val shownSessions = remember(ui.sessions, sessionQuery, ui.supportsBackends, ui.activeBackend) {
        val scoped = if (ui.supportsBackends) {
            val active = ui.activeBackend.ifBlank { "pig" }
            ui.sessions.filter { it.backend == active }
        } else {
            ui.sessions
        }
        val query = sessionQuery.trim()
        if (query.isEmpty()) {
            scoped
        } else {
            scoped.filter { session ->
                session.name.contains(query, true) ||
                    session.preview.contains(query, true) ||
                    session.id.contains(query, true) ||
                    session.cwd.contains(query, true)
            }
        }
    }
    val surfaces = LocalPigSurfaces.current
    Column(
        Modifier
            .fillMaxHeight()
            .padding(horizontal = appearance.paddingH.dp)
            .padding(top = appearance.paddingV.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(appearance.spacing.coerceAtLeast(8).dp),
    ) {
        // Compact mist-glass header row: brand + live status dot + primary "+ New" pill.
        // Leaves 75%+ of the drawer height dedicated to search and sessions.
        Row(
            Modifier
                .fillMaxWidth()
                .padding(top = 4.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (components.showDrawerBrand && "brand" in modules) {
                BrandAvatar(30.dp, shadow = false)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            packText("header.title", "Pig"),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = scheme.onSurface,
                        )
                        Spacer(Modifier.width(6.dp))
                        BreathingStatusDot(connected = ui.connected, busy = ui.busy, size = 6.dp)
                    }
                    Text(
                        ui.model.substringAfter('/').ifBlank {
                            if (ui.connected) packText("header.online", "在线") else packText("settings.offline", "离线")
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            } else {
                Spacer(Modifier.weight(1f))
            }
            if ("newSession" in modules) {
                GlassSurface(
                    tier = GlassTier.Pill,
                    shape = CircleShape,
                    elevation = 2.dp,
                    fillOverride = scheme.primary,
                    borderColor = surfaces.rimHighlight.copy(alpha = 0.3f),
                    onClick = {
                        vm.newSession()
                        onClose()
                    },
                ) {
                    Row(
                        Modifier.padding(horizontal = 13.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            packIcon("add", "add"),
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                            tint = scheme.onPrimary,
                        )
                        Spacer(Modifier.width(5.dp))
                        Text(
                            packText("drawer.newSession", "新会话"),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = scheme.onPrimary,
                        )
                    }
                }
            }
        }

        if (ui.supportsBackends && ui.backends.isNotEmpty()) {
            val runningBackends = remember(ui.busyBackends, ui.sessions, ui.busy, ui.activeBackend) {
                buildSet {
                    addAll(ui.busyBackends)
                    if (ui.busy && ui.activeBackend.isNotBlank()) add(ui.activeBackend)
                    ui.sessions.forEach { if (it.busy && it.backend.isNotBlank()) add(it.backend) }
                }
            }
            BackendSwitcherBar(
                backends = ui.backends,
                activeBackend = ui.activeBackend,
                busyBackends = runningBackends,
                onSelect = { id ->
                    if (id != ui.activeBackend) {
                        vm.selectBackend(id)
                    }
                },
            )
        }

        val drawerNav = ui.uiPack.nav.filter { it.placement != "settings" }
        if ("panels" in modules && components.showPanels && drawerNav.isNotEmpty()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                drawerNav.forEach { item ->
                    GlassSurface(
                        tier = GlassTier.Pill,
                        shape = RoundedCornerShape(10.dp),
                        elevation = 0.dp,
                        onClick = {
                            vm.openNavItem(item)
                            onClose()
                        },
                    ) {
                        Row(
                            Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                navIcon(item.icon),
                                contentDescription = null,
                                modifier = Modifier.size(15.dp),
                                tint = scheme.primary,
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                packNavLabel(item),
                                style = MaterialTheme.typography.labelMedium,
                                color = scheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }

        run {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(top = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SectionLabel(
                packText("drawer.recent", "最近会话"),
                Modifier.weight(1f),
                size = appearance.sectionLabelSize.coerceAtLeast(10),
                uppercase = appearance.sectionLabelUppercase,
            )
            TextButton(onClick = onOpenArchive) {
                ButtonText(packText("drawer.archive", "会话归档"))
            }
            IconButton(
                onClick = { vm.requestSessions() },
                modifier = Modifier.size(30.dp),
            ) {
                Icon(
                    packIcon("refresh", "refresh"),
                    contentDescription = packText("a11y.refreshSessions", "刷新会话"),
                    modifier = Modifier.size(15.dp),
                    tint = scheme.onSurfaceVariant,
                )
            }
        }
        if (ui.sessionsLoading) {
            LinearProgressIndicator(
                Modifier
                    .fillMaxWidth()
                    .height(2.dp),
            )
        }
        OutlinedTextField(
            value = sessionQuery,
            onValueChange = {
                sessionQuery = it
                // Name/preview filtering stays local; full text goes to the
                // relay (debounced there per keystroke).
                vm.searchMessages(it)
            },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            textStyle = MaterialTheme.typography.bodySmall,
            shape = RoundedCornerShape(
                (if (appearance.searchRadius >= 0) appearance.searchRadius else corner / 2)
                    .coerceAtLeast(8).dp,
            ),
            leadingIcon = {
                Icon(
                    packIcon("search", "search"),
                    contentDescription = null,
                    modifier = Modifier.size(15.dp),
                    tint = scheme.onSurfaceVariant,
                )
            },
            placeholder = {
                Text(
                    packText("drawer.search", "搜索会话…"),
                    style = MaterialTheme.typography.labelSmall,
                )
            },
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = scheme.primary.copy(alpha = 0.6f),
                unfocusedBorderColor = scheme.outline.copy(alpha = 0.25f),
            ),
        )
        LazyColumn(
            state = sessionListState,
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
            contentPadding = PaddingValues(vertical = 2.dp),
        ) {
            if (sessionQuery.trim().length >= 2) {
                item(key = "search-label") {
                    SectionLabel(
                        packText("drawer.searchContent", "内容匹配 {n}")
                            .replace("{n}", vm.searchHits.size.toString()),
                        Modifier.fillMaxWidth(),
                        size = appearance.sectionLabelSize.coerceAtLeast(10),
                        uppercase = appearance.sectionLabelUppercase,
                    )
                }
                if (vm.searchLoading) {
                    item(key = "search-loading") {
                        LinearProgressIndicator(
                            Modifier.fillMaxWidth().height(2.dp),
                        )
                    }
                }
                items(
                    vm.searchHits,
                    key = { hit -> "hit:${hit.path}:${hit.messageId}:${hit.snippet.hashCode()}" },
                ) { hit ->
                    SearchHitRow(
                        hit = hit,
                        query = sessionQuery,
                        cornerRadius = (if (appearance.sessionRowRadius >= 0) {
                            appearance.sessionRowRadius
                        } else {
                            corner
                        }).coerceAtLeast(10),
                        onClick = {
                            vm.openSearchHit(hit)
                            onClose()
                        },
                    )
                }
                if (!vm.searchLoading && vm.searchHits.isEmpty()) {
                    item(key = "search-empty") {
                        Text(
                            packText("drawer.searchNone", "没有匹配的消息"),
                            style = MaterialTheme.typography.labelSmall,
                            color = scheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        )
                    }
                }
                if (vm.searchHasMore) {
                    item(key = "search-more") {
                        TextButton(
                            onClick = { vm.searchMessages(sessionQuery, more = true) },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                packText("drawer.searchMore", "加载更多"),
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                    }
                }
                item(key = "sessions-label") {
                    SectionLabel(
                        packText("drawer.sessions", "会话"),
                        Modifier.fillMaxWidth(),
                        size = appearance.sectionLabelSize.coerceAtLeast(10),
                        uppercase = appearance.sectionLabelUppercase,
                    )
                }
            }
            items(shownSessions, key = { it.path }) { session ->
                SessionRow(
                    session = session,
                    current = session.path == ui.sessionFile,
                    cornerRadius = (if (appearance.sessionRowRadius >= 0) {
                        appearance.sessionRowRadius
                    } else {
                        corner
                    }).coerceAtLeast(10),
                    selectedAlpha = appearance.sessionSelectedAlpha,
                    showId = appearance.showSessionId,
                    showTime = appearance.showSessionTime,
                    onClick = {
                        vm.switchSession(session.path)
                        onClose()
                    },
                    onRename = {
                        renameTarget = session
                        renameText = session.name
                    },
                    onFork = if (session.backend == "agy") {
                        {
                            vm.forkSession(session)
                            onClose()
                        }
                    } else {
                        null
                    },
                    onArchive = {
                        if (!vm.archiveSession(session)) {
                            runningArchive = true
                            runningTarget = session
                        }
                    },
                    onDelete = {
                        if (vm.isSessionRunning(session)) {
                            runningArchive = false
                            runningTarget = session
                        } else {
                            deleteTarget = session
                        }
                    },
                )
            }
            if (shownSessions.isEmpty()) {
                item {
                    Text(
                        if (ui.sessions.isEmpty()) {
                            packText("drawer.empty", "没有可切换的会话")
                        } else {
                            packText("drawer.noMatch", "没有匹配的会话")
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
            }
        }

        }
        HorizontalDivider(thickness = 0.5.dp, color = surfaces.hairline)
        // Compact bottom utility dock: Settings & UI Pack (skin switcher lives in Settings -> Appearance).
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            GlassSurface(
                tier = GlassTier.Card,
                shape = RoundedCornerShape(12.dp),
                elevation = 0.dp,
                onClick = {
                    onClose()
                    onSettings()
                },
                modifier = Modifier.weight(1f),
            ) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 11.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        packIcon("settings", "settings"),
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = scheme.onSurface,
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        packText("drawer.settings", "设置"),
                        style = MaterialTheme.typography.labelLarge,
                        color = scheme.onSurface,
                        maxLines = 1,
                    )
                }
            }
            if ("packManager" in modules &&
                ui.uiPack.layout.showPackManager &&
                ui.uiPack.layout.packManagerPlacement in setOf("drawer", "both")
            ) {
                GlassSurface(
                    tier = GlassTier.Card,
                    shape = RoundedCornerShape(12.dp),
                    elevation = 0.dp,
                    onClick = {
                        onClose()
                        onOpenPacks()
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 11.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            packIcon("folder", "folder"),
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                            tint = scheme.onSurface,
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            packText("pack.manage", "UI pack 管理"),
                            style = MaterialTheme.typography.labelLarge,
                            color = scheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }

        renameTarget?.let { target ->
            PackAlertDialog(
                onDismissRequest = { renameTarget = null },
                title = { Text(packText("session.renameTitle", "重命名会话")) },
                text = {
                    OutlinedTextField(
                        value = renameText,
                        onValueChange = { renameText = it },
                        singleLine = true,
                        label = { Text(packText("session.nameLabel", "名称（留空清除）")) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            vm.renameSession(target, renameText)
                            renameTarget = null
                        },
                    ) { Text(packText("session.save", "保存")) }
                },
                dismissButton = {
                    TextButton(onClick = { renameTarget = null }) {
                        Text(packText("session.cancel", "取消"))
                    }
                },
            )
        }
        deleteTarget?.let { target ->
            PackAlertDialog(
                onDismissRequest = { deleteTarget = null },
                title = { Text(packText("session.deleteTitle", "删除会话？")) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            packText(
                                "session.deleteBody",
                                "将删除「{name}」的会话文件，不可恢复。",
                            ).replace(
                                "{name}",
                                target.name.ifBlank {
                                    target.preview.ifBlank { target.id.take(8) }
                                },
                            ),
                        )
                        if (System.currentTimeMillis() - target.updated < 60_000) {
                            Text(
                                packText(
                                    "session.deleteRecent",
                                    "这个会话刚刚被修改过，可能还有其他 pig 进程在使用它。",
                                ),
                                color = scheme.error,
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                    }
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            deleteTarget = null
                            if (!vm.deleteSession(target)) {
                                runningArchive = false
                                runningTarget = target
                            }
                        },
                    ) { Text(packText("session.delete", "删除"), color = scheme.error) }
                },
                dismissButton = {
                    TextButton(onClick = { deleteTarget = null }) {
                        Text(packText("session.cancel", "取消"))
                    }
                },
            )
        }
        runningTarget?.let {
            PackAlertDialog(
                onDismissRequest = { runningTarget = null },
                title = {
                    Text(
                        if (runningArchive) {
                            packText("session.runningArchiveTitle", "无法归档会话")
                        } else {
                            packText("session.runningDeleteTitle", "无法删除会话")
                        },
                    )
                },
                text = {
                    Text(
                        if (runningArchive) {
                            packText("session.archiveRunning", "会话在运行，归档前先停止会话")
                        } else {
                            packText("session.deleteRunning", "会话在运行，删除前先停止会话")
                        },
                    )
                },
                confirmButton = {
                    TextButton(onClick = { runningTarget = null }) {
                        Text(packText("dialog.ok", "确定"))
                    }
                },
            )
        }
    }
}

@Composable
internal fun PackManagerDialog(
    vm: AppViewModel,
    ui: AppUiState,
    onDismiss: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val corner = ui.uiPack.theme.cornerRadius
    val zipPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri -> uri?.let(vm::importPackZip) }
    val dirPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { uri -> uri?.let(vm::importPackTree) }
    var deleteTarget by remember { mutableStateOf<LocalPackInfo?>(null) }
    var renameTarget by remember { mutableStateOf<PackActionTarget?>(null) }
    var copyTarget by remember { mutableStateOf<PackActionTarget?>(null) }
    var actionTarget by remember { mutableStateOf<PackActionTarget?>(null) }
    var editorPackId by remember { mutableStateOf<String?>(null) }
    var showEditor by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { vm.refreshLocalPacks() }

    PackPageDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(24.dp),
        containerColor = scheme.surface,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    packIcon("folder", "folder"),
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = scheme.primary,
                )
                Spacer(Modifier.width(8.dp))
                Text(packText("pack.manage", "UI pack 管理"))
            }
        },
        text = {
            Column(
                Modifier
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    packText("pack.hint", "内置 pack 由 Termux 的 ~/.pig/android-ui 推送；导入的 pack 存在 App 私有目录。"),
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                )
                OutlinedButton(
                    onClick = {
                        editorPackId = ui.activePackId.ifBlank { null }
                        showEditor = true
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape((corner / 2).coerceAtLeast(8).dp),
                ) {
                    Icon(
                        packIcon("edit", "edit"),
                        contentDescription = null,
                        modifier = Modifier.size(15.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(packText("pack.edit", "编辑当前 pack"))
                }
                Text(
                    packText(
                        "pack.protectedHint",
                        "内置 / relay pack 受保护：编辑或保存时会自动复制一份本地 pack。" +
                            "长按任意 pack 可复制或重命名。",
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                )
                PackRow(
                    title = ui.relayPackName.ifBlank {
                        packText("pack.builtinPack", "内置 pack")
                    },
                    subtitle = packText("pack.builtinHint", "来自 ~/.pig/android-ui · {files} files")
                        .replace("{files}", ui.uiPackFiles.toString()),
                    selected = ui.activePackId.isBlank(),
                    cornerRadius = corner,
                    locked = true,
                    onPick = { vm.selectPack("") },
                    onLongPress = {
                        actionTarget = PackActionTarget(
                            "",
                            ui.relayPackName.ifBlank { "Pig default" },
                            locked = true,
                        )
                    },
                )

                if (ui.localPacks.isEmpty()) {
                    Text(
                        packText("pack.empty", "还没有导入的 pack"),
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant,
                    )
                } else {
                    ui.localPacks.forEach { pack ->
                        PackRow(
                            title = pack.name,
                            subtitle = if (pack.bundled) {
                                packText("pack.bundledHint", "随 App 内置 · v{version} · {files} files")
                                    .replace("{version}", pack.version.toString())
                                    .replace("{files}", pack.files.toString())
                            } else {
                                packText("pack.localHint", "v{version} · {files} files")
                                    .replace("{version}", pack.version.toString())
                                    .replace("{files}", pack.files.toString())
                            },
                            selected = pack.id == ui.activePackId,
                            cornerRadius = corner,
                            locked = pack.bundled,
                            onPick = { vm.selectPack(pack.id) },
                            onEdit = if (pack.bundled) null else ({
                                editorPackId = pack.id
                                showEditor = true
                            }),
                            onLongPress = {
                                actionTarget = PackActionTarget(pack.id, pack.name, pack.bundled)
                            },
                            onDelete = if (pack.bundled) null else ({ deleteTarget = pack }),
                        )
                    }
                }

                HorizontalDivider(color = scheme.outline.copy(alpha = 0.2f))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            runCatching {
                                zipPicker.launch(arrayOf("application/zip", "application/octet-stream"))
                            }
                        },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape((corner / 2).coerceAtLeast(8).dp),
                    ) {
                        Icon(
                            packIcon("upload", "upload"),
                            contentDescription = null,
                            modifier = Modifier.size(15.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            packText("pack.importZip", "导入 ZIP"),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    OutlinedButton(
                        onClick = { runCatching { dirPicker.launch(null) } },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape((corner / 2).coerceAtLeast(8).dp),
                    ) {
                        Icon(
                            packIcon("folder", "folder"),
                            contentDescription = null,
                            modifier = Modifier.size(15.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            packText("pack.importDir", "导入目录"),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                ButtonText(packText("pack.done", "完成"))
            }
        },
    )
    if (showEditor) {
        PackEditorDialog(vm, initialPackId = editorPackId) {
            showEditor = false
            editorPackId = null
        }
    }
    actionTarget?.let { target ->
        PackAlertDialog(
            onDismissRequest = { actionTarget = null },
            shape = RoundedCornerShape(24.dp),
            containerColor = scheme.surface,
            title = {
                Text(
                    packText("pack.actionsTitle", "pack 操作 · {name}")
                        .replace("{name}", target.name),
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            actionTarget = null
                            copyTarget = target
                        },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape((corner / 2).coerceAtLeast(8).dp),
                    ) {
                        Icon(
                            Icons.Default.ContentCopy,
                            contentDescription = null,
                            modifier = Modifier.size(15.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(packText("pack.copy", "复制"))
                    }
                    if (!target.locked) {
                        OutlinedButton(
                            onClick = {
                                actionTarget = null
                                renameTarget = target
                            },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape((corner / 2).coerceAtLeast(8).dp),
                        ) {
                            Icon(
                                Icons.Default.Create,
                                contentDescription = null,
                                modifier = Modifier.size(15.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(packText("pack.rename", "重命名"))
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { actionTarget = null }) {
                    ButtonText(packText("dialog.cancel", "取消"))
                }
            },
        )
    }
    copyTarget?.let { target ->
        var name by remember {
            mutableStateOf(
                derivedCopyName(
                    target.name,
                    ui.localPacks.map { it.name } + ui.relayPackName + target.name,
                ),
            )
        }
        PackAlertDialog(
            onDismissRequest = { copyTarget = null },
            shape = RoundedCornerShape(24.dp),
            containerColor = scheme.surface,
            title = { Text(packText("pack.copyTitle", "复制并编辑")) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        singleLine = true,
                        label = { Text(packText("pack.nameLabel", "方案名称")) },
                    )
                    Text(
                        packText(
                            "pack.copyBody",
                            "复制「{name}」为新的本地 pack 并打开编辑器；原 pack 不会被修改。",
                        ).replace("{name}", target.name),
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val source = vm.packEditorSource(target.id)
                        copyTarget = null
                        vm.saveEditorPack(
                            name = name,
                            files = source.files,
                            assets = source.assets,
                            overwriteId = null,
                        ) { id ->
                            if (id != null) {
                                editorPackId = id
                                showEditor = true
                            }
                        }
                    },
                ) { ButtonText(packText("pack.copy", "复制")) }
            },
            dismissButton = {
                TextButton(onClick = { copyTarget = null }) {
                    ButtonText(packText("dialog.cancel", "取消"))
                }
            },
        )
    }
    renameTarget?.let { target ->
        var name by remember { mutableStateOf(target.name) }
        PackAlertDialog(
            onDismissRequest = { renameTarget = null },
            shape = RoundedCornerShape(24.dp),
            containerColor = scheme.surface,
            title = { Text(packText("pack.renameTitle", "重命名 pack")) },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    label = { Text(packText("pack.nameLabel", "方案名称")) },
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        vm.renamePack(target.id, name)
                        renameTarget = null
                    },
                ) { ButtonText(packText("pack.rename", "重命名")) }
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) {
                    ButtonText(packText("dialog.cancel", "取消"))
                }
            },
        )
    }
    deleteTarget?.let { target ->
        PackAlertDialog(
            onDismissRequest = { deleteTarget = null },
            shape = RoundedCornerShape(24.dp),
            containerColor = scheme.surface,
            title = { Text(packText("pack.deleteTitle", "删除 pack？")) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        packText(
                            "pack.deleteBody",
                            "将删除「{name}」及其文件，不可恢复。",
                        ).replace("{name}", target.name),
                    )
                    if (target.id == ui.activePackId) {
                        Text(
                            packText("pack.deleteActive", "这是当前正在使用的 pack，删除后会切回内置 pack。"),
                            style = MaterialTheme.typography.labelSmall,
                            color = scheme.error,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        vm.deletePack(target.id)
                        deleteTarget = null
                    },
                ) {
                    ButtonText(packText("pack.delete", "删除"), color = scheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) {
                    ButtonText(packText("dialog.cancel", "取消"))
                }
            },
        )
    }
}

private data class PackActionTarget(val id: String, val name: String, val locked: Boolean = false)

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PackRow(
    title: String,
    subtitle: String,
    selected: Boolean,
    cornerRadius: Int,
    locked: Boolean = false,
    onPick: () -> Unit,
    onLongPress: (() -> Unit)? = null,
    onEdit: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        color = if (selected) scheme.primary.copy(alpha = 0.10f) else scheme.surface,
        shape = RoundedCornerShape((cornerRadius / 2).coerceAtLeast(8).dp),
        border = BorderStroke(
            1.dp,
            if (selected) scheme.primary else scheme.outline.copy(alpha = 0.5f),
        ),
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = onPick,
                onLongClick = onLongPress,
            ),
    ) {
        Row(
            Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        title,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (locked) {
                        Spacer(Modifier.width(4.dp))
                        Icon(
                            Icons.Default.Lock,
                            contentDescription = packText("pack.protected", "受保护"),
                            modifier = Modifier.size(12.dp),
                            tint = scheme.onSurfaceVariant,
                        )
                    }
                }
                Text(
                    subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (selected) {
                Icon(
                    packIcon("check", "check"),
                    contentDescription = null,
                    modifier = Modifier.size(15.dp),
                    tint = scheme.primary,
                )
            }
            if (onEdit != null) {
                IconButton(onClick = onEdit, modifier = Modifier.size(30.dp)) {
                    Icon(
                        Icons.Default.Edit,
                        contentDescription = packText("a11y.edit", "编辑"),
                        modifier = Modifier.size(15.dp),
                        tint = scheme.primary,
                    )
                }
            }
            if (onDelete != null) {
                IconButton(
                    onClick = onDelete,
                    modifier = Modifier.size(30.dp),
                ) {
                    Icon(
                        packIcon("delete", "delete"),
                        contentDescription = packText("pack.delete", "删除"),
                        modifier = Modifier.size(15.dp),
                        tint = scheme.error,
                    )
                }
            }
        }
    }
}

@Composable
internal fun SkinSwitcher(
    skins: List<UiSkin>,
    selectedId: String,
    style: String,
    cornerRadius: Int,
    onPick: (String) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    if (style == "list") {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            skins.forEach { skin ->
                val selected = skin.id == selectedId
                Surface(
                    color = if (selected) {
                        scheme.primary.copy(alpha = 0.10f)
                    } else {
                        scheme.surface
                    },
                    shape = RoundedCornerShape((cornerRadius / 2).coerceAtLeast(8).dp),
                    border = BorderStroke(
                        1.dp,
                        if (selected) scheme.primary else scheme.outline.copy(alpha = 0.5f),
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onPick(skin.id) },
                ) {
                    Row(
                        Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        SkinSwatch(skin)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            skin.name,
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (selected) {
                            Icon(
                                packIcon("check", "check"),
                                contentDescription = null,
                                modifier = Modifier.size(15.dp),
                                tint = scheme.primary,
                            )
                        }
                    }
                }
            }
        }
    } else {
        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            skins.forEach { skin ->
                val selected = skin.id == selectedId
                Surface(
                    color = if (selected) {
                        scheme.primary.copy(alpha = 0.12f)
                    } else {
                        scheme.surface
                    },
                    shape = RoundedCornerShape((cornerRadius / 2).coerceAtLeast(8).dp),
                    border = BorderStroke(
                        1.dp,
                        if (selected) scheme.primary else scheme.outline.copy(alpha = 0.5f),
                    ),
                    modifier = Modifier.clickable { onPick(skin.id) },
                ) {
                    Row(
                        Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        SkinSwatch(skin)
                        Spacer(Modifier.width(6.dp))
                        Text(
                            skin.name,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (selected) scheme.primary else scheme.onSurface,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SkinSwatch(skin: UiSkin) {
    Box(
        Modifier
            .size(14.dp)
            .clip(CircleShape)
            .background(Brush.linearGradient(listOf(skin.theme.primary, skin.theme.accent))),
    )
}

@Composable
private fun SectionLabel(
    text: String,
    modifier: Modifier = Modifier,
    size: Int = 0,
    uppercase: Boolean = false,
) {
    Text(
        if (uppercase) text.uppercase() else text,
        modifier = modifier,
        style = if (size > 0) {
            MaterialTheme.typography.labelSmall.copy(fontSize = size.sp)
        } else {
            MaterialTheme.typography.labelSmall
        },
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

internal fun navIcon(name: String) = when (name.lowercase()) {
    "refresh" -> Icons.Default.Refresh
    "add" -> Icons.Default.Add
    "settings", "build" -> Icons.Default.Build
    else -> Icons.Default.Build
}

@Composable
private fun SessionBadge(session: SessionInfo) {
    val scheme = MaterialTheme.colorScheme
    val (label, color) = when {
        session.busy -> packText("session.busy", "运行中") to scheme.tertiary
        session.unsaved -> packText("session.unsaved", "未发送") to scheme.primary
        session.live -> packText("session.live", "已打开") to scheme.secondary
        session.visited -> packText("session.visited", "开过") to scheme.onSurfaceVariant
        else -> packText("session.history", "历史") to scheme.onSurfaceVariant.copy(alpha = 0.75f)
    }
    Row(
        modifier = Modifier
            .clip(CircleShape)
            .background(color.copy(alpha = 0.12f))
            .padding(horizontal = 6.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (session.busy) {
            Box(
                Modifier
                    .size(5.dp)
                    .clip(CircleShape)
                    .background(color),
            )
            Spacer(Modifier.width(3.dp))
        }
        Text(label, style = MaterialTheme.typography.labelSmall, color = color)
    }
}

@Composable
private fun SessionRow(
    session: SessionInfo,
    current: Boolean,
    cornerRadius: Int,
    selectedAlpha: Float = 0.13f,
    showId: Boolean = true,
    showTime: Boolean = true,
    onClick: () -> Unit,
    onRename: () -> Unit,
    onFork: (() -> Unit)? = null,
    onArchive: () -> Unit,
    onDelete: () -> Unit,
) {
    val title = if (session.unsaved) {
        session.name.ifBlank { packText("session.newUnsaved", "新会话（还没发送）") }
    } else {
        session.name.ifBlank {
            session.preview.ifBlank { packText("session.untitled", "未命名会话") }
        }
    }
    val components = packComponents()
    val scheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(cornerRadius.dp)
    var menuOpen by remember { mutableStateOf(false) }
    Row(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(
                if (current) scheme.primary.copy(alpha = selectedAlpha) else Color.Transparent,
            )
            .clickable(onClick = onClick)
            .padding(start = 10.dp, end = 4.dp, top = 9.dp, bottom = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .width(3.dp)
                .height(26.dp)
                .clip(CircleShape)
                .background(if (current) brandBrush() else SolidColor(Color.Transparent)),
        )
        Spacer(Modifier.width(9.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (session.backend != "pig" && session.backend.isNotBlank()) {
                    val badgeColor = if (session.backend == "agy") scheme.primary else scheme.secondary
                    Box(
                        Modifier
                            .clip(RoundedCornerShape(5.dp))
                            .background(badgeColor.copy(alpha = 0.16f))
                            .padding(horizontal = 5.dp, vertical = 1.dp),
                    ) {
                        Text(
                            session.backend.uppercase(),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = badgeColor,
                            maxLines = 1,
                        )
                    }
                    Spacer(Modifier.width(6.dp))
                }
                Text(
                    title,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (current) scheme.primary else scheme.onSurface,
                    modifier = Modifier.weight(1f, fill = false),
                )
            }
            val meta = buildList {
                if (showId && session.id.isNotBlank()) add(session.id.take(8))
                if (showTime) add(DateUtils.getRelativeTimeSpanString(session.updated).toString())
                if (components.showSessionSize && !session.unsaved) add("${session.size / 1024}K")
            }.joinToString(" · ")
            if (meta.isNotBlank()) {
                Text(
                    meta,
                    maxLines = 1,
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                )
            }
        }
        if (components.showSessionBadges) {
            SessionBadge(session)
            Spacer(Modifier.width(2.dp))
        }
        if (current) {
            Icon(
                packIcon("check", "check"),
                contentDescription = null,
                modifier = Modifier.size(15.dp),
                tint = scheme.primary,
            )
        }
        Box {
            if (!session.unsaved) IconButton(
                onClick = { menuOpen = true },
                modifier = Modifier.size(28.dp),
            ) {
                Icon(
                    packIcon("more", "more"),
                    contentDescription = packText("a11y.sessionActions", "会话操作"),
                    modifier = Modifier.size(16.dp),
                    tint = scheme.onSurfaceVariant,
                )
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(
                    text = { Text(packText("session.rename", "重命名")) },
                    leadingIcon = {
                        Icon(packIcon("edit", "edit"), null, modifier = Modifier.size(16.dp))
                    },
                    onClick = {
                        menuOpen = false
                        onRename()
                    },
                )
                if (onFork != null) {
                    DropdownMenuItem(
                        text = { Text(packText("session.fork", "分叉会话")) },
                        leadingIcon = {
                            Icon(Icons.Default.ContentCopy, null, modifier = Modifier.size(16.dp))
                        },
                        onClick = {
                            menuOpen = false
                            onFork()
                        },
                    )
                }
                DropdownMenuItem(
                    text = { Text(packText("session.archive", "归档")) },
                    leadingIcon = {
                        Icon(packIcon("folder", "folder"), null, modifier = Modifier.size(16.dp))
                    },
                    onClick = {
                        menuOpen = false
                        onArchive()
                    },
                )
                DropdownMenuItem(
                    text = { Text(packText("session.delete", "删除")) },
                    leadingIcon = {
                        Icon(
                            packIcon("delete", "delete"),
                            null,
                            modifier = Modifier.size(16.dp),
                            tint = scheme.error,
                        )
                    },
                    onClick = {
                        menuOpen = false
                        onDelete()
                    },
                )
            }
        }
    }
}

/**
 * Archived sessions: moved out of the drawer, still on disk. Restore puts the
 * file back; purge deletes it for good (that one asks first).
 */
@Composable
internal fun ArchivedSessionsDialog(vm: AppViewModel, onDismiss: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val ui = vm.ui
    var pendingPurge by remember { mutableStateOf<SessionInfo?>(null) }
    LaunchedEffect(Unit) { vm.loadArchivedSessions() }

    PackPageDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(22.dp),
        containerColor = scheme.surface,
        title = { Text(packText("archive.title", "会话归档")) },
        text = {
            Column(
                Modifier
                    .heightIn(max = 430.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (ui.archivedSessions.isEmpty()) {
                            packText("archive.empty", "还没有归档的会话")
                        } else {
                            packText("archive.count", "共 {n} 个归档")
                                .replace("{n}", ui.archivedSessions.size.toString())
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { vm.loadArchivedSessions() }) {
                        ButtonText(packText("archive.refresh", "刷新"))
                    }
                }
                ui.archivedSessions.forEach { session ->
                    HorizontalDivider(color = scheme.outline.copy(alpha = 0.35f))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                session.name.ifBlank {
                                    session.preview.ifBlank {
                                        packText("session.untitled", "未命名会话")
                                    }
                                },
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                buildList {
                                    if (session.id.isNotBlank()) add(session.id.take(8))
                                    add(DateUtils.getRelativeTimeSpanString(session.updated).toString())
                                    if (session.size > 0) add("${session.size / 1024}K")
                                }.joinToString(" · "),
                                style = MaterialTheme.typography.labelSmall,
                                color = scheme.onSurfaceVariant,
                            )
                        }
                        TextButton(onClick = { vm.restoreArchived(session) }) {
                            ButtonText(packText("archive.restore", "恢复"))
                        }
                        TextButton(onClick = { pendingPurge = session }) {
                            ButtonText(packText("archive.purge", "永久删除"), color = scheme.error)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { ButtonText(packText("dialog.done", "完成")) }
        },
    )

    pendingPurge?.let { session ->
        PackAlertDialog(
            onDismissRequest = { pendingPurge = null },
            shape = RoundedCornerShape(22.dp),
            containerColor = scheme.surface,
            title = { Text(packText("archive.purgeTitle", "永久删除这份归档？")) },
            text = {
                Text(
                    packText("archive.purgeHint", "{name}\n\n会话文件会被真正删除，不能恢复。")
                        .replace(
                            "{name}",
                            session.name.ifBlank {
                                session.preview.ifBlank { session.id.take(8) }
                            },
                        ),
                    style = MaterialTheme.typography.labelSmall,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        vm.purgeArchived(session)
                        pendingPurge = null
                    },
                ) { ButtonText(packText("archive.purgeConfirm", "永久删除"), color = scheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { pendingPurge = null }) {
                    ButtonText(packText("dialog.cancel", "取消"))
                }
            },
        )
    }
}
