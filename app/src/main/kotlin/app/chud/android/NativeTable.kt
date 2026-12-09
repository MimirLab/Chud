package app.chud.android

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

/** Presentation only: both views render the same rich AST cells and their existing actions. */
@Composable
internal fun NativeTable(
    measuredCells: List<List<Int>>, hasHeader: Boolean,
    header: @Composable (Int) -> Unit,
    cell: @Composable (Int, Int) -> Unit,
    preferenceKey: String? = null,
) {
    val columns = measuredCells.maxOfOrNull { it.size } ?: return
    if (columns == 0) return
    val density = LocalDensity.current
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    // An explicit view choice and pan position survive streamed AST revisions.
    var rowChoice by remember(preferenceKey) { mutableStateOf<TableLayout?>(null) }
    val preferences = LocalTableLayoutPreferences.current
    val reader = LocalTableLayoutReader.current
    val choice = preferenceKey?.let { reader?.choice(it) } ?: rowChoice
    val layout = choice ?: preferences?.defaultLayout ?: TableLayout.AUTOMATIC
    fun select(value: TableLayout) {
        if (reader != null && preferenceKey != null) reader.select(preferenceKey, value) else rowChoice = value
    }
    BoxWithConstraints(Modifier.fillMaxWidth().testTag("native_table")) {
        val viewport = constraints.maxWidth
        val padding = with(density) { 16.dp.roundToPx() }
        val minimum = with(density) { 48.dp.roundToPx() }
        val maximum = with(density) { maxOf(180.dp, minOf(320.dp, maxWidth * .8f)).roundToPx() }
        val widths = remember(measuredCells, viewport, minimum, maximum, padding) {
            List(columns) { column ->
                ((measuredCells.maxOfOrNull { it.getOrNull(column) ?: 0 } ?: 0) + padding).coerceIn(minimum, maximum)
            }
        }
        val total = widths.sum()
        val overflow = total > viewport
        val prose = overflow && total > viewport * 1.3f && widths.count { it > viewport * .5f } >= 2
        val rows = when (layout) { TableLayout.AUTOMATIC -> prose; TableLayout.ROWS -> true; TableLayout.TABLE -> false }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (overflow || choice != null || preferences != null) {
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    SegmentedButton(selected = !rows, onClick = { select(TableLayout.TABLE) }, shape = SegmentedButtonDefaults.itemShape(0, 2)) { Text("Table") }
                    SegmentedButton(selected = rows, onClick = { select(TableLayout.ROWS) }, shape = SegmentedButtonDefaults.itemShape(1, 2)) { Text("Rows") }
                }
            }
            if (rows) {
                Column(Modifier.fillMaxWidth().testTag("table_rows"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val start = if (hasHeader) 1 else 0
                    for (row in start until measuredCells.size) {
                        Column(Modifier.fillMaxWidth().border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp))
                            .padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            for (column in 0 until columns) {
                                val labelWidth = if (hasHeader) (measuredCells[0].getOrNull(column) ?: 0) + padding else viewport
                                val valueWidth = (measuredCells[row].getOrNull(column) ?: 0) + padding
                                val inline = hasHeader && labelWidth + valueWidth + padding * 2 < viewport
                                if (inline) {
                                    Row(Modifier.fillMaxWidth().testTag("table_field_${row}_$column"),
                                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Box(Modifier.width(with(density) { labelWidth.toDp() })) { header(column) }
                                        Box(Modifier.width(with(density) { valueWidth.toDp() })) { cell(row, column) }
                                    }
                                } else {
                                    Column(Modifier.fillMaxWidth().testTag("table_field_${row}_$column"), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        if (hasHeader) header(column) else Text("Column ${column + 1}", style = MaterialTheme.typography.labelMedium)
                                        cell(row, column)
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                Column(Modifier.horizontalScroll(scroll).testTag("table_grid").semantics {
                    collectionInfo = CollectionInfo(measuredCells.size, columns)
                }) {
                    measuredCells.forEachIndexed { row, _ ->
                        Row(Modifier.height(IntrinsicSize.Min)) {
                            widths.forEachIndexed { column, width ->
                                Column(Modifier.width(with(density) { width.toDp() }).fillMaxHeight()
                                    .background(if (hasHeader && row == 0) MaterialTheme.colorScheme.surfaceContainer else MaterialTheme.colorScheme.surface)
                                    .border(.5.dp, MaterialTheme.colorScheme.outlineVariant)
                                    .testTag("table_cell_${row}_$column")
                                    .semantics { collectionItemInfo = CollectionItemInfo(row, 1, column, 1) }
                                    .padding(8.dp)) { cell(row, column) }
                            }
                        }
                    }
                }
                if (overflow) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        val first = widths.runningFold(0, Int::plus).dropLast(1).indexOfLast { it <= scroll.value }.coerceAtLeast(0)
                        Text("Column ${first + 1} of $columns · Swipe", Modifier.weight(1f),
                            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        val steps = (widths.runningFold(0, Int::plus).dropLast(1) + scroll.maxValue).map { it.coerceAtMost(scroll.maxValue) }.distinct()
                        IconButton(enabled = scroll.value > 0, onClick = {
                            scope.launch { scroll.animateScrollTo(steps.lastOrNull { it < scroll.value - 1 } ?: 0) }
                        }, modifier = Modifier.semantics { contentDescription = "Previous table columns" }) { Text("‹", fontSize = 26.sp) }
                        IconButton(enabled = scroll.value < scroll.maxValue, onClick = {
                            scope.launch { scroll.animateScrollTo(steps.firstOrNull { it > scroll.value + 1 } ?: scroll.maxValue) }
                        }, modifier = Modifier.semantics { contentDescription = "Next table columns" }) { Text("›", fontSize = 26.sp) }
                    }
                }
            }
        }
    }
}
