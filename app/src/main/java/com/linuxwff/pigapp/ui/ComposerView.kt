package com.linuxwff.pigapp.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Send
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.pointer.pointerInput
import com.linuxwff.pigapp.AppViewModel
import com.linuxwff.pigapp.PendingImage
import com.linuxwff.pigapp.QueuedMessage
import com.linuxwff.pigapp.UiLayout
import com.linuxwff.pigapp.UiRequest

@Composable
internal fun CommandPalette(
    commands: List<com.linuxwff.pigapp.UiCommand>,
    onPick: (com.linuxwff.pigapp.UiCommand) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        color = scheme.surface,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, scheme.outline.copy(alpha = 0.5f)),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 2.dp),
    ) {
        Column(
            Modifier
                .heightIn(max = 280.dp)
                .verticalScroll(rememberScrollState()),
        ) {
            commands.forEach { command ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable { onPick(command) }
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "/${command.name}",
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.primary,
                        fontFamily = packCodeFont(),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        command.description,
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (commands.size > 6) {
                Text(
                    packText("composer.commandCount", "共 {count} 个命令，上下滑动查看")
                        .replace("{count}", commands.size.toString()),
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant.copy(alpha = 0.7f),
                )
            }
        }
    }
}

/**
 * What is still waiting in pig, split into the two queues it keeps: steering is
 * injected into the running turn (插队), follow-up runs after it (排队). The
 * counts come from `queue_update`; a reconnect only knows the total, which is
 * why the unknown case does not claim one kind or the other.
 */
@Composable
internal fun PendingBanner(count: Int, queued: List<QueuedMessage>, onOpen: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val steer = queued.count { it.isSteer }
    val followUp = queued.size - steer
    val label = when {
        queued.isEmpty() ->
            packText("banner.pendingUnknown", "待发送 · {count}")
                .replace("{count}", count.toString())
        steer > 0 && followUp > 0 ->
            packText("banner.pendingBoth", "已插队 {steer} · 已排队 {follow}")
                .replace("{steer}", steer.toString())
                .replace("{follow}", followUp.toString())
        steer > 0 ->
            packText("banner.pending", "已插队，等待当前步骤 · {count}")
                .replace("{count}", steer.toString())
        else ->
            packText("banner.pendingFollow", "已排队，本轮结束后发送 · {count}")
                .replace("{count}", followUp.toString())
    }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 3.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(scheme.secondary.copy(alpha = 0.12f))
            .clickable(onClick = onOpen)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            packIcon("send", "send"),
            contentDescription = null,
            modifier = Modifier.size(13.dp),
            tint = scheme.secondary,
        )
        Spacer(Modifier.width(6.dp))
        Text(
            label,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.labelSmall,
            color = scheme.secondary,
        )
        Text(
            packText("banner.pendingManage", "管理"),
            style = MaterialTheme.typography.labelSmall,
            color = scheme.secondary.copy(alpha = 0.85f),
        )
    }
}

/**
 * The two queues pig keeps, with a way out of them. pig has no "drop one" RPC,
 * so removing a row clears both queues and re-queues the rest (see
 * [AppViewModel.removeQueued]); the list re-renders from pig's queue_update.
 */
@Composable
internal fun QueueDialog(
    queued: List<QueuedMessage>,
    pendingCount: Int,
    onEdit: (QueuedMessage) -> Unit,
    onRemove: (QueuedMessage) -> Unit,
    onClear: () -> Unit,
    onDismiss: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val steer = queued.count { it.isSteer }
    val followUp = queued.size - steer
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(22.dp),
        containerColor = scheme.surface,
        title = {
            Column {
                Text(packText("queue.title", "待发送消息"))
                Text(
                    if (queued.isEmpty()) {
                        packText("queue.unknown", "pig 报告 {count} 条待发送")
                            .replace("{count}", pendingCount.toString())
                    } else {
                        packText("queue.summary", "插队 {steer} · 排队 {follow}")
                            .replace("{steer}", steer.toString())
                            .replace("{follow}", followUp.toString())
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                )
            }
        },
        text = {
            if (queued.isEmpty()) {
                Text(
                    packText(
                        "queue.contentsUnknown",
                        "重连后 pig 只上报数量，不提供内容；之后发送的消息可以逐条管理。",
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                )
            } else {
                Column(
                    Modifier
                        .heightIn(max = 360.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    queued.forEachIndexed { index, message ->
                        if (index > 0) Spacer(Modifier.height(6.dp))
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { onEdit(message) }
                                .background(
                                    if (message.isSteer) {
                                        scheme.primary.copy(alpha = 0.1f)
                                    } else {
                                        scheme.secondary.copy(alpha = 0.1f)
                                    },
                                )
                                .padding(start = 10.dp, end = 2.dp, top = 6.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                if (message.isSteer) {
                                    packText("queue.steer", "插队")
                                } else {
                                    packText("queue.followUp", "排队")
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = if (message.isSteer) scheme.primary else scheme.secondary,
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                message.text,
                                modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.labelMedium,
                                color = scheme.onSurface,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                            IconButton(onClick = { onRemove(message) }) {
                                Icon(
                                    packIcon("delete", "delete"),
                                    contentDescription = packText("queue.remove", "移出队列"),
                                    modifier = Modifier.size(18.dp),
                                    tint = scheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        packText("queue.editHint", "点一条取回输入框修改，右侧图标删除"),
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                ButtonText(packText("dialog.ok", "确定"))
            }
        },
        dismissButton = {
            if (pendingCount > 0) {
                TextButton(
                    onClick = {
                        onClear()
                        onDismiss()
                    },
                ) {
                    ButtonText(packText("queue.clearAll", "全部清空"), color = scheme.error)
                }
            }
        },
    )
}

/**
 * A fresh backend has no providers, so `get_available_models` is empty. That is
 * not an error: show the two ways to get a model (add an endpoint, or import a
 * backup) instead of letting the first prompt fail in red.
 */
@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun ProviderSetupBanner(vm: AppViewModel, onOpenSettings: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        color = scheme.primaryContainer.copy(alpha = 0.45f),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp),
    ) {
        Column(Modifier.padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        packText("setup.noModels", "还没有可用模型"),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        packText(
                            "setup.noModelsHint",
                            "添加一个供应商/API key，或导入之前的备份；" +
                                "内置 provider 可在 Termux 里运行 pig login。",
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = vm::dismissProviderSetup) {
                    Icon(
                        Icons.Default.Close,
                        contentDescription = packText("a11y.close", "关闭"),
                    )
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = { vm.openProviderManager() }) {
                    ButtonText(packText("setup.addProvider", "添加供应商"))
                }
                TextButton(onClick = onOpenSettings) {
                    ButtonText(packText("setup.openSettings", "备份 / 设置"))
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun Composer(
    value: String,
    onValueChange: (String) -> Unit,
    busy: Boolean,
    connected: Boolean,
    attachments: List<PendingImage>,
    layout: UiLayout,
    cornerRadius: Int,
    onSubmit: () -> Unit,
    onSteer: () -> Unit,
    onFollowUp: () -> Unit,
    onStop: () -> Unit,
    onPickImages: () -> Unit,
    onRemoveAttachment: (String) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val components = packComponents()
    val theme = packTheme()
    val composerRadius = if (layout.composerRadius >= 0) {
        layout.composerRadius
    } else {
        theme.composerRadius ?: (cornerRadius + 8)
    }
    val composerAlign = when (layout.composerTextAlign) {
        "center" -> TextAlign.Center
        "end" -> TextAlign.End
        else -> TextAlign.Start
    }
    val composerFamily = if (layout.composerFontFamily.isNotBlank()) {
        packFontFamily(LocalUiPack.current, layout.composerFontFamily)
    } else {
        null
    }
    fun composerTextStyle(base: TextStyle, size: Int): TextStyle {
        var style = if (size > 0) base.copy(fontSize = size.sp) else base
        if (composerFamily != null) style = style.copy(fontFamily = composerFamily)
        if (layout.composerLineHeight > 0f) {
            style = style.copy(lineHeight = (style.fontSize.value * layout.composerLineHeight).sp)
        }
        if (layout.composerLetterSpacing != 0f) {
            style = style.copy(letterSpacing = layout.composerLetterSpacing.sp)
        }
        return style.copy(textAlign = composerAlign)
    }
    val inputStyle = composerTextStyle(MaterialTheme.typography.bodyMedium, layout.composerFontSize)
        .copy(color = scheme.onSurface)
    val placeholderStyle = composerTextStyle(
        MaterialTheme.typography.bodyMedium,
        layout.composerPlaceholderFontSize.takeIf { it > 0 } ?: layout.composerFontSize,
    )
    val selectionColors = TextSelectionColors(
        handleColor = packColor(layout.composerSelectionHandleColor),
        backgroundColor = packColor(layout.composerSelectionColor)
            .copy(alpha = layout.composerSelectionAlpha),
    )
    val surfaces = LocalPigSurfaces.current
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val focusRequester = remember { FocusRequester() }
    val canSend = connected && (value.isNotBlank() || attachments.isNotEmpty())
    val effectiveRadius = composerRadius.coerceAtLeast(22)
    val shape = RoundedCornerShape(effectiveRadius.dp)
    val chipShape = CircleShape
    val borderColor = if (focused) {
        scheme.primary.copy(alpha = 0.72f)
    } else {
        surfaces.hairline
    }
    val placeholderColor = scheme.onSurfaceVariant.copy(alpha = 0.75f)
    val sendSize = 34.dp

    BorderBeam(
        active = busy,
        cornerRadius = effectiveRadius.dp,
        primaryColor = scheme.primary,
        secondaryColor = scheme.tertiary,
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                horizontal = layout.composerMarginH.coerceAtLeast(10).dp,
                vertical = layout.composerMarginV.coerceAtLeast(8).dp,
            ),
    ) {
        GlassSurface(
            tier = GlassTier.Chrome,
            shape = shape,
            elevation = 6.dp,
            borderColor = borderColor,
            borderWidth = if (focused) 1.2.dp else 0.75.dp,
            modifier = Modifier.fillMaxWidth(),
        ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
        ) {
            if (attachments.isNotEmpty()) {
                AttachmentStrip(
                    images = attachments,
                    onRemove = onRemoveAttachment,
                    thumbSize = layout.composerThumbSize.dp,
                    thumbRadius = layout.composerThumbRadius.dp,
                    gap = layout.composerThumbGap.dp,
                    modifier = Modifier
                        .padding(bottom = 8.dp)
                        .horizontalScroll(rememberScrollState()),
                )
            }
            CompositionLocalProvider(LocalTextSelectionColors provides selectionColors) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(
                            min = (layout.composerMinHeight - 24).coerceAtLeast(24).dp,
                            max = if (layout.composerMaxHeight > 0) {
                                layout.composerMaxHeight.dp
                            } else {
                                Dp.Unspecified
                            },
                        ),
                    contentAlignment = Alignment.TopStart,
                ) {
                    if (value.isEmpty()) {
                        Text(
                            if (busy) {
                                packText("composer.steerPlaceholder", "插队指令…")
                            } else {
                                layout.composerPlaceholder.ifBlank {
                                    packText("composer.placeholder", "给 Pig 发消息…")
                                }
                            },
                            style = placeholderStyle,
                            color = placeholderColor,
                        )
                    }
                    BasicTextField(
                        value = value,
                        onValueChange = onValueChange,
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(focusRequester),
                        textStyle = inputStyle,
                        cursorBrush = SolidColor(packColor(layout.composerCursorColor)),
                        maxLines = layout.composerMaxLines,
                        interactionSource = interaction,
                        keyboardOptions = KeyboardOptions(
                            imeAction = if (layout.sendOnEnter) ImeAction.Send else ImeAction.Default,
                        ),
                        keyboardActions = KeyboardActions(
                            onSend = { if (layout.sendOnEnter) onSubmit() },
                        ),
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Soft mist-glass pill actions on the left.
                Row(
                    Modifier
                        .pigPressable(enabled = connected, onClick = onPickImages)
                        .clip(chipShape)
                        .background(surfaces.pillFill, chipShape)
                        .border(0.5.dp, surfaces.hairline, chipShape)
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        packIcon("image", "image"),
                        contentDescription = packText("a11y.attachImage", "添加图片"),
                        modifier = Modifier.size(14.dp),
                        tint = scheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(
                        packText("composer.image", "图片"),
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.width(6.dp))
                Row(
                    Modifier
                        .pigPressable(enabled = connected, onClick = {
                            if (!value.startsWith("/")) onValueChange("/" + value)
                            runCatching { focusRequester.requestFocus() }
                        })
                        .clip(chipShape)
                        .background(surfaces.pillFill, chipShape)
                        .border(0.5.dp, surfaces.hairline, chipShape)
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "/",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = scheme.primary,
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        packText("composer.command", "命令"),
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.weight(1f))
                Spacer(Modifier.width(6.dp))
                AnimatedContent(
                    targetState = Triple(busy, canSend, connected),
                    transitionSpec = {
                        (fadeIn(tween(160)) + scaleIn(tween(180), initialScale = 0.82f)) togetherWith
                            (fadeOut(tween(120)) + scaleOut(tween(140), targetScale = 0.82f))
                    },
                    label = "composerAction",
                ) { (isBusy, sendReady, _) ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (isBusy) {
                            Box(
                                Modifier
                                    .size(sendSize)
                                    .pigPressable(onClick = onStop)
                                    .clip(CircleShape)
                                    .background(scheme.error.copy(alpha = 0.16f))
                                    .border(0.75.dp, scheme.error.copy(alpha = 0.35f), CircleShape),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    packIcon("stop", "stop"),
                                    contentDescription = packText("a11y.stop", "停止"),
                                    modifier = Modifier.size(15.dp),
                                    tint = scheme.error,
                                )
                            }
                            if (sendReady) {
                                Spacer(Modifier.width(6.dp))
                                Box(
                                    Modifier
                                        .size(sendSize)
                                        .pigPressable(onClick = onSteer, onLongClick = onFollowUp)
                                        .clip(CircleShape)
                                        .background(scheme.primary),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        packIcon("send", "send"),
                                        contentDescription = packText("a11y.steer", "插队"),
                                        modifier = Modifier.size(16.dp),
                                        tint = scheme.onPrimary,
                                    )
                                }
                            }
                        } else {
                            Box(
                                Modifier
                                    .size(sendSize)
                                    .pigPressable(enabled = sendReady, onClick = onSubmit)
                                    .clip(CircleShape)
                                    .background(
                                        if (sendReady) scheme.primary else surfaces.pillFill,
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    packIcon("send", "send"),
                                    contentDescription = packText("a11y.send", "发送"),
                                    modifier = Modifier.size(16.dp),
                                    tint = if (sendReady) scheme.onPrimary else scheme.onSurfaceVariant.copy(alpha = 0.5f),
                                )
                            }
                        }
                    }
                }
            }
            if (busy && canSend && components.showSteerHint) {
                Text(
                    packText("composer.steerHint", "点发送=插队 · 长按=排队"),
                    modifier = Modifier.padding(start = 4.dp, top = 4.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                )
            }
            if (!connected) {
                Text(
                    packText("composer.offline", "未连接 · 点右上角重连，或从菜单启动 relay"),
                    modifier = Modifier.padding(start = 4.dp, top = 5.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                )
            }
        }
        }
    }
}

/**
 * Extension dialogs (`confirm` / `select` / `input` / `editor`) such as the
 * permission-system prompt. The body is selectable and copyable because it is
 * often command-line help. Tapping the chat (the dialog scrim) only hides the
 * dialog: the request stays pending and the banner above the composer brings
 * it back, so a stray tap cannot deny a tool call.
 */
@Composable
internal fun PendingDialog(request: UiRequest, vm: AppViewModel) {
    var value by remember(request.id) { mutableStateOf(request.prefill) }
    var selected by remember(request.id) { mutableStateOf(-1) }
    val scheme = MaterialTheme.colorScheme
    val theme = packTheme()
    val toolCard = LocalUiPack.current.layout.toolCard
    val shape = RoundedCornerShape((theme.cardRadius ?: theme.cornerRadius).coerceAtLeast(10).dp)
    val scroll = rememberScrollState()
    val copyText = remember(request.title, request.message, request.options) {
        buildString {
            append(request.title.ifBlank { request.method })
            request.message?.takeIf { it.isNotBlank() }?.let { append("\n\n").append(it) }
            request.options.forEachIndexed { index, option ->
                append("\n").append(index + 1).append(". ").append(option)
            }
        }
    }
    val isConfirm = request.method == "confirm"
    val pendingBehind = vm.ui.pendingQueue
    val eyebrow = when (request.method) {
        "select" -> packText("dialog.eyebrowSelect", "请选择一项")
        "input", "editor" -> packText("dialog.eyebrowInput", "填写内容")
        else -> packText("dialog.eyebrowConfirm", "需要你的确认")
    }
    val accent = if (isConfirm) scheme.secondary else scheme.primary

    Dialog(
        onDismissRequest = vm::hidePending,
        properties = DialogProperties(
            dismissOnBackPress = true,
            dismissOnClickOutside = true,
        ),
    ) {
        Surface(
            shape = shape,
            color = scheme.surface,
            border = BorderStroke(1.dp, scheme.outline.copy(alpha = 0.9f)),
            tonalElevation = 0.dp,
            shadowElevation = 12.dp,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                Modifier
                    .padding(16.dp)
                    .heightIn(max = 560.dp)
                    .verticalScroll(scroll),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier
                            .size(toolCard.iconBoxSize.dp)
                            .clip(RoundedCornerShape(toolCard.iconRadius.dp))
                            .background(accent.copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            packIcon(if (isConfirm) "warning" else "check", if (isConfirm) "warning" else "check"),
                            contentDescription = null,
                            modifier = Modifier.size(toolCard.iconSize.dp),
                            tint = accent,
                        )
                    }
                    Spacer(Modifier.width(9.dp))
                    Text(
                        eyebrow,
                        style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.6.sp),
                        color = accent,
                        modifier = Modifier.weight(1f),
                    )
                    if (pendingBehind > 0) {
                        Surface(
                            color = scheme.surfaceVariant.copy(alpha = 0.7f),
                            shape = RoundedCornerShape(999.dp),
                        ) {
                            Text(
                                packText("dialog.behind", "后面还有 {count} 个请求")
                                    .replace("{count}", pendingBehind.toString()),
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                style = MaterialTheme.typography.labelSmall,
                                color = scheme.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.width(4.dp))
                    }
                    CopyButton { vm.copyText(copyText) }
                }
                Spacer(Modifier.height(7.dp))
                Text(
                    request.title.ifBlank {
                        when (request.method) {
                            "select" -> packText("dialog.selectTitle", "请选择")
                            "input", "editor" -> packText("dialog.inputTitle", "请输入")
                            else -> packText("dialog.confirmTitle", "确认操作")
                        }
                    },
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = packColor("onSurface"),
                )
                request.message?.takeIf { it.isNotBlank() }?.let { message ->
                    Spacer(Modifier.height(8.dp))
                    SelectionContainer {
                        Text(
                            message,
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = if (looksLikeCommandHelp(message)) {
                                    packCodeFont()
                                } else {
                                    FontFamily.Default
                                },
                            ),
                            color = scheme.onSurfaceVariant,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(scheme.surfaceVariant.copy(alpha = 0.55f))
                                .border(1.dp, scheme.outline.copy(alpha = 0.7f), RoundedCornerShape(8.dp))
                                .padding(10.dp),
                        )
                    }
                }
                when (request.method) {
                    "select" -> request.options.forEachIndexed { index, option ->
                        Spacer(Modifier.height(7.dp))
                        val chosen = selected == index
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (chosen) scheme.primary.copy(alpha = 0.14f) else scheme.surfaceVariant.copy(alpha = 0.45f))
                                .border(
                                    1.dp,
                                    if (chosen) scheme.primary else scheme.outline.copy(alpha = 0.9f),
                                    RoundedCornerShape(8.dp),
                                )
                                .clickable { selected = index }
                                .padding(horizontal = 10.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                Modifier
                                    .size(20.dp)
                                    .clip(RoundedCornerShape(5.dp))
                                    .background(if (chosen) scheme.primary else scheme.surface)
                                    .border(
                                        1.dp,
                                        if (chosen) Color.Transparent else scheme.outline.copy(alpha = 0.9f),
                                        RoundedCornerShape(5.dp),
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    (index + 1).toString(),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (chosen) scheme.onPrimary else scheme.onSurfaceVariant,
                                )
                            }
                            Spacer(Modifier.width(9.dp))
                            Text(
                                option,
                                style = MaterialTheme.typography.bodySmall,
                                color = scheme.onSurface,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                    "input" -> {
                        Spacer(Modifier.height(9.dp))
                        OutlinedTextField(
                            value = value,
                            onValueChange = { value = it },
                            modifier = Modifier.fillMaxWidth(),
                            placeholder = { Text(request.placeholder ?: "") },
                        )
                    }
                    "editor" -> {
                        Spacer(Modifier.height(9.dp))
                        OutlinedTextField(
                            value = value,
                            onValueChange = { value = it },
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 160.dp),
                            maxLines = 12,
                        )
                    }
                }
                Spacer(Modifier.height(14.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    when (request.method) {
                        "select" -> {
                            TextButton(onClick = { vm.answer(cancelled = true) }) {
                                ButtonText(packText("dialog.cancel", "取消"))
                            }
                            Spacer(Modifier.width(6.dp))
                            Button(
                                onClick = {
                                    if (selected in request.options.indices) {
                                        vm.answer(value = request.options[selected])
                                    }
                                },
                                enabled = selected in request.options.indices,
                            ) {
                                ButtonText(
                                    packText("dialog.continue", "继续"),
                                    color = scheme.onPrimary,
                                )
                            }
                        }
                        "confirm" -> {
                            OutlinedButton(onClick = { vm.answer(confirmed = false) }) {
                                ButtonText(
                                    packText("dialog.deny", "拒绝"),
                                    color = scheme.error,
                                )
                            }
                            Spacer(Modifier.width(6.dp))
                            Button(onClick = { vm.answer(confirmed = true) }) {
                                ButtonText(
                                    packText("dialog.allow", "允许"),
                                    color = scheme.onPrimary,
                                )
                            }
                        }
                        else -> {
                            TextButton(onClick = { vm.answer(cancelled = true) }) {
                                ButtonText(packText("dialog.cancel", "取消"))
                            }
                            Spacer(Modifier.width(6.dp))
                            Button(onClick = { vm.answer(value = value) }) {
                                ButtonText(
                                    packText("dialog.ok", "确定"),
                                    color = scheme.onPrimary,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Heuristic: show command lines / help in the code font. */
private fun looksLikeCommandHelp(text: String): Boolean {
    val lines = text.lineSequence().filter { it.isNotBlank() }.take(8).toList()
    if (lines.isEmpty()) return false
    val shellish = lines.count { line ->
        line.startsWith("$") || line.startsWith("#") || line.startsWith(">") ||
            line.contains(" --") || line.contains("Usage:") || line.contains("用法:") ||
            line.startsWith("/") || line.startsWith("- ")
    }
    return shellish * 2 >= lines.size
}

/** The pending request is still waiting after the user tapped the chat. */
@Composable
internal fun HiddenRequestBanner(request: UiRequest, onOpen: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 3.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(scheme.secondary.copy(alpha = 0.14f))
            .clickable { onOpen() }
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            packIcon("warning", "warning"),
            contentDescription = null,
            modifier = Modifier.size(13.dp),
            tint = scheme.secondary,
        )
        Spacer(Modifier.width(6.dp))
        Text(
            packText("dialog.pendingHidden", "有待确认的请求")
                .replace("{title}", request.title.ifBlank { request.method }),
            style = MaterialTheme.typography.labelSmall,
            color = scheme.secondary,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            packText("dialog.pendingOpen", "查看"),
            style = MaterialTheme.typography.labelSmall,
            color = scheme.primary,
        )
    }
}

@Composable
internal fun StatusBar(
    status: String,
    extensionStatuses: Map<String, String>,
    busy: Boolean = false,
) {
    val activity = formatActivityStatus(status)
    var busyStart by remember { mutableStateOf(0L) }
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(busy) {
        if (busy) {
            busyStart = System.currentTimeMillis()
            while (true) {
                now = System.currentTimeMillis()
                kotlinx.coroutines.delay(1_000)
            }
        } else {
            busyStart = 0L
        }
    }
    val elapsedLabel = if (busy && busyStart > 0L) {
        val sec = ((now - busyStart).coerceAtLeast(0L) / 1000L)
        if (sec > 0L) "${sec}s" else ""
    } else {
        ""
    }
    // Extension lines (⏱ rate, 📋 plan progress, 🔒 permission mode, ...) outlive
    // the turn they were written in. Keep them ordered predictably so plan & mode
    // appear alongside live activity and TPS.
    val orderedExtras = listOf("mode", "plan", "tasks", "model-speed")
        .mapNotNull { key -> extensionStatuses[key]?.takeIf { it.isNotBlank() } } +
        extensionStatuses.entries
            .filter { (k, v) -> k !in setOf("mode", "plan", "tasks", "model-speed") && v.isNotBlank() }
            .map { it.value }
    val extras = orderedExtras.filter { it != activity }.distinct()
    val head = listOf(activity, elapsedLabel).filter { it.isNotBlank() }.joinToString(" · ")
    val label = (listOf(head) + extras).filter { it.isNotBlank() }.joinToString(" · ")
    if (label.isBlank()) return
    val chrome = LocalUiPack.current.layout.chrome
    GlassSurface(
        tier = GlassTier.Pill,
        shape = CircleShape,
        elevation = 2.dp,
        modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
    ) {
        Row(
            Modifier.padding(
                horizontal = chrome.statusPaddingH.coerceAtLeast(12).dp,
                vertical = chrome.statusPaddingV.coerceAtLeast(5).dp,
            ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (activity.isNotBlank()) {
                ThinkingOrb(
                    color = packColor(chrome.statusSpinnerColor),
                    size = 14.dp,
                )
                Spacer(Modifier.width(8.dp))
                ShimmerText(
                    text = label,
                    style = if (chrome.statusSize > 0) {
                        MaterialTheme.typography.labelSmall.copy(fontSize = chrome.statusSize.sp)
                    } else {
                        MaterialTheme.typography.labelSmall
                    },
                    color = packColor(chrome.statusColor),
                )
            } else {
                Text(
                    label,
                    style = if (chrome.statusSize > 0) {
                        MaterialTheme.typography.labelSmall.copy(fontSize = chrome.statusSize.sp)
                    } else {
                        MaterialTheme.typography.labelSmall
                    },
                    color = packColor(chrome.statusColor),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
internal fun formatActivityStatus(status: String): String = when {
    status.startsWith("tool:") -> status.removePrefix("tool:").trim()
    status == "thinking" -> packText("status.thinking", "思考中")
    status == "writing" -> packText("status.writing", "输出中")
    status == "working" -> packText("status.working", "处理中")
    status == "compacting" -> packText("status.compacting", "压缩中")
    status == "retrying" -> packText("status.retrying", "重试中")
    status == "switching" -> packText("status.switching", "切换中")
    status == "starting" -> packText("status.starting", "正在新建对话…")
    status == "restoring" -> packText("status.restoring", "恢复中")
    else -> status.trim()
}

@Composable
internal fun ErrorBanner(message: String, onDismiss: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val context = LocalContext.current
    val copied = packText("toast.copied", "已复制")
    Surface(
        color = scheme.errorContainer,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, scheme.error.copy(alpha = 0.35f)),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 2.dp, top = 7.dp, bottom = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                packIcon("warning", "warning"),
                contentDescription = null,
                modifier = Modifier.size(17.dp),
                tint = scheme.error,
            )
            Spacer(Modifier.width(8.dp))
            Text(
                message,
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onErrorContainer,
                modifier = Modifier.weight(1f),
            )
            IconButton(
                onClick = {
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE)
                        as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("Pig error", message))
                    Toast.makeText(context, copied, Toast.LENGTH_SHORT).show()
                },
                modifier = Modifier.size(32.dp),
            ) {
                Icon(
                    packIcon("copy", "copy"),
                    contentDescription = packText("a11y.copy", "复制"),
                    modifier = Modifier.size(15.dp),
                    tint = scheme.onErrorContainer,
                )
            }
            IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                Icon(
                    packIcon("close", "close"),
                    contentDescription = packText("a11y.close", "关闭"),
                    modifier = Modifier.size(16.dp),
                    tint = scheme.onErrorContainer,
                )
            }
        }
    }
}
