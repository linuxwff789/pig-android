package com.linuxwff.pigapp.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.cos
import kotlin.math.sin

/**
 * Eight-ray working spinner, modelled after affectUI's ThinkingLoader.
 *
 * A highlight travels clockwise around the ring; the rays behind it fade out,
 * so the eye reads motion even in a 12 dp icon. Used by the typing pill, the
 * running tool cards and the thinking header so every "still working" surface
 * shares one visual language.
 */
@Composable
fun RaySpinner(
    color: Color,
    modifier: Modifier = Modifier,
    diameter: Dp = 14.dp,
    strokeWidth: Dp = 1.6.dp,
) {
    val transition = rememberInfiniteTransition(label = "raySpinner")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 800, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "phase",
    )
    Canvas(modifier.size(diameter)) {
        val radius = this.size.minDimension / 2f
        val inner = radius * 0.42f
        val outer = radius * 0.92f
        val stroke = strokeWidth.toPx()
        val head = phase * 8f
        for (i in 0 until 8) {
            val angle = Math.toRadians((i * 45).toDouble())
            val dx = sin(angle).toFloat()
            val dy = -cos(angle).toFloat()
            val behind = ((head - i) % 8f + 8f) % 8f
            val alpha = (1f - behind / 8f).coerceIn(0.18f, 1f)
            drawLine(
                color = color.copy(alpha = alpha),
                start = Offset(center.x + dx * inner, center.y + dy * inner),
                end = Offset(center.x + dx * outer, center.y + dy * outer),
                strokeWidth = stroke,
                cap = StrokeCap.Round,
            )
        }
    }
}

/**
 * Text with a soft highlight sweeping across it once every 1.8 s. The gradient
 * replaces the glyph fill, so no second text layer is needed. Falls back to
 * plain [Text] when the caller does not want motion.
 */
@Composable
fun ShimmerText(
    text: String,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
    shimmer: Boolean = true,
    maxLines: Int = 1,
    overflow: TextOverflow = TextOverflow.Ellipsis,
) {
    if (!shimmer || isReducedMotion()) {
        Text(
            text,
            modifier = modifier,
            style = style,
            color = color,
            maxLines = maxLines,
            overflow = overflow,
        )
        return
    }
    val transition = rememberInfiniteTransition(label = "shimmerText")
    val progress by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2400, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "sweep",
    )
    val density = LocalDensity.current
    val travel = with(density) { 360.dp.toPx() }
    val band = with(density) { 88.dp.toPx() }
    val start = -band + progress * (travel + band * 2f)
    val surfaces = LocalPigSurfaces.current
    val highlight = if (surfaces.isDark) {
        Color.White.copy(alpha = 0.94f)
    } else {
        Color.Black.copy(alpha = 0.85f)
    }
    val brush = Brush.linearGradient(
        colors = listOf(color, highlight, color),
        start = Offset(start, 0f),
        end = Offset(start + band, 0f),
    )
    Text(
        text,
        modifier = modifier,
        style = style.copy(brush = brush),
        maxLines = maxLines,
        overflow = overflow,
    )
}
