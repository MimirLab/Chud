package app.chud.android

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.chud.core.provider.*

@Composable
internal fun NativeActivityTimeline(rows: List<ActivityRow>, live: Boolean, openLink: (String) -> Unit,
                                    modifier: Modifier = Modifier, clock: ActivityClock = ActivityClock(), finished: Boolean = false,
                                    openAgent: ((ProviderActivity) -> Boolean)? = null) {
    if (rows.isEmpty() && !live && !clock.completed) return
    var expansion by remember { mutableStateOf<Boolean?>(null) }
    val expanded = expansion ?: live
    val initiallyLive = remember { live }
    val groupExpansion = remember { mutableStateMapOf<String, Boolean>() }
    var selected by remember { mutableStateOf<String?>(null) }
    var agentNotice by remember(selected) { mutableStateOf<String?>(null) }
    val duration = clock.durationMs?.let(::activityDuration)
    val label = when {
        clock.state == ActivityState.INTERRUPTED -> listOfNotNull("Stopped", duration).joinToString(" ")
        clock.state == ActivityState.FAILED -> "Work interrupted"
        clock.completed || finished -> listOfNotNull("Worked", duration).joinToString(" ")
        live -> "Thinking"
        else -> "Activity"
    }
    val parents = remember(rows) { rows.mapIndexedNotNull { i, row ->
        row.entry.activity.key.takeIf { rows.getOrNull(i + 1)?.depth?.let { it > row.depth } == true }
    }.toSet() }
    val visible = buildList {
        var hiddenAt: Int? = null
        for (row in rows) {
            if (hiddenAt?.let { row.depth > it } == true) continue
            hiddenAt = null
            add(row)
            if (row.entry.activity.key in parents && !(groupExpansion[row.entry.activity.key] ?: initiallyLive)) hiddenAt = row.depth
        }
    }
    val guide = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)
    Column(modifier.fillMaxWidth().testTag("native_activity")) {
        Row(Modifier.fillMaxWidth().heightIn(min = 44.dp)
            .clickable(enabled = rows.isNotEmpty()) { expansion = !expanded }
            .semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" }
            .testTag("activity_toggle").padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (live && !clock.completed) CircularProgressIndicator(Modifier.padding(end = 10.dp).size(14.dp), strokeWidth = 1.5.dp)
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (rows.isNotEmpty()) Text(if (expanded) "⌄" else "›", Modifier.padding(horizontal = 8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (expanded && rows.isNotEmpty()) Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp).testTag("activity_rows"), contentPadding = PaddingValues(vertical = 4.dp)) {
                items(visible, key = { it.entry.activity.key }) { row ->
                    val item = row.entry.activity
                    val parent = item.key in parents
                    val childrenOpen = groupExpansion[item.key] ?: initiallyLive
                    val depth = row.depth.coerceAtMost(6)
                    Row(Modifier.fillMaxWidth().drawBehind {
                        for (level in 1..depth) {
                            val x = (8 + (level - 1) * 14).dp.toPx()
                            drawLine(guide, Offset(x, 0f), Offset(x, size.height), 1.dp.toPx())
                        }
                    }.padding(start = (8 + depth * 14).dp, end = 2.dp, top = 4.dp, bottom = 4.dp)
                        .testTag("activity_${item.key}"), verticalAlignment = Alignment.Top) {
                        Column(Modifier.weight(1f).clickable {
                            if (parent) groupExpansion[item.key] = !childrenOpen else selected = item.key
                        }.semantics { if (parent) stateDescription = if (childrenOpen) "Expanded" else "Collapsed" }
                            .padding(vertical = 8.dp, horizontal = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (parent) Text(if (childrenOpen) "⌄" else "›", color = MaterialTheme.colorScheme.onSurfaceVariant)
                                else if (live && item.state in setOf(ActivityState.ACTIVE, ActivityState.WAITING))
                                    CircularProgressIndicator(Modifier.padding(top = 3.dp).size(12.dp), strokeWidth = 1.5.dp)
                                val summary = item.kind == ActivityKind.SUMMARY && item.text != null
                                Text(if (summary) requireNotNull(item.text) else item.title,
                                    style = if (item.kind == ActivityKind.GROUP) MaterialTheme.typography.titleSmall else MaterialTheme.typography.bodyMedium,
                                    color = if (item.state == ActivityState.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = if (summary) 8 else 3, overflow = TextOverflow.Ellipsis)
                            }
                            if (item.kind != ActivityKind.SUMMARY) item.text?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                            if (item.resources.isNotEmpty()) TextButton(onClick = { selected = item.key }, contentPadding = PaddingValues(horizontal = 4.dp)) {
                                Text("Sources (${item.resources.size})")
                            }
                        }
                        WorkspaceIconButton(WorkspaceGlyph.OPTIONS, "Inspect ${item.title} activity", { selected = item.key })
                    }
                }
            }
        }
    }
    rows.firstOrNull { it.entry.activity.key == selected }?.entry?.let { entry ->
        val item = entry.activity
        AlertDialog(onDismissRequest = { selected = null }, title = { Text("Activity details") }, text = {
            SelectionContainer {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    ActivityDetail("Activity", item.title)
                    ActivityDetail("Status", activityLabel(item.state, live))
                    item.text?.let { NativeMarkdown(it, openLink) }
                    item.requestText?.let { ActivityDetail("Task instructions", it) }
                    if (item.kind == ActivityKind.AGENT && openAgent != null) {
                        TextButton(onClick = {
                            if (openAgent(item)) selected = null
                            else agentNotice = "Agent details aren’t available for this saved activity yet."
                        }) { Text("Open agent thread") }
                        agentNotice?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                    item.model?.let { ActivityDetail("Model", it) }
                    clock.durationMs?.let { ActivityDetail("Time worked", activityDuration(it)) }
                    for (query in item.queries) ActivityDetail("Search query", query)
                    for (source in item.resources) {
                        TextButton(onClick = { openLink(source.url) }) { Text(source.title) }
                    }
                }
            }
        }, confirmButton = { TextButton(onClick = { selected = null }) { Text("Close activity") } })
    }
}

internal fun activityDuration(milliseconds: Long): String {
    val seconds = (milliseconds / 1000).coerceAtLeast(0)
    return listOfNotNull((seconds / 3600).takeIf { it > 0 }?.let { "${it}h" },
        (seconds / 60 % 60).takeIf { it > 0 }?.let { "${it}m" },
        (seconds % 60).takeIf { it > 0 || seconds == 0L }?.let { "${it}s" }).joinToString(" ")
}

private fun activityLabel(state: ActivityState, live: Boolean): String = when (state) {
    ActivityState.ACTIVE -> if (live) "Working" else "Last seen working"
    ActivityState.WAITING -> if (live) "Waiting" else "Last seen waiting"
    ActivityState.REQUESTED -> "Request sent"
    ActivityState.INACTIVE -> "Inactive"
    ActivityState.COMPLETE -> "Complete"
    ActivityState.FAILED -> "Failed"
    ActivityState.INTERRUPTED -> "Interrupted"
    ActivityState.UNKNOWN -> "Status unavailable"
}

@Composable
private fun ActivityDetail(title: String, value: String) {
    Column {
        Text(title, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}
