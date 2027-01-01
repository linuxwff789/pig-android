package com.linuxwff.pigapp.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Text/icon color for anything painted with the bright brand gradient. */
val BrandInk = Color(0xFF0A0C12)

/** Subtle tonal mist-glass brand brush — calm, never harsh neon. */
@Composable
fun brandBrush(alpha: Float = 1f): Brush {
    val primary = MaterialTheme.colorScheme.primary
    val surfaces = LocalPigSurfaces.current
    val end = remember(primary, surfaces.isDark) {
        val blend = if (surfaces.isDark) Color(0xFFBEAEDE) else Color(0xFF6B578F)
        blend.copy(alpha = 0.38f).compositeOver(primary)
    }
    return remember(primary, end, alpha) {
        Brush.linearGradient(
            listOf(
                primary.copy(alpha = alpha),
                end.copy(alpha = alpha),
            ),
        )
    }
}

/** The pig badge: calm tonal glass disc with soft specular rim. */
@Composable
fun BrandAvatar(size: Dp = 34.dp, emoji: String? = null, shadow: Boolean = true) {
    val glyph = emoji ?: packText("brand.emoji", "🐷")
    val shape = CircleShape
    val surfaces = LocalPigSurfaces.current
    val primary = MaterialTheme.colorScheme.primary
    var modifier = Modifier.size(size)
    if (shadow) {
        modifier = modifier.shadow(
            elevation = (size * 0.22f).coerceAtMost(8.dp),
            shape = shape,
            ambientColor = primary.copy(alpha = 0.45f),
            spotColor = surfaces.coolShadow.copy(alpha = 0.45f),
        )
    }
    Box(
        modifier
            .clip(shape)
            .background(brandBrush(if (surfaces.isDark) 0.88f else 0.94f), shape)
            .border(0.75.dp, surfaces.rimHighlight.copy(alpha = 0.55f), shape),
        contentAlignment = Alignment.Center,
    ) {
        Text(glyph, fontSize = (size.value * 0.52f).sp)
    }
}

@Composable
fun ConnectionDot(connected: Boolean, size: Dp = 7.dp) {
    BreathingStatusDot(connected = connected, busy = false, size = size)
}

/** Pill-shaped primary action painted with the calm tonal brand brush and spring press. */
@Composable
fun GradientButton(
    text: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    cornerRadius: Int = 18,
    iconSize: Int = 17,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(cornerRadius.dp)
    val surfaces = LocalPigSurfaces.current
    val brush: Brush = if (enabled) {
        brandBrush()
    } else {
        SolidColor(MaterialTheme.colorScheme.surfaceVariant)
    }
    val ink = if (enabled) {
        MaterialTheme.colorScheme.onPrimary
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    Row(
        modifier
            .pigPressable(enabled = enabled, onClick = onClick)
            .clip(shape)
            .background(brush, shape)
            .border(0.75.dp, surfaces.rimHighlight.copy(alpha = if (enabled) 0.35f else 0.1f), shape)
            .padding(horizontal = 16.dp, vertical = 11.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        icon?.let {
            Icon(it, contentDescription = null, modifier = Modifier.size(iconSize.dp), tint = ink)
            Spacer(Modifier.width(7.dp))
        }
        Text(
            text,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = ink,
        )
    }
}

/** Small mist-glass capsule used for model / session / connection chips. */
@Composable
fun InfoPill(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    onClick: (() -> Unit)? = null,
) {
    val shape = CircleShape
    val surfaces = LocalPigSurfaces.current
    val press = if (onClick != null) Modifier.pigPressable(onClick = onClick) else Modifier
    Row(
        modifier
            .then(press)
            .clip(shape)
            .background(surfaces.pillFill, shape)
            .border(0.75.dp, surfaces.hairline, shape)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelSmall,
            color = color,
            maxLines = 1,
        )
    }
}
