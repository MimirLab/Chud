package app.chud.android

import android.graphics.Bitmap
import android.content.res.Configuration
import android.view.ContextThemeWrapper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import app.chud.core.ConversationBlock
import app.chud.core.WritingDocument
import app.chud.core.provider.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File

class NativeWritingDocumentTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val body = "# Workshop notes\n\nA synthetic document for Chud.\n\n## Next steps\n\n" + (1..14).joinToString("\n\n") { "Step $it: build, check and improve the harness." } +
        "\n\n## Finish\n\nThe final synthetic paragraph."
    private fun reply(saved: String?, malformed: Boolean = false, tail: String = "", library: String? = null): app.chud.core.ConversationMessage {
        val record = JSONObject().put("index", "0").put("id", "doc").put("title", "Workshop notes").put("content", saved)
        if (library != null) record.put("library_file_id", library)
        if (malformed) record.put("content", 7)
        val source = JSONObject().put("id", "synthetic-writing-message").put("author", JSONObject().put("role", "assistant"))
            .put("channel", "final").put("status", "finished_successfully").put("end_turn", true)
            .put("content", JSONObject().put("content_type", "text").put("parts", JSONArray().put("Here is the document.\n\n:::writing{id=\"doc\" title=\"Original draft\"}\nOld draft\n:::" + tail)))
            .put("metadata", JSONObject().put("writing_blocks", JSONObject().put("doc", record)))
        return ProviderResponse.parse(JSONObject().put("scope", "a".repeat(64)).put("payload", JSONObject().put("message", source)).toString()).streamMessage()
    }

    @Test fun emailCardShowsTheCurrentSummaryAndItsNativeReaderShowsAllHeaders() {
        val record = JSONObject().put("id", "mail").put("index", 0).put("variant", "email").put("title", "Workshop update")
            .put("content", "Hello,\n\nThe next workshop build is ready for testing.\n\nThanks,\nA fictional sender")
            .put("metadata", JSONObject().put("subject", "Workshop update").put("recipient", "reader@example.test")
                .put("cc", "copy@example.test").put("bcc", "quiet@example.test"))
        val source = JSONObject().put("id", "synthetic-email-message").put("author", JSONObject().put("role", "assistant"))
            .put("channel", "final").put("status", "finished_successfully").put("end_turn", true)
            .put("content", JSONObject().put("content_type", "text").put("parts", JSONArray().put(
                ":::writing{id=\"mail\" variant=\"email\" subject=\"Obsolete subject\" recipient=\"old@example.test\"}\nOld body\n:::")))
            .put("metadata", JSONObject().put("writing_blocks", JSONObject().put("mail", record)))
        val message = ProviderResponse.parse(JSONObject().put("scope", "a".repeat(64))
            .put("payload", JSONObject().put("message", source)).toString()).streamMessage()
        val block = message.blocks.single()
        compose.setContent { ChudTheme {
            var selected by remember { mutableStateOf(false) }
            Surface(Modifier.fillMaxSize()) { Column(Modifier.padding(16.dp)) {
                MessageContent(message, {}, null, {}, {}, { _, _ -> selected = true })
            } }
            if (selected) NativeWritingDocument(block, block.documents.single(), {}, { selected = false })
        } }
        compose.onNodeWithText("Email draft").assertIsDisplayed()
        compose.onAllNodesWithText("Workshop update").assertCountEquals(1)
        compose.onNodeWithText("reader@example.test").assertIsDisplayed()
        compose.onNodeWithText("copy@example.test").assertDoesNotExist()
        compose.onNodeWithText("quiet@example.test").assertDoesNotExist()
        compose.onNodeWithText("Obsolete subject").assertDoesNotExist()
        compose.onNodeWithText("Open").performClick()
        compose.onNodeWithText("copy@example.test").assertIsDisplayed()
        compose.onNodeWithText("quiet@example.test").assertIsDisplayed()
        compose.onNodeWithText("Hide email headers").performClick()
        compose.onNodeWithTag("writing_email_headers").assertDoesNotExist()
        compose.onNodeWithText("Show email headers").performClick()
        compose.onNode(hasText("The next workshop build is ready for testing.") and
            hasAnyAncestor(hasTestTag("writing_document"))).assertIsDisplayed()
        if (InstrumentationRegistry.getArguments().getString("fixture-preview") == "true") {
            File(compose.activity.cacheDir, "chud-fixture-writing-email.png").outputStream().use {
                compose.onNodeWithTag("writing_document").captureToImage().asAndroidBitmap()
                    .compress(Bitmap.CompressFormat.PNG, 100, it)
            }
        }
    }

    @Test fun savedWritingOpensInNativeChromeWithContentsAndNoOldDraftOrRawMarkers() {
        var message by mutableStateOf(reply(body))
        compose.setContent { ChudTheme() {
                var selected by remember { mutableStateOf<WritingDocument?>(null) }
                val block = message.blocks.single()
                Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.fillMaxWidth().padding(16.dp).testTag("writing_fixture")) {
                        MessageContent(message, { error("No fixture navigation") }, null, {}, {}, { _, doc -> selected = doc })
                    }
                }
                if (selected != null) NativeWritingDocument(block, block.documents.single(), { error("No fixture link") }, { selected = null })
        } }
        compose.onNodeWithText("Document").assertIsDisplayed()
        compose.onNodeWithText("Old draft").assertDoesNotExist()
        compose.onNodeWithText(":::writing", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Open").performClick()
        compose.onNodeWithTag("writing_document").assertIsDisplayed()
        compose.onNodeWithContentDescription("Copy document").assertIsDisplayed()
        compose.onNodeWithContentDescription("Download document").assertIsDisplayed()
        compose.onNodeWithTag("writing_contents").performClick()
        compose.onNode(hasText("Finish") and hasClickAction()).performClick()
        compose.onNode(hasText("The final synthetic paragraph.") and hasAnyAncestor(hasTestTag("writing_document"))).assertIsDisplayed()
        if (InstrumentationRegistry.getArguments().getString("fixture-preview") == "true") File(compose.activity.cacheDir, "chud-fixture-writing.png").outputStream().use {
            compose.onNodeWithTag("writing_document").captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        compose.onNode(hasText("Done") and hasAnyAncestor(hasTestTag("writing_document"))).performClick()
        compose.onNodeWithTag("writing_document").assertDoesNotExist()
        compose.runOnIdle { message = reply("# Updated document\n\nNew saved text") }
        compose.onNodeWithText("Open").performClick()
        compose.onNode(hasText("New saved text") and hasAnyAncestor(hasTestTag("writing_document"))).assertIsDisplayed()
        compose.onNodeWithText("A synthetic document for Chud.").assertDoesNotExist()
    }

    @Test fun unreadableOverridesRetractOldContentAndDisableOpeningAndSpeech() {
        var message by mutableStateOf(reply(body))
        compose.setContent { ChudTheme() { Surface(Modifier.fillMaxSize()) {
            Column(Modifier.padding(16.dp)) { MessageContent(message, {}, null, {}, {}, { _, _ -> error("Unavailable document opened") }) }
        } } }
        val before = message.readAloudRevision()
        compose.runOnIdle { message = reply("# Changed\n\nNew content") }
        assertNotEquals(before, message.readAloudRevision())
        compose.runOnIdle { message = reply(null, malformed = true) }
        compose.onNodeWithText("Saved document unavailable. Refresh this conversation to try again.").assertIsDisplayed()
        compose.onNodeWithText("Old draft").assertDoesNotExist()
        compose.onNodeWithText("New content").assertDoesNotExist()
        compose.onNodeWithText("Open").assertDoesNotExist()
        assertFalse(message.speechEligible)
    }

    @Test fun anUnfinishedSavedCodeExampleCannotSwallowTheFollowingNativeReply() {
        val message = reply("```text\n[Inert](sandbox:/inert.txt)", tail = "\n\nAfter the document.\n\n[Outside file](sandbox:/outside.txt)")
        var opened: String? = null
        compose.setContent { ChudTheme { Surface { MessageContent(message, { opened = it }, null, {}, {}, { _, _ -> }) } } }
        compose.onNodeWithText("After the document.").assertIsDisplayed()
        compose.onNodeWithText("Outside file").performFirstLinkClick()
        assertEquals("sandbox:/outside.txt", opened)
        assertEquals(listOf("outside.txt"), message.files.map { it.name })
        compose.onNodeWithText(":::writing", substring = true).assertDoesNotExist()
    }

    @Test fun aCurrentLibraryPreviewCannotSupplyAnOutsideImagesCaptionForTheSamePath() {
        val message = reply("![Obsolete Library caption](sandbox:/same.png)", library = "library-doc",
            tail = "\n\n![Outside image caption](sandbox:/same.png)")
        compose.setContent { ChudTheme { Surface { MessageContent(message, {}, null, {}, { asset ->
            androidx.compose.material3.Text(asset.alt.orEmpty())
        }, libraryPreview = { androidx.compose.material3.Text("Current Library prefix") }) } } }
        compose.onNodeWithText("Current Library prefix").assertIsDisplayed()
        compose.onNodeWithText("Outside image caption").assertIsDisplayed()
        compose.onNodeWithText("Obsolete Library caption").assertDoesNotExist()
    }

    @Test fun theLibraryReaderUsesCurrentContentAndCopyRatherThanTheOldMessagePreview() {
        val message = reply("# Old message preview", library = "library-doc")
        val block = message.blocks.single(); val document = block.documents.single()
        val target = message.writingLibraryTarget("00000000-0000-4000-8000-000000000086", "head", document)!!
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        val recheck = kotlinx.coroutines.CompletableDeferred<Unit>()
        val knowns = mutableListOf<WritingLibraryVersion?>()
        var state = 0
        var currentTarget by mutableStateOf(target)
        compose.setContent { ChudTheme { NativeWritingDocument(block, document, { error("No fixture navigation") }, {},
            libraryTarget = currentTarget, loadLibrary = { source, known ->
                assertEquals(currentTarget, source); knowns += known
                val responseState = state
                release.await()
                if (source.sourceDigest != target.sourceDigest) recheck.await()
                when (responseState) {
                    0 -> WritingLibraryObservation(WritingLibraryVersion("file-current", 1), "# Current document\n\nCurrent Library text.")
                    1 -> WritingLibraryObservation(WritingLibraryVersion("file-current", 1), null)
                    2 -> WritingLibraryObservation(WritingLibraryVersion("file-next", 2), "# Revised document\n\nNew Library text.")
                    else -> throw ProviderReadFailure(403)
                }
            }) } }
        compose.onNodeWithText("Old message preview").assertDoesNotExist()
        compose.onNodeWithContentDescription("Copy document").assertIsNotEnabled()
        release.complete(Unit)
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Current Library text.").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Current Library text.").assertIsDisplayed()
        compose.onNodeWithContentDescription("Copy document").performClick()
        val clipboard = compose.activity.getSystemService(android.content.ClipboardManager::class.java)
        compose.runOnIdle { assertEquals("# Current document\n\nCurrent Library text.", clipboard.primaryClip!!.getItemAt(0).text.toString()); state = 1 }
        compose.onNodeWithContentDescription("Refresh document").performClick()
        compose.waitUntil(5_000) { knowns.size >= 2 }
        compose.onNodeWithText("Current Library text.").assertIsDisplayed()
        compose.runOnIdle { currentTarget = target.copy(sourceDigest = "b".repeat(64)) }
        compose.waitUntil(5_000) { knowns.size >= 3 }
        compose.onNodeWithText("Current Library text.").assertIsDisplayed()
        compose.onNodeWithContentDescription("Copy document").assertIsEnabled()
        recheck.complete(Unit)
        compose.waitUntil(5_000) { compose.onAllNodes(hasContentDescription("Refresh document") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        compose.runOnIdle { assertEquals(WritingLibraryVersion("file-current", 1), knowns.last()); state = 2 }
        compose.onNodeWithContentDescription("Refresh document").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("New Library text.").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Current Library text.").assertDoesNotExist()
        compose.runOnIdle { state = 3 }
        compose.onNodeWithContentDescription("Refresh document").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Couldn’t load the current document. Try again.").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("New Library text.").assertDoesNotExist()
        compose.onNodeWithContentDescription("Copy document").assertIsNotEnabled()
        assertEquals("# Old message preview", document.content)
    }

    @Test fun theSeparateDocumentWindowActuallyHonorsAndroidLargeText() {
        val block = reply(body).blocks.single()
        compose.runOnUiThread {
            val activity = compose.activity
            val configuration = Configuration(activity.resources.configuration).apply { fontScale = 1.8f }
            val scaled = ContextThemeWrapper(activity, activity.theme).apply { applyOverrideConfiguration(configuration) }
            val view = ComposeView(scaled)
            activity.setContentView(view)
            view.setContent { ChudTheme { NativeWritingDocument(block, block.documents.single(), {}, {}) } }
        }
        val done = compose.onNode(hasText("Done") and hasAnyAncestor(hasTestTag("writing_document")))
        val layouts = mutableListOf<TextLayoutResult>()
        done.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertEquals(1.8f, layouts.single().layoutInput.density.fontScale, .01f)
        done.assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        compose.onNodeWithContentDescription("Copy document").assertIsDisplayed()
        compose.onNodeWithContentDescription("Download document").assertIsDisplayed()
        compose.onNodeWithTag("writing_contents").performClick()
        compose.onNode(hasText("Finish") and hasClickAction()).performClick()
        compose.onNodeWithText("The final synthetic paragraph.").assertIsDisplayed()
    }

    @Test fun aUserPromptDoesNotAcquireProviderDocumentControls() {
        val text = ":::writing{id=\"literal-user-example\"}\nA literal example in my prompt\n:::"
        val message = app.chud.core.ConversationMessage("user", "revision", null,
            listOf(ConversationBlock("text", JSONObject.quote(text), text)), authorRole = "user")
        compose.setContent { ChudTheme { Surface { MessageContent(message, {}, null, {}, {}, { _, _ -> error("User prompt became a provider document") }) } } }
        compose.onNodeWithText("Document").assertDoesNotExist()
        compose.onNodeWithText("Open").assertDoesNotExist()
        compose.onNodeWithText("literal-user-example", substring = true).assertIsDisplayed()
    }

    @Test fun partialStreamedHeadersDoNotFlashTheirInternalAttributes() {
        fun frame(text: String): app.chud.core.ConversationMessage {
            val source = JSONObject().put("id", "synthetic-streamed-document").put("author", JSONObject().put("role", "assistant"))
                .put("channel", "final").put("status", "in_progress")
                .put("content", JSONObject().put("content_type", "text").put("parts", JSONArray().put(text)))
            return ProviderResponse.parse(JSONObject().put("scope", "a".repeat(64)).put("payload", JSONObject().put("message", source)).toString()).streamMessage()
        }
        var message by mutableStateOf(frame(":::writing{id=\"synthetic-internal-prefix"))
        compose.setContent { ChudTheme { Surface { MessageContent(message, {}, null, {}, {}, { _, _ -> }) } } }
        compose.onNodeWithText("Document").assertIsDisplayed()
        compose.onNodeWithText("synthetic-internal-prefix", substring = true).assertDoesNotExist()
        compose.runOnIdle { message = frame(":::writing{id=\"synthetic-internal-prefix\" title=\"Workshop draft\"}\nThe first streamed paragraph.") }
        compose.onNodeWithText("Workshop draft").assertIsDisplayed()
        compose.onNodeWithText("The first streamed paragraph.").assertIsDisplayed()
        compose.onNodeWithText("synthetic-internal-prefix", substring = true).assertDoesNotExist()
    }

    @Test fun theExpandedDocumentRetainsNativeTablesCodeMathAndItsQualifiedFileAction() {
        val text = "# Options\n\n| Mode | Result |\n| --- | --- |\n| Quick | A short pass |\n| Careful | More checks |\n\n```kotlin\nval answer = 42\n```\n\nA ratio \\(\\frac{a}{b}\\).\n\n[Plan file](sandbox:/mnt/data/synthetic-plan.txt)"
        val message = reply(text)
        val block = message.blocks.single()
        val opened = mutableListOf<String>()
        compose.setContent { ChudTheme { NativeWritingDocument(block, block.documents.single(), { opened += it }, {},
            fileLinks = message.files.map { it.href }.toSet()) } }
        compose.onNodeWithText("Quick").assertIsDisplayed()
        compose.onNodeWithText("More checks").assertIsDisplayed()
        compose.onNodeWithText("val answer = 42").assertIsDisplayed()
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("native_math", useUnmergedTree = true).fetchSemanticsNodes().size == 1 }
        compose.onNodeWithContentDescription("Math: \\frac{a}{b}", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("Plan file").performScrollTo().performFirstLinkClick()
        compose.runOnIdle { assertEquals(listOf("sandbox:/mnt/data/synthetic-plan.txt"), opened) }
    }
}
