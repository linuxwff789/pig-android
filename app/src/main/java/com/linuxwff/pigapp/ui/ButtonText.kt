package com.linuxwff.pigapp.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp

/**
 * A label for buttons and chips that has to fit on one line.
 *
 * English labels are longer than the Chinese ones the layout was measured
 * against, and a button with no room wraps its text into a narrow, multi-line
 * column that breaks the row it sits in. Instead of trusting the translation
 * to be short, this shrinks the font a point at a time until the text fits
 * (down to [minSize]), then falls back to an ellipsis. Nothing moves around.
 */
@Composable
fun ButtonText(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    style: TextStyle = LocalTextStyle.current,
    minSize: Float = 9f,
) {
    var shrink by remember(text, style) { mutableStateOf(0f) }
    val size = (style.fontSize.value - shrink).coerceAtLeast(minSize)
    Box(modifier) {
        Text(
            text = text,
            color = color,
            style = style.copy(fontSize = size.sp),
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            onTextLayout = { result ->
                if (result.hasVisualOverflow && size > minSize) {
                    shrink += 1f
                }
            },
        )
    }
}
