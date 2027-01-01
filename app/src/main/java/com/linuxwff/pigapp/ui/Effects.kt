package com.linuxwff.pigapp.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 3D dotted particle orb indicator (pure Compose Canvas, zero shader cost).
 *
 * Points are distributed on a Fibonacci sphere and rotated in 3D space; near
 * dots render slightly larger and brighter while far dots recede, giving an
 * organic sense of depth for thinking / working states.
 */
@Composable
fun ThinkingOrb(
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 18.dp,
    active: Boolean = true,
    dotCount: Int = if (size >= 36.dp) 32 else 18,
) {
    val reduced = isReducedMotion()
    val phase = if (active && !reduced) {
        val transition = rememberInfiniteTransition(label = "thinkingOrb")
        val value by transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 3600, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "orbPhase",
        )
        value
    } else {
        0.18f
    }

    Canvas(modifier.size(size)) {
        val r = this.size.minDimension * 0.41f
        val baseDot = (this.size.minDimension * if (dotCount > 24) 0.055f else 0.085f)
            .coerceAtLeast(1.1f)
        val golden = PI * (3.0 - sqrt(5.0))
        val rotY = phase * 2.0 * PI
        val rotX = sin(rotY * 0.5) * 0.45 + 0.35
        val cosY = cos(rotY)
        val sinY = sin(rotY)
        val cosX = cos(rotX)
        val sinX = sin(rotX)

        for (i in 0 until dotCount) {
            val y0 = 1.0 - (i.toDouble() / (dotCount - 1).coerceAtLeast(1)) * 2.0
            val ring = sqrt((1.0 - y0 * y0).coerceAtLeast(0.0))
            val theta = golden * i
            val x0 = cos(theta) * ring
            val z0 = sin(theta) * ring

            // Rotate around Y then X.
            val x1 = x0 * cosY + z0 * sinY
            val z1 = -x0 * sinY + z0 * cosY
            val y2 = y0 * cosX - z1 * sinX
            val z2 = y0 * sinX + z1 * cosX

            // Depth cue: z2 in [-1, 1] -> [0, 1].
            val depth = ((z2 + 1.0) * 0.5).toFloat().coerceIn(0f, 1f)
            val pulse = 1f + 0.07f * sin((phase * 2.0 * PI + acos(y0.coerceIn(-1.0, 1.0)))).toFloat()
            val px = center.x + (x1 * r * pulse).toFloat()
            val py = center.y + (y2 * r * pulse).toFloat()
            val dotRadius = baseDot * (0.55f + depth * 0.72f)
            val alpha = 0.16f + depth * depth * 0.84f
            drawCircle(
                color = color.copy(alpha = alpha),
                radius = dotRadius,
                center = Offset(px, py),
            )
        }
    }
}

/**
 * Luminous rotating border beam around a rounded container (such as the floating
 * composer while the agent is actively streaming or executing tools).
 *
 * Smoothly fades in over 600ms when [active] turns true and fades out over
 * 500ms when done; when fully faded out no infinite ticker runs.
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
    val reduced = isReducedMotion()
    val alpha by animateFloatAsState(
        targetValue = if (active) 1f else 0f,
        animationSpec = tween(
            durationMillis = if (reduced) 0 else if (active) 600 else 500,
            easing = FastOutSlowInEasing,
        ),
        label = "beamFade",
    )
    val running = (active || alpha > 0.01f) && !reduced
    val angle = if (running) {
        val transition = rememberInfiniteTransition(label = "borderBeam")
        val value by transition.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 2400, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "beamAngle",
        )
        value
    } else {
        45f
    }

    val surfaces = LocalPigSurfaces.current
    val tipColor = if (surfaces.isDark) Color.White else primaryColor

    Box(
        modifier = modifier.drawWithContent {
            drawContent()
            if (alpha > 0.005f) {
                val cr = CornerRadius(cornerRadius.toPx(), cornerRadius.toPx())
                val beamBrush = Brush.sweepGradient(
                    0.00f to Color.Transparent,
                    0.58f to Color.Transparent,
                    0.74f to secondaryColor.copy(alpha = 0.36f * alpha),
                    0.88f to primaryColor.copy(alpha = 0.85f * alpha),
                    0.95f to tipColor.copy(alpha = 0.92f * alpha),
                    1.00f to Color.Transparent,
                    center = center,
                )
                rotate(degrees = angle, pivot = center) {
                    val haloStroke = 3.8.dp.toPx()
                    val insetHalo = haloStroke / 2f
                    drawRoundRect(
                        brush = beamBrush,
                        topLeft = Offset(insetHalo, insetHalo),
                        size = Size(
                            (size.width - haloStroke).coerceAtLeast(0f),
                            (size.height - haloStroke).coerceAtLeast(0f),
                        ),
                        cornerRadius = cr,
                        alpha = 0.28f,
                        style = Stroke(width = haloStroke),
                    )
                    val crispStroke = 1.5.dp.toPx()
                    val inset = crispStroke / 2f
                    drawRoundRect(
                        brush = beamBrush,
                        topLeft = Offset(inset, inset),
                        size = Size(
                            (size.width - crispStroke).coerceAtLeast(0f),
                            (size.height - crispStroke).coerceAtLeast(0f),
                        ),
                        cornerRadius = cr,
                        style = Stroke(width = crispStroke),
                    )
                }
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
