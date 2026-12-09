package app.chud.android

import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.material3.Surface
import androidx.compose.material3.MaterialTheme
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class MathRenderingTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context get() = compose.activity
    @Test fun inlineDisplayAndTableMathRenderAndCopyTheirExactSource() {
        val source = "## Technical notes\n\nA ratio \\(\\frac{a}{b}\\) stays in this line. Price \$5.\n\n\\[\nx=\\frac{-b\\pm\\sqrt{b^2-4ac}}{2a}\n\\]\n\n| Term | Value |\n| --- | --- |\n| Square | \$x^2\$ |\n\nCode `\\(literal\\)` stays code."
        compose.setContent { ChudTheme() { Surface(color = MaterialTheme.colorScheme.background) {
            Column(Modifier.padding(16.dp)) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) { NativeMarkdown(source, { error("Math does not open a browser") }) }
        } } } }
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("native_math", useUnmergedTree = true).fetchSemanticsNodes().size == 3 }
        compose.onNodeWithText("A ratio \\(\\frac{a}{b}\\) stays in this line. Price \$5.").assertIsDisplayed()
        compose.onNodeWithText("Code \\(literal\\) stays code.").assertIsDisplayed()
        capture("math-notes")
        compose.onNodeWithContentDescription("Math: \\frac{a}{b}", useUnmergedTree = true).performClick()
        compose.onNodeWithTag("math_source_dialog").assertIsDisplayed()
        compose.onNodeWithText("\\frac{a}{b}").assertIsDisplayed()
        capture("math-source")
        compose.onNodeWithText("Copy").performClick()
        compose.runOnUiThread {
            assertEquals("\\frac{a}{b}", context.getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.text?.toString())
        }
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithTag("math_source_dialog").assertDoesNotExist()
    }

    @Test fun streamsReuseCompletedMathAndRetractedSourceDialogsClose() {
        val first = "A ratio \\(\\frac{a}{b}\\)."
        val second = "\\[\\sqrt{x}\\]"
        val text = mutableStateOf(first)
        lateinit var worker: MathWorkerClient
        compose.setContent {
            worker = remember { MathWorkerClient(context) }
            DisposableEffect(worker) { onDispose(worker::close) }
            CompositionLocalProvider(LocalMathWorker provides worker) { ChudTheme() {
                Column { NativeMarkdown(text.value, { error("No external math action") }) }
            } }
        }
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("native_math", useUnmergedTree = true).fetchSemanticsNodes().size == 1 }
        compose.onNodeWithContentDescription("Math: \\frac{a}{b}", useUnmergedTree = true).performClick()
        compose.runOnUiThread { text.value = first + "\n\n\\[\\sqrt{" }
        compose.onNodeWithTag("math_source_dialog").assertIsDisplayed()
        compose.runOnUiThread { assertEquals(1L, worker.layoutAttempts.get()); text.value = first + "\n\n" + second }
        compose.onNodeWithText("Done").performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("native_math", useUnmergedTree = true).fetchSemanticsNodes().size == 2 }
        compose.onNodeWithContentDescription("Math: \\frac{a}{b}", useUnmergedTree = true).performClick()
        compose.runOnUiThread { text.value = second }
        compose.waitUntil(7_000) { compose.onAllNodesWithTag("math_source_dialog").fetchSemanticsNodes().isEmpty() }
        compose.runOnUiThread { assertEquals(2L, worker.layoutAttempts.get()) }
        compose.onAllNodesWithTag("native_math", useUnmergedTree = true).assertCountEquals(1)
    }

    @Test fun fontScaleChangesResizeMathWithoutParsingTheSameFormulaAgain() {
        val scale = mutableFloatStateOf(1f)
        lateinit var worker: MathWorkerClient
        var firstPixels = 0f
        var latestPixels = 0f
        compose.setContent {
            worker = remember { MathWorkerClient(context) }
            DisposableEffect(worker) { onDispose(worker::close) }
            val density = LocalDensity.current
            CompositionLocalProvider(LocalMathWorker provides worker, LocalDensity provides Density(density.density, scale.floatValue)) {
                ChudTheme() {
                    latestPixels = with(LocalDensity.current) { MaterialTheme.typography.bodyLarge.fontSize.toPx() }
                    if (firstPixels == 0f) firstPixels = latestPixels
                    Surface(color = MaterialTheme.colorScheme.background) { NativeMarkdown("Inline \\(x^2\\) here.", {}) }
                }
            }
        }
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("native_math", useUnmergedTree = true).fetchSemanticsNodes().size == 1 }
        val initial = compose.onNodeWithTag("native_math", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        compose.runOnUiThread { scale.floatValue = 1.8f }
        compose.waitForIdle()
        val scaled = compose.onNodeWithTag("native_math", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val ratio = latestPixels / firstPixels
        assertTrue("initial=$initial scaled=$scaled SP ratio=$ratio", scaled.width / initial.width in (ratio - 0.12f)..(ratio + 0.12f))
        assertTrue("initial=$initial scaled=$scaled SP ratio=$ratio", scaled.height / initial.height in (ratio - 0.12f)..(ratio + 0.12f))
        compose.runOnUiThread { assertEquals(1L, worker.layoutAttempts.get()) }
    }

    @Test fun unavailableInlineMathKeepsExactSourceAndRetriesOnlyWhenRequested() {
        val latex = "\\unknownChudMathCommand{x}"
        lateinit var worker: MathWorkerClient
        compose.setContent {
            worker = remember { MathWorkerClient(context) }
            DisposableEffect(worker) { onDispose(worker::close) }
            CompositionLocalProvider(LocalMathWorker provides worker) { ChudTheme() {
                Surface(color = MaterialTheme.colorScheme.background) { NativeMarkdown("Invalid \\($latex\\).", {}) }
            } }
        }
        compose.waitUntil(15_000) { compose.onAllNodesWithText("Preview unavailable · source").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Preview unavailable · source").performClick()
        compose.onNodeWithText(latex).assertIsDisplayed()
        compose.onNodeWithText("Copy").performClick()
        compose.runOnUiThread {
            assertEquals(latex, context.getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.text?.toString())
            assertEquals(1L, worker.layoutAttempts.get())
        }
        compose.onNodeWithText("Retry preview").performClick()
        compose.waitUntil(15_000) { worker.layoutAttempts.get() == 2L && compose.onAllNodesWithText("Preview unavailable · source").fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodesWithTag("native_math", useUnmergedTree = true).assertCountEquals(0)
    }

    @OptIn(ExperimentalTestApi::class)
    private fun capture(scene: String) {
        if (InstrumentationRegistry.getArguments().getString("fixture-preview") != "true") return
        val image = compose.onRoot().captureToImage().asAndroidBitmap()
        File(context.cacheDir, "chud-fixture-$scene.png").outputStream().use { assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }
}
