package com.linuxwff.pigapp

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

internal data class PendingImageRef(val messageIds: MutableSet<String>, val mimeType: String)

internal data class HistoryBuild(
    val items: List<ChatMsg>,
    val toolMsgIds: Map<String, String>,
    /** callId -> partial text that was consumed; only removed if unchanged. */
    val consumed: Map<String, String>,
    val assistantId: String?,
    /** Text to continue from when history got further than the relay snapshot. */
    val liveText: String?,
)

/** Built transcripts of the last few sessions, so switching back is instant. */
internal data class CachedHistory(
    val items: List<ChatMsg>,
    val window: Int,
    val hasOlder: Boolean,
)

/** Raw image blocks of a message, before decoding. */
/** One image block: either inline base64 (old relay) or a content hash. */
internal data class ImageBlock(val data: String?, val ref: String?, val mimeType: String)

/** Pixel budget for one history build; screenshots are ~4 bytes/pixel. */
internal class ImageBudget(var pixels: Long)

internal data class DecodedImages(
    val images: List<ChatImage>,
    val omitted: Int,
    val refs: List<ImageRef> = emptyList(),
)

/** Imported packs live under `files/ui-packs/`; bundled ones under `assets/ui-packs/`. */
internal const val BUNDLED_PREFIX = "builtin:"

/** Asset root of the packs compiled into the APK. */
internal const val BUNDLED_PACK_ROOT = "ui-packs"

/** Largest base64 payload accepted from pig (~6 MiB of image bytes). The
 *  relay keeps a ref only while its base64 fits (relay/images.go
 *  maxImageRefBytes); change both together or a ref the app refuses to decode
 *  would replace an inline block and spin on "loading" forever. */
internal const val MAX_IMAGE_B64_CHARS = 8_000_000
/** Refs per relay_image_get; the relay answers at most eight. */
internal const val MAX_IMAGE_REFS_PER_REQUEST = 8
/** Hits per search page; the relay caps a page at 60. */
internal const val SEARCH_PAGE = 30
// Pixel budget for one relay_image_get answer (up to eight pictures). Visible
// rows decode on demand and never go through the history page budget, so this
// is what stops eight full-size screenshots from allocating ~128 MB at once.
internal const val IMAGE_REF_PIXEL_BUDGET = 12_000_000L

/** Keepalive cadence: fast while the user is watching, slow in the background. */
internal const val PING_FOREGROUND_MS = 4_000L
internal const val PING_BACKGROUND_MS = 30_000L

/** Minimum gap between automatic history reloads for missing image refs. */
internal const val IMAGE_REPAIR_COOLDOWN_MS = 20_000L

/** How many messages the manual tail verify asks for. */
internal const val TAIL_VERIFY_LIMIT = 3

/** How long a reconnect waits for the running relay before launching another. */
internal const val RELAY_RELAUNCH_GRACE_MS = 4_000L

/** Most images rendered for one message. */
internal const val MAX_IMAGES_PER_MESSAGE = 8

/** Pixel budget for images decoded while rebuilding a transcript (~24 MB). */
internal const val HISTORY_IMAGE_PIXEL_BUDGET = 6_000_000L

/** Decoded screenshots kept across rebuilds and page growth (~24 MB). */
internal const val HISTORY_IMAGE_CACHE_PIXELS = 6_000_000

/** Next page size: exactly one more page, clamped to the known total. */
internal fun olderHistoryTarget(window: Int, total: Int): Int {
    val next = if (window > Int.MAX_VALUE - HISTORY_PAGE_STEP) {
        Int.MAX_VALUE
    } else {
        window + HISTORY_PAGE_STEP
    }
    return if (total in 1 until next) total else next
}

/**
 * Message timestamps: pig's raw message objects carry epoch milliseconds
 * (`"timestamp": 1793340742501`, a JSON number, so `optString` hands back the
 * digits), while live frames and older payloads use ISO-8601. Anything else is
 * 0 so a damaged line stays sortable instead of jumping to the top.
 */
internal fun parseMessageTime(stamp: String): Long {
    val value = stamp.trim()
    if (value.isEmpty()) return 0L
    val numeric = value.toLongOrNull()
    if (numeric != null) {
        if (numeric <= 0) return 0L
        // Ten digits are seconds; pig writes thirteen-digit milliseconds.
        return if (numeric < 100_000_000_000L) numeric * 1000L else numeric
    }
    return runCatching { Instant.parse(value).toEpochMilli() }.getOrDefault(0L)
}

internal val CHAT_TIME_ONLY: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
internal val CHAT_TIME_WITH_DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("MM-dd HH:mm")
internal val CHAT_TIME_WITH_YEAR: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

/**
 * Clock label for a transcript row: time only for today, date once the message
 * is older, year once it is not from this year. Empty for messages without a
 * usable timestamp.
 */
internal fun formatChatTime(
    at: Long,
    now: Long = System.currentTimeMillis(),
    zone: ZoneId = ZoneId.systemDefault(),
): String {
    if (at <= 0) return ""
    val stamp = Instant.ofEpochMilli(at).atZone(zone)
    val current = Instant.ofEpochMilli(now).atZone(zone)
    return when {
        stamp.toLocalDate() == current.toLocalDate() -> stamp.format(CHAT_TIME_ONLY)
        stamp.year == current.year -> stamp.format(CHAT_TIME_WITH_DATE)
        else -> stamp.format(CHAT_TIME_WITH_YEAR)
    }
}

/** Compact runtime label for a tool card: `320ms`, `1.2s`, `1m 05s`, `1h 02m`. */
internal fun formatToolDuration(ms: Long): String {
    if (ms <= 0) return ""
    return when {
        ms < 1_000L -> "${ms}ms"
        ms < 60_000L -> String.format(Locale.US, "%.1fs", ms / 1000.0)
        ms < 3_600_000L -> {
            val seconds = ms / 1000L
            String.format(Locale.US, "%dm %02ds", seconds / 60, seconds % 60)
        }
        else -> {
            val minutes = ms / 60_000L
            String.format(Locale.US, "%dh %02dm", minutes / 60, minutes % 60)
        }
    }
}

/**
 * A paged reply starts mid-session. Notices from turns before the first
 * visible message must not be painted above it; they reappear once the reader
 * pulls those turns in. A full transcript (historyStart == 0) keeps them all.
 */
internal fun noticesForWindow(
    notices: List<ChatMsg>,
    historyStart: Int,
    firstMessageAt: Long,
): List<ChatMsg> {
    if (historyStart <= 0 || firstMessageAt <= 0) return notices
    return notices.filter { it.at >= firstMessageAt }
}

/**
 * Merge app-recorded notices into a transcript by timestamp. Notices without a
 * usable `at` go at the end (old records), and a text already present in the
 * history (pig's own errorMessage) is not duplicated. Pure so the ordering can
 * be tested without a ViewModel.
 */
/**
 * Attach a tool result to its call. The relay indexes the call row and the
 * result row of the session file separately, so the merged card has to carry
 * both session ids: [ChatMsg.sourceId] is the call's row (where the assistant
 * wrote the arguments), [ChatMsg.resultSourceId] is the result's row (where
 * the output lives). A search hit on the output arrives with the latter.
 */
internal fun attachToolResult(
    call: ChatMsg,
    text: String,
    durationMs: Long,
    isError: Boolean,
    resultSourceId: String,
): ChatMsg = call.copy(
    running = false,
    toolResult = text,
    toolDurationMs = durationMs,
    isError = isError,
    resultSourceId = resultSourceId,
)

internal fun mergeNotices(items: List<ChatMsg>, notices: List<ChatMsg>): List<ChatMsg> {
    if (notices.isEmpty()) return items
    val known = items.filter { it.role == Role.NOTICE }.mapTo(HashSet()) { it.text }
    val pending = notices
        .filterNot { it.text in known }
        .sortedBy { if (it.at > 0) it.at else Long.MAX_VALUE }
    if (pending.isEmpty()) return items
    val out = ArrayList<ChatMsg>(items.size + pending.size)
    var next = 0
    for (item in items) {
        while (next < pending.size && pending[next].at > 0 && item.at > 0 &&
            pending[next].at <= item.at
        ) {
            out.add(pending[next++])
        }
        out.add(item)
    }
    while (next < pending.size) out.add(pending[next++])
    return out
}

/**
 * True when a get_state reply only confirms the switch this client asked for.
 * The switch response already issued the history request; treating the reply as
 * a spontaneous switch would bump the epoch and strand that request.
 */
internal fun isSwitchConfirmation(desiredSessionPath: String?, reportedFile: String): Boolean =
    !desiredSessionPath.isNullOrBlank() && reportedFile.isNotBlank() &&
        desiredSessionPath == reportedFile

/** Numeric comparison of dot-separated version names; null when either is not numeric. */
/** PiG release this pig-android build is adapted to; fallback when an older
 *  relay does not report `pigCompatVersion` yet. */
internal const val PIG_COMPAT_VERSION = "0.9.6"

internal fun compareVersionNames(left: String, right: String): Int? {
    fun parts(value: String): List<Int>? {
        val trimmed = value.trim()
        if (trimmed.isEmpty() || !Regex("""^\d+(\.\d+)*$""").matches(trimmed)) {
            return null
        }
        return trimmed.split('.').map { it.toIntOrNull() ?: return null }
    }
    val a = parts(left) ?: return null
    val b = parts(right) ?: return null
    for (index in 0 until maxOf(a.size, b.size)) {
        val x = a.getOrElse(index) { 0 }
        val y = b.getOrElse(index) { 0 }
        if (x != y) return x.compareTo(y)
    }
    return 0
}

/** Messages in the first history page; each pull at the top adds one more. */
internal const val HISTORY_PAGE = 200
/** get_messages retries before the empty-state retry button is the only way out. */
internal const val HISTORY_RETRIES = 3
/** Older messages added by one pull at the top. */
internal const val HISTORY_PAGE_STEP = 200

/** How long a new session may take to replace its runtime before the app treats
 *  whatever the backend reports as the new conversation (~10 s in practice). */
internal const val NEW_SESSION_SETTLE_MS = 20_000L

/**
 * Tool calls that are pure state updates for a widget. `plan_done` ticks a plan
 * step; the card already shows it, so the transcript should not fill up with
 * one tool row per step.
 */
internal val HIDDEN_TOOL_NAMES = setOf("plan_done")

/** Sessions whose widget cards are kept for the next reconnect. */
internal const val WIDGET_SNAPSHOT_SESSIONS = 20

/** A card snapshot older than this is not drawn: the extension may have cleared
 *  it while the app was away, and nothing would ever correct it. */
internal const val WIDGET_SNAPSHOT_TTL_MS = 7L * 24 * 60 * 60 * 1000

/** Relay's cap on one history reply. */

/** Sessions whose built transcript stays in memory (≈24 MB of images each). */
internal const val HISTORY_CACHE_SESSIONS = 2

/** Long edge of transcript images; 1024 px stays readable and cheap. */
internal const val TRANSCRIPT_IMAGE_MAX_DIM = 1024
/** `ui_view` image nodes reject decompression bombs before sampling. */
internal const val VIEW_IMAGE_MAX_SOURCE_PIXELS = 64_000_000L

/** Long edge of a pack asset decoded into the in-memory cache. */
internal const val PACK_IMAGE_MAX_DIM = 1024

/** How many decoded pack images stay resident. */
internal const val PACK_IMAGE_CACHE_ENTRIES = 48
/** ~10 full-size (1024 px ARGB) pack images; entries alone bounded 192 MB. */
internal const val PACK_IMAGE_CACHE_BYTES = 40 * 1024 * 1024

/** Hard limits for a pack imported from a zip or a folder. */
internal const val EXT_IMPORT_MAX_BYTES = 128L * 1024 * 1024
internal const val PACK_IMPORT_MAX_BYTES = 24L * 1024 * 1024
internal const val PACK_IMPORT_MAX_FILE = 4L * 1024 * 1024
internal const val PACK_ID_PATTERN_TEXT = "^[a-zA-Z0-9\\u4e00-\\u9fa5._-]{1,64}$"
internal val PACK_ID_PATTERN = Regex(PACK_ID_PATTERN_TEXT)
internal const val PACK_IMPORT_MAX_ENTRIES = 4000
internal const val PACK_IMPORT_MAX_DEPTH = 24

/** Long edge of images sent to a model (Claude's documented limit). */
internal const val PACK_ASSET_MAX_B64_CHARS = 8_000_000

/** Drops oversized relay-pushed pack assets instead of decoding them into the heap. */
internal fun filterPackAssets(assets: Map<String, String>): Map<String, String> =
    assets.filterValues { it.length <= PACK_ASSET_MAX_B64_CHARS }

internal const val UPLOAD_IMAGE_MAX_DIM = 1568
internal const val MAX_ATTACHMENT_BYTES = 32 * 1024 * 1024

/** Streams at most [max] bytes; null as soon as the input exceeds the budget. */
internal fun readBoundedAttachment(input: java.io.InputStream, max: Int): ByteArray? {
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(64 * 1024)
    var total = 0
    while (true) {
        val n = input.read(buf)
        if (n < 0) break
        total += n
        if (total > max) return null
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}

/** Target size of an encoded upload before the JPEG quality is lowered. */
internal const val UPLOAD_IMAGE_MAX_BYTES = 1_400_000

/** Non-blank entries of an event array (`queue_update` carries plain text). */
internal fun JSONArray?.stringValues(): List<String> =
    if (this == null) {
        emptyList()
    } else {
        (0 until length()).mapNotNull { index ->
            optString(index).takeIf { it.isNotBlank() }
        }
    }
