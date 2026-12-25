package com.linuxwff.pigapp

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream

class AttachmentLimitTest {
    @Test
    fun readsExactlyAtLimit() {
        val data = ByteArray(1024) { it.toByte() }
        assertArrayEquals(data, readBoundedAttachment(ByteArrayInputStream(data), 1024))
    }

    @Test
    fun rejectsOneByteOverLimit() {
        assertNull(readBoundedAttachment(ByteArrayInputStream(ByteArray(1025)), 1024))
    }

    @Test
    fun stopsReadingWhenBudgetExceeded() {
        var consumed = 0
        val stream = object : InputStream() {
            override fun read(): Int {
                consumed++
                return 1
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                val n = minOf(len, 64)
                java.util.Arrays.fill(b, off, off + n, 1)
                consumed += n
                return n
            }
        }
        assertNull(readBoundedAttachment(stream, 1000))
        // One 64 KiB chunk may cross the bound, but the stream is not drained.
        assertTrue("consumed=$consumed", consumed <= 1000 + 64 * 1024)
    }
}
