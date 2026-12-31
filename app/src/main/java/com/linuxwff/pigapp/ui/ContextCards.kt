package com.linuxwff.pigapp.ui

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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.linuxwff.pigapp.SessionUsage

/** One context card: a chunk of what fills the window, with its size. */
data class ContextCardModel(
    val title: String,
    val excerpt: String,
    val kind: String,
    val size: String,
    val fraction: Float,
)

/**
 * "Context cards": what the conversation is made of, as tappable cards. The
 * numbers come from pig's own session counters ([SessionUsage]) and the
 * context window, so nothing here is estimated: messages, tool calls and
 * results are real counts, and token shares are real token counts.
 *
 * Tabs switch between the groups that exist; the first is "all".
 */
@Composable
fun ContextCards(
    usage: SessionUsage,
    contextTokens: Int,
    contextWindow: Int,
) {
    val scheme = MaterialTheme.colorScheme
    val total = usage.totalMessages.coerceAtLeast(1)
    val tokens = contextTokens.coerceAtLeast(0)
    val window = contextWindow.coerceAtLeast(1)
    val rows = listOf(
            ContextCardModel(
                title = packText("ctx.messages", "消息"),
                excerpt = packText(
                    "ctx.messagesValue",
                    "用户 {user} · 助手 {assistant} · 共 {total} 条",
                )
                    .replace("{user}", usage.userMessages.toString())
                    .replace("{assistant}", usage.assistantMessages.toString())
                    .replace("{total}", usage.totalMessages.toString()),
                kind = packText("ctx.kindChat", "对话"),
                size = usage.totalMessages.toString(),
                fraction = (usage.userMessages + usage.assistantMessages) * 1f / total,
            ),
            ContextCardModel(
                title = packText("ctx.tools", "工具调用"),
                excerpt = packText(
                    "ctx.toolsValue",
                    "{calls} 次调用 · {results} 个结果",
                )
                    .replace("{calls}", usage.toolCalls.toString())
                    .replace("{results}", usage.toolResults.toString()),
                kind = packText("ctx.kindTool", "工具"),
                size = usage.toolCalls.toString(),
                fraction = usage.toolCalls * 1f / total,
            ),
            ContextCardModel(
                title = packText("ctx.tokens", "Token 占用"),
                excerpt = packText(
                    "ctx.tokensValue",
                    "输入 {input} · 输出 {output} · 当前上下文 {used}/{window}",
                )
                    .replace("{input}", ctxCount(usage.input))
                    .replace("{output}", ctxCount(usage.output))
                    .replace("{used}", ctxCount(tokens.toLong()))
                    .replace("{window}", ctxCount(window.toLong())),
                kind = packText("ctx.kindTokens", "上下文"),
                size = "${(tokens * 100 / window).coerceIn(0, 100)}%",
                fraction = tokens * 1f / window,
            ),
        )
    var selected by remember { mutableStateOf(-1) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                packText("ctx.title", "上下文卡片"),
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            Text(
                packText("ctx.window", "{used} / {window}")
                    .replace("{used}", ctxCount(contextTokens.toLong()))
                    .replace("{window}", if (contextWindow > 0) ctxCount(contextWindow.toLong()) else "—"),
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            if (selected >= 0) {
                TabsChip(packText("ctx.all", "全部"), on = false) { selected = -1 }
            } else {
                TabsChip(packText("ctx.all", "全部"), on = true) { }
            }
            rows.forEachIndexed { index, row ->
                TabsChip(row.kind, on = selected == index) {
                    selected = if (selected == index) -1 else index
                }
            }
        }
        rows.forEachIndexed { index, row ->
            if (selected == -1 || selected == index) {
                ContextCard(row)
            }
        }
    }
}

private fun ctxCount(tokens: Long): String = when {
    tokens >= 1_000_000 -> "%.1f".format(tokens / 1_000_000.0).removeSuffix(".0") + "M"
    tokens >= 1000 -> "%.1f".format(tokens / 1000.0).removeSuffix(".0") + "K"
    else -> tokens.toString()
}

@Composable
private fun TabsChip(label: String, on: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Text(
        label,
        style = MaterialTheme.typography.labelSmall,
        color = if (on) scheme.onSurface else scheme.onSurfaceVariant,
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(
                if (on) scheme.onSurface.copy(alpha = 0.14f) else scheme.surfaceVariant.copy(alpha = 0.5f),
            )
            .border(
                1.dp,
                if (on) scheme.primary.copy(alpha = 0.55f) else scheme.outline.copy(alpha = 0.8f),
                RoundedCornerShape(999.dp),
            )
            .clickable { onClick() }
            .padding(horizontal = 8.dp, vertical = 4.dp),
    )
}

@Composable
private fun ContextCard(row: ContextCardModel) {
    val scheme = MaterialTheme.colorScheme
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(scheme.surfaceVariant.copy(alpha = 0.45f))
            .border(1.dp, scheme.outline.copy(alpha = 0.8f), RoundedCornerShape(8.dp))
            .padding(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                row.title,
                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                color = scheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            Text(
                row.size,
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.padding(top = 2.dp))
        Text(
            row.excerpt,
            style = MaterialTheme.typography.labelSmall,
            color = scheme.onSurfaceVariant,
        )
        val fraction = row.fraction.coerceIn(0f, 1f)
        if (fraction > 0f) {
            LinearProgressIndicator(
                progress = { fraction },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 7.dp)
                    .height(3.dp)
                    .clip(RoundedCornerShape(999.dp)),
                color = scheme.primary,
                trackColor = scheme.surfaceVariant,
            )
        }
    }
}
