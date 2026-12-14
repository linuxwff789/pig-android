package com.linuxwff.pigapp.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.SelectableChipColors
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties

/**
 * `AlertDialog` with the pack's `chrome` colours applied. Parameter list matches
 * the Material component so call sites only swap the name.
 */
@Composable
fun PackAlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: @Composable (() -> Unit)? = null,
    icon: @Composable (() -> Unit)? = null,
    title: @Composable (() -> Unit)? = null,
    text: @Composable (() -> Unit)? = null,
    properties: DialogProperties = DialogProperties(),
    shape: Shape? = null,
    containerColor: Color = Color.Unspecified,
) {
    val chrome = LocalUiPack.current.layout.chrome
    AlertDialog(
        onDismissRequest = onDismissRequest,
        confirmButton = confirmButton,
        modifier = modifier.then(
            if (chrome.dialogMaxWidth > 0) {
                Modifier.widthIn(max = chrome.dialogMaxWidth.dp)
            } else {
                Modifier
            },
        ),
        dismissButton = dismissButton,
        icon = icon,
        title = title,
        text = text,
        shape = if (chrome.dialogRadius >= 0) {
            RoundedCornerShape(chrome.dialogRadius.dp)
        } else {
            shape ?: AlertDialogDefaults.shape
        },
        containerColor = if (chrome.dialogSurface.isNotBlank()) {
            packColor(chrome.dialogSurface)
        } else {
            containerColor.takeIf { it != Color.Unspecified } ?: AlertDialogDefaults.containerColor
        },
        iconContentColor = packColor(chrome.dialogTitleColor),
        titleContentColor = packColor(chrome.dialogTitleColor),
        textContentColor = packColor(chrome.dialogTextColor),
        properties = properties,
    )
}

/**
 * A second-level settings page (statistics, logs, backups, packs, extensions).
 *
 * These are browse/manage screens, not yes/no prompts: at the Material
 * `AlertDialog` width their tables and lists sit in a narrow column while the
 * window has room to spare, so this variant fills 94% of the screen and lets
 * the pack limit it with `chrome.dialogMaxWidth` when it wants to.
 */
@Composable
fun PackPageDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: @Composable (() -> Unit)? = null,
    icon: @Composable (() -> Unit)? = null,
    title: @Composable (() -> Unit)? = null,
    text: @Composable (() -> Unit)? = null,
    shape: Shape? = null,
    containerColor: Color = Color.Unspecified,
) {
    PackAlertDialog(
        onDismissRequest = onDismissRequest,
        confirmButton = confirmButton,
        modifier = modifier.fillMaxWidth(0.94f),
        dismissButton = dismissButton,
        icon = icon,
        title = title,
        text = text,
        properties = DialogProperties(usePlatformDefaultWidth = false),
        shape = shape,
        containerColor = containerColor,
    )
}

@Composable
fun packChipShape(): Shape {
    val chrome = LocalUiPack.current.layout.chrome
    return if (chrome.chipShape == "rounded") {
        RoundedCornerShape((if (chrome.chipRadius >= 0) chrome.chipRadius else 10).dp)
    } else {
        CircleShape
    }
}

@Composable
fun packChipColors(): SelectableChipColors {
    val chrome = LocalUiPack.current.layout.chrome
    val accent = packColor(chrome.chipBackground)
    return FilterChipDefaults.filterChipColors(
        selectedContainerColor = accent.copy(alpha = chrome.chipBackgroundAlpha),
        selectedLabelColor = packColor(chrome.chipLabelColor),
    )
}
