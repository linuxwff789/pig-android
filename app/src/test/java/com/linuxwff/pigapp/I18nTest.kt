package com.linuxwff.pigapp

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Locale
import java.util.regex.Pattern

/** The bundled tables are the source of every label: keep them consistent. */
class I18nTest {
    private fun flatten(node: JSONObject, prefix: String = ""): Map<String, String> {
        val out = mutableMapOf<String, String>()
        val keys = node.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val value = node.opt(key)
            val full = if (prefix.isEmpty()) key else "$prefix.$key"
            if (value is JSONObject) {
                out.putAll(flatten(value, full))
            } else if (value is String) {
                out[full] = value
            }
        }
        return out
    }

    private fun table(lang: String): Map<String, String> {
        val roots = listOf(
            File("src/main/assets/i18n/$lang.json"),
            File("app/src/main/assets/i18n/$lang.json"),
        )
        val file = roots.firstOrNull { it.isFile }
            ?: error("i18n/$lang.json not found; cwd=${File(".").canonicalPath}")
        return flatten(JSONObject(file.readText(Charsets.UTF_8)))
    }

    private fun placeholders(text: String): Set<String> {
        val out = mutableSetOf<String>()
        val matcher = Pattern.compile("\\{([A-Za-z0-9_.]+)}").matcher(text)
        while (matcher.find()) matcher.group(0)?.let { out += it }
        return out
    }

    @Test
    fun englishAndChineseHaveTheSameKeys() {
        val zh = table("zh")
        val en = table("en")
        val missing = zh.keys - en.keys
        val extra = en.keys - zh.keys
        assertEquals("missing English keys: $missing", emptySet<String>(), missing)
        assertEquals("keys without a Chinese source: $extra", emptySet<String>(), extra)
    }

    @Test
    fun placeholdersMatch() {
        val zh = table("zh")
        val en = table("en")
        val broken = zh.keys.filter { placeholders(zh.getValue(it)) != placeholders(en[it].orEmpty()) }
        assertEquals("placeholder mismatch: $broken", emptyList<String>(), broken)
    }

    @Test
    fun noEmptyTranslations() {
        val broken = table("en").filterValues { it.isBlank() }.keys
        assertEquals("empty English values: $broken", emptySet<String>(), broken)
    }

    @Test
    fun nestedTablesFlattenIntoDottedKeys() {
        val flat = I18n.parseFlat("""{"header":{"online":"在线"},"title":"Pig"}""")
        assertEquals("在线", flat["header.online"])
        assertEquals("Pig", flat["title"])
    }

    @Test
    fun storedPreferenceMapsOntoABundledLanguage() {
        assertEquals("zh", I18n.normalize("zh"))
        assertEquals("zh", I18n.normalize("zh-CN"))
        assertEquals("en", I18n.normalize("en-US"))
        assertEquals("", I18n.normalize("de"))
        assertEquals("en", I18n.resolve("", Locale.US))
        assertEquals("zh", I18n.resolve("", Locale.SIMPLIFIED_CHINESE))
        assertEquals("en", I18n.resolve("en", Locale.SIMPLIFIED_CHINESE))
        assertEquals("zh", I18n.resolve("zh", Locale.US))
    }

    @Test
    fun aPackOnlyOverridesItsOwnLanguage() {
        val zhPack = UiPack()
        val enPack = UiPack(language = "en")
        val anyPack = UiPack(language = "")
        assertTrue(zhPack.languageMatches("zh"))
        assertFalse(zhPack.languageMatches("en"))
        assertTrue(enPack.languageMatches("en"))
        assertFalse(enPack.languageMatches("zh"))
        assertTrue(anyPack.languageMatches("en"))
        assertTrue(anyPack.languageMatches("zh"))
    }
}
