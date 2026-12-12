package com.linuxwff.pigapp

import android.content.Context
import android.util.Log
import com.linuxwff.pigapp.UiStrings
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Runtime localisation for the built-in UI.
 *
 * Every user-facing string is looked up through [t], which resolves three
 * sources in priority order:
 *
 *  1. the active UI pack's `strings.json` — a deliberate per-install override,
 *  2. the bundled table for the selected language (`assets/i18n/<lang>.json`),
 *  3. the Chinese fallback written at the call site.
 *
 * The language preference is stored in the same `pig` SharedPreferences as the
 * other app settings: `""` follows the system, otherwise `zh` or `en`. The
 * Compose layer reads [LocalLang] so a change recomposes every label; services
 * and launchers use the global [current] language.
 */
object I18n {
    /** Follow the system locale. */
    const val SYSTEM = ""

    const val ZH = "zh"
    const val EN = "en"

    /** Codes the app ships a table for. */
    val supported = listOf(ZH, EN)

    @Volatile private var application: Context? = null
    /** The stored preference; `SYSTEM` means follow the system locale. */
    @Volatile var preference: String = SYSTEM
        private set
    /** The language currently in use (`zh` or `en`). */
    @Volatile var current: String = ZH
        private set
    /** Bumped on every language change so non-Compose callers can cache-bust. */
    @Volatile var version: Int = 0
        private set

    private val tables = ConcurrentHashMap<String, Map<String, String>>()

    /**
     * Load the preference and the bundled tables. Safe to call repeatedly and
     * from services that start before the Activity.
     */
    @Synchronized
    fun init(context: Context) {
        val app = context.applicationContext
        application = app
        val pref = runCatching {
            app.getSharedPreferences("pig", Context.MODE_PRIVATE)
                .getString("lang", SYSTEM) ?: SYSTEM
        }.getOrDefault(SYSTEM)
        apply(pref)
    }

    /** Map a stored/system tag onto a bundled language code. */
    fun normalize(tag: String): String = when {
        tag.startsWith("zh") -> ZH
        tag.startsWith("en") -> EN
        else -> ""
    }

    /** The language a device locale maps to; unsupported locales get English. */
    fun systemLang(locale: Locale = Locale.getDefault()): String =
        if (locale.language == "zh") ZH else EN

    /** The effective language for a stored preference. */
    fun resolve(pref: String, locale: Locale = Locale.getDefault()): String =
        normalize(pref).ifBlank { systemLang(locale) }

    /** Persist `pref` (`SYSTEM`, `zh` or `en`) and switch immediately. */
    fun setPreference(context: Context, pref: String) {
        val app = context.applicationContext
        application = app
        runCatching {
            app.getSharedPreferences("pig", Context.MODE_PRIVATE).edit()
                .putString("lang", normalize(pref))
                .apply()
        }
        apply(normalize(pref))
        version++
    }

    @Synchronized
    private fun apply(pref: String) {
        val ctx = application ?: return
        preference = pref
        val lang = resolve(pref)
        current = lang
        tableFor(ctx, lang)
        version++
    }

    private fun tableFor(context: Context, lang: String): Map<String, String> {
        tables[lang]?.let { return it }
        val table = runCatching {
            context.assets.open("i18n/$lang.json").bufferedReader().use { reader ->
                parseFlat(reader.readText())
            }
        }.getOrElse { e ->
            Log.w("PigI18n", "i18n table $lang missing: ${e.message}")
            emptyMap()
        }
        tables[lang] = table
        return table
    }

    /** Flatten the nested `{ "header": { "online": "在线" } }` shape. */
    fun parseFlat(text: String): Map<String, String> {
        val json = runCatching { JSONObject(text) }.getOrNull() ?: return emptyMap()
        val out = HashMap<String, String>()
        fun walk(prefix: String, obj: JSONObject) {
            val keys = obj.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val value = obj.opt(key)
                if (value is JSONObject) {
                    walk(if (prefix.isEmpty()) key else "$prefix.$key", value)
                } else if (value is String) {
                    out[if (prefix.isEmpty()) key else "$prefix.$key"] = value
                }
            }
        }
        walk("", json)
        return out
    }

    /** Look up [key] for the current language, honouring a pack override. */
    fun t(
        key: String,
        fallback: String,
        overrides: Map<String, String>? = null,
    ): String = t(current, key, fallback, overrides)

    /** Look up [key] for an explicit language (Compose passes [LocalLang]). */
    fun t(
        lang: String,
        key: String,
        fallback: String,
        overrides: Map<String, String>? = null,
    ): String {
        overrides?.get(key)?.let { return it }
        val ctx = application
        if (ctx != null) {
            tableFor(ctx, lang)[key]?.let { return it }
        }
        return fallback
    }

    /** Look up [key] honouring the active pack's strings. */
    fun t(key: String, fallback: String, pack: UiStrings?): String =
        t(current, key, fallback, pack?.values)

    /**
     * Look up [key] with a pack override, but only when the pack was written for
     * the active language. A Chinese pack must not relabel an English UI.
     */
    fun t(key: String, fallback: String, pack: UiPack?): String =
        t(current, key, fallback, pack?.takeIf { it.languageMatches(current) }?.strings?.values)
}
