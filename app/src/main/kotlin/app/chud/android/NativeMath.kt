package app.chud.android

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import app.chud.core.MathFormula
import io.ratex.DisplayList
import io.ratex.DisplayItem
import io.ratex.RaTeXFontLoader
import io.ratex.RaTeXRenderer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal val LocalMathWorker = staticCompositionLocalOf<MathWorkerClient?> { null }
internal data class MathPreview(val layout: DisplayList?)

@Composable
internal fun rememberMathWorker(): MathWorkerClient {
    LocalMathWorker.current?.let { return it }
    val context = LocalContext.current
    val worker = remember(context) { MathWorkerClient(context) }
    DisposableEffect(worker) { onDispose(worker::close) }
    return worker
}

@Composable
internal fun rememberMathPreviews(formulas: Set<MathFormula>, color: Int, worker: MathWorkerClient, revision: Int): MutableMap<MathFormula, MathPreview> {
    val context = LocalContext.current.applicationContext
    val results = remember(worker, color) { mutableStateMapOf<MathFormula, MathPreview>() }
    LaunchedEffect(formulas, worker, color, revision) {
        results.keys.retainAll(formulas)
        for (formula in formulas) if (formula !in results) {
            val layout = try {
                val parsed = worker.layout(formula, color)
                withContext(Dispatchers.Default) {
                    RaTeXFontLoader.ensureLoaded(context)
                    require(parsed.items.filterIsInstance<DisplayItem.GlyphPath>().all { RaTeXFontLoader.getTypeface(it.font) != null })
                }
                parsed
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { null }
            results[formula] = MathPreview(layout)
        }
    }
    return results
}

internal fun mathRenderer(layout: DisplayList?, pixels: Float): RaTeXRenderer? {
    if (layout == null || !pixels.isFinite() || pixels <= 0) return null
    return RaTeXRenderer(layout, pixels, RaTeXFontLoader::getTypeface).takeIf {
        it.widthPx in 0f..32_000f && it.totalHeightPx in 0f..4_000f
    }
}

@Composable
internal fun MathCanvas(renderer: RaTeXRenderer, formula: MathFormula, openSource: (() -> Unit)?) {
    val density = LocalDensity.current
    val width = with(density) { (renderer.widthPx + 2).toDp() }
    val height = with(density) { renderer.totalHeightPx.coerceAtLeast(1f).toDp() }
    Canvas(Modifier.requiredSize(width, height).testTag("native_math")
        .semantics { contentDescription = "Math: ${formula.latex}" }
        .then(if (openSource != null) Modifier.clickable(onClickLabel = "Show LaTeX source", onClick = openSource) else Modifier)) {
        drawIntoCanvas { canvas -> renderer.draw(canvas.nativeCanvas) }
    }
}

@Composable
internal fun MathPanel(source: String, formula: MathFormula?, preview: MathPreview?, openSource: () -> Unit) {
    val pixels = with(LocalDensity.current) { MaterialTheme.typography.bodyLarge.fontSize.toPx() }
    val renderer = remember(preview, pixels) { mathRenderer(preview?.layout, pixels) }
    if (renderer != null && formula != null) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 6.dp)) { MathCanvas(renderer, formula, openSource) }
    } else {
        Text(source, modifier = Modifier.horizontalScroll(rememberScrollState()), fontFamily = FontFamily.Monospace,
            style = MaterialTheme.typography.bodyMedium)
        TextButton(onClick = openSource) { Text(if (preview == null) "Math source" else "Preview unavailable · source") }
    }
}

@Composable
internal fun MathSourceDialog(source: String, formula: MathFormula?, failed: Boolean, retry: () -> Unit, close: () -> Unit) {
    val context = LocalContext.current
    AlertDialog(onDismissRequest = close, modifier = Modifier.testTag("math_source_dialog"),
        title = { Text("LaTeX source") },
        text = { SelectionContainer {
            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                Text(formula?.latex ?: source, fontFamily = FontFamily.Monospace, modifier = Modifier.horizontalScroll(rememberScrollState()))
            }
        } },
        dismissButton = { Row {
            if (failed && formula != null) TextButton(onClick = retry) { Text("Retry preview") }
            TextButton(onClick = { copyChatText(context, "LaTeX source", formula?.latex ?: source) }) { Text("Copy") }
        } },
        confirmButton = { TextButton(onClick = close) { Text("Done") } },
    )
}
