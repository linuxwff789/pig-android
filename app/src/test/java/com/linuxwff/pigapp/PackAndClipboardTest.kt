package com.linuxwff.pigapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PackAndClipboardTest {
    @Test
    fun oversizedPackAssetsAreDropped() {
        val kept = filterPackAssets(
            mapOf(
                "theme/ok.png" to "A".repeat(100),
                "font/huge.ttf" to "B".repeat(8_000_001),
                "empty" to "",
            ),
        )
        assertEquals(setOf("theme/ok.png", "empty"), kept.keys)
        assertFalse(kept.containsKey("font/huge.ttf"))
    }

    @Test
    fun clipboardPayloadIsBounded() {
        val small = "short error"
        assertEquals(small, truncateForClipboard(small))
        val big = "x".repeat(100_000)
        val clipped = truncateForClipboard(big)
        assertEquals(16_384, clipped.length)
        assertTrue(clipped.length < big.length)
    }

    @Test
    fun readBoundedAttachmentRejectsAtBoundary() {
        val exactly = ByteArray(32) { 1 }
        assertEquals(32, readBoundedAttachment(exactly.inputStream(), 32)?.size)
        assertNull(readBoundedAttachment(ByteArray(33).inputStream(), 32))
    }
}
