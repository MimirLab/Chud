package app.chud.android

import android.graphics.Bitmap
import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.io.ByteArrayOutputStream

private val paper = Color(0xFFF8F7F0)
private val ink = Color(0xFF202820)
private const val strokeRatio = 0.008f

@Composable
internal fun ComposerSketch(busy: Boolean, error: String?, close: () -> Unit, attach: (List<List<Offset>>) -> Unit) {
    val strokes = remember { mutableStateListOf<List<Offset>>() }
    var current by remember { mutableStateOf<List<Offset>>(emptyList()) }
    AlertDialog(
        onDismissRequest = { if (!busy) close() },
        title = { Text("Sketch") },
        text = {
            Column {
                Canvas(
                    Modifier.fillMaxWidth().aspectRatio(4f / 3f).clip(RoundedCornerShape(10.dp)).background(paper)
                        .testTag("composer_sketch_canvas").semantics { contentDescription = "Drawing area" }
                        .pointerInput(busy) {
                            if (busy) return@pointerInput
                            awaitEachGesture {
                                fun normalized(point: Offset) = Offset(
                                    (point.x / size.width).coerceIn(0f, 1f),
                                    (point.y / size.height).coerceIn(0f, 1f),
                                )
                                val first = awaitFirstDown()
                                first.consume()
                                val stroke = mutableStateListOf(normalized(first.position))
                                current = stroke
                                do {
                                    val change = awaitPointerEvent().changes.firstOrNull { it.id == first.id } ?: break
                                    if (change.position != change.previousPosition) stroke.add(normalized(change.position))
                                    change.consume()
                                } while (change.pressed)
                                strokes.add(stroke.toList())
                                current = emptyList()
                            }
                        },
                ) {
                    val width = size.width * strokeRatio
                    (strokes + listOf(current)).forEach { stroke ->
                        if (stroke.isNotEmpty()) drawPath(
                            stroke.path(size.width, size.height), ink, style = Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round),
                        )
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(enabled = !busy && strokes.isNotEmpty(), onClick = { strokes.removeAt(strokes.lastIndex) }) { Text("Undo") }
                    TextButton(enabled = !busy && strokes.isNotEmpty(), onClick = strokes::clear) { Text("Clear") }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && strokes.isNotEmpty(), onClick = { attach(strokes.toList()) }) { Text("Attach sketch") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = close) { Text("Cancel") } },
    )
}

internal fun sketchPng(strokes: List<List<Offset>>): ByteArray {
    val bitmap = Bitmap.createBitmap(1200, 900, Bitmap.Config.ARGB_8888)
    try {
        val canvas = android.graphics.Canvas(bitmap)
        val width = bitmap.width.toFloat()
        val height = bitmap.height.toFloat()
        val brush = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ink.toArgb()
            style = Paint.Style.STROKE
            strokeWidth = width * strokeRatio
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        canvas.drawColor(paper.toArgb())
        strokes.forEach { canvas.drawPath(it.path(width, height).asAndroidPath(), brush) }
        return ByteArrayOutputStream().use { output ->
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
            output.toByteArray()
        }
    } finally {
        bitmap.recycle()
    }
}

private fun List<Offset>.path(width: Float, height: Float): Path = Path().apply {
    val start = first()
    moveTo(start.x * width, start.y * height)
    if (this@path.size == 1) lineTo(start.x * width + 0.1f, start.y * height)
    for (index in 1 until this@path.size) lineTo(this@path[index].x * width, this@path[index].y * height)
}
