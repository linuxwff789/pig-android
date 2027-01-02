package com.linuxwff.pigapp.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Calm static indicator dot with a soft translucent halo (no spinning rotation).
 */
@Composable
fun ThinkingOrb(
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 18.dp,
    active: Boolean = true,
    dotCount: Int = if (size >= 36.dp) 32 else 18,
) {
    Canvas(modifier.size(size)) {
        val core = (this.size.minDimension * 0.24f).coerceAtLeast(2.5f)
        if (active) {
            drawCircle(
                color = color.copy(alpha = 0.22f),
                radius = core * 1.85f,
                center = center,
            )
        }
        drawCircle(
            color = color.copy(alpha = if (active) 0.92f else 0.55f),
            radius = core,
            center = center,
        )
    }
}

/**
 * Calm container wrapper with a subtle static highlight border when [active]
 * (no rotating beam animation).
 */
@Composable
fun BorderBeam(
    active: Boolean,
    cornerRadius: Dp,
    modifier: Modifier = Modifier,
    primaryColor: Color = MaterialTheme.colorScheme.primary,
    secondaryColor: Color = MaterialTheme.colorScheme.tertiary,
    content: @Composable BoxScope.() -> Unit,
) {
    val alpha by animateFloatAsState(
        targetValue = if (active) 1f else 0f,
        animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
        label = "beamFade",
    )
    Box(
        modifier = modifier.drawWithContent {
            drawContent()
            if (alpha > 0.01f) {
                val cr = CornerRadius(cornerRadius.toPx(), cornerRadius.toPx())
                val stroke = 1.25.dp.toPx()
                val inset = stroke / 2f
                drawRoundRect(
                    color = primaryColor.copy(alpha = 0.42f * alpha),
                    topLeft = Offset(inset, inset),
                    size = Size(
                        (size.width - stroke).coerceAtLeast(0f),
                        (size.height - stroke).coerceAtLeast(0f),
                    ),
                    cornerRadius = cr,
                    style = Stroke(width = stroke),
                )
            }
        },
        content = content,
    )
}

/**
 * Status dot with smooth color glide and subtle breathing halo while busy.
 * Mounts zero tickers when idle.
 */
@Composable
fun BreathingStatusDot(
    connected: Boolean,
    busy: Boolean = false,
    error: Boolean = false,
    size: Dp = 7.dp,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val reduced = isReducedMotion()
    val targetColor = when {
        error -> scheme.error
        busy -> scheme.primary
        connected -> scheme.tertiary
        else -> scheme.onSurfaceVariant.copy(alpha = 0.45f)
    }
    val dotColor by animateColorAsState(targetColor, tween(240), label = "dotColor")
    val pulse = if (busy && !reduced) {
        val transition = rememberInfiniteTransition(label = "statusPulse")
        val value by transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1400, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "ring",
        )
        value
    } else {
        0f
    }

    Canvas(modifier.size(size * 1.9f)) {
        val coreRadius = size.toPx() / 2f
        if (busy && !reduced) {
            val haloRadius = coreRadius * (1.0f + pulse * 1.25f)
            val haloAlpha = (1f - pulse) * 0.45f
            drawCircle(
                color = dotColor.copy(alpha = haloAlpha),
                radius = haloRadius,
                center = center,
            )
        } else if (connected && !error) {
            drawCircle(
                color = dotColor.copy(alpha = 0.22f),
                radius = coreRadius * 1.55f,
                center = center,
            )
        }
        drawCircle(
            color = dotColor,
            radius = coreRadius,
            center = center,
        )
    }
}
