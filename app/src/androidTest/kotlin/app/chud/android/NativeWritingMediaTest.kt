package app.chud.android

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import app.chud.core.provider.*
import app.chud.core.generatedFiles
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File

class NativeWritingMediaTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private var images: ReplyImages? = null
    private val conversation = "00000000-0000-4000-8000-000000000086"
    private val account = "a".repeat(64)
    @After fun close() { images?.close() }

    private fun message(): app.chud.core.ConversationMessage {
        val old = "![Obsolete diagram](sandbox:/mnt/data/diagram.png)\n\n[Obsolete packet](sandbox:/mnt/data/current.txt)"
        val source = JSONObject().put("id", "message").put("author", JSONObject().put("role", "assistant"))
            .put("channel", "final").put("status", "finished_successfully").put("end_turn", true)
            .put("content", JSONObject().put("content_type", "text").put("parts", JSONArray().put(":::writing{id=\"doc\"}\nOriginal preview\n:::")))
            .put("metadata", JSONObject().put("writing_blocks", JSONObject().put("doc", JSONObject()
                .put("index", 0).put("id", "doc").put("content", old).put("library_file_id", "library-doc"))))
        return ProviderResponse.parse(JSONObject().put("scope", account).put("payload", JSONObject().put("message", source)).toString()).streamMessage()
    }

    @Test fun currentDocumentUsesItsOwnImagesGalleryAndDownloadThenWithdrawsTheOldVersion() {
        val message = message(); val block = message.blocks.single(); val document = block.documents.single()
        val target = requireNotNull(message.writingLibraryTarget(conversation, "head", document))
        val body = "# Current document\n\n[Current packet](sandbox:/mnt/data/current.txt)\n\n" +
            "![Current diagram](sandbox:/mnt/data/diagram.png)\n\n![Second diagram](sandbox:/mnt/data/second.png)"
        var version by mutableIntStateOf(1)
        val requests = mutableListOf<EmbeddedImageTarget>(); val downloads = mutableListOf<GeneratedFileTarget>()
        val bitmap = Bitmap.createBitmap(16, 12, Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.GREEN) }
        val png = ByteArrayOutputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it); it.toByteArray() }
        bitmap.recycle()
        compose.runOnIdle { images = ReplyImages(compose.activity) { requests += it; png.copyOf() } }
        compose.setContent { ChudTheme {
            NativeWritingDocument(block, document, { error("Old reply asset authority used") }, {},
                libraryTarget = target, loadLibrary = { _, _ ->
                    WritingLibraryObservation(WritingLibraryVersion("file-current-$version", version.toLong()),
                        if (version == 1) body else "# Revised document\n\nNo old images or packet.")
                }, media = WritingDocumentMedia(account, requireNotNull(images)) { downloads += it as GeneratedFileTarget })
        } }
        compose.onNodeWithText("Current packet").performFirstLinkClick()
        compose.runOnIdle {
            assertEquals(1, downloads.size)
            assertEquals(WritingLibraryVersion("file-current-1", 1), downloads.single().librarySource?.version)
            assertEquals(generatedFiles(body).single().sourceDigest, downloads.single().file.sourceDigest)
            assertEquals(target, downloads.single().librarySource?.target)
        }
        val diagram = compose.onNode(hasTestTag("native_inline_image") and hasContentDescription("Current diagram"))
        diagram.performScrollTo()
        compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("decoded_reply_image") and hasContentDescription("Current diagram"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        if (InstrumentationRegistry.getArguments().getString("fixture-preview") == "true")
            File(compose.activity.cacheDir, "chud-fixture-writing-media.png").outputStream().use {
                compose.onNodeWithTag("writing_document").captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
            }
        diagram.performClick()
        compose.onNodeWithTag("native_gallery_pager").assertIsDisplayed()
        compose.onNodeWithText("1 / 2").assertIsDisplayed()
        compose.waitUntil(5_000) { requests.isNotEmpty() }
        compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("decoded_reply_image") and hasContentDescription("Current diagram"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        compose.runOnIdle { assertTrue(requests.all { it.librarySource?.target == target && it.librarySource?.version?.number == 1L }) }
        compose.onNodeWithTag("native_gallery_pager").performTouchInput { swipeLeft() }
        compose.onNodeWithText("2 / 2").assertIsDisplayed()
        compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("decoded_reply_image") and hasContentDescription("Second diagram"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Save image").performClick()
        compose.runOnIdle { assertEquals("second.png", downloads.last().name); assertNotNull(downloads.last().librarySource) }
        compose.onNodeWithText("Close image").performClick()
        compose.runOnIdle { version = 2 }
        compose.onNodeWithContentDescription("Refresh document").performClick()
        compose.onNodeWithText("No old images or packet.").assertIsDisplayed()
        compose.onNodeWithText("Current packet").assertDoesNotExist()
        compose.onNodeWithContentDescription("Current diagram").assertDoesNotExist()
        compose.onNodeWithText("Obsolete packet").assertDoesNotExist()
    }

    @Test fun mediaCannotMoveToAnotherReplySharedPostOrPointerAndCacheKeepsTheVersionIdentity() {
        val target = WritingLibraryTarget(conversation, "head", "node", "message", "doc", "library-doc", "b".repeat(64))
        val source = WritingLibraryMediaSource(target, WritingLibraryVersion("file-current", 1))
        val file = generatedFiles("[File](sandbox:/mnt/data/file.png)").single()
        fun reject(block: () -> Unit) { try { block(); fail("Mismatched source accepted") } catch (_: IllegalArgumentException) {} }
        reject { GeneratedFileTarget(account, conversation, "head", "other-node", "message", file, false, librarySource = source) }
        reject { GeneratedFileTarget(account, conversation, "head", "node", "message", file, true, librarySource = source) }
        reject { GeneratedFileTarget(account, conversation, "head", "node", "message", file, false, post = "post", librarySource = source) }
        reject { EmbeddedImageTarget(account, conversation, "head", "node", "message", "sediment://file_other", false, librarySource = source) }
        val bytes = ByteArrayOutputStream().use { out ->
            Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { compress(Bitmap.CompressFormat.PNG, 100, out); recycle() }; out.toByteArray()
        }
        val requests = mutableListOf<EmbeddedImageTarget>()
        images = ReplyImages(compose.activity) { requests += it; bytes.copyOf() }
        val first = EmbeddedImageTarget(account, conversation, "head", "node", "message", file.href, false, file, librarySource = source)
        kotlinx.coroutines.runBlocking {
            fun now() = android.os.SystemClock.elapsedRealtimeNanos()
            val coldStart = now()
            requireNotNull(images).read(first)
            val coldMs = (now() - coldStart) / 1_000_000.0
            val hitStart = now()
            requireNotNull(images).read(first.copy(head = "new-head", librarySource = source.copy(target = target.copy(head = "new-head"))))
            val hitMs = (now() - hitStart) / 1_000_000.0
            assertEquals(1, requests.size)
            val warmStart = now()
            requireNotNull(images).read(first.copy(librarySource = source.copy(version = source.version.copy(number = 2))))
            val warmMs = (now() - warmStart) / 1_000_000.0
            assertEquals(2, requests.size)
            InstrumentationRegistry.getInstrumentation().sendStatus(2, android.os.Bundle().apply {
                putString("writing_media_metrics", JSONObject().put("fixture", "8x8 synthetic PNG")
                    .put("first_worker_ms", coldMs).put("warm_new_version_ms", warmMs).put("head_refresh_cache_ms", hitMs)
                    .put("source_loads", requests.size).toString())
            })
        }
    }
}
