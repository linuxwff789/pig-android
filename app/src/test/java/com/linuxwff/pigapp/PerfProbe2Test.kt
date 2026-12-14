package com.linuxwff.pigapp

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.buildAnnotatedString
import com.linuxwff.pigapp.ui.MarkdownStyleLike
import com.linuxwff.pigapp.ui.appendInline
import com.linuxwff.pigapp.ui.splitCodeFences
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.parser.MarkdownParser
import org.junit.Test
import java.io.File

class PerfProbe2Test {
    private class Style : MarkdownStyleLike {
        override val query = "签名"
        override val link = Color.Blue
        override val inlineCodeBackground = Color.LightGray
        override val inlineCodeInk = Color.Black
    }

    private fun bench(label: String, rounds: Int, block: () -> Unit) {
        repeat(rounds / 4) { block() }
        val start = System.nanoTime()
        repeat(rounds) { block() }
        println("$label: ${(System.nanoTime() - start) / rounds / 1000.0} us/op")
    }

    @Test
    fun markdownPipeline() {
        val text = (1..80).joinToString("\n") {
            "line $it with **bold** and `code` and a [link](http://x) 签名"
        }
        val cached = GFMFlavourDescriptor()
        val fresh = { MarkdownParser(GFMFlavourDescriptor()).buildMarkdownTreeFromString(text) }
        val reuse = { MarkdownParser(cached).buildMarkdownTreeFromString(text) }
        val tree = reuse()
        bench("parse (new GFMFlavourDescriptor each time)", 300) { fresh() }
        bench("parse (shared descriptor)", 300) { reuse() }
        bench("appendInline over whole tree", 300) {
            buildAnnotatedString {
                tree.children.forEach { node -> node.children.forEach { appendInline(text, it, Style()) } }
            }
        }
        bench("splitCodeFences", 300) { splitCodeFences(text) }
        val withFences = text + "\n```kotlin\n" + (1..40).joinToString("\n") { "val x$it = $it" } + "\n```\n"
        bench("splitCodeFences (with a 40-line fence)", 300) { splitCodeFences(withFences) }
    }

    @Test
    fun fileStatSingle() {
        val f = File.createTempFile("one", ".ttf").apply { deleteOnExit() }
        bench("one File.isFile", 2000) { f.isFile }
    }
}
