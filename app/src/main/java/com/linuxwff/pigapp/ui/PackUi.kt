package com.linuxwff.pigapp.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Warning
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import com.linuxwff.pigapp.I18n
import com.linuxwff.pigapp.UiComponents
import com.linuxwff.pigapp.UiTheme
import com.linuxwff.pigapp.languageMatches

/** The built-in icon names a UI pack can reference from `icons.json`. */
fun packIconVector(name: String): ImageVector? = when (name.lowercase()) {
    "menu" -> Icons.Default.Menu
    "send" -> Icons.Default.Send
    "stop" -> Icons.Default.Stop
    "refresh" -> Icons.Default.Refresh
    "add" -> Icons.Default.Add
    "settings" -> Icons.Default.Settings
    "build", "tool" -> Icons.Default.Build
    "check" -> Icons.Default.Check
    "delete" -> Icons.Default.Delete
    "edit" -> Icons.Default.Edit
    "more" -> Icons.Default.MoreVert
    "palette" -> Icons.Default.Palette
    "folder" -> Icons.Default.FolderOpen
    "upload" -> Icons.Default.Upload
    "search" -> Icons.Default.Search
    "copy" -> Icons.Default.ContentCopy
    "history" -> Icons.Default.History
    "image", "photo", "attach" -> Icons.Default.Image
    "down" -> Icons.Default.KeyboardArrowDown
    "up" -> Icons.Default.KeyboardArrowUp
    "close" -> Icons.Default.Close
    "warning" -> Icons.Default.Warning
    else -> null
}

/** Resolve `icons.<key>` from the pack, falling back to a built-in name. */
@Composable
fun packIcon(key: String, fallback: String): ImageVector =
    packIconVector(LocalUiPack.current.icons[key] ?: fallback)
        ?: packIconVector(fallback)
        ?: Icons.Default.Build

@Composable
fun packText(key: String, fallback: String): String {
    // Reading LocalLang subscribes the caller to language switches. An explicit
    // UI-pack string still wins - but only when the pack targets this language:
    // the pack the relay ships is written in Chinese.
    val lang = LocalLang.current
    val pack = LocalUiPack.current
    val overrides = pack.strings.values.takeIf { pack.languageMatches(lang) }
    return I18n.t(lang, key, fallback, overrides)
}

@Composable
fun packComponents(): UiComponents = LocalUiPack.current.components

@Composable
fun packTheme(): UiTheme = LocalUiPack.current.theme

@Composable
fun packCodeFont(): FontFamily =
    packFontFamily(LocalUiPack.current, LocalUiPack.current.types.codeFontFamily)

@Composable
fun packLabelFont(): FontFamily =
    packFontFamily(LocalUiPack.current, LocalUiPack.current.types.labelFontFamily)

/**
 * The search mark: what the reader is looking for, so it must not be a theme
 * colour. `primary` is also the bubble tint in the shipped pack, and in the
 * light theme the mark was indistinguishable from the surface it sat on.
 * A yellow mark with dark ink reads on every theme (it is what a browser's
 * find bar uses).
 */
val SearchMark = Color(0xFFFFD54F)
val SearchInk = Color(0xFF1A1A1A)

/** Resolve a pack colour token (`primary`, `surfaceVariant`, `none`, ...). */
@Composable
fun packColor(name: String): Color = when (name) {
    "primary" -> MaterialTheme.colorScheme.primary
    "secondary" -> MaterialTheme.colorScheme.secondary
    "tertiary" -> MaterialTheme.colorScheme.tertiary
    "onSurface" -> MaterialTheme.colorScheme.onSurface
    "onSurfaceVariant" -> MaterialTheme.colorScheme.onSurfaceVariant
    "onPrimary" -> MaterialTheme.colorScheme.onPrimary
    "surface" -> MaterialTheme.colorScheme.surface
    "surfaceVariant" -> MaterialTheme.colorScheme.surfaceVariant
    "background" -> MaterialTheme.colorScheme.background
    "outline" -> MaterialTheme.colorScheme.outline
    "outlineVariant" -> MaterialTheme.colorScheme.outlineVariant
    "error" -> MaterialTheme.colorScheme.error
    "success" -> MaterialTheme.colorScheme.tertiary
    "warning" -> MaterialTheme.colorScheme.secondary
    "none", "transparent" -> Color.Transparent
    else -> MaterialTheme.colorScheme.onSurfaceVariant
}
