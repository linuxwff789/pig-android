package com.linuxwff.pigapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupIndexSigningTest {
    private val key = "test-device-key-0123456789abcdef"
    private val entry = BackupEntry(
        name = "pig-full-20260101-000000.tar.gz",
        kind = "full",
        ts = 1000L,
        bytes = 12345L,
        sha256 = "a".repeat(64),
        entries = 10,
    )

    @Test
    fun signedIndexVerifiesAndSurvivesJson() {
        val signed = BackupIndex(listOf(entry)).sign(key)
        assertTrue(signed.sig.isNotBlank())
        assertTrue(signed.verify(key))
        val round = BackupIndex.from(signed.toJson().toString())
        assertTrue("sig must round-trip through JSON", round.verify(key))
        assertEquals(signed.entries, round.entries)
    }

    @Test
    fun tamperedEntryOrHashFailsVerification() {
        val signed = BackupIndex(listOf(entry)).sign(key)
        val changedHash = signed.copy(
            entries = listOf(entry.copy(sha256 = "b".repeat(64))),
        )
        assertFalse(changedHash.verify(key))
        val changedChain = signed.copy(entries = signed.entries + entry.copy(name = "x.tar.gz"))
        assertFalse(changedChain.verify(key))
    }

    @Test
    fun wrongKeyAndMissingSignatureFail() {
        val signed = BackupIndex(listOf(entry)).sign(key)
        assertFalse(signed.verify("another-key"))
        assertFalse(signed.copy(sig = "").verify(key))
    }

    @Test
    fun uploadTreatsRejectedIndexAsEmptyWhileStrictReadStillThrows() {
        // An unsigned index written by an older app version must not block
        // uploads forever: the upload path falls back to a fresh chain.
        val fallback = WebDavBackupFlow.readIndexForUpload("active index") {
            throw BackupIndexRejectedException("unsigned")
        }
        assertEquals(null, fallback)
        // A valid index is passed through untouched.
        val signed = BackupIndex(listOf(entry)).sign(key)
        assertEquals(signed, WebDavBackupFlow.readIndexForUpload("active index") { signed })
        // A missing index stays null (first backup).
        assertEquals(null, WebDavBackupFlow.readIndexForUpload("active index") { null })
    }

    @Test
    fun jsonOmitsEmptySignatureAndPreservesExistingOne() {
        val unsigned = BackupIndex(listOf(entry))
        assertFalse(unsigned.toJson().has("sig"))
        val signed = unsigned.sign(key)
        assertEquals(signed.sig, signed.toJson().optString("sig"))
    }

    @Test
    fun requestCodesAreUniquePerAttemptAndFlagOneShot() {
        val a = RelayLauncher.pendingRequestCode(RunCommandReceiver.REQUEST_RELAY, 1)
        val b = RelayLauncher.pendingRequestCode(RunCommandReceiver.REQUEST_RELAY, 2)
        assertNotEquals(a, b)
        assertEquals(a, RelayLauncher.pendingRequestCode(RunCommandReceiver.REQUEST_RELAY, 1))
        val flags = RelayLauncher.pendingIntentFlags(34)
        assertTrue(flags and 0x40000000 != 0) // FLAG_ONE_SHOT
        assertTrue(flags and 0x02000000 != 0) // FLAG_MUTABLE
        val old = RelayLauncher.pendingIntentFlags(30)
        assertTrue(old and 0x40000000 != 0)
        assertEquals(0, old and 0x02000000)
    }
}
