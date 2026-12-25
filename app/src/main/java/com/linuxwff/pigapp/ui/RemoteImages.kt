package com.linuxwff.pigapp.ui

import android.graphics.BitmapFactory
import android.util.Base64
import android.util.Log
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.URI
import java.net.URL
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Images referenced from Markdown (`![alt](url)`).
 *
 * The renderer's `ImageTransformer` is synchronous, so the first pass returns
 * nothing, the bytes are fetched on a background thread, and the Compose
 * snapshot draws the picture when it lands. Only `http(s)`, `data:` and `file:`
 * links are allowed: the app has no access to Termux paths, and `content:` URIs
 * would need a grant the agent cannot give.
 */
data class RemoteImage(
    val bitmap: ImageBitmap,
    /** Media type used to pick the encoder when the picture is saved. */
    val mimeType: String,
)

object RemoteImages {
    private const val MAX_BYTES = 8 * 1024 * 1024
    private const val MAX_DIM = 1600
    private const val CACHE_ENTRIES = 12
    private const val REDIRECTS = 5
    /** A failed fetch may succeed later (offline -> online); do not poison it. */
    private const val FAIL_TTL_MS = 5 * 60_000L
    private const val FAIL_ENTRIES = 200
    private const val MAX_PARALLEL = 4
    private const val MAX_QUEUED = 64

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val images = mutableStateMapOf<String, RemoteImage>()
    private val failed = ConcurrentHashMap<String, Long>()
    private val loading = ConcurrentHashMap.newKeySet<String>()
    private val fetchGate = Semaphore(MAX_PARALLEL)
    private val pending = Semaphore(MAX_QUEUED)

    /** Key by digest so a huge data: URL is not retained as a map key forever. */
    private fun key(url: String): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(url.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    /** Snapshot-state read: calling this from a composable redraws on arrival. */
    fun get(url: String): RemoteImage? = images[key(url)]

    /** Start (or skip) a background fetch; call from a `LaunchedEffect`. */
    fun request(url: String) {
        if (url.isBlank()) return
        val k = key(url)
        if (images.containsKey(k)) return
        val failedAt = failed[k]
        if (failedAt != null && System.currentTimeMillis() - failedAt < FAIL_TTL_MS) return
        if (failedAt != null) failed.remove(k)
        if (!pending.tryAcquire()) return
        if (loading.add(k)) {
            scope.launch {
                try {
                    load(url, k)
                } finally {
                    pending.release()
                }
            }
        } else {
            pending.release()
        }
    }

    private suspend fun load(url: String, k: String) {
        fetchGate.withPermit {
            try {
                val (bytes, mimeType) = fetch(url) ?: run {
                    markFailed(k)
                    return@withPermit
                }
                val bitmap = decode(bytes)
                if (bitmap == null) {
                    markFailed(k)
                } else {
                    kotlinx.coroutines.withContext(Dispatchers.Main.immediate) {
                        trim()
                        images[k] = RemoteImage(bitmap, mimeType)
                    }
                }
            } catch (e: Exception) {
                markFailed(k)
                Log.w("PigImages", "markdown image: ${e.message}")
            } finally {
                loading.remove(k)
            }
        }
    }

    private fun markFailed(k: String) {
        if (failed.size >= FAIL_ENTRIES) failed.clear()
        failed[k] = System.currentTimeMillis()
    }

    private fun trim() {
        while (images.size >= CACHE_ENTRIES) {
            val oldest = images.keys.firstOrNull() ?: return
            images.remove(oldest)
        }
    }

    private fun decode(bytes: ByteArray): ImageBitmap? {
        if (bytes.isEmpty()) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_DIM) {
            sample *= 2
        }
        val bitmap = BitmapFactory.decodeByteArray(
            bytes,
            0,
            bytes.size,
            BitmapFactory.Options().apply { inSampleSize = sample },
        ) ?: return null
        return bitmap.asImageBitmap()
    }

    private fun fetch(url: String): Pair<ByteArray, String>? = when {
        url.startsWith("data:", true) -> decodeDataUri(url)?.let { it to dataUriMime(url) }
        url.startsWith("http://", true) || url.startsWith("https://", true) -> fetchHttp(url)
        url.startsWith("file:", true) -> runCatching {
            val file = File(URI(url))
            if (file.isFile && file.length() <= MAX_BYTES) {
                file.readBytes() to guessMime(url)
            } else {
                null
            }
        }.getOrNull()
        else -> null
    }

    private fun dataUriMime(uri: String): String {
        val comma = uri.indexOf(',')
        if (comma <= 5) return "image/png"
        return uri.substring(5, comma).substringBefore(';').ifBlank { "image/png" }
    }

    private fun guessMime(url: String): String {
        val path = url.substringBefore('?').lowercase()
        return when {
            path.endsWith(".jpg") || path.endsWith(".jpeg") -> "image/jpeg"
            path.endsWith(".webp") -> "image/webp"
            path.endsWith(".gif") -> "image/gif"
            path.endsWith(".bmp") -> "image/bmp"
            else -> "image/png"
        }
    }

    private fun decodeDataUri(uri: String): ByteArray? {
        val comma = uri.indexOf(',')
        if (comma < 0) return null
        val meta = uri.substring(5, comma)
        if (!meta.startsWith("image/", true)) return null
        if (!meta.contains(";base64", true)) return null
        val payload = uri.substring(comma + 1)
        if (payload.length > MAX_BYTES / 3 * 4 + 16) return null
        return runCatching { Base64.decode(payload, Base64.DEFAULT) }.getOrNull()
    }

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            // Resolve and validate once, then let OkHttp connect to exactly the
            // addresses returned here: no DNS-rebinding window between check
            // and connect.
            .dns(object : okhttp3.Dns {
                override fun lookup(hostname: String): List<InetAddress> =
                    validatePublicAddresses(hostname, InetAddress.getAllByName(hostname))
            })
            .build()
    }

    private fun fetchHttp(start: String): Pair<ByteArray, String>? {
        var current = runCatching { URL(start) }.getOrNull() ?: return null
        repeat(REDIRECTS) {
            // Model output can contain any URL. Requesting loopback/LAN turns a
            // rendered markdown image into a blind SSRF against local services.
            if (!current.protocol.equals("http", true) && !current.protocol.equals("https", true)) return null
            if (current.port != -1 && current.port != 80 && current.port != 443) return null
            val request = Request.Builder()
                .url(current)
                .header("User-Agent", "pig-android")
                .build()
            try {
                httpClient.newCall(request).execute().use { response ->
                    val code = response.code
                    if (code in 300..399) {
                        val location = response.header("Location") ?: return null
                        val next = runCatching { URL(current, location) }.getOrNull() ?: return null
                        if (current.protocol.equals("https", true) &&
                            !next.protocol.equals("https", true)
                        ) {
                            return null
                        }
                        if (!next.host.equals(current.host, ignoreCase = true) || next.port != current.port) return null
                        current = next
                        return@repeat
                    }
                    if (code !in 200..299) return null
                    val contentType = response.header("Content-Type").orEmpty()
                    if (!contentType.startsWith("image/")) return null
                    val mimeType = contentType.substringBefore(';').ifBlank { guessMime(current.toString()) }
                    val body = response.body ?: return null
                    if (body.contentLength() > MAX_BYTES) return null
                    body.byteStream().use { stream ->
                        val out = ByteArrayOutputStream()
                        val buffer = ByteArray(16 * 1024)
                        var total = 0
                        while (true) {
                            val read = stream.read(buffer)
                            if (read <= 0) break
                            total += read
                            if (total > MAX_BYTES) return null
                            out.write(buffer, 0, read)
                        }
                        return out.toByteArray() to mimeType
                    }
                }
            } catch (e: Exception) {
                return null
            }
        }
        return null
    }

    internal fun isPrivateAddress(address: InetAddress): Boolean {
        if (address.isAnyLocalAddress || address.isLoopbackAddress ||
            address.isLinkLocalAddress || address.isSiteLocalAddress ||
            address.isMulticastAddress
        ) {
            return true
        }
        val bytes = address.address
        // IPv6 unique-local fc00::/7 (isSiteLocalAddress only covers the
        // deprecated fec0::/10 prefix).
        if (bytes.size == 16 && (bytes[0].toInt() and 0xfe) == 0xfc) return true
        // IPv4 carrier-grade NAT 100.64.0.0/10.
        if (bytes.size == 4 && (bytes[0].toInt() and 0xff) == 100 &&
            (bytes[1].toInt() and 0xc0) == 64
        ) {
            return true
        }
        return false
    }

    /** Validates a DNS answer before OkHttp is allowed to connect to it. */
    internal fun validatePublicAddresses(hostname: String, addresses: Array<InetAddress>): List<InetAddress> {
        if (addresses.isEmpty() || addresses.any { isPrivateAddress(it) }) {
            throw UnknownHostException(hostname)
        }
        return addresses.toList()
    }
}
