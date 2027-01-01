package com.linuxwff.pigapp.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.linuxwff.pigapp.TypeScale
import kotlinx.coroutines.delay

sealed interface MarkdownSegment {
    data class Text(val text: String) : MarkdownSegment
    data class Code(val language: String, val code: String) : MarkdownSegment
}

private val fenceRegex = Regex("""^\s*(`{3,}|~{3,})(.*)$""")

/**
 * CommonMark closing fence: at most three spaces of indent, at least as many
 * fence characters as the opener, then only whitespace. `startsWith(fence)`
 * used to close a ``` block at the first ```` inside it (a common way to show
 * fenced markdown), cutting the code block in half.
 */
private fun closesFence(line: String, ch: Char, length: Int): Boolean {
    var i = 0
    while (i < line.length && line[i] == ' ') i++
    if (i > 3) return false
    var run = 0
    while (i < line.length && line[i] == ch) {
        i++
        run++
    }
    if (run < length) return false
    return line.substring(i).isBlank()
}

fun splitCodeFences(text: String): List<MarkdownSegment> {
    val lines = text.lines()
    val out = mutableListOf<MarkdownSegment>()
    val buffer = StringBuilder()
    fun flushText() {
        val value = buffer.toString().trimEnd()
        if (value.isNotBlank()) out.add(MarkdownSegment.Text(value))
        buffer.setLength(0)
    }
    var index = 0
    while (index < lines.size) {
        val match = fenceRegex.find(lines[index])
        if (match == null) {
            if (buffer.isNotEmpty()) buffer.append('\n')
            buffer.append(lines[index])
            index++
            continue
        }
        flushText()
        val fence = match.groupValues[1]
        val language = match.groupValues[2].trim()
        val code = StringBuilder()
        index++
        while (index < lines.size && !closesFence(lines[index], fence[0], fence.length)) {
            if (code.isNotEmpty()) code.append('\n')
            code.append(lines[index])
            index++
        }
        if (index < lines.size) index++ // closing fence
        out.add(MarkdownSegment.Code(language, code.toString()))
    }
    flushText()
    return out
}

/**
 * Markdown with fenced code blocks rendered as collapsed cards.
 *
 * Fenced code is split out first so a long answer does not parse its code as
 * text; everything else goes to [PigMarkdown], which renders the whole block
 * itself — including the search marks, so there is no second renderer.
 */
@Composable
fun AssistantMarkdown(
    text: String,
    modifier: Modifier = Modifier,
    types: TypeScale = TypeScale(),
    cornerRadius: Int = 16,
    codeBlockRadius: Int = -1,
    codeBlockBorderAlpha: Float = 0.35f,
    selectionMode: Boolean = false,
    // Open/closed state per code block, hoisted by the caller: long-pressing a
    // message to enter selection mode remounts the body, and state remembered
    // inside the block would snap back to collapsed.
    codeToggleState: SnapshotStateMap<Int, Boolean>? = null,
    onCopy: ((String) -> Unit)? = null,
    /** Search term to mark inside the rendered text. */
    highlightQuery: String = "",
) {
    val localToggles = remember { mutableStateMapOf<Int, Boolean>() }
    val toggles = codeToggleState ?: localToggles
    val segments = remember(text) { MarkdownCache.segments(text) }
    Column(modifier) {
        segments.forEachIndexed { index, segment ->
            if (index > 0) Spacer(Modifier.height(6.dp))
            when (segment) {
                is MarkdownSegment.Text -> PigMarkdown(
                    text = segment.text,
                    modifier = Modifier.fillMaxWidth(),
                    types = types,
                    cornerRadius = cornerRadius,
                    selectionMode = selectionMode,
                    highlightQuery = highlightQuery,
                )
                is MarkdownSegment.Code -> CollapsibleCode(
                    language = segment.language,
                    code = segment.code,
                    cornerRadius = if (codeBlockRadius >= 0) codeBlockRadius else cornerRadius,
                    borderAlpha = codeBlockBorderAlpha,
                    expanded = toggles[index] == true,
                    onToggle = { toggles[index] = toggles[index] != true },
                    onCopy = onCopy,
                    highlightQuery = highlightQuery,
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CollapsibleCode(
    language: String,
    code: String,
    cornerRadius: Int,
    borderAlpha: Float,
    expanded: Boolean,
    onToggle: () -> Unit,
    onCopy: ((String) -> Unit)? = null,
    highlightQuery: String = "",
) {
    val md = LocalUiPack.current.layout.markdown
    val scheme = MaterialTheme.colorScheme
    val surfaces = LocalPigSurfaces.current
    val components = packComponents()
    val shape = RoundedCornerShape(cornerRadius.coerceIn(10, 16).dp)
    val lineCount = remember(code) { code.count { it == '\n' } + 1 }
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(PigMotion.CollapseMs, easing = PigMotion.collapseEasing),
        label = "codeChevron",
    )
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1_200)
            copied = false
        }
    }
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(packColor(md.codeBlockBackground).copy(alpha = md.codeBlockAlpha.coerceAtLeast(0.75f)))
            .border(0.75.dp, surfaces.hairline.copy(alpha = (surfaces.hairline.alpha + borderAlpha * 0.25f).coerceAtMost(0.55f)), shape),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                // Long-press must not toggle: it is how the message enters
                // selection mode, and a no-op long-press handler keeps the
                // release from being reported as a click.
                .combinedClickable(onClick = onToggle, onLongClick = {})
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
        ) {
            Text(
                language.ifBlank { packText("markdown.code", "code") },
                style = MaterialTheme.typography.labelSmall,
                color = scheme.primary,
                modifier = Modifier.weight(1f),
            )
            if (onCopy != null) {
                Box(
                    Modifier
                        .pigPressable(onClick = {
                            onCopy(code)
                            copied = true
                        })
                        .clip(RoundedCornerShape(6.dp))
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                ) {
                    AnimatedContent(
                        targetState = copied,
                        transitionSpec = {
                            (fadeIn(tween(140)) + scaleIn(initialScale = 0.75f)) togetherWith
                                (fadeOut(tween(120)) + scaleOut(targetScale = 0.75f))
                        },
                        label = "codeCopyIcon",
                    ) { isCopied ->
                        Icon(
                            packIcon(if (isCopied) "check" else "copy", if (isCopied) "check" else "copy"),
                            contentDescription = packText("markdown.copyCode", "复制代码"),
                            modifier = Modifier.size(14.dp),
                            tint = if (isCopied) scheme.tertiary else scheme.onSurfaceVariant,
                        )
                    }
                }
                Spacer(Modifier.width(6.dp))
            }
            Text(
                packText("markdown.lines", "{count} 行").replace("{count}", lineCount.toString()),
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(6.dp))
            Icon(
                packIcon("chevronDown", "down"),
                contentDescription = null,
                modifier = Modifier
                    .size(15.dp)
                    .rotate(chevronRotation),
                tint = scheme.onSurfaceVariant,
            )
        }
        AnimatedExpand(visible = expanded) {
            val shown = remember(code, components.codeFenceMaxLines) {
                val lines = code.lineSequence().take(components.codeFenceMaxLines).toList()
                lines.joinToString("\n").ifEmpty { " " } +
                    if (code.lineSequence().count() > components.codeFenceMaxLines) "\n…" else ""
            }
            Column(Modifier.fillMaxWidth()) {
                HorizontalDivider(thickness = 0.5.dp, color = surfaces.hairline)
                Box(
                    Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(12.dp),
                ) {
                    Text(
                        remember(shown, highlightQuery) {
                            buildAnnotatedString { appendHighlighted(shown, highlightQuery) }
                        },
                        color = scheme.onSurface,
                        fontFamily = packCodeFont(),
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                        softWrap = false,
                    )
                }
            }
        }
    }
}
