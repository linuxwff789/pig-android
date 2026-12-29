package com.linuxwff.pigapp

import android.content.SharedPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.IOException
import java.net.URL
import java.net.URLDecoder
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * The stored index failed its signature check: it predates index signing or
 * was tampered with. Restore must refuse it; an upload treats it as "no
 * index" and starts a fresh signed chain instead of being blocked forever.
 */
class BackupIndexRejectedException(message: String) : IllegalStateException(message)

/**
 * WebDAV settings. The password lives in the app's private SharedPreferences
 * (like the relay token): the backup itself already contains plain-text keys,
 * so this is not a second secret, but the settings dialog says so.
 */
data class WebDavConfig(
    val url: String = "",
    val user: String = "",
    val password: String = "",
    val dir: String = DEFAULT_DIR,
    val keep: Int = 7,
    /** 0 = no scheduled backup; otherwise the period in hours. */
    val everyHours: Int = 0,
    /** Daily runs start at this minute of the day (default 03:00). */
    val dailyMinutes: Int = DEFAULT_DAILY_MINUTES,
    /**
     * Accept a self-signed / mismatched certificate for this server. Off by
     * default; the dialog spells out what it means.
     */
    val insecureTls: Boolean = false,
    /**
     * Allow an `http://` endpoint. Off by default: Basic auth and the archive
     * would travel in clear text. A local NAS user can opt in explicitly.
     */
    val allowHttp: Boolean = false,
    /** Device-local HMAC key for `pig-index.json`; never uploaded. */
    val signKey: String = "",
) {
    val ready: Boolean get() = url.isNotBlank()

    fun dirUrl(): String {
        val base = url.trim().trimEnd('/')
        val path = dir.trim().trim('/')
        return if (path.isEmpty()) base else "$base/$path"
    }

    companion object {
        const val DEFAULT_DIR = "pig-backups"
        /** 03:00, the default time for a daily backup. */
        const val DEFAULT_DAILY_MINUTES = 3 * 60
        private const val URL_KEY = "webdav.url"
        private const val USER_KEY = "webdav.user"
        private const val PASS_KEY = "webdav.password"
        private const val DIR_KEY = "webdav.dir"
        private const val KEEP_KEY = "webdav.keep"
        private const val EVERY_KEY = "webdav.everyHours"
        private const val DAILY_KEY = "webdav.dailyMinutes"
        private const val INSECURE_KEY = "webdav.insecureTls"
        private const val ALLOW_HTTP_KEY = "webdav.allowHttp"
        private const val SIGN_KEY = "webdav.signKey"

        fun from(prefs: SharedPreferences): WebDavConfig {
            val url = prefs.getString(URL_KEY, "").orEmpty()
            return WebDavConfig(
            url = url,
            user = prefs.getString(USER_KEY, "").orEmpty(),
            password = prefs.getString(PASS_KEY, "").orEmpty(),
            dir = prefs.getString(DIR_KEY, DEFAULT_DIR).orEmpty().ifBlank { DEFAULT_DIR },
            keep = prefs.getInt(KEEP_KEY, 7).coerceIn(1, 60),
            // Only "off" and "daily" exist now; a stored 6/12/72/168 h value
            // from an older version becomes daily at the chosen hour.
            everyHours = if (prefs.getInt(EVERY_KEY, 0) <= 0) 0 else 24,
            dailyMinutes = prefs.getInt(DAILY_KEY, DEFAULT_DAILY_MINUTES).coerceIn(0, 24 * 60 - 1),
            insecureTls = prefs.getBoolean(INSECURE_KEY, false),
            // Existing http:// setups predate this toggle; grandfather them so
            // an upgrade does not silently stop their nightly backup. A config
            // created from now on stores the explicit choice on save.
            allowHttp = prefs.getBoolean(ALLOW_HTTP_KEY, false),
            signKey = loadSignKey(prefs),
            )
        }

        private fun loadSignKey(prefs: SharedPreferences): String {
            val existing = prefs.getString(SIGN_KEY, "").orEmpty()
            if (existing.isNotBlank()) return existing
            val key = ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }
            val encoded = java.util.Base64.getEncoder().encodeToString(key)
            prefs.edit().putString(SIGN_KEY, encoded).apply()
            return encoded
        }

        fun save(prefs: SharedPreferences, config: WebDavConfig) {
            prefs.edit()
                .putString(URL_KEY, config.url.trim())
                .putString(USER_KEY, config.user)
                .putString(PASS_KEY, config.password)
                .putString(DIR_KEY, config.dir.trim().trim('/'))
                .putInt(KEEP_KEY, config.keep.coerceIn(1, 60))
                .putInt(EVERY_KEY, if (config.everyHours <= 0) 0 else 24)
                .putInt(DAILY_KEY, config.dailyMinutes.coerceIn(0, 24 * 60 - 1))
                .putBoolean(INSECURE_KEY, config.insecureTls)
                .putBoolean(ALLOW_HTTP_KEY, config.allowHttp)
                .putString(SIGN_KEY, config.signKey.ifBlank { loadSignKey(prefs) })
                .apply()
        }
    }
}

/** One archive on the server, newest first. */
data class WebDavBackup(
    val name: String,
    val size: Long,
    val modified: String,
    /** `full` or `inc`; legacy `pig-backup-` archives count as full. */
    val kind: String = if (name.startsWith(WebDavClient.INC_PREFIX)) "inc" else "full",
    /** "" for the active chain folder, `archive` for replaced chains. */
    val folder: String = "",
)

/**
 * The tiny slice of WebDAV a backup needs: PROPFIND to list, PUT to upload, GET
 * to restore, DELETE for retention, MKCOL to create the folder. No library, so
 * the app keeps its dependency list; Basic auth only, which is what Nextcloud,
 * Alist, Synology and rclone serve.
 */
object WebDavClient {
    /** Legacy full archives written before incremental backups. */
    const val PREFIX = "pig-backup-"
    /** Root of an incremental chain. */
    const val FULL_PREFIX = "pig-full-"
    /** Archive of only the files that changed since the previous one. */
    const val INC_PREFIX = "pig-inc-"
    const val SUFFIX = ".tar.gz"
    /** Chain metadata, small enough to fetch before every backup. */
    const val INDEX_NAME = "pig-index.json"
    /** Subfolder that holds chains replaced by a new root. */
    const val ARCHIVE_DIR = "archive"

    private const val MAX_REDIRECTS = 5
    /** pig-index.json is a few KB per archive; anything past this is not an index. */
    internal const val MAX_INDEX_BYTES = 4L * 1024 * 1024
    /** A PROPFIND body is one entry per archive; the same bound keeps a hostile listing small. */
    internal const val MAX_LISTING_BYTES = 8L * 1024 * 1024
    /** Slack over the index's `bytes` for gzip framing and clock skew; the hash is the real check. */
    private const val DOWNLOAD_SLACK = 1024L * 1024
    /** Hard ceiling for one archive, regardless of what the index claims. */
    internal const val MAX_ARCHIVE_BYTES = 512L * 1024 * 1024
    private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
    private const val PROPFIND_BODY =
        "<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
            "<d:propfind xmlns:d=\"DAV:\"><d:prop>" +
            "<d:displayname/><d:getcontentlength/><d:getlastmodified/>" +
            "</d:prop></d:propfind>"

    /** Throws with a message the settings dialog can show as-is. */
    fun test(config: WebDavConfig) {
        require(config.ready) { I18n.t("webdav.noServer", "先填写服务器地址") }
        val dir = config.dirUrl()
        val response = request(config, "PROPFIND", dir, PROPFIND_BODY.toByteArray(), depth = "0")
        when {
            response.code in 200..299 -> Unit
            response.code == 404 -> ensureDir(config)
            response.code == 401 || response.code == 403 ->
                error(
                    I18n.t("webdav.authFailed", "认证失败（{code}），检查用户名或密码")
                        .replace("{code}", response.code.toString()),
                )
            else -> error(errorText(response))
        }
    }

    private fun folderUrl(config: WebDavConfig, folder: String): String {
        if (folder.isBlank()) return config.dirUrl()
        require(folder == ARCHIVE_DIR) {
            I18n.t("webdav.invalidFolder", "未知的备份子目录：{folder}").replace("{folder}", folder)
        }
        return "${config.dirUrl()}/$folder"
    }

    /** Creates every missing level of [WebDavConfig.dir] and [folder]; 405 means "exists". */
    fun ensureDir(config: WebDavConfig, folder: String = "") {
        val base = config.url.trim().trimEnd('/')
        if (folder.isNotBlank()) folderUrl(config, folder)
        val segments = config.dir.trim().trim('/')
            .split('/')
            .filter { it.isNotBlank() }
            .toMutableList()
        if (folder.isNotBlank()) segments += folder
        var current = base
        for (segment in segments) {
            current = "$current/$segment"
            val created = request(config, "MKCOL", current)
            if (created.code !in 200..299 && created.code != 405) {
                error(I18n.t("webdav.mkdirFailed", "创建目录失败：{error}").replace("{error}", errorText(created)))
            }
        }
    }

    fun upload(config: WebDavConfig, name: String, file: File, folder: String = "") {
        ensureDir(config, folder)
        val response = request(
            config,
            "PUT",
            "${folderUrl(config, folder)}/${encodeName(name)}",
            file = file,
            contentType = "application/gzip",
        )
        if (response.code !in 200..299) {
            error(I18n.t("webdav.uploadFailed", "上传失败：{error}").replace("{error}", errorText(response)))
        }
    }

    fun list(config: WebDavConfig, folder: String = ""): List<WebDavBackup> {
        val response = request(
            config,
            "PROPFIND",
            folderUrl(config, folder),
            PROPFIND_BODY.toByteArray(),
            depth = "1",
        )
        if (response.code == 404) return emptyList()
        if (response.code !in 200..299) {
            error(I18n.t("webdav.listFailed", "列目录失败：{error}").replace("{error}", errorText(response)))
        }
        return parseList(response.body ?: "", folder)
    }

    /** Active archives and the replaced chains kept in `archive/`. */
    fun listAll(config: WebDavConfig): List<WebDavBackup> {
        val active = list(config)
        val archived = list(config, ARCHIVE_DIR)
        return (active + archived).sortedWith(
            compareByDescending<WebDavBackup> { backupStamp(it.name) }.thenByDescending { it.name },
        )
    }

    private fun backupStamp(name: String): String =
        Regex("(\\d{8}-\\d{6})").find(name)?.groupValues?.get(1).orEmpty()

    fun download(config: WebDavConfig, name: String, dest: File, folder: String = "") {
        val response = request(config, "GET", "${folderUrl(config, folder)}/${encodeName(name)}")
        if (response.code !in 200..299) {
            error(I18n.t("webdav.downloadFailed", "下载失败：{error}").replace("{error}", errorText(response)))
        }
        val stream = response.stream ?: error(I18n.t("webdav.downloadEmpty", "下载失败：没有响应内容"))
        stream.use { input ->
            dest.outputStream().use { out ->
                BackupDigest.copy(input, out, MAX_ARCHIVE_BYTES)
            }
        }
    }

    /** True for every archive this app understands, including the old prefix. */
    fun isBackupName(name: String): Boolean =
        name.endsWith(SUFFIX) &&
            (name.startsWith(PREFIX) || name.startsWith(FULL_PREFIX) || name.startsWith(INC_PREFIX))

    /**
     * The chain index, or null when the server has none yet (first backup) or
     * it is unreadable. A missing index only forces the next backup to be a
     * full one; it never deletes anything.
     */
    fun readIndex(config: WebDavConfig, folder: String = ""): BackupIndex? {
        val response = request(config, "GET", "${folderUrl(config, folder)}/$INDEX_NAME")
        // Only "no index yet" is allowed to look like an empty chain. A
        // network or server error must fail the backup instead: treating it as
        // empty would upload a new root and overwrite the index, orphaning
        // every archive that index described.
        if (response.code == 404) return null
        if (response.code !in 200..299) {
            error(
                I18n.t(
                    "webdav.indexReadFailed",
                    "读取备份索引失败（{code}）：{error}\n" +
                        "如果这是 AList 挂载的网盘（Google Drive 等），请确认该存储允许直接下载" +
                        "（填 API key，或开启 WebDAV 代理），否则备份无法建立增量链。",
                ).replace("{code}", response.code.toString())
                    .replace("{error}", errorText(response)),
            )
        }
        val stream = response.stream ?: return null
        val body = try {
            stream.use { BackupDigest.readText(it, MAX_INDEX_BYTES) }
        } catch (error: BackupDigest.TooLargeException) {
            error(I18n.t("webdav.indexTooLarge", "备份索引超过 {limit} 字节，不像是一个有效索引")
                .replace("{limit}", MAX_INDEX_BYTES.toString()))
        }
        return if (body.isBlank()) null else {
            val index = BackupIndex.from(body)
            if (config.signKey.isNotBlank()) {
                if (index.entries.isNotEmpty() && index.sig.isBlank()) {
                    throw BackupIndexRejectedException(
                        I18n.t(
                            "webdav.indexUnsigned",
                            "备份索引没有签名（可能来自旧版本或被篡改），已拒绝恢复；请重新上传一次备份",
                        ),
                    )
                }
                if (index.sig.isNotBlank() && !index.verify(config.signKey)) {
                    throw BackupIndexRejectedException(
                        I18n.t(
                            "webdav.indexBadSignature",
                            "备份索引签名无效（备份存储可能被篡改），已拒绝恢复",
                        ),
                    )
                }
            }
            index
        }
    }

    fun writeIndex(config: WebDavConfig, index: BackupIndex, folder: String = "") {
        ensureDir(config, folder)
        val signed = if (config.signKey.isNotBlank()) index.sign(config.signKey) else index
        val response = request(
            config,
            "PUT",
            "${folderUrl(config, folder)}/$INDEX_NAME",
            body = signed.toJson().toString().toByteArray(Charsets.UTF_8),
            contentType = "application/json",
        )
        if (response.code !in 200..299) {
            error(I18n.t("webdav.indexWriteFailed", "写入索引失败：{error}").replace("{error}", errorText(response)))
        }
    }

    /**
     * Downloads several archives at once. The chain must be applied in order,
     * but nothing forces its files to travel one at a time; four connections
     * cut a seven-link chain's wait to about one link's on a high-latency
     * mobile uplink.
     */
    suspend fun downloadMany(
        config: WebDavConfig,
        sizes: Map<String, Long>,
        dir: File,
        folder: String = "",
        concurrency: Int = 4,
        onProgress: (done: Long, total: Long) -> Unit = { _, _ -> },
        /** Expected SHA-256 per archive (from the index). An empty value skips the check. */
        hashes: Map<String, String> = emptyMap(),
    ): Map<String, File> = coroutineScope {
        // Names come from the server's index, which is untrusted input: a
        // "../" entry would write outside the cache directory.
        val invalid = sizes.keys.firstOrNull {
            !isBackupName(it) || it.contains('/') || it.contains('\\') || it.contains("..")
        }
        if (invalid != null) {
            error(I18n.t("webdav.invalidIndexName", "备份索引里的文件名不合法：{name}").replace("{name}", invalid))
        }
        val total = sizes.values.sum()
        val done = AtomicLong(0)
        val semaphore = Semaphore(concurrency.coerceAtLeast(1))
        val results = ConcurrentHashMap<String, File>()
        try {
            sizes.keys.map { name ->
                async(Dispatchers.IO) {
                    semaphore.withPermit {
                        val dest = File(dir, name)
                        val expected = sizes[name] ?: 0L
                        val limit = archiveDownloadLimit(expected)
                        val (sha, bytes) = downloadTo(
                            config,
                            name,
                            dest,
                            folder = folder,
                            limit = limit,
                        ) { chunk ->
                            onProgress(done.addAndGet(chunk), total)
                        }
                        val want = hashes[name].orEmpty()
                        if (want.isNotBlank() && !want.equals(sha, ignoreCase = true)) {
                            dest.delete()
                            error(
                                I18n.t("webdav.hashMismatch", "备份 {name} 校验失败（SHA-256 不符），已放弃恢复")
                                    .replace("{name}", name),
                            )
                        }
                        if (expected > 0 && bytes != expected) {
                            AppLog.event("webdav", "size differs from index: $name bytes=$bytes index=$expected")
                        }
                        results[name] = dest
                    }
                }
            }.awaitAll()
        } catch (error: Throwable) {
            // A failed chain download must not leave half a backup in the
            // cache for the next restore to trip over.
            results.values.forEach { runCatching { it.delete() } }
            throw error
        }
        results.toMap()
    }

    /**
     * Downloads one archive to [dest], hashing as it goes. [limit] is the most
     * it will write; a server that streams past it is cut off and the partial
     * file deleted. Returns the hex SHA-256 and the byte count.
     */
    private fun downloadTo(
        config: WebDavConfig,
        name: String,
        dest: File,
        folder: String = "",
        limit: Long = 0L,
        onChunk: (Long) -> Unit = {},
    ): Pair<String, Long> {
        val response = request(config, "GET", "${folderUrl(config, folder)}/${encodeName(name)}")
        if (response.code !in 200..299) {
            error(I18n.t("webdav.downloadFailed", "下载失败：{error}").replace("{error}", errorText(response)))
        }
        val stream = response.stream ?: error(I18n.t("webdav.downloadEmpty", "下载失败：没有响应内容"))
        try {
            stream.use { input ->
                dest.outputStream().use { out ->
                    return BackupDigest.copy(input, out, limit, onChunk)
                }
            }
        } catch (error: Throwable) {
            runCatching { dest.delete() }
            throw error
        }
    }

    /**
     * Splits the index into what to keep and what to delete. A chain is the
     * unit of restore, so every chain a recent archive belongs to is kept whole
     * (the newest one even when it alone exceeds [keep]). The caller writes the
     * kept index before deleting the returned archives.
     */
    fun pruneChain(index: BackupIndex, keep: Int): Pair<BackupIndex, List<BackupEntry>> {
        val newest = index.entries.lastOrNull() ?: return index to emptyList()
        val limit = keep.coerceAtLeast(1)
        val keepNames = LinkedHashSet<String>()
        // Keep every chain that a recent archive belongs to. A chain is the
        // unit that can be restored, so cutting at the limit would leave
        // increments whose root is gone.
        for (entry in index.entries.asReversed().take(limit)) {
            index.chainFor(entry.name).forEach { keepNames += it.name }
        }
        // The newest chain is always restorable, even when it alone exceeds
        // the limit.
        index.chainFor(newest.name).forEach { keepNames += it.name }
        val kept = index.entries.filter { it.name in keepNames }
        val removed = index.entries.filter { it.name !in keepNames }
        return index.copy(entries = kept) to removed
    }

    /** Deletes one archive; a missing file counts as deleted. */
    fun delete(config: WebDavConfig, name: String, folder: String = "") {
        val response = request(config, "DELETE", "${folderUrl(config, folder)}/${encodeName(name)}")
        if (response.code !in 200..299 && response.code != 404) {
            error(I18n.t("webdav.deleteFailed", "删除失败：{error}").replace("{error}", errorText(response)))
        }
    }

    /**
     * Moves one archive between the active folder and `archive/` with WebDAV
     * MOVE. Returns false when the source is already gone (404).
     *
     * AList advertises MOVE in OPTIONS but answers 502 when Destination is an
     * absolute URL; it wants just the path. Standard WebDAV wants the absolute
     * URI, so try that first and retry with the path on failure. If MOVE still
     * fails (unsupported or rejected), fall back to download + PUT + DELETE
     * using [cacheDir] when one is supplied.
     */
    fun move(
        config: WebDavConfig,
        name: String,
        fromFolder: String,
        toFolder: String,
        cacheDir: File? = null,
    ): Boolean {
        require(isBackupName(name) && !name.contains('/') && !name.contains('\\') && !name.contains("..")) {
            I18n.t("webdav.invalidBackupName", "备份文件名不合法")
        }
        ensureDir(config, toFolder)
        val source = "${folderUrl(config, fromFolder)}/${encodeName(name)}"
        val destination = "${folderUrl(config, toFolder)}/${encodeName(name)}"
        fun attempt(dest: String): Response = request(
            config,
            "MOVE",
            source,
            headers = mapOf("Destination" to dest, "Overwrite" to "T"),
        )
        var response = attempt(destination)
        if (response.code !in 200..299 &&
            response.code !in setOf(404, 401, 403, 405, 501)
        ) {
            val path = runCatching { java.net.URI(destination).rawPath }.getOrNull()
            if (!path.isNullOrBlank() && path != destination) {
                val retry = attempt(path)
                if (retry.code in 200..299 || retry.code == 404) response = retry
            }
        }
        return when {
            response.code in 200..299 -> true
            response.code == 404 -> false
            response.code == 401 || response.code == 403 || response.code == 507 -> error(
                I18n.t("webdav.moveFailed", "移动备份失败：{error}")
                    .replace("{error}", errorText(response)),
            )
            else -> {
                val dir = cacheDir ?: error(
                    I18n.t("webdav.moveFailed", "移动备份失败：{error}")
                        .replace("{error}", errorText(response)),
                )
                val temp = File.createTempFile("pig-move-", SUFFIX, dir)
                try {
                    download(config, name, temp, fromFolder)
                    upload(config, name, temp, toFolder)
                    delete(config, name, fromFolder)
                    true
                } finally {
                    runCatching { temp.delete() }
                }
            }
        }
    }

    /**
     * Keep the newest [WebDavConfig.keep] archives; older ones are deleted so a
     * daily schedule does not fill the server.
     */
    fun prune(config: WebDavConfig, keep: Int, folder: String = ""): Int {
        val archives = list(config, folder)
        var removed = 0
        for (old in archives.drop(keep.coerceAtLeast(1))) {
            val response = request(config, "DELETE", "${folderUrl(config, folder)}/${encodeName(old.name)}")
            if (response.code in 200..299 || response.code == 404) removed++
        }
        return removed
    }

    private class Response(
        val code: Int,
        val text: String,
        val stream: java.io.InputStream? = null,
        val body: String? = null,
    )

    private fun errorText(response: Response): String {
        val detail = response.text.take(200).replace(Regex("\\s+"), " ").trim()
        val head = "HTTP ${response.code}" + if (detail.isNotBlank()) ": $detail" else ""
        return head + pathHint(response.code)
    }

    /**
     * 404/405 on WebDAV usually means the URL stops short of the DAV endpoint
     * (AList serves it under `/dav`, Synology under `/webdav`).
     */
    private fun pathHint(code: Int): String =
        if (code == 404 || code == 405) {
            I18n.t(
                "webdav.pathHint",
                "（地址可能要写到 WebDAV 路径，例如 AList 用 /dav、群晖用 /webdav）",
            )
        } else {
            ""
        }

    private fun encodeName(name: String): String =
        name.replace(" ", "%20").replace("#", "%23").replace("?", "%3F")

    /**
     * One HTTP round trip for any method. `HttpURLConnection` refuses anything
     * outside its whitelist (`ProtocolException: ... but was MKCOL`), and
     * WebDAV needs PROPFIND and MKCOL, so this goes through OkHttp.
     */
    private fun request(
        config: WebDavConfig,
        method: String,
        url: String,
        body: ByteArray? = null,
        depth: String? = null,
        file: File? = null,
        contentType: String? = null,
        headers: Map<String, String> = emptyMap(),
    ): Response {
        var target = url
        var redirects = 0
        // A WebDAV server backed by object storage (AList with a Google Drive
        // mount, S3, ...) answers a file GET with a redirect to a signed URL on
        // the storage host. Following it is fine as long as the WebDAV
        // credentials stay here: they belong to this server, not to Google.
        var crossHost = false
        if (!target.startsWith("http://") && !target.startsWith("https://")) {
            error(
                I18n.t("webdav.badScheme", "服务器地址要以 http:// 或 https:// 开头：{url}")
                    .replace("{url}", target),
            )
        }
        if (target.startsWith("http://", true) && !config.allowHttp) {
            error(
                I18n.t(
                    "webdav.httpDisabled",
                    "明文 HTTP 未开启：在 WebDAV 设置里勾选「允许明文连接」，或改用 https://",
                ),
            )
        }
        while (true) {
            val declared = contentType
                ?: if (method == "PROPFIND") "application/xml; charset=utf-8" else null
            val mediaType = declared?.toMediaTypeOrNull()
            val payload = when {
                file != null -> file.asRequestBody(mediaType)
                body != null -> body.toRequestBody(mediaType)
                else -> null
            }
            val builder = Request.Builder().url(target).method(method, payload)
            if (!crossHost && (config.user.isNotBlank() || config.password.isNotBlank())) {
                val raw = "${config.user}:${config.password}".toByteArray()
                builder.header(
                    "Authorization",
                    "Basic " + Base64.getEncoder().encodeToString(raw),
                )
            }
            depth?.let { builder.header("Depth", it) }
            for ((key, value) in headers) builder.header(key, value)
            val response = try {
                httpClient(config).newCall(builder.build()).execute()
            } catch (error: IOException) {
                throw IllegalStateException(friendlyError(error))
            }
            if (response.code in REDIRECT_CODES && redirects < MAX_REDIRECTS) {
                val location = response.header("Location")
                response.close()
                if (location.isNullOrBlank()) error(I18n.t("webdav.redirectNoLocation", "重定向缺少 Location"))
                val current = URL(target)
                val next = if (location.startsWith("http")) URL(location) else URL(current, location)
                if (differentOrigin(current, next)) {
                    // Never replay an upload or a DELETE on another host: only a
                    // file GET has a signed-URL meaning. The credentials are
                    // dropped for every later request of this loop.
                    if (method != "GET" && method != "HEAD") {
                        error(
                            I18n.t(
                                "webdav.redirectCrossHost",
                                "服务器把 {method} 重定向到其他主机（{host}），已拒绝",
                            ).replace("{method}", method).replace("{host}", next.host),
                        )
                    }
                    crossHost = true
                }
                if (current.protocol.equals("https", true) &&
                    !next.protocol.equals("https", true)
                ) {
                    error(I18n.t("webdav.redirectDowngrade", "拒绝把 HTTPS 重定向到明文 HTTP"))
                }
                target = next.toString()
                redirects++
                continue
            }
            // GET keeps the body open for the caller (backups are large); the
            // closing happens when that stream is closed.
            if (method == "GET" && response.code in 200..299) {
                return Response(response.code, "", stream = response.body?.byteStream())
            }
            response.use { done ->
                val text = if (method == "PROPFIND") {
                    // A listing is one tag per archive; bound what a hostile
                    // server can make the app buffer.
                    val raw = done.body ?: return Response(done.code, "")
                    try {
                        BackupDigest.readText(raw.byteStream(), MAX_LISTING_BYTES)
                    } catch (error: BackupDigest.TooLargeException) {
                        error(I18n.t("webdav.listingTooLarge", "备份目录列表超过 {limit} 字节")
                            .replace("{limit}", MAX_LISTING_BYTES.toString()))
                    }
                } else {
                    done.body?.charStream()?.use { reader ->
                        val sb = StringBuilder()
                        val buf = CharArray(1024)
                        while (sb.length < 4096) {
                            val n = reader.read(buf)
                            if (n < 0) break
                            sb.append(buf, 0, minOf(n, 4096 - sb.length))
                        }
                        sb.toString()
                    }.orEmpty()
                }
                return Response(
                    done.code,
                    text,
                    body = if (method == "PROPFIND") text else null,
                )
            }
        }
    }

    internal fun differentOrigin(a: URL, b: URL): Boolean {
        fun port(u: URL): Int = if (u.port > 0) u.port else if (u.protocol.equals("https", true)) 443 else 80
        return !b.protocol.equals(a.protocol, true) || !b.host.equals(a.host, ignoreCase = true) || port(a) != port(b)
    }

    /** Saturating download budget: never overflows regardless of index bytes. */
    internal fun archiveDownloadLimit(expected: Long): Long {
        if (expected <= 0 || expected > MAX_ARCHIVE_BYTES) return MAX_ARCHIVE_BYTES
        return if (expected > MAX_ARCHIVE_BYTES - DOWNLOAD_SLACK) MAX_ARCHIVE_BYTES else expected + DOWNLOAD_SLACK
    }

    /** Clients are cheap but the pool is not: one per TLS mode is enough. */
    private val clients = java.util.concurrent.ConcurrentHashMap<Boolean, OkHttpClient>()

    private fun httpClient(config: WebDavConfig): OkHttpClient =
        clients.getOrPut(config.insecureTls) {
            val builder = OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(60, TimeUnit.SECONDS)
                .writeTimeout(120, TimeUnit.SECONDS)
                .followRedirects(false)
                .followSslRedirects(false)
            if (config.insecureTls) {
                val trustAll = trustAllManager()
                val context = SSLContext.getInstance("TLS")
                context.init(null, arrayOf<TrustManager>(trustAll), SecureRandom())
                builder.sslSocketFactory(context.socketFactory, trustAll)
                builder.hostnameVerifier { _, _ -> true }
            }
            builder.build()
        }

    /**
     * Opt-in trust-all, for a NAS with a self-signed certificate. Only used by
     * this client, never globally.
     */
    private fun trustAllManager(): X509TrustManager = object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) = Unit
        override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) = Unit
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    /** Turn the usual Android/Java failures into something a user can act on. */
    private fun friendlyError(error: IOException): String {
        val text = error.message ?: error.javaClass.simpleName
        return when {
            text.contains("Cleartext", ignoreCase = true) ->
                I18n.t(
                    "webdav.cleartextBlocked",
                    "系统拦截了明文 HTTP（{detail}）：改用 https，或使用已允许明文的新版本",
                ).replace("{detail}", text)
            error is javax.net.ssl.SSLException ->
                I18n.t(
                    "webdav.tlsError",
                    "TLS/证书错误：{detail}（自签名证书请勾选「忽略证书错误」）",
                ).replace("{detail}", text)
            error is java.net.UnknownHostException ->
                I18n.t("webdav.dnsError", "域名解析失败：{detail}").replace("{detail}", text)
            error is java.net.SocketTimeoutException ->
                I18n.t("webdav.timeout", "连接超时：{detail}").replace("{detail}", text)
            error is java.net.ConnectException ->
                I18n.t("webdav.unreachable", "连不上服务器：{detail}").replace("{detail}", text)
            else -> I18n.t("webdav.connectFailed", "连接失败：{detail}").replace("{detail}", text)
        }
    }

    private fun parseList(xml: String, folder: String = ""): List<WebDavBackup> {
        val out = mutableListOf<WebDavBackup>()
        val blocks = Regex(
            "<(?:[A-Za-z0-9]+:)?response\\b[^>]*>(.*?)</(?:[A-Za-z0-9]+:)?response>",
            RegexOption.DOT_MATCHES_ALL,
        ).findAll(xml).map { it.groupValues[1] }
        for (block in blocks) {
            val href = Regex("<(?:[A-Za-z0-9]+:)?href[^>]*>([^<]+)<")
                .find(block)?.groupValues?.get(1) ?: continue
            val rawName = href.trim().trimEnd('/').substringAfterLast('/')
            val name = runCatching { URLDecoder.decode(rawName, "UTF-8") }.getOrDefault(rawName)
            if (!isBackupName(name)) continue
            val size = Regex("<(?:[A-Za-z0-9]+:)?getcontentlength[^>]*>([0-9]+)<")
                .find(block)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
            val modified = Regex("<(?:[A-Za-z0-9]+:)?getlastmodified[^>]*>([^<]+)<")
                .find(block)?.groupValues?.get(1) ?: ""
            out += WebDavBackup(name, size, modified, folder = folder)
        }
        return out.distinctBy { it.name }.sortedByDescending { it.name }
    }
}
