package com.linuxwff.pigapp.ui

import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.linuxwff.pigapp.I18n
import com.linuxwff.pigapp.UiPack
import java.io.File

/** The effective pack, so any component can read strings/components/extra tokens. */
val LocalUiPack = staticCompositionLocalOf { UiPack() }

/**
 * The language code in use (`zh` / `en`). Reading this local in a composable
 * subscribes it to language changes, which is what [packText] relies on.
 */
val LocalLang = staticCompositionLocalOf { I18n.ZH }

/**
 * Resolved fonts, keyed by file path.
 *
 * `FontFamily(Font(file))` used to be rebuilt on every call and `File.isFile`
 * is a stat() syscall; a scrolling transcript calls this twenty-odd times a
 * frame. A font is immutable once loaded, so a process-wide map is safe.
 */
private val fontFamilies = HashMap<String, FontFamily>()

/** Resolve a built-in family name or a materialized `assets/...` font file. */
fun packFontFamily(pack: UiPack, name: String): FontFamily {
    val key = name.trim()
    if (key.isNotBlank()) {
        val path = pack.fontFiles[key]
            ?: pack.fontFiles["assets/$key"]
            ?: pack.fontFiles[key.removePrefix("assets/")]
        if (path != null) {
            synchronized(fontFamilies) { fontFamilies[path] }?.let { return it }
            val file = File(path)
            if (file.isFile) {
                runCatching { FontFamily(Font(file)) }.getOrNull()?.let { family ->
                    synchronized(fontFamilies) { fontFamilies[path] = family }
                    return family
                }
            }
        }
    }
    return when (key.lowercase()) {
        "serif" -> FontFamily.Serif
        "mono", "monospace", "code" -> FontFamily.Monospace
        "cursive" -> FontFamily.Cursive
        else -> FontFamily.SansSerif
    }
}

private fun fontWeight(value: Int): FontWeight = FontWeight(value.coerceIn(100, 900))

private fun pigTypography(pack: UiPack): Typography {
    val types = pack.types
    val bodyFamily = packFontFamily(pack, types.fontFamily)
    val headingFamily = packFontFamily(
        pack,
        types.headingFontFamily.ifBlank { types.fontFamily },
    )
    val labelFamily = packFontFamily(pack, types.labelFontFamily)
    fun style(
        size: Int,
        weight: FontWeight? = null,
        lineHeight: Float = types.lineHeight,
        family: FontFamily = bodyFamily,
        spacing: Float = types.letterSpacing,
    ): TextStyle = TextStyle(
        fontFamily = family,
        fontSize = size.sp,
        lineHeight = (size * lineHeight).sp,
        fontWeight = weight,
        letterSpacing = spacing.sp,
    )

    return Typography(
        headlineLarge = style(types.h1, fontWeight(types.headingWeight), 1.25f, headingFamily),
        headlineMedium = style(types.h2, fontWeight(types.headingWeight), 1.25f, headingFamily),
        headlineSmall = style(types.h3, fontWeight(types.headingWeight), 1.3f, headingFamily),
        titleLarge = style(types.h4, fontWeight(types.headingWeight), 1.3f, headingFamily),
        titleMedium = style(types.h5, fontWeight(types.headingWeight), 1.3f, headingFamily),
        titleSmall = style(types.h6, fontWeight(types.headingWeight), 1.3f, headingFamily),
        bodyLarge = style(types.body, fontWeight(types.bodyWeight)),
        bodyMedium = style((types.body - 1).coerceAtLeast(8), fontWeight(types.bodyWeight)),
        bodySmall = style((types.body - 3).coerceAtLeast(8), fontWeight(types.bodyWeight)),
        labelLarge = style((types.body - 1).coerceAtLeast(8), fontWeight(types.labelWeight), family = labelFamily),
        labelMedium = style(
            (types.label + 1).coerceAtLeast(8),
            fontWeight(types.labelWeight),
            1.35f,
            labelFamily,
        ),
        labelSmall = style(
            types.label,
            fontWeight(types.labelWeight),
            1.4f,
            labelFamily,
        ),
    )
}

/** Theme comes from the hot-reloaded UI pack; defaults match Mist Glass. */
@Composable
fun PigTheme(
    pack: UiPack,
    lang: String = I18n.current,
    content: @Composable () -> Unit,
) {
    val t = pack.theme
    val isLight = t.background.luminance() > 0.5f
    val onPrimary = t.onPrimary
        ?: if (t.primary.luminance() > 0.55f) Color(0xFF121C34) else Color.White
    val onSecondary = t.onSecondary
        ?: if (t.secondary.luminance() > 0.55f) Color(0xFF1A1610) else Color.White
    val onAccent = t.onAccent
        ?: if (t.accent.luminance() > 0.55f) Color(0xFF0A1D15) else Color.White
    val resolvedOutline = t.outline ?: t.textMuted.copy(alpha = if (isLight) 0.35f else 0.4f)
    val resolvedOutlineVariant = t.outlineVariant ?: t.textMuted.copy(alpha = 0.18f)
    val surfaces = remember(t.background, t.surface, t.surfaceVariant, t.primary, t.accent, resolvedOutline) {
        PigSurfaceTokens.derive(
            background = t.background,
            surface = t.surface,
            surfaceVariant = t.surfaceVariant,
            primary = t.primary,
            tertiary = t.accent,
            outline = resolvedOutline,
        )
    }
    val colorScheme = if (isLight) {
        lightColorScheme(
            primary = t.primary,
            onPrimary = onPrimary,
            primaryContainer = t.primary.copy(alpha = 0.16f).compositeOver(t.background),
            onPrimaryContainer = t.text,
            secondary = t.secondary,
            onSecondary = onSecondary,
            secondaryContainer = t.secondary.copy(alpha = 0.14f).compositeOver(t.background),
            onSecondaryContainer = t.text,
            tertiary = t.accent,
            onTertiary = onAccent,
            tertiaryContainer = t.accent.copy(alpha = 0.14f).compositeOver(t.background),
            onTertiaryContainer = t.text,
            background = t.background,
            onBackground = t.text,
            surface = t.surface,
            onSurface = t.text,
            surfaceVariant = t.surfaceVariant,
            onSurfaceVariant = t.textMuted,
            surfaceContainer = t.surface,
            surfaceContainerHigh = t.surfaceVariant,
            surfaceContainerHighest = t.surfaceVariant,
            surfaceBright = t.surface,
            surfaceDim = t.background,
            outline = resolvedOutline,
            outlineVariant = resolvedOutlineVariant,
            error = t.danger,
            errorContainer = t.danger.copy(alpha = 0.14f).compositeOver(t.background),
            onErrorContainer = t.text,
            scrim = t.scrim,
        )
    } else {
        darkColorScheme(
            primary = t.primary,
            onPrimary = onPrimary,
            primaryContainer = t.primary.copy(alpha = 0.22f).compositeOver(t.background),
            onPrimaryContainer = t.text,
            secondary = t.secondary,
            onSecondary = onSecondary,
            secondaryContainer = t.secondary.copy(alpha = 0.18f).compositeOver(t.background),
            onSecondaryContainer = t.text,
            tertiary = t.accent,
            onTertiary = onAccent,
            tertiaryContainer = t.accent.copy(alpha = 0.18f).compositeOver(t.background),
            onTertiaryContainer = t.text,
            background = t.background,
            onBackground = t.text,
            surface = t.surface,
            onSurface = t.text,
            surfaceVariant = t.surfaceVariant,
            onSurfaceVariant = t.textMuted,
            surfaceContainer = t.surface,
            surfaceContainerHigh = t.surfaceVariant,
            surfaceContainerHighest = t.surfaceVariant,
            surfaceBright = t.surfaceVariant,
            surfaceDim = t.background,
            outline = resolvedOutline,
            outlineVariant = resolvedOutlineVariant,
            error = t.danger,
            errorContainer = t.danger.copy(alpha = 0.16f).compositeOver(t.background),
            onErrorContainer = t.text,
            scrim = t.scrim,
        )
    }
    CompositionLocalProvider(
        LocalUiPack provides pack,
        LocalLang provides lang,
        LocalPigSurfaces provides surfaces,
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = pigTypography(pack),
        ) {
            CompositionLocalProvider(LocalContentColor provides colorScheme.onBackground) {
                content()
            }
        }
    }
}
