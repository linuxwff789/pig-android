package com.linuxwff.pigapp.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.linuxwff.pigapp.AppUiState
import com.linuxwff.pigapp.AppViewModel
import com.linuxwff.pigapp.ExtViewMount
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

private class ViewRenderContext(
    val mount: ExtViewMount,
    val intents: List<ViewIntentInfo>,
    val vm: AppViewModel,
) {
    fun intentForNode(nodeKey: String): ViewIntentInfo? {
        if (nodeKey.isBlank()) return null
        return intents.firstOrNull { !it.dismiss && it.nodeKey == nodeKey }
    }

    fun raise(intent: ViewIntentInfo, nodeKey: String?, arg: JSONObject) {
        vm.raiseViewIntent(mount, intent.name, nodeKey, arg)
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
    val ctx = ViewRenderContext(mount, intents, vm)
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
                if (actions.isNotEmpty()) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        actions.forEach { intent ->
                            TextButton(
                                onClick = { ctx.raise(intent, null, JSONObject()) },
                            ) {
                                Text(actionLabel(intent.name, mount.plugin))
                            }
                        }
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
    val ctx = ViewRenderContext(mount, intents, vm)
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
            if (actions.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    actions.forEach { intent ->
                        TextButton(onClick = { ctx.raise(intent, null, JSONObject()) }) {
                            Text(actionLabel(intent.name, mount.plugin))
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
