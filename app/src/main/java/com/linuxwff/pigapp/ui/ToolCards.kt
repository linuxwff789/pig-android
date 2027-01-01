package com.linuxwff.pigapp.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.pointer.pointerInput
import com.linuxwff.pigapp.ChatMsg
import com.linuxwff.pigapp.I18n
import com.linuxwff.pigapp.UiToolCardAppearance
import com.linuxwff.pigapp.formatChatTime
import com.linuxwff.pigapp.formatToolDuration
import com.linuxwff.pigapp.toolPresentation
import kotlinx.coroutines.delay

/** Cards rendered at once when a tool group is expanded. */
private const val GROUP_PAGE = 25

@Composable
internal fun ToolGroupCard(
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
internal fun ToolCard(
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
