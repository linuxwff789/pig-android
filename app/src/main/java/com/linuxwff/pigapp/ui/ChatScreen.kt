package com.linuxwff.pigapp.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.text.format.DateUtils
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlin.math.roundToInt
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Create
import androidx.compose.material.icons.filled.Lock
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import com.linuxwff.pigapp.AppLog
import com.linuxwff.pigapp.AppUiState
import com.linuxwff.pigapp.AppViewModel
import com.linuxwff.pigapp.BackupExporter
import com.linuxwff.pigapp.ChatMsg
import com.linuxwff.pigapp.ExtensionRow
import com.linuxwff.pigapp.I18n
import com.linuxwff.pigapp.LocalPackInfo
import com.linuxwff.pigapp.LogExporter
import com.linuxwff.pigapp.truncateForClipboard
import com.linuxwff.pigapp.NavItem
import com.linuxwff.pigapp.PIG_COMPAT_VERSION
import com.linuxwff.pigapp.PendingImage
import com.linuxwff.pigapp.QueuedMessage
import com.linuxwff.pigapp.RelayLauncher
import com.linuxwff.pigapp.Role
import com.linuxwff.pigapp.SearchHit
import com.linuxwff.pigapp.SessionInfo
import com.linuxwff.pigapp.TypeScale
import com.linuxwff.pigapp.UpdateChecker
import com.linuxwff.pigapp.compareVersionNames
import com.linuxwff.pigapp.UpdateInfo
import com.linuxwff.pigapp.UiLayout
import com.linuxwff.pigapp.UiRequest
import com.linuxwff.pigapp.UiSettingsLayout
import com.linuxwff.pigapp.UiSkin
import com.linuxwff.pigapp.UiToolCardAppearance
import com.linuxwff.pigapp.WebDavBackup
import com.linuxwff.pigapp.WebDavClient
import com.linuxwff.pigapp.formatChatTime
import com.linuxwff.pigapp.formatToolDuration
import com.linuxwff.pigapp.WebDavConfig
import com.linuxwff.pigapp.resolve
import com.linuxwff.pigapp.toolPresentation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
        val rest = trimmed.removePrefix("/")
        if (rest.contains(' ')) null else rest
    }
    LaunchedEffect(commandQuery != null) {
        if (commandQuery != null) vm.refreshCommands()
    }
    val commandMatches = remember(commandQuery, ui.commands) {
        if (commandQuery == null) {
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
        ModalNavigationDrawer(
            drawerState = drawerState,
            drawerContent = {
                ModalDrawerSheet(
                    modifier = Modifier.width(ui.uiPack.layout.sidebarWidthDp.dp),
                    drawerShape = RoundedCornerShape(drawerCorner.dp),
                    drawerContainerColor = Color.Transparent,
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
                                draft = "/${command.name} "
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
                            (ui.status.isNotBlank() || ui.extensionStatuses.isNotEmpty()),
                        enter = fadeIn() + expandVertically(),
                        exit = fadeOut() + shrinkVertically(),
                    ) {
                        StatusBar(ui.status, ui.extensionStatuses)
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
                        loadingHistory = ui.historyLoading,
                        loadingOlder = ui.historyLoadingOlder,
                        hasOlderHistory = ui.historyHasOlder,
                        streamingId = ui.streamingId,
                        hideThinking = ui.hideThinkingBlock,
                        showTimestamps = ui.showTimestamps,
                        toolMode = ui.toolMode.ifBlank { ui.uiPack.layout.toolCards },
                        assistantLabel = ui.uiPack.layout.assistantLabel,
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
                                contextPercent?.let { percent ->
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

@Composable
private fun SetupDialog(ui: AppUiState, vm: AppViewModel) {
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
private fun StatsDialog(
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

/** Built-in nav labels the relay's pack ships; a custom label stays as written. */
private fun builtinNavLabel(id: String): String? = when (id) {
    "providers" -> "模型供应商"
    else -> null
}

/** Localise a pack nav entry: known ids follow the interface language. */
@Composable
private fun packNavLabel(item: NavItem): String {
    val builtin = builtinNavLabel(item.id)
    return if (item.label.isBlank() || item.label == builtin) {
        packText("nav.${item.id}", builtin ?: item.label)
    } else {
        item.label
    }
}

/** The Chinese labels the app shipped before packs could declare their own sizes. */
private fun builtinSettingsSizeLabel(id: String): String? = when (id) {
    "compact" -> "紧凑"
    "standard" -> "标准"
    "large" -> "大"
    "full" -> "全屏"
    else -> null
}

@Composable
private fun SettingsDialog(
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

@Composable
private fun DrawerContent(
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
    val shownSessions = remember(ui.sessions, sessionQuery) {
        val query = sessionQuery.trim()
        if (query.isEmpty()) {
            ui.sessions
        } else {
            ui.sessions.filter { session ->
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
        // Compact bottom utility dock: quick skin switcher + Settings & UI Pack.
        if ("skinSwitcher" in modules &&
            ui.uiPack.layout.showSkinSwitcher &&
            ui.uiPack.layout.skinSwitcherPlacement in setOf("drawer", "both") &&
            ui.uiPack.skins.isNotEmpty()
        ) {
            SkinSwitcher(
                skins = ui.uiPack.skins,
                selectedId = ui.skinId,
                style = ui.uiPack.layout.skinSwitcherStyle,
                cornerRadius = corner,
                onPick = vm::selectSkin,
            )
        }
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
private fun PackManagerDialog(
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
private fun SkinSwitcher(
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

private fun navIcon(name: String) = when (name.lowercase()) {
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
private fun ReadOnlyBanner() {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(scheme.surfaceVariant.copy(alpha = 0.45f))
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            packIcon("history", "history"),
            contentDescription = null,
            modifier = Modifier.size(14.dp),
            tint = scheme.onSurfaceVariant,
        )
        Spacer(Modifier.width(6.dp))
        Text(
            packText("banner.readOnly", "历史会话 · 发送消息后启动后端"),
            style = MaterialTheme.typography.labelSmall,
            color = scheme.onSurfaceVariant,
        )
    }
}

/**
 * In-conversation finder, shown as a bar under the header. It is not a dialog:
 * tapping the transcript does not dismiss it, and the row highlights stay on
 * screen while the reader walks through the hits.
 */
@Composable
private fun ConversationSearchBar(
    vm: AppViewModel,
    onClose: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    // The hit list is a fixed-height panel that can be folded away: with
    // dozens of matches it otherwise covered the whole transcript.
    var resultsOpen by rememberSaveable { mutableStateOf(true) }
    Column(
        Modifier
            .fillMaxWidth()
            .background(scheme.surface)
            .padding(start = 12.dp, end = 2.dp, bottom = 6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = vm.convQuery,
                onValueChange = { vm.searchConversation(it) },
                modifier = Modifier
                    .weight(1f)
                    // Leaving the field (tapping the transcript, closing) should
                    // put the keyboard away instead of covering the messages.
                    .onFocusChanged { state -> if (!state.isFocused) keyboard?.hide() },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodySmall,
                shape = RoundedCornerShape(10.dp),
                placeholder = {
                    Text(
                        packText("chat.searchPlaceholder", "输入至少 2 个字…"),
                        style = MaterialTheme.typography.labelSmall,
                    )
                },
            )
            Text(
                text = buildString {
                    if (vm.convHits.isNotEmpty()) {
                        append(vm.convIndex + 1)
                        append('/')
                        append(vm.convHits.size)
                        append(if (resultsOpen) "  ▴" else "  ▾")
                    }
                },
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant,
                modifier = Modifier
                    .padding(horizontal = 4.dp)
                    .clickable(enabled = vm.convHits.isNotEmpty()) { resultsOpen = !resultsOpen },
            )
            if (vm.convLoading) {
                CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 1.5.dp)
            }
            IconButton(
                onClick = { vm.stepConversationHit(-1) },
                enabled = vm.convHits.isNotEmpty(),
                modifier = Modifier.size(32.dp),
            ) {
                Icon(
                    packIcon("up", "up"),
                    contentDescription = packText("chat.searchPrev", "上一条"),
                    modifier = Modifier.size(16.dp),
                )
            }
            IconButton(
                onClick = { vm.stepConversationHit(1) },
                enabled = vm.convHits.isNotEmpty(),
                modifier = Modifier.size(32.dp),
            ) {
                Icon(
                    packIcon("down", "down"),
                    contentDescription = packText("chat.searchNext", "下一条"),
                    modifier = Modifier.size(16.dp),
                )
            }
            IconButton(onClick = onClose, modifier = Modifier.size(32.dp)) {
                Icon(
                    packIcon("close", "close"),
                    contentDescription = packText("a11y.close", "关闭"),
                    modifier = Modifier.size(16.dp),
                )
            }
        }
        if (resultsOpen && vm.convHits.isNotEmpty()) {
            // Fixed height, not heightIn: the panel must not grow with the
            // number of matches (it would push the transcript away).
            LazyColumn(
                Modifier
                    .fillMaxWidth()
                    .height(180.dp)
                    .padding(top = 2.dp),
            ) {
                items(
                    vm.convHits,
                    key = { "${it.messageId}:${it.snippet.hashCode()}" },
                ) { hit ->
                    val selected = vm.convHits.getOrNull(vm.convIndex) == hit
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(
                                if (selected) scheme.primary.copy(alpha = 0.20f) else Color.Transparent,
                            )
                            .clickable {
                                // Tapping a hit is a commitment: put the
                                // keyboard away so the transcript is visible.
                                keyboard?.hide()
                                focusManager.clearFocus()
                                vm.openConversationHit(hit)
                            }
                            .padding(horizontal = 8.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            hitRoleLabel(hit),
                            style = MaterialTheme.typography.labelSmall,
                            color = scheme.primary,
                            modifier = Modifier.padding(end = 6.dp),
                        )
                        Box(Modifier.weight(1f)) {
                            HighlightedSnippet(
                                text = hit.snippet,
                                query = vm.convQuery,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 2,
                                color = scheme.onSurface,
                            )
                        }
                    }
                }
                if (vm.convHasMore) {
                    item(key = "conv-more") {
                        TextButton(
                            onClick = { vm.searchConversation(vm.convQuery, more = true) },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                packText("chat.searchMore", "加载更多"),
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                    }
                }
            }
        }
    }
    HorizontalDivider(color = scheme.outline.copy(alpha = 0.22f))
}

/** What a hit matched, as the reader sees that part of a turn. */
@Composable
private fun hitRoleLabel(hit: SearchHit): String = when (hit.kind) {
    "title" -> packText("search.titleHit", "会话标题")
    "thinking" -> packText("search.kindThinking", "思考")
    "tool" -> packText("search.kindTool", "工具")
    else -> if (hit.role == "user") {
        packText("role.user", "你")
    } else {
        packText("role.assistant", "助手")
    }
}


/**
 * Snippet text with every occurrence of [query] emphasized. The relay keeps
 * only ~30 characters around a match, and two lines are enough to show them,
 * so the highlighted word is never the part that gets folded away.
 */
@Composable
private fun HighlightedSnippet(
    text: String,
    query: String,
    style: TextStyle,
    maxLines: Int,
    color: Color,
) {
    val highlight = MaterialTheme.colorScheme.primary
    val onHighlight = MaterialTheme.colorScheme.onPrimary
    val annotated = remember(text, query, highlight, onHighlight) {
        buildAnnotatedString {
            append(text)
            val needle = query.trim()
            if (needle.length >= 2) {
                var start = text.indexOf(needle, ignoreCase = true)
                while (start >= 0) {
                    addStyle(
                        SpanStyle(
                            color = onHighlight,
                            background = highlight,
                            fontWeight = FontWeight.Bold,
                        ),
                        start,
                        start + needle.length,
                    )
                    start = text.indexOf(needle, start + needle.length, ignoreCase = true)
                }
            }
        }
    }
    Text(
        annotated,
        style = style.copy(color = color),
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun SearchHitRow(
    hit: SearchHit,
    query: String,
    cornerRadius: Int,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val roleLabel = hitRoleLabel(hit)
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(cornerRadius.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 7.dp),
    ) {
        Text(
            if (hit.kind == "title") {
                packText("search.titleHit", "会话标题")
            } else {
                buildString {
                    append(hit.sessionName.ifBlank { hit.sessionId.take(8) })
                    append(" · ")
                    append(roleLabel)
                }
            },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.labelSmall,
            color = scheme.primary,
        )
        HighlightedSnippet(
            text = hit.snippet,
            query = query,
            style = MaterialTheme.typography.bodySmall,
            maxLines = 2,
            color = scheme.onSurface,
        )
        if (hit.at > 0) {
            Text(
                DateUtils.getRelativeTimeSpanString(hit.at).toString(),
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant,
            )
        }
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
            Text(
                title,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyLarge,
                color = if (current) scheme.primary else scheme.onSurface,
            )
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

@Immutable
internal sealed interface ChatListItem {
    val key: String
    val contentType: String

    data class Single(val message: ChatMsg) : ChatListItem {
        override val key: String = message.id
        override val contentType: String = message.role.name
    }

    data class ToolGroup(
        val tools: List<ChatMsg>,
        /** Reasoning written between the calls; shown collapsed on the group. */
        val thinking: String = "",
    ) : ChatListItem {
        // Keep the key stable while more same-name tools are appended.
        override val key: String = "group:${tools.first().id}"
        override val contentType: String = "tool-group"
    }
}

/** Cards rendered at once when a tool group is expanded. */
private const val GROUP_PAGE = 25

/** Lines kept above a search hit when a tool result is windowed to it. */
private const val WINDOW_BEFORE_HIT = 12

/**
 * Reuses the [ChatListItem.Single] of messages whose [ChatMsg] instance did not
 * change. `messages` gets a new list every 50 ms while an answer streams, and a
 * fresh wrapper per message made every visible row recompose even though all
 * but the last message were untouched.
 */
internal fun buildChatListItems(
    messages: List<ChatMsg>,
    group: Boolean,
    singles: MutableMap<String, ChatListItem.Single>? = null,
): List<ChatListItem> {
    fun single(message: ChatMsg): ChatListItem {
        if (singles == null) return ChatListItem.Single(message)
        val cached = singles[message.id]
        if (cached != null && cached.message === message) return cached
        return ChatListItem.Single(message).also { singles[message.id] = it }
    }
    if (!group) {
        val out = ArrayList<ChatListItem>(messages.size)
        val live = HashSet<String>(messages.size)
        for (message in messages) {
            live.add(message.id)
            out.add(single(message))
        }
        if (singles != null && singles.size > live.size) singles.keys.retainAll(live)
        return out
    }
    val out = mutableListOf<ChatListItem>()
    var index = 0
    while (index < messages.size) {
        val message = messages[index]
        val name = message.toolName
        if (message.role == Role.TOOL && !name.isNullOrBlank()) {
            // Tool steps are separated by an assistant line that only carries
            // reasoning. Treating that line as a break meant a 100-call run was
            // never grouped, so collect it into the group instead.
            var end = index
            val tools = mutableListOf<ChatMsg>()
            val thinking = StringBuilder()
            while (end < messages.size) {
                val next = messages[end]
                if (next.role == Role.TOOL && next.toolName == name) {
                    tools.add(next)
                    end++
                    continue
                }
                if (next.role == Role.ASSISTANT && next.text.isBlank() && next.thinking.isNotBlank()) {
                    if (thinking.isNotEmpty()) thinking.append("\n\n")
                    thinking.append(next.thinking)
                    end++
                    continue
                }
                break
            }
            if (tools.size >= 2) {
                out.add(ChatListItem.ToolGroup(tools.toList(), thinking.toString()))
                index = end
                continue
            }
        }
        out.add(single(message))
        index++
    }
    if (singles != null && singles.size > messages.size) {
        singles.keys.retainAll(messages.mapTo(HashSet(messages.size)) { it.id })
    }
    return out
}

@Composable
private fun ToolGroupCard(
    tools: List<ChatMsg>,
    thinking: String,
    toolMode: String,
    cornerRadius: Int,
    showTimestamps: Boolean,
    onToolModeAll: (String) -> Unit,
    onLoadImages: (ChatMsg) -> Unit = {},
    onCopy: (String) -> Unit = {},
    /**
     * A search hit inside this group: open the group instead of leaving the
     * match behind the collapsed summary.
     */
    revealId: String? = null,
    /** The located hit is inside this group: open it (and one card). */
    reveal: Boolean = false,
    /** What kind of block the hit was: a thinking hit must not open a card. */
    hitKind: String = "",
    /** Text around the hit, used when the ids did not line up. */
    hitSnippet: String = "",
    /** The search term, to mark the reasoning shown above the group. */
    hitQuery: String = "",
    /**
     * The reader opened a card: stop auto-following the transcript. An opened
     * card is taller than the viewport, so the next tool result would scroll
     * them away from the card they just tapped.
     */
    onUserRead: () -> Unit = {},
) {
    val scheme = MaterialTheme.colorScheme
    val theme = packTheme()
    val appearance = LocalUiPack.current.layout.toolCard
    val name = tools.first().toolName ?: "tool"
    val running = tools.any { it.running }
    val errors = tools.count { it.isError }
    // A running group sums the finished calls and ticks the one still going,
    // so the header reads "3 calls · 2.4s" while it works instead of only after.
    var groupTick by remember(tools.first().id) { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(tools.first().id, running) {
        if (!running) return@LaunchedEffect
        while (true) {
            groupTick = System.currentTimeMillis()
            delay(1_000)
        }
    }
    val totalMs = tools.sumOf { tool ->
        if (tool.running && tool.at > 0L) {
            (groupTick - tool.at).coerceAtLeast(0L)
        } else {
            tool.toolDurationMs
        }
    }
    // LazyColumn disposes rows that leave the viewport; plain remember would
    // collapse the card the reader just opened as soon as they scroll away.
    var expanded by rememberSaveable(tools.first().id) { mutableStateOf(false) }
    // What the reader had before a hit opened this group: switching to another
    // hit (or closing the search) puts it back.
    var savedExpanded by remember(tools.first().id) { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(reveal) {
        if (reveal) {
            if (savedExpanded == null) savedExpanded = expanded
            expanded = true
        } else if (savedExpanded != null) {
            expanded = savedExpanded ?: false
            savedExpanded = null
        }
    }
    // Which card inside the group should open: the one the hit points at, else
    // the one whose text contains the hit snippet. A thinking hit never opens a
    // card -- that reasoning lives above the group.
    val revealedTool = if (!reveal || hitKind == "thinking") {
        null
    } else {
        val needle = hitSnippet.trim('…', ' ').replace(chatWhitespace, " ")
        val match = revealId?.let { id -> tools.firstOrNull { it.id == id || it.sourceId == id || it.resultSourceId == id } }
            ?: tools.firstOrNull { tool ->
                needle.isNotBlank() && (
                    tool.toolResult.replace(chatWhitespace, " ").contains(needle, ignoreCase = true) ||
                        tool.toolArgs.replace(chatWhitespace, " ").contains(needle, ignoreCase = true)
                    )
            }
        match ?: if (hitKind == "tool") tools.firstOrNull() else null
    }
    // Expanding a 130-call run must not build 130 cards (each parses its args
    // and result) on the frame that handles the tap.
    var showAll by rememberSaveable(tools.first().id) { mutableStateOf(false) }
    val surfaces = LocalPigSurfaces.current
    val groupRadius = if (appearance.groupRadius >= 0) appearance.groupRadius else 12
    val shape = RoundedCornerShape(groupRadius.dp)
    val groupStyle = appearance.styleFor(name)
    val groupBorder = BorderStroke(0.75.dp, surfaces.hairline)
    val groupBox = (appearance.iconBoxSize - 4).coerceAtLeast(18)
    val groupTitle = if (appearance.titleSize > 0) {
        MaterialTheme.typography.titleSmall.copy(fontSize = appearance.titleSize.sp)
    } else {
        MaterialTheme.typography.titleSmall
    }
    val groupChevron by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(PigMotion.CollapseMs, easing = PigMotion.collapseEasing),
        label = "toolGroupChevron",
    )
    Column(Modifier.fillMaxWidth()) {
    if (thinking.isNotBlank()) {
        ThinkingBlock(
            id = tools.first().id + ":group",
            parts = listOf(thinking),
            query = if (reveal && hitKind == "thinking") hitQuery else "",
            streaming = false,
            onOpen = onUserRead,
            reveal = reveal && hitKind == "thinking",
        )
        Spacer(Modifier.height(4.dp))
    }
    Surface(
        color = surfaces.cardFill,
        shape = shape,
        border = groupBorder,
        modifier = toolCardWidth(appearance).animateContentSize(
            animationSpec = tween(PigMotion.CollapseMs, easing = PigMotion.collapseEasing),
        ),
    ) {
        Column(Modifier.padding(appearance.groupPadding.dp)) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .pigPressable(onClick = {
                        onUserRead()
                        expanded = !expanded
                    })
                    .padding(horizontal = 2.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .size(groupBox.dp)
                        .clip(RoundedCornerShape(appearance.iconRadius.dp))
                        .background(packColor(groupStyle.iconBackground.ifBlank { appearance.iconBackground }).copy(alpha = appearance.iconAlpha)),
                    contentAlignment = Alignment.Center,
                ) {
                    if (running) {
                        ThinkingOrb(
                            color = packColor(groupStyle.iconTint.ifBlank { appearance.iconTint }),
                            size = 13.dp,
                        )
                    } else {
                        Icon(
                            packIcon("tool", "build"),
                            contentDescription = null,
                            modifier = Modifier.size(
                                (appearance.iconSize - 1).coerceAtLeast(8).dp,
                            ),
                            tint = packColor(groupStyle.iconTint.ifBlank { appearance.iconTint }),
                        )
                    }
                }
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    val headerLabel = packText("tool.groupHeader", "{tool} × {count}")
                        .replace("{tool}", name)
                        .replace("{count}", tools.size.toString())
                    if (running) {
                        ShimmerText(
                            text = headerLabel,
                            style = groupTitle,
                            color = packColor(groupStyle.titleColor.ifBlank { appearance.titleColor }),
                        )
                    } else {
                        Text(
                            headerLabel,
                            style = groupTitle,
                            color = packColor(groupStyle.titleColor.ifBlank { appearance.titleColor }),
                        )
                    }
                    Text(
                        buildString {
                            append(
                                packText("tool.groupCount", "{count} 次调用")
                                    .replace("{count}", tools.size.toString()),
                            )
                            val duration = formatToolDuration(totalMs)
                            if (duration.isNotBlank()) {
                                append(" · ")
                                append(duration)
                            }
                            if (errors > 0) {
                                append(" · ")
                                append(
                                    packText("tool.groupErrors", "{count} 失败")
                                        .replace("{count}", errors.toString()),
                                )
                            }
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
                Icon(
                    packIcon("chevronDown", "down"),
                    contentDescription = null,
                    modifier = Modifier
                        .size(16.dp)
                        .rotate(groupChevron),
                    tint = scheme.onSurfaceVariant,
                )
            }
            if (expanded) {
                Spacer(Modifier.height(6.dp))
                val limit = if (showAll) tools.size else GROUP_PAGE
                val hitIndex = revealedTool?.let { hit -> tools.indexOfFirst { it === hit } } ?: -1
                val windowStart = if (hitIndex >= limit) (hitIndex / limit) * limit else 0
                val window = tools.drop(windowStart).take(limit)
                if (windowStart > 0) {
                    Text(
                        packText("tool.skippedBefore", "已省略前面的 {count} 个调用")
                            .replace("{count}", windowStart.toString()),
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(6.dp))
                }
                window.forEachIndexed { index, tool ->
                    if (index > 0) Spacer(Modifier.height(6.dp))
                    ToolCard(
                        tool,
                        toolMode,
                        cornerRadius,
                        showTimestamps,
                        onToolModeAll,
                        onUserRead,
                        onNeedImages = { onLoadImages(tool) },
                        onCopy = onCopy,
                        reveal = tool === revealedTool,
                        query = if (tool === revealedTool) hitQuery else "",
                    )
                }
                // The paged window must contain the hit: with 130 calls in a
                // group and the match at #90, `take(25)` opened the group and
                // then showed nothing. The page the hit is in is shown instead,
                // and the rows before it are elided with a note.
                if (!showAll && tools.size > limit) {
                    TextButton(onClick = { showAll = true }) {
                        Text(
                            packText("tool.showAll", "显示全部 {count} 个")
                                .replace("{count}", tools.size.toString()),
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                }
            }
        }
    }
    }
}

@Composable
private fun MessageList(
    messages: List<ChatMsg>,
    busy: Boolean,
    loadingHistory: Boolean,
    loadingOlder: Boolean,
    hasOlderHistory: Boolean,
    streamingId: String?,
    hideThinking: Boolean,
    showTimestamps: Boolean,
    toolMode: String,
    assistantLabel: String,
    chatPaddingH: Int,
    chatPaddingV: Int,
    chatBottomPadding: Int,
    messageSpacing: Int,
    emptyAvatarSize: Int,
    codeBlockRadius: Int,
    codeBlockBorderAlpha: Float,
    types: TypeScale,
    cornerRadius: Int,
    avatarShadow: Boolean,
    bubbleShadow: Boolean,
    toolGroups: Boolean,
    modifier: Modifier = Modifier,
    onSuggestion: (String) -> Unit,
    onCopy: (String) -> Unit,
    onToolModeAll: (String) -> Unit,
    onLoadOlder: () -> Unit,
    onRetryHistory: () -> Unit,
    onVerifyTail: () -> Unit,
    onLoadImages: (ChatMsg) -> Unit = {},
    locateMessageId: String? = null,
    onLocateConsumed: () -> Unit = {},
    /** Timestamp of the locate target, matching [ChatMsg.at]. */
    locateMessageAt: Long = 0L,
    /** Session-file ids of every current search hit, tinted while the search
     *  bar is open. */
    highlightIds: Set<String> = emptySet(),
    /** The hit the reader is on: its row expands and shows [hitSnippet]. */
    revealId: String? = null,
    hitQuery: String = "",
    hitSnippet: String = "",
    hitKind: String = "",
) {
    val listState = rememberLazyListState()
    val focusManager = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val chrome = LocalUiPack.current.layout.chrome
    val packThemeValues = LocalUiPack.current.theme
    val fabBackground = packColor(chrome.fabBackground).copy(alpha = chrome.fabBackgroundAlpha)
    val fabTint = packColor(chrome.fabTint).copy(alpha = chrome.fabTintAlpha)
    var autoScroll by remember { mutableStateOf(true) }
    var lastUserMessageId by remember { mutableStateOf("") }
    // Rows currently in long-press selection mode. New tokens must not scroll
    // the text out from under the drag handles.
    val selectingRows = remember { mutableStateMapOf<String, Boolean>() }
    // Derived so scrolling (which recycles rows) does not read the whole map on
    // every recomposition; a row that was never selected holds no entry.
    val anySelection by remember { derivedStateOf { selectingRows.isNotEmpty() } }
    // Where the reader was before an older page was prepended.
    var olderAnchor by remember { mutableStateOf<OlderAnchor?>(null) }
    // Older pages one locate may pull before giving up on a stale message id.
    var locatePages by remember { mutableStateOf(0) }
    LaunchedEffect(locateMessageId, locateMessageAt) { locatePages = 0 }
    // The list key of the row the locator last landed on. Matching by key (not
    // by message id) keeps expand/highlight correct when the locator had to
    // fall back to the snippet text.
    var revealedKey by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(highlightIds) {
        // The search ended: drop the reveal so folded rows return to normal.
        if (highlightIds.isEmpty()) revealedKey = null
    }
    var pulled by remember { mutableStateOf(0f) }
    var pullArmed by remember { mutableStateOf(true) }
    val pullThreshold = with(LocalDensity.current) { 120.dp.toPx() }
    val last = messages.lastOrNull()
    val showTyping = busy && (
        last == null ||
            last.role == Role.USER ||
            (last.role == Role.ASSISTANT && last.text.isBlank() && last.thinking.isBlank() &&
                last.images.isEmpty())
        )
    // The waiting pill counts from the moment the turn began waiting, not from
    // every recomposition, so the elapsed label ticks up instead of resetting.
    var typingStart by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(showTyping) {
        if (showTyping) typingStart = System.currentTimeMillis()
    }
    // Follow new output only while the reader is parked at the bottom. Only a
    // real drag from the user pauses following. Watching isScrollInProgress
    // instead caught every programmatic scroll that was interrupted mid-way
    // (a new token arrives while the list is still animating), which silently
    // pinned the view and made long answers look like they stopped halfway.
    // Sending is not a drag: the reader may have scrolled up to re-read
    // something, and the new bubble must still come into view.
    LaunchedEffect(last?.id) {
        val latest = messages.lastOrNull() ?: return@LaunchedEffect
        if (latest.role == Role.USER && latest.id != lastUserMessageId) {
            lastUserMessageId = latest.id
            autoScroll = true
        }
    }
    val dragged by listState.interactionSource.collectIsDraggedAsState()
    LaunchedEffect(dragged) {
        if (dragged) {
            if (autoScroll) AppLog.event("scroll", "follow off (drag)")
            autoScroll = false
        } else if (!listState.canScrollForward) {
            autoScroll = true
        }
    }
    LaunchedEffect(listState) {
        launch {
            snapshotFlow { listState.canScrollForward }.collect { canForward ->
                if (!canForward) autoScroll = true
            }
        }
    }

    LaunchedEffect(
        messages.size,
        last?.text?.length,
        last?.thinking?.length,
        last?.toolResult?.length,
        last?.images?.size,
        showTyping,
        anySelection,
    ) {
        if (messages.isNotEmpty() && autoScroll && olderAnchor == null && !anySelection) {
            // A finished message can land in one jump (the streaming text is
            // replaced by the full one). The list still holds the height it
            // measured for the shorter text at that instant, so a single
            // scrollToItem stops short and the tail stays below the fold until
            // something else scrolls. Re-pin after the item is measured, and
            // stop as soon as the list is already at the bottom.
            repeat(3) {
                val last = (listState.layoutInfo.totalItemsCount - 1).coerceAtLeast(0)
                runCatching { listState.scrollToItem(last, Int.MAX_VALUE) }
                withFrameNanos { }
                if (!listState.canScrollForward) return@LaunchedEffect
            }
        }
    }

    // Prepending an older page shifts every item down; put the reader back on
    // the row they were looking at instead of leaving them at the new top.
    LaunchedEffect(listState) {
        snapshotFlow { listState.layoutInfo.totalItemsCount }.collect { total ->
            val pending = olderAnchor ?: return@collect
            if (total <= pending.total) return@collect
            olderAnchor = null
            // The anchor is applied to whatever the list holds now. A row can
            // have gone between the pull and the page (a filter, a session
            // switch); scrollBy(-1) is then a crash, so clamp to the list.
            val target = (pending.index + (total - pending.total)).coerceIn(0, (total - 1).coerceAtLeast(0))
            listState.scrollToItem(target, pending.offset)
        }
    }
    // A page that comes back without adding items must not leave an anchor
    // behind: a later message arriving would scroll the reader somewhere else.
    LaunchedEffect(olderAnchor) {
        val pending = olderAnchor ?: return@LaunchedEffect
        delay(8_000)
        if (olderAnchor === pending) olderAnchor = null
    }
    // Re-arm the pull once the page has landed, so a second pull is not dead.
    LaunchedEffect(loadingHistory) {
        if (!loadingHistory) {
            pulled = 0f
            pullArmed = true
        }
    }

    // Pulling past the top asks for the next older page: no button to hunt for.
    // The pull is consumed so the overscroll stretch does not swallow it first.
    val olderPageConnection = remember(hasOlderHistory, loadingHistory, pullThreshold) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source != NestedScrollSource.UserInput) return Offset.Zero
                if (available.y < 0f) {
                    pulled = 0f
                    pullArmed = true
                    return Offset.Zero
                }
                if (available.y == 0f || !hasOlderHistory) return Offset.Zero
                if (listState.canScrollBackward) return Offset.Zero
                pulled += available.y
                if (pullArmed && pulled >= pullThreshold) {
                    pulled = 0f
                    pullArmed = false
                    if (!loadingHistory) {
                        olderAnchor = OlderAnchor(
                            listState.firstVisibleItemIndex,
                            listState.firstVisibleItemScrollOffset,
                            listState.layoutInfo.totalItemsCount,
                        )
                        onLoadOlder()
                        // If loadOlderHistory declines (already at the oldest
                        // page, or a request was rejected by relay limits)
                        // loadingHistory never flips, so the effect below
                        // would leave pullArmed=false forever and later pulls
                        // would look dead. Re-arm after the gesture settles.
                        scope.launch {
                            delay(800)
                            pulled = 0f
                            pullArmed = true
                        }
                    }
                }
                return Offset(0f, available.y)
            }
        }
    }

    // "Already at the bottom, keep dragging up" asks pig for the tail once. It is
    // the manual fallback for a bubble showing less than the transcript holds,
    // so it is armed per turn and only after the reader leaves the bottom again.
    var pushArmed by remember { mutableStateOf(true) }
    var pushed by remember { mutableStateOf(0f) }
    LaunchedEffect(busy) {
        pushed = 0f
        pushArmed = !busy
    }
    LaunchedEffect(listState) {
        snapshotFlow { listState.canScrollForward }.collect { canForward ->
            if (canForward) {
                pushed = 0f
                pushArmed = !busy
            }
        }
    }
    val tailVerifyConnection = remember(busy, pullThreshold) {
        object : NestedScrollConnection {
            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource,
            ): Offset {
                if (source != NestedScrollSource.UserInput) return Offset.Zero
                if (busy || !pushArmed) return Offset.Zero
                // A fling that merely reaches the end must not fire it: only
                // dragging further once the list cannot move counts.
                if (listState.canScrollForward) {
                    pushed = 0f
                    return Offset.Zero
                }
                if (available.y >= 0f) {
                    pushed = 0f
                    return Offset.Zero
                }
                pushed += -available.y
                if (pushed >= pullThreshold) {
                    pushed = 0f
                    pushArmed = false
                    onVerifyTail()
                }
                return Offset.Zero
            }
        }
    }

    if (messages.isEmpty()) {
        if (loadingHistory) {
            HistoryLoadingState(onRetry = onRetryHistory)
        } else {
            EmptyState(onSuggestion, emptyAvatarSize)
        }
        return
    }

    val singleItems = remember { HashMap<String, ChatListItem.Single>() }
    val displayItems = remember(messages, toolGroups, showTyping) {
        buildChatListItems(messages, toolGroups, singleItems).filterNot { item ->
            // The empty assistant placeholder and TypingRow are the same turn;
            // rendering both showed "…" plus animated dots.
            showTyping && item is ChatListItem.Single &&
                item.message.role == Role.ASSISTANT &&
                item.message.text.isBlank() && item.message.thinking.isBlank() &&
                item.message.images.isEmpty()
        }
    }

    // A hit picked in history search: scroll its row into view. The effect
    // re-runs when the list grows, so a message that arrived with a later page
    // (or with the session switch) is still revealed.
    LaunchedEffect(
        locateMessageId,
        locateMessageAt,
        displayItems.size,
        hasOlderHistory,
        loadingOlder,
    ) {
        val target = locateMessageId
        val locateAt = locateMessageAt
        // Either an id or a timestamp is enough: relays that predate the id
        // tagging only send the message time.
        if (target == null && locateAt == 0L) return@LaunchedEffect
        // An id is exact; the timestamp and the snippet are the fallbacks for
        // a relay that predates the id tagging. They are tried one at a time,
        // never mixed: two tool results written in the same millisecond share
        // a timestamp, and a tool card keeps the call's time, not the
        // result's, so a timestamp match next to an id match pointed at the
        // wrong row.
        fun byId(item: ChatListItem): Boolean = when (item) {
            is ChatListItem.Single ->
                item.key == target || item.message.sourceId == target ||
                    item.message.resultSourceId == target || item.message.id == target
            is ChatListItem.ToolGroup ->
                item.tools.any { it.id == target || it.sourceId == target || it.resultSourceId == target }
        }
        fun byTime(item: ChatListItem): Boolean = when (item) {
            is ChatListItem.Single -> item.message.at == locateAt
            is ChatListItem.ToolGroup -> item.tools.any { it.at == locateAt }
        }
        var index = when {
            target != null -> displayItems.indexOfFirst(::byId)
            locateAt > 0 -> displayItems.indexOfFirst(::byTime)
            else -> -1
        }
        // With a session id in hand the snippet is only a hint: the same
        // text can occur in several tool outputs (a subagent's report is
        // quoted in more than one place), and the row the snippet matches
        // first is not necessarily the one that was clicked. The snippet
        // may point at a row, but only when the id is unknown (a relay that
        // predates the id tagging) does that count as a locate.
        // The snippet is the last fallback, for a relay that sends neither.
        if (index < 0 && target == null && locateAt == 0L && hitSnippet.isNotBlank()) {
            // Match the snippet text itself, whitespace-normalized on both sides.
            val needle = hitSnippet.trim('…', ' ').replace(chatWhitespace, " ")
            if (needle.length >= 6) {
                index = displayItems.indexOfFirst { item ->
                    when (item) {
                        is ChatListItem.Single -> item.message.matchesSnippet(needle)
                        is ChatListItem.ToolGroup ->
                            item.thinking.replace(chatWhitespace, " ").contains(needle, ignoreCase = true) ||
                                item.tools.any { it.matchesSnippet(needle) }
                    }
                }
            }
        }
        if (index >= 0) {
            AppLog.event("search", "locate id=$target at=$locateAt -> $index/${displayItems.size}")
        } else {
            // Diagnostics for a hit that did not line up with any row: what
            // the locator had to work with, so a mismatch can be read off the
            // device instead of guessed at. Paging follows below.
            // Diagnostics for a hit that did not line up with any row: whether
            // the id is on the transcript at all, and a few ids near the top.
            val anySource = displayItems.asSequence()
                .flatMap { item ->
                    when (item) {
                        is ChatListItem.Single -> sequenceOf(item.message)
                        is ChatListItem.ToolGroup -> item.tools.asSequence()
                    }
                }
                .any { it.sourceId == target || it.resultSourceId == target }
            val toolIds = displayItems.asSequence()
                .flatMap { item ->
                    when (item) {
                        is ChatListItem.Single -> sequenceOf(item.message)
                        is ChatListItem.ToolGroup -> item.tools.asSequence()
                    }
                }
                .mapNotNull { it.resultSourceId.ifBlank { null } }
                .take(6).toList()
            AppLog.event(
                "search",
                "locate miss id=$target at=$locateAt kind=$hitKind items=${displayItems.size} " +
                    "onTranscript=$anySource snippet=${hitSnippet.take(40)} resultIds=$toolIds",
            )
        }
        if (index >= 0) {
            revealedKey = displayItems[index].key
            // Any page that was being pulled has served its purpose; dropping
            // the anchor stops a later prepend from yanking the view away.
            olderAnchor = null
            // Do not fight the reader: streaming output must not pull the
            // view back to the tail right after locating an older message.
            autoScroll = false
            // Center the row, then keep re-centering while its folded content
            // (tool card / thinking block) expands and changes its height.
            runCatching { listState.scrollToItem(index) }
            // A reasoning hit lives at the top of its row. Centering a row that
            // is taller than the screen pushes that block off the top, so for
            // thinking hits keep the row's top edge in view instead.
            val centerRow = hitKind != "thinking"
            repeat(6) {
                withFrameNanos { }
                delay(45)
                val layout = listState.layoutInfo
                val info = layout.visibleItemsInfo
                    .firstOrNull { it.index == index } ?: return@repeat
                val viewport = layout.viewportSize.height
                if (viewport <= 0) return@repeat
                val delta = if (centerRow) {
                    info.offset + info.size / 2 - viewport / 2
                } else {
                    info.offset
                }
                if (delta == 0) return@repeat
                runCatching { listState.scrollBy(delta.toFloat()) }
            }
            // A tool hit opens a card that is taller than the screen, with the
            // result block at its bottom. Centring the row shows the card's
            // header; the marked block then brings itself into view with the
            // minimum scroll and parks on the composer edge. Scroll instead so
            // the block sits in the upper half: offset the row by the part of
            // its height that would otherwise hang below 55% of the viewport.
            if (hitKind == "tool") {
                // The result is windowed to start a dozen lines above the hit,
                // and the card's header sits above that. Put the card's top a
                // little under the viewport's top edge so the header, the
                // arguments and the first lines of the result -- with the
                // mark -- are all on screen, and keep re-aiming while the
                // wrapped result lays out and the card changes height.
                var lastSize = -1
                repeat(8) {
                    withFrameNanos { }
                    delay(50)
                    val layout = listState.layoutInfo
                    val info = layout.visibleItemsInfo.firstOrNull { it.index == index } ?: return@repeat
                    val viewport = layout.viewportSize.height
                    if (viewport <= 0) return@repeat
                    if (info.size == lastSize) return@repeat
                    lastSize = info.size
                    val offset = info.offset - (viewport * 0.08f).toInt()
                    if (offset != 0) runCatching { listState.scrollBy(offset.toFloat()) }
                }
            }
            onLocateConsumed()
            return@LaunchedEffect
        }
        // The hit may be older than the loaded window: keep pulling pages
        // until it appears. The cap stops a stale id from walking the whole
        // history one page at a time.
        if (hasOlderHistory && !loadingOlder && locatePages < 12) {
            locatePages++
            // Prepending shifts every index. Without this anchor LazyColumn
            // keeps the old index and the reader ends up looking at a much
            // older turn while their place moves down the list.
            // A search fired before the list has laid out reports -1 here;
            // the anchor is relative, so 0 keeps the reader at the top.
            olderAnchor = OlderAnchor(
                listState.firstVisibleItemIndex.coerceAtLeast(0),
                listState.firstVisibleItemScrollOffset,
                listState.layoutInfo.totalItemsCount,
            )
            onLoadOlder()
        } else if (!hasOlderHistory || locatePages >= 12) {
            onLocateConsumed()
        }
    }

    val topScrolled by remember {
        derivedStateOf {
            listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 12
        }
    }
    val topVeilAlpha by animateFloatAsState(
        targetValue = if (topScrolled) 1f else 0f,
        animationSpec = tween(220),
        label = "topVeil",
    )
    val bottomVeilAlpha by animateFloatAsState(
        targetValue = if (!autoScroll) 1f else 0f,
        animationSpec = tween(220),
        label = "bottomVeil",
    )

    Box(modifier.fillMaxWidth()) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                // Tapping the transcript drops the search field's focus, which
                // hides the keyboard (see onFocusChanged on the field).
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            if (event.type == PointerEventType.Press) focusManager.clearFocus()
                        }
                    }
                }
                .nestedScroll(olderPageConnection)
                .nestedScroll(tailVerifyConnection),
            contentPadding = PaddingValues(
                start = chatPaddingH.dp,
                end = chatPaddingH.dp,
                top = chatPaddingV.dp,
                bottom = chatBottomPadding.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(messageSpacing.dp),
        ) {
            items(displayItems, key = { it.key }, contentType = { it.contentType }) { item ->
                // The row the reader located is the one that expands; matching
                // by its list key keeps this correct even when a relay's ids
                // did not line up (the locator fell back to the snippet text).
                val revealed = revealedKey != null && item.key == revealedKey
                val matched = when (item) {
                    is ChatListItem.Single ->
                        item.message.id in highlightIds || item.message.sourceId in highlightIds ||
                            item.message.resultSourceId in highlightIds
                    is ChatListItem.ToolGroup ->
                        item.tools.any {
                            it.id in highlightIds || it.sourceId in highlightIds ||
                                it.resultSourceId in highlightIds
                        }
                }
                val shape = RoundedCornerShape(cornerRadius.dp)
                val tint = when {
                    revealed -> MaterialTheme.colorScheme.primary.copy(alpha = 0.26f)
                    matched -> MaterialTheme.colorScheme.primary.copy(alpha = 0.13f)
                    else -> Color.Transparent
                }
                Box(
                    Modifier
                        .fillMaxWidth()
                        .then(
                            when {
                                revealed -> Modifier
                                    .clip(shape)
                                    .background(tint)
                                    .border(
                                        1.5.dp,
                                        MaterialTheme.colorScheme.primary.copy(alpha = 0.55f),
                                        shape,
                                    )
                                matched -> Modifier
                                    .clip(shape)
                                    .background(tint)
                                else -> Modifier
                            },
                        ),
                ) {
                Column(Modifier.fillMaxWidth()) {
                when (item) {
                    is ChatListItem.Single -> MessageRow(
                        message = item.message,
                        matched = matched,
                        assistantLabel = assistantLabel,
                        toolMode = toolMode,
                        types = types,
                        cornerRadius = cornerRadius,
                        codeBlockRadius = codeBlockRadius,
                        codeBlockBorderAlpha = codeBlockBorderAlpha,
                        streaming = item.message.id == streamingId,
                        hideThinking = hideThinking,
                        showTimestamps = showTimestamps,
                        selecting = selectingRows[item.message.id] == true,
                        onSelectingChange = { on ->
                            if (on) {
                                selectingRows[item.message.id] = true
                            } else {
                                selectingRows.remove(item.message.id)
                            }
                        },
                        avatarShadow = avatarShadow,
                        bubbleShadow = bubbleShadow,
                        onCopy = onCopy,
                        onToolModeAll = onToolModeAll,
                        onNeedImages = { onLoadImages(item.message) },
                        reveal = revealed,
                        hitQuery = hitQuery,
                        hitKind = hitKind,
                        // Expanding a tool card or a group is not a scroll: it must
                        // not stop the transcript from following the answer. Only a
                        // real drag pauses following (see the dragged effect above);
                        // tapping "back to bottom" resumes it.
                        onUserRead = {},
                    )
                    is ChatListItem.ToolGroup -> ToolGroupCard(
                        tools = item.tools,
                        thinking = item.thinking,
                        toolMode = toolMode,
                        cornerRadius = cornerRadius,
                        showTimestamps = showTimestamps,
                        onToolModeAll = onToolModeAll,
                        onUserRead = {},
                        onLoadImages = onLoadImages,
                        onCopy = onCopy,
                        revealId = revealId,
                        reveal = revealed,
                        hitKind = hitKind,
                        hitSnippet = hitSnippet,
                        hitQuery = hitQuery,
                    )
                }
                }
                }
            }
            if (showTyping) {
                item(key = "typing") {
                    TypingRow(assistantLabel, avatarShadow, typingStart)
                }
            }
        }
        // Feedback while a page is in flight; kept out of the list so it cannot
        // shift item indices underneath the scroll anchor above.
        AnimatedVisibility(
            visible = loadingOlder,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 6.dp),
            enter = fadeIn(),
            exit = fadeOut(),
        ) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(cornerRadius),
                shadowElevation = 3.dp,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(11.dp),
                        strokeWidth = 1.5.dp,
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        packText("chat.loadingOlder", "正在载入更早的消息…"),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        ScrollEdgeVeil(
            fromTop = true,
            intensity = topVeilAlpha,
            modifier = Modifier.align(Alignment.TopCenter),
            height = 18.dp,
        )
        ScrollEdgeVeil(
            fromTop = false,
            intensity = bottomVeilAlpha,
            modifier = Modifier.align(Alignment.BottomCenter),
            height = 24.dp,
        )
        AnimatedVisibility(
            visible = !autoScroll,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 14.dp, bottom = 12.dp),
            enter = fadeIn(tween(180)) + slideInVertically(tween(240)) { it / 2 } + scaleIn(tween(220), initialScale = 0.88f),
            exit = fadeOut(tween(150)) + slideOutVertically(tween(180)) { it / 2 } + scaleOut(tween(160), targetScale = 0.9f),
        ) {
            GlassSurface(
                tier = GlassTier.Chrome,
                shape = CircleShape,
                elevation = 6.dp,
                onClick = {
                    scope.launch {
                        AppLog.event("scroll", "follow on (pill)")
                        autoScroll = true
                        runCatching {
                            listState.animateScrollToItem(
                                (listState.layoutInfo.totalItemsCount - 1).coerceAtLeast(0),
                                Int.MAX_VALUE,
                            )
                        }
                    }
                },
            ) {
                Row(
                    Modifier.padding(horizontal = 13.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        packIcon("chevronDown", "down"),
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        packText("chat.jumpBottom", "回到底部"),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    }
}

/** Whitespace-normalized containment for the snippet fallback. */
private val chatWhitespace = Regex("\\s+")

private fun ChatMsg.matchesSnippet(needle: String): Boolean {
    fun hit(value: String): Boolean =
        value.isNotEmpty() && value.replace(chatWhitespace, " ").contains(needle, ignoreCase = true)
    return hit(text) || hit(thinking) || hit(toolResult)
}

/** Scroll position captured before an older page was prepended. */
private data class OlderAnchor(val index: Int, val offset: Int, val total: Int)

/**
 * Shown instead of the empty state while the first history page is in flight:
 * a blank transcript reads as "this session has no messages".
 */
@Composable
private fun HistoryLoadingState(onRetry: () -> Unit) {
    var slow by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(6_000)
        slow = true
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        CircularProgressIndicator(
            modifier = Modifier.size(22.dp),
            strokeWidth = 2.dp,
        )
        Spacer(Modifier.height(12.dp))
        Text(
            packText("chat.loadingHistory", "正在读取历史会话…"),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (slow) {
            Spacer(Modifier.height(4.dp))
            Text(
                packText("chat.loadingHistorySlow", "比平时慢，relay 可能没有响应"),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
            )
            TextButton(onClick = onRetry) {
                Text(
                    packText("chat.retryHistory", "重试"),
                    style = MaterialTheme.typography.labelSmall,
                )
            }
        }
    }
}

@Composable
private fun toolSurfaceColor(appearance: com.linuxwff.pigapp.UiToolCardAppearance): Color {
    val scheme = MaterialTheme.colorScheme
    val base = when (appearance.background) {
        "surfaceVariant" -> scheme.surfaceVariant
        "background" -> scheme.background
        "transparent" -> Color.Transparent
        else -> scheme.surface
    }
    return base.copy(alpha = appearance.backgroundAlpha)
}

@Composable
private fun EmptyState(onSuggestion: (String) -> Unit, avatarSize: Int) {
    val scheme = MaterialTheme.colorScheme
    val surfaces = LocalPigSurfaces.current
    val components = packComponents()
    val packSuggestions = packText(
        "empty.suggestions",
        "这个项目是做什么的？|看看有哪些可以改进的地方|帮我跑一下测试|检查最近一次提交的改动",
    ).split("|").map { it.trim() }.filter { it.isNotEmpty() }.take(4)
    val cardIcons = listOf(
        Icons.Default.FolderOpen to scheme.tertiary,
        Icons.Default.AutoAwesome to scheme.primary,
        Icons.Default.Terminal to scheme.secondary,
        Icons.Default.Code to scheme.primary,
    )
    Box(
        Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp, vertical = 18.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier.widthIn(max = 420.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            StaggeredReveal(index = 0, riseDp = 12.dp) {
                Box(contentAlignment = Alignment.Center) {
                    Box(
                        Modifier
                            .size(108.dp)
                            .clip(CircleShape)
                            .background(
                                Brush.radialGradient(
                                    listOf(
                                        scheme.primary.copy(alpha = if (surfaces.isDark) 0.24f else 0.16f),
                                        Color.Transparent,
                                    ),
                                ),
                            ),
                    )
                    BrandAvatar(avatarSize.coerceAtLeast(48).dp)
                }
            }
            Spacer(Modifier.height(14.dp))
            StaggeredReveal(index = 1, riseDp = 10.dp) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        packText("empty.title", "开始聊天"),
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = LocalUiPack.current.layout.chrome.emptyTitleColor
                            .takeIf { it.isNotBlank() }
                            ?.let { packColor(it) }
                            ?: scheme.onBackground,
                    )
                    if (components.showSuggestions) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            packText("empty.hint", "在下面输入，或试试："),
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurfaceVariant,
                        )
                    }
                }
            }
            if (components.showSuggestions && packSuggestions.isNotEmpty()) {
                Spacer(Modifier.height(22.dp))
                val rows = packSuggestions.chunked(2)
                Column(
                    Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    rows.forEachIndexed { rowIdx, rowItems ->
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            rowItems.forEachIndexed { colIdx, text ->
                                val idx = rowIdx * 2 + colIdx
                                val (icon, tint) = cardIcons[idx % cardIcons.size]
                                StaggeredReveal(
                                    index = idx + 2,
                                    riseDp = 12.dp,
                                    modifier = Modifier.weight(1f),
                                ) {
                                    GlassSurface(
                                        tier = GlassTier.Card,
                                        shape = RoundedCornerShape(16.dp),
                                        elevation = 0.dp,
                                        onClick = { onSuggestion(text) },
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Row(
                                            Modifier
                                                .fillMaxWidth()
                                                .heightIn(min = 66.dp)
                                                .padding(horizontal = 12.dp, vertical = 12.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Box(
                                                Modifier
                                                    .size(30.dp)
                                                    .clip(RoundedCornerShape(9.dp))
                                                    .background(tint.copy(alpha = 0.16f)),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                Icon(
                                                    icon,
                                                    contentDescription = null,
                                                    modifier = Modifier.size(16.dp),
                                                    tint = tint,
                                                )
                                            }
                                            Spacer(Modifier.width(10.dp))
                                            Text(
                                                text,
                                                style = MaterialTheme.typography.bodySmall,
                                                fontWeight = FontWeight.Medium,
                                                color = scheme.onSurface,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                }
                            }
                            if (rowItems.size == 1) {
                                Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CopyButton(onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1_200)
            copied = false
        }
    }
    Box(
        Modifier
            .size(28.dp)
            .clip(CircleShape)
            .pigPressable(onClick = {
                onClick()
                copied = true
            }),
        contentAlignment = Alignment.Center,
    ) {
        AnimatedContent(
            targetState = copied,
            transitionSpec = {
                (fadeIn(tween(140)) + scaleIn(initialScale = 0.72f)) togetherWith
                    (fadeOut(tween(110)) + scaleOut(targetScale = 0.72f))
            },
            label = "copyFeedback",
        ) { isCopied ->
            Icon(
                packIcon(if (isCopied) "check" else "copy", if (isCopied) "check" else "copy"),
                contentDescription = packText("a11y.copy", "复制"),
                modifier = Modifier.size(14.dp),
                tint = if (isCopied) scheme.tertiary else scheme.onSurfaceVariant.copy(alpha = 0.78f),
            )
        }
    }
}

/**
 * The model's visible reasoning. Collapsed by default (a phone screen is not
 * the place for a 3k-character chain of thought), auto-expanded while the block
 * is still streaming so the wait has something to show. Tapping remembers the
 * choice for that message only.
 */
@Composable
private fun ThinkingBlock(
    id: String,
    parts: List<String>,
    query: String,
    streaming: Boolean,
    onOpen: () -> Unit = {},
    /** A search hit lives in this block: show it even when thinking is hidden. */
    reveal: Boolean = false,
) {
    val style = LocalUiPack.current.layout.thinking
    if (!style.show) return
    val shown = parts.filter { it.isNotBlank() }
    if (shown.isEmpty()) return
    val base = style.title.ifBlank { packText("chat.thinking", "思考") }
    Column(Modifier.fillMaxWidth()) {
        shown.forEachIndexed { index, part ->
            if (index > 0) Spacer(Modifier.height(4.dp))
            ThinkingPart(
                id = "$id#t$index",
                title = if (shown.size > 1) "$base ${index + 1}/${shown.size}" else base,
                text = part,
                query = query,
                streaming = streaming && index == shown.lastIndex,
                onOpen = onOpen,
                reveal = reveal,
            )
        }
    }
}

/** True when [text] looks like a complete JSON object or array. */
internal fun isJsonObjectOrArray(text: String): Boolean {
    val trimmed = text.trimStart()
    if (trimmed.isEmpty() || (trimmed[0] != '{' && trimmed[0] != '[')) return false
    // The block may carry the truncation suffix; only highlight what parses.
    return runCatching { org.json.JSONTokener(text).nextValue() }.isSuccess
}

/**
 * A small JSON lexer for tool arguments/results: keys, strings, numbers,
 * booleans/null and punctuation get their own colours. Not a parser — it runs
 * over already validated JSON and leaves anything unexpected untouched.
 */
internal fun highlightJson(
    text: String,
    keyColor: Color,
    stringColor: Color,
    numberColor: Color,
    literalColor: Color,
    punctColor: Color,
): AnnotatedString = buildAnnotatedString {
    var i = 0
    val n = text.length
    while (i < n) {
        val c = text[i]
        when {
            c == '"' -> {
                val start = i
                i++
                while (i < n) {
                    if (text[i] == '\\') {
                        i += 2
                        continue
                    }
                    if (text[i] == '"') {
                        i++
                        break
                    }
                    i++
                }
                val end = i.coerceAtMost(n)
                var j = end
                while (j < n && text[j].isWhitespace()) j++
                val isKey = j < n && text[j] == ':'
                pushStyle(SpanStyle(color = if (isKey) keyColor else stringColor))
                append(text.substring(start, end))
                pop()
            }
            c == '-' || c.isDigit() -> {
                val start = i
                i++
                while (i < n && (text[i].isDigit() || text[i] in ".eE+-")) i++
                pushStyle(SpanStyle(color = numberColor))
                append(text.substring(start, i))
                pop()
            }
            c.isLetter() -> {
                val start = i
                i++
                while (i < n && (text[i].isLetter() || text[i] == '_')) i++
                val word = text.substring(start, i)
                if (word == "true" || word == "false" || word == "null") {
                    pushStyle(SpanStyle(color = literalColor, fontWeight = FontWeight.SemiBold))
                    append(word)
                    pop()
                } else {
                    append(word)
                }
            }
            c in "{}[],:" -> {
                pushStyle(SpanStyle(color = punctColor))
                append(c)
                pop()
                i++
            }
            else -> {
                append(c)
                i++
            }
        }
    }
}

/** Highlight [query] inside [text] for a plain (non-Markdown) block. */
private fun highlightedTextOf(
    text: String,
    query: String,
    mark: Color,
    ink: Color,
): AnnotatedString {
    val needle = query.trim()
    if (needle.isEmpty()) return AnnotatedString(text)
    return buildAnnotatedString {
        var from = 0
        var at = text.indexOf(needle, 0, ignoreCase = true)
        while (at >= 0) {
            append(text.substring(from, at))
            pushStyle(
                SpanStyle(
                    color = ink,
                    background = mark,
                    fontWeight = FontWeight.Bold,
                ),
            )
            append(text.substring(at, at + needle.length))
            pop()
            from = at + needle.length
            at = text.indexOf(needle, from, ignoreCase = true)
        }
        append(text.substring(from))
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ThinkingPart(
    id: String,
    title: String,
    text: String,
    query: String,
    streaming: Boolean,
    onOpen: () -> Unit = {},
    /** A search hit lives in this block: show it even when thinking is hidden. */
    reveal: Boolean = false,
) {
    val style = LocalUiPack.current.layout.thinking
    val scheme = MaterialTheme.colorScheme
    var open by rememberSaveable(id) { mutableStateOf(!style.collapsedByDefault) }
    var userChoice by rememberSaveable(id) { mutableStateOf(false) }
    var savedOpen by remember(id) { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(reveal) {
        if (reveal) {
            if (savedOpen == null) savedOpen = open
            open = true
            userChoice = true
        } else if (savedOpen != null) {
            open = savedOpen ?: open
            savedOpen = null
        }
    }
    // Follow the stream until the user taps; after that their choice wins.
    LaunchedEffect(streaming) {
        if (userChoice) return@LaunchedEffect
        open = if (streaming) style.expandWhileStreaming else !style.collapsedByDefault
    }
    // A search hit opens a block that may be taller than the viewport, after
    // the list's row-centring already ran. The block brings itself into view
    // once the reasoning has laid out.
    val bring = remember("reveal") { BringIntoViewRequester() }
    LaunchedEffect(reveal, open) {
        if (reveal && open) {
            withFrameNanos { }
            runCatching { bring.bringIntoView() }
        }
    }
    val surfaces = LocalPigSurfaces.current
    val radius = if (style.radius >= 0) style.radius else 12
    val background = when (style.background) {
        "surface" -> surfaces.cardFill
        "background" -> scheme.background.copy(alpha = 0.7f)
        "transparent" -> Color.Transparent
        else -> surfaces.pillFill
    }
    val textStyle = if (style.fontSize > 0) {
        MaterialTheme.typography.bodySmall.copy(fontSize = style.fontSize.sp)
    } else {
        MaterialTheme.typography.bodySmall
    }
    val chevronRotation by animateFloatAsState(
        targetValue = if (open) 180f else 0f,
        animationSpec = tween(PigMotion.CollapseMs, easing = PigMotion.collapseEasing),
        label = "thinkingChevron",
    )
    Column(
        Modifier
            .fillMaxWidth()
            .bringIntoViewRequester(bring)
            .clip(RoundedCornerShape(radius.dp))
            .background(background)
            .then(
                if (background != Color.Transparent) {
                    Modifier.border(0.75.dp, surfaces.hairline, RoundedCornerShape(radius.dp))
                } else {
                    Modifier
                },
            ),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .pigPressable(onClick = {
                    onOpen()
                    userChoice = true
                    open = !open
                })
                .padding(horizontal = style.paddingH.dp, vertical = style.paddingV.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (streaming) {
                ThinkingOrb(
                    color = scheme.primary,
                    size = 15.dp,
                )
                Spacer(Modifier.width(7.dp))
                ShimmerText(
                    text = title,
                    style = MaterialTheme.typography.labelMedium,
                    color = packColor(style.titleColor),
                )
            } else {
                Icon(
                    Icons.Default.AutoAwesome,
                    contentDescription = null,
                    modifier = Modifier.size(13.dp),
                    tint = scheme.tertiary.copy(alpha = 0.85f),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    title,
                    style = MaterialTheme.typography.labelMedium,
                    color = packColor(style.titleColor),
                )
            }
            if (style.showCount) {
                Spacer(Modifier.width(6.dp))
                Text(
                    packText("chat.thinkingSize", "{count} 字")
                        .replace("{count}", text.length.toString()),
                    style = MaterialTheme.typography.labelSmall,
                    color = packColor(style.textColor).copy(alpha = 0.78f),
                )
            }
            Spacer(Modifier.weight(1f))
            Icon(
                packIcon("chevronDown", "down"),
                contentDescription = null,
                modifier = Modifier
                    .size(15.dp)
                    .rotate(chevronRotation),
                tint = packColor(style.textColor).copy(alpha = 0.8f),
            )
        }
        AnimatedExpand(visible = open) {
            val mark = SearchMark
            val markInk = SearchInk
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(
                        start = style.paddingH.dp,
                        end = style.paddingH.dp,
                        bottom = (style.paddingV + 2).dp,
                    ),
            ) {
                Box(
                    Modifier
                        .width(2.dp)
                        .heightIn(min = 18.dp)
                        .clip(CircleShape)
                        .background(scheme.tertiary.copy(alpha = 0.45f)),
                )
                Spacer(Modifier.width(9.dp))
                Text(
                    remember(text, query, mark, markInk) {
                        highlightedTextOf(text, query, mark, markInk)
                    },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(max = style.maxHeight.dp)
                        .verticalScroll(rememberScrollState()),
                    style = textStyle,
                    fontStyle = if (style.italic) FontStyle.Italic else null,
                    color = packColor(style.textColor),
                )
            }
        }
    }
}

/**
 * Selection wrapper for transcript text. `chat.selectionColor` /
 * `chat.selectionAlpha` make the highlight strong enough to stay readable on
 * top of inline-code and bubble backgrounds (the Material default is a 40%
 * primary wash, which disappears into those).
 */
@Composable
private fun PackSelectionContainer(content: @Composable () -> Unit) {
    val layout = LocalUiPack.current.layout
    val tint = packColor(layout.chatSelectionColor)
    CompositionLocalProvider(
        LocalTextSelectionColors provides TextSelectionColors(
            handleColor = tint,
            backgroundColor = tint.copy(alpha = layout.chatSelectionAlpha),
        ),
    ) {
        SelectionContainer { content() }
    }
}

@Composable
private fun MessageRow(
    message: ChatMsg,
    assistantLabel: String,
    toolMode: String,
    types: TypeScale,
    cornerRadius: Int,
    codeBlockRadius: Int,
    codeBlockBorderAlpha: Float,
    streaming: Boolean,
    hideThinking: Boolean,
    selecting: Boolean,
    onSelectingChange: (Boolean) -> Unit,
    showTimestamps: Boolean,
    avatarShadow: Boolean,
    bubbleShadow: Boolean,
    onCopy: (String) -> Unit,
    onToolModeAll: (String) -> Unit,
    onUserRead: () -> Unit = {},
    onNeedImages: () -> Unit = {},
    /** This row holds the search hit that was just located. */
    reveal: Boolean = false,
    /** Search term to highlight inside a plain-text body. */
    hitQuery: String = "",
    /** Kind of the located hit, so only the block that matched expands. */
    hitKind: String = "",
    /** This row is one of the search hits but not the one the reader is on. */
    matched: Boolean = false,
) {
    val components = packComponents()
    val theme = packTheme()
    // A row scrolled out of composition drops its SelectionContainer; clear the
    // flag too or auto-follow would stay paused for the rest of the session.
    DisposableEffect(message.id) {
        onDispose { onSelectingChange(false) }
    }
    when (message.role) {
        Role.USER -> Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            val scheme = MaterialTheme.colorScheme
            val surfaces = LocalPigSurfaces.current
            val bubbleAppearance = LocalUiPack.current.layout.bubble
            val baseRadius = (theme.bubbleRadius ?: 20).coerceAtLeast(14).dp
            val inheritedBottomEnd = 6.dp
            fun corner(value: Int, fallback: Dp): Dp =
                if (value >= 0) value.dp else fallback
            val shape = if (
                bubbleAppearance.radiusTL >= 0 || bubbleAppearance.radiusTR >= 0 ||
                bubbleAppearance.radiusBR >= 0 || bubbleAppearance.radiusBL >= 0
            ) {
                RoundedCornerShape(
                    topStart = corner(bubbleAppearance.radiusTL, baseRadius),
                    topEnd = corner(bubbleAppearance.radiusTR, baseRadius),
                    bottomEnd = corner(bubbleAppearance.radiusBR, inheritedBottomEnd),
                    bottomStart = corner(bubbleAppearance.radiusBL, baseRadius),
                )
            } else {
                RoundedCornerShape(
                    topStart = baseRadius,
                    topEnd = baseRadius,
                    bottomEnd = inheritedBottomEnd,
                    bottomStart = baseRadius,
                )
            }
            val bubble: @Composable () -> Unit = {
                Box(
                    Modifier
                        .widthIn(max = components.bubbleMaxWidthDp.dp)
                        .then(
                            if (bubbleShadow) {
                                Modifier.shadow(
                                    theme.bubbleElevation.dp,
                                    shape,
                                    ambientColor = surfaces.coolShadow.copy(alpha = 0.25f),
                                    spotColor = surfaces.coolShadow.copy(alpha = 0.3f),
                                )
                            } else {
                                Modifier
                            },
                        )
                        .clip(shape)
                        .background(
                            if (bubbleAppearance.userBackground == "brand") {
                                SolidColor(surfaces.userBubble)
                            } else {
                                SolidColor(
                                    packColor(bubbleAppearance.userBackground)
                                        .copy(alpha = bubbleAppearance.userBackgroundAlpha),
                                )
                            },
                            shape,
                        )
                        .border(
                            0.75.dp,
                            surfaces.userBubbleBorder,
                            shape,
                        )
                        .padding(
                            horizontal = bubbleAppearance.paddingH.coerceAtLeast(14).dp,
                            vertical = bubbleAppearance.paddingV.coerceAtLeast(10).dp,
                        ),
                ) {
                    Column {
                        ChatImageStrip(
                            images = message.images,
                            omitted = message.imagesOmitted,
                            imageRefs = message.imageRefs,
                            failedRefs = message.failedRefs,
                            onNeedImages = onNeedImages,
                            cornerRadius = theme.bubbleRadius ?: cornerRadius,
                            maxHeight = 380.dp,
                        )
                        if (message.text.isNotBlank()) {
                            if (message.images.isNotEmpty()) Spacer(Modifier.height(5.dp))
                            val bubbleTextStyle = MaterialTheme.typography.bodyLarge.copy(
                                textAlign = when (bubbleAppearance.textAlign) {
                                    "center" -> TextAlign.Center
                                    "end" -> TextAlign.End
                                    else -> TextAlign.Start
                                },
                            )
                            val bubbleTextColor = packColor(bubbleAppearance.textColor)
                            if (reveal && hitQuery.length >= 2) {
                                HighlightedSnippet(
                                    text = message.text,
                                    query = hitQuery,
                                    style = bubbleTextStyle,
                                    maxLines = Int.MAX_VALUE,
                                    color = bubbleTextColor,
                                )
                            } else {
                                Text(
                                    message.text,
                                    style = bubbleTextStyle,
                                    color = bubbleTextColor,
                                )
                            }
                        }
                        if (showTimestamps) {
                            val time = formatChatTime(message.at)
                            if (time.isNotBlank()) {
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    time,
                                    modifier = Modifier.align(Alignment.End),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = packColor(bubbleAppearance.textColor).copy(alpha = 0.7f),
                                )
                            }
                        }
                    }
                }
            }
            Box(
                Modifier.pointerInput(message.id) {
                    detectTapGestures(
                        onLongPress = {
                            if (components.showSelection) onSelectingChange(true)
                        },
                    )
                },
            ) {
                if (selecting && components.showSelection) {
                    PackSelectionContainer { bubble() }
                } else {
                    bubble()
                }
            }
            if (selecting && components.showSelection) {
                TextButton(onClick = { onSelectingChange(false) }) {
                    Text(packText("chat.done", "完成"))
                }
            }
            if (components.showCopy && message.text.isNotBlank()) {
                CopyButton { onCopy(message.text) }
            }
        }

        Role.ASSISTANT -> Column(Modifier.fillMaxWidth()) {
            val bubbleAppearance = LocalUiPack.current.layout.bubble
            val scheme = MaterialTheme.colorScheme
            // Full-width transcript layout: compact header row on top, body spans 100% width.
            val codeToggles = remember(message.id) { mutableStateMapOf<Int, Boolean>() }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (components.assistantAvatar) {
                    BrandAvatar(
                        components.messageAvatarSize.coerceIn(18, 22).dp,
                        shadow = avatarShadow,
                    )
                    Spacer(Modifier.width(7.dp))
                }
                Text(
                    assistantLabel,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                if (showTimestamps) {
                    val time = formatChatTime(message.at)
                    if (time.isNotBlank()) {
                        Text(
                            time,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f),
                        )
                        Spacer(Modifier.width(6.dp))
                    }
                }
                if (selecting && components.showSelection) {
                    TextButton(onClick = { onSelectingChange(false) }) {
                        Text(packText("chat.done", "完成"))
                    }
                }
                if (components.showCopy && message.text.isNotBlank()) {
                    CopyButton { onCopy(message.text) }
                }
            }
            Spacer(Modifier.height(5.dp))
            val thinkingParts = message.thinkingParts.ifEmpty { listOf(message.thinking) }
            val thinkingReveal = reveal && hitKind != "tool"
            if ((!hideThinking || thinkingReveal) && thinkingParts.any { it.isNotBlank() }) {
                val frozenParts = if (selecting) {
                    remember(message.id) { thinkingParts }
                } else {
                    thinkingParts
                }
                val thinkingStreaming =
                    if (selecting) remember(message.id) { streaming } else streaming
                ThinkingBlock(
                    onOpen = onUserRead,
                    id = message.id,
                    parts = frozenParts,
                    query = if (thinkingReveal) hitQuery else "",
                    streaming = thinkingStreaming,
                    reveal = thinkingReveal,
                )
                Spacer(Modifier.height(6.dp))
            }
            val content: @Composable () -> Unit = {
                Column(Modifier.fillMaxWidth()) {
                    val bodyStreaming = if (selecting) remember(message.id) { streaming } else streaming
                    val liveText = message.text.ifBlank { "…" }
                    val bodyText = if (selecting) remember(message.id) { liveText } else liveText
                    if (bodyStreaming) {
                        Text(
                            bodyText,
                            modifier = Modifier.fillMaxWidth(),
                            style = MaterialTheme.typography.bodyLarge,
                        )
                    } else {
                        AssistantMarkdown(
                            text = bodyText,
                            modifier = Modifier.fillMaxWidth(),
                            types = types,
                            cornerRadius = cornerRadius,
                            codeBlockRadius = codeBlockRadius,
                            codeBlockBorderAlpha = codeBlockBorderAlpha,
                            codeToggleState = codeToggles,
                            selectionMode = selecting,
                            onCopy = onCopy,
                            highlightQuery = if (reveal || matched) hitQuery else "",
                        )
                    }
                    if (message.images.isNotEmpty() || message.imagesOmitted > 0 ||
                        message.imageRefs.isNotEmpty()
                    ) {
                        ChatImageStrip(
                            images = message.images,
                            omitted = message.imagesOmitted,
                            imageRefs = message.imageRefs,
                            failedRefs = message.failedRefs,
                            onNeedImages = onNeedImages,
                            modifier = Modifier.padding(top = 6.dp),
                            cornerRadius = cornerRadius,
                        )
                    }
                }
            }
            val contentBlock: @Composable () -> Unit = {
                if (bubbleAppearance.assistantBubble) {
                    val bubbleShape = RoundedCornerShape(
                        (theme.bubbleRadius ?: (cornerRadius + 4)).dp,
                    )
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .clip(bubbleShape)
                            .background(
                                scheme.surfaceVariant.copy(
                                    alpha = bubbleAppearance.assistantBackgroundAlpha,
                                ),
                            )
                            .then(
                                if (bubbleAppearance.borderWidth > 0) {
                                    Modifier.border(
                                        bubbleAppearance.borderWidth.dp,
                                        packColor(bubbleAppearance.assistantBorderColor)
                                            .copy(alpha = bubbleAppearance.assistantBorderAlpha),
                                        bubbleShape,
                                    )
                                } else {
                                    Modifier
                                },
                            )
                            .padding(
                                horizontal = bubbleAppearance.paddingH.dp,
                                vertical = bubbleAppearance.paddingV.dp,
                            ),
                    ) {
                        CompositionLocalProvider(
                            LocalContentColor provides packColor(bubbleAppearance.assistantTextColor),
                        ) {
                            content()
                        }
                    }
                } else {
                    content()
                }
            }
            Box(
                Modifier
                    .fillMaxWidth()
                    .pointerInput(message.id) {
                        detectTapGestures(
                            onLongPress = {
                                if (components.showSelection) onSelectingChange(true)
                            },
                        )
                    },
            ) {
                if (selecting && components.showSelection) {
                    PackSelectionContainer { contentBlock() }
                } else {
                    contentBlock()
                }
            }
        }

        Role.TOOL -> Column(Modifier.fillMaxWidth()) {
            ToolCard(
                message,
                toolMode,
                cornerRadius,
                showTimestamps,
                onToolModeAll,
                onUserRead,
                onNeedImages = onNeedImages,
                onCopy = onCopy,
                reveal = reveal && hitKind != "thinking",
                query = if (reveal && hitKind != "thinking") hitQuery else "",
            )
        }

        Role.SUMMARY -> {
            val summary = message.summary
            if (summary != null) {
                val text = turnSummaryText(summary)
                if (text.isNotBlank()) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(top = 2.dp, bottom = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f),
                        )
                    }
                }
            }
        }

        Role.NOTICE -> Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            // Notices are the app's own error channel: long-press to select
            // and copy instead of retyping what is on screen.
            PackSelectionContainer {
                Text(
                    message.text,
                    modifier = Modifier
                        .widthIn(max = 340.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (message.isError) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
        }
    }
}

private enum class ToolMode { COLLAPSED, SUMMARY, EXPANDED }

/**
 * `chat.toolCard.maxWidth`: 0 fills the transcript row; any other value caps the
 * card and keeps it left aligned (a tool call is an aside to the answer, not a
 * centred bubble).
 */
private fun toolCardWidth(appearance: UiToolCardAppearance): Modifier =
    if (appearance.maxWidth > 0) {
        Modifier.widthIn(max = appearance.maxWidth.dp)
    } else {
        Modifier.fillMaxWidth()
    }

/** Per-turn footer text: `用时 12.3s · 3 步 · 871 tok · 均速 45.2 tok/s`. */
@Composable
private fun turnSummaryText(summary: com.linuxwff.pigapp.TurnSummary): String {
    val parts = ArrayList<String>(4)
    if (summary.durationMs > 0) {
        parts.add(
            packText("turn.summaryDuration", "用时 {d}")
                .replace("{d}", formatToolDuration(summary.durationMs)),
        )
    }
    if (summary.steps > 0) {
        parts.add(packText("turn.summarySteps", "{n} 步").replace("{n}", summary.steps.toString()))
    }
    if (summary.outputTokens > 0) {
        parts.add(
            packText("turn.summaryTokens", "{n} tok")
                .replace("{n}", summary.outputTokens.toString()),
        )
    }
    val speed = summary.tokensPerSecond
    if (speed > 0) {
        val formatted = if (speed >= 100) "%.0f".format(speed) else "%.1f".format(speed)
        parts.add(
            packText("turn.summarySpeed", "均速 {v} tok/s")
                .replace("{v}", formatted),
        )
    }
    return parts.joinToString(" · ")
}

/** `14:03 · 1.2s`: when the call ran and how long it took (either may be absent). */
private fun toolTiming(message: ChatMsg, showTimestamps: Boolean, elapsedMs: Long = 0L): String {
    val parts = ArrayList<String>(2)
    if (showTimestamps) {
        val time = formatChatTime(message.at)
        if (time.isNotBlank()) parts.add(time)
    }
    // A running call has no pig duration yet: tick the elapsed time instead.
    val duration = if (message.running) {
        formatToolDuration(elapsedMs)
    } else {
        formatToolDuration(message.toolDurationMs)
    }
    if (duration.isNotBlank()) parts.add(duration)
    return parts.joinToString(" · ")
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ToolCard(
    message: ChatMsg,
    mode: String,
    cornerRadius: Int,
    showTimestamps: Boolean,
    onToolModeAll: (String) -> Unit,
    onUserRead: () -> Unit = {},
    onNeedImages: () -> Unit = {},
    onCopy: (String) -> Unit = {},
    /** A search hit landed in this card: show its body, not just the summary. */
    reveal: Boolean = false,
    /** The search term, marked where it occurs in this card's body. */
    query: String = "",
) {
    // A search hit opens this card, and an opened card is taller than the
    // viewport: the list's row-centring had already run by the time the body
    // laid out, so the match ended up below the fold. The card brings its own
    // body into view once it has a size, however late that is.
    val bring = remember("reveal") { BringIntoViewRequester() }
    LaunchedEffect(reveal, query) {
        // With a marked term the result block brings itself into view, which
        // is the right target; the whole card would only be its top edge.
        if (reveal && query.isBlank()) {
            withFrameNanos { }
            runCatching { bring.bringIntoView() }
        }
    }
    Box(Modifier.bringIntoViewRequester(bring)) {
        ToolCardBody(message, mode, cornerRadius, showTimestamps, onToolModeAll, onUserRead, onNeedImages, onCopy, reveal, query)
    }
}

@Composable
private fun ToolCardBody(
    message: ChatMsg,
    mode: String,
    cornerRadius: Int,
    showTimestamps: Boolean,
    onToolModeAll: (String) -> Unit,
    onUserRead: () -> Unit,
    onNeedImages: () -> Unit,
    onCopy: (String) -> Unit,
    reveal: Boolean,
    query: String,
) {
    var viewMode by remember(message.id, mode) {
        mutableStateOf(
            when (mode) {
                "expanded" -> ToolMode.EXPANDED
                "collapsed" -> ToolMode.COLLAPSED
                else -> ToolMode.SUMMARY
            },
        )
    }
    var savedMode by remember(message.id) { mutableStateOf<ToolMode?>(null) }
    LaunchedEffect(reveal) {
        if (reveal) {
            if (savedMode == null) savedMode = viewMode
            viewMode = ToolMode.EXPANDED
        } else if (savedMode != null) {
            viewMode = savedMode ?: viewMode
            savedMode = null
        }
    }
    // A failed call opens itself once (affectUI's openOnError): the error is
    // the reason to look at the card at all. A later tap on a chip wins.
    var errorOpened by rememberSaveable(message.id) { mutableStateOf(false) }
    LaunchedEffect(message.id, message.isError, message.running) {
        if (message.isError && !message.running && !errorOpened) {
            errorOpened = true
            if (viewMode != ToolMode.EXPANDED) viewMode = ToolMode.EXPANDED
        }
    }
    val toolStrings = LocalUiPack.current.strings
    val toolLang = LocalLang.current
    // Wall-clock start (pig's call timestamp) and pig's measured runtime. A
    // running call ticks once a second so the card shows how long it has been
    // going instead of only a spinner.
    var tick by remember(message.id) { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(message.id, message.running) {
        if (!message.running) return@LaunchedEffect
        while (true) {
            tick = System.currentTimeMillis()
            delay(1_000)
        }
    }
    val elapsed = if (message.running && message.at > 0L) {
        (tick - message.at).coerceAtLeast(0L)
    } else {
        0L
    }
    val timing = toolTiming(message, showTimestamps, elapsed)
    val view = remember(
        message.toolName,
        message.toolArgs,
        message.toolResult,
        message.toolDetails,
        message.running,
        message.isError,
        toolStrings,
        toolLang,
    ) {
        toolPresentation(
            name = message.toolName,
            argsJson = message.toolArgs,
            result = message.toolResult,
            detailsJson = message.toolDetails,
            isError = message.isError,
            running = message.running,
            text = { key, fallback -> I18n.t(toolLang, key, fallback, toolStrings.values) },
        )
    }
    val scheme = MaterialTheme.colorScheme
    val components = packComponents()
    val theme = packTheme()
    val surfaces = LocalPigSurfaces.current
    val appearance = LocalUiPack.current.layout.toolCard
    val toolRadius = if (appearance.radius >= 0) appearance.radius else 12
    val toolShape = RoundedCornerShape(toolRadius.dp)
    val toolColor = surfaces.cardFill
    val toolStyle = appearance.styleFor(message.toolName)
    val toolBorder = BorderStroke(
        0.75.dp,
        if (message.isError) scheme.error.copy(alpha = 0.45f) else surfaces.hairline,
    )
    val titleStyle = if (appearance.titleSize > 0) {
        MaterialTheme.typography.titleSmall.copy(fontSize = appearance.titleSize.sp)
    } else {
        MaterialTheme.typography.titleSmall
    }
    val metricsColor = packColor(appearance.metricsColor)
    val collapsedBox = (appearance.iconBoxSize - 4).coerceAtLeast(18)

    if (viewMode == ToolMode.COLLAPSED) {
        // Low-noise mist-glass timeline row: icon tile + tool name + short headline + status/timing.
        Surface(
            color = toolColor,
            shape = toolShape,
            border = toolBorder,
            modifier = toolCardWidth(appearance),
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .pigPressable(onClick = { viewMode = ToolMode.SUMMARY })
                    .padding(
                        horizontal = appearance.collapsedPaddingH.dp,
                        vertical = appearance.collapsedPaddingV.dp,
                    ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .size(collapsedBox.dp)
                        .clip(RoundedCornerShape(appearance.iconRadius.dp))
                        .background(packColor(toolStyle.iconBackground.ifBlank { appearance.iconBackground }).copy(alpha = appearance.iconAlpha)),
                    contentAlignment = Alignment.Center,
                ) {
                    if (message.running) {
                        ThinkingOrb(
                            color = packColor(toolStyle.iconTint.ifBlank { appearance.iconTint }),
                            size = 13.dp,
                        )
                    } else {
                        Icon(
                            packIcon("tool", "build"),
                            contentDescription = null,
                            modifier = Modifier.size(
                                (appearance.iconSize - 1).coerceAtLeast(8).dp,
                            ),
                            tint = packColor(toolStyle.iconTint.ifBlank { appearance.iconTint }),
                        )
                    }
                }
                Spacer(Modifier.width(8.dp))
                if (message.running) {
                    ShimmerText(
                        text = message.toolName ?: "tool",
                        style = titleStyle,
                        color = packColor(toolStyle.titleColor.ifBlank { appearance.titleColor }),
                        modifier = Modifier.weight(1f),
                    )
                } else {
                    Text(
                        buildString {
                            append(message.toolName ?: "tool")
                            if (view.headline.isNotBlank()) {
                                append(" · ")
                                append(view.headline)
                            }
                        },
                        style = titleStyle,
                        color = scheme.onSurface.copy(alpha = 0.9f),
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                when {
                    message.running -> Unit
                    message.isError -> InfoPill(text = packText("tool.failed", "失败"), color = scheme.error)
                    else -> Icon(
                        packIcon("check", "check"),
                        contentDescription = null,
                        modifier = Modifier.size(13.dp),
                        tint = scheme.tertiary,
                    )
                }
                if (timing.isNotBlank()) {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        timing,
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
                Spacer(Modifier.width(4.dp))
                Icon(
                    packIcon("chevronDown", "down"),
                    contentDescription = null,
                    modifier = Modifier.size(14.dp),
                    tint = scheme.onSurfaceVariant,
                )
            }
        }
        return
    }

    val copyText = when {
        view.expanded.isNotBlank() -> view.expanded
        message.toolResult.isNotBlank() -> message.toolResult
        message.toolArgs.isNotBlank() -> message.toolArgs
        else -> ""
    }
    Surface(
        color = toolColor,
        shape = toolShape,
        border = toolBorder,
        modifier = toolCardWidth(appearance).animateContentSize(
            animationSpec = tween(PigMotion.CollapseMs, easing = PigMotion.collapseEasing),
        ),
    ) {
        Column(Modifier.padding(appearance.padding.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(appearance.iconBoxSize.dp)
                        .clip(RoundedCornerShape(appearance.iconRadius.dp))
                        .background(packColor(toolStyle.iconBackground.ifBlank { appearance.iconBackground }).copy(alpha = appearance.iconAlpha)),
                    contentAlignment = Alignment.Center,
                ) {
                    if (message.running) {
                        ThinkingOrb(
                            color = packColor(toolStyle.iconTint.ifBlank { appearance.iconTint }),
                            size = 15.dp,
                        )
                    } else {
                        Icon(
                            packIcon("tool", "build"),
                            contentDescription = null,
                            modifier = Modifier.size(appearance.iconSize.dp),
                            tint = packColor(toolStyle.iconTint.ifBlank { appearance.iconTint }),
                        )
                    }
                }
                Spacer(Modifier.width(9.dp))
                Column(Modifier.weight(1f)) {
                    if (message.running) {
                        ShimmerText(
                            text = message.toolName ?: "tool",
                            style = titleStyle,
                            color = packColor(toolStyle.titleColor.ifBlank { appearance.titleColor }),
                        )
                    } else {
                        Text(
                            message.toolName ?: "tool",
                            style = titleStyle,
                            color = packColor(toolStyle.titleColor.ifBlank { appearance.titleColor }),
                        )
                    }
                    Text(
                        view.headline,
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                when {
                    message.running -> Unit
                    message.isError -> InfoPill(text = packText("tool.failed", "失败"), color = scheme.error)
                    else -> Icon(
                        packIcon("check", "check"),
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                        tint = scheme.tertiary,
                    )
                }
                if (timing.isNotBlank()) {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        timing,
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
                if (!message.running && copyText.isNotBlank()) {
                    CopyButton { onCopy(copyText) }
                }
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    view.metrics,
                    style = MaterialTheme.typography.labelSmall,
                    color = metricsColor,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                ToolModeChip(
                    packText("tool.collapse", "收起"),
                    viewMode == ToolMode.COLLAPSED,
                    cornerRadius,
                    onClick = {
                        onUserRead()
                        viewMode = ToolMode.COLLAPSED
                    },
                    onLongClick = { onToolModeAll("collapsed") },
                )
                ToolModeChip(
                    packText("tool.summary", "摘要"),
                    viewMode == ToolMode.SUMMARY,
                    cornerRadius,
                    onClick = {
                        onUserRead()
                        viewMode = ToolMode.SUMMARY
                    },
                    onLongClick = { onToolModeAll("summary") },
                )
                ToolModeChip(
                    packText("tool.expand", "展开"),
                    viewMode == ToolMode.EXPANDED,
                    cornerRadius,
                    onClick = {
                        onUserRead()
                        viewMode = ToolMode.EXPANDED
                    },
                    onLongClick = { onToolModeAll("expanded") },
                )
            }

            when (viewMode) {
                ToolMode.COLLAPSED -> Unit
                ToolMode.SUMMARY -> {
                    Spacer(Modifier.height(6.dp))
                    when {
                        message.running -> Text(
                            packText("tool.running", "运行中…"),
                            style = MaterialTheme.typography.labelSmall,
                            color = scheme.onSurfaceVariant,
                        )
                        view.diff.isNotBlank() -> DiffBlock(
                            view.diff.lineSequence().take(components.toolSummaryLines).joinToString("\n"),
                            cornerRadius,
                            components.toolSummaryLines,
            query,
                        )
                        view.summary.isNotBlank() -> CodeBlock(
                            view.summary,
                            cornerRadius,
                            components.toolSummaryLines,
            query,
                        )
                        view.expanded.isNotBlank() -> CodeBlock(
                            view.expanded,
                            cornerRadius,
                            components.toolSummaryLines,
            query,
                        )
                    }
                }
                ToolMode.EXPANDED -> {
                    Spacer(Modifier.height(6.dp))
                    when {
                        view.diff.isNotBlank() -> DiffBlock(
                            view.diff,
                            cornerRadius,
                            components.toolExpandedLines,
            query,
            allowExpand = true,
                        )
                        view.expanded.isNotBlank() -> CodeBlock(
                            view.expanded,
                            cornerRadius,
                            components.toolExpandedLines,
            query,
            allowExpand = true,
                        )
                        view.summary.isNotBlank() -> CodeBlock(
                            view.summary,
                            cornerRadius,
                            components.toolExpandedLines,
            query,
            allowExpand = true,
                        )
                    }
                }
            }
            // Output images (`read` on a picture, screenshots, image models)
            // are the point of the card, so show them in every mode.
            if (message.images.isNotEmpty() || message.imagesOmitted > 0 ||
                message.imageRefs.isNotEmpty()
            ) {
                Spacer(Modifier.height(6.dp))
                ChatImageStrip(
                    images = message.images,
                    omitted = message.imagesOmitted,
                    imageRefs = message.imageRefs,
                    failedRefs = message.failedRefs,
                    onNeedImages = onNeedImages,
                    maxHeight = 320.dp,
                    cornerRadius = cornerRadius,
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ToolModeChip(
    label: String,
    selected: Boolean,
    cornerRadius: Int,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val appearance = LocalUiPack.current.layout.toolCard
    val shape = RoundedCornerShape(appearance.chipRadius.dp)
    Text(
        label,
        style = MaterialTheme.typography.labelSmall,
        color = if (selected) scheme.primary else scheme.onSurfaceVariant,
        fontWeight = if (selected) FontWeight.SemiBold else null,
        modifier = Modifier
            .padding(start = 3.dp)
            .clip(shape)
            .background(
                if (selected) scheme.primary.copy(alpha = appearance.chipAlpha) else Color.Transparent,
            )
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick,
            )
            .padding(horizontal = 7.dp, vertical = 3.dp),
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CodeBlock(
    text: String,
    cornerRadius: Int,
    maxLines: Int = 200,
    /** A search hit inside this block: the term is marked where it occurs. */
    query: String = "",
    /** Offer a "show all" toggle when the text runs past [maxLines]. */
    allowExpand: Boolean = false,
) {
    if (text.isBlank()) return
    val all = remember(text) { text.lineSequence().toList() }
    var expanded by remember(text, maxLines, query) { mutableStateOf(false) }
    val limit = if (expanded) all.size else maxLines
    // With a search term the block shows the window around the first hit, not
    // the top: a 7,000-character result puts a hit on line 27 below the fold
    // of a block that is itself below the fold of its card. The rows cut off
    // are named so nothing looks silently missing.
    val body = remember(text, maxLines, limit, query, expanded) {
        val needle = query.trim()
        val hitLine = if (needle.isEmpty()) -1 else all.indexOfFirst { it.contains(needle, ignoreCase = true) }
        // Expanded shows the whole block from line 1, not just the window around
        // the hit; the skipped prefix would still be missing otherwise.
        val before = if (expanded) 0 else if (hitLine >= WINDOW_BEFORE_HIT) hitLine - WINDOW_BEFORE_HIT else 0
        val shown = all.drop(before).take(limit)
        val truncated = all.size > before + shown.size
        val skipped = if (before > 0) "…（已省略前面 $before 行）\n" else ""
        skipped + shown.joinToString("\n").ifEmpty { " " } + if (truncated) "\n…" else ""
    }
    val scheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape((cornerRadius / 2).coerceAtLeast(6).dp)
    val annotated = remember(body, query, scheme.primary, scheme.secondary, scheme.tertiary) {
        if (query.isBlank() && isJsonObjectOrArray(body)) {
            highlightJson(
                body,
                keyColor = scheme.primary,
                stringColor = scheme.tertiary,
                numberColor = scheme.secondary,
                literalColor = scheme.onSurfaceVariant,
                punctColor = scheme.onSurfaceVariant,
            )
        } else {
            highlightedTextOf(
                body,
                query,
                mark = SearchMark,
                ink = SearchInk,
            )
        }
    }
    // A search hit can sit 100 characters into a line; with the block
    // scrolled horizontally that is off the right edge and no mark shows.
    // While a term is marked the block wraps instead.
    val wrap = query.isNotBlank()
    // The revealed card is taller than the screen; bringing the *card* into
    // view leaves the result block below the fold. The block that carries the
    // mark brings itself into view instead.
    Column(Modifier.fillMaxWidth()) {
        Box(
            Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(scheme.background.copy(alpha = 0.6f))
                .border(1.dp, scheme.outline.copy(alpha = 0.35f), shape)
                .padding(9.dp)
                .then(if (wrap) Modifier else Modifier.horizontalScroll(rememberScrollState())),
        ) {
            Text(
                annotated,
                fontFamily = packCodeFont(),
                fontSize = 11.sp,
                softWrap = wrap,
            )
        }
        if (allowExpand && all.size > maxLines) {
            val label = if (expanded) {
                packText("tool.collapseBlock", "收起")
            } else {
                packText("tool.showAllLines", "显示全部 {count} 行")
                    .replace("{count}", all.size.toString())
            }
            Text(
                label,
                style = MaterialTheme.typography.labelSmall,
                color = scheme.primary,
                modifier = Modifier
                    .align(Alignment.End)
                    .padding(top = 5.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 6.dp, vertical = 3.dp),
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DiffBlock(
    diff: String,
    cornerRadius: Int,
    maxLines: Int = 200,
    /** A search hit inside this diff: the term is marked where it occurs. */
    query: String = "",
    /** Offer a "show all" toggle when the diff runs past [maxLines]. */
    allowExpand: Boolean = false,
) {
    if (diff.isBlank()) return
    val allLines = remember(diff) { diff.lineSequence().toList() }
    var expanded by remember(diff, maxLines, query) { mutableStateOf(false) }
    val scheme = MaterialTheme.colorScheme
    val theme = packTheme()
    val appearance = LocalUiPack.current.layout.toolCard
    val addedColor = packColor(appearance.diffAddColor)
    val removedColor = packColor(appearance.diffRemoveColor)
    val contextColor = packColor(appearance.diffContextColor)
    val mark = SearchMark
    val needle = query.trim()
    // Mark the term with a background so the diff colour underneath still reads.
    val marked: (String) -> AnnotatedString = { line ->
        if (needle.isEmpty()) {
            AnnotatedString(line)
        } else {
            buildAnnotatedString {
                var from = 0
                var at = line.indexOf(needle, 0, ignoreCase = true)
                while (at >= 0) {
                    append(line.substring(from, at))
                    pushStyle(SpanStyle(background = mark, fontWeight = FontWeight.Bold))
                    append(line.substring(at, at + needle.length))
                    pop()
                    from = at + needle.length
                    at = line.indexOf(needle, from, ignoreCase = true)
                }
                append(line.substring(from))
            }
        }
    }
    val limit = if (expanded) allLines.size else maxLines
    val annotated = remember(diff, addedColor, removedColor, contextColor, maxLines, limit, query, expanded) {
        val lines = allLines.take(limit)
        val truncated = allLines.size > limit
        buildAnnotatedString {
            lines.forEachIndexed { index, line ->
                val color = when {
                    line.startsWith("+") && !line.startsWith("+++") -> addedColor
                    line.startsWith("-") && !line.startsWith("---") -> removedColor
                    else -> contextColor
                }
                withStyle(SpanStyle(color = color)) {
                    append(marked(line.ifEmpty { " " }))
                }
                if (index != lines.lastIndex) append("\n")
            }
            if (truncated) append("\n…")
        }
    }
    val shape = RoundedCornerShape((cornerRadius / 2).coerceAtLeast(6).dp)
    // See CodeBlock: a marked term must not be hidden past the right edge.
    val wrap = query.isNotBlank()
    Column(Modifier.fillMaxWidth()) {
        Box(
            Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(scheme.background.copy(alpha = 0.6f))
                .border(1.dp, scheme.outline.copy(alpha = 0.35f), shape)
                .padding(9.dp)
                .then(if (wrap) Modifier else Modifier.horizontalScroll(rememberScrollState())),
        ) {
            Text(
                annotated,
                fontFamily = if (appearance.codeFontFamily.isNotBlank()) {
                    packFontFamily(LocalUiPack.current, appearance.codeFontFamily)
                } else {
                    packCodeFont()
                },
                fontSize = (if (appearance.codeFontSize > 0) appearance.codeFontSize else 11).sp,
                softWrap = wrap,
            )
        }
        if (allowExpand && allLines.size > maxLines) {
            val label = if (expanded) {
                packText("tool.collapseBlock", "收起")
            } else {
                packText("tool.showAllLines", "显示全部 {count} 行")
                    .replace("{count}", allLines.size.toString())
            }
            Text(
                label,
                style = MaterialTheme.typography.labelSmall,
                color = scheme.primary,
                modifier = Modifier
                    .align(Alignment.End)
                    .padding(top = 5.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 6.dp, vertical = 3.dp),
            )
        }
    }
}

@Composable
private fun CommandPalette(
    commands: List<com.linuxwff.pigapp.UiCommand>,
    onPick: (com.linuxwff.pigapp.UiCommand) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        color = scheme.surface,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, scheme.outline.copy(alpha = 0.5f)),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 2.dp),
    ) {
        Column(
            Modifier
                .heightIn(max = 280.dp)
                .verticalScroll(rememberScrollState()),
        ) {
            commands.forEach { command ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable { onPick(command) }
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "/${command.name}",
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.primary,
                        fontFamily = packCodeFont(),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        command.description,
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (commands.size > 6) {
                Text(
                    packText("composer.commandCount", "共 {count} 个命令，上下滑动查看")
                        .replace("{count}", commands.size.toString()),
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant.copy(alpha = 0.7f),
                )
            }
        }
    }
}

/**
 * What is still waiting in pig, split into the two queues it keeps: steering is
 * injected into the running turn (插队), follow-up runs after it (排队). The
 * counts come from `queue_update`; a reconnect only knows the total, which is
 * why the unknown case does not claim one kind or the other.
 */
@Composable
private fun PendingBanner(count: Int, queued: List<QueuedMessage>, onOpen: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val steer = queued.count { it.isSteer }
    val followUp = queued.size - steer
    val label = when {
        queued.isEmpty() ->
            packText("banner.pendingUnknown", "待发送 · {count}")
                .replace("{count}", count.toString())
        steer > 0 && followUp > 0 ->
            packText("banner.pendingBoth", "已插队 {steer} · 已排队 {follow}")
                .replace("{steer}", steer.toString())
                .replace("{follow}", followUp.toString())
        steer > 0 ->
            packText("banner.pending", "已插队，等待当前步骤 · {count}")
                .replace("{count}", steer.toString())
        else ->
            packText("banner.pendingFollow", "已排队，本轮结束后发送 · {count}")
                .replace("{count}", followUp.toString())
    }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 3.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(scheme.secondary.copy(alpha = 0.12f))
            .clickable(onClick = onOpen)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            packIcon("send", "send"),
            contentDescription = null,
            modifier = Modifier.size(13.dp),
            tint = scheme.secondary,
        )
        Spacer(Modifier.width(6.dp))
        Text(
            label,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.labelSmall,
            color = scheme.secondary,
        )
        Text(
            packText("banner.pendingManage", "管理"),
            style = MaterialTheme.typography.labelSmall,
            color = scheme.secondary.copy(alpha = 0.85f),
        )
    }
}

/**
 * The two queues pig keeps, with a way out of them. pig has no "drop one" RPC,
 * so removing a row clears both queues and re-queues the rest (see
 * [AppViewModel.removeQueued]); the list re-renders from pig's queue_update.
 */
@Composable
private fun QueueDialog(
    queued: List<QueuedMessage>,
    pendingCount: Int,
    onEdit: (QueuedMessage) -> Unit,
    onRemove: (QueuedMessage) -> Unit,
    onClear: () -> Unit,
    onDismiss: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val steer = queued.count { it.isSteer }
    val followUp = queued.size - steer
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(22.dp),
        containerColor = scheme.surface,
        title = {
            Column {
                Text(packText("queue.title", "待发送消息"))
                Text(
                    if (queued.isEmpty()) {
                        packText("queue.unknown", "pig 报告 {count} 条待发送")
                            .replace("{count}", pendingCount.toString())
                    } else {
                        packText("queue.summary", "插队 {steer} · 排队 {follow}")
                            .replace("{steer}", steer.toString())
                            .replace("{follow}", followUp.toString())
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                )
            }
        },
        text = {
            if (queued.isEmpty()) {
                Text(
                    packText(
                        "queue.contentsUnknown",
                        "重连后 pig 只上报数量，不提供内容；之后发送的消息可以逐条管理。",
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                )
            } else {
                Column(
                    Modifier
                        .heightIn(max = 360.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    queued.forEachIndexed { index, message ->
                        if (index > 0) Spacer(Modifier.height(6.dp))
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { onEdit(message) }
                                .background(
                                    if (message.isSteer) {
                                        scheme.primary.copy(alpha = 0.1f)
                                    } else {
                                        scheme.secondary.copy(alpha = 0.1f)
                                    },
                                )
                                .padding(start = 10.dp, end = 2.dp, top = 6.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                if (message.isSteer) {
                                    packText("queue.steer", "插队")
                                } else {
                                    packText("queue.followUp", "排队")
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = if (message.isSteer) scheme.primary else scheme.secondary,
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                message.text,
                                modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.labelMedium,
                                color = scheme.onSurface,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                            IconButton(onClick = { onRemove(message) }) {
                                Icon(
                                    packIcon("delete", "delete"),
                                    contentDescription = packText("queue.remove", "移出队列"),
                                    modifier = Modifier.size(18.dp),
                                    tint = scheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        packText("queue.editHint", "点一条取回输入框修改，右侧图标删除"),
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                ButtonText(packText("dialog.ok", "确定"))
            }
        },
        dismissButton = {
            if (pendingCount > 0) {
                TextButton(
                    onClick = {
                        onClear()
                        onDismiss()
                    },
                ) {
                    ButtonText(packText("queue.clearAll", "全部清空"), color = scheme.error)
                }
            }
        },
    )
}

/**
 * Archived sessions: moved out of the drawer, still on disk. Restore puts the
 * file back; purge deletes it for good (that one asks first).
 */
@Composable
private fun ArchivedSessionsDialog(vm: AppViewModel, onDismiss: () -> Unit) {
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

/** Periodic WebDAV backup choices, in hours; 0 turns the schedule off. */
private val WEBDAV_INTERVALS = listOf(0, 24)

/**
 * WebDAV settings, manual upload and restore. Scheduling is a WorkManager job
 * ([com.linuxwff.pigapp.WebDavScheduler]); this dialog only stores the config
 * and shows what the background job and the buttons report.
 */
@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun WebDavDialog(vm: AppViewModel, onDismiss: () -> Unit) {
    val initial = remember { vm.webDavConfig() }
    var url by remember { mutableStateOf(initial.url) }
    var user by remember { mutableStateOf(initial.user) }
    var password by remember { mutableStateOf(initial.password) }
    var dir by remember { mutableStateOf(initial.dir) }
    var keep by remember { mutableStateOf(initial.keep.toString()) }
    var hours by remember { mutableStateOf(initial.everyHours) }
    var dailyMinutes by remember { mutableStateOf(initial.dailyMinutes) }
    var insecureTls by remember { mutableStateOf(initial.insecureTls) }
    var allowHttp by remember { mutableStateOf(initial.allowHttp) }
    var showArchives by remember { mutableStateOf(false) }
    val scheme = MaterialTheme.colorScheme
    val ui = vm.ui
    val config = WebDavConfig(
        url = url,
        user = user,
        password = password,
        dir = dir,
        keep = keep.toIntOrNull()?.coerceIn(1, 60) ?: 7,
        everyHours = hours,
        dailyMinutes = dailyMinutes,
        insecureTls = insecureTls,
        allowHttp = allowHttp,
        signKey = initial.signKey,
    )
    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = scheme.primary.copy(alpha = 0.7f),
        unfocusedBorderColor = scheme.outline.copy(alpha = 0.5f),
    )

    PackPageDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(24.dp),
        containerColor = scheme.surface,
        title = { Text(packText("webdav.title", "WebDAV 备份")) },
        text = {
            Column(
                Modifier
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it.trim() },
                    singleLine = true,
                    label = { Text(packText("webdav.url", "服务器地址")) },
                    placeholder = { Text("https://dav.example.com/dav") },
                    shape = RoundedCornerShape(12.dp),
                    colors = fieldColors,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = user,
                        onValueChange = { user = it },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                        label = { Text(packText("webdav.user", "用户名")) },
                        shape = RoundedCornerShape(12.dp),
                        colors = fieldColors,
                    )
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                        label = { Text(packText("webdav.password", "密码")) },
                        visualTransformation = PasswordVisualTransformation(),
                        shape = RoundedCornerShape(12.dp),
                        colors = fieldColors,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = dir,
                        onValueChange = { dir = it },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                        label = { Text(packText("webdav.dir", "远程目录")) },
                        shape = RoundedCornerShape(12.dp),
                        colors = fieldColors,
                    )
                    OutlinedTextField(
                        value = keep,
                        onValueChange = { keep = it.filter { c -> c.isDigit() }.take(2) },
                        singleLine = true,
                        modifier = Modifier.width(96.dp),
                        label = { Text(packText("webdav.keep", "保留")) },
                        shape = RoundedCornerShape(12.dp),
                        colors = fieldColors,
                    )
                }
                Text(
                    packText("webdav.schedule", "定时备份"),
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                )
                WEBDAV_INTERVALS.chunked(3).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        row.forEach { value ->
                            FilterChip(
                                selected = hours == value,
                                onClick = { hours = value },
                                label = {
                                    Text(
                                        if (value == 0) {
                                            packText("webdav.off", "关闭")
                                        } else {
                                            packText("webdav.daily", "每天")
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                    )
                                },
                            )
                        }
                    }
                }
                if (hours == 24) {
                    // A daily backup at a fixed wall-clock time: pick the hour,
                    // the job is pinned to it instead of drifting with Doze.
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            packText("webdav.dailyAt", "每天几点"),
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.weight(1f),
                        )
                        var timeMenu by remember { mutableStateOf(false) }
                        Box {
                            TextButton(onClick = { timeMenu = true }) {
                                ButtonText("%02d:00".format(dailyMinutes / 60))
                            }
                            DropdownMenu(
                                expanded = timeMenu,
                                onDismissRequest = { timeMenu = false },
                            ) {
                                for (hour in 0..23) {
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                "%02d:00".format(hour),
                                                style = MaterialTheme.typography.labelMedium,
                                            )
                                        },
                                        onClick = {
                                            dailyMinutes = hour * 60
                                            timeMenu = false
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            packText("webdav.insecure", "忽略证书错误"),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(
                            packText(
                                "webdav.insecureHint",
                                "自签名证书的 NAS 才需要；开启后这个服务器不再校验证书和域名",
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = scheme.onSurfaceVariant,
                        )
                    }
                    Switch(checked = insecureTls, onCheckedChange = { insecureTls = it })
                }
                if (url.startsWith("http://")) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                packText("webdav.allowHttp", "允许明文连接"),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Text(
                                packText(
                                    "webdav.allowHttpHint",
                                    "账号密码和备份会裸传；只在可信局域网里给 http:// 服务器用",
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                color = scheme.error,
                            )
                        }
                        Switch(checked = allowHttp, onCheckedChange = { allowHttp = it })
                    }
                }
                Text(
                    packText(
                        "webdav.hint",
                        "密码保存在应用私有设置里；备份本身包含密钥，远端请自行加密或加访问控制。",
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                )
                Text(
                    packText(
                        "webdav.incrementalHint",
                        "增量备份：只上传相比上一份变化的文件，主链满 7 天就新建完整主链，" +
                            "旧链移入 archive/ 文件夹。恢复会自动下载它依赖的整条链。",
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                )
                // Three actions; English labels are long enough that a plain Row
                // clipped the last one. FlowRow wraps instead of cutting it off.
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(
                        enabled = !ui.webdavBusy && config.ready,
                        onClick = { vm.testWebDav(config) },
                    ) { ButtonText(packText("webdav.test", "测试连接")) }
                    TextButton(
                        enabled = !ui.webdavBusy && !ui.maintenanceBusy && config.ready,
                        onClick = {
                            vm.saveWebDav(config)
                            vm.backupNowWebDav(config)
                        },
                    ) { ButtonText(packText("webdav.backupNow", "立即备份")) }
                    // A forced root is what a user wants after changing servers
                    // or when the chain on this one looks wrong; the plain
                    // button keeps the incremental chain going.
                    TextButton(
                        enabled = !ui.webdavBusy && !ui.maintenanceBusy && config.ready,
                        onClick = {
                            vm.saveWebDav(config)
                            vm.backupNowWebDav(config, forceFull = true)
                        },
                    ) { ButtonText(packText("webdav.backupFull", "完整备份")) }
                    TextButton(
                        enabled = !ui.webdavBusy && config.ready,
                        onClick = {
                            vm.saveWebDav(config)
                            showArchives = true
                        },
                    ) { ButtonText(packText("webdav.archiveManage", "存档管理")) }
                }
                if (ui.webdavBackups.isNotEmpty()) {
                    Text(
                        packText("webdav.count", "找到 {n} 个备份")
                            .replace("{n}", ui.webdavBackups.size.toString()),
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
                if (ui.webdavMessage.isNotBlank()) {
                    Text(
                        ui.webdavMessage,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (ui.webdavMessageError) scheme.error else scheme.primary,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    vm.saveWebDav(config)
                    onDismiss()
                },
            ) { ButtonText(packText("webdav.save", "保存")) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { ButtonText(packText("dialog.cancel", "取消")) }
        },
    )

    if (showArchives) {
        WebDavArchiveDialog(vm) { showArchives = false }
    }
}

/**
 * Archive management: what is on the server, when it was taken, how big it is,
 * plus restore and delete. Restore is the same path as an imported file: the
 * relay backs up the current `~/.pig`, extracts, then the app reconnects.
 */
@Composable
private fun WebDavArchiveDialog(vm: AppViewModel, onDismiss: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val ui = vm.ui
    val config = remember { vm.webDavConfig() }
    var pendingRestore by remember { mutableStateOf<WebDavBackup?>(null) }
    var pendingDelete by remember { mutableStateOf<WebDavBackup?>(null) }
    LaunchedEffect(Unit) { vm.loadWebDavBackups(config) }
    val busy = ui.webdavBusy || ui.maintenanceBusy

    PackPageDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(22.dp),
        containerColor = scheme.surface,
        title = { Text(packText("webdav.archiveTitle", "WebDAV 存档管理")) },
        text = {
            Column(
                Modifier
                    .heightIn(max = 430.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (ui.webdavBackups.isEmpty()) {
                            packText("webdav.none", "远端还没有备份")
                        } else {
                            packText("webdav.count", "找到 {n} 个备份")
                                .replace("{n}", ui.webdavBackups.size.toString())
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        enabled = !busy,
                        onClick = { vm.loadWebDavBackups(config) },
                    ) { ButtonText(packText("webdav.refresh", "刷新")) }
                    TextButton(
                        enabled = !busy,
                        onClick = { vm.backupNowWebDav(config, notify = true) },
                    ) { ButtonText(packText("webdav.backupNow", "立即备份")) }
                    TextButton(
                        enabled = !busy,
                        onClick = { vm.backupNowWebDav(config, notify = true, forceFull = true) },
                    ) { ButtonText(packText("webdav.backupFull", "完整备份")) }
                }
                if (ui.webdavMessage.isNotBlank()) {
                    Text(
                        ui.webdavMessage,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (ui.webdavMessageError) scheme.error else scheme.primary,
                    )
                }
                Text(
                    packText(
                        "webdav.chainHint",
                        "「完整」是一条链的起点，「增量」只含当次变化的文件；" +
                            "每 7 天新建完整主链，旧链移入 archive/ 文件夹。" +
                            "恢复任意一条都会先下载它依赖的完整链。",
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                )
                ui.webdavBackups.forEach { backup ->
                    HorizontalDivider(color = scheme.outline.copy(alpha = 0.35f))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                webDavStamp(backup.name),
                                style = MaterialTheme.typography.labelMedium,
                            )
                            Text(
                                (if (backup.kind == "inc") {
                                    packText("webdav.kindIncremental", "增量")
                                } else {
                                    packText("webdav.kindFull", "完整")
                                }) +
                                    (if (backup.folder == WebDavClient.ARCHIVE_DIR) {
                                        " · " + packText("webdav.archived", "已归档")
                                    } else {
                                        ""
                                    }) + " · " +
                                    webDavSize(backup.size) +
                                    if (backup.modified.isBlank()) "" else " · ${backup.modified.take(16)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = scheme.onSurfaceVariant,
                            )
                        }
                        TextButton(
                            enabled = !busy,
                            onClick = { pendingRestore = backup },
                        ) { ButtonText(packText("webdav.restore", "恢复")) }
                        TextButton(
                            enabled = !busy,
                            onClick = { pendingDelete = backup },
                        ) {
                            ButtonText(
                                packText("webdav.delete", "删除"),
                                color = scheme.error,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { ButtonText(packText("dialog.done", "完成")) }
        },
    )

    pendingRestore?.let { backup ->
        PackAlertDialog(
            onDismissRequest = { pendingRestore = null },
            shape = RoundedCornerShape(22.dp),
            containerColor = scheme.surface,
            title = { Text(packText("webdav.restoreTitle", "从现在这份备份恢复？")) },
            text = {
                Text(
                    packText(
                        "webdav.restoreHint",
                        "{name}\n\n会覆盖 Termux 里的 ~/.pig（恢复前 relay 会自动备份现有数据），之后重连。",
                    ).replace(
                        "{name}",
                        webDavStamp(backup.name) +
                            if (backup.folder == WebDavClient.ARCHIVE_DIR) {
                                "（" + packText("webdav.archived", "已归档") + "）"
                            } else {
                                ""
                            },
                    ),
                    style = MaterialTheme.typography.labelSmall,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        vm.restoreWebDav(config, backup.name, backup.folder)
                        pendingRestore = null
                        onDismiss()
                    },
                ) { ButtonText(packText("webdav.restoreConfirm", "恢复")) }
            },
            dismissButton = {
                TextButton(onClick = { pendingRestore = null }) {
                    ButtonText(packText("dialog.cancel", "取消"))
                }
            },
        )
    }

    pendingDelete?.let { backup ->
        PackAlertDialog(
            onDismissRequest = { pendingDelete = null },
            shape = RoundedCornerShape(22.dp),
            containerColor = scheme.surface,
            title = { Text(packText("webdav.deleteTitle", "删除这份存档？")) },
            text = {
                Text(
                    packText("webdav.deleteHint", "{name}\n\n删除后不可恢复。")
                        .replace("{name}", webDavStamp(backup.name)),
                    style = MaterialTheme.typography.labelSmall,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        vm.deleteWebDav(config, backup.name, backup.folder)
                        pendingDelete = null
                    },
                ) {
                    ButtonText(packText("webdav.deleteConfirm", "删除"), color = scheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) {
                    ButtonText(packText("dialog.cancel", "取消"))
                }
            },
        )
    }
}

/** `pig-backup-20261028-221713.tar.gz` -> `2026-10-28 22:17:13`. */
private fun webDavStamp(name: String): String {
    val stem = when {
        name.startsWith(WebDavClient.FULL_PREFIX) -> name.removePrefix(WebDavClient.FULL_PREFIX)
        name.startsWith(WebDavClient.INC_PREFIX) -> name.removePrefix(WebDavClient.INC_PREFIX)
        name.startsWith(WebDavClient.PREFIX) -> name.removePrefix(WebDavClient.PREFIX)
        else -> name
    }
    val raw = stem.removeSuffix(WebDavClient.SUFFIX)
    // `yyyyMMdd-HHmmss` followed by an optional millisecond part.
    val base = raw.take(15)
    if (base.length != 15 || base[8] != '-') return raw
    return base.substring(0, 4) + "-" + base.substring(4, 6) + "-" + base.substring(6, 8) +
        " " + base.substring(9, 11) + ":" + base.substring(11, 13) + ":" + base.substring(13, 15)
}

private fun webDavSize(bytes: Long): String = when {
    bytes >= 1L shl 30 -> "%.1f GB".format(bytes / (1L shl 30).toFloat()).replace(".0 GB", " GB")
    bytes >= 1L shl 20 -> "%.1f MB".format(bytes / (1L shl 20).toFloat()).replace(".0 MB", " MB")
    bytes >= 1024 -> "${bytes / 1024} KB"
    else -> "$bytes B"
}

/**
 * A fresh backend has no providers, so `get_available_models` is empty. That is
 * not an error: show the two ways to get a model (add an endpoint, or import a
 * backup) instead of letting the first prompt fail in red.
 */
@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun ProviderSetupBanner(vm: AppViewModel, onOpenSettings: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        color = scheme.primaryContainer.copy(alpha = 0.45f),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp),
    ) {
        Column(Modifier.padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        packText("setup.noModels", "还没有可用模型"),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        packText(
                            "setup.noModelsHint",
                            "添加一个供应商/API key，或导入之前的备份；" +
                                "内置 provider 可在 Termux 里运行 pig login。",
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = vm::dismissProviderSetup) {
                    Icon(
                        Icons.Default.Close,
                        contentDescription = packText("a11y.close", "关闭"),
                    )
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = { vm.openProviderManager() }) {
                    ButtonText(packText("setup.addProvider", "添加供应商"))
                }
                TextButton(onClick = onOpenSettings) {
                    ButtonText(packText("setup.openSettings", "备份 / 设置"))
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Composer(
    value: String,
    onValueChange: (String) -> Unit,
    busy: Boolean,
    connected: Boolean,
    attachments: List<PendingImage>,
    layout: UiLayout,
    cornerRadius: Int,
    onSubmit: () -> Unit,
    onSteer: () -> Unit,
    onFollowUp: () -> Unit,
    onStop: () -> Unit,
    onPickImages: () -> Unit,
    onRemoveAttachment: (String) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val components = packComponents()
    val theme = packTheme()
    val composerRadius = if (layout.composerRadius >= 0) {
        layout.composerRadius
    } else {
        theme.composerRadius ?: (cornerRadius + 8)
    }
    val composerAlign = when (layout.composerTextAlign) {
        "center" -> TextAlign.Center
        "end" -> TextAlign.End
        else -> TextAlign.Start
    }
    val composerFamily = if (layout.composerFontFamily.isNotBlank()) {
        packFontFamily(LocalUiPack.current, layout.composerFontFamily)
    } else {
        null
    }
    fun composerTextStyle(base: TextStyle, size: Int): TextStyle {
        var style = if (size > 0) base.copy(fontSize = size.sp) else base
        if (composerFamily != null) style = style.copy(fontFamily = composerFamily)
        if (layout.composerLineHeight > 0f) {
            style = style.copy(lineHeight = (style.fontSize.value * layout.composerLineHeight).sp)
        }
        if (layout.composerLetterSpacing != 0f) {
            style = style.copy(letterSpacing = layout.composerLetterSpacing.sp)
        }
        return style.copy(textAlign = composerAlign)
    }
    val inputStyle = composerTextStyle(MaterialTheme.typography.bodyMedium, layout.composerFontSize)
        .copy(color = scheme.onSurface)
    val placeholderStyle = composerTextStyle(
        MaterialTheme.typography.bodyMedium,
        layout.composerPlaceholderFontSize.takeIf { it > 0 } ?: layout.composerFontSize,
    )
    val selectionColors = TextSelectionColors(
        handleColor = packColor(layout.composerSelectionHandleColor),
        backgroundColor = packColor(layout.composerSelectionColor)
            .copy(alpha = layout.composerSelectionAlpha),
    )
    val surfaces = LocalPigSurfaces.current
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val focusRequester = remember { FocusRequester() }
    val canSend = connected && (value.isNotBlank() || attachments.isNotEmpty())
    val effectiveRadius = composerRadius.coerceAtLeast(22)
    val shape = RoundedCornerShape(effectiveRadius.dp)
    val chipShape = CircleShape
    val borderColor = if (focused) {
        scheme.primary.copy(alpha = 0.72f)
    } else {
        surfaces.hairline
    }
    val placeholderColor = scheme.onSurfaceVariant.copy(alpha = 0.75f)
    val sendSize = 34.dp

    BorderBeam(
        active = busy,
        cornerRadius = effectiveRadius.dp,
        primaryColor = scheme.primary,
        secondaryColor = scheme.tertiary,
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                horizontal = layout.composerMarginH.coerceAtLeast(10).dp,
                vertical = layout.composerMarginV.coerceAtLeast(8).dp,
            ),
    ) {
        GlassSurface(
            tier = GlassTier.Chrome,
            shape = shape,
            elevation = 6.dp,
            borderColor = borderColor,
            borderWidth = if (focused) 1.2.dp else 0.75.dp,
            modifier = Modifier.fillMaxWidth(),
        ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
        ) {
            if (attachments.isNotEmpty()) {
                AttachmentStrip(
                    images = attachments,
                    onRemove = onRemoveAttachment,
                    thumbSize = layout.composerThumbSize.dp,
                    thumbRadius = layout.composerThumbRadius.dp,
                    gap = layout.composerThumbGap.dp,
                    modifier = Modifier
                        .padding(bottom = 8.dp)
                        .horizontalScroll(rememberScrollState()),
                )
            }
            CompositionLocalProvider(LocalTextSelectionColors provides selectionColors) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(
                            min = (layout.composerMinHeight - 24).coerceAtLeast(24).dp,
                            max = if (layout.composerMaxHeight > 0) {
                                layout.composerMaxHeight.dp
                            } else {
                                Dp.Unspecified
                            },
                        ),
                    contentAlignment = Alignment.TopStart,
                ) {
                    if (value.isEmpty()) {
                        Text(
                            if (busy) {
                                packText("composer.steerPlaceholder", "插队指令…")
                            } else {
                                layout.composerPlaceholder.ifBlank {
                                    packText("composer.placeholder", "给 Pig 发消息…")
                                }
                            },
                            style = placeholderStyle,
                            color = placeholderColor,
                        )
                    }
                    BasicTextField(
                        value = value,
                        onValueChange = onValueChange,
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(focusRequester),
                        textStyle = inputStyle,
                        cursorBrush = SolidColor(packColor(layout.composerCursorColor)),
                        maxLines = layout.composerMaxLines,
                        interactionSource = interaction,
                        keyboardOptions = KeyboardOptions(
                            imeAction = if (layout.sendOnEnter) ImeAction.Send else ImeAction.Default,
                        ),
                        keyboardActions = KeyboardActions(
                            onSend = { if (layout.sendOnEnter) onSubmit() },
                        ),
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Soft mist-glass pill actions on the left.
                Row(
                    Modifier
                        .pigPressable(enabled = connected, onClick = onPickImages)
                        .clip(chipShape)
                        .background(surfaces.pillFill, chipShape)
                        .border(0.5.dp, surfaces.hairline, chipShape)
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        packIcon("image", "image"),
                        contentDescription = packText("a11y.attachImage", "添加图片"),
                        modifier = Modifier.size(14.dp),
                        tint = scheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(
                        packText("composer.image", "图片"),
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.width(6.dp))
                Row(
                    Modifier
                        .pigPressable(enabled = connected, onClick = {
                            if (!value.startsWith("/")) onValueChange("/" + value)
                            runCatching { focusRequester.requestFocus() }
                        })
                        .clip(chipShape)
                        .background(surfaces.pillFill, chipShape)
                        .border(0.5.dp, surfaces.hairline, chipShape)
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "/",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = scheme.primary,
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        packText("composer.command", "命令"),
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.weight(1f))
                Spacer(Modifier.width(6.dp))
                AnimatedContent(
                    targetState = Triple(busy, canSend, connected),
                    transitionSpec = {
                        (fadeIn(tween(160)) + scaleIn(tween(180), initialScale = 0.82f)) togetherWith
                            (fadeOut(tween(120)) + scaleOut(tween(140), targetScale = 0.82f))
                    },
                    label = "composerAction",
                ) { (isBusy, sendReady, _) ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (isBusy) {
                            Box(
                                Modifier
                                    .size(sendSize)
                                    .pigPressable(onClick = onStop)
                                    .clip(CircleShape)
                                    .background(scheme.error.copy(alpha = 0.16f))
                                    .border(0.75.dp, scheme.error.copy(alpha = 0.35f), CircleShape),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    packIcon("stop", "stop"),
                                    contentDescription = packText("a11y.stop", "停止"),
                                    modifier = Modifier.size(15.dp),
                                    tint = scheme.error,
                                )
                            }
                            if (sendReady) {
                                Spacer(Modifier.width(6.dp))
                                Box(
                                    Modifier
                                        .size(sendSize)
                                        .pigPressable(onClick = onSteer, onLongClick = onFollowUp)
                                        .clip(CircleShape)
                                        .background(scheme.primary),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        packIcon("send", "send"),
                                        contentDescription = packText("a11y.steer", "插队"),
                                        modifier = Modifier.size(16.dp),
                                        tint = scheme.onPrimary,
                                    )
                                }
                            }
                        } else {
                            Box(
                                Modifier
                                    .size(sendSize)
                                    .pigPressable(enabled = sendReady, onClick = onSubmit)
                                    .clip(CircleShape)
                                    .background(
                                        if (sendReady) scheme.primary else surfaces.pillFill,
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    packIcon("send", "send"),
                                    contentDescription = packText("a11y.send", "发送"),
                                    modifier = Modifier.size(16.dp),
                                    tint = if (sendReady) scheme.onPrimary else scheme.onSurfaceVariant.copy(alpha = 0.5f),
                                )
                            }
                        }
                    }
                }
            }
            if (busy && canSend && components.showSteerHint) {
                Text(
                    packText("composer.steerHint", "点发送=插队 · 长按=排队"),
                    modifier = Modifier.padding(start = 4.dp, top = 4.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                )
            }
            if (!connected) {
                Text(
                    packText("composer.offline", "未连接 · 点右上角重连，或从菜单启动 relay"),
                    modifier = Modifier.padding(start = 4.dp, top = 5.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                )
            }
        }
        }
    }
}

@Composable
private fun TypingRow(label: String, avatarShadow: Boolean = false, startedAt: Long = 0L) {
    val scheme = MaterialTheme.colorScheme
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            delay(1_000)
        }
    }
    val seconds = if (startedAt > 0L) {
        ((now - startedAt).coerceAtLeast(0L) / 1000L)
    } else {
        0L
    }
    val caption = packText("status.thinking", "思考中")
    GlassSurface(
        tier = GlassTier.Card,
        shape = RoundedCornerShape(14.dp),
        elevation = 0.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier.padding(horizontal = 13.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ThinkingOrb(
                color = scheme.primary,
                size = 20.dp,
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    packText("chat.workingNow", "{label} 正在工作")
                        .replace("{label}", label),
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant.copy(alpha = 0.85f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(1.dp))
                ShimmerText(
                    text = caption,
                    style = MaterialTheme.typography.labelMedium,
                    color = scheme.onSurface,
                )
            }
            if (seconds > 0L) {
                Spacer(Modifier.width(8.dp))
                Text(
                    "${seconds}s",
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant.copy(alpha = 0.78f),
                    maxLines = 1,
                )
            }
        }
    }
}

/**
 * Extension dialogs (`confirm` / `select` / `input` / `editor`) such as the
 * permission-system prompt. The body is selectable and copyable because it is
 * often command-line help. Tapping the chat (the dialog scrim) only hides the
 * dialog: the request stays pending and the banner above the composer brings
 * it back, so a stray tap cannot deny a tool call.
 */
@Composable
private fun PendingDialog(request: UiRequest, vm: AppViewModel) {
    var value by remember(request.id) { mutableStateOf(request.prefill) }
    var selected by remember(request.id) { mutableStateOf(-1) }
    val scheme = MaterialTheme.colorScheme
    val theme = packTheme()
    val toolCard = LocalUiPack.current.layout.toolCard
    val shape = RoundedCornerShape((theme.cardRadius ?: theme.cornerRadius).coerceAtLeast(10).dp)
    val scroll = rememberScrollState()
    val copyText = remember(request.title, request.message, request.options) {
        buildString {
            append(request.title.ifBlank { request.method })
            request.message?.takeIf { it.isNotBlank() }?.let { append("\n\n").append(it) }
            request.options.forEachIndexed { index, option ->
                append("\n").append(index + 1).append(". ").append(option)
            }
        }
    }
    val isConfirm = request.method == "confirm"
    val pendingBehind = vm.ui.pendingQueue
    val eyebrow = when (request.method) {
        "select" -> packText("dialog.eyebrowSelect", "请选择一项")
        "input", "editor" -> packText("dialog.eyebrowInput", "填写内容")
        else -> packText("dialog.eyebrowConfirm", "需要你的确认")
    }
    val accent = if (isConfirm) scheme.secondary else scheme.primary

    Dialog(
        onDismissRequest = vm::hidePending,
        properties = DialogProperties(
            dismissOnBackPress = true,
            dismissOnClickOutside = true,
        ),
    ) {
        Surface(
            shape = shape,
            color = scheme.surface,
            border = BorderStroke(1.dp, scheme.outline.copy(alpha = 0.9f)),
            tonalElevation = 0.dp,
            shadowElevation = 12.dp,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                Modifier
                    .padding(16.dp)
                    .heightIn(max = 560.dp)
                    .verticalScroll(scroll),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier
                            .size(toolCard.iconBoxSize.dp)
                            .clip(RoundedCornerShape(toolCard.iconRadius.dp))
                            .background(accent.copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            packIcon(if (isConfirm) "warning" else "check", if (isConfirm) "warning" else "check"),
                            contentDescription = null,
                            modifier = Modifier.size(toolCard.iconSize.dp),
                            tint = accent,
                        )
                    }
                    Spacer(Modifier.width(9.dp))
                    Text(
                        eyebrow,
                        style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.6.sp),
                        color = accent,
                        modifier = Modifier.weight(1f),
                    )
                    if (pendingBehind > 0) {
                        Surface(
                            color = scheme.surfaceVariant.copy(alpha = 0.7f),
                            shape = RoundedCornerShape(999.dp),
                        ) {
                            Text(
                                packText("dialog.behind", "后面还有 {count} 个请求")
                                    .replace("{count}", pendingBehind.toString()),
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                style = MaterialTheme.typography.labelSmall,
                                color = scheme.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.width(4.dp))
                    }
                    CopyButton { vm.copyText(copyText) }
                }
                Spacer(Modifier.height(7.dp))
                Text(
                    request.title.ifBlank {
                        when (request.method) {
                            "select" -> packText("dialog.selectTitle", "请选择")
                            "input", "editor" -> packText("dialog.inputTitle", "请输入")
                            else -> packText("dialog.confirmTitle", "确认操作")
                        }
                    },
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = packColor("onSurface"),
                )
                request.message?.takeIf { it.isNotBlank() }?.let { message ->
                    Spacer(Modifier.height(8.dp))
                    SelectionContainer {
                        Text(
                            message,
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = if (looksLikeCommandHelp(message)) {
                                    packCodeFont()
                                } else {
                                    FontFamily.Default
                                },
                            ),
                            color = scheme.onSurfaceVariant,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(scheme.surfaceVariant.copy(alpha = 0.55f))
                                .border(1.dp, scheme.outline.copy(alpha = 0.7f), RoundedCornerShape(8.dp))
                                .padding(10.dp),
                        )
                    }
                }
                when (request.method) {
                    "select" -> request.options.forEachIndexed { index, option ->
                        Spacer(Modifier.height(7.dp))
                        val chosen = selected == index
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (chosen) scheme.primary.copy(alpha = 0.14f) else scheme.surfaceVariant.copy(alpha = 0.45f))
                                .border(
                                    1.dp,
                                    if (chosen) scheme.primary else scheme.outline.copy(alpha = 0.9f),
                                    RoundedCornerShape(8.dp),
                                )
                                .clickable { selected = index }
                                .padding(horizontal = 10.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                Modifier
                                    .size(20.dp)
                                    .clip(RoundedCornerShape(5.dp))
                                    .background(if (chosen) scheme.primary else scheme.surface)
                                    .border(
                                        1.dp,
                                        if (chosen) Color.Transparent else scheme.outline.copy(alpha = 0.9f),
                                        RoundedCornerShape(5.dp),
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    (index + 1).toString(),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (chosen) scheme.onPrimary else scheme.onSurfaceVariant,
                                )
                            }
                            Spacer(Modifier.width(9.dp))
                            Text(
                                option,
                                style = MaterialTheme.typography.bodySmall,
                                color = scheme.onSurface,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                    "input" -> {
                        Spacer(Modifier.height(9.dp))
                        OutlinedTextField(
                            value = value,
                            onValueChange = { value = it },
                            modifier = Modifier.fillMaxWidth(),
                            placeholder = { Text(request.placeholder ?: "") },
                        )
                    }
                    "editor" -> {
                        Spacer(Modifier.height(9.dp))
                        OutlinedTextField(
                            value = value,
                            onValueChange = { value = it },
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 160.dp),
                            maxLines = 12,
                        )
                    }
                }
                Spacer(Modifier.height(14.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    when (request.method) {
                        "select" -> {
                            TextButton(onClick = { vm.answer(cancelled = true) }) {
                                ButtonText(packText("dialog.cancel", "取消"))
                            }
                            Spacer(Modifier.width(6.dp))
                            Button(
                                onClick = {
                                    if (selected in request.options.indices) {
                                        vm.answer(value = request.options[selected])
                                    }
                                },
                                enabled = selected in request.options.indices,
                            ) {
                                ButtonText(
                                    packText("dialog.continue", "继续"),
                                    color = scheme.onPrimary,
                                )
                            }
                        }
                        "confirm" -> {
                            OutlinedButton(onClick = { vm.answer(confirmed = false) }) {
                                ButtonText(
                                    packText("dialog.deny", "拒绝"),
                                    color = scheme.error,
                                )
                            }
                            Spacer(Modifier.width(6.dp))
                            Button(onClick = { vm.answer(confirmed = true) }) {
                                ButtonText(
                                    packText("dialog.allow", "允许"),
                                    color = scheme.onPrimary,
                                )
                            }
                        }
                        else -> {
                            TextButton(onClick = { vm.answer(cancelled = true) }) {
                                ButtonText(packText("dialog.cancel", "取消"))
                            }
                            Spacer(Modifier.width(6.dp))
                            Button(onClick = { vm.answer(value = value) }) {
                                ButtonText(
                                    packText("dialog.ok", "确定"),
                                    color = scheme.onPrimary,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Heuristic: show command lines / help in the code font. */
private fun looksLikeCommandHelp(text: String): Boolean {
    val lines = text.lineSequence().filter { it.isNotBlank() }.take(8).toList()
    if (lines.isEmpty()) return false
    val shellish = lines.count { line ->
        line.startsWith("$") || line.startsWith("#") || line.startsWith(">") ||
            line.contains(" --") || line.contains("Usage:") || line.contains("用法:") ||
            line.startsWith("/") || line.startsWith("- ")
    }
    return shellish * 2 >= lines.size
}

/** The pending request is still waiting after the user tapped the chat. */
@Composable
private fun HiddenRequestBanner(request: UiRequest, onOpen: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 3.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(scheme.secondary.copy(alpha = 0.14f))
            .clickable { onOpen() }
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            packIcon("warning", "warning"),
            contentDescription = null,
            modifier = Modifier.size(13.dp),
            tint = scheme.secondary,
        )
        Spacer(Modifier.width(6.dp))
        Text(
            packText("dialog.pendingHidden", "有待确认的请求")
                .replace("{title}", request.title.ifBlank { request.method }),
            style = MaterialTheme.typography.labelSmall,
            color = scheme.secondary,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            packText("dialog.pendingOpen", "查看"),
            style = MaterialTheme.typography.labelSmall,
            color = scheme.primary,
        )
    }
}

@Composable
private fun StatusBar(status: String, extensionStatuses: Map<String, String>) {
    val scheme = MaterialTheme.colorScheme
    val activity = when (status) {
        "thinking" -> packText("status.thinking", "思考中")
        "working" -> packText("status.working", "处理中")
        "compacting" -> packText("status.compacting", "压缩中")
        "retrying" -> packText("status.retrying", "重试中")
        "switching" -> packText("status.switching", "切换中")
        "starting" -> packText("status.starting", "正在新建对话…")
        "restoring" -> packText("status.restoring", "恢复中")
        else -> status
    }.trim()
    // Extension lines (⏱ rate, 🔒 permission mode, ...) outlive the turn they
    // were written in. They are labels, not activity: no spinner once the agent
    // has stopped, otherwise the ring keeps turning forever.
    val extras = extensionStatuses.values.filter { it.isNotBlank() && it != activity }
    val label = (listOf(activity) + extras).filter { it.isNotBlank() }.joinToString(" · ")
    val chrome = LocalUiPack.current.layout.chrome
    GlassSurface(
        tier = GlassTier.Pill,
        shape = CircleShape,
        elevation = 2.dp,
        modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
    ) {
        Row(
            Modifier.padding(
                horizontal = chrome.statusPaddingH.coerceAtLeast(12).dp,
                vertical = chrome.statusPaddingV.coerceAtLeast(5).dp,
            ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (activity.isNotBlank()) {
                ThinkingOrb(
                    color = packColor(chrome.statusSpinnerColor),
                    size = 14.dp,
                )
                Spacer(Modifier.width(8.dp))
                ShimmerText(
                    text = label,
                    style = if (chrome.statusSize > 0) {
                        MaterialTheme.typography.labelSmall.copy(fontSize = chrome.statusSize.sp)
                    } else {
                        MaterialTheme.typography.labelSmall
                    },
                    color = packColor(chrome.statusColor),
                )
            } else {
                Text(
                    label,
                    style = if (chrome.statusSize > 0) {
                        MaterialTheme.typography.labelSmall.copy(fontSize = chrome.statusSize.sp)
                    } else {
                        MaterialTheme.typography.labelSmall
                    },
                    color = packColor(chrome.statusColor),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun ErrorBanner(message: String, onDismiss: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val context = LocalContext.current
    val copied = packText("toast.copied", "已复制")
    Surface(
        color = scheme.errorContainer,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, scheme.error.copy(alpha = 0.35f)),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 2.dp, top = 7.dp, bottom = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                packIcon("warning", "warning"),
                contentDescription = null,
                modifier = Modifier.size(17.dp),
                tint = scheme.error,
            )
            Spacer(Modifier.width(8.dp))
            Text(
                message,
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onErrorContainer,
                modifier = Modifier.weight(1f),
            )
            IconButton(
                onClick = {
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE)
                        as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("Pig error", message))
                    Toast.makeText(context, copied, Toast.LENGTH_SHORT).show()
                },
                modifier = Modifier.size(32.dp),
            ) {
                Icon(
                    packIcon("copy", "copy"),
                    contentDescription = packText("a11y.copy", "复制"),
                    modifier = Modifier.size(15.dp),
                    tint = scheme.onErrorContainer,
                )
            }
            IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                Icon(
                    packIcon("close", "close"),
                    contentDescription = packText("a11y.close", "关闭"),
                    modifier = Modifier.size(16.dp),
                    tint = scheme.onErrorContainer,
                )
            }
        }
    }
}

private fun formatTokens(tokens: Int): String = when {
    tokens >= 1_000_000 -> "%.1f".format(tokens / 1_000_000f).removeSuffix(".0") + "M"
    tokens >= 1000 -> "${tokens / 1000}K"
    else -> "$tokens"
}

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
private fun ExtensionManagerDialog(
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
