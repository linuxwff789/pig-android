package com.linuxwff.pigapp

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.security.MessageDigest

/**
 * Optional end-to-end run against a real OpenList/AList WebDAV server:
 *
 *   PIG_DAV_E2E_URL=https://linuxwff.eu.cc:5244/dav \
 *   PIG_DAV_E2E_USER=admin PIG_DAV_E2E_PASS=... \
 *   ./gradlew :app:testDebugUnitTest --tests '*OpenListDavE2ETest*'
 *
 * Skipped unless those env vars are set. The configured [WebDavConfig.dir]
 * must sit below an existing writable OpenList storage mount (`data` is used
 * by default), because OpenList refuses MKCOL at the virtual root with 405.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OpenListDavE2ETest {
    @Test
    fun signedBackupUploadListDownloadAndTamperRejection() {
        val base = System.getenv("PIG_DAV_E2E_URL").orEmpty().trim().trimEnd('/')
        val user = System.getenv("PIG_DAV_E2E_USER").orEmpty()
        val pass = System.getenv("PIG_DAV_E2E_PASS").orEmpty()
        assumeTrue("PIG_DAV_E2E_URL/USER/PASS not set", base.isNotBlank() && user.isNotBlank() && pass.isNotBlank())
        ApplicationProvider.getApplicationContext<Application>()

        val dirName = "pig-e2e-" + System.currentTimeMillis()
        val parent = "data"
        val config = WebDavConfig(
            url = base,
            user = user,
            password = pass,
            dir = "$parent/$dirName",
            signKey = "e2e-device-signing-key-0123456789",
        )
        val cache = File(System.getProperty("java.io.tmpdir") ?: ".", "pig-dav-e2e-${System.nanoTime()}")
            .apply { mkdirs() }
        val name = "pig-full-20260101-000000.tar.gz"
        val archiveBytes = "e2e archive ${System.nanoTime()}".toByteArray()
        val sha = MessageDigest.getInstance("SHA-256").digest(archiveBytes)
            .joinToString("") { "%02x".format(it) }
        try {
            val upload = File(cache, name).apply { writeBytes(archiveBytes) }
            WebDavClient.upload(config, name, upload)
            assertTrue(WebDavClient.list(config).any { it.name == name })

            val download = File(cache, "downloaded-$name")
            WebDavClient.download(config, name, download)
            assertArrayEquals(archiveBytes, download.readBytes())

            val entry = BackupEntry(
                name = name,
                kind = "full",
                ts = 1000L,
                bytes = archiveBytes.size.toLong(),
                sha256 = sha,
                entries = 1,
            )
            val signed = BackupIndex(listOf(entry)).sign(config.signKey)
            WebDavClient.writeIndex(config, signed)
            val read = WebDavClient.readIndex(config)
            assertTrue(read != null && read.verify(config.signKey))
            assertEquals(listOf(entry), read!!.entries)

            // Tampering with the hash while keeping the old signature must fail.
            val tampered = BackupIndex(listOf(entry.copy(sha256 = "0".repeat(64))), signed.sig)
            val tamperedFile = File(cache, "tampered-index.json").apply {
                writeText(tampered.toJson().toString())
            }
            WebDavClient.upload(config, WebDavClient.INDEX_NAME, tamperedFile)
            var rejected = false
            try {
                WebDavClient.readIndex(config)
            } catch (_: IllegalStateException) {
                rejected = true
            }
            assertTrue("tampered index must be rejected", rejected)

            // An index with the signature stripped must fail too.
            val unsignedFile = File(cache, "unsigned-index.json").apply {
                writeText(BackupIndex(listOf(entry)).toJson().toString())
            }
            WebDavClient.upload(config, WebDavClient.INDEX_NAME, unsignedFile)
            rejected = false
            try {
                WebDavClient.readIndex(config)
            } catch (_: IllegalStateException) {
                rejected = true
            }
            assertTrue("unsigned index must be rejected", rejected)
        } finally {
            runCatching { WebDavClient.delete(config, WebDavClient.INDEX_NAME) }
            runCatching { WebDavClient.delete(config, name) }
            runCatching { WebDavClient.delete(config.copy(dir = parent), dirName) }
            cache.deleteRecursively()
        }
    }
}
