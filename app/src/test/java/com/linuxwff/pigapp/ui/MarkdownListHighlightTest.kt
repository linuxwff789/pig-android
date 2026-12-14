package com.linuxwff.pigapp.ui

import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.MarkdownTokenTypes
import org.intellij.markdown.ast.getTextInNode
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.parser.MarkdownParser
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which AST nodes the annotator gets to see for a hit inside a list item. */
class MarkdownListHighlightTest {
    @Test
    fun aHitInsideAListItemReachesATextNode() {
        val text = "- 建议：备份加设备侧签名；恢复时把 `!command` 字面化。\n- 另一条\n\n3. **relay 端恢复签名** — App 现在校验了哈希。"
        val flavour = GFMFlavourDescriptor()
        val tree = MarkdownParser(flavour).buildMarkdownTreeFromString(text)
        val textNodes = mutableListOf<String>()
        fun walk(node: org.intellij.markdown.ast.ASTNode) {
            if (node.type == MarkdownTokenTypes.TEXT) textNodes += node.getTextInNode(text).toString()
            node.children.forEach(::walk)
        }
        walk(tree)
        println("TEXT nodes: $textNodes")
        // The term must land inside some TEXT leaf for the annotator to mark it.
        assertTrue(textNodes.any { it.contains("签名") })
    }
}

class MarkdownListMarkTest {
    @Test
    fun theMarkLambdaAppendsAndReportsTrue() {
        val text = "- 建议备份加设备侧签名。\n"
        val flavour = GFMFlavourDescriptor()
        val tree = MarkdownParser(flavour).buildMarkdownTreeFromString(text)
        val builder = androidx.compose.ui.text.AnnotatedString.Builder()
        // Walk like the library does: for each TEXT leaf call the mark, append if false.
        fun walk(node: org.intellij.markdown.ast.ASTNode) {
            if (node.type == MarkdownTokenTypes.TEXT) {
                val leaf = node.getTextInNode(text).toString()
                val start = builder.length
                builder.append(leaf)
                val at = leaf.indexOf("签名")
                if (at >= 0) builder.addStyle(androidx.compose.ui.text.SpanStyle(background = androidx.compose.ui.graphics.Color.Red), start + at, start + at + 2)
                return
            }
            node.children.forEach(::walk)
        }
        walk(tree)
        val spans = builder.toAnnotatedString().spanStyles
        println("spans=" + spans.map { it.start..it.end })
        assertTrue(spans.isNotEmpty())
    }
}
