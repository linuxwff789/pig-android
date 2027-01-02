package com.linuxwff.pigapp.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.pointer.pointerInput
import com.linuxwff.pigapp.AppLog
import com.linuxwff.pigapp.AppViewModel
import com.linuxwff.pigapp.truncateForClipboard
import com.linuxwff.pigapp.resolve
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PigApp(vm: AppViewModel) {
    val ui = vm.ui
    // One composer draft per session (kept by the view model, so it survives
    // session switches and app restarts). A conversation that is still being
    // created uses a placeholder key until its file exists.
    val draftKey = vm.draftKey()
    // Keyed on the conversation, not on the storage key: adopting the session
    // file of a conversation that had none must not reset what is typed.
    var draft by remember(ui.draftEpoch) { mutableStateOf(vm.draftText(draftKey)) }
    LaunchedEffect(draftKey, draft) { vm.setDraft(draftKey, draft) }
    var showSettings by remember { mutableStateOf(false) }
    var showStats by remember { mutableStateOf(false) }
    var showExtensions by remember { mutableStateOf(false) }
    var showPackManager by remember { mutableStateOf(false) }
    var showQueue by remember { mutableStateOf(false) }
    var showWebDav by remember { mutableStateOf(false) }
    var showArchive by remember { mutableStateOf(false) }
    var showConvSearch by remember { mutableStateOf(false) }
    // Every hit the search bar returned, for the persistent row highlight.
    val convHitIds = remember(vm.convHits) {
        vm.convHits.mapNotNull { hit -> hit.messageId.takeIf { it.isNotBlank() } }.toSet()
    }
    // The hit the reader is on: its row stays expanded and shows the snippet.
    val convReveal = if (showConvSearch) vm.convHits.getOrNull(vm.convIndex) else null
    // System photo picker: GetMultipleContents needs no storage permission.
    val imagePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.GetMultipleContents(),
    ) { uris -> if (uris.isNotEmpty()) vm.addAttachments(uris) }
    val components = packComponents()
    val bindings = ui.uiPack.layout.bindings
    val boundTitle = bindings["header.title"]?.resolve(ui.rpcData)
    val boundSubtitle = bindings["header.subtitle"]?.resolve(ui.rpcData)
    val boundUsage = bindings["header.usage"]?.resolve(ui.rpcData)
    val boundCache = bindings["header.cache"]?.resolve(ui.rpcData)
    val commandQuery = remember(draft) {
        val trimmed = draft.trimStart()
        if (!trimmed.startsWith("/")) return@remember null
        trimmed.removePrefix("/")
    }
    LaunchedEffect(commandQuery != null, ui.activeBackend) {
        if (commandQuery != null) vm.refreshCommands(force = true)
    }
    val commandMatches = remember(commandQuery, ui.commands, ui.availableModes, ui.thinkingLevels) {
        if (commandQuery == null) {
            emptyList()
        } else if (commandQuery.startsWith("mode ", ignoreCase = true)) {
            val argQuery = commandQuery.substringAfter(' ').trim()
            ui.availableModes
                .filter {
                    argQuery.isEmpty() ||
                        it.id.contains(argQuery, true) ||
                        it.name.contains(argQuery, true)
                }
                .map {
                    com.linuxwff.pigapp.UiCommand(
                        name = "mode ${it.id}",
                        description = it.description.ifBlank { it.name },
                    )
                }
        } else if (commandQuery.startsWith("thinking ", ignoreCase = true)) {
            val argQuery = commandQuery.substringAfter(' ').trim()
            val levels = ui.thinkingLevels.ifEmpty { listOf("off", "low", "medium", "high") }
            levels
                .filter { argQuery.isEmpty() || it.contains(argQuery, true) }
                .map {
                    com.linuxwff.pigapp.UiCommand(
                        name = "thinking $it",
                        description = "思考档位：$it",
                    )
                }
        } else if (commandQuery.contains(' ')) {
            emptyList()
        } else {
            val matches = ui.commands.filter {
                it.name.contains(commandQuery, true) ||
                    it.description.contains(commandQuery, true)
            }
            // A bare "/" lists everything: keep pig's order (built-ins first) but
            // do not cut the list at a handful, or installed extensions such as
            // plan never show up. Typing narrows it, prefix matches first.
            val ordered = if (commandQuery.isEmpty()) {
                matches
            } else {
                matches.sortedWith(
                    compareByDescending<com.linuxwff.pigapp.UiCommand> {
                        it.name.startsWith(commandQuery, true)
                    }.thenBy { it.name },
                )
            }
            ordered.take(60)
        }
    }
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }

    val sendDraft: (Boolean) -> Unit = { steer ->
        if (draft.isNotBlank() || ui.attachments.isNotEmpty()) {
            // sendPrompt refuses when there is no model; clearing anyway lost
            // a long typed message and persisted the empty draft.
            if (vm.sendPrompt(draft, steer = steer)) draft = ""
        }
    }
    val submit: () -> Unit = { sendDraft(ui.busy) }

    BackHandler(enabled = ui.windows.isNotEmpty()) { vm.closeTopWindow() }

    LaunchedEffect(drawerState.currentValue) {
        if (drawerState.currentValue == DrawerValue.Open) vm.requestSessions()
    }

    LaunchedEffect(ui.toast) {
        val toast = ui.toast
        if (toast != null) {
            // Toast text is not visible after the fact; keep it in the log so
            // "a message flashed by" can still be diagnosed.
            AppLog.event("ui", "toast: $toast")
            snackbar.showSnackbar(toast)
            vm.consumeToast()
        }
    }

    Box(Modifier.fillMaxSize()) {
        val drawerAppearance = ui.uiPack.layout.drawer
        // A little more rounded than the pack default: the sheet reads as a
        // panel instead of a full-height slab.
        val drawerCorner = (if (drawerAppearance.cornerRadius >= 0) {
            drawerAppearance.cornerRadius
        } else {
            ui.uiPack.theme.cornerRadius
        }).coerceAtLeast(14)
        val drawerScheme = MaterialTheme.colorScheme
        val drawerBackground = when (drawerAppearance.background) {
            "surface" -> drawerScheme.surface
            "transparent" -> Color.Transparent
            else -> drawerScheme.background
        }
        val drawerBrush = if (drawerAppearance.background == "gradient") {
            Brush.verticalGradient(
                listOf(
                    drawerScheme.primary.copy(alpha = drawerAppearance.gradientAlpha),
                    drawerScheme.background,
                ),
            )
        } else {
            null
        }
        val screenWidthDp = LocalConfiguration.current.screenWidthDp
        val drawerWidthDp = ui.uiPack.layout.sidebarWidthDp
            .coerceAtLeast(356)
            .coerceAtMost((screenWidthDp * 0.88f).toInt().coerceAtLeast(300))
        ModalNavigationDrawer(
            drawerState = drawerState,
            drawerContent = {
                ModalDrawerSheet(
                    modifier = Modifier.width(drawerWidthDp.dp),
                    drawerShape = RoundedCornerShape(drawerCorner.dp),
                    drawerContainerColor = Color.Transparent,
                    drawerContentColor = MaterialTheme.colorScheme.onBackground,
                ) {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .then(
                                if (drawerBrush != null) {
                                    Modifier.background(drawerBrush)
                                } else {
                                    Modifier.background(drawerBackground)
                                },
                            ),
                    ) {
                        val open = drawerState.currentValue == DrawerValue.Open ||
                            drawerState.targetValue == DrawerValue.Open
                        if (open) {
                            DrawerContent(
                                vm = vm,
                                ui = ui,
                                open = open,
                                onClose = { scope.launch { drawerState.close() } },
                                onSettings = {
                                    scope.launch { drawerState.close() }
                                    showSettings = true
                                },
                                onOpenPacks = {
                                    scope.launch { drawerState.close() }
                                    showPackManager = true
                                },
                                onOpenArchive = {
                                    scope.launch { drawerState.close() }
                                    showArchive = true
                                },
                            )
                        }
                    }
                }
            },
        ) {
            PigBackdrop(busy = ui.busy) {
            Scaffold(
                containerColor = Color.Transparent,
                contentColor = MaterialTheme.colorScheme.onBackground,
                snackbarHost = {
                    SnackbarHost(snackbar) { data ->
                        val chrome = LocalUiPack.current.layout.chrome
                        val context = LocalContext.current
                        val copied = packText("toast.copied", "已复制")
                        Snackbar(
                            snackbarData = data,
                            // Toasts carry relay/pig failures; make them
                            // copyable instead of a sentence that disappears.
                            modifier = Modifier
                                .padding(horizontal = chrome.toastInsetH.dp)
                                .pointerInput(data.visuals.message) {
                                    detectTapGestures(
                                        onLongPress = {
                                            val clipboard = context.getSystemService(
                                                Context.CLIPBOARD_SERVICE,
                                            ) as ClipboardManager
                                            clipboard.setPrimaryClip(
                                                ClipData.newPlainText(
                                                    "Pig",
                                                    truncateForClipboard(data.visuals.message),
                                                ),
                                            )
                                            Toast.makeText(
                                                context,
                                                copied,
                                                Toast.LENGTH_SHORT,
                                            ).show()
                                        },
                                    )
                                },
                            containerColor = if (chrome.toastContainer.isBlank()) {
                                SnackbarDefaults.color
                            } else {
                                packColor(chrome.toastContainer)
                            },
                            contentColor = if (chrome.toastText.isBlank()) {
                                SnackbarDefaults.contentColor
                            } else {
                                packColor(chrome.toastText)
                            },
                            actionColor = if (chrome.toastAction.isBlank()) {
                                SnackbarDefaults.actionColor
                            } else {
                                packColor(chrome.toastAction)
                            },
                            shape = if (chrome.toastShape >= 0) {
                                RoundedCornerShape(chrome.toastShape.dp)
                            } else {
                                SnackbarDefaults.shape
                            },
                        )
                    }
                },
                topBar = {
                    Column {
                    val customHeader = ui.uiPack.layout.header
                    if (ui.safeMode.isNotBlank()) {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .background(MaterialTheme.colorScheme.tertiaryContainer)
                                .padding(horizontal = 12.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                if (ui.safeMode == "all") {
                                    packText("ext.safeBannerAll", "安全模式：全部扩展已停用")
                                } else {
                                    packText("ext.safeBannerUser", "安全模式：仅加载内置扩展")
                                },
                                Modifier.weight(1f),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onTertiaryContainer,
                            )
                            TextButton(onClick = { vm.setSafeMode("") }) {
                                ButtonText(
                                    packText("ext.safeExit", "退出"),
                                    style = MaterialTheme.typography.labelSmall,
                                )
                            }
                        }
                    }
                    if (customHeader == null) {
                        PigHeader(
                            title = boundTitle ?: ui.titleOverride ?: packText("header.title", "Pig"),
                            connected = ui.connected,
                            model = ui.model,
                            modelSwitching = ui.modelSwitchPending,
                            boundSubtitle = boundSubtitle,
                            boundUsage = boundUsage,
                            boundCache = boundCache,
                            showUsage = ui.uiPack.layout.showUsage,
                            contextPercent = ui.contextPercent,
                            contextCompacted = ui.contextCompacted,
                            cacheHitRate = ui.cacheHitRate,
                            contextWindow = ui.contextWindow,
                            contextTokens = ui.contextTokens,
                            busy = ui.busy,
                            onMenu = { scope.launch { drawerState.open() } },
                            onModel = vm::openModelPicker,
                            onReconnect = vm::reconnect,
                            onStop = vm::abort,
                        )
                    } else if (customHeader.show) {
                        CustomPigHeader(
                            header = customHeader,
                            ui = ui,
                            vm = vm,
                            onMenu = { scope.launch { drawerState.open() } },
                            onModel = vm::openModelPicker,
                            onReconnect = vm::reconnect,
                            onStop = vm::abort,
                            onSettings = { showSettings = true },
                            onNewSession = vm::newSession,
                            onPackAction = { vm.runPackAction(it) },
                            onSearch = { showConvSearch = true },
                        )
                    } else {
                        Spacer(Modifier.statusBarsPadding())
                    }
                    if (showConvSearch) {
                        ConversationSearchBar(vm) {
                            showConvSearch = false
                            // Reveal the hit the reader stopped on; the bar was
                            // covering the top of the transcript.
                            vm.closeConversationSearch()
                        }
                    }
                    }
                },
                bottomBar = {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .imePadding(),
                    ) {
                        InlineWindows(ui.windows, "aboveComposer", vm)
                        ExtensionViewPanels(vm, ui)
                        WidgetPane(ui.widgets, "aboveEditor", vm)
                        val hasTasksWidget = ui.widgets.any { isTaskWidgetKey(it.key) }
                        if (!hasTasksWidget) {
                            val liveSubagents = subagentTaskRowsFrom(vm.messages)
                            var dismissedLiveTasks by remember(ui.sessionFile, liveSubagents.size) { mutableStateOf(false) }
                            if (liveSubagents.isNotEmpty() && !dismissedLiveTasks) {
                                TaskRowsCard(
                                    rows = liveSubagents,
                                    collapsed = "tasks" in ui.collapsedWidgets,
                                    onToggle = { vm.toggleWidgetCollapsed("tasks") },
                                    onDismiss = { dismissedLiveTasks = true },
                                    modifier = Modifier.padding(horizontal = 8.dp),
                                )
                            }
                        }
                        if (ui.connected && ui.modelsLoaded && ui.availableModelCount == 0 &&
                            !ui.providerSetupDismissed && !ui.installRunning
                        ) {
                            // Recommendation card: one suggested next step with
                            // two actions instead of a banner full of buttons.
                            RecommendationCard(
                                title = packText("setup.noModels", "还没有可用模型"),
                                detail = packText(
                                    "setup.noModelsHint",
                                    "添加一个供应商/API key，或导入之前的备份；内置 provider 可在 Termux 里运行 pig login。",
                                ),
                                acceptLabel = packText("setup.addProvider", "添加供应商"),
                                skipLabel = packText("setup.dismiss", "暂不"),
                                onAccept = { showSettings = false; vm.openProviderManager() },
                                onSkip = vm::dismissProviderSetup,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                            )
                        }
                        if (commandQuery != null && commandMatches.isNotEmpty()) {
                            CommandPalette(commandMatches) { command ->
                                draft = if (command.name.contains(' ')) {
                                    "/${command.name}"
                                } else {
                                    "/${command.name} "
                                }
                            }
                        }
                        // A pack may style these, but it must not be able to
                        // hide the warning that another process owns the
                        // session or that messages are still queued.
                        if (ui.pendingMessages > 0) {
                            PendingBanner(
                                count = ui.pendingMessages,
                                queued = ui.queuedMessages,
                                onOpen = { showQueue = true },
                            )
                        }
                        if (ui.pending != null && ui.pendingHidden) {
                            HiddenRequestBanner(ui.pending, vm::showPending)
                        }
                        Composer(
                            value = draft,
                            // Store every keystroke, not just the last value a
                            // LaunchedEffect flushed: the session file can be
                            // adopted between two frames, and then the draft has
                            // to be found under the new key already.
                            onValueChange = { draft = it; vm.setDraft(draftKey, it) },
                            busy = ui.busy,
                            connected = ui.connected,
                            attachments = ui.attachments,
                            layout = ui.uiPack.layout,
                            cornerRadius = ui.uiPack.theme.cornerRadius,
                            onSubmit = submit,
                            onSteer = { sendDraft(true) },
                            onFollowUp = { sendDraft(false) },
                            onStop = vm::abort,
                            onPickImages = { imagePicker.launch("image/*") },
                            onRemoveAttachment = vm::removeAttachment,
                        )
                        WidgetPane(ui.widgets, "belowEditor", vm)
                        InlineWindows(ui.windows, "belowComposer", vm)
                    }
                },
            ) { padding ->
                Column(
                    Modifier
                        .fillMaxSize()
                        .padding(padding),
                ) {
                    AnimatedVisibility(
                        visible = ui.error != null,
                        enter = fadeIn() + expandVertically(),
                        exit = fadeOut() + shrinkVertically(),
                    ) {
                        ui.error?.let { ErrorBanner(it, vm::dismissError) }
                    }
                    AnimatedVisibility(
                        visible = components.showStatusBar &&
                            (ui.busy || ui.status.isNotBlank() || ui.extensionStatuses.isNotEmpty()),
                        enter = fadeIn() + expandVertically(),
                        exit = fadeOut() + shrinkVertically(),
                    ) {
                        StatusBar(ui.status.ifBlank { if (ui.busy) "working" else "" }, ui.extensionStatuses, ui.busy)
                    }
                    if (ui.readOnly) {
                        ReadOnlyBanner()
                    }
                    // listState/autoScroll belong to one conversation; a
                    // switch must open the new one at its newest message.
                    key(ui.sessionFile) {
                    MessageList(
                        messages = vm.messages,
                        busy = ui.busy,
                        status = ui.status,
                        loadingHistory = ui.historyLoading,
                        loadingOlder = ui.historyLoadingOlder,
                        hasOlderHistory = ui.historyHasOlder,
                        streamingId = ui.streamingId,
                        hideThinking = ui.hideThinkingBlock,
                        showTimestamps = ui.showTimestamps,
                        toolMode = ui.toolMode.ifBlank { ui.uiPack.layout.toolCards },
                        assistantLabel = when (ui.activeBackend) {
                            "agy" -> "AGY"
                            "dsh" -> "DSH"
                            else -> ui.uiPack.layout.assistantLabel
                        },
                        chatPaddingH = ui.uiPack.layout.chatPaddingH,
                        chatPaddingV = ui.uiPack.layout.chatPaddingV,
                        chatBottomPadding = ui.uiPack.layout.chatBottomPadding,
                        messageSpacing = ui.uiPack.layout.messageSpacing,
                        emptyAvatarSize = ui.uiPack.layout.emptyAvatarSize,
                        codeBlockRadius = ui.uiPack.layout.codeBlockRadius,
                        codeBlockBorderAlpha = ui.uiPack.layout.codeBlockBorderAlpha,
                        types = ui.uiPack.types,
                        cornerRadius = ui.uiPack.theme.cornerRadius,
                        avatarShadow = ui.avatarShadow,
                        bubbleShadow = ui.bubbleShadow,
                        toolGroups = ui.uiPack.layout.toolGroups,
                        backends = ui.backends,
                        activeBackend = ui.activeBackend,
                        supportsBackends = ui.supportsBackends,
                        onSelectBackend = vm::selectBackend,
                        modifier = Modifier.weight(1f),
                        onSuggestion = { if (!ui.busy) vm.sendPrompt(it) },
                        onCopy = vm::copyText,
                        onToolModeAll = vm::setToolMode,
                        onLoadOlder = vm::loadOlderHistory,
                        onRetryHistory = vm::reloadHistory,
                        onVerifyTail = vm::verifyLastAssistant,
                        onLoadImages = { vm.requestImageRefs(it) },
                        locateMessageId = vm.locateMessageId,
                        locateMessageAt = vm.locateMessageAt,
                        onLocateConsumed = vm::clearLocate,
                        highlightIds = if (showConvSearch) convHitIds else emptySet(),
                        revealId = convReveal?.messageId,
                        hitQuery = vm.convQuery,
                        hitSnippet = convReveal?.snippet.orEmpty(),
                        hitKind = convReveal?.kind.orEmpty(),
                    )
                    }
                }
            }
            }
        }
        WindowLayer(ui.windows, vm)
        SheetWindows(ui.windows, vm)
        if (showSettings) {
            SettingsDialog(
                vm,
                ui,
                // Keep the settings dialog mounted under the page: closing the
                // page returns to the tab and scroll position the user left,
                // instead of dropping back to the chat.
                onOpenPacks = { showPackManager = true },
                onOpenStats = {
                    vm.refreshStats()
                    showStats = true
                },
                onOpenExtensions = {
                    vm.refreshExtensions(force = true)
                    showExtensions = true
                },
                onOpenWebDav = { showWebDav = true },
                onOpenArchive = { showArchive = true },
            ) { showSettings = false }
        }
        if (ui.providerManagerOpen) {
            ProviderManagerDialog(vm, ui) { vm.closeProviderManager() }
        }
        if (showStats) {
            StatsDialog(ui, onRefresh = vm::refreshStats) { showStats = false }
        }
        if (showExtensions) {
            ExtensionManagerDialog(ui, vm) { showExtensions = false }
        }
        if (showPackManager) {
            PackManagerDialog(vm, ui) { showPackManager = false }
        }
    }

    ui.pendingSwitch?.let { session ->
        val title = if (session.unsaved) {
        session.name.ifBlank { packText("session.newUnsaved", "新会话（还没发送）") }
    } else {
        session.name.ifBlank {
            session.preview.ifBlank { packText("session.untitled", "未命名会话") }
        }
    }
    val components = packComponents()
        PackAlertDialog(
            onDismissRequest = vm::cancelSwitch,
            shape = RoundedCornerShape(24.dp),
            containerColor = MaterialTheme.colorScheme.surface,
            title = { Text(packText("session.switchTitle", "切换会话")) },
            text = {
                Text(
                    packText(
                        "session.switchWarn",
                        "「{name}」最近 1 分钟内被修改，可能正被另一个 pig 进程使用。" +
                            "两个进程写同一个会话文件可能损坏它。",
                    ).replace("{name}", title),
                )
            },
            confirmButton = {
                TextButton(onClick = vm::confirmSwitch) {
                    Text(packText("session.switchConfirm", "仍要切换"))
                }
            },
            dismissButton = {
                TextButton(onClick = vm::cancelSwitch) {
                    Text(packText("session.cancel", "取消"))
                }
            },
        )
    }

    ui.pendingPackAction?.let { request ->
        PackAlertDialog(
            onDismissRequest = vm::cancelPackAction,
            shape = RoundedCornerShape(24.dp),
            containerColor = MaterialTheme.colorScheme.surface,
            title = { Text(packText("pack.actionTitle", "执行 pack 动作？")) },
            text = { Text(request.message) },
            confirmButton = {
                TextButton(onClick = vm::confirmPackAction) {
                    Text(packText("pack.actionConfirm", "执行"))
                }
            },
            dismissButton = {
                TextButton(onClick = vm::cancelPackAction) {
                    Text(packText("dialog.cancel", "取消"))
                }
            },
        )
    }
    ui.pending?.takeIf { !ui.pendingHidden }?.let { PendingDialog(it, vm) }
    // One full-screen image viewer for transcript and Markdown pictures.
    ImageViewerHost { image ->
        vm.saveChatImage(image.bitmap, image.mimeType)
        ImageViewer.close()
    }
    ModelPickerDialog(vm)
    ExtensionViewDialogs(vm, ui)
    if (showWebDav) {
        WebDavDialog(vm) { showWebDav = false }
    }
    if (showArchive) {
        ArchivedSessionsDialog(vm) { showArchive = false }
    }
    if (showQueue) {
        QueueDialog(
            queued = ui.queuedMessages,
            pendingCount = ui.pendingMessages,
            onEdit = { message ->
                // Taking it back is the only way to change a queued message:
                // pig has no edit-in-queue RPC, and once consumed it is part of
                // the session. Keep whatever the composer already held instead
                // of overwriting it, and stay open if the queue row is gone.
                if (vm.removeQueued(message)) {
                    val restored = if (draft.isBlank()) message.text else draft + "\n\n" + message.text
                    draft = restored
                    vm.setDraft(draftKey, restored)
                    showQueue = false
                }
            },
            onRemove = { vm.removeQueued(it) },
            onClear = vm::clearQueued,
            onDismiss = { showQueue = false },
        )
    }
    if (ui.setup) SetupDialog(ui, vm)
}

@Composable
private fun PigHeader(
    title: String,
    connected: Boolean,
    model: String,
    modelSwitching: Boolean,
    boundSubtitle: String?,
    boundUsage: String?,
    boundCache: String?,
    showUsage: Boolean,
    contextPercent: Double?,
    contextCompacted: Boolean,
    cacheHitRate: Double?,
    contextWindow: Int,
    contextTokens: Int,
    busy: Boolean,
    onMenu: () -> Unit,
    onModel: () -> Unit,
    onReconnect: () -> Unit,
    onStop: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val components = packComponents()
    Column(
        Modifier
            .fillMaxWidth()
            .background(scheme.background)
            .statusBarsPadding(),
    ) {
        Box(Modifier.fillMaxWidth()) {
            Box(
                Modifier
                    .matchParentSize()
                    .background(
                        Brush.verticalGradient(
                            listOf(scheme.primary.copy(alpha = 0.13f), Color.Transparent),
                        ),
                    ),
            )
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 4.dp, end = 6.dp, top = 6.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onMenu) {
                    Icon(
                        packIcon("menu", "menu"),
                        contentDescription = packText("a11y.menu", "菜单"),
                        tint = scheme.onSurfaceVariant,
                    )
                }
                if (components.showHeaderAvatar) {
                    BrandAvatar(components.headerAvatarSize.dp)
                    Spacer(Modifier.width(10.dp))
                }
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            title,
                            style = MaterialTheme.typography.titleLarge.copy(brush = brandBrush()),
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (components.showHeaderOnline) {
                            Spacer(Modifier.width(8.dp))
                            ConnectionDot(connected)
                            Spacer(Modifier.width(5.dp))
                            Text(
                                if (connected) {
                                    packText("header.online", "在线")
                                } else {
                                    packText("settings.offline", "离线")
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = if (connected) scheme.tertiary else scheme.onSurfaceVariant,
                            )
                        }
                    }
                    Spacer(Modifier.height(2.dp))
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .clickable(onClick = onModel)
                            .padding(top = 1.dp, bottom = 1.dp, end = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val modelText = boundSubtitle ?: model.ifBlank {
                            packText("header.modelEmpty", "点击选择模型")
                        }
                        Text(
                            if (modelSwitching) {
                                "$modelText · " + packText("model.switching", "切换中…")
                            } else {
                                modelText
                            },
                            modifier = Modifier.weight(1f, fill = false),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (connected) scheme.secondary else scheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (showUsage) {
                            if (boundUsage != null) {
                                Text(
                                    "  ·  $boundUsage",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = scheme.onSurfaceVariant,
                                )
                            } else if (contextCompacted) {
                                Text(
                                    "  ·  " + packText("header.compacted", "已压缩"),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = scheme.secondary,
                                )
                            } else {
                                val effectivePercent = contextPercent ?: if (contextWindow > 0) {
                                    contextTokens * 100.0 / contextWindow
                                } else {
                                    null
                                }
                                effectivePercent?.let { percent ->
                                    val usage = if (contextWindow > 0) {
                                        packText(
                                            "header.usage",
                                            "  ·  {percent}% · {used}/{window}",
                                        )
                                            .replace("{percent}", "%.0f".format(percent))
                                            .replace("{used}", formatTokens(contextTokens))
                                            .replace("{window}", formatTokens(contextWindow))
                                    } else {
                                        packText("header.usagePercent", "  ·  {percent}%")
                                            .replace("{percent}", "%.0f".format(percent))
                                    }
                                    Text(
                                        usage,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (percent >= 80) scheme.error else scheme.onSurfaceVariant,
                                    )
                                }
                            }
                            if (boundCache != null) {
                                Text(
                                    "  ·  $boundCache",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = scheme.onSurfaceVariant,
                                )
                            } else {
                                cacheHitRate?.let { rate ->
                                    Text(
                                        "  ·  " + packText("header.cache", "缓存 {rate}%")
                                            .replace("{rate}", "%.0f".format(rate)),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = scheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.width(2.dp))
                        Icon(
                            packIcon("chevronDown", "down"),
                            contentDescription = null,
                            modifier = Modifier.size(14.dp),
                            tint = scheme.onSurfaceVariant,
                        )
                    }
                }
                if (busy) {
                    IconButton(onClick = onStop) {
                        Icon(
                            packIcon("stop", "stop"),
                            contentDescription = packText("a11y.stop", "停止"),
                            tint = scheme.primary,
                        )
                    }
                }
                IconButton(onClick = onReconnect) {
                    Icon(
                        Icons.Default.Refresh,
                        contentDescription = packText("a11y.reconnect", "重连"),
                        tint = scheme.onSurfaceVariant,
                    )
                }
            }
        }
        Box(
            Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(
                    Brush.horizontalGradient(
                        listOf(
                            Color.Transparent,
                            scheme.primary.copy(alpha = 0.35f),
                            scheme.tertiary.copy(alpha = 0.25f),
                            Color.Transparent,
                        ),
                    ),
                ),
        )
    }
}

internal fun formatTokens(tokens: Int): String = when {
    tokens >= 1_000_000 -> "%.1f".format(tokens / 1_000_000f).removeSuffix(".0") + "M"
    tokens >= 1000 -> "${tokens / 1000}K"
    else -> "$tokens"
}
