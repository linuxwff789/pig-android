package com.linuxwff.pigapp

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.buildAnnotatedString
import com.linuxwff.pigapp.ui.MarkdownCache
import com.linuxwff.pigapp.ui.MarkdownStyleLike
import com.linuxwff.pigapp.ui.appendInline
import com.linuxwff.pigapp.ui.splitCodeFences
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.parser.MarkdownParser
import org.junit.Test

/** Cold (parse/build) versus warm (cache hit) for one 4.5k-character message. */
class PerfProbe3Test {
    private class Style : MarkdownStyleLike {
        override val query = "签名"
        override val link = Color.Blue
        override val inlineCodeBackground = Color.LightGray
        override val inlineCodeInk = Color.Black
    }

    private fun us(block: () -> Unit): Double {
        val start = System.nanoTime()
        block()
        return (System.nanoTime() - start) / 1000.0
    }

    private val body = (1..80).joinToString("\n") {
        "line $it with **bold** and `code` and a [link](http://x) 签名"
    }

    @Test
    fun cacheHitVersusMiss() {
        val style = Style()
        val descriptor = GFMFlavourDescriptor()
        // Warm the parser and the inline builder with the uncached paths.
        repeat(400) {
            val t = MarkdownParser(descriptor).buildMarkdownTreeFromString(body)
            buildAnnotatedString {
                t.children.forEach { n -> n.children.forEach { appendInline(body, it, style) } }
            }
            splitCodeFences(body)
        }
        // Every iteration uses a fresh key, so it always misses. Dropping the
        // first few removes the remaining JIT/GC noise.
        fun coldTree(i: Int): Double = us { MarkdownCache.tree("cold-tree-$i-${System.nanoTime()}\n$body") }
        fun coldSplit(i: Int): Double = us { MarkdownCache.segments("cold-split-$i-${System.nanoTime()}\n$body") }
        fun coldSpan(i: Int): Double {
            val text = "cold-span-$i-${System.nanoTime()}\n$body"
            val tree = MarkdownCache.tree(text)
            return us {
                MarkdownCache.span("cold-key-$i-${System.nanoTime()}") {
                    buildAnnotatedString {
                        tree.children.forEach { n -> n.children.forEach { appendInline(text, it, style) } }
                    }
                }
            }
        }
        val samples = 20
        val trees = (0 until samples).map(::coldTree).drop(4).average()
        val splits = (0 until samples).map(::coldSplit).drop(4).average()
        val spans = (0 until samples).map(::coldSpan).drop(4).average()

        val text = "warm-${System.nanoTime()}\n$body"
        MarkdownCache.tree(text)
        MarkdownCache.segments(text)
        val tree = MarkdownCache.tree(text)
        MarkdownCache.span("warm-key") {
            buildAnnotatedString { tree.children.forEach { n -> n.children.forEach { appendInline(text, it, style) } } }
        }
        val warmTree = us { repeat(10_000) { MarkdownCache.tree(text) } } / 10_000
        val warmSplit = us { repeat(10_000) { MarkdownCache.segments(text) } } / 10_000
        val warmSpan = us { repeat(10_000) { MarkdownCache.span("warm-key") { error("no") } } } / 10_000

        println("tree:   cold=${"%.0f".format(trees)} us  warm=${"%.3f".format(warmTree)} us")
        println("split:  cold=${"%.0f".format(splits)} us  warm=${"%.3f".format(warmSplit)} us")
        println("span:   cold=${"%.0f".format(spans)} us  warm=${"%.3f".format(warmSpan)} us")
        println("total:  cold=${"%.0f".format(trees + splits + spans)} us  warm=${"%.3f".format(warmTree + warmSplit + warmSpan)} us")
    }
}
