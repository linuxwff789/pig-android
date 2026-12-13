package com.linuxwff.pigapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.MessageDigest

/** The restore path hashes archives while downloading and refuses oversized streams. */
class BackupDigestTest {
    private fun sha256(text: String): String =
        BackupDigest.hex(MessageDigest.getInstance("SHA-256").digest(text.toByteArray()))

    @Test
    fun copyHashesExactlyWhatItWrote() {
        val payload = "hello backup".repeat(1000)
        val out = ByteArrayOutputStream()
        var streamed = 0L
        val (hash, bytes) = BackupDigest.copy(
            ByteArrayInputStream(payload.toByteArray()),
            out,
            limit = 0L,
        ) { streamed += it }
        assertEquals(payload, out.toString("UTF-8"))
        assertEquals(sha256(payload), hash)
        assertEquals(payload.length.toLong(), bytes)
        assertEquals(bytes, streamed)
    }

    @Test
    fun aStreamPastTheLimitIsCutOff() {
        val payload = ByteArray(100_000) { 1 }
        try {
            BackupDigest.copy(ByteArrayInputStream(payload), ByteArrayOutputStream(), limit = 1000L)
            fail("oversized stream accepted")
        } catch (error: BackupDigest.TooLargeException) {
            assertEquals(1000L, error.limit)
        }
    }

    @Test
    fun aStreamExactlyAtTheLimitIsFine() {
        val payload = ByteArray(1000) { 2 }
        val (_, bytes) = BackupDigest.copy(ByteArrayInputStream(payload), ByteArrayOutputStream(), limit = 1000L)
        assertEquals(1000L, bytes)
    }

    @Test
    fun readTextIsBounded() {
        assertEquals("abc", BackupDigest.readText(ByteArrayInputStream("abc".toByteArray()), 10L))
        try {
            BackupDigest.readText(ByteArrayInputStream(ByteArray(5000)), 100L)
            fail("oversized text accepted")
        } catch (error: IOException) {
            assertTrue(error is BackupDigest.TooLargeException)
        }
    }

    @Test
    fun hexIsLowercaseAndEven() {
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", sha256(""))
    }
}
