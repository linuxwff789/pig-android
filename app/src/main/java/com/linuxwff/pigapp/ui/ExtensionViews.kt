package com.linuxwff.pigapp.ui

import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.linuxwff.pigapp.AppUiState
import com.linuxwff.pigapp.AppViewModel
import com.linuxwff.pigapp.ExtViewMount
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * PiG 0.9.5 extension views (`ui_view` carrier).
 *
 * The Android client claims `panel` and `dialog` slots and a small set of
 * nodes. Everything is drawn from the snapshot JSON; editing or raising an
 * intent goes back through the view host, never through local extension code.
 */

private data class ViewIntentInfo(
    val name: String,
    val nodeKey: String?,
    val dismiss: Boolean,
    val whenHidden: Boolean,
    /** True when the declared arg shape accepts `{}` (safe to show as a button). */
    val emptyArg: Boolean,
)

private data class ViewBindingInfo(
    val trigger: String,
    val intent: String,
    val arg: JSONObject,
    val label: String,
)

private data class ViewImageAsset(
    val ref: String,
    val mimeType: String,
    val data: String,
)

private class ViewRenderContext(
    val mount: ExtViewMount,
    val intents: List<ViewIntentInfo>,
    val bindings: List<ViewBindingInfo>,
    val images: Map<String, ViewImageAsset>,
    val vm: AppViewModel,
) {
    fun intentForNode(nodeKey: String): ViewIntentInfo? {
        if (nodeKey.isBlank()) return null
        return intents.firstOrNull { !it.dismiss && it.nodeKey == nodeKey }
    }

    fun raise(intent: ViewIntentInfo, nodeKey: String?, arg: JSONObject) {
        vm.raiseViewIntent(mount, intent.name, nodeKey, arg)
    }

    fun raiseBinding(binding: ViewBindingInfo) {
        vm.raiseViewIntent(mount, binding.intent, null, binding.arg)
    }
}

private fun parseViewBindings(snapshot: JSONObject): List<ViewBindingInfo> {
    val array = snapshot.optJSONArray("bindings") ?: return emptyList()
    val result = ArrayList<ViewBindingInfo>(array.length())
    for (i in 0 until array.length()) {
        val item = array.optJSONObject(i) ?: continue
        val intent = item.optString("intent").trim()
        if (intent.isEmpty()) continue
        val trigger = item.optString("key").ifBlank { item.optString("gesture") }.trim()
        val name = item.optString("name").trim()
        val label = when {
            name.isNotEmpty() && trigger.isNotEmpty() -> "$name ($trigger)"
            name.isNotEmpty() -> name
            trigger.isNotEmpty() -> trigger
            else -> actionLabel(intent, "")
        }
        result.add(
            ViewBindingInfo(
                trigger = trigger,
                intent = intent,
                arg = item.optJSONObject("arg") ?: JSONObject(),
                label = label,
            ),
        )
    }
    return result
}

private fun parseViewImages(snapshot: JSONObject): Map<String, ViewImageAsset> {
    val array = snapshot.optJSONObject("view")?.optJSONArray("images")
        ?: snapshot.optJSONArray("images")
        ?: return emptyMap()
    val result = HashMap<String, ViewImageAsset>(array.length())
    for (i in 0 until array.length()) {
        val item = array.optJSONObject(i) ?: continue
        val ref = item.optString("ref").trim()
        val data = item.optString("data").trim()
        if (ref.isEmpty() || data.isEmpty()) continue
        result[ref] = ViewImageAsset(
            ref = ref,
            mimeType = item.optString("mimeType").ifBlank { "image/png" },
            data = data,
        )
    }
    return result
}

/** A decoded `image` node asset. The carrier bounds snapshot bytes; cap pixels too. */
private object ViewImageCache {
    private val cache = object : android.util.LruCache<String, ImageBitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ImageBitmap): Int =
            value.width * value.height * 4
    }

    fun get(ref: String): ImageBitmap? = cache.get(ref)

    suspend fun load(asset: ViewImageAsset): ImageBitmap? {
        cache.get(asset.ref)?.let { return it }
        return withContext(Dispatchers.Default) {
            cache.get(asset.ref)?.let { return@withContext it }
            val bytes = runCatching {
                Base64.decode(asset.data, Base64.DEFAULT)
            }.getOrNull() ?: return@withContext null
            if (bytes.isEmpty() || bytes.size > 2 * 1024 * 1024) return@withContext null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@withContext null
            if (bounds.outWidth.toLong() * bounds.outHeight > 64_000_000L) {
                return@withContext null
            }
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 1024) {
                sample *= 2
            }
            val bitmap = BitmapFactory.decodeByteArray(
                bytes,
                0,
                bytes.size,
                BitmapFactory.Options().apply { inSampleSize = sample },
            ) ?: return@withContext null
            val image = bitmap.asImageBitmap()
            cache.put(asset.ref, image)
            image
        }
    }
}

private data class LoadedViewImage(val bitmap: ImageBitmap?, val failed: Boolean)

@Composable
private fun viewColor(token: String, fallback: Color): Color {
    val raw = token.trim()
    if (raw.isEmpty()) return fallback
    if (raw.startsWith("#")) {
        return runCatching {
            Color(android.graphics.Color.parseColor(raw))
        }.getOrDefault(fallback)
    }
    val scheme = MaterialTheme.colorScheme
    return when (raw.lowercase()) {
        "primary", "accent", "borderaccent", "mdheading", "mdlink", "mdlistbullet" -> scheme.primary
        "secondary", "warning", "bashmode" -> scheme.secondary
        "tertiary", "success" -> scheme.tertiary
        "error", "danger", "tooldiffremoved" -> scheme.error
        "background", "bg", "pagebg" -> scheme.background
        "surface", "panel", "cardbg" -> scheme.surface
        "surfacevariant", "surfacemuted", "usermessagebg", "toolpendingbg",
        "custommessagebg", "selectedbg", "infobg" -> scheme.surfaceVariant
        "text", "foreground", "fg", "tooltitle", "usermessagetext",
        "custommessagetext" -> scheme.onSurface
        "muted", "dim", "textmuted", "mutedtext", "tooloutput", "thinkingtext",
        "mdquote" -> scheme.onSurfaceVariant
        "border", "bordermuted", "mdcodeblockborder", "mdquoteborder", "mdhr" ->
            scheme.outline
        "outline" -> scheme.outline
        "outlinevariant" -> scheme.outlineVariant
        "onprimary" -> scheme.onPrimary
        "mdlinkurl" -> scheme.onSurfaceVariant
        "mdcode", "mdcodeblock", "tooldiffadded" -> scheme.tertiary
        "tooldiffcontext" -> scheme.onSurfaceVariant
        "toolsuccessbg" -> scheme.tertiary
        "toolerrorbg" -> scheme.error
        else -> packColor(raw)
    }
}

private fun shellCells(value: Int, default: Int): Dp =
    ((if (value < 0) default else value).coerceIn(0, 24) * 6).dp

private fun parseViewIntents(snapshot: JSONObject): List<ViewIntentInfo> {
    val array = snapshot.optJSONArray("intents") ?: return emptyList()
    val result = ArrayList<ViewIntentInfo>(array.length())
    for (i in 0 until array.length()) {
        val item = array.optJSONObject(i) ?: continue
        val name = item.optString("name").trim()
        if (name.isEmpty()) continue
        val nodeKey = item.optString("nodeKey").takeIf { it.isNotBlank() }
        val arg = item.optJSONObject("arg")
        val argType = arg?.optString("type").orEmpty()
        val required = arg?.optJSONArray("required")
        val emptyArg = arg == null ||
            ((argType.isBlank() || argType == "object") &&
                (required == null || required.length() == 0))
        result.add(
            ViewIntentInfo(
                name = name,
                nodeKey = nodeKey,
                dismiss = item.optBoolean("dismiss", false),
                whenHidden = item.optBoolean("whenHidden", false),
                emptyArg = emptyArg,
            ),
        )
    }
    return result
}

private fun JSONObject.children(): List<JSONObject> {
    val array = optJSONArray("children") ?: return emptyList()
    val result = ArrayList<JSONObject>(array.length())
    for (i in 0 until array.length()) {
        array.optJSONObject(i)?.let { result.add(it) }
    }
    return result
}

private fun actionLabel(name: String, plugin: String): String {
    val prefix = "$plugin."
    return name.removePrefix(prefix).ifBlank { name }
}

/** Panels sit above the composer, like extension widgets. */
@Composable
fun ExtensionViewPanels(vm: AppViewModel, ui: AppUiState) {
    val panels = ui.extViews.filter { it.slot == "panel" }
    if (panels.isEmpty()) return
    val collapsed = remember { mutableStateMapOf<String, Boolean>() }
    Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
        panels.forEach { mount ->
            key(mount.plugin + "\u0000" + mount.key) {
                ExtensionPanelHost(mount, collapsed, vm)
            }
        }
    }
}

@Composable
private fun ExtensionPanelHost(
    mount: ExtViewMount,
    collapsed: MutableMap<String, Boolean>,
    vm: AppViewModel,
) {
    val snapshot = remember(mount.raw) {
        runCatching { JSONObject(mount.raw) }.getOrNull()
    } ?: return
    val id = mount.plugin + "\u0000" + mount.key
    val title = mount.title.ifBlank { mount.plugin }
    val intents = remember(mount.raw) { parseViewIntents(snapshot) }
    val bindings = remember(mount.raw) { parseViewBindings(snapshot) }
    val images = remember(mount.raw) { parseViewImages(snapshot) }
    val ctx = ViewRenderContext(mount, intents, bindings, images, vm)
    if (mount.state == "hidden") {
        Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(
                1.dp,
                MaterialTheme.colorScheme.outline.copy(alpha = 0.35f),
            ),
            modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    packText("view.hidden", "{title}（已隐藏）")
                        .replace("{title}", title),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                intents.filter { it.whenHidden }.forEach { intent ->
                    TextButton(onClick = { ctx.raise(intent, null, JSONObject()) }) {
                        Text(actionLabel(intent.name, mount.plugin))
                    }
                }
            }
        }
        return
    }
    val isCollapsed = collapsed[id] == true
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(
            1.dp,
            MaterialTheme.colorScheme.outline.copy(alpha = 0.35f),
        ),
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp)) {
            Row(
                Modifier.fillMaxWidth().clickable {
                    collapsed[id] = !isCollapsed
                },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    if (isCollapsed) "▸" else "▾",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    title,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    mount.plugin,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (!isCollapsed) {
                Spacer(Modifier.height(4.dp))
                Column(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = 260.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    ViewRoot(snapshot, ctx)
                }
                val actions = intents.filter {
                    !it.dismiss && it.nodeKey == null && !it.whenHidden && it.emptyArg
                }
                ViewActionButtons(ctx, mount.plugin, actions)
            }
        }
    }
}

@Composable
private fun ViewActionButtons(
    ctx: ViewRenderContext,
    plugin: String,
    actions: List<ViewIntentInfo>,
) {
    if (actions.isEmpty() && ctx.bindings.isEmpty()) return
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
        if (actions.isNotEmpty()) {
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                actions.forEach { intent ->
                    TextButton(onClick = { ctx.raise(intent, null, JSONObject()) }) {
                        Text(actionLabel(intent.name, plugin))
                    }
                }
            }
        }
        if (ctx.bindings.isNotEmpty()) {
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                ctx.bindings.forEach { binding ->
                    TextButton(onClick = { ctx.raiseBinding(binding) }) {
                        Text(binding.label)
                    }
                }
            }
        }
    }
}

/** The topmost live dialog mount, if any. */
@Composable
fun ExtensionViewDialogs(vm: AppViewModel, ui: AppUiState) {
    val dialogs = ui.extViews.filter { it.slot == "dialog" && it.state == "live" }
    val mount = dialogs.lastOrNull() ?: return
    val snapshot = remember(mount.raw) {
        runCatching { JSONObject(mount.raw) }.getOrNull()
    } ?: return
    val intents = remember(mount.raw) { parseViewIntents(snapshot) }
    val bindings = remember(mount.raw) { parseViewBindings(snapshot) }
    val images = remember(mount.raw) { parseViewImages(snapshot) }
    val ctx = ViewRenderContext(mount, intents, bindings, images, vm)
    val dismissIntent = intents.firstOrNull { it.dismiss }
    val title = mount.title.ifBlank { mount.plugin }
    val maxHeight = (LocalConfiguration.current.screenHeightDp * 0.72f).dp
    val actions = intents.filter {
        !it.dismiss && it.nodeKey == null && !it.whenHidden && it.emptyArg
    }
    PackAlertDialog(
        onDismissRequest = {
            // Only a declared dismiss intent closes the host mount; without one
            // the view stays as it is, per the carrier contract.
            if (dismissIntent != null) ctx.raise(dismissIntent, null, JSONObject())
        },
        title = { Text(title) },
        text = {
            Column(
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = maxHeight)
                    .verticalScroll(rememberScrollState()),
            ) {
                ViewRoot(snapshot, ctx)
            }
        },
        confirmButton = {
            if (actions.isNotEmpty() || bindings.isNotEmpty()) {
                Column(horizontalAlignment = Alignment.End) {
                    if (actions.isNotEmpty()) {
                        Row(
                            Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            actions.forEach { intent ->
                                TextButton(onClick = { ctx.raise(intent, null, JSONObject()) }) {
                                    Text(actionLabel(intent.name, mount.plugin))
                                }
                            }
                        }
                    }
                    if (bindings.isNotEmpty()) {
                        Row(
                            Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            bindings.forEach { binding ->
                                TextButton(onClick = { ctx.raiseBinding(binding) }) {
                                    Text(binding.label)
                                }
                            }
                        }
                    }
                }
            }
        },
        dismissButton = if (dismissIntent != null) {
            {
                TextButton(onClick = { ctx.raise(dismissIntent, null, JSONObject()) }) {
                    Text(packText("dialog.close", "关闭"))
                }
            }
        } else {
            null
        },
    )
}

@Composable
private fun ViewRoot(snapshot: JSONObject, ctx: ViewRenderContext) {
    val root = snapshot.optJSONObject("view")?.optJSONObject("root") ?: return
    ViewNode(root, ctx, Modifier.fillMaxWidth())
}

@Composable
private fun ViewGridCell(
    cell: JSONObject,
    width: Dp,
    selected: Boolean,
    chipRows: Int,
    onClick: (() -> Unit)?,
) {
    val value = cell.optString("value")
    val label = cell.optString("label").ifBlank { value }
    val mark = cell.optString("mark")
    val dim = cell.optBoolean("dim", false)
    val scheme = MaterialTheme.colorScheme
    val accent = viewColor(cell.optString("color"), scheme.primary)
    val background = when {
        selected -> scheme.primary.copy(alpha = 0.20f)
        cell.optString("color").isNotBlank() -> accent.copy(alpha = 0.16f)
        else -> scheme.surfaceVariant.copy(alpha = 0.35f)
    }
    val borderColor = if (selected || mark == "current") {
        scheme.primary
    } else {
        scheme.outline.copy(alpha = 0.25f)
    }
    val shape = RoundedCornerShape(8.dp)
    Column(
        Modifier
            .width(width)
            .padding(2.dp)
            .clip(shape)
            .background(background)
            .border(1.dp, borderColor, shape)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 4.dp, vertical = 5.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = if (dim) scheme.onSurface.copy(alpha = 0.55f) else scheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
        if (mark == "current") {
            Text("●", style = MaterialTheme.typography.labelSmall, color = scheme.primary)
        }
        val chips = cell.optJSONArray("chips")
        if (chips != null) {
            val shown = minOf(chips.length(), chipRows)
            for (i in 0 until shown) {
                val chip = chips.optJSONObject(i) ?: continue
                val chipColor = viewColor(chip.optString("color"), scheme.primary)
                Text(
                    chip.optString("text"),
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 1.dp)
                        .background(chipColor.copy(alpha = 0.22f), RoundedCornerShape(4.dp))
                        .padding(horizontal = 2.dp, vertical = 1.dp),
                )
            }
        }
        val more = cell.optInt("more", 0)
        if (more > 0) {
            Text(
                "+$more",
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ViewNode(node: JSONObject, ctx: ViewRenderContext, modifier: Modifier) {
    val kind = node.optString("kind")
    when (kind) {
        "vstack", "container" -> {
            val gap = (node.optInt("gap", 0).coerceIn(0, 8) * 6).dp
            Column(modifier, verticalArrangement = Arrangement.spacedBy(gap)) {
                node.children().forEachIndexed { index, child ->
                    val stack = child.optJSONObject("stack")
                    val grow = stack?.optDouble("grow", 0.0) ?: 0.0
                    val childModifier = if (grow > 0.0) Modifier.weight(grow.toFloat()) else Modifier
                    key(child.optString("id").ifBlank { "c$index" }) {
                        ViewNode(child, ctx, childModifier)
                    }
                }
            }
        }
        "hstack" -> {
            val gap = (node.optInt("gap", 0).coerceIn(0, 8) * 6).dp
            Row(modifier, horizontalArrangement = Arrangement.spacedBy(gap)) {
                node.children().forEachIndexed { index, child ->
                    val stack = child.optJSONObject("stack")
                    val grow = stack?.optDouble("grow", 0.0) ?: 0.0
                    val childModifier = if (grow > 0.0) Modifier.weight(grow.toFloat()) else Modifier
                    key(child.optString("id").ifBlank { "c$index" }) {
                        ViewNode(child, ctx, childModifier)
                    }
                }
            }
        }
        "box" -> {
            val px = shellCells(node.optInt("paddingX", 1), 1)
            val py = shellCells(node.optInt("paddingY", 1), 1)
            Column(modifier.padding(horizontal = px, vertical = py)) {
                node.children().forEachIndexed { index, child ->
                    key(child.optString("id").ifBlank { "c$index" }) {
                        ViewNode(child, ctx, Modifier.fillMaxWidth())
                    }
                }
            }
        }
        "scroll-view" -> {
            Column(modifier) {
                node.children().firstOrNull()?.let { ViewNode(it, ctx, Modifier.fillMaxWidth()) }
            }
        }
        "text" -> {
            val px = shellCells(node.optInt("paddingX", 1), 1)
            val py = shellCells(node.optInt("paddingY", 1), 1)
            Text(
                node.optString("text"),
                style = MaterialTheme.typography.bodyMedium,
                modifier = modifier.padding(horizontal = px, vertical = py),
            )
        }
        "truncated-text" -> {
            Text(
                node.optString("text"),
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = modifier,
            )
        }
        "markdown" -> {
            PigMarkdown(
                text = node.optString("text"),
                modifier = modifier.fillMaxWidth(),
            )
        }
        "lines" -> {
            val content = node.optJSONArray("content")
            Column(modifier) {
                if (content != null) {
                    Column(Modifier.horizontalScroll(rememberScrollState())) {
                        for (i in 0 until content.length()) {
                            Text(
                                content.optString(i),
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                softWrap = false,
                            )
                        }
                    }
                }
            }
        }
        "spacer" -> {
            val lines = node.optInt("lines", 1).coerceIn(0, 24)
            Spacer(Modifier.height((lines * 14).dp))
        }
        "dynamic-border" -> {
            HorizontalDivider(modifier)
        }
        "grid" -> {
            val nodeId = node.optString("id")
            val columns = node.optInt("columns", 1).coerceIn(1, 16)
            val intent = ctx.intentForNode(nodeId)
            val head = node.optJSONArray("head")
            val cells = node.optJSONArray("cells") ?: JSONArray()
            val selected = node.optString("selected")
            val chipRows = node.optInt("chipRows", 3).coerceIn(1, 8)
            BoxWithConstraints(modifier.fillMaxWidth()) {
                val minCell = when {
                    columns <= 1 -> 200.dp
                    columns == 2 -> 140.dp
                    columns <= 4 -> 84.dp
                    else -> 44.dp
                }
                val cellWidth = maxOf(minCell, maxWidth / columns.toFloat())
                Column(Modifier.horizontalScroll(rememberScrollState())) {
                    if (head != null && head.length() > 0) {
                        Row {
                            for (c in 0 until columns) {
                                val label = if (c < head.length()) head.optString(c) else ""
                                Text(
                                    label,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier
                                        .width(cellWidth)
                                        .padding(horizontal = 4.dp, vertical = 4.dp),
                                )
                            }
                        }
                    }
                    val total = cells.length()
                    var start = 0
                    while (start < total) {
                        Row {
                            for (c in 0 until columns) {
                                val index = start + c
                                val cell = if (index < total) cells.optJSONObject(index) else null
                                if (cell != null) {
                                    val value = cell.optString("value")
                                    val onClick = if (intent != null && value.isNotEmpty()) {
                                        {
                                            ctx.raise(
                                                intent,
                                                nodeId.takeIf { it.isNotBlank() },
                                                JSONObject().put("value", value),
                                            )
                                        }
                                    } else {
                                        null
                                    }
                                    ViewGridCell(
                                        cell = cell,
                                        width = cellWidth,
                                        selected = value.isNotEmpty() && value == selected,
                                        chipRows = chipRows,
                                        onClick = onClick,
                                    )
                                } else {
                                    Spacer(Modifier.width(cellWidth))
                                }
                            }
                        }
                        start += columns
                    }
                }
            }
        }
        "image" -> {
            val ref = node.optString("ref").trim()
            val asset = ctx.images[ref]
            val fallback = viewColor(
                node.optString("fallbackColor"),
                MaterialTheme.colorScheme.surfaceVariant,
            )
            val maxWidthCells = node.optInt("maxWidthCells", 60).coerceIn(1, 120)
            val maxHeightCells = node.optInt("maxHeightCells", 0)
            val maxW = (maxWidthCells * 6).dp
            val maxH = if (maxHeightCells > 0) {
                (maxHeightCells.coerceIn(1, 120) * 6).dp
            } else {
                null
            }
            val filename = node.optString("filename").trim()
            if (asset == null) {
                Box(
                    modifier
                        .widthIn(max = maxW)
                        .heightIn(min = 48.dp, max = maxH ?: 120.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(fallback)
                        .padding(8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        filename.ifBlank { packText("view.imageUnavailable", "图片不可用") },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            } else {
                val state by produceState(
                    initialValue = LoadedViewImage(ViewImageCache.get(asset.ref), false),
                    key1 = asset.ref,
                ) {
                    if (value.bitmap == null) {
                        val loaded = ViewImageCache.load(asset)
                        value = LoadedViewImage(loaded, loaded == null)
                    }
                }
                val bitmap = state.bitmap
                if (bitmap != null) {
                    Image(
                        bitmap = bitmap,
                        contentDescription = filename.ifBlank { packText("a11y.image", "图片") },
                        contentScale = ContentScale.Fit,
                        modifier = modifier
                            .widthIn(max = maxW)
                            .then(if (maxH != null) Modifier.heightIn(max = maxH) else Modifier)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { ImageViewer.show(bitmap, asset.mimeType) },
                    )
                } else {
                    val boxMax = maxH ?: 120.dp
                    Box(
                        modifier
                            .widthIn(max = maxW)
                            .heightIn(min = minOf(48.dp, boxMax), max = boxMax)
                            .clip(RoundedCornerShape(8.dp))
                            .background(fallback)
                            .padding(8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            if (state.failed) {
                                filename.ifBlank { packText("view.imageUnavailable", "图片不可用") }
                            } else {
                                packText("view.imageLoading", "图片加载中…")
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        }
        "select-list" -> {
            val intent = ctx.intentForNode(node.optString("id"))
            val items = node.optJSONArray("items")
            val selected = node.optInt("selectedIndex", -1)
            Column(modifier) {
                if (items != null) {
                    for (i in 0 until items.length()) {
                        val item = items.optJSONObject(i) ?: continue
                        val value = item.optString("value")
                        val label = item.optString("label").ifBlank { value }
                        val description = item.optString("description")
                        val isSelected = i == selected
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(
                                    if (isSelected) {
                                        MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                                    } else {
                                        androidx.compose.ui.graphics.Color.Transparent
                                    },
                                )
                                .clickable(enabled = intent != null && value.isNotEmpty()) {
                                    if (intent != null) {
                                        ctx.raise(
                                            intent,
                                            node.optString("id").takeIf { it.isNotBlank() },
                                            JSONObject().put("value", value),
                                        )
                                    }
                                }
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                        ) {
                            Text(
                                (if (isSelected) "● " else "○ ") + label,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            if (description.isNotBlank()) {
                                Text(
                                    description,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
        "settings-list" -> {
            val intent = ctx.intentForNode(node.optString("id"))
            val items = node.optJSONArray("items")
            Column(modifier) {
                if (items != null) {
                    for (i in 0 until items.length()) {
                        val item = items.optJSONObject(i) ?: continue
                        val itemId = item.optString("id")
                        val label = item.optString("label").ifBlank { itemId }
                        val current = item.optString("currentValue")
                        val values = item.optJSONArray("values") ?: JSONArray()
                        val nextValue = run {
                            val list = ArrayList<String>(values.length())
                            for (j in 0 until values.length()) list.add(values.optString(j))
                            if (list.isEmpty()) null else {
                                val at = list.indexOf(current)
                                list[(at + 1) % list.size]
                            }
                        }
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable(enabled = intent != null && nextValue != null) {
                                    if (intent != null && nextValue != null) {
                                        ctx.raise(
                                            intent,
                                            node.optString("id").takeIf { it.isNotBlank() },
                                            JSONObject()
                                                .put("item", itemId)
                                                .put("value", nextValue),
                                        )
                                    }
                                }
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                label,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                current.ifBlank { "—" },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
            }
        }
        "input" -> {
            val nodeId = node.optString("id")
            val intent = ctx.intentForNode(nodeId)
            var value by remember(nodeId, node.optString("value")) {
                mutableStateOf(node.optString("value"))
            }
            val submit = {
                if (intent != null) {
                    ctx.raise(
                        intent,
                        nodeId.takeIf { it.isNotBlank() },
                        JSONObject().put("value", value),
                    )
                }
            }
            OutlinedTextField(
                value = value,
                onValueChange = { value = it },
                modifier = modifier.fillMaxWidth(),
                singleLine = true,
                placeholder = {
                    val placeholder = node.optString("placeholder")
                    if (placeholder.isNotBlank()) Text(placeholder)
                },
                trailingIcon = {
                    if (intent != null) {
                        TextButton(onClick = submit) {
                            Text(packText("view.send", "发送"))
                        }
                    }
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { submit() }),
            )
        }
        "editor" -> {
            val nodeId = node.optString("id")
            val intent = ctx.intentForNode(nodeId)
            var value by remember(nodeId, node.optString("value")) {
                mutableStateOf(node.optString("value"))
            }
            val submit = {
                if (intent != null) {
                    ctx.raise(
                        intent,
                        nodeId.takeIf { it.isNotBlank() },
                        JSONObject().put("value", value),
                    )
                }
            }
            Column(modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = value,
                    onValueChange = { value = it },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 2,
                    maxLines = 6,
                )
                if (intent != null) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = submit) {
                            Text(packText("view.send", "发送"))
                        }
                    }
                }
            }
        }
        "mouse-region" -> {
            val nodeId = node.optString("id")
            val intent = ctx.intentForNode(nodeId)
            Box(
                modifier.then(
                    if (intent != null) {
                        Modifier.clickable {
                            ctx.raise(intent, nodeId.takeIf { it.isNotBlank() }, JSONObject())
                        }
                    } else {
                        Modifier
                    },
                ),
            ) {
                node.children().forEachIndexed { index, child ->
                    key(child.optString("id").ifBlank { "c$index" }) {
                        ViewNode(child, ctx, Modifier.fillMaxWidth())
                    }
                }
            }
        }
        else -> {
            Text(
                packText("view.unsupported", "（不支持的视图节点：{kind}）")
                    .replace("{kind}", kind.ifBlank { "?" }),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = modifier,
            )
        }
    }
}
