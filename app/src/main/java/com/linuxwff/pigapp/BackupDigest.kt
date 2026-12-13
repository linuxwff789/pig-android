package com.linuxwff.pigapp

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

/**
 * Copies a stream while hashing it and refusing to read past a size budget.
 *
 * A WebDAV server is untrusted input: a wrong or hostile `pig-index.json`, or
 * an archive that keeps streaming, must fail the restore instead of filling
 * the disk or handing relay a corrupted tree. The same pass produces the
 * SHA-256 the index recorded when the archive was uploaded, so a truncated
 * transfer or a tampered file is rejected before it is applied.
 */
object BackupDigest {
    private const val CHUNK = 64 * 1024

    class TooLargeException(val limit: Long) : IOException("backup stream exceeds $limit bytes")

    /** Copies [input] to [out]; returns the hex SHA-256 and the byte count. */
    fun copy(input: InputStream, out: OutputStream, limit: Long, onChunk: (Long) -> Unit = {}): Pair<String, Long> {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(CHUNK)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            if (read == 0) continue
            total += read
            if (limit > 0 && total > limit) {
                out.close()
                throw TooLargeException(limit)
            }
            digest.update(buffer, 0, read)
            out.write(buffer, 0, read)
            onChunk(read.toLong())
        }
        return hex(digest.digest()) to total
    }

    /** Reads at most [limit] bytes of [input] as UTF-8 text. */
    fun readText(input: InputStream, limit: Long): String {
        val out = java.io.ByteArrayOutputStream()
        copy(input, out, limit)
        return out.toString("UTF-8")
    }

    fun hex(bytes: ByteArray): String {
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            sb.append("0123456789abcdef"[(b.toInt() shr 4) and 0xf])
                .append("0123456789abcdef"[b.toInt() and 0xf])
        }
        return sb.toString()
    }
}
