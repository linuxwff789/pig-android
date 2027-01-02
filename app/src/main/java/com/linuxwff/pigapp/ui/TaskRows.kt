package com.linuxwff.pigapp.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.linuxwff.pigapp.ChatMsg
import com.linuxwff.pigapp.Role
import com.linuxwff.pigapp.toolPresentation
import kotlinx.coroutines.delay
import org.json.JSONObject

/** One live task row, modelled after Beautiful UI's task rows. */
data class TaskRowState(
    val title: String,
    val subtitle: String = "",
    /** done | running | failed | todo */
    val state: String = "todo",
    /** Right-hand meta text, e.g. "12/12" or "68%". */
    val meta: String = "",
    /** 0..1 for a running row; 0 hides the progress line. */
    val progress: Float = 0f,
    /** subagent | task | schedule | workflow */
    val kind: String = "task",
    /** Epoch ms when the task started (for live elapsed timer). */
    val startedAtMs: Long = 0L,
)

private val TASK_WIDGET_KEYS = setOf("tasks", "subagents", "jobs", "background-tasks")

fun isTaskWidgetKey(key: String): Boolean = key.trim().lowercase() in TASK_WIDGET_KEYS

/**
 * Parse a `tasks` / `subagents` / `jobs` JSON widget emitted by the relay or an
 * extension into structured [TaskRowState] rows for [TaskRowsCard].
 */
fun parseTaskWidget(key: String, lines: List<String>): List<TaskRowState>? {
    if (!isTaskWidgetKey(key)) return null
    val first = lines.firstOrNull { it.isNotBlank() }?.trim() ?: return null
    if (!first.startsWith("{")) return null
    val root = runCatching { JSONObject(first) }.getOrNull() ?: return null
    val arr = root.optJSONArray("tasks") ?: return null
    val out = ArrayList<TaskRowState>(arr.length())
    for (i in 0 until arr.length()) {
        val item = arr.optJSONObject(i) ?: continue
        val title = item.optString("title").trim()
        if (title.isEmpty()) continue
        val state = item.optString("state", "running").trim().lowercase()
        if (state != "running") continue
        out.add(
            TaskRowState(
                title = title,
                subtitle = item.optString("subtitle").trim(),
                state = state,
                meta = item.optString("meta").trim(),
                progress = if (state == "running") 0.55f else 0f,
                kind = item.optString("kind", "task").trim().lowercase().ifBlank { "task" },
                startedAtMs = item.optLong("startedAt", 0L),
            ),
        )
    }
    return out.takeIf { it.isNotEmpty() }
}

/**
 * A card of live task rows: running, failed, completed, to do.
 *
 * Data comes from pig's plan widget when it has steps, and from the
 * transcript's tool calls otherwise (see `taskRowsFrom`), so the card is never
 * a fake: every row maps to something the agent really did.
 */
@Composable
fun TaskRowsCard(
    rows: List<TaskRowState>,
    modifier: Modifier = Modifier,
    collapsed: Boolean = false,
    onToggle: () -> Unit = {},
    onDismiss: () -> Unit = {},
) {
    if (rows.isEmpty()) return
    val scheme = MaterialTheme.colorScheme
    val theme = packTheme()
    val radius = (theme.cardRadius ?: theme.cornerRadius).coerceAtLeast(10)
    val done = rows.count { it.state == "done" }
    val running = rows.count { it.state == "running" }
    val failed = rows.count { it.state == "failed" }
    val collapseLabel = if (collapsed) {
        packText("task.expand", "展开任务")
    } else {
        packText("task.collapse", "收起任务")
    }
    val subagentCount = rows.count { it.kind == "subagent" || it.kind == "workflow" }
    val bgTaskCount = rows.size - subagentCount
    val headerTitle = when {
        subagentCount > 0 && bgTaskCount > 0 -> "子代理与后台任务 · ${rows.size} 运行中"
        subagentCount > 0 -> "子代理 · $subagentCount 运行中"
        else -> packText("task.header", "后台任务 · {count} 运行中").replace("{count}", rows.size.toString())
    }
    var nowMs by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(running > 0) {
        if (running > 0) {
            while (true) {
                nowMs = System.currentTimeMillis()
                delay(1_000)
            }
        }
    }
    GlassSurface(
        tier = GlassTier.Card,
        shape = RoundedCornerShape(radius.dp),
        elevation = 0.dp,
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp)
            .animateContentSize(),
    ) {
        Column {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable(onClickLabel = collapseLabel) { onToggle() }
                    .padding(horizontal = 11.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    headerTitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                if (running > 0) {
                    Text(
                        packText("plan.running", "进行中"),
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.primary,
                    )
                    Spacer(Modifier.width(6.dp))
                }
                if (failed > 0) {
                    Text(
                        packText("task.failedCount", "{count} 失败")
                            .replace("{count}", failed.toString()),
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.error,
                    )
                    Spacer(Modifier.width(6.dp))
                }
                if (done > 0) {
                    Text(
                        packText("task.doneCount", "{count} 完成")
                            .replace("{count}", done.toString()),
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.tertiary,
                    )
                    Spacer(Modifier.width(4.dp))
                }
                Icon(
                    packIcon(if (collapsed) "chevronDown" else "chevronUp", if (collapsed) "down" else "up"),
                    contentDescription = collapseLabel,
                    modifier = Modifier.size(15.dp),
                    tint = scheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(2.dp))
                Icon(
                    packIcon("close", "close"),
                    contentDescription = packText("task.dismiss", "隐藏任务"),
                    modifier = Modifier
                        .size(22.dp)
                        .clip(CircleShape)
                        .clickable(onClickLabel = packText("task.dismiss", "隐藏任务")) { onDismiss() }
                        .padding(3.dp),
                    tint = scheme.onSurfaceVariant,
                )
            }
            if (collapsed) {
                val current = rows.firstOrNull { it.state == "running" }
                    ?: rows.firstOrNull { it.state != "done" }
                if (current != null) {
                    Text(
                        current.title,
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 11.dp, end = 11.dp, bottom = 8.dp),
                    )
                }
                return@Column
            }
            rows.forEach { row ->
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(scheme.outline.copy(alpha = 0.45f)),
                )
                TaskRow(row, nowMs)
            }
        }
    }
}

@Composable
internal fun TaskRow(row: TaskRowState, nowMs: Long = 0L) {
    val scheme = MaterialTheme.colorScheme
    val elapsedLabel = if (row.state == "running" && row.startedAtMs > 0L && nowMs > row.startedAtMs) {
        val sec = (nowMs - row.startedAtMs) / 1000L
        when {
            sec >= 60L -> "${sec / 60L}m ${"%02d".format(sec % 60L)}s"
            sec > 0L -> "${sec}s"
            else -> ""
        }
    } else {
        ""
    }
    val rightMeta = listOf(row.meta, elapsedLabel).filter { it.isNotBlank() }.joinToString(" · ")
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 11.dp, vertical = 8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        TaskStateIcon(row.state)
        Spacer(Modifier.width(9.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val badgeText = when (row.kind) {
                    "subagent" -> "子代理"
                    "workflow" -> "工作流"
                    "schedule" -> "定时"
                    else -> "后台"
                }
                val badgeColor = when (row.kind) {
                    "subagent", "workflow" -> scheme.primary
                    "schedule" -> scheme.secondary
                    else -> scheme.tertiary
                }
                Box(
                    Modifier
                        .clip(RoundedCornerShape(5.dp))
                        .background(badgeColor.copy(alpha = 0.14f))
                        .padding(horizontal = 5.dp, vertical = 1.dp),
                ) {
                    Text(
                        badgeText,
                        style = MaterialTheme.typography.labelSmall,
                        color = badgeColor,
                        maxLines = 1,
                    )
                }
                Spacer(Modifier.width(6.dp))
                Text(
                    row.title,
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (row.subtitle.isNotBlank()) {
                Text(
                    row.subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 1.dp),
                )
            }
            if (row.state == "running" && row.progress > 0f) {
                TaskProgressLine(row.progress)
            }
        }
        if (rightMeta.isNotBlank()) {
            Spacer(Modifier.width(6.dp))
            Text(
                rightMeta,
                style = MaterialTheme.typography.labelSmall,
                color = when (row.state) {
                    "done" -> scheme.tertiary
                    "failed" -> scheme.error
                    "running" -> scheme.primary
                    else -> scheme.onSurfaceVariant
                },
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun TaskStateIcon(state: String) {
    val scheme = MaterialTheme.colorScheme
    when (state) {
        "done" -> Box(
            Modifier
                .padding(top = 1.dp)
                .size(18.dp)
                .clip(CircleShape)
                .background(scheme.tertiary),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                packIcon("check", "check"),
                contentDescription = null,
                modifier = Modifier.size(11.dp),
                tint = scheme.onTertiary,
            )
        }
        "failed" -> Box(
            Modifier
                .padding(top = 1.dp)
                .size(18.dp)
                .clip(CircleShape)
                .background(scheme.error.copy(alpha = 0.18f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                packIcon("close", "close"),
                contentDescription = null,
                modifier = Modifier.size(11.dp),
                tint = scheme.error,
            )
        }
        "running" -> Box(
            Modifier
                .padding(top = 1.dp)
                .size(18.dp),
            contentAlignment = Alignment.Center,
        ) {
            RaySpinner(
                color = scheme.primary,
                modifier = Modifier.size(14.dp),
                diameter = 14.dp,
                strokeWidth = 1.5.dp,
            )
        }
        else -> Box(
            Modifier
                .padding(top = 2.dp)
                .size(16.dp)
                .border(1.dp, scheme.outline.copy(alpha = 0.9f), CircleShape),
        )
    }
}

@Composable
private fun TaskProgressLine(progress: Float) {
    val scheme = MaterialTheme.colorScheme
    val animated by animateFloatAsState(
        targetValue = progress.coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 600, easing = FastOutSlowInEasing),
        label = "taskProgress",
    )
    Box(
        Modifier
            .fillMaxWidth()
            .padding(top = 6.dp)
            .height(3.dp)
            .clip(CircleShape)
            .background(scheme.surfaceVariant),
    ) {
        Box(
            Modifier
                .fillMaxWidth(animated)
                .height(3.dp)
                .clip(CircleShape)
                .background(scheme.primary),
        )
    }
}

/**
 * Live task rows derived from the transcript: the last assistant turn's tool
 * calls (capped), running ones first. When there is no plan widget this is
 * what the agent is actually doing right now, so the card shows the real work
 * instead of an invented list.
 */
fun taskRowsFrom(messages: List<ChatMsg>, max: Int = 6): List<TaskRowState> {
    if (messages.isEmpty()) return emptyList()
    // Walk back to the last user message: the current turn's tool calls live
    // after it. Without a user message (restored transcript) use the tail.
    var start = messages.indexOfLast { it.role == Role.USER }
    if (start < 0) start = 0
    val turn = messages.subList(start, messages.size).filter { it.role == Role.TOOL }
    if (turn.isEmpty()) return emptyList()
    val rows = turn.map { msg ->
        val name = msg.toolName ?: "tool"
        val headline = toolPresentation(
            name = msg.toolName,
            argsJson = msg.toolArgs,
            result = msg.toolResult,
            detailsJson = msg.toolDetails,
            isError = msg.isError,
            running = msg.running,
        ).headline
        TaskRowState(
            title = "$name · $headline".takeIf { headline.isNotBlank() } ?: name,
            state = when {
                msg.running -> "running"
                msg.isError -> "failed"
                else -> "done"
            },
            meta = when {
                msg.running -> "进行中"
                msg.isError -> "失败"
                else -> "完成"
            },
            progress = if (msg.running) 0.55f else 0f,
        )
    }
    // Keep the newest work visible and the order stable (newest first would
    // jump); the cap is on the whole list.
    return rows.takeLast(max)
}

/**
 * Extracts active/recent subagent & background task tool calls directly from
 * the current turn's transcript (used for PiG native `subagent` turns when no
 * relay-side `tasks` widget is present).
 */
fun subagentTaskRowsFrom(messages: List<ChatMsg>, max: Int = 8): List<TaskRowState> {
    if (messages.isEmpty()) return emptyList()
    var start = messages.indexOfLast { it.role == Role.USER }
    if (start < 0) start = 0
    val matches = messages.subList(start, messages.size).filter { msg ->
        msg.running && msg.role == Role.TOOL && msg.toolName?.lowercase() in setOf(
            "subagent", "invoke_subagent", "run_workflow", "schedule",
        )
    }
    if (matches.isEmpty()) return emptyList()
    return matches.takeLast(max).map { msg ->
        val name = msg.toolName.orEmpty().lowercase()
        val args = runCatching { JSONObject(msg.toolArgs) }.getOrNull()
        val title = listOf("Role", "label", "TypeName", "Description", "Prompt")
            .firstNotNullOfOrNull { k -> args?.optString(k)?.takeIf { it.isNotBlank() } }
            ?.take(42)
            ?: msg.toolName.orEmpty()
        val subtitle = listOf("Prompt", "task", "CronExpression")
            .firstNotNullOfOrNull { k -> args?.optString(k)?.takeIf { it.isNotBlank() } }
            ?.take(64)
            .orEmpty()
        val kind = when (name) {
            "subagent", "invoke_subagent" -> "subagent"
            "run_workflow" -> "workflow"
            "schedule" -> "schedule"
            else -> "task"
        }
        TaskRowState(
            title = title,
            subtitle = if (subtitle == title) "" else subtitle,
            state = when {
                msg.running -> "running"
                msg.isError -> "failed"
                else -> "done"
            },
            meta = when {
                msg.running -> "运行中"
                msg.isError -> "失败"
                else -> "已完成"
            },
            progress = if (msg.running) 0.55f else 0f,
            kind = kind,
            startedAtMs = msg.at,
        )
    }
}
