package com.linuxwff.pigapp.ui

import org.intellij.markdown.ast.getTextInNode
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.parser.MarkdownParser
import org.junit.Test

class TopLevelNodesTest {
    @Test
    fun dump() {
        val text = "## 审计结论\n\n代码整体安全。\n\n## 高危\n\n**1. 标题**\n- 建议：备份加设备侧签名；恢复。\n\n**4. 密钥**\n"
        val tree = MarkdownParser(GFMFlavourDescriptor()).buildMarkdownTreeFromString(text)
        tree.children.forEach { println("TOP ${it.type}: ${it.getTextInNode(text).toString().take(30)!!}") }
    }
}
