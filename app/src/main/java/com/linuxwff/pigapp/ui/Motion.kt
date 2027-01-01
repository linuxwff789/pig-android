package com.linuxwff.pigapp.ui

import android.provider.Settings
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/**
 * Unified motion tokens: calm, short, tactile, and zero-cost at rest.
 *
 * - Micro feedback (press, icon swap): 90–160 ms
 * - Structural reveal (expand/collapse cards, thinking, code): 260–280 ms
 * - Spring settle: gentle overshoot on release, crisp landing without bounce spam
 */
object PigMotion {
    const val PressMs = 95
    const val QuickMs = 160
    const val StandardMs = 240
    const val CollapseMs = 280
    const val EmphasizedMs = 340
    const val StaggerMs = 40
    const val StaggerLimit = 8
    const val PressScale = 0.965f

    val pressSpring = spring<Float>(
        dampingRatio = 0.68f,
        stiffness = Spring.StiffnessMediumLow,
    )

    val popSpring = spring<Float>(
        dampingRatio = 0.72f,
        stiffness = Spring.StiffnessMedium,
    )

    val collapseEasing = FastOutSlowInEasing
}

/** True when the user disabled system animations (accessibility / developer option). */
@Composable
fun isReducedMotion(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            ) == 0f
        }.getOrDefault(false)
    }
}

/**
 * Tactile spring press scale with optional light haptic click.
 * Uses an independent interaction source so it layers cleanly with ripples or border states.
 */
@OptIn(ExperimentalFoundationApi::class)
fun Modifier.pigPressable(
    enabled: Boolean = true,
    scale: Float = PigMotion.PressScale,
    haptic: Boolean = true,
    onLongClick: (() -> Unit)? = null,
    onClick: (() -> Unit)? = null,
): Modifier = composed {
    val reduced = isReducedMotion()
    val haptics = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val animScale by animateFloatAsState(
        targetValue = if (pressed && enabled && !reduced) scale else 1f,
        animationSpec = if (pressed) {
            tween(durationMillis = PigMotion.PressMs, easing = FastOutSlowInEasing)
        } else {
            PigMotion.pressSpring
        },
        label = "pressScale",
    )
    val clickModifier = when {
        onLongClick != null && onClick != null -> Modifier.combinedClickable(
            interactionSource = interaction,
            indication = null,
            enabled = enabled,
            onClick = {
                if (haptic) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onClick()
            },
            onLongClick = {
                if (haptic) haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                onLongClick()
            },
        )
        onClick != null -> Modifier.clickable(
            interactionSource = interaction,
            indication = null,
            enabled = enabled,
            onClick = {
                if (haptic) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onClick()
            },
        )
        else -> Modifier
    }
    this
        .graphicsLayer {
            scaleX = animScale
            scaleY = animScale
        }
        .then(clickModifier)
}

/**
 * Staggered rise-and-fade entrance for welcome cards or freshly revealed items.
 */
@Composable
fun StaggeredReveal(
    index: Int,
    modifier: Modifier = Modifier,
    riseDp: Dp = 10.dp,
    content: @Composable () -> Unit,
) {
    val reduced = isReducedMotion()
    var shown by remember { mutableStateOf(reduced) }
    LaunchedEffect(index, reduced) {
        if (reduced) {
            shown = true
        } else {
            val step = index.coerceIn(0, PigMotion.StaggerLimit)
            if (step > 0) delay((step * PigMotion.StaggerMs).toLong())
            shown = true
        }
    }
    val progress by animateFloatAsState(
        targetValue = if (shown) 1f else 0f,
        animationSpec = if (reduced) {
            tween(0)
        } else {
            spring(dampingRatio = 0.82f, stiffness = Spring.StiffnessMediumLow)
        },
        label = "staggerReveal",
    )
    val risePx = with(LocalDensity.current) { riseDp.toPx() }
    Box(
        modifier.graphicsLayer {
            alpha = progress.coerceIn(0f, 1f)
            translationY = (1f - progress) * risePx
        },
    ) {
        content()
    }
}

/**
 * Smooth vertical expand/collapse wrapper for thinking blocks, tool cards, and code fences.
 */
@Composable
fun AnimatedExpand(
    visible: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val reduced = isReducedMotion()
    val duration = if (reduced) 0 else PigMotion.CollapseMs
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = fadeIn(tween(durationMillis = (duration * 0.75f).toInt())) +
            expandVertically(
                animationSpec = tween(durationMillis = duration, easing = PigMotion.collapseEasing),
                expandFrom = Alignment.Top,
            ),
        exit = fadeOut(tween(durationMillis = (duration * 0.6f).toInt())) +
            shrinkVertically(
                animationSpec = tween(durationMillis = duration, easing = PigMotion.collapseEasing),
                shrinkTowards = Alignment.Top,
            ),
    ) {
        content()
    }
}
