package app.chud.android

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import app.chud.core.ConversationImage
import app.chud.core.CitationAnchor
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class NativeTableTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val book = "A Practical Guide to Building Reliable Systems"
    private val description = "Explains how independent components coordinate, recover from interruptions and remain responsive while the user changes tasks."
    private fun books(tail: String = "") = "| Priority | Book | How it helps |\n| ---: | --- | --- |\n| 1 | [$book](https://example.org/book) | $description$tail |"

    @Composable private fun Page(content: @Composable () -> Unit) {
        ChudTheme() { Surface(color = MaterialTheme.colorScheme.background) {
            Column(Modifier.width(360.dp).padding(12.dp).verticalScroll(rememberScrollState())) { content() }
        } }
    }

    @Test fun wideProseDefaultsToReadableRowsAndGridCompactsThePriorityColumn() {
        var opened: String? = null
        compose.setContent { Page { NativeMarkdown(books(), { opened = it }) } }
        compose.onNodeWithTag("table_rows").assertIsDisplayed()
        compose.onNodeWithText(description).assertIsDisplayed()
        compose.onNodeWithText(book).performFirstLinkClick()
        compose.runOnIdle { assertEquals("https://example.org/book", opened) }
        val field = compose.onNodeWithTag("table_field_1_2").fetchSemanticsNode().boundsInRoot
        val container = compose.onNodeWithTag("native_table").fetchSemanticsNode().boundsInRoot
        assertTrue("Prose uses almost the whole phone width", field.width > container.width * .85f)
        capture("table-rows")
        compose.onNodeWithText("Table", substring = false).performClick()
        val priority = compose.onNodeWithTag("table_cell_0_0").fetchSemanticsNode().boundsInRoot
        val title = compose.onNodeWithTag("table_cell_0_1").fetchSemanticsNode().boundsInRoot
        assertTrue("Short priority is less than half a prose column", priority.width < title.width * .5f)
        assertTrue("Prose has more than half a viewport", title.width > container.width * .5f)
        compose.onNodeWithContentDescription("Previous table columns").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Next table columns").assertIsEnabled().performClick()
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Previous table columns").assertIsEnabled()
        capture("table-grid")
        compose.onNodeWithContentDescription("Next table columns").performClick()
        compose.onNodeWithText(description).assertIsDisplayed()
        compose.onNodeWithContentDescription("Next table columns").assertIsNotEnabled()
    }

    @Test fun compactNumericTablesFitWithoutNavigationAndRetainRightAlignment() {
        compose.setContent { Page { NativeMarkdown("| Item | Count | Rate |\n| --- | ---: | ---: |\n| Alpha | 12 | 0.5 |\n| Beta | 7 | 2.0 |", {}) } }
        compose.onNodeWithTag("table_grid").assertIsDisplayed()
        compose.onNodeWithText("Rows", substring = false).assertDoesNotExist()
        compose.onNodeWithContentDescription("Next table columns").assertDoesNotExist()
        compose.onNodeWithText("2.0").assertIsDisplayed()
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("2.0").performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertEquals(TextAlign.Right, layouts.single().layoutInput.style.textAlign)
        val cell = compose.onNodeWithTag("table_cell_1_1").fetchSemanticsNode().boundsInRoot
        val next = compose.onNodeWithTag("table_cell_2_1").fetchSemanticsNode().boundsInRoot
        assertEquals(cell.left, next.left, .01f)
        assertEquals(cell.width, next.width, .01f)
        capture("table-numbers")
    }

    @Test fun streamedRevisionsRetainAnExplicitViewAndPanWhileLargeFontsReflowRows() {
        var source by mutableStateOf(books())
        var scale by mutableFloatStateOf(1f)
        compose.setContent {
            val actual = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(actual.density, scale)) { Page { NativeMarkdown(source, {}) } }
        }
        compose.onNodeWithText("Table", substring = false).performClick()
        compose.onNodeWithContentDescription("Next table columns").performClick()
        fun pan() = compose.onNodeWithTag("table_grid").fetchSemanticsNode().config[SemanticsProperties.HorizontalScrollAxisRange].value()
        val x = pan()
        assertTrue(x > 0)
        compose.runOnIdle { source = books(" More material arrives while streaming.") + "\n| 2 | Another complete book title with details | A second long description that stays available alongside the first as the stream grows. |" }
        compose.onNodeWithTag("table_grid").assertIsDisplayed()
        compose.onNodeWithContentDescription("Previous table columns").assertIsEnabled()
        assertEquals(x, pan(), 1f)
        compose.onNodeWithText("Rows", substring = false).performClick()
        compose.runOnIdle { scale = 1.8f }
        compose.onNodeWithText(book).assertIsDisplayed()
        compose.onNodeWithText("Another complete book title with details").performScrollTo().assertIsDisplayed()
        compose.runOnIdle { source = books(" Revised after removal.") }
        compose.onNodeWithTag("table_rows").assertExists()
        compose.onNodeWithText("Another complete book title with details").assertDoesNotExist()
        compose.onNodeWithText("$description Revised after removal.").performScrollTo().assertIsDisplayed()
        capture("table-large-text")
    }

    @Test fun mathAndQualifiedImagesKeepTheirActionsInBothTableViews() {
        val image = ConversationImage("sandbox:/mnt/data/synthetic.png", 100, 60, alt = "Synthetic plot")
        var opened: String? = null
        var imageOpened = false
        val source = "| Item | Description | Figure |\n| --- | --- | --- |\n| \\(x^2\\) | [$book](sandbox:/mnt/data/synthetic.txt) | ![Synthetic plot](sandbox:/mnt/data/synthetic.png) |"
        compose.setContent { Page { NativeMarkdown(source, { opened = it }, fileLinks = setOf("sandbox:/mnt/data/synthetic.txt"), images = listOf(image),
            renderInlineImage = { Text(it.alt.orEmpty(), Modifier.height(60.dp).testTag("synthetic_table_image").clickable { imageOpened = true }) }) } }
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("native_math", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Math: x^2", useUnmergedTree = true).performClick()
        compose.onNodeWithTag("math_source_dialog").assertIsDisplayed()
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithTag("synthetic_table_image").assertIsDisplayed().performClick()
        compose.onNodeWithText(book).performFirstLinkClick()
        compose.runOnIdle { assertEquals("sandbox:/mnt/data/synthetic.txt", opened); assertTrue(imageOpened); imageOpened = false }
        compose.onNodeWithText("Table", substring = false).performClick()
        compose.onNodeWithContentDescription("Math: x^2", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithContentDescription("Next table columns").performClick()
        compose.onNodeWithTag("synthetic_table_image").assertIsDisplayed().performClick()
        compose.runOnIdle { assertTrue(imageOpened) }
    }

    @Test fun tableCitationsKeepTheirExactSourceAnchorThroughViewSwitches() {
        val marker = "\uE200cite\uE202turn0search0\uE201"
        val source = books(" $marker")
        val start = source.indexOf(marker)
        var citation: Int? = null
        compose.setContent { Page { NativeMarkdown(source, {}, citations = listOf(CitationAnchor(start, start + marker.length, 4, marker)), openCitation = { citation = it }) } }
        compose.onNodeWithText("$description 〔5〕").performFirstLinkClick()
        compose.runOnIdle { assertEquals(4, citation); citation = null }
        compose.onNodeWithText("Table", substring = false).performClick()
        compose.onNodeWithContentDescription("Next table columns").performClick()
        compose.onNodeWithContentDescription("Next table columns").performClick()
        compose.onNodeWithText("$description 〔5〕").performFirstLinkClick()
        compose.runOnIdle { assertEquals(4, citation) }
    }

    @OptIn(ExperimentalTestApi::class)
    private fun capture(scene: String) {
        if (InstrumentationRegistry.getArguments().getString("fixture-preview") != "true") return
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        File(compose.activity.cacheDir, "chud-fixture-$scene.png").outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }
}
