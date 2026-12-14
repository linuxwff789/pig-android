package com.linuxwff.pigapp.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.buildAnnotatedString
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.parser.MarkdownParser
import org.junit.Assert.assertTrue
import org.junit.Test

/** appendMarked on the real lines of the message the reader could not see marked. */
class AppendMarkedTest {
    private fun marked(text: String, query: String): AnnotatedString {
        val tree = MarkdownParser(GFMFlavourDescriptor()).buildMarkdownTreeFromString(text)
        return buildAnnotatedString { appendMarked(text, tree, query, Color.Yellow, Color.Black) }
    }

    @Test
    fun aHitInsideABulletIsMarked() {
        val text = "- 能改 WebDAV 内容的人可以借恢复后的 `custom-endpoints.json` 拿到命令执行。\n- 建议：备份加设备侧签名；恢复时把 `!command` 字面化。"
        val out = marked(text, "签名")
        val hitSpans = out.spanStyles.filter { out.text.substring(it.start, it.end) == "签名" }
        println("text=${out.text.take(120)}")
        println("spans=${out.spanStyles.map { out.text.substring(it.start, it.end) }}")
        assertTrue("text has the term", out.text.contains("签名"))
        assertTrue("the term is marked", hitSpans.isNotEmpty())
    }

    @Test
    fun aHitInsideBoldIsMarked() {
        val out = marked("3. **relay 端恢复签名** — App 现在校验了哈希。", "签名")
        assertTrue(out.spanStyles.any { out.text.substring(it.start, it.end) == "签名" })
    }
}
