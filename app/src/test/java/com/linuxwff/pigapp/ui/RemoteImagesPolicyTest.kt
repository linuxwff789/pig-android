package com.linuxwff.pigapp.ui

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

class RemoteImagesPolicyTest {
    @Test
    fun privateAddressRangesAreBlocked() {
        for (raw in listOf("127.0.0.1", "10.0.0.1", "192.168.1.1", "169.254.1.1", "100.64.0.1", "fc00::1", "::1")) {
            val addr = InetAddress.getByName(raw)
            assertTrue("$raw should be private", RemoteImages.isPrivateAddress(addr))
        }
        assertFalse(RemoteImages.isPrivateAddress(InetAddress.getByName("8.8.8.8")))
        assertFalse(RemoteImages.isPrivateAddress(InetAddress.getByName("2606:4700:4700::1111")))
    }

    @Test
    fun dnsAnswerContainingPrivateAddressIsRejected() {
        val public = InetAddress.getByName("8.8.8.8")
        val private = InetAddress.getByName("127.0.0.1")
        try {
            RemoteImages.validatePublicAddresses("evil.example", arrayOf(public, private))
            org.junit.Assert.fail("mixed DNS answer must be rejected")
        } catch (_: java.net.UnknownHostException) {
            // expected
        }
        @Suppress("UNCHECKED_CAST")
        val ok = RemoteImages.validatePublicAddresses("ok.example", arrayOf(public))
        org.junit.Assert.assertEquals(listOf(public), ok)
    }

    @Test
    fun viewImagesSkipOversizedBase64() {
        val snapshot = JSONObject().put(
            "images",
            JSONArray()
                .put(JSONObject().put("ref", "small").put("mimeType", "image/png").put("data", "AAAA"))
                .put(JSONObject().put("ref", "huge").put("data", "A".repeat(8_000_001))),
        )
        val images = parseViewImages(snapshot)
        assertEquals(setOf("small"), images.keys)
    }
}
