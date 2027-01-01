package com.linuxwff.pigapp.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Glass surface tiers modeled after mist-glass layered elevation. */
enum class GlassTier {
    /** Floating top pills and floating composer bar over scrollable content. */
    Chrome,

    /** Drawers, dialogs, and overlays. */
    Sheet,

    /** Settings sections, welcome suggestion tiles, and expanded cards. */
    Card,

    /** Compact status/model/context capsules. */
    Pill,
}

@Immutable
data class PigSurfaceTokens(
    val isDark: Boolean,
    val backdropTop: Color,
    val backdropBottom: Color,
    val glowPrimary: Color,
    val glowSecondary: Color,
    val userBubble: Color,
    val userBubbleBorder: Color,
    val chromeFill: Color,
    val sheetFill: Color,
    val cardFill: Color,
    val pillFill: Color,
    val hairline: Color,
    val rimHighlight: Color,
    val coolShadow: Color,
) {
    fun fillFor(tier: GlassTier): Color = when (tier) {
        GlassTier.Chrome -> chromeFill
        GlassTier.Sheet -> sheetFill
        GlassTier.Card -> cardFill
        GlassTier.Pill -> pillFill
    }

    companion object {
        fun derive(
            background: Color,
            surface: Color,
            surfaceVariant: Color,
            primary: Color,
            tertiary: Color,
            outline: Color,
        ): PigSurfaceTokens {
            val dark = background.luminance() <= 0.5f
            return if (dark) {
                val top = primary.copy(alpha = 0.055f).compositeOver(background)
                val bottom = Color(0xFF0A0C12).copy(alpha = 0.22f).compositeOver(background)
                PigSurfaceTokens(
                    isDark = true,
                    backdropTop = top,
                    backdropBottom = bottom,
                    glowPrimary = primary.copy(alpha = 0.16f),
                    glowSecondary = tertiary.copy(alpha = 0.12f),
                    userBubble = primary.copy(alpha = 0.16f).compositeOver(surfaceVariant),
                    userBubbleBorder = primary.copy(alpha = 0.24f),
                    chromeFill = surface.copy(alpha = 0.88f),
                    sheetFill = surface.copy(alpha = 0.96f),
                    cardFill = surface.copy(alpha = 0.78f),
                    pillFill = surfaceVariant.copy(alpha = 0.72f),
                    hairline = Color.White.copy(alpha = 0.09f),
                    rimHighlight = Color.White.copy(alpha = 0.16f),
                    coolShadow = Color(0xFF03060D),
                )
            } else {
                val top = primary.copy(alpha = 0.065f).compositeOver(background)
                val bottom = background
                PigSurfaceTokens(
                    isDark = false,
                    backdropTop = top,
                    backdropBottom = bottom,
                    glowPrimary = primary.copy(alpha = 0.14f),
                    glowSecondary = tertiary.copy(alpha = 0.11f),
                    userBubble = primary.copy(alpha = 0.14f).compositeOver(surface),
                    userBubbleBorder = primary.copy(alpha = 0.18f),
                    chromeFill = surface.copy(alpha = 0.86f),
                    sheetFill = surface.copy(alpha = 0.96f),
                    cardFill = surface.copy(alpha = 0.78f),
                    pillFill = surface.copy(alpha = 0.72f),
                    hairline = outline.copy(alpha = 0.45f),
                    rimHighlight = Color.White.copy(alpha = 0.82f),
                    coolShadow = Color(0xFF0B152D),
                )
            }
        }
    }
}

val LocalPigSurfaces = staticCompositionLocalOf {
    PigSurfaceTokens.derive(
        background = Color(0xFF1C1F28),
        surface = Color(0xFF232730),
        surfaceVariant = Color(0xFF2D323C),
        primary = Color(0xFF97B1F0),
        tertiary = Color(0xFFBEAEDE),
        outline = Color(0xFF343841),
    )
}

/**
 * Full-screen atmospheric backdrop: soft vertical slate/mist gradient plus
 * two wide low-chroma corner glows so glass surfaces feel genuinely translucent.
 *
 * When [busy] is true (and reduced motion is off), the top-right accent glow
 * breathes gently on a 2.4s rhythm. At rest no ticker is mounted.
 */
@Composable
fun PigBackdrop(
    busy: Boolean = false,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    val surfaces = LocalPigSurfaces.current
    val reduced = isReducedMotion()
    val top by animateColorAsState(surfaces.backdropTop, tween(360), label = "bgTop")
    val bottom by animateColorAsState(surfaces.backdropBottom, tween(360), label = "bgBottom")
    val glowPrimary by animateColorAsState(surfaces.glowPrimary, tween(360), label = "glowPrimary")
    val glowSecondary by animateColorAsState(surfaces.glowSecondary, tween(360), label = "glowSecondary")

    val breath = if (busy && !reduced) {
        val transition = rememberInfiniteTransition(label = "backdropBreath")
        val value by transition.animateFloat(
            initialValue = 1f,
            targetValue = 1.38f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 2400, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "glowGain",
        )
        value
    } else {
        1f
    }

    Box(modifier.fillMaxSize()) {
        Canvas(Modifier.fillMaxSize()) {
            drawRect(
                brush = Brush.verticalGradient(listOf(top, bottom)),
            )
            val radiusPrimary = size.minDimension * 0.92f
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        glowPrimary.copy(alpha = (glowPrimary.alpha * breath).coerceAtMost(0.32f)),
                        Color.Transparent,
                    ),
                    center = Offset(size.width * 0.92f, size.height * 0.06f),
                    radius = radiusPrimary,
                ),
                radius = radiusPrimary,
                center = Offset(size.width * 0.92f, size.height * 0.06f),
            )
            val radiusSecondary = size.minDimension * 0.85f
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(glowSecondary, Color.Transparent),
                    center = Offset(size.width * 0.08f, size.height * 0.88f),
                    radius = radiusSecondary,
                ),
                radius = radiusSecondary,
                center = Offset(size.width * 0.08f, size.height * 0.88f),
            )
        }
        CompositionLocalProvider(
            LocalContentColor provides MaterialTheme.colorScheme.onBackground,
        ) {
            content()
        }
    }
}

/**
 * Layered mist-glass container: translucent fill + 0.5dp hairline + top-edge
 * specular rim highlight + cool shadow.
 */
@Composable
fun GlassSurface(
    tier: GlassTier,
    shape: Shape,
    modifier: Modifier = Modifier,
    elevation: Dp = when (tier) {
        GlassTier.Chrome -> 6.dp
        GlassTier.Sheet -> 12.dp
        GlassTier.Card -> 0.dp
        GlassTier.Pill -> 2.dp
    },
    fillOverride: Color? = null,
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
    borderColor: Color? = null,
    borderWidth: Dp = 0.75.dp,
    onClick: (() -> Unit)? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val surfaces = LocalPigSurfaces.current
    val fill = fillOverride ?: surfaces.fillFor(tier)
    val hairline = borderColor ?: surfaces.hairline
    val rim = surfaces.rimHighlight

    val pressMod = if (onClick != null) Modifier.pigPressable(onClick = onClick) else Modifier
    val shadowMod = if (elevation > 0.dp) {
        Modifier.shadow(
            elevation = elevation,
            shape = shape,
            ambientColor = surfaces.coolShadow.copy(alpha = if (surfaces.isDark) 0.45f else 0.16f),
            spotColor = surfaces.coolShadow.copy(alpha = if (surfaces.isDark) 0.55f else 0.18f),
        )
    } else {
        Modifier
    }

    Box(
        modifier = modifier
            .then(pressMod)
            .then(shadowMod)
            .clip(shape)
            .background(fill, shape)
            .drawWithContent {
                drawContent()
                // Subtle top-lit specular sheen fading down 36% of the surface.
                drawRect(
                    brush = Brush.verticalGradient(
                        0.0f to rim.copy(alpha = rim.alpha * 0.45f),
                        0.36f to Color.Transparent,
                    ),
                )
            }
            .border(borderWidth, hairline, shape),
    ) {
        CompositionLocalProvider(LocalContentColor provides contentColor) {
            content()
        }
    }
}

/**
 * Soft progressive fade band under the floating header or above the floating composer,
 * so scrolled transcript content melts cleanly into the chrome.
 */
@Composable
fun ScrollEdgeVeil(
    fromTop: Boolean,
    intensity: Float,
    modifier: Modifier = Modifier,
    height: Dp = 20.dp,
) {
    if (intensity <= 0.01f) return
    val surfaces = LocalPigSurfaces.current
    val edge = (if (fromTop) surfaces.backdropTop else surfaces.backdropBottom)
        .copy(alpha = (0.92f * intensity).coerceIn(0f, 0.92f))
    val colors = if (fromTop) listOf(edge, Color.Transparent) else listOf(Color.Transparent, edge)
    Box(
        modifier
            .fillMaxWidth()
            .height(height)
            .background(Brush.verticalGradient(colors)),
    )
}
