package com.linuxwff.pigapp.ui

import android.text.format.DateUtils
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.collectIsDraggedAsState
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.input.pointer.pointerInput
import com.linuxwff.pigapp.AppViewModel
import com.linuxwff.pigapp.SearchHit

@Composable
internal fun ReadOnlyBanner() {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(scheme.surfaceVariant.copy(alpha = 0.45f))
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            packIcon("history", "history"),
            contentDescription = null,
            modifier = Modifier.size(14.dp),
            tint = scheme.onSurfaceVariant,
        )
        Spacer(Modifier.width(6.dp))
        Text(
            packText("banner.readOnly", "历史会话 · 发送消息后启动后端"),
            style = MaterialTheme.typography.labelSmall,
            color = scheme.onSurfaceVariant,
        )
    }
}

/**
 * In-conversation finder, shown as a bar under the header. It is not a dialog:
 * tapping the transcript does not dismiss it, and the row highlights stay on
 * screen while the reader walks through the hits.
 */
@Composable
internal fun ConversationSearchBar(
    vm: AppViewModel,
    onClose: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    // The hit list is a fixed-height panel that can be folded away: with
    // dozens of matches it otherwise covered the whole transcript.
    var resultsOpen by rememberSaveable { mutableStateOf(true) }
    Column(
        Modifier
            .fillMaxWidth()
            .background(scheme.surface)
            .padding(start = 12.dp, end = 2.dp, bottom = 6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = vm.convQuery,
                onValueChange = { vm.searchConversation(it) },
                modifier = Modifier
                    .weight(1f)
                    // Leaving the field (tapping the transcript, closing) should
                    // put the keyboard away instead of covering the messages.
                    .onFocusChanged { state -> if (!state.isFocused) keyboard?.hide() },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodySmall,
                shape = RoundedCornerShape(10.dp),
                placeholder = {
                    Text(
                        packText("chat.searchPlaceholder", "输入至少 2 个字…"),
                        style = MaterialTheme.typography.labelSmall,
                    )
                },
            )
            Text(
                text = buildString {
                    if (vm.convHits.isNotEmpty()) {
                        append(vm.convIndex + 1)
                        append('/')
                        append(vm.convHits.size)
                        append(if (resultsOpen) "  ▴" else "  ▾")
                    }
                },
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant,
                modifier = Modifier
                    .padding(horizontal = 4.dp)
                    .clickable(enabled = vm.convHits.isNotEmpty()) { resultsOpen = !resultsOpen },
            )
            if (vm.convLoading) {
                CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 1.5.dp)
            }
            IconButton(
                onClick = { vm.stepConversationHit(-1) },
                enabled = vm.convHits.isNotEmpty(),
                modifier = Modifier.size(32.dp),
            ) {
                Icon(
                    packIcon("up", "up"),
                    contentDescription = packText("chat.searchPrev", "上一条"),
                    modifier = Modifier.size(16.dp),
                )
            }
            IconButton(
                onClick = { vm.stepConversationHit(1) },
                enabled = vm.convHits.isNotEmpty(),
                modifier = Modifier.size(32.dp),
            ) {
                Icon(
                    packIcon("down", "down"),
                    contentDescription = packText("chat.searchNext", "下一条"),
                    modifier = Modifier.size(16.dp),
                )
            }
            IconButton(onClick = onClose, modifier = Modifier.size(32.dp)) {
                Icon(
                    packIcon("close", "close"),
                    contentDescription = packText("a11y.close", "关闭"),
                    modifier = Modifier.size(16.dp),
                )
            }
        }
        if (resultsOpen && vm.convHits.isNotEmpty()) {
            // Fixed height, not heightIn: the panel must not grow with the
            // number of matches (it would push the transcript away).
            LazyColumn(
                Modifier
                    .fillMaxWidth()
                    .height(180.dp)
                    .padding(top = 2.dp),
            ) {
                items(
                    vm.convHits,
                    key = { "${it.messageId}:${it.snippet.hashCode()}" },
                ) { hit ->
                    val selected = vm.convHits.getOrNull(vm.convIndex) == hit
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(
                                if (selected) scheme.primary.copy(alpha = 0.20f) else Color.Transparent,
                            )
                            .clickable {
                                // Tapping a hit is a commitment: put the
                                // keyboard away so the transcript is visible.
                                keyboard?.hide()
                                focusManager.clearFocus()
                                vm.openConversationHit(hit)
                            }
                            .padding(horizontal = 8.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            hitRoleLabel(hit),
                            style = MaterialTheme.typography.labelSmall,
                            color = scheme.primary,
                            modifier = Modifier.padding(end = 6.dp),
                        )
                        Box(Modifier.weight(1f)) {
                            HighlightedSnippet(
                                text = hit.snippet,
                                query = vm.convQuery,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 2,
                                color = scheme.onSurface,
                            )
                        }
                    }
                }
                if (vm.convHasMore) {
                    item(key = "conv-more") {
                        TextButton(
                            onClick = { vm.searchConversation(vm.convQuery, more = true) },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                packText("chat.searchMore", "加载更多"),
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                    }
                }
            }
        }
    }
    HorizontalDivider(color = scheme.outline.copy(alpha = 0.22f))
}

/** What a hit matched, as the reader sees that part of a turn. */
@Composable
private fun hitRoleLabel(hit: SearchHit): String = when (hit.kind) {
    "title" -> packText("search.titleHit", "会话标题")
    "thinking" -> packText("search.kindThinking", "思考")
    "tool" -> packText("search.kindTool", "工具")
    else -> if (hit.role == "user") {
        packText("role.user", "你")
    } else {
        packText("role.assistant", "助手")
    }
}

/**
 * Snippet text with every occurrence of [query] emphasized. The relay keeps
 * only ~30 characters around a match, and two lines are enough to show them,
 * so the highlighted word is never the part that gets folded away.
 */
@Composable
internal fun HighlightedSnippet(
    text: String,
    query: String,
    style: TextStyle,
    maxLines: Int,
    color: Color,
) {
    val highlight = MaterialTheme.colorScheme.primary
    val onHighlight = MaterialTheme.colorScheme.onPrimary
    val annotated = remember(text, query, highlight, onHighlight) {
        buildAnnotatedString {
            append(text)
            val needle = query.trim()
            if (needle.length >= 2) {
                var start = text.indexOf(needle, ignoreCase = true)
                while (start >= 0) {
                    addStyle(
                        SpanStyle(
                            color = onHighlight,
                            background = highlight,
                            fontWeight = FontWeight.Bold,
                        ),
                        start,
                        start + needle.length,
                    )
                    start = text.indexOf(needle, start + needle.length, ignoreCase = true)
                }
            }
        }
    }
    Text(
        annotated,
        style = style.copy(color = color),
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
internal fun SearchHitRow(
    hit: SearchHit,
    query: String,
    cornerRadius: Int,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val roleLabel = hitRoleLabel(hit)
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(cornerRadius.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 7.dp),
    ) {
        Text(
            if (hit.kind == "title") {
                packText("search.titleHit", "会话标题")
            } else {
                buildString {
                    append(hit.sessionName.ifBlank { hit.sessionId.take(8) })
                    append(" · ")
                    append(roleLabel)
                }
            },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.labelSmall,
            color = scheme.primary,
        )
        HighlightedSnippet(
            text = hit.snippet,
            query = query,
            style = MaterialTheme.typography.bodySmall,
            maxLines = 2,
            color = scheme.onSurface,
        )
        if (hit.at > 0) {
            Text(
                DateUtils.getRelativeTimeSpanString(hit.at).toString(),
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant,
            )
        }
    }
}
