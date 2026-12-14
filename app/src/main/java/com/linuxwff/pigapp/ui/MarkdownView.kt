package com.linuxwff.pigapp.ui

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
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.linuxwff.pigapp.TypeScale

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
    val components = packComponents()
    val shape = RoundedCornerShape((cornerRadius / 2).coerceAtLeast(6).dp)
    val lineCount = remember(code) { code.count { it == '\n' } + 1 }
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(packColor(md.codeBlockBackground).copy(alpha = md.codeBlockAlpha))
            .border(1.dp, packColor(md.codeBlockBorderColor).copy(alpha = borderAlpha), shape),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                // Long-press must not toggle: it is how the message enters
                // selection mode, and a no-op long-press handler keeps the
                // release from being reported as a click.
                .combinedClickable(onClick = onToggle, onLongClick = {})
                .padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
        ) {
            Text(
                language.ifBlank { packText("markdown.code", "code") },
                style = MaterialTheme.typography.labelSmall,
                color = scheme.secondary,
                modifier = Modifier.weight(1f),
            )
            if (onCopy != null) {
                // Copies the whole block, not the truncated preview shown here.
                Icon(
                    packIcon("copy", "copy"),
                    contentDescription = packText("markdown.copyCode", "复制代码"),
                    modifier = Modifier
                        .size(15.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .clickable { onCopy(code) }
                        .padding(1.dp),
                    tint = scheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(7.dp))
            }
            Text(
                packText("markdown.lines", "{count} 行").replace("{count}", lineCount.toString()),
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(6.dp))
            Text(
                if (expanded) {
                    packText("tool.collapse", "收起")
                } else {
                    packText("tool.expand", "展开")
                },
                style = MaterialTheme.typography.labelSmall,
                color = scheme.primary,
            )
            Icon(
                packIcon(if (expanded) "chevronUp" else "chevronDown", if (expanded) "up" else "down"),
                contentDescription = null,
                modifier = Modifier.size(14.dp),
                tint = scheme.primary,
            )
        }
        if (expanded) {
            val shown = remember(code, components.codeFenceMaxLines) {
                val lines = code.lineSequence().take(components.codeFenceMaxLines).toList()
                lines.joinToString("\n").ifEmpty { " " } +
                    if (code.lineSequence().count() > components.codeFenceMaxLines) "\n…" else ""
            }
            Box(
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(10.dp),
            ) {
                Text(
                    remember(shown, highlightQuery) {
                        buildAnnotatedString { appendHighlighted(shown, highlightQuery) }
                    },
                    fontFamily = packCodeFont(),
                    fontSize = 11.sp,
                    softWrap = false,
                )
            }
        }
    }
}
