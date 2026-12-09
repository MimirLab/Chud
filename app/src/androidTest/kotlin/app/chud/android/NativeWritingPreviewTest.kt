package app.chud.android

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.media3.common.util.UnstableApi
import androidx.test.platform.app.InstrumentationRegistry
import app.chud.core.provider.*
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

@androidx.annotation.OptIn(UnstableApi::class)
class NativeWritingPreviewTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val fixture = "writing-inline-fixture-${UUID.randomUUID()}"
    private val target = WritingLibraryTarget("00000000-0000-4000-8000-000000000086", "head", "node", "message", "doc", "library-doc", "a".repeat(64))
    private val version = WritingLibraryVersion("file-current", 1)
    @After fun cleanup() {
        val context = compose.activity
        listOf(fixture, "$fixture.turns", "$fixture.turns.steering", "$fixture.turns.regenerations").forEach(context::deleteDatabase)
        listOf("$fixture.composer", "$fixture.turns.projects", "$fixture.turns.sources", "$fixture.turns.shares", "$fixture.turns.writing-saves")
            .forEach { File(context.noBackupFilesDir, it).deleteRecursively() }
        context.deleteSharedPreferences("$fixture.appearance")
    }
    private fun await(test: () -> Boolean) = compose.waitUntil(7_000, test)

    @Test fun theRealReaderUsesCurrentPreviewAndFullCopyAndRefreshesAfterTheDetailCloses() {
        val release = CompletableDeferred<Unit>()
        var previews = 0; var fullReads = 0
        var holdFullRead: CompletableDeferred<Unit>? = null
        val feed = object : WritingFixtureFeed() {
            init { library = true; body = "# Obsolete message preview"; libraryBody = "# Current document\n\nCurrent Library text.\n\nFull body after the preview." }
            override suspend fun writingLibraryPreview(scope: String, target: WritingLibraryTarget, known: WritingLibraryVersion?): WritingLibraryPreview {
                previews++; release.await()
                return WritingLibraryPreview(libraryVersion, if (known == libraryVersion) null else libraryBody.substringBefore("\n\nFull body"), true)
            }
            override suspend fun writingLibrary(scope: String, target: WritingLibraryTarget, known: WritingLibraryVersion?): WritingLibraryObservation {
                fullReads++; holdFullRead?.await(); return super.writingLibrary(scope, target, known)
            }
            override suspend fun writingLibraryHistory(scope: String, target: WritingLibraryTarget, cursor: String?): WritingLibraryHistory {
                assertEquals(account, scope); assertEquals(conversation, target.conversation)
                return WritingLibraryHistory(listOf(WritingLibraryRevision(WritingLibraryVersion("file-history", 1), false)), null)
            }
            override suspend fun writingLibraryHistorical(scope: String, target: WritingLibraryTarget, cursor: String?, version: WritingLibraryVersion): WritingLibraryHistorical {
                assertEquals(account, scope); assertEquals(conversation, target.conversation)
                assertEquals(WritingLibraryVersion("file-history", 1), version)
                return WritingLibraryHistorical(version, "# Earlier saved document\n\nHistorical version opened from the real reader.")
            }
        }
        lateinit var workspace: NativeWorkspaceState
        compose.setContent {
            val jobs = rememberCoroutineScope(); workspace = remember { NativeWorkspaceState(feed, jobs) }
            LaunchedEffect(Unit) {
                workspace.refresh(); while (workspace.accountScope == null) delay(5)
                workspace.open(ProviderConversation(feed.conversation, "Synthetic Library document"))
            }
            ChudTheme { NativeWorkspaceScreen(workspace, remember { BranchDraftStore(compose.activity, fixture) }, {}, { error("Unexpected browser") },
                composerStore = remember { ComposerDraftStore(compose.activity, "$fixture.composer") },
                appearance = remember { AppearancePreferences(compose.activity, "$fixture.appearance") }, turnDatabase = "$fixture.turns") }
        }
        await { previews >= 1 && compose.onAllNodes(hasTestTag("reply_composer") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        compose.runOnIdle { assertEquals("Initial root preview reads", 1, previews) }
        compose.onNodeWithText("Obsolete message preview").assertDoesNotExist()
        compose.onNodeWithTag("reply_composer").performTextInput("Independent draft survives document reads")
        release.complete(Unit)
        await { compose.onAllNodesWithText("Current Library text.").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Current Library text.").assertIsDisplayed()
        compose.onNodeWithText("Full body after the preview.").assertDoesNotExist()
        compose.onNodeWithContentDescription("Copy reply").performClick()
        await { fullReads == 1 }
        compose.onNodeWithContentDescription("Copy reply").assertIsEnabled()
        val clipboard = compose.activity.getSystemService(android.content.ClipboardManager::class.java)
        compose.runOnIdle { assertEquals(feed.libraryBody, clipboard.primaryClip!!.getItemAt(0).text.toString()) }
        compose.onNodeWithContentDescription("Copy reply").performClick()
        await { fullReads == 2 }; compose.onNodeWithContentDescription("Copy reply").assertIsEnabled()
        if (InstrumentationRegistry.getArguments().getString("fixture-preview") == "true") File(compose.activity.cacheDir, "chud-fixture-writing-inline.png").outputStream().use {
            compose.onNodeWithTag("writing_library_preview").captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        compose.onNode(hasText("Open") and hasClickAction()).performClick()
        await { compose.onAllNodesWithText("Full body after the preview.").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Full body after the preview.").assertIsDisplayed()
        compose.runOnIdle { feed.libraryBody = "# Updated document\n\nUpdated from the detail view."; feed.libraryVersion = WritingLibraryVersion("file-next", 3) }
        compose.onNodeWithContentDescription("Refresh document").performClick()
        await { compose.onAllNodesWithText("Updated from the detail view.").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Version history").performClick()
        compose.onNodeWithText("Version 1").performClick()
        compose.onNodeWithText("Historical version opened from the real reader.").assertIsDisplayed()
        compose.onNode(hasText("Done") and hasAnyAncestor(hasTestTag("writing_history_document"))).performClick()
        compose.onNode(hasText("Done") and hasAnyAncestor(hasTestTag("writing_history"))).performClick()
        compose.onNodeWithText("Updated from the detail view.").assertIsDisplayed()
        compose.onNode(hasText("Done") and hasClickAction()).performClick()
        await { compose.onAllNodesWithText("Updated from the detail view.").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Current Library text.").assertDoesNotExist()
        compose.onNodeWithTag("reply_composer").assertTextContains("Independent draft survives document reads")
        assertTrue(previews >= 2)
        val previousClipboard = compose.runOnIdle { clipboard.primaryClip!!.getItemAt(0).text.toString() }
        val changedSourceGate = CompletableDeferred<Unit>()
        compose.runOnIdle { holdFullRead = changedSourceGate }
        val before = fullReads
        compose.onNodeWithContentDescription("Copy reply").performClick(); await { fullReads > before }
        compose.runOnIdle {
            feed.body = "A changed message preview for this Library document"
            feed.libraryBody = "Late full text from a changed source"
            feed.libraryVersion = WritingLibraryVersion("file-late", 4)
            workspace.reloadThread()
        }
        await { workspace.thread?.visibleMessages()?.singleOrNull()?.writingBlocks?.records?.get("doc")?.content == feed.body }
        compose.waitForIdle(); changedSourceGate.complete(Unit)
        await { compose.onAllNodesWithText("The reply changed. Copy it again.").fetchSemanticsNodes().isNotEmpty() }
        compose.runOnIdle { assertEquals(previousClipboard, clipboard.primaryClip!!.getItemAt(0).text.toString()); holdFullRead = CompletableDeferred() }
        val beforeCancel = fullReads
        compose.onNodeWithContentDescription("Copy reply").performClick(); await { fullReads > beforeCancel }
        compose.onNodeWithText("Cancel Copy").performClick()
        await { compose.onAllNodes(hasContentDescription("Copy reply") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        compose.runOnIdle { assertEquals(previousClipboard, clipboard.primaryClip!!.getItemAt(0).text.toString()) }
    }

    @Test fun theRealWorkspaceRestoresASelectedVersionAndKeepsItsIndependentComposer() {
        val feed = object : WritingRestoreFixtureFeed() {
            override suspend fun writingLibraryPreview(scope: String, target: WritingLibraryTarget, known: WritingLibraryVersion?) =
                WritingLibraryPreview(libraryVersion, libraryBody.takeUnless { known == libraryVersion }, false)
        }
        compose.setContent {
            val jobs = rememberCoroutineScope(); val workspace = remember { NativeWorkspaceState(feed, jobs) }
            LaunchedEffect(Unit) {
                workspace.refresh(); while (workspace.accountScope == null) delay(5)
                workspace.open(ProviderConversation(feed.conversation, "Synthetic restore integration"))
            }
            ChudTheme { NativeWorkspaceScreen(workspace, remember { BranchDraftStore(compose.activity, fixture) }, {}, { error("Unexpected browser") },
                composerStore = remember { ComposerDraftStore(compose.activity, "$fixture.composer") },
                appearance = remember { AppearancePreferences(compose.activity, "$fixture.appearance") }, turnDatabase = "$fixture.turns") }
        }
        await { compose.onAllNodes(hasTestTag("reply_composer") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("reply_composer").performTextInput("Keep my independent prompt")
        compose.onNode(hasText("Open") and hasClickAction()).performClick()
        await { compose.onAllNodesWithText("Current synthetic Library text.").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Version history").performClick(); compose.onNodeWithText("Version 1").performClick()
        compose.onNodeWithText("Restore this version").performClick(); compose.onNode(hasText("Restore version") and hasClickAction()).performClick()
        await { compose.onAllNodesWithTag("writing_history").fetchSemanticsNodes().isEmpty() }
        await { compose.onAllNodesWithText("Restorable synthetic text.").fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasText("Done") and hasAnyAncestor(hasTestTag("writing_document"))).performClick()
        await { compose.onAllNodesWithText("Restorable synthetic text.").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("reply_composer").assertTextContains("Keep my independent prompt")
        compose.runOnIdle { assertEquals(1, feed.restores.size); assertTrue(feed.writes.isEmpty()) }
    }
    @Test fun movingThePreviewOffscreenCancelsItsReadAndReleasesItsRetainedSlot() {
        val permits = Semaphore(4); val entered = CompletableDeferred<Unit>(); var cancelled = false; var reads = 0
        lateinit var scroll: androidx.compose.foundation.ScrollState
        lateinit var jobs: CoroutineScope
        compose.setContent { ChudTheme { Surface(Modifier.fillMaxSize()) {
            scroll = rememberScrollState(); jobs = rememberCoroutineScope()
            Column(Modifier.fillMaxSize().verticalScroll(scroll)) {
                NativeWritingPreview(target, permits, true, { _, _ ->
                    if (++reads == 1) try { entered.complete(Unit); awaitCancellation() } finally { cancelled = true }
                    else WritingLibraryPreview(version, "Fresh after returning", false)
                }, {})
                Spacer(Modifier.height(1800.dp)); Text("Bottom of the synthetic viewport")
            }
        } } }
        await { entered.isCompleted }; assertEquals(3, permits.availablePermits)
        compose.runOnIdle { jobs.launch { scroll.scrollTo(scroll.maxValue) } }
        await { cancelled && permits.availablePermits == 4 }
        assertEquals(1, reads)
        compose.runOnIdle { jobs.launch { scroll.scrollTo(0) } }
        await { reads == 2 }
        compose.onNodeWithText("Fresh after returning").assertIsDisplayed()
    }

    @Test fun denialRetractsTheLoadedPrefixAndRetryDoesNotRestoreTheOldMessageBody() {
        var currentTarget by mutableStateOf(target); var denied = false; var reads = 0
        compose.setContent { ChudTheme { Surface(Modifier.fillMaxSize()) {
            val permits = remember { Semaphore(4) }
            NativeWritingPreview(currentTarget, permits, true, { _, _ ->
                reads++; if (denied) throw ProviderReadFailure(403)
                WritingLibraryPreview(version, "Qualified current prefix", false)
            }, {})
        } } }
        await { reads >= 1 }; compose.runOnIdle { assertEquals("Initial prefix reads", 1, reads) }
        compose.onNodeWithText("Qualified current prefix").assertIsDisplayed()
        compose.runOnIdle { denied = true; currentTarget = target.copy(sourceDigest = "b".repeat(64)) }
        await { reads == 2 }
        compose.onNodeWithText("Qualified current prefix").assertDoesNotExist()
        compose.onNodeWithText("Retry preview").assertIsDisplayed()
        compose.runOnIdle { denied = false }
        compose.onNodeWithText("Retry preview").performClick()
        await { reads == 3 }; compose.onNodeWithText("Qualified current prefix").assertIsDisplayed()
    }

    @Test fun onlyTheBoundedVisibleSlotsLoadAndOpeningTheDetailClearsAllPrefixes() {
        val permits = Semaphore(2); var active by mutableStateOf(true); var reads = 0
        compose.setContent { ChudTheme { Surface(Modifier.fillMaxSize()) { Column {
            repeat(5) { index -> NativeWritingPreview(target.copy(key = "doc-$index", library = "library-$index"), permits, active,
                { _, _ -> reads++; WritingLibraryPreview(version, "Visible prefix $index", false) }, {}) }
        } } } }
        await { reads >= 2 }; compose.waitForIdle(); assertEquals(0, permits.availablePermits)
        assertEquals("Visible-slot read count", 2, reads)
        compose.runOnIdle { active = false }
        await { permits.availablePermits == 2 }
        compose.onAllNodes(hasText("Visible prefix", substring = true)).assertCountEquals(0)
    }
}
