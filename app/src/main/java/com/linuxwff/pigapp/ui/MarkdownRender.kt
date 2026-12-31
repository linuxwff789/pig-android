package com.linuxwff.pigapp.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.linuxwff.pigapp.TypeScale
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.MarkdownTokenTypes
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.ast.findChildOfType
import org.intellij.markdown.ast.getTextInNode
import org.intellij.markdown.flavours.gfm.GFMElementTypes
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.flavours.gfm.GFMTokenTypes
import org.intellij.markdown.parser.MarkdownParser

/**
 * Parsed trees, split segments and built spans, kept for the whole process.
 *
 * `remember` inside a LazyColumn item is destroyed when the row scrolls out of
 * composition. A 4.5k-character message costs ~1.4ms to parse and ~0.8ms to
 * build, so two rows returning in one frame eat a third of the budget; these
 * maps turn that into a hash lookup. Bounded by entry count, not bytes: a
 * 4k-character tree is ~50KB and a built span ~20KB, so the defaults hold a
 * few megabytes at most.
 */
internal object MarkdownCache {
    private const val TREE_ENTRIES = 16
    private const val SPAN_ENTRIES = 64
    private const val SEGMENT_ENTRIES = 16

    /** Constructing a flavour descriptor is over a fifth of a parse. */
    private val descriptor = GFMFlavourDescriptor()

    private val trees = lru<String, ASTNode>(TREE_ENTRIES)
    private val segments = lru<String, List<MarkdownSegment>>(SEGMENT_ENTRIES)
    private val spans = lru<String, AnnotatedString>(SPAN_ENTRIES)

    fun tree(text: String): ASTNode = synchronized(trees) {
        trees[text] ?: MarkdownParser(descriptor).buildMarkdownTreeFromString(text).also {
            trees[text] = it
        }
    }

    fun segments(text: String): List<MarkdownSegment> = synchronized(segments) {
        segments[text] ?: splitCodeFences(text).also { segments[text] = it }
    }

    /**
     * [key] must describe the inline structure, not just the visible text: the
     * same words can arrive plain in one message and bold in another.
     */
    fun span(key: String, build: () -> AnnotatedString): AnnotatedString =
        synchronized(spans) { spans[key] ?: build().also { spans[key] = it } }

    private fun <K, V> lru(max: Int) = object : LinkedHashMap<K, V>(max, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>?) = size > max
    }
}

/**
 * Everything a render pass needs, resolved once per document.
 *
 * The palette comes from the active UI pack, so this is built inside a
 * composition rather than stored in a plain data class at call sites.
 */
@Immutable
private data class MarkdownStyle(
    val body: TextStyle,
    /** h1..h6 in order. */
    val headings: List<TextStyle>,
    val code: TextStyle,
    val quote: TextStyle,
    override val link: Color,
    override val inlineCodeBackground: Color,
    override val inlineCodeInk: Color,
    val quoteRule: Color,
    val hr: Color,
    val codeBlockBackground: Color,
    val codeBlockBorder: Color,
    val cornerRadius: Int,
    override val query: String,
) : MarkdownStyleLike

/**
 * Markdown rendered straight into Compose.
 *
 * The document is parsed once with the GFM parser and walked as a tree: block
 * nodes become Compose layout, inline nodes are appended into a single
 * [AnnotatedString] per text block. Nothing is delegated to a third-party
 * renderer, so every leaf goes through [appendInline] — which is what makes
 * [highlightQuery] mark a term wherever it sits, in a heading, a list item or
 * a table cell alike.
 */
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
    val md = LocalUiPack.current.layout.markdown
    val typography = MaterialTheme.typography
    val scheme = MaterialTheme.colorScheme
    val page = scheme.background
    val inlineCode = readableInlineCode(packColor(md.inlineCodeBackground), page)
    val codeFont = packCodeFont()
    val linkColor = packColor(md.linkColor)
    val inlineInk = packColor(md.inlineCodeColor)
    val quoteInk = packColor(md.quoteTextColor)
    val hrColor = packColor(md.hrColor)
    val blockBackground = packColor(md.codeBlockBackground).copy(alpha = md.codeBlockAlpha)
    val blockBorder = packColor(md.codeBlockBorderColor)
    // Rebuilt only when a pack token or the theme actually changes: this used
    // to run on every recomposition, stat()ing the code font each time.
    val style = remember(
        types, cornerRadius, selectionMode, highlightQuery, md, typography, scheme, codeFont,
    ) {
        MarkdownStyle(
        body = typography.bodyLarge,
        headings = listOf(
            typography.headlineLarge,
            typography.headlineMedium,
            typography.headlineSmall,
            typography.titleLarge,
            typography.titleMedium,
            typography.titleSmall,
        ),
        code = typography.bodyMedium.copy(
            fontFamily = codeFont,
            fontSize = types.code.sp,
        ),
        quote = typography.bodyMedium.copy(
            fontStyle = FontStyle.Italic,
            color = quoteInk,
        ),
        link = linkColor,
        inlineCodeBackground = if (selectionMode) {
            // Keep a hint of the code background so the code span is still
            // recognisable, but let the selection colour show through.
            inlineCode.copy(alpha = md.inlineCodeSelectionAlpha)
        } else {
            inlineCode
        },
        inlineCodeInk = inlineInk,
        quoteRule = quoteInk,
        hr = hrColor,
        codeBlockBackground = blockBackground,
        codeBlockBorder = blockBorder,
        cornerRadius = cornerRadius,
        query = highlightQuery.trim(),
    )
    }
    val tree = MarkdownCache.tree(text)
    Column(modifier) {
        MarkdownBlocks(text, tree.children, style, style.body)
    }
}

/** Render a list of block nodes in order. */
@Composable
private fun MarkdownBlocks(
    content: String,
    nodes: List<ASTNode>,
    style: MarkdownStyle,
    textStyle: TextStyle,
) {
    nodes.forEach { node ->
        when (node.type) {
            MarkdownElementTypes.ATX_1, MarkdownElementTypes.SETEXT_1 ->
                HeadingBlock(content, node, style.headings[0], style)
            MarkdownElementTypes.ATX_2, MarkdownElementTypes.SETEXT_2 ->
                HeadingBlock(content, node, style.headings[1], style)
            MarkdownElementTypes.ATX_3 -> HeadingBlock(content, node, style.headings[2], style)
            MarkdownElementTypes.ATX_4 -> HeadingBlock(content, node, style.headings[3], style)
            MarkdownElementTypes.ATX_5 -> HeadingBlock(content, node, style.headings[4], style)
            MarkdownElementTypes.ATX_6 -> HeadingBlock(content, node, style.headings[5], style)

            MarkdownElementTypes.PARAGRAPH ->
                ParagraphBlock(content, node, style, textStyle)

            MarkdownElementTypes.UNORDERED_LIST, MarkdownElementTypes.ORDERED_LIST ->
                ListBlock(content, node, style, textStyle)

            MarkdownElementTypes.BLOCK_QUOTE -> QuoteBlock(content, node, style)

            MarkdownElementTypes.CODE_FENCE, MarkdownElementTypes.CODE_BLOCK ->
                FencedCodeBlock(content, node, style)

            GFMElementTypes.TABLE -> MarkdownTable(content, node, style)

            MarkdownTokenTypes.HORIZONTAL_RULE ->
                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 6.dp),
                    color = style.hr,
                )

            MarkdownElementTypes.HTML_BLOCK -> RawBlock(content, node, style)

            // Structural tokens carry no visible text.
            MarkdownTokenTypes.EOL,
            MarkdownElementTypes.LINK_DEFINITION,
            MarkdownTokenTypes.WHITE_SPACE,
            -> Unit

            else -> if (node.children.isNotEmpty()) {
                // A block type this renderer does not know: keep its text
                // instead of dropping the paragraph.
                MarkdownBlocks(content, node.children, style, textStyle)
            }
        }
    }
}

@Composable
private fun HeadingBlock(
    content: String,
    node: ASTNode,
    style: TextStyle,
    s: MarkdownStyle,
) {
    val children = headingNodes(node)
    if (children.isEmpty()) return
    val annotated = remember(content, children, s) {
        buildAnnotatedString { children.forEach { appendInline(content, it, s) } }
    }
    Text(
        annotated,
        style = style,
        modifier = Modifier.padding(top = 8.dp, bottom = 3.dp),
    )
}

/** The inline nodes of a heading, without the `###` marker or its trailing space. */
internal fun headingNodes(node: ASTNode): List<ASTNode> {
    val inner = headingContent(node) ?: return emptyList()
    return inner.children.dropWhile { it.type == MarkdownTokenTypes.WHITE_SPACE }
}

private fun headingContent(node: ASTNode): ASTNode? = when (node.type) {
    MarkdownElementTypes.ATX_1, MarkdownElementTypes.ATX_2, MarkdownElementTypes.ATX_3,
    MarkdownElementTypes.ATX_4, MarkdownElementTypes.ATX_5, MarkdownElementTypes.ATX_6,
    -> node.findChildOfType(MarkdownTokenTypes.ATX_CONTENT)
    MarkdownElementTypes.SETEXT_1, MarkdownElementTypes.SETEXT_2,
    -> node.findChildOfType(MarkdownTokenTypes.SETEXT_CONTENT)
    else -> null
}

@Composable
private fun ParagraphBlock(
    content: String,
    node: ASTNode,
    s: MarkdownStyle,
    textStyle: TextStyle,
) {
    val parts = remember(content, node) { splitAtImages(content, node) }
    val source = content.substring(node.startOffset, node.endOffset)
    if (parts.size == 1 && parts[0] is ParagraphPart.Inline) {
        MarkdownText(content, source, (parts[0] as ParagraphPart.Inline).nodes, s, textStyle)
        return
    }
    Column(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        parts.forEach { part ->
            when (part) {
                is ParagraphPart.Inline ->
                    MarkdownText(content, source + "#" + part.nodes.firstOrNull()?.startOffset, part.nodes, s, textStyle)
                is ParagraphPart.Image ->
                    MarkdownImage(part.url, part.alt, s.cornerRadius)
            }
        }
    }
}

@Composable
private fun MarkdownText(
    content: String,
    sourceKey: String,
    nodes: List<ASTNode>,
    s: MarkdownStyle,
    textStyle: TextStyle,
) {
    val inline = remember(nodes) { stripQuoteMarkers(nodes) }
    // Keyed on the source slice, not the rendered text: the same words can be
    // plain in one message and bold in another, and reusing the wrong span
    // would silently change the formatting.
    val key = remember(sourceKey, s.query, s) { "$sourceKey\u0000${s.query}\u0000${s.hashCode()}" }
    val annotated = MarkdownCache.span(key) {
        buildAnnotatedString { inline.forEach { appendInline(content, it, s) } }
    }
    Text(
        annotated,
        style = textStyle,
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
    )
}

internal sealed interface ParagraphPart {
    data class Inline(val nodes: List<ASTNode>) : ParagraphPart
    data class Image(val url: String, val alt: String) : ParagraphPart
}

/**
 * A paragraph that holds an image is split there: the image gets its own row
 * (Compose cannot flow a bitmap inside an AnnotatedString) and the text on
 * either side keeps its inline styling.
 */
internal fun splitAtImages(content: String, node: ASTNode): List<ParagraphPart> {
    val out = ArrayList<ParagraphPart>()
    var run = ArrayList<ASTNode>()
    fun flush() {
        if (run.isNotEmpty()) {
            out += ParagraphPart.Inline(run)
            run = ArrayList()
        }
    }
    node.children.forEach { child ->
        if (child.type == MarkdownElementTypes.IMAGE) {
            flush()
            out += ParagraphPart.Image(
                url = imageUrl(content, child),
                alt = imageAlt(content, child),
            )
        } else {
            run += child
        }
    }
    flush()
    return out.ifEmpty { listOf(ParagraphPart.Inline(emptyList())) }
}

internal fun imageUrl(content: String, image: ASTNode): String =
    image.findChildOfType(MarkdownElementTypes.INLINE_LINK)
        ?.findChildOfType(MarkdownElementTypes.LINK_DESTINATION)
        ?.getTextInNode(content)
        ?.toString()
        .orEmpty()

internal fun imageAlt(content: String, image: ASTNode): String =
    image.findChildOfType(MarkdownElementTypes.INLINE_LINK)
        ?.findChildOfType(MarkdownElementTypes.LINK_TEXT)
        ?.getTextInNode(content)
        ?.toString()
        ?.trim('[', ']')
        .orEmpty()

/**
 * Markdown images (`![alt](url)`): the bytes come from [RemoteImages]; nothing
 * is drawn until the fetch finishes, then the snapshot map flips and this
 * recomposes.
 */
@Composable
private fun MarkdownImage(url: String, alt: String, cornerRadius: Int) {
    if (url.isBlank()) return
    LaunchedEffect(url) { RemoteImages.request(url) }
    val image = RemoteImages.get(url) ?: return
    Image(
        painter = BitmapPainter(image.bitmap),
        contentDescription = alt.ifBlank { url },
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .clip(RoundedCornerShape(cornerRadius.dp))
            .clickable { ImageViewer.show(image.bitmap, image.mimeType) },
    )
}

@Composable
private fun ListBlock(
    content: String,
    node: ASTNode,
    s: MarkdownStyle,
    textStyle: TextStyle,
) {
    val ordered = node.type == MarkdownElementTypes.ORDERED_LIST
    Column(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        node.children
            .filter { it.type == MarkdownElementTypes.LIST_ITEM }
            .forEach { item ->
                Row(Modifier.fillMaxWidth().padding(vertical = 1.dp)) {
                    val marker = item.children.firstOrNull {
                        it.type == MarkdownTokenTypes.LIST_BULLET ||
                            it.type == MarkdownTokenTypes.LIST_NUMBER
                    }
                    Text(
                        text = marker?.getTextInNode(content)?.toString()?.trim()
                            ?: if (ordered) "1." else "•",
                        style = textStyle,
                        modifier = Modifier.width(if (ordered) 22.dp else 14.dp),
                    )
                    Column(Modifier.weight(1f)) {
                        MarkdownBlocks(
                            content,
                            item.children.filter {
                                it.type != MarkdownTokenTypes.LIST_BULLET &&
                                    it.type != MarkdownTokenTypes.LIST_NUMBER &&
                                    it.type != MarkdownTokenTypes.WHITE_SPACE &&
                                    it.type != MarkdownTokenTypes.EOL
                            },
                            s,
                            textStyle,
                        )
                    }
                }
            }
    }
}

@Composable
private fun QuoteBlock(content: String, node: ASTNode, s: MarkdownStyle) {
    Row(
        Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .padding(vertical = 4.dp),
    ) {
        Box(
            Modifier
                .width(3.dp)
                .fillMaxHeight()
                .background(s.quoteRule),
        )
        Column(Modifier.padding(start = 9.dp)) {
            MarkdownBlocks(
                content,
                node.inlineChildren().filter {
                    it.type != MarkdownTokenTypes.WHITE_SPACE &&
                        it.type != MarkdownTokenTypes.EOL
                },
                s,
                s.quote,
            )
        }
    }
}

@Composable
private fun FencedCodeBlock(content: String, node: ASTNode, s: MarkdownStyle) {
    val code = remember(content, node) {
        node.children
            .filter { it.type == MarkdownTokenTypes.CODE_FENCE_CONTENT }
            .joinToString("\n") { it.getTextInNode(content).toString() }
    }
    val shape = RoundedCornerShape((s.cornerRadius / 2).coerceAtLeast(6).dp)
    Box(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .clip(shape)
            .background(s.codeBlockBackground)
            .border(1.dp, s.codeBlockBorder.copy(alpha = 0.35f), shape)
            .horizontalScroll(rememberScrollState())
            .padding(10.dp),
    ) {
        Text(code.ifEmpty { " " }, fontFamily = s.code.fontFamily, fontSize = 11.sp)
    }
}

@Composable
private fun RawBlock(content: String, node: ASTNode, s: MarkdownStyle) {
    Text(
        node.getTextInNode(content).toString(),
        style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier.padding(vertical = 2.dp),
    )
}

/**
 * Append a node's visible text, keeping its inline styling and marking every
 * occurrence of [MarkdownStyle.query].
 *
 * Leaves that are not recognised are dropped: in this AST the delimiters of
 * emphasis, code spans, links and block quotes are leaf tokens (`*`, `` ` ``,
 * `[`, `(`, `>`, …) while real content sits in named child nodes, so dropping
 * an unknown leaf is exactly "drop the punctuation that only exists to mark
 * up the source".
 */
/** The URL behind a markdown link node (`[label](url)`). */
internal fun linkDestination(content: String, node: ASTNode): String? {
    val dest = node.findChildOfType(MarkdownElementTypes.LINK_DESTINATION)
        ?: node.findChildOfType(MarkdownTokenTypes.AUTOLINK)
        ?: return null
    return dest.getTextInNode(content).toString()
        .trim()
        .removeSurrounding("<", ">")
        .removeSurrounding("(", ")")
        .trim()
        .takeIf { it.isNotEmpty() }
}

/**
 * Links open in the system browser or the app registered for their scheme.
 * Local file/content/intent schemes are never handed to the system from a
 * model-written message.
 */
internal fun isTappableLink(url: String): Boolean {
    val scheme = url.substringBefore(':', "").lowercase()
    if (scheme.isEmpty()) return false
    return scheme !in setOf("file", "content", "intent", "javascript", "data")
}

internal fun AnnotatedString.Builder.appendInline(
    content: String,
    node: ASTNode,
    s: MarkdownStyleLike,
) {
    when (node.type) {
        MarkdownTokenTypes.TEXT ->
            appendHighlighted(node.getTextInNode(content).toString(), s.query)

        MarkdownTokenTypes.WHITE_SPACE -> append(' ')

        MarkdownTokenTypes.EOL, MarkdownTokenTypes.HARD_LINE_BREAK -> append('\n')

        MarkdownElementTypes.STRONG -> {
            pushStyle(SpanStyle(fontWeight = FontWeight.Bold))
            node.inlineChildren().forEach { appendInline(content, it, s) }
            pop()
        }

        MarkdownElementTypes.EMPH -> {
            pushStyle(SpanStyle(fontStyle = FontStyle.Italic))
            node.inlineChildren().forEach { appendInline(content, it, s) }
            pop()
        }

        GFMElementTypes.STRIKETHROUGH -> {
            pushStyle(SpanStyle(textDecoration = TextDecoration.LineThrough))
            node.inlineChildren().forEach { appendInline(content, it, s) }
            pop()
        }

        MarkdownElementTypes.CODE_SPAN -> {
            val start = length
            node.children
                .filter { it.type == MarkdownTokenTypes.TEXT }
                .forEach { appendHighlighted(it.getTextInNode(content).toString(), s.query) }
            addStyle(
                SpanStyle(
                    fontFamily = FontFamily.Monospace,
                    background = s.inlineCodeBackground,
                    color = s.inlineCodeInk,
                ),
                start,
                length,
            )
        }

        MarkdownElementTypes.INLINE_LINK -> {
            val label = node.findChildOfType(MarkdownElementTypes.LINK_TEXT)
            val start = length
            pushStyle(SpanStyle(color = s.link, textDecoration = TextDecoration.Underline))
            label?.inlineChildren()?.forEach { appendInline(content, it, s) }
            pop()
            val url = linkDestination(content, node)
            if (url != null && length > start && isTappableLink(url)) {
                addLink(
                    LinkAnnotation.Url(
                        url,
                        TextLinkStyles(
                            style = SpanStyle(color = s.link, textDecoration = TextDecoration.Underline),
                        ),
                    ),
                    start,
                    length,
                )
            }
        }

        MarkdownElementTypes.AUTOLINK -> {
            val url = node.findChildOfType(MarkdownTokenTypes.AUTOLINK)
                ?.getTextInNode(content)?.toString()
            if (url != null) {
                val start = length
                pushStyle(SpanStyle(color = s.link, textDecoration = TextDecoration.Underline))
                appendHighlighted(url, s.query)
                pop()
                if (isTappableLink(url)) {
                    addLink(
                        LinkAnnotation.Url(
                            url,
                            TextLinkStyles(
                                style = SpanStyle(color = s.link, textDecoration = TextDecoration.Underline),
                            ),
                        ),
                        start,
                        length,
                    )
                }
            }
        }

        GFMTokenTypes.GFM_AUTOLINK -> {
            val raw = node.getTextInNode(content).toString()
            val start = length
            if (isTappableLink(raw)) {
                pushStyle(SpanStyle(color = s.link, textDecoration = TextDecoration.Underline))
                appendHighlighted(raw, s.query)
                pop()
                addLink(
                    LinkAnnotation.Url(
                        raw,
                        TextLinkStyles(
                            style = SpanStyle(color = s.link, textDecoration = TextDecoration.Underline),
                        ),
                    ),
                    start,
                    length,
                )
            } else {
                appendHighlighted(raw, s.query)
            }
        }

        MarkdownElementTypes.IMAGE -> {
            // Only reached when an image shares a paragraph with other inline
            // nodes; the standalone case is split out before this runs.
            val alt = imageAlt(content, node)
            appendHighlighted(alt, s.query)
        }

        else -> if (node.children.isNotEmpty()) {
            node.inlineChildren().forEach { appendInline(content, it, s) }
        }
    }
}

/**
 * Children of [this] with block-quote markers removed.
 *
 * Inside a quote every line is prefixed with a `>` token followed by one
 * space; both are markup, not content, and the space would otherwise show up
 * in the middle of a sentence once the `>` is dropped.
 */
internal fun ASTNode.inlineChildren(): List<ASTNode> = stripQuoteMarkers(children)

/** [inlineChildren] over a plain list, for callers that already hold the nodes. */
internal fun stripQuoteMarkers(nodes: List<ASTNode>): List<ASTNode> {
    val out = ArrayList<ASTNode>(nodes.size)
    var afterMarker = false
    nodes.forEach { child ->
        if (child.type == MarkdownTokenTypes.BLOCK_QUOTE) {
            afterMarker = true
            return@forEach
        }
        if (afterMarker && child.type == MarkdownTokenTypes.WHITE_SPACE) {
            afterMarker = false
            return@forEach
        }
        afterMarker = false
        out += child
    }
    return out
}

/**
 * Append [text], marking every occurrence of the style's query with
 * [SearchMark] / [SearchInk].
 */
internal fun AnnotatedString.Builder.appendHighlighted(text: String, query: String) {
    val start = length
    append(text)
    val needle = query.trim()
    if (needle.isEmpty()) return
    var at = text.indexOf(needle, 0, ignoreCase = true)
    while (at >= 0) {
        addStyle(
            SpanStyle(
                color = SearchInk,
                background = SearchMark,
                fontWeight = FontWeight.Bold,
            ),
            start + at,
            start + at + needle.length,
        )
        at = text.indexOf(needle, at + needle.length, ignoreCase = true)
    }
}

/**
 * The slice of [MarkdownStyle] the inline builder needs. Keeping it separate
 * lets the builder be a plain function (testable without a composition) while
 * the full style stays private to the renderer.
 */
internal interface MarkdownStyleLike {
    val query: String
    val link: Color
    val inlineCodeBackground: Color
    val inlineCodeInk: Color
}

/**
 * A pack can pick a code background that is almost identical to the page
 * (light themes often set `surfaceVariant` a shade off white). When the
 * contrast ratio falls below 1.25, nudge it toward the body text colour so
 * inline code stays visible instead of looking like plain text.
 */
internal fun readableInlineCode(configured: Color, page: Color): Color {
    val base = configured.compositeOver(page)
    val a = base.luminance()
    val b = page.luminance()
    val ratio = (maxOf(a, b) + 0.05f) / (minOf(a, b) + 0.05f)
    if (ratio >= 1.25f) return base
    val ink = if (b > 0.5f) Color(0xFF1A1C22) else Color(0xFFECEEF5)
    return lerp(base, ink, 0.16f)
}

@Composable
private fun MarkdownTable(content: String, node: ASTNode, s: MarkdownStyle) {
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
        (s.cornerRadius / 2).coerceAtLeast(4)
    }
    val shape = RoundedCornerShape(radius.dp)
    val headerStyle = MaterialTheme.typography.labelSmall.let {
        if (md.tableHeaderTextSize > 0) it.copy(fontSize = md.tableHeaderTextSize.sp) else it
    }
    val bodyStyle = MaterialTheme.typography.bodyMedium.let {
        if (md.tableTextSize > 0) it.copy(fontSize = md.tableTextSize.sp) else it
    }
    val headerNode = node.findChildOfType(GFMElementTypes.HEADER)
    val separator = node.findChildOfType(GFMTokenTypes.TABLE_SEPARATOR)

    // Walking the AST and parsing the separator used to happen on every
    // recomposition (a streaming answer recomposes ~20 times a second).
    val table = remember(node, content) {
        val cells = headerNode?.children.orEmpty()
            .filter { it.type == GFMTokenTypes.CELL }
        val body = node.children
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
                    s = s,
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
                    s = s,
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
    s: MarkdownStyle,
) {
    val source = node?.let { content.substring(it.startOffset, it.endOffset) } ?: ""
    val key = remember(source, s.query, s, bold) {
        "cell\u0000$bold\u0000$source\u0000${s.query}\u0000${s.hashCode()}"
    }
    val text = MarkdownCache.span(key) {
        buildAnnotatedString {
            if (bold) pushStyle(SpanStyle(fontWeight = FontWeight.SemiBold))
            // A cell's own leading/trailing spaces are padding, not content.
            node?.children
                ?.dropWhile { it.type == MarkdownTokenTypes.WHITE_SPACE }
                ?.dropLastWhile { it.type == MarkdownTokenTypes.WHITE_SPACE }
                ?.forEach { appendInline(content, it, s) }
            if (bold) pop()
        }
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
