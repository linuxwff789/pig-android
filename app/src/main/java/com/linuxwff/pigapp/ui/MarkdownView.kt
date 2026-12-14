package com.linuxwff.pigapp.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mikepenz.markdown.compose.components.MarkdownComponentModel
import com.mikepenz.markdown.compose.components.markdownComponents
import com.linuxwff.pigapp.AppLog
import com.linuxwff.pigapp.TypeScale
import com.mikepenz.markdown.m3.Markdown
import com.mikepenz.markdown.m3.markdownColor
import com.mikepenz.markdown.m3.markdownTypography
import com.mikepenz.markdown.model.ImageData
import com.mikepenz.markdown.model.DefaultMarkdownAnnotator
import com.mikepenz.markdown.model.ImageTransformer
import com.mikepenz.markdown.utils.buildMarkdownAnnotatedString
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.MarkdownTokenTypes
import org.intellij.markdown.parser.MarkdownParser
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.ast.findChildOfType
import org.intellij.markdown.ast.getTextInNode
import org.intellij.markdown.flavours.gfm.GFMElementTypes
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.flavours.gfm.GFMTokenTypes

/**
 * Markdown images (`![alt](url)`): the bytes come from [RemoteImages]; a null
 * return while they are in flight means "nothing to draw yet". The snapshot
 * map flips when the fetch finishes and the block redraws.
 */
private class PigImageTransformer(private val cornerRadius: Int) : ImageTransformer {
    @Composable
    override fun transform(link: String): ImageData? {
        LaunchedEffect(link) { RemoteImages.request(link) }
        val image = RemoteImages.get(link) ?: return null
        return ImageData(
            painter = BitmapPainter(image.bitmap),
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp)
                .clip(RoundedCornerShape(cornerRadius.dp))
                .clickable { ImageViewer.show(image.bitmap, image.mimeType) },
            contentDescription = link,
        )
    }
}


/**
 * A pack can pick a code background that is almost identical to the page
 * (light themes often set `surfaceVariant` a shade off white). When the
 * contrast ratio falls below 1.25, nudge it toward the body text colour so
 * inline code stays visible instead of looking like plain text.
 */
private fun readableInlineCode(configured: Color, page: Color): Color {
    val base = configured.compositeOver(page)
    val a = base.luminance()
    val b = page.luminance()
    val ratio = (maxOf(a, b) + 0.05f) / (minOf(a, b) + 0.05f)
    if (ratio >= 1.25f) return base
    val ink = if (b > 0.5f) Color(0xFF1A1C22) else Color(0xFFECEEF5)
    return lerp(base, ink, 0.16f)
}

/** Markdown with a GFM table renderer (the m3 renderer has no table component). */
@Composable
fun PigMarkdown(
    text: String,
    modifier: Modifier = Modifier,
    types: TypeScale = TypeScale(),
    cornerRadius: Int = 16,
    /**
     * While a transcript selection is active, drop inline-code backgrounds:
     * Compose paints span backgrounds *above* the selection highlight, so an
     * opaque code span punches a hole through the selected range.
     */
    selectionMode: Boolean = false,
    /** Search term to mark inside the rendered text (formatting is kept). */
    highlightQuery: String = "",
) {
    val themeTypography = MaterialTheme.typography
    // The library's annotator is only consulted by paragraph and header
    // text; a list item goes through the plain text component, so a hit
    // inside "- 建议：…" or "3. **…**" was never marked. Route the text
    // component through the annotated builder, which reads the annotator
    // Markdown() provides, so every leaf is offered to it.
    val mark = SearchMark
    val ink = SearchInk
    val components = remember(cornerRadius, highlightQuery, mark, ink) {
        markdownComponents(
            // The library builds a paragraph's string itself and offers only
            // its top-level text to the annotator; a term inside **bold**,
            // italic or inline code sits in a child node that is never offered.
            // Build the paragraph here instead, so every text leaf is marked
            // whatever wraps it.
            paragraph = { model ->
                val annotated = buildAnnotatedString {
                    appendMarked(model.content, model.node, highlightQuery, mark, ink)
                }
                Text(annotated, style = themeTypography.bodyLarge)
            },
            // The library dispatches some paragraphs (list items among them)
            // through the text slot with the whole node; take that too.
            text = { model ->
                val annotated = buildAnnotatedString {
                    appendMarked(model.content, model.node, highlightQuery, mark, ink)
                }
                Text(annotated, style = themeTypography.bodyLarge)
            },
            custom = { type, model ->
                if (type == GFMElementTypes.TABLE) {
                    MarkdownTable(model, cornerRadius)
                } else {
                    // Unknown block: show its raw source instead of dropping it.
                    Text(
                        model.node.getTextInNode(model.content).toString().trim(),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            },
        )
    }
    // The library's annotator is only consulted by paragraph and header
    // text; a list item goes through the plain text component and a hit
    // inside "- 建议：…" or "3. **…**" was never marked. Route the text
    // component through the annotated builder so every leaf is offered
    // to the annotator.
    val imageTransformer = remember(cornerRadius) { PigImageTransformer(cornerRadius) }
    val typography = markdownTypography(
        h1 = themeTypography.headlineLarge,
        h2 = themeTypography.headlineMedium,
        h3 = themeTypography.headlineSmall,
        h4 = themeTypography.titleLarge,
        h5 = themeTypography.titleMedium,
        h6 = themeTypography.titleSmall,
        text = themeTypography.bodyLarge,
        paragraph = themeTypography.bodyLarge,
        ordered = themeTypography.bodyLarge,
        bullet = themeTypography.bodyLarge,
        list = themeTypography.bodyLarge,
        code = themeTypography.bodyMedium.copy(
            fontFamily = packCodeFont(),
            fontSize = types.code.sp,
        ),
        quote = themeTypography.bodyMedium.copy(
            fontStyle = FontStyle.Italic,
            color = packColor(LocalUiPack.current.layout.markdown.quoteTextColor),
        ),
    )
    val md = LocalUiPack.current.layout.markdown
    val pageBackground = MaterialTheme.colorScheme.background
    val inlineCode = readableInlineCode(packColor(md.inlineCodeBackground), pageBackground)
    val colors = markdownColor(
        codeText = packColor(md.inlineCodeColor),
        inlineCodeText = packColor(md.inlineCodeColor),
        linkText = packColor(md.linkColor),
        codeBackground = packColor(md.codeBlockBackground).copy(alpha = md.codeBlockAlpha),
        inlineCodeBackground = if (selectionMode) {
            // Keep a hint of the code background so the code span is still
            // recognisable, but let the selection colour show through.
            inlineCode.copy(alpha = md.inlineCodeSelectionAlpha)
        } else {
            inlineCode
        },
        dividerColor = packColor(md.hrColor),
    )
    val markdownHighlight = SearchMark
    val markdownHighlightInk = SearchInk
    // The library calls this for every node before its own rendering: taking
    // over the leaf text nodes is the only hook that keeps the Markdown layout
    // while still marking the search term.
    val annotator = remember(highlightQuery, markdownHighlight, markdownHighlightInk) {
        val mark: (AnnotatedString.Builder, String, ASTNode) -> Boolean =
            if (highlightQuery.isBlank()) {
                { _, _, _ -> false }
            } else {
                { builder, content, node ->
                    if (node.type == MarkdownTokenTypes.TEXT) {
                        // TEMP experiment: every leaf red, to tell "annotator
                        // output unused" from "mark misplaced".
                        val start = builder.length
                        builder.appendHighlighted(
                            node.getTextInNode(content).toString(),
                            highlightQuery,
                            markdownHighlight,
                            markdownHighlightInk,
                        )
                        builder.addStyle(SpanStyle(background = Color.Red), start, builder.length)
                        true
                    } else {
                        false
                    }
                }
            }
        DefaultMarkdownAnnotator(mark)
    }
    Markdown(
        content = text,
        modifier = modifier,
        typography = typography,
        colors = colors,
        imageTransformer = imageTransformer,
        components = components,
        annotator = annotator,
    )
}

/** One top-level block of a text segment, in rendering order. */
internal sealed interface MarkedBlock {
    /** Blocks without the term, rendered by the library as Markdown. */
    data class Plain(val text: String) : MarkedBlock

    /** A block holding the term, rendered as marked plain text. */
    data class Marked(val text: String, val node: ASTNode) : MarkedBlock
}

/**
 * Split a Markdown segment at its top-level blocks so that only the blocks
 * containing [query] are rendered as marked plain text; the rest go back to
 * the library as Markdown. Consecutive plain blocks are kept together so the
 * library still sees the paragraph spacing between them. Without a query the
 * segment is one plain block.
 */
internal fun splitMarkedBlocks(text: String, query: String): List<MarkedBlock> {
    val needle = query.trim()
    if (needle.isEmpty() || !text.contains(needle)) return listOf(MarkedBlock.Plain(text))
    val tree = MarkdownParser(GFMFlavourDescriptor()).buildMarkdownTreeFromString(text)
    val out = ArrayList<MarkedBlock>()
    val plain = StringBuilder()
    tree.children.forEach { node ->
        val source = node.getTextInNode(text).toString()
        if (source.contains(needle)) {
            if (plain.isNotBlank()) out += MarkedBlock.Plain(plain.toString())
            plain.setLength(0)
            out += MarkedBlock.Marked(source, node)
        } else {
            plain.append(source)
        }
    }
    if (plain.isNotBlank()) out += MarkedBlock.Plain(plain.toString())
    return out
}

/**
 * Append a Markdown node's text with its inline styling, marking every
 * occurrence of [query]. Text leaves are marked wherever they sit; bold,
 * italic and inline code keep their look because their own node types are
 * handled here rather than by the library's annotator.
 */
internal fun AnnotatedString.Builder.appendMarked(
    content: String,
    node: ASTNode,
    query: String,
    mark: Color,
    ink: Color,
) {
    when (node.type) {
        MarkdownTokenTypes.TEXT -> appendHighlighted(node.getTextInNode(content).toString(), query, mark, ink)
        MarkdownElementTypes.STRONG, MarkdownElementTypes.EMPH -> {
            val style = if (node.type == MarkdownElementTypes.STRONG) {
                SpanStyle(fontWeight = FontWeight.Bold)
            } else {
                SpanStyle(fontStyle = FontStyle.Italic)
            }
            pushStyle(style)
            node.children.forEach { appendMarked(content, it, query, mark, ink) }
            pop()
        }
        MarkdownElementTypes.CODE_SPAN -> {
            val start = length
            node.children.filter { it.type == MarkdownTokenTypes.TEXT }
                .forEach { appendHighlighted(it.getTextInNode(content).toString(), query, mark, ink) }
            addStyle(SpanStyle(fontFamily = FontFamily.Monospace), start, length)
        }
        else -> node.children.forEach { appendMarked(content, it, query, mark, ink) }
    }
}

/** Append [text], marking every occurrence of [query] with [mark] and [ink]. */
internal fun AnnotatedString.Builder.appendHighlighted(
    text: String,
    query: String,
    mark: Color,
    ink: Color,
) {
    val start = length
    append(text)
    val needle = query.trim()
    if (needle.isEmpty()) return
    var at = text.indexOf(needle, 0, ignoreCase = true)
    while (at >= 0) {
        addStyle(
            SpanStyle(
                color = ink,
                background = mark,
                fontWeight = FontWeight.Bold,
            ),
            start + at,
            start + at + needle.length,
        )
        at = text.indexOf(needle, at + needle.length, ignoreCase = true)
    }
}

@Composable
private fun MarkdownTable(model: MarkdownComponentModel, cornerRadius: Int) {
    val md = LocalUiPack.current.layout.markdown
    val components = LocalUiPack.current.components
    val headerBackground = packColor(md.tableHeaderBackground)
    val borderColor = packColor(md.tableBorderColor).copy(alpha = md.tableBorderAlpha)
    val zebraBase = if (md.tableZebraColor.isBlank()) {
        headerBackground
    } else {
        packColor(md.tableZebraColor)
    }
    val zebraColor = zebraBase.copy(alpha = md.tableZebraAlpha)
    val textColor = if (md.tableTextColor.isBlank()) Color.Unspecified else packColor(md.tableTextColor)
    val headerTextColor = if (md.tableHeaderTextColor.isBlank()) {
        Color.Unspecified
    } else {
        packColor(md.tableHeaderTextColor)
    }
    val borderWidth = md.tableBorderWidth.coerceIn(0, 4)
    val radius = if (md.tableCornerRadius >= 0) {
        md.tableCornerRadius
    } else {
        (cornerRadius / 2).coerceAtLeast(4)
    }
    val shape = RoundedCornerShape(radius.dp)
    val headerStyle = MaterialTheme.typography.labelSmall.let {
        if (md.tableHeaderTextSize > 0) it.copy(fontSize = md.tableHeaderTextSize.sp) else it
    }
    val bodyStyle = MaterialTheme.typography.bodyMedium.let {
        if (md.tableTextSize > 0) it.copy(fontSize = md.tableTextSize.sp) else it
    }
    val content = model.content
    val headerNode = model.node.findChildOfType(GFMElementTypes.HEADER)
    val separator = model.node.findChildOfType(GFMTokenTypes.TABLE_SEPARATOR)

    // Walking the AST and parsing the separator used to happen on every
    // recomposition (a streaming answer recomposes ~20 times a second).
    val table = remember(model.node, content) {
        val cells = headerNode?.children.orEmpty()
            .filter { it.type == GFMTokenTypes.CELL }
        val body = model.node.children
            .filter { it.type == GFMElementTypes.ROW }
            .map { row -> row.children.filter { it.type == GFMTokenTypes.CELL } }
        val count = maxOf(cells.size, body.maxOfOrNull { it.size } ?: 0)
        TableShape(
            headerCells = cells,
            rows = body,
            columns = count,
            alignments = if (count == 0) {
                emptyList()
            } else {
                parseAlignments(separator?.getTextInNode(content)?.toString(), count)
            },
        )
    }
    val headerCells = table.headerCells
    val rows = table.rows
    val columns = table.columns
    if (columns == 0) return
    val alignments = table.alignments

    Column(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .clip(shape)
            .then(
                if (md.tableOuterBorder && borderWidth > 0) {
                    Modifier.border(borderWidth.dp, borderColor, shape)
                } else {
                    Modifier
                },
            ),
    ) {
        if (headerCells.isNotEmpty()) {
            TableRow(
                colors = headerBackground,
                columns = columns,
                borderColor = borderColor,
                borderWidth = borderWidth,
                columnLines = md.tableColumnLines,
                paddingH = md.tableCellPaddingH,
                paddingV = md.tableCellPaddingV,
            ) { index ->
                TableCell(
                    content = content,
                    node = headerCells.getOrNull(index),
                    modifier = Modifier.fillMaxWidth(),
                    style = headerStyle,
                    textAlign = alignments[index],
                    bold = md.tableHeaderBold,
                    color = headerTextColor,
                    maxLines = components.tableMaxLines,
                )
            }
        }
        rows.forEachIndexed { rowIndex, row ->
            if (borderWidth > 0) {
                HorizontalDivider(thickness = borderWidth.dp, color = borderColor)
            }
            TableRow(
                colors = if (rowIndex % 2 == 1 && md.tableZebraAlpha > 0f) zebraColor else null,
                columns = columns,
                borderColor = borderColor,
                borderWidth = borderWidth,
                columnLines = md.tableColumnLines,
                paddingH = md.tableCellPaddingH,
                paddingV = md.tableCellPaddingV,
            ) { index ->
                TableCell(
                    content = content,
                    node = row.getOrNull(index),
                    modifier = Modifier.fillMaxWidth(),
                    style = bodyStyle,
                    textAlign = alignments[index],
                    color = textColor,
                    maxLines = components.tableMaxLines,
                )
            }
        }
    }
}

/**
 * One table row: equal-height cells with an optional vertical rule between
 * every pair. `IntrinsicSize.Min` lets the rules span wrapped multi-line cells.
 */
@Composable
private fun TableRow(
    colors: Color?,
    columns: Int,
    borderColor: Color,
    borderWidth: Int,
    columnLines: Boolean,
    paddingH: Int,
    paddingV: Int,
    cell: @Composable (Int) -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (colors != null) Modifier.background(colors) else Modifier)
            .height(IntrinsicSize.Min),
    ) {
        for (index in 0 until columns) {
            if (index > 0 && columnLines && borderWidth > 0) {
                Box(
                    Modifier
                        .width(borderWidth.dp)
                        .fillMaxHeight()
                        .background(borderColor),
                )
            }
            Box(Modifier.weight(1f).padding(horizontal = paddingH.dp, vertical = paddingV.dp)) {
                cell(index)
            }
        }
    }
}

private data class TableShape(
    val headerCells: List<ASTNode>,
    val rows: List<List<ASTNode>>,
    val columns: Int,
    val alignments: List<TextAlign>,
)

@Composable
private fun TableCell(
    content: String,
    node: ASTNode?,
    modifier: Modifier,
    style: TextStyle,
    textAlign: TextAlign,
    bold: Boolean = false,
    color: Color = Color.Unspecified,
    maxLines: Int = 6,
) {
    // buildMarkdownAnnotatedString is @Composable, so this cannot be remembered;
    // the AST walk in MarkdownTable (the expensive part) is.
    val text = buildAnnotatedString {
        if (bold) pushStyle(SpanStyle(fontWeight = FontWeight.SemiBold))
        if (node != null) buildMarkdownAnnotatedString(content, node)
        if (bold) pop()
    }
    Text(
        text,
        modifier = modifier,
        style = style,
        textAlign = textAlign,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
        color = color,
    )
}

private fun parseAlignments(separator: String?, columns: Int): List<TextAlign> {
    val cells = separator
        ?.trim()
        ?.trim('|')
        ?.split('|')
        ?: emptyList()
    return (0 until columns).map { index ->
        val cell = cells.getOrNull(index)?.trim() ?: ""
        when {
            cell.startsWith(":") && cell.endsWith(":") -> TextAlign.Center
            cell.endsWith(":") -> TextAlign.End
            else -> TextAlign.Start
        }
    }
}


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

/** Markdown with fenced code blocks rendered as collapsed cards. */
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
    /** Search term to highlight; only plain-text segments switch renderer, so
     *  formatted Markdown keeps its layout. */
    highlightQuery: String = "",
) {
    val localToggles = remember { mutableStateMapOf<Int, Boolean>() }
    val toggles = codeToggleState ?: localToggles
    val segments = remember(text) { splitCodeFences(text) }
    Column(modifier) {
        segments.forEachIndexed { index, segment ->
            if (index > 0) Spacer(Modifier.height(6.dp))
            when (segment) {
                is MarkdownSegment.Text -> {
                    // The library's component dispatch does not reach the
                    // slots for body text (only headings consult the
                    // annotator), so a block that contains the term is
                    // rendered here from the parsed tree directly, with every
                    // text leaf marked. The other blocks of the segment keep
                    // the library's Markdown layout: only the block with the
                    // hit loses its formatting, not the whole message.
                    val blocks = remember(segment.text, highlightQuery) {
                        splitMarkedBlocks(segment.text, highlightQuery)
                    }
                    blocks.forEachIndexed { blockIndex, block ->
                        if (blockIndex > 0) Spacer(Modifier.height(6.dp))
                        when (block) {
                            is MarkedBlock.Plain -> PigMarkdown(
                                text = block.text,
                                modifier = Modifier.fillMaxWidth(),
                                types = types,
                                cornerRadius = cornerRadius,
                                selectionMode = selectionMode,
                                highlightQuery = "",
                            )
                            is MarkedBlock.Marked -> {
                                val annotated = remember(block, highlightQuery) {
                                    buildAnnotatedString {
                                        appendMarked(block.text, block.node, highlightQuery, SearchMark, SearchInk)
                                    }
                                }
                                Text(annotated, modifier = Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodyLarge)
                            }
                        }
                    }
                }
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
                val codeHighlight = MaterialTheme.colorScheme.primary
                val codeHighlightInk = MaterialTheme.colorScheme.onPrimary
                Text(
                    remember(shown, highlightQuery, codeHighlight, codeHighlightInk) {
                        buildAnnotatedString {
                            appendHighlighted(shown, highlightQuery, codeHighlight, codeHighlightInk)
                        }
                    },
                    fontFamily = packCodeFont(),
                    fontSize = 11.sp,
                    softWrap = false,
                )
            }
        }
    }
}
