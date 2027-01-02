package com.linuxwff.pigapp.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import com.linuxwff.pigapp.AppLog
import com.linuxwff.pigapp.BackendInfo
import com.linuxwff.pigapp.ChatMsg
import com.linuxwff.pigapp.Role
import com.linuxwff.pigapp.TypeScale
import com.linuxwff.pigapp.formatChatTime
import com.linuxwff.pigapp.formatToolDuration
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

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

/** Lines kept above a search hit when a tool result is windowed to it. */
internal const val WINDOW_BEFORE_HIT = 12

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
internal fun MessageList(
    messages: List<ChatMsg>,
    busy: Boolean,
    status: String = "",
    turnStartedAt: Long = 0L,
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
    backends: List<BackendInfo> = emptyList(),
    activeBackend: String = "pig",
    supportsBackends: Boolean = false,
    onSelectBackend: (String) -> Unit = {},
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
    // Keep the live activity step row visible inside the transcript throughout
    // the entire running turn so the user always sees the current step + timer.
    val showTyping = busy
    // The waiting pill counts from the relay-synced turnStartedAt when
    // available (survives app restart/reconnect), falling back to local time.
    var typingStart by remember { mutableStateOf(if (turnStartedAt > 0L) turnStartedAt else System.currentTimeMillis()) }
    LaunchedEffect(busy, turnStartedAt) {
        if (busy) {
            typingStart = if (turnStartedAt > 0L) turnStartedAt else System.currentTimeMillis()
        }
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
            EmptyState(
                onSuggestion = onSuggestion,
                avatarSize = emptyAvatarSize,
                backends = backends,
                activeBackend = activeBackend,
                supportsBackends = supportsBackends,
                onSelectBackend = onSelectBackend,
            )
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
                    TypingRow(assistantLabel, avatarShadow, typingStart, status)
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
internal val chatWhitespace = Regex("\\s+")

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

/**
 * Segmented Mist Glass pill switcher for PiG / AGY / DSH agent backends.
 * Used in both the chat empty state and the navigation drawer header.
 */
@Composable
internal fun BackendSwitcherBar(
    backends: List<BackendInfo>,
    activeBackend: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
    busyBackends: Set<String> = emptySet(),
) {
    if (backends.isEmpty()) return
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
            backends.forEach { backend ->
                val selected = backend.id == activeBackend
                val enabled = backend.available
                val isRunning = backend.id in busyBackends
                val pillColor = when {
                    selected -> scheme.primary
                    else -> Color.Transparent
                }
                val textColor = when {
                    selected -> scheme.onPrimary
                    enabled -> scheme.onSurface
                    else -> scheme.onSurfaceVariant.copy(alpha = 0.5f)
                }
                val dotColor = when {
                    selected && isRunning -> scheme.onPrimary
                    isRunning -> scheme.primary
                    selected -> scheme.onPrimary
                    enabled -> scheme.tertiary
                    else -> scheme.onSurfaceVariant.copy(alpha = 0.35f)
                }
                Box(
                    Modifier
                        .weight(1f)
                        .clip(CircleShape)
                        .background(pillColor)
                        .then(
                            if (selected) {
                                Modifier.border(
                                    0.75.dp,
                                    surfaces.rimHighlight.copy(alpha = 0.28f),
                                    CircleShape,
                                )
                            } else {
                                Modifier
                            },
                        )
                        .pigPressable(
                            enabled = enabled,
                            onClick = { onSelect(backend.id) },
                        )
                        .padding(horizontal = 8.dp, vertical = 7.dp),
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
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyState(
    onSuggestion: (String) -> Unit,
    avatarSize: Int,
    backends: List<BackendInfo> = emptyList(),
    activeBackend: String = "pig",
    supportsBackends: Boolean = false,
    onSelectBackend: (String) -> Unit = {},
) {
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
            if (supportsBackends && backends.isNotEmpty()) {
                Spacer(Modifier.height(14.dp))
                StaggeredReveal(index = 2, riseDp = 10.dp) {
                    BackendSwitcherBar(
                        backends = backends,
                        activeBackend = activeBackend,
                        onSelect = onSelectBackend,
                        modifier = Modifier.widthIn(max = 300.dp),
                    )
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
internal fun CopyButton(onClick: () -> Unit) {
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
internal fun ThinkingBlock(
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

/** Highlight [query] inside [text] for a plain (non-Markdown) block. */
internal fun highlightedTextOf(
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
                            color = scheme.onBackground,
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

@Composable
private fun TypingRow(
    label: String,
    avatarShadow: Boolean = false,
    startedAt: Long = 0L,
    status: String = "",
) {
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
    val elapsedText = when {
        seconds >= 60L -> "${seconds / 60L}m ${"%02d".format(seconds % 60L)}s"
        seconds > 0L -> "${seconds}s"
        else -> ""
    }
    val caption = formatActivityStatus(status).ifBlank { packText("status.thinking", "思考中") }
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
                Text(
                    text = caption,
                    style = MaterialTheme.typography.labelMedium,
                    color = scheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (elapsedText.isNotEmpty()) {
                Spacer(Modifier.width(8.dp))
                Text(
                    elapsedText,
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.primary,
                    maxLines = 1,
                )
            }
        }
    }
}
