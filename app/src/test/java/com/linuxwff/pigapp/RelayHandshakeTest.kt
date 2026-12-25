package com.linuxwff.pigapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException

class RelayHandshakeTest {
    @Test
    fun hmacMatchesStandardVector() {
        // RFC 4231 test case 2.
        assertEquals(
            "5bdcc146bf60754e6a042426089575c75a003f089d2739839dec58b964ec3843",
            relayAuthAnswer("Jefe", "what do ya want for nothing?"),
        )
    }

    @Test
    fun lineReaderHandlesCrlfAndEof() {
        val reader = LineReader(ByteArrayInputStream("one\r\ntwo\n".toByteArray()), 16)
        assertEquals("one", reader.readLine())
        assertEquals("two", reader.readLine())
        assertNull(reader.readLine())
    }

    @Test
    fun lineReaderRejectsOversizedFrame() {
        val reader = LineReader(ByteArrayInputStream(("x".repeat(20) + "\n").toByteArray()), 8)
        try {
            reader.readLine()
            fail("expected IOException for oversized frame")
        } catch (_: IOException) {
            // expected
        }
    }
}
