package com.linuxwff.pigapp.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SplitMarkedBlocksTest {
    @Test
    fun onlyTheBlockWithTheTermIsMarked() {
        val text = "## 审计结论\n\n代码整体安全。\n\n## 中危\n\n- `a.kt:1`：第一行\n- 建议：备份加设备侧签名；恢复。\n\n**8. 下一条**\n"
        val blocks = splitMarkedBlocks(text, "签名")
        println(blocks.joinToString("\n") { b -> "${b::class.simpleName}: ${b.toString().take(60)}" })
        assertEquals(3, blocks.size)
        assertTrue(blocks[0] is MarkedBlock.Plain && (blocks[0] as MarkedBlock.Plain).text.contains("审计结论"))
        assertTrue(blocks[1] is MarkedBlock.Marked && (blocks[1] as MarkedBlock.Marked).text.contains("签名"))
        assertTrue(blocks[2] is MarkedBlock.Plain && (blocks[2] as MarkedBlock.Plain).text.contains("下一条"))
    }

    @Test
    fun noTermMeansOnePlainBlock() {
        val blocks = splitMarkedBlocks("a\n\nb", "不在")
        assertEquals(1, blocks.size)
        assertTrue(blocks[0] is MarkedBlock.Plain)
    }
}
