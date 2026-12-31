package com.linuxwff.pigapp.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * Agent recommendation with a confidence meter and two actions, modelled after
 * Beautiful UI's recommendation card.
 *
 * Used where the transcript has a single obvious next step (a plan waiting to
 * run, a retry after a failure, a webdav restore confirmation).
 */
@Composable
fun RecommendationCard(
    title: String,
    /** Secondary line, e.g. "从 Cone King 补货华夫筒，交期 7 天". */
    detail: String = "",
    /** 0..1 confidence shown by the meter; NaN hides the meter. */
    confidence: Float = Float.NaN,
    /** Label for the meter, e.g. "置信度 · 库存与历史销量". */
    meterLabel: String = "",
    acceptLabel: String = "",
    skipLabel: String = "",
    onAccept: (() -> Unit)? = null,
    onSkip: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val theme = packTheme()
    val radius = (theme.cardRadius ?: theme.cornerRadius).coerceAtLeast(10)
    Surface(
        color = scheme.surface,
        shape = RoundedCornerShape(radius.dp),
        border = BorderStroke(1.dp, scheme.outline.copy(alpha = 0.9f)),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(12.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Medium),
                color = scheme.onSurface,
                modifier = Modifier.fillMaxWidth(),
            )
            if (detail.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Box(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(scheme.surfaceVariant.copy(alpha = 0.55f))
                        .border(1.dp, scheme.outline.copy(alpha = 0.8f), RoundedCornerShape(8.dp))
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                ) {
                    Text(
                        detail,
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (!confidence.isNaN()) {
                val animated by animateFloatAsState(
                    targetValue = confidence.coerceIn(0f, 1f),
                    animationSpec = tween(durationMillis = 600, easing = FastOutSlowInEasing),
                    label = "recommendationConfidence",
                )
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth()) {
                    Text(
                        meterLabel.ifBlank { packText("rec.confidence", "置信度") },
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        "${(animated * 100).toInt()}%",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (animated >= 0.7f) scheme.tertiary else scheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(5.dp))
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(CircleShape)
                        .background(scheme.surfaceVariant),
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth(animated)
                            .height(4.dp)
                            .clip(CircleShape)
                            .background(
                                Brush.horizontalGradient(
                                    listOf(scheme.primary, scheme.tertiary),
                                ),
                            ),
                    )
                }
            }
            if (onAccept != null || onSkip != null) {
                Spacer(Modifier.height(10.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (onAccept == null && onSkip != null) {
                        Button(onClick = onSkip) {
                            ButtonText(
                                skipLabel.ifBlank { packText("rec.skip", "暂不") },
                                color = scheme.onPrimary,
                            )
                        }
                    } else if (onSkip != null) {
                        TextButton(onClick = onSkip) {
                            ButtonText(skipLabel.ifBlank { packText("rec.skip", "暂不") })
                        }
                        Spacer(Modifier.width(6.dp))
                    }
                    if (onAccept != null) {
                        Button(onClick = onAccept) {
                            ButtonText(
                                acceptLabel.ifBlank { packText("rec.accept", "采纳") },
                                color = scheme.onPrimary,
                            )
                        }
                    }
                }
            }
        }
    }
}
