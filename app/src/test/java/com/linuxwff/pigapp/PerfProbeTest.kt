package com.linuxwff.pigapp

import com.linuxwff.pigapp.ui.buildChatListItems
import org.junit.Test
import java.io.File

/**
 * Micro-benchmarks for the hot paths in the chat list. These are not
 * assertions: the numbers are printed so a change can be argued with data.
 * Run with `--tests '*PerfProbeTest*'` and read the test XML's system-out.
 */
class PerfProbeTest {
    private fun msg(i: Int) = ChatMsg(
        id = "m$i",
        role = Role.ASSISTANT,
        text = "x".repeat(500) + i,
        thinking = "y".repeat(200),
        thinkingParts = listOf("y".repeat(200)),
        toolResult = "z".repeat(100),
        at = i.toLong(),
    )

    private fun bench(label: String, rounds: Int, block: () -> Unit) {
        repeat(rounds / 4) { block() } // warm up the JIT
        val start = System.nanoTime()
        repeat(rounds) { block() }
        val perOp = (System.nanoTime() - start) / rounds
        println("$label: ${perOp / 1000.0} us/op")
    }

    @Test
    fun listUpdateOnEveryFlush() {
        val messages = (0 until 977).map { msg(it) }
        bench("messages.map(977)  [update() per flush]", 200) {
            messages.map { if (it.id == "m976") it.copy(text = it.text + "a") else it }
        }
        bench("buildChatListItems(977, grouped)", 100) {
            buildChatListItems(messages, true, HashMap())
        }
        bench("buildChatListItems(977, flat)", 100) {
            buildChatListItems(messages, false, HashMap())
        }
    }

    @Test
    fun uiStateEquals() {
        val sessions = (0 until 200).map {
            SessionInfo(
                path = "/s/$it.jsonl",
                id = "s$it",
                cwd = "/data/data/com.termux/files/home",
                name = "session $it",
                preview = "preview $it",
                updated = it.toLong(),
                size = it.toLong() * 10,
            )
        }
        val a = AppUiState(sessions = sessions, toast = "a")
        val b = a.copy(toast = "b")
        bench("AppUiState.equals (200 sessions, toast differs)", 2000) { a == b }
        val c = a.copy(sessions = sessions)
        bench("AppUiState.equals (everything same)", 2000) { a == c }
        println("AppUiState fields compared before toast: ${AppUiState::class.java.declaredFields.size}")
    }

    @Test
    fun fontFileStat() {
        val files = (0 until 12).map { File.createTempFile("font", ".ttf").apply { deleteOnExit() } }
        bench("File.isFile (12 distinct files)", 200) {
            files.forEach { it.isFile }
        }
    }

    @Test
    fun annotatedStringBuild() {
        val text = (1..80).joinToString("\n") { "line $it with **bold** and `code` and a [link](http://x)" }
        val tree = org.intellij.markdown.parser.MarkdownParser(
            org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor(),
        ).buildMarkdownTreeFromString(text)
        bench("MarkdownParser(${text.length} chars)", 200) {
            org.intellij.markdown.parser.MarkdownParser(
                org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor(),
            ).buildMarkdownTreeFromString(text)
        }
        println("tree children: ${tree.children.size}")
    }
}
