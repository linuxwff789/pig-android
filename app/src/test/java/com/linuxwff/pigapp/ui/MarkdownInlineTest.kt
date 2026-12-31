package com.linuxwff.pigapp.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.buildAnnotatedString
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.ast.findChildOfType
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.parser.MarkdownParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The inline builder, exercised without a composition. */
class MarkdownInlineTest {
    private class TestStyle(override val query: String = "") : MarkdownStyleLike {
        override val link = Color.Blue
        override val inlineCodeBackground = Color.LightGray
        override val inlineCodeInk = Color.Black
    }

    private fun tree(text: String) = MarkdownParser(GFMFlavourDescriptor()).buildMarkdownTreeFromString(text)

    /** The first paragraph anywhere in the tree, so lists and quotes work too. */
    private fun firstParagraph(node: ASTNode): ASTNode? {
        if (node.type.toString().endsWith("PARAGRAPH")) return node
        node.children.forEach { child -> firstParagraph(child)?.let { return it } }
        return null
    }

    private fun inline(text: String, query: String = ""): AnnotatedString {
        val nodes = stripQuoteMarkers(
            requireNotNull(firstParagraph(tree(text))) { "no paragraph in $text" }.children,
        )
        return buildAnnotatedString { nodes.forEach { appendInline(text, it, TestStyle(query)) } }
    }

    private fun heading(text: String, query: String = ""): AnnotatedString {
        val nodes = headingNodes(tree(text).children.first())
        return buildAnnotatedString { nodes.forEach { appendInline(text, it, TestStyle(query)) } }
    }

    private fun marks(text: AnnotatedString): List<String> =
        text.spanStyles
            .filter { it.item.background == SearchMark }
            .map { text.text.substring(it.start, it.end) }

    @Test
    fun jsonHighlightKeepsTheTextAndColorsTokens() {
        val raw = "{\"ok\":true,\"n\":42,\"s\":\"hi\"}"
        assertTrue(isJsonObjectOrArray(raw))
        val out = highlightJson(
            raw,
            keyColor = Color.Blue,
            stringColor = Color.Green,
            numberColor = Color.Red,
            literalColor = Color.Gray,
            punctColor = Color.Black,
        )
        assertEquals(raw, out.text)
        assertTrue(out.spanStyles.any { it.start == 1 && it.item.color == Color.Blue })
        assertTrue(out.spanStyles.any { it.item.color == Color.Green })
        assertTrue(out.spanStyles.any { it.item.color == Color.Red })
        assertTrue(!isJsonObjectOrArray("not json"))
    }

    @Test
    fun linksCarryAUrlAnnotationThatOpensInTheSystem() {
        val inlineLink = inline("[链接](https://example.com/a)")
        val urlAnnotation = inlineLink.getLinkAnnotations(0, inlineLink.length).firstOrNull()
        assertTrue(urlAnnotation?.item is androidx.compose.ui.text.LinkAnnotation.Url)
        assertEquals(
            "https://example.com/a",
            (urlAnnotation?.item as androidx.compose.ui.text.LinkAnnotation.Url).url,
        )
        val autolink = inline("<https://example.com/b>")
        val autoAnnotation = autolink.getLinkAnnotations(0, autolink.length).firstOrNull()
        assertEquals(
            "https://example.com/b",
            (autoAnnotation?.item as androidx.compose.ui.text.LinkAnnotation.Url).url,
        )
        val gfm = inline("看 https://example.com/c")
        val gfmAnnotation = gfm.getLinkAnnotations(0, gfm.length).firstOrNull()
        assertEquals(
            "https://example.com/c",
            (gfmAnnotation?.item as androidx.compose.ui.text.LinkAnnotation.Url).url,
        )
    }

    @Test
    fun markupCharactersDoNotLeakIntoTheText() {
        assertEquals("标题 粗 码", heading("### 标题 **粗** `码`").text)
        assertEquals("链接 和 http://y", inline("[链接](http://x) 和 <http://y>").text)
        assertEquals("删 和 code 和 b i", inline("~~删~~ 和 `code` 和 **b** *i*").text)
    }

    @Test
    fun aTermInsideABulletIsMarked() {
        val out = inline("- 建议：备份加设备侧签名；恢复。", "签名")
        assertEquals("建议：备份加设备侧签名；恢复。", out.text)
        assertEquals(listOf("签名"), marks(out))
    }

    @Test
    fun aTermInsideBoldAndACodeSpanIsMarked() {
        val out = inline("**relay 端签名** 和 `签名`", "签名")
        assertEquals("relay 端签名 和 签名", out.text)
        assertEquals(listOf("签名", "签名"), marks(out))
    }

    @Test
    fun aTermInsideAQuoteIsMarked() {
        val out = quote("> 引用 **签名**\n> 第二行", "签名")
        assertEquals("引用 签名\n第二行", out.text)
        assertEquals(listOf("签名"), marks(out))
    }

    private fun quote(text: String, query: String = "") = inline(text, query)

    @Test
    fun everyOccurrenceOnALineIsMarked() {
        val out = inline("签名和签名", "签名")
        assertEquals(listOf("签名", "签名"), marks(out))
    }

    @Test
    fun aParagraphIsSplitAroundItsImage() {
        val text = "文字 ![图](http://x/y.png) 后面"
        val tree = tree(text)
        val paragraph = tree.children.first { it.type.toString().endsWith("PARAGRAPH") }
        val parts = splitAtImages(text, paragraph)
        assertEquals(3, parts.size)
        assertTrue(parts[0] is ParagraphPart.Inline)
        assertTrue(parts[1] is ParagraphPart.Image)
        assertTrue(parts[2] is ParagraphPart.Inline)
        val image = parts[1] as ParagraphPart.Image
        assertEquals("http://x/y.png", image.url)
        assertEquals("图", image.alt)
    }

    @Test
    fun aTableCellsTextIsClean() {
        val text = "| a | b |\n|---|---|\n| 1 | 2 |"
        val tree = tree(text)
        val cell = tree.children
            .flatMap { it.children }
            .flatMap { it.children }
            .first { it.type.toString().endsWith("CELL") }
        val out = buildAnnotatedString {
            cell.children
                .dropWhile { it.type.toString().contains("WHITE_SPACE") }
                .dropLastWhile { it.type.toString().contains("WHITE_SPACE") }
                .forEach { appendInline(text, it, TestStyle()) }
        }
        assertEquals("a", out.text)
    }
}
