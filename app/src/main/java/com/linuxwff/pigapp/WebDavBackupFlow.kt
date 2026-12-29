package com.linuxwff.pigapp

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Upload and restore of whole WebDAV backup chains.
 *
 * The relay owns the file system, so it decides what changed and writes an
 * archive that contains only those files. The app owns the chain: it reads
 * `pig-index.json`, tells the relay which archive it already has, uploads the
 * new one, then appends it to the index. A restore walks the index back to the
 * chain root, downloads every link concurrently and hands them to the relay
 * oldest first.
 *
 * The active chain lives in the configured folder. Once its root is a week old
 * the next upload starts a new full chain and the replaced chain is moved to
 * the `archive/` subfolder (with its own index), so it stays restorable without
 * cluttering the active folder.
 */
object WebDavBackupFlow {
    /** Rebuild the active chain with a fresh full archive after seven days. */
    const val REBUILD_INTERVAL_MS = 7L * 24L * 60L * 60L * 1000L

    /** One backup or restore at a time, shared by the UI and the worker. */
    private val transferMutex = Mutex()

    data class Uploaded(
        val name: String,
        val kind: String,
        val bytes: Long,
        val pruned: Int,
    )

    data class Restored(
        val entries: Int,
        val backup: String,
        val warning: String,
        val settingsFixed: Int,
        val chain: Int,
    )

    /**
     * True when [chain] is old enough that the next upload must be a full
     * archive. A root without a timestamp predates the index or is corrupt, so
     * it is treated the same way.
     */
    internal fun chainExpired(chain: List<BackupEntry>, now: Long = System.currentTimeMillis()): Boolean {
        val root = chain.firstOrNull() ?: return true
        if (root.ts <= 0L) return true
        return now - root.ts >= REBUILD_INTERVAL_MS
    }

    suspend fun upload(
        relay: RelayConnection,
        config: WebDavConfig,
        cacheDir: File,
        /** Start a new chain regardless of the current one; the user asked. */
        forceFull: Boolean = false,
    ): Uploaded = transferMutex.withLock {
        withContext(Dispatchers.IO) {
            // An index written before signing existed (or one that fails its
            // signature check) cannot be trusted to describe a chain, so it is
            // never used as an incremental base. But it must not stop backups
            // either: start a fresh full chain and let writeIndex replace it
            // with a signed index. Restore keeps rejecting it via readIndex.
            val index = readIndexForUpload("active index") {
                WebDavClient.readIndex(config)
            } ?: BackupIndex()
            val newest = index.entries.lastOrNull()
            val chain = if (newest == null) emptyList() else index.chainFor(newest.name)
            val chainComplete = newest != null && chain.isNotEmpty() &&
                chain.first().kind == "full" && chain.last().name == newest.name
            // A missing index, an incomplete chain or one whose root is a week
            // old starts a new root. The relay also falls back to a full
            // archive when it does not recognise the base, so a lost relay
            // state cannot produce a broken chain.
            val rebuild = forceFull || newest == null || !chainComplete || chainExpired(chain)
            val temp = File.createTempFile("pig-upload-", WebDavClient.SUFFIX, cacheDir)
            try {
                val done = temp.outputStream().use { out ->
                    relay.exportBackup(
                        out,
                        includeSessions = true,
                        includeUi = true,
                        incremental = !rebuild,
                        base = if (rebuild) null else newest?.name,
                        forceFull = rebuild,
                    ) { }
                }
                val name = done.optString("name")
                if (name.isBlank() || !WebDavClient.isBackupName(name)) {
                    error(I18n.t("webdav.relayNoName", "relay 没有返回可用的备份文件名"))
                }
                // The index hash is what a later restore checks against, so it
                // must describe the bytes actually on disk, not what the relay
                // thinks it wrote (a short write would otherwise be uploaded
                // and then fail every restore).
                val written = temp.inputStream().use { input ->
                    BackupDigest.copy(input, java.io.OutputStream.nullOutputStream(), 0L).first
                }
                if (!written.equals(done.optString("sha256"), ignoreCase = true)) {
                    error(I18n.t("webdav.exportHashMismatch", "导出的备份与校验值不符，已取消上传"))
                }
                val entry = BackupEntry(
                    name = name,
                    kind = done.optString("kind", "full").ifBlank { "full" },
                    base = done.optString("base").ifBlank { null },
                    ts = System.currentTimeMillis(),
                    bytes = temp.length(),
                    sha256 = done.optString("sha256"),
                    entries = done.optInt("entries"),
                    deleted = done.optInt("deleted"),
                )
                WebDavClient.upload(config, name, temp)
                try {
                    val activeNames = if (rebuild) {
                        setOf(entry.name)
                    } else {
                        (chain.map { it.name } + entry.name).toSet()
                    }
                    // The active index keeps only this chain; any other chain
                    // left from an older version is archived as well.
                    val activeEntries = index.entries
                        .filter { it.name in activeNames && it.name != entry.name } + entry
                    val mainIndex = BackupIndex(activeEntries.distinctBy { it.name }.sortedBy { it.ts })
                    val toArchive = index.entries.filter { it.name !in activeNames }

                    val archiveBefore = readIndexForUpload("archive index") {
                        WebDavClient.readIndex(config, WebDavClient.ARCHIVE_DIR)
                    }
                    val moved = mutableListOf<BackupEntry>()
                    if (toArchive.isNotEmpty()) {
                        // A move failure must not leave the chain split between
                        // the active folder and archive/: put back what already
                        // moved and keep the old index intact.
                        try {
                            WebDavClient.ensureDir(config, WebDavClient.ARCHIVE_DIR)
                            for (old in toArchive) {
                                val ok = WebDavClient.move(
                                    config,
                                    old.name,
                                    "",
                                    WebDavClient.ARCHIVE_DIR,
                                    cacheDir,
                                )
                                if (ok) {
                                    moved += old
                                } else {
                                    AppLog.event("webdav", "archive skipped missing ${old.name}")
                                }
                            }
                        } catch (error: Throwable) {
                            rollbackMoves(config, moved, cacheDir)
                            throw error
                        }
                    }

                    val mergedArchive = moved.fold(archiveBefore ?: BackupIndex()) { acc, old ->
                        acc.with(old)
                    }
                    val combined = BackupIndex(
                        (mainIndex.entries + mergedArchive.entries).sortedBy { it.ts },
                    )
                    val (keptCombined, _) = WebDavClient.pruneChain(combined, config.keep)
                    val keptNames = keptCombined.entries.map { it.name }.toSet()
                    val keptMain = mainIndex.copy(entries = mainIndex.entries.filter { it.name in keptNames })
                    val keptArchive = mergedArchive.copy(
                        entries = mergedArchive.entries.filter { it.name in keptNames },
                    )
                    val removedArchive = mergedArchive.entries.filter { it.name !in keptNames }
                    val archiveChanged = moved.isNotEmpty() ||
                        removedArchive.isNotEmpty() ||
                        keptArchive.entries != (archiveBefore?.entries ?: emptyList<BackupEntry>())

                    var archiveWritten = false
                    if (archiveChanged) {
                        try {
                            WebDavClient.writeIndex(config, keptArchive, WebDavClient.ARCHIVE_DIR)
                            archiveWritten = true
                        } catch (error: Throwable) {
                            rollbackMoves(config, moved, cacheDir)
                            throw error
                        }
                    }
                    try {
                        WebDavClient.writeIndex(config, keptMain)
                    } catch (error: Throwable) {
                        rollbackMoves(config, moved, cacheDir)
                        if (archiveWritten) {
                            runCatching {
                                if (archiveBefore != null) {
                                    WebDavClient.writeIndex(
                                        config,
                                        archiveBefore,
                                        WebDavClient.ARCHIVE_DIR,
                                    )
                                } else {
                                    WebDavClient.delete(
                                        config,
                                        WebDavClient.INDEX_NAME,
                                        WebDavClient.ARCHIVE_DIR,
                                    )
                                }
                            }
                        }
                        throw error
                    }
                    // The indexes are committed before anything is deleted:
                    // an index naming a deleted archive cannot be restored,
                    // while an archive the index no longer names only wastes
                    // space.
                    var pruned = 0
                    for (old in removedArchive) {
                        val ok = runCatching {
                            WebDavClient.delete(config, old.name, WebDavClient.ARCHIVE_DIR)
                        }.isSuccess
                        if (ok) pruned++
                    }
                    AppLog.event(
                        "webdav",
                        "upload ok: $name kind=${entry.kind} bytes=${entry.bytes} " +
                            "archived=${moved.size} pruned=$pruned",
                    )
                    Uploaded(name, entry.kind, entry.bytes, pruned)
                } catch (error: Throwable) {
                    // Do not leave an archive nobody's index mentions.
                    runCatching { WebDavClient.delete(config, name) }
                    throw error
                }
            } finally {
                temp.delete()
            }
        }
    }

    /**
     * Reads an index for an upload. A signature failure is not fatal on this
     * path: the caller starts a fresh full chain and writeIndex overwrites the
     * rejected index with a signed one. Restore still calls readIndex directly
     * and keeps refusing unsigned or tampered indexes.
     */
    internal fun readIndexForUpload(label: String, read: () -> BackupIndex?): BackupIndex? =
        try {
            read()
        } catch (error: BackupIndexRejectedException) {
            AppLog.event("webdav", "$label rejected for upload: ${error.message}")
            null
        }

    private fun rollbackMoves(config: WebDavConfig, moved: List<BackupEntry>, cacheDir: File) {
        for (old in moved) {
            runCatching {
                WebDavClient.move(config, old.name, WebDavClient.ARCHIVE_DIR, "", cacheDir)
            }
        }
    }

    /**
     * Restores [name] and every archive it depends on from [folder] ("" for
     * the active chain, `archive` for a replaced one). Downloads run four at a
     * time; applying them has to stay serial because each link builds on the
     * tree the previous one left.
     */
    suspend fun restore(
        relay: RelayConnection,
        config: WebDavConfig,
        name: String,
        cacheDir: File,
        folder: String = "",
        concurrency: Int = 4,
        onProgress: (phase: String, done: Long, total: Long) -> Unit = { _, _, _ -> },
    ): Restored = transferMutex.withLock {
        withContext(Dispatchers.IO) {
            val index = WebDavClient.readIndex(config, folder)
            var chain = index?.chainFor(name).orEmpty()
            if (chain.isEmpty()) {
                // Legacy archive or an index that predates this file: a full
                // archive is self-contained, an increment is not.
                if (name.startsWith(WebDavClient.INC_PREFIX)) {
                    throw IllegalStateException(
                        I18n.t("webdav.missingIndex", "缺少备份索引，无法恢复增量 {name}")
                            .replace("{name}", name),
                    )
                }
                // A legacy archive predates the index and so has no recorded
                // hash. It is self-contained and the relay checks what it
                // receives over the socket, so it is accepted without one.
                chain = listOf(BackupEntry(name = name, kind = "full", legacy = true))
            } else if (chain.first().kind != "full" || chain.last().name != name) {
                // A link in the middle is missing from the index (hand-deleted
                // or an interrupted prune). Applying what is left would produce
                // a tree that never existed.
                throw IllegalStateException(
                    I18n.t("webdav.chainIncomplete", "备份链不完整（{chain}），无法恢复 {name}")
                        .replace("{chain}", chain.joinToString { it.name })
                        .replace("{name}", name),
                )
            }
            val sizes = chain.associate { it.name to it.bytes }
            // Every archive in the chain is hashed while it downloads and
            // compared with the sha256 the relay computed at upload time, so
            // a truncated or replaced file never reaches the restore.
            val hashes = chain.associate { it.name to it.sha256 }
            val missingHash = chain.firstOrNull { it.sha256.isBlank() && !it.legacy }
            if (missingHash != null) {
                throw IllegalStateException(
                    I18n.t("webdav.noHash", "备份 {name} 没有记录校验值，无法验证；请重新上传后再恢复")
                        .replace("{name}", missingHash.name),
                )
            }
            val files = WebDavClient.downloadMany(
                config = config,
                sizes = sizes,
                dir = cacheDir,
                folder = folder,
                concurrency = concurrency,
                onProgress = { done, total -> onProgress("download", done, total) },
                hashes = hashes,
            )
            var entries = 0
            var backupPath = ""
            var warning = ""
            var settingsFixed = 0
            try {
                chain.forEachIndexed { position, entry ->
                    val file = files[entry.name]
                        ?: error(
                            I18n.t("webdav.downloadMissing", "下载结果缺少 {name}")
                                .replace("{name}", entry.name),
                        )
                    val done = file.inputStream().use { input ->
                        relay.restoreBackup(
                            input,
                            entry.name,
                            file.length(),
                            // The first link stops the agents and writes the
                            // automatic backup; the rest only overwrite files.
                            skipSafetyBackup = position > 0,
                        ) { sent, total -> onProgress("restore", sent, total) }
                    }
                    entries += done.optInt("entries")
                    // Only the first link writes the automatic backup. Keep
                    // that path so "roll back" names a real file.
                    if (backupPath.isEmpty()) backupPath = done.optString("backup")
                    if (warning.isEmpty()) warning = done.optString("warning")
                    settingsFixed = maxOf(
                        settingsFixed,
                        done.optJSONArray("settingsFixed")?.length() ?: 0,
                    )
                }
            } finally {
                files.values.forEach { it.delete() }
            }
            val where = if (folder.isBlank()) "main" else folder
            AppLog.event("webdav", "restore ok: $name folder=$where chain=${chain.size} entries=$entries")
            Restored(
                entries = entries,
                backup = backupPath,
                warning = warning,
                settingsFixed = settingsFixed,
                chain = chain.size,
            )
        }
    }
}
