package com.linuxwff.pigapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URL

class WebDavLimitsTest {
    @Test
    fun downloadLimitSaturatesInsteadOfOverflowing() {
        assertEquals(WebDavClient.MAX_ARCHIVE_BYTES, WebDavClient.archiveDownloadLimit(Long.MAX_VALUE))
        assertEquals(WebDavClient.MAX_ARCHIVE_BYTES, WebDavClient.archiveDownloadLimit(-1))
        assertEquals(WebDavClient.MAX_ARCHIVE_BYTES, WebDavClient.archiveDownloadLimit(0))
        assertEquals(10L + 1024 * 1024, WebDavClient.archiveDownloadLimit(10))
        assertEquals(
            WebDavClient.MAX_ARCHIVE_BYTES,
            WebDavClient.archiveDownloadLimit(WebDavClient.MAX_ARCHIVE_BYTES),
        )
    }

    @Test
    fun redirectOriginChecksSchemeHostAndPort() {
        val a = URL("https://example.com/a")
        assertFalse(WebDavClient.differentOrigin(a, URL("https://example.com:443/b")))
        assertFalse(WebDavClient.differentOrigin(a, URL("https://EXAMPLE.com/b")))
        assertTrue(WebDavClient.differentOrigin(a, URL("https://example.com:8443/b")))
        assertTrue(WebDavClient.differentOrigin(a, URL("http://example.com/a")))
        assertTrue(WebDavClient.differentOrigin(a, URL("https://other.example/a")))
    }
}
