package com.linuxwff.pigapp.ui

import androidx.compose.animation.animateContentSize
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import org.json.JSONObject

/**
 * A plan an extension wants rendered as a checklist.
 *
 * The app is deliberately extension-agnostic: any extension that emits a plan
 * widget following `docs/plan-widget.md` gets this card, and everything else
 * keeps the plain monospace pane. That is what lets a user pick a third-party
 * plan extension without the app knowing about it.
 */
data class PlanStep(
    val text: String,
    val done: Boolean,
    val status: String = "",
) {
    val isInProgress: Boolean
        get() = !done && status.equals("in_progress", ignoreCase = true)
    val isFailed: Boolean
        get() = !done && status.equals("failed", ignoreCase = true)
    val isSkipped: Boolean
        get() = status.equals("skipped", ignoreCase = true)
}

data class PlanSpec(val title: String, val steps: List<PlanStep>) {
    val done: Int get() = steps.count { it.done }
    val total: Int get() = steps.size
}

/**
 * Widget keys the contract reserves for plans. An extension may choose any of
 * them; `plan` is the canonical one. Keys are matched case-insensitively so
 * `Plan` / `plan` behave the same.
 */
private val PLAN_KEYS = setOf("plan", "plan-todos", "plan_todos", "todos", "todo")

private val CHECKBOX = Regex("""^\s*(?:[-*+]\s*)?\[([ xX✓✔])\]\s+(.+?)\s*$""")
private val SYMBOL = Regex("""^\s*([☐☑✅✔✓▸▶○●])\s*(.+?)\s*$""")
private val NUMBERED = Regex("""^\s*(\d+)[.)]\s+(.+?)\s*$""")
private val PROGRESS = Regex("""^\s*(?:📋\s*)?(?:plan\s*)?(\d+)\s*/\s*(\d+)\s*(?:[·|:—-].*)?$""", RegexOption.IGNORE_CASE)
private val TITLE = Regex("""^\s*(?:#{1,6}\s*|📋\s*)?plan\s*[:：]\s*(.*?)\s*$""", RegexOption.IGNORE_CASE)
private val TITLE_BARE = Regex("""^\s*(?:#{1,6}\s*|📋\s*)plan\s*$""", RegexOption.IGNORE_CASE)

/** True when [key] is one the plan contract reserves. */
fun isPlanWidgetKey(key: String): Boolean = key.trim().lowercase() in PLAN_KEYS

/**
 * Parse a widget into a plan, or `null` when it is not one.
 *
 * Two forms are accepted, in this order:
 *  1. one JSON object line: `{"plan":{"title":"…","steps":[{"text":"…","done":true}]}}`
 *  2. a text checklist (`☐/☑`, `[ ]/[x]`, numbered items) with an optional
 *     `Plan:` title and an optional `2/5` progress line.
 *
 * Returning null is the fallback contract: the widget still renders exactly as
 * before, so an extension that does not follow the convention is never broken.
 */
fun parsePlanWidget(key: String, lines: List<String>): PlanSpec? {
    if (!isPlanWidgetKey(key)) return null
    return parsePlanJson(lines) ?: parsePlanText(lines)
}

private fun parsePlanJson(lines: List<String>): PlanSpec? {
    val first = lines.firstOrNull { it.isNotBlank() }?.trim() ?: return null
    if (!first.startsWith("{")) return null
    val root = runCatching { JSONObject(first) }.getOrNull() ?: return null
    val node = root.optJSONObject("plan") ?: root
    val array = node.optJSONArray("steps") ?: return null
    val steps = ArrayList<PlanStep>(array.length())
    for (index in 0 until array.length()) {
        when (val item = array.opt(index)) {
            is JSONObject -> {
                val text = item.optString("text").ifBlank { item.optString("title") }.trim()
                if (text.isNotEmpty()) {
                    val status = item.optString("status").trim().lowercase()
                    val done = item.optBoolean("done", false) ||
                        status in setOf("done", "completed", "skipped")
                    steps.add(PlanStep(text, done, status))
                }
            }
            is String -> {
                val text = item.trim()
                if (text.isNotEmpty()) steps.add(PlanStep(text, false))
            }
        }
        if (steps.size >= MAX_STEPS) break
    }
    if (steps.isEmpty()) return null
    return PlanSpec(node.optString("title").trim(), steps)
}

private fun parsePlanText(lines: List<String>): PlanSpec? {
    var title = ""
    val steps = ArrayList<PlanStep>()
    for (raw in lines) {
        val line = raw.trim()
        if (line.isEmpty()) continue
        val checkbox = CHECKBOX.matchEntire(line)
        if (checkbox != null) {
            val text = cleanStep(checkbox.groupValues[2])
            if (text.isNotEmpty()) {
                val box = checkbox.groupValues[1]
                steps.add(PlanStep(text, box == "x" || box == "X" || box == "✓" || box == "✔"))
            }
            if (steps.size >= MAX_STEPS) break
            continue
        }
        val symbol = SYMBOL.matchEntire(line)
        if (symbol != null) {
            val text = cleanStep(symbol.groupValues[2])
            if (text.isNotEmpty()) {
                val sym = symbol.groupValues[1]
                val isDone = sym in "☑✅✔✓"
                val st = when {
                    isDone -> "done"
                    sym in "▸▶●" -> "in_progress"
                    else -> "pending"
                }
                steps.add(PlanStep(text, isDone, st))
            }
            if (steps.size >= MAX_STEPS) break
            continue
        }
        if (steps.isEmpty()) {
            if (PROGRESS.matches(line)) continue
            val heading = TITLE.matchEntire(line)
            if (heading != null) {
                title = heading.groupValues[1].trim()
                continue
            }
            if (TITLE_BARE.matches(line)) continue
        }
        val numbered = NUMBERED.matchEntire(line)
        if (numbered != null) {
            val text = cleanStep(numbered.groupValues[2])
            if (text.isNotEmpty()) steps.add(PlanStep(text, false))
            if (steps.size >= MAX_STEPS) break
        }
    }
    if (steps.isEmpty()) return null
    return PlanSpec(title, steps)
}

/** Drop the decoration a model puts around a step, keep the words. */
private fun cleanStep(raw: String): String = raw
    .replace("**", "")
    .replace("`", "")
    .trim()
    .trimEnd(':', '：', '。', '.', ',', '；', ';')
    .trim()

private const val MAX_STEPS = 200

/**
 * The plan as live task rows: done steps, the step currently running, the
 * failed ones and the rest still to do. The plan widget carries no per-step
 * status beyond done/not-done, so a not-done step is only "running" when the
 * turn is still streaming; that is the honest reading.
 */
fun PlanSpec.toTaskRows(streaming: Boolean): List<TaskRowState> {
    val current = steps.indexOfFirst { !it.done }
    return steps.mapIndexed { index, step ->
        TaskRowState(
            title = step.text,
            state = when {
                step.done -> "done"
                streaming && index == current -> "running"
                else -> "todo"
            },
            progress = if (!step.done && streaming && index == current) 0.55f else 0f,
        )
    }
}

/**
 * The checklist card. Read-only by design: the app has no channel to toggle a
 * step back into an extension, and faking one would desync the extension's own
 * state. Extensions mark progress themselves (`[DONE:n]`, tools, or their own
 * logic) and re-emit the widget.
 */
@Composable
fun PlanCard(
    spec: PlanSpec,
    collapsed: Boolean,
    onToggle: () -> Unit,
    onDismiss: () -> Unit,
    /** The turn is still streaming: the first open step is running. */
    streaming: Boolean = false,
    /** Active background tasks / subagents merged into the same unified card. */
    tasks: List<TaskRowState> = emptyList(),
) {
    val scheme = MaterialTheme.colorScheme
    val radius = (LocalUiPack.current.theme.cardRadius ?: LocalUiPack.current.theme.cornerRadius)
        .coerceAtLeast(10).dp
    val hasExplicitActive = spec.steps.any { it.isInProgress }
    val current = spec.steps.indexOfFirst { it.isInProgress }.takeIf { it >= 0 }
        ?: spec.steps.indexOfFirst { !it.done }
    val complete = spec.total > 0 && spec.done == spec.total
    val pct = if (spec.total > 0) (spec.done * 100 / spec.total) else 0
    val runningTasks = tasks.filter { it.state == "running" }
    var nowMs by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(runningTasks.isNotEmpty()) {
        if (runningTasks.isNotEmpty()) {
            while (true) {
                nowMs = System.currentTimeMillis()
                delay(1_000)
            }
        }
    }
    // The bar eases to its new value instead of jumping when a step lands.
    val progress by animateFloatAsState(
        targetValue = if (spec.total > 0) spec.done.toFloat() / spec.total else 0f,
        animationSpec = tween(durationMillis = 420, easing = FastOutSlowInEasing),
        label = "planProgress",
    )
    val collapseLabel = if (collapsed) {
        packText("plan.expand", "展开计划")
    } else {
        packText("plan.collapse", "收起计划")
    }
    val baseEyebrow = packText("plan.eyebrow", "计划 · {done}/{total} 步")
        .replace("{done}", spec.done.toString())
        .replace("{total}", spec.total.toString()) +
        if (spec.total > 0) " · $pct%" else ""
    val eyebrow = if (runningTasks.isNotEmpty()) {
        "$baseEyebrow · ${runningTasks.size} 个任务"
    } else {
        baseEyebrow
    }
    val stateText = when {
        runningTasks.isNotEmpty() -> "${runningTasks.size} 运行中"
        complete -> packText("plan.complete", "已完成")
        current >= 0 -> packText("plan.running", "进行中")
        else -> packText("plan.pending", "待办")
    }
    val stateColor = if (complete && runningTasks.isEmpty()) scheme.tertiary else scheme.primary
    Surface(
        color = scheme.surface,
        shape = RoundedCornerShape(radius),
        border = BorderStroke(1.dp, scheme.outline.copy(alpha = 0.9f)),
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp)
            .animateContentSize(),
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    eyebrow,
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                    modifier = Modifier
                        .weight(1f)
                        .clickable(onClickLabel = collapseLabel) { onToggle() },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Surface(
                    color = stateColor.copy(alpha = 0.16f),
                    shape = RoundedCornerShape(999.dp),
                ) {
                    Text(
                        stateText,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = stateColor,
                    )
                }
                Spacer(Modifier.width(6.dp))
                Text(
                    if (collapsed) "▸" else "▾",
                    style = MaterialTheme.typography.labelLarge,
                    color = scheme.onSurfaceVariant,
                    modifier = Modifier
                        .clickable(onClickLabel = collapseLabel) { onToggle() }
                        .padding(horizontal = 2.dp),
                )
                Text(
                    "✕",
                    style = MaterialTheme.typography.labelLarge,
                    color = scheme.onSurfaceVariant,
                    modifier = Modifier
                        .clickable(
                            onClickLabel = packText("plan.dismiss", "隐藏计划"),
                        ) { onDismiss() }
                        .padding(horizontal = 4.dp),
                )
            }
            Text(
                spec.title.ifBlank { packText("plan.title", "计划") },
                style = MaterialTheme.typography.titleSmall,
                color = scheme.onSurface,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClickLabel = collapseLabel) { onToggle() }
                    .padding(top = 3.dp),
            )
            if (collapsed) {
                val next = spec.steps.getOrNull(current)
                val planSummary = when {
                    spec.total == 0 -> ""
                    next == null -> packText("plan.done", "全部完成")
                    else -> next.text
                }
                val taskSummary = runningTasks.firstOrNull()?.title.orEmpty()
                val combined = listOf(planSummary, taskSummary)
                    .filter { it.isNotBlank() }
                    .distinct()
                    .joinToString(" · ")
                if (combined.isNotBlank()) {
                    Text(
                        combined,
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 3.dp),
                    )
                }
                return@Column
            }
            if (spec.total > 0) {
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp)
                        .height(3.dp)
                        .clip(CircleShape),
                    color = if (complete) scheme.tertiary else scheme.primary,
                    trackColor = scheme.surfaceVariant,
                )
            }
            Column(
                modifier = Modifier
                    .padding(top = 6.dp)
                    .heightIn(max = 210.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                spec.steps.forEachIndexed { index, step ->
                    if (index > 0) {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .height(1.dp)
                                .background(scheme.outline.copy(alpha = 0.45f)),
                        )
                    }
                    val isActiveStep = step.isInProgress || (!hasExplicitActive && index == current)
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        if (step.done) {
                            Box(
                                Modifier
                                    .padding(top = 1.dp)
                                    .size(16.dp)
                                    .clip(CircleShape)
                                    .background(if (step.isSkipped) scheme.surfaceVariant else scheme.tertiary),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    packIcon("check", "check"),
                                    contentDescription = null,
                                    modifier = Modifier.size(10.dp),
                                    tint = if (step.isSkipped) scheme.onSurfaceVariant else scheme.onTertiary,
                                )
                            }
                        } else if (step.isFailed) {
                            Box(
                                Modifier
                                    .padding(top = 1.dp)
                                    .size(16.dp)
                                    .clip(CircleShape)
                                    .background(scheme.error.copy(alpha = 0.2f)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text("!", style = MaterialTheme.typography.labelSmall, color = scheme.error)
                            }
                        } else if (isActiveStep) {
                            Box(
                                Modifier
                                    .padding(top = 1.dp)
                                    .size(16.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                RaySpinner(
                                    color = scheme.primary,
                                    modifier = Modifier.size(13.dp),
                                    diameter = 13.dp,
                                    strokeWidth = 1.5.dp,
                                )
                            }
                        } else {
                            Box(
                                Modifier
                                    .padding(top = 2.dp)
                                    .size(13.dp)
                                    .border(1.dp, scheme.outline.copy(alpha = 0.9f), CircleShape),
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Text(
                            step.text,
                            style = MaterialTheme.typography.bodySmall,
                            color = when {
                                step.isFailed -> scheme.error
                                step.done -> scheme.onSurfaceVariant.copy(alpha = 0.65f)
                                else -> scheme.onSurface
                            },
                            textDecoration = if (step.done) TextDecoration.LineThrough else null,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            when {
                                step.isFailed -> packText("tool.failed", "失败")
                                step.isSkipped -> "已跳过"
                                step.done -> packText("plan.complete", "已完成")
                                isActiveStep -> packText("plan.running", "进行中")
                                else -> packText("plan.pending", "待办")
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = when {
                                step.isFailed -> scheme.error
                                step.done -> scheme.onSurfaceVariant
                                isActiveStep -> scheme.primary
                                else -> scheme.onSurfaceVariant.copy(alpha = 0.7f)
                            },
                            maxLines = 1,
                        )
                    }
                }
                if (runningTasks.isNotEmpty()) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp)
                            .height(1.dp)
                            .background(scheme.outline.copy(alpha = 0.55f)),
                    )
                    Text(
                        "后台任务 · ${runningTasks.size} 运行中",
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.primary,
                        modifier = Modifier.padding(top = 2.dp, bottom = 2.dp),
                    )
                    runningTasks.forEach { task ->
                        TaskRow(task, nowMs)
                    }
                }
            }
        }
    }
}
