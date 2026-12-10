package app.chud.android

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.provider.MediaStore
import android.view.WindowInsets
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.annotation.OptIn
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.click
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.performFirstLinkClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.media3.common.util.UnstableApi
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.chud.core.ChatGptLink
import app.chud.core.provider.ConversationArchiveOutcome
import app.chud.core.provider.ConversationTitleOutcome
import app.chud.core.provider.ModelCatalogue
import app.chud.core.provider.messageActivityTiming
import app.chud.core.provider.messageHidesActivity
import app.chud.core.provider.InstructionField
import app.chud.core.provider.InstructionsUpdateOutcome
import app.chud.core.provider.ProviderInstructions
import app.chud.core.provider.ProviderInstructionsUpdate
import app.chud.core.provider.ProviderMemorySettings
import app.chud.core.provider.ProviderSavedMemories
import app.chud.core.provider.ProviderSavedMemory
import app.chud.core.provider.ModelRelease
import app.chud.core.provider.ModelTier
import app.chud.core.provider.ProviderArchiveUpdate
import app.chud.core.provider.ProviderConversation
import app.chud.core.provider.ProviderConversationPage
import app.chud.core.provider.ProviderCredits
import app.chud.core.provider.ProviderCursorPage
import app.chud.core.provider.ProviderDataControls
import app.chud.core.provider.ProviderHistoryMatch
import app.chud.core.provider.ProviderLibraryFile
import app.chud.core.provider.ProviderLibraryUpload
import app.chud.core.provider.ProviderModel
import app.chud.core.provider.ProviderProject
import app.chud.core.provider.ProviderSharedLinkPage
import app.chud.core.provider.ProviderSharedLink
import app.chud.core.provider.ProviderResponse
import app.chud.core.provider.ProviderThread
import app.chud.core.provider.ProviderTitleUpdate
import app.chud.core.provider.ProviderThinkingEffort
import app.chud.core.provider.ProviderTrainingUpdate
import app.chud.core.provider.TrainingUpdateOutcome
import app.chud.core.provider.ProviderUsage
import app.chud.core.provider.ProviderUsageWindow
import app.chud.core.provider.ProviderVoiceCatalogue
import app.chud.core.provider.ProviderVoice
import app.chud.core.provider.ProviderVoiceUpdate
import app.chud.core.provider.VoiceUpdateOutcome
import app.chud.core.provider.conversations
import app.chud.core.provider.historyMatches
import app.chud.core.provider.models
import app.chud.core.provider.sharedThread
import app.chud.core.provider.thread
import app.chud.core.provider.streamMessage
import app.chud.core.imagePreview
import app.chud.core.provider.messageActivities
import java.io.File
import java.math.BigDecimal
import java.text.NumberFormat
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NativeWorkspaceTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val draftDatabase = "workspace-fixture-${UUID.randomUUID()}.db"
    private val composerDirectory = "$draftDatabase.composer"
    private var fixtureDocument: Uri? = null

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @After
    fun removeFixtureDatabase() {
        context.deleteDatabase(draftDatabase)
        context.deleteDatabase("$draftDatabase.steering")
        context.deleteDatabase(draftDatabase + ".audio")
        File(context.noBackupFilesDir, composerDirectory).deleteRecursively()
        context.deleteSharedPreferences(draftDatabase + ".appearance")
        context.deleteSharedPreferences(draftDatabase + ".positions")
        fixtureDocument?.let { context.contentResolver.delete(it, null, null) }
    }

    @Test
    @OptIn(UnstableApi::class)
    fun opensConversationWithNativeMarkdownAndSelectsAlternativeBranch() {

        val bars = SystemBarStyle.dark(Color.TRANSPARENT)
        val documentName = "Chud synthetic composer fixture.txt"
        val resolver = context.contentResolver
        val document = checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, documentName)
            put(MediaStore.Downloads.MIME_TYPE, "text/plain")
        }))
        fixtureDocument = document
        checkNotNull(resolver.openOutputStream(document)).use { it.write("Synthetic attachment.".toByteArray()) }
        val picker = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(
                    requestCode: Int,
                    contract: ActivityResultContract<I, O>,
                    input: I,
                    options: ActivityOptionsCompat?,
                ) {
                    val intent = contract.createIntent(context, input)
                    when (intent.action) {
                        Intent.ACTION_OPEN_DOCUMENT -> {
                            assertEquals(true, intent.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false))
                            dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(document))
                        }
                        MediaStore.ACTION_IMAGE_CAPTURE -> {
                            val output = checkNotNull(intent.getParcelableExtra(MediaStore.EXTRA_OUTPUT, Uri::class.java))
                            assertEquals("${context.packageName}.composer.camera", output.authority)
                            val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
                            try {
                                bitmap.eraseColor(Color.BLUE)
                                checkNotNull(resolver.openOutputStream(output)).use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it)) }
                            } finally {
                                bitmap.recycle()
                            }
                            dispatchResult(requestCode, Activity.RESULT_OK, null)
                        }
                        else -> error("Unexpected picker action ${intent.action}")
                    }
                }
            }
        }
        compose.runOnUiThread {
            compose.activity.enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
            compose.activity.window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        val id = "00000000-0000-4000-8000-a00000001025"
        val workspace = "a".repeat(64)
        val page = ProviderResponse.parse(
            """{"scope":"$workspace","payload":{"items":[
              {"id":"$id","title":"Kotlin notes"},
              {"id":"00000000-0000-4000-8000-a00000001033","title":"A weekend reading list"},
              {"id":"00000000-0000-4000-8000-a00000001011","title":"Trip packing checklist"},
              {"id":"00000000-0000-4000-8000-a00000001037","title":"Planning a small garden"}
            ]}}""",
        )
            .conversations(0, 25)
        val thread = ProviderResponse.parse(
            """
            {"scope":"$workspace","payload":{
              "conversation_id":"$id","title":"Kotlin notes","is_temporary_chat":false,"gizmo_id":null,"chud_privacy":{"restricted":false},"current_node":"main","mapping":{
                "prompt":{"parent":null,"message":{"author":{"role":"user"},"content":"Can you show a short Kotlin example for estimating reading time?"}},
                "main":{"parent":"prompt","message":{"author":{"role":"assistant"},
                  "metadata":{"model_slug":"fixture","resolved_model_slug":"fixture-resolved","requested_model_slug":"fixture-fixed",
                    "default_model_slug":"fixture-auto","thinking_effort":"extended"},
                  "content":{"content_type":"text","parts":["## Estimate reading time\n\nDivide the word count by your reading speed. Round up so a short article still shows **1 min**.\n\n~~~kotlin\nfun readingMinutes(words: Int): Int {\n    return (words + 219) / 220\n}\n~~~","At 220 words per minute, a 750-word article takes about four minutes."]}}},
                "alternate":{"parent":"prompt","message":{"author":{"role":"assistant"},"content":"Alternative reply","metadata":{"model_slug":"fixture-fixed"}}}
              }
            }}
            """.trimIndent()
        ).thread(id)
        var availableThread = thread
        var failThreadRead = false
        var signedIn = false
        var connectionChecks = 0
        val audioTarget = CompletableDeferred<ReadAloudTarget>()
        val releaseAudio = CompletableDeferred<Unit>()
        val bytes = silentWav(seconds = 12)
        lateinit var playback: ReadAloudPlayback
        val source = object : FixtureFeed() {
            override suspend fun session(): String {
                connectionChecks++
                if (!signedIn) throw ProviderReadFailure(401)
                return workspace
            }

            override suspend fun list(offset: Int, scope: String?) = if (signedIn) page else throw ProviderReadFailure(401)
            override suspend fun search(scope: String, query: String, cursor: String?): ProviderCursorPage<ProviderHistoryMatch> {
                assertEquals(workspace, scope)
                assertEquals("garden", query)
                assertEquals(null, cursor)
                val garden = page.items.single { it.title == "Planning a small garden" }
                return ProviderCursorPage(listOf(ProviderHistoryMatch(garden, null, null, false)), null)
            }
            override suspend fun thread(id: String, scope: String) = if (failThreadRead) {
                throw ProviderReadFailure(503)
            } else {
                availableThread
            }
            override suspend fun models(scope: String) = ProviderResponse.parse(
                """{"scope":"$scope","payload":{"models":[
                  {"slug":"fixture","title":"Fixture model","description":"Sample description","efforts":[
                    {"id":"min","label":"Low"},{"id":"standard","label":"Standard"},
                    {"id":"extended","label":"Extended"},{"id":"max","label":"High"}
                  ]},
                  {"slug":"fixture-fixed","title":"Fixed model"}
                ]}}""",
            ).models()
            override suspend fun modelCatalogue(scope: String): ModelCatalogue {
                val baseline = ProviderModel("fixture-standard", "Standard model", null)
                return ModelCatalogue(models(scope) + baseline, baseline, otherModels = models(scope))
            }
            override suspend fun libraryFiles(scope: String, cursor: String?): ProviderCursorPage<ProviderLibraryFile> {
                check(scope == workspace)
                return if (cursor == null) ProviderCursorPage(
                    listOf(ProviderLibraryFile("fixture-library-node", "file-fixture", "Notes.txt", "text/plain")), "next-files",
                ) else {
                    check(cursor == "next-files")
                    ProviderCursorPage(listOf(ProviderLibraryFile("fixture-library-pdf", "file-fixture-pdf", "Library fixture.pdf", "application/pdf")), null)
                }
            }
        }
        compose.setContent {
            val scope = rememberCoroutineScope()
            val state = remember { NativeWorkspaceState(source, scope) }
            val audio = remember {
                val storage = object : ContextWrapper(context) {
                    override fun getSharedPreferences(name: String, mode: Int) =
                        context.getSharedPreferences(draftDatabase + ".positions", mode)
                }
                ReadAloudPlayback(storage, ReadAloudQueueStore(context, draftDatabase + ".audio"), verifyReply = { item ->
                    source.thread(item.target.conversation, workspace).let { graph ->
                        graph.privacy.takeIf {
                            item.target.scope == workspace && graph.visibleAssistantReply(item.node, item.target.message)?.readAloudRevision() == item.revision
                        }
                    }
                }) { target, write ->
                    audioTarget.complete(target)
                    releaseAudio.await()
                    write(bytes)
                    bytes.size.toLong()
                }
            }
            playback = audio
            DisposableEffect(audio) { onDispose { audio.close() } }
            LaunchedEffect(Unit) { state.refresh() }
            ChudTheme() {
                val composerStore = remember { ComposerDraftStore(context, composerDirectory) }
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                    NativeWorkspaceScreen(
                        state,
                        BranchDraftStore(context, draftDatabase),
                        signIn = {
                            signedIn = true
                            state.refresh()
                        },
                        openExternal = { false },
                        audio = audio,
                        composerStore = composerStore,
                    )
                }
            }
        }

        awaitText("Connect ChatGPT")
        saveFixturePreview("connect")
        compose.onNodeWithText("Check connection").performClick()
        compose.runOnUiThread { assertEquals(1, connectionChecks) }
        compose.onNodeWithText("Continue with ChatGPT").performClick()
        awaitText("Wot’s the plan?")
        compose.onNodeWithContentDescription("ChatGPT connection").performClick()
        compose.onNodeWithText("Connected to ChatGPT").assertIsDisplayed()
        compose.onNodeWithText("Check connection").performClick()
        compose.runOnUiThread { assertEquals(2, connectionChecks) }
        compose.onNodeWithText("Connected to ChatGPT").assertIsDisplayed()
        compose.onNodeWithText("Close").performClick()
        compose.onNodeWithTag("home_composer").assertIsDisplayed()
        compose.onNodeWithContentDescription("Dictate").assertIsDisplayed()
        compose.onNodeWithContentDescription("Send message").assertIsNotEnabled()
        saveFixturePreview("home")
        compose.onNodeWithContentDescription("Open composer actions").performClick()
        compose.onNodeWithText("Add from library").performClick()
        awaitText("Notes.txt")
        compose.onNodeWithText("Load more files").performClick()
        awaitText("Library fixture.pdf")
        saveFixturePreview("library")
        compose.onNodeWithText("Library fixture.pdf").performClick()
        awaitText("Library reference")
        compose.onNodeWithContentDescription("Remove Library fixture.pdf").performClick()
        compose.waitUntil(7_000) { compose.onAllNodesWithText("Library reference").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithContentDescription("Open history").performClick()
        compose.onNodeWithText("History").assertIsDisplayed()
        compose.onNode(hasText("Models") and hasAnyAncestor(hasTestTag("history_drawer"))).assertDoesNotExist()
        compose.onNodeWithContentDescription("Close history").performClick()
        compose.onNode(hasText("Kotlin notes") and hasAnyAncestor(hasTestTag("workspace_landing"))).performClick()
        compose.onNodeWithText("Can you show a short Kotlin example for estimating reading time?").assertIsDisplayed()
        compose.onNodeWithText("Estimate reading time").assertIsDisplayed()
        compose.onNodeWithText("return (words + 219) / 220", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Alternative reply").assertDoesNotExist()
        awaitComposer()
        compose.onNodeWithContentDescription("Copy reply").assertIsDisplayed()
        compose.onAllNodes(hasContentDescription("Read aloud")).assertCountEquals(1)
        compose.onNodeWithContentDescription("Read aloud").assertIsDisplayed()
        compose.onNodeWithContentDescription("Open composer actions").assertIsDisplayed()
        compose.onNodeWithContentDescription("More reply actions").performClick()
        compose.onNodeWithText("Reply details").performClick()
        awaitText("Fixture model")
        compose.onNodeWithText("fixture-resolved").assertIsDisplayed()
        compose.onNodeWithText("Fixed model").assertIsDisplayed()
        compose.onNodeWithText("fixture-auto").assertIsDisplayed()
        compose.onNodeWithText("Extended").assertIsDisplayed()
        saveFixturePreview("reply-details")
        compose.onNodeWithText("Close").performClick()
        awaitText("Standard model")
        compose.onNodeWithTag("composer_model_choice").assertTextContains("Standard model").performClick()
        awaitText("Fixed model")
        compose.onNodeWithTag("model_other_fixture-fixed").performClick()
        compose.waitUntil(7_000) {
            compose.onAllNodes(hasTestTag("active_picker_model") and hasText("Fixed model")).fetchSemanticsNodes().isNotEmpty()
        }
        val effortScale = compose.onNodeWithTag("composer_effort_scale")
        effortScale.assertDoesNotExist()
        compose.onNodeWithTag("model_other_fixture").performClick()
        compose.waitUntil(7_000) {
            compose.onAllNodes(hasTestTag("active_picker_model") and hasText("Fixture model")).fetchSemanticsNodes().isNotEmpty()
        }
        effortScale.assertIsDisplayed().assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Model effort"))
        compose.waitUntil(7_000) {
            compose.onAllNodes(hasTestTag("composer_effort_scale") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        effortScale.performTouchInput {
            swipe(Offset(width * 0.05f, centerY), Offset(width * 0.75f, centerY), 390L)
        }
        compose.waitUntil(7_000) {
            compose.onAllNodes(hasTestTag("composer_model_choice") and hasText("Extended") and isEnabled())
                .fetchSemanticsNodes().isNotEmpty()
        }
        effortScale.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Extended"))
        saveFixturePreview("model-effort")
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithTag("active_picker_model").assertDoesNotExist()
        awaitText("Extended")
        compose.onNodeWithContentDescription("Open composer actions").performClick()
        compose.onNodeWithText("Photos").assertIsDisplayed()
        saveFixturePreview("composer-menu")
        compose.onNodeWithText("Files").performClick()
        awaitText("Staged locally")
        compose.onNodeWithText(documentName).assertIsDisplayed()
        saveFixturePreview("chat")

        compose.onNodeWithContentDescription("Open composer actions").performClick()
        compose.onNodeWithText("Camera").performClick()
        awaitText("Camera photo.jpg")
        val removeCamera = compose.onNodeWithContentDescription("Remove Camera photo.jpg")
        android.util.Log.i("ChudCameraFixture", "before_scroll=${removeCamera.fetchSemanticsNode().boundsInRoot} root=${compose.onRoot().fetchSemanticsNode().boundsInRoot}")
        compose.waitUntil(7_000) {
            compose.onAllNodes(hasContentDescription("Remove Camera photo.jpg") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        removeCamera.performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
        compose.waitUntil(7_000) { compose.onAllNodesWithText("Camera photo.jpg").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithContentDescription("Open composer actions").performClick()
        compose.onNodeWithText("Sketch").performClick()
        val drawing = compose.onNodeWithTag("composer_sketch_canvas")
        drawing.performTouchInput {
            swipe(Offset(width * 0.23f, height * 0.2f), Offset(width * 0.77f, height * 0.8f), 400L)
        }
        compose.onNodeWithText("Undo").assertIsEnabled()
        saveFixturePreview("sketch")
        compose.onNodeWithText("Attach sketch").performClick()
        awaitText("Sketch.png")
        compose.waitUntil(7_000) {
            compose.onAllNodes(hasContentDescription("Remove Sketch.png") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription("Remove Sketch.png").performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
        compose.waitUntil(7_000) { compose.onAllNodesWithText("Sketch.png").fetchSemanticsNodes().isEmpty() }

        compose.onNodeWithContentDescription("Read aloud").performClick()
        awaitDescription("Pause audio")
        compose.waitUntil(7_000) { audioTarget.isCompleted }
        compose.runOnUiThread { assertEquals(ReadAloudTarget(workspace, id, "main"), playback.current?.target) }
        compose.onNodeWithTag("reply_audio_buffering").assertIsDisplayed()
        compose.onNodeWithContentDescription("Pause audio").performScrollTo().assertIsDisplayed().performClick()
        awaitDescription("Resume audio")
        releaseAudio.complete(Unit)
        compose.waitUntil(7_000) { compose.runOnUiThread { playback.seekable } }
        val audioSeek = compose.onNodeWithTag("reply_audio_seek").assertIsEnabled()
        audioSeek.performTouchInput { click(Offset(width * 0.57f, centerY)) }
        compose.waitUntil(7_000) { compose.runOnUiThread { playback.positionMs in 6_300L..7_500L } }
        compose.onNodeWithContentDescription("Playback speed").performClick()
        compose.onNodeWithText("1.5×").performClick()
        compose.waitUntil(7_000) { compose.runOnUiThread { playback.speed == 1.5f } }
        compose.onNodeWithText("Save audio").assertDoesNotExist()
        saveFixturePreview("reply-audio")
        compose.onNodeWithContentDescription("Resume audio").performClick()
        awaitDescription("Pause audio")
        compose.runOnUiThread { playback.stop() }

        compose.onNodeWithContentDescription("Open history").performClick()
        compose.onNodeWithText("Planning a small garden").assertIsDisplayed()
        saveFixturePreview("history")
        compose.onNodeWithContentDescription("Search chats").performTextInput("garden")
        awaitText("Planning a small garden")
        compose.onNode(hasText("A weekend reading list") and hasAnyAncestor(hasTestTag("history_drawer"))).assertDoesNotExist()
        compose.onNodeWithContentDescription("Close history").performClick()
        compose.onNodeWithContentDescription("Reading tools").performClick()
        compose.onNodeWithText("Find in conversation").assertIsDisplayed()
        compose.onNodeWithText("Find in conversation").performClick()
        compose.onNodeWithText("Close").performClick()

        val draft = "Reply tied to the first branch."
        compose.onNodeWithTag("reply_composer").performClick()
        if (InstrumentationRegistry.getArguments().getString("fixture-preview") == "true") {
            compose.waitUntil(8_000) {
                compose.runOnUiThread {
                    compose.activity.window.decorView.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true
                }
            }
            compose.onNodeWithTag("reply_composer").assertIsDisplayed()
        }
        compose.onNodeWithTag("reply_composer").performTextInput(draft)
        compose.onNodeWithContentDescription("Save draft").performClick()
        awaitText("Draft saved")

        compose.onNodeWithText("Branch 1").performClick()
        compose.onNodeWithText("Branch 2").performClick()
        compose.onNodeWithText("Alternative reply").assertIsDisplayed()
        compose.onNodeWithText("return (words + 219) / 220", substring = true).assertDoesNotExist()
        awaitComposer()
        awaitText("Standard model")
        compose.onNodeWithText("Extended").assertDoesNotExist()
        compose.onNodeWithText(documentName).assertDoesNotExist()
        compose.onNodeWithText(draft).assertDoesNotExist()
        compose.onNodeWithContentDescription("More reply actions").performClick()
        compose.onNodeWithText("Reply details").performClick()
        compose.onNodeWithText("Fixed model").assertIsDisplayed()
        compose.onAllNodesWithText("Unavailable").assertCountEquals(2)
        compose.onNodeWithText("fixture-resolved").assertDoesNotExist()
        compose.onNodeWithText("Extended").assertDoesNotExist()
        compose.onNodeWithText("Close").performClick()

        val unsaved = "An unsaved note for the other branch."
        compose.onNodeWithTag("reply_composer").performTextInput(unsaved)
        compose.onNodeWithText("Branch 2").performClick()
        compose.onNodeWithText("Current branch").performClick()
        awaitText("Extended")
        compose.onNodeWithText(documentName).assertIsDisplayed()
        compose.onNodeWithContentDescription("Remove $documentName").performClick()
        compose.waitUntil(8_000) { compose.onAllNodesWithText(documentName).fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithTag("reply_composer").assertTextContains(draft)
        compose.onNodeWithText("Branch 1").performClick()
        compose.onNodeWithText("Branch 2").performClick()
        compose.onNodeWithTag("reply_composer").assertTextContains(unsaved)

        compose.onNodeWithText("Saved drafts").performClick()
        awaitText(draft)
        compose.onNodeWithText(draft).performClick()
        compose.onNodeWithText("This draft is saved for a different reply point.").assertIsDisplayed()
        compose.onNodeWithText(draft).assertIsDisplayed()
        compose.onNodeWithText("Close").performClick()
        compose.onNodeWithTag("reply_composer").assertTextContains(unsaved)

        compose.runOnUiThread { failThreadRead = true }
        compose.onNodeWithContentDescription("Reading tools").performClick()
        compose.onNodeWithText("Refresh conversation").performClick()
        awaitText("Retry refresh")
        compose.onNodeWithText("Alternative reply").assertIsDisplayed()
        compose.onNodeWithTag("reply_composer").assertTextContains(unsaved)
        compose.runOnUiThread {
            failThreadRead = false
            availableThread = thread.copy(title = "Kotlin notes updated", selectedHead = "alternate", heads = listOf("alternate", "main"))
        }
        compose.onNodeWithText("Retry refresh").performClick()
        awaitText("Kotlin notes updated")
        compose.onNodeWithText("Alternative reply").assertIsDisplayed()
        compose.onNodeWithTag("reply_composer").assertTextContains(unsaved)

        compose.onNodeWithContentDescription("Chat home").performClick()
        val prompt = "Outline a rainy-day walk."
        compose.onNodeWithTag("home_composer").performTextInput(prompt)
        compose.onNodeWithContentDescription("Send message").assertIsEnabled()
    }

    private fun openManualChatGptLink() {
        compose.onNodeWithContentDescription("Settings").performClick()
        compose.onNodeWithText("App links").performScrollTo().performClick()
        compose.onNodeWithText("Open a ChatGPT link").performScrollTo().performClick()
    }

    private fun awaitComposer() {
        compose.waitUntil(7_000) {
            compose.onAllNodes(hasTestTag("reply_composer") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    @OptIn(UnstableApi::class)
    fun chatGptLinksStayInChudAcrossSignInAndFollowTheExactMessage() {
        val first = "00000000-0000-4000-8000-a00000001025"
        val second = "00000000-0000-4000-8000-a00000001033"
        val message = "00000000-0000-4000-8000-a00000001011"
        val share = "00000000-0000-4000-8000-a00000001037"
        val project = "g-p-0123456789abcdef0123456789abcdef"
        val workspace = "a".repeat(64)
        fun response(payload: String) = ProviderResponse.parse("""{"scope":"$workspace","payload":$payload}""")
        val page = response("""{"items":[{"id":"$first","title":"Original conversation"}]}""").conversations(0, 25)
        val sourceThread = response(
            """{"conversation_id":"$first","title":"Original conversation","current_node":"links","mapping":{
              "links":{"message":{"author":{"role":"assistant"},"content":"[Linked reply](https://chatgpt.com/c/$second#message-$message)\n\n[ChatGPT settings](https://chatgpt.com/settings)\n\n[External source](https://example.test/source?q=a%2Fb#part)"}}
            }}""",
        ).thread(first)
        val linkedThread = response(
            """{"conversation_id":"$second","title":"Target conversation","current_node":"current","mapping":{
              "root":{"message":{"author":{"role":"user"},"content":"Choose an answer"}},
              "current":{"parent":"root","message":{"author":{"role":"assistant"},"content":"Current reply"}},
              "alternate":{"parent":"root","message":{"id":"$message","author":{"role":"assistant"},"content":"Exact linked reply"}}
            }}""",
        ).thread(second)
        val sharedThread = response(
            """{"conversation_id":"$share","title":"Shared notes","current_node":"snapshot","mapping":{
              "snapshot":{"message":{"author":{"role":"assistant"},"content":"Read-only snapshot"}}
            }}""",
        ).sharedThread(share)
        var signedIn = false
        val requested = mutableListOf<String>()
        val external = mutableListOf<Intent>()

        val browser = object : ContextWrapper(context) {
            override fun startActivity(intent: Intent) {
                external += intent
            }
        }
        val source = object : FixtureFeed() {
            override suspend fun list(offset: Int, scope: String?) = if (signedIn) page else throw ProviderReadFailure(401)
            override suspend fun thread(id: String, scope: String) = when (id) {
                first -> sourceThread
                second -> linkedThread
                else -> error("Unexpected conversation route")
            }.also {
                check(scope == workspace)
                requested += id
            }
            override suspend fun models(scope: String) = emptyList<ProviderModel>()

            override suspend fun sharedThread(id: String, scope: String): ProviderThread {
                check(id == share && scope == workspace)
                return sharedThread
            }

            override suspend fun projects(scope: String, cursor: String?): ProviderCursorPage<ProviderProject> {
                check(scope == workspace && cursor == null)
                return ProviderCursorPage(listOf(ProviderProject(project, "Writing project")), null)
            }

            override suspend fun projectThreads(id: String, scope: String, cursor: String?): ProviderCursorPage<ProviderConversation> {
                check(id == project && scope == workspace && cursor == null)
                return ProviderCursorPage(listOf(ProviderConversation(second, "Project conversation")), null)
            }
        }
        compose.setContent {
            val scope = rememberCoroutineScope()
            val state = remember { NativeWorkspaceState(source, scope) }
            LaunchedEffect(Unit) { state.refresh() }
            BackHandler(state.selected != null || state.projectsOpen, onBack = state::back)
            ChudTheme() {
                NativeWorkspaceScreen(
                    state,
                    BranchDraftStore(context, draftDatabase),
                    signIn = {
                        signedIn = true
                        state.refresh()
                    },
                    openExternal = browser::openExternalLink,
                )
            }
        }

        awaitText("Connect ChatGPT")
        openManualChatGptLink()
        compose.onNodeWithTag("chatgpt_link_input").performTextInput("https://chatgpt.com/c/$first")
        compose.onNodeWithText("Open in Chud").performClick()
        compose.onNodeWithText("Continue with ChatGPT").performClick()
        awaitText("Original conversation")

        compose.onNodeWithText("ChatGPT settings").performFirstLinkClick()
        compose.onNodeWithTag("native_settings").assertIsDisplayed()
        compose.onNode(hasText("Settings") and hasAnyAncestor(hasTestTag("native_settings"))).assertIsDisplayed()
        compose.onNodeWithContentDescription("Close settings").performClick()
        compose.onNodeWithText("External source").performFirstLinkClick()
        compose.onNodeWithText("Linked reply").performFirstLinkClick()
        awaitText("Exact linked reply")
        compose.onNodeWithText("Current reply").assertDoesNotExist()
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        awaitText("Original conversation")
        compose.runOnUiThread {
            assertEquals(listOf(first, second, first), requested)
            assertEquals(Intent.ACTION_VIEW, external.single().action)
            assertEquals("https://example.test/source?q=a%2Fb#part", external.single().dataString)
            check(!browser.openExternalLink(ChatGptLink.External("https://chatgpt.com/c/$first")))
        }
        compose.onNodeWithContentDescription("Chat home").performClick()
        openManualChatGptLink()
        compose.onNodeWithTag("chatgpt_link_input").performTextInput("https://chatgpt.com/share/$share")
        compose.onNodeWithText("Open in Chud").performClick()
        awaitText("Read-only snapshot")
        compose.onNodeWithText("Shared conversation").assertIsDisplayed()
        compose.onNodeWithTag("reply_composer").assertDoesNotExist()
        saveFixturePreview("shared")

        compose.onNodeWithContentDescription("Open history").performClick()
        compose.onNodeWithText("All projects").performClick()
        awaitText("Writing project")
        saveFixturePreview("projects")
        compose.onNodeWithContentDescription("Open history").performClick()
        val drawer = hasAnyAncestor(hasTestTag("history_drawer"))
        compose.waitUntil(7_000) { compose.onAllNodes(hasText("Writing project") and drawer).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasText("Writing project") and drawer).performClick()
        awaitText("Project conversation")
        saveFixturePreview("history-projects")
        compose.onNode(hasText("Project conversation") and drawer).performClick()
        awaitText("Current reply")
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        awaitText("Project conversation")
    }

    @Test
    @OptIn(UnstableApi::class)
    fun settingsReadsTheActiveUsagePoolAndPersistsAppearance() {
        val account = "a".repeat(64)
        val source = object : FixtureFeed() {
            override suspend fun list(offset: Int, scope: String?) = ProviderConversationPage(account, emptyList(), null)
            override suspend fun thread(id: String, scope: String): ProviderThread = error("Unexpected thread lookup")
            override suspend fun models(scope: String): List<ProviderModel> = error("Unexpected model lookup")
            override suspend fun usage(scope: String): ProviderUsage {
                assertEquals(account, scope)
                return ProviderUsage("fixture", null, ProviderUsageWindow(604_800, BigDecimal("37"), 1_800_000_000),
                    ProviderCredits(BigDecimal("2450"), false))
            }
        }
        val preferencesFile = draftDatabase + ".appearance"
        val appearance = AppearancePreferences(context, preferencesFile)
        compose.setContent {
            val scope = rememberCoroutineScope()
            val state = remember { NativeWorkspaceState(source, scope) }
            LaunchedEffect(state) { state.refresh() }
            ChudTheme(systemTypeface=appearance.systemTypeface) {
                NativeWorkspaceScreen(state, BranchDraftStore(context, draftDatabase), signIn = {}, openExternal = { false }, appearance = appearance)
            }
        }
        awaitText("Wot’s the plan?")
        compose.onNodeWithContentDescription("Open history").performClick()
        compose.onNodeWithText("Settings").performClick()
        compose.onNodeWithTag("native_settings").assertIsDisplayed()
        saveFixturePreview("settings-index")
        compose.onNodeWithText("Usage").performClick()
        awaitText("Weekly limit")
        compose.onNodeWithText("63% left").assertIsDisplayed()
        compose.onNodeWithText("Credits").assertIsDisplayed()
        compose.onNodeWithText(NumberFormat.getNumberInstance().format(2450)).assertIsDisplayed()
        saveFixturePreview("usage-settings")
        compose.onNodeWithContentDescription("Back to settings").performClick()
        compose.onNodeWithText("Appearance").performClick()
        compose.onNodeWithText("Android system font").performScrollTo().performClick()
        compose.runOnUiThread { assertTrue(AppearancePreferences(context, preferencesFile).systemTypeface) }
        compose.onNodeWithContentDescription("Back to settings").performClick()
        compose.onNodeWithText("Account").performClick()
        compose.onNodeWithText("Connected to ChatGPT").assertIsDisplayed()
    }

    @Test
    @OptIn(UnstableApi::class)
    fun renameKeepsTheEditAcrossAConflictAndChecksAnUncertainWriteWithoutResending() {
        val account = "a".repeat(64)
        val conversation = "00000000-0000-4000-8000-a00000001025"
        val original = "Original fixture title"
        val changed = "Title entered elsewhere"
        val proposed = "New title for this chat"
        var remoteTitle = original
        val attempts = mutableListOf<Pair<String?, String>>()
        val source = object : FixtureFeed() {
            override suspend fun list(offset: Int, scope: String?) =
                ProviderConversationPage(account, listOf(ProviderConversation(conversation, remoteTitle)), null)
            override suspend fun thread(id: String, scope: String): ProviderThread {
                assertEquals(conversation, id)
                assertEquals(account, scope)
                return ProviderResponse.parse(
                    """{"scope":"$scope","payload":{"id":"$id","title":"$remoteTitle","mapping":{
                        "one":{"message":{"author":{"role":"assistant"},"content":"Title fixture reply"}}
                    },"current_node":"one"}}""",
                ).thread(id)
            }
            override suspend fun models(scope: String): List<ProviderModel> = error("Unexpected model lookup")
            override suspend fun renameThread(id: String, scope: String, previous: String?, title: String): ProviderTitleUpdate {
                assertEquals(conversation, id)
                assertEquals(account, scope)
                attempts += previous to title
                if (remoteTitle != previous) return ProviderTitleUpdate(ConversationTitleOutcome.CHANGED, ProviderConversation(id, remoteTitle))
                remoteTitle = title
                return ProviderTitleUpdate(ConversationTitleOutcome.UNCONFIRMED, null)
            }
        }
        compose.setContent {
            val scope = rememberCoroutineScope()
            val state = remember { NativeWorkspaceState(source, scope) }
            LaunchedEffect(state) { state.refresh() }
            ChudTheme() {
                NativeWorkspaceScreen(state, BranchDraftStore(context, draftDatabase), signIn = {}, openExternal = { false })
            }
        }
        awaitText(original)
        val landing = hasAnyAncestor(hasTestTag("workspace_landing"))
        compose.onNode(hasText(original) and landing).performClick()
        awaitText("Title fixture reply")
        compose.onNodeWithContentDescription("Reading tools").performClick()
        compose.onNodeWithText("Rename chat").performClick()
        val title = compose.onNodeWithTag("chat_title_input")
        title.performTextReplacement(proposed)
        compose.runOnUiThread { remoteTitle = changed }
        compose.onNodeWithText("Save title").performClick()
        awaitText("The title changed to $changed. Review your edit before saving.")
        title.assertTextContains(proposed)
        saveFixturePreview("rename-chat")
        compose.onNodeWithText("Save title").performClick()
        awaitText("Check title")
        compose.onNodeWithText("Check title").performClick()
        compose.waitUntil(7_000) { compose.onAllNodesWithText("Check title").fetchSemanticsNodes().isEmpty() }
        compose.onNode(hasText(proposed) and !hasAnyAncestor(hasTestTag("history_drawer"))).assertIsDisplayed()
        compose.onNodeWithContentDescription("Chat home").performClick()
        compose.onNode(hasText(proposed) and landing).assertIsDisplayed()
        compose.runOnUiThread { assertEquals(listOf(original to proposed, changed to proposed), attempts) }
    }

    @Test
    @OptIn(UnstableApi::class)
    fun archivedChatsUseTheNativeReaderAndRestoreAfterAnUncertainResponse() {
        val account = "a".repeat(64)
        val conversation = "00000000-0000-4000-8000-a00000001025"
        val firstArchive = ProviderConversation("00000000-0000-4000-8000-a00000001014", "Garden research")
        val fixture = ProviderConversation(conversation, "Planning a weekend trip")
        var remotelyArchived = false
        val writes = mutableListOf<Boolean>()
        val source = object : FixtureFeed() {
            override suspend fun list(offset: Int, scope: String?) =
                ProviderConversationPage(account, listOf(fixture).filterNot { remotelyArchived }, null)

            override suspend fun archived(offset: Int, scope: String): ProviderConversationPage {
                assertEquals(account, scope)
                return when (offset) {
                    0 -> ProviderConversationPage(account, listOf(firstArchive), 1)
                    1 -> ProviderConversationPage(account, listOf(fixture).filter { remotelyArchived }, null)
                    else -> error("Unexpected archive offset")
                }
            }

            override suspend fun thread(id: String, scope: String): ProviderThread {
                assertEquals(conversation, id)
                assertEquals(account, scope)
                return ProviderResponse.parse(
                    """{"scope":"$scope","payload":{"id":"$id","title":"${fixture.title}","is_archived":$remotelyArchived,"mapping":{
                        "reply":{"message":{"author":{"role":"assistant"},"content":"Weekends are quieter in early spring."}}
                    },"current_node":"reply"}}""",
                ).thread(id)
            }

            override suspend fun models(scope: String): List<ProviderModel> = error("Unexpected model lookup")

            override suspend fun setArchived(id: String, scope: String, archived: Boolean): ProviderArchiveUpdate {
                assertEquals(conversation, id)
                assertEquals(account, scope)
                writes += archived
                remotelyArchived = archived
                return if (archived) ProviderArchiveUpdate(ConversationArchiveOutcome.CONFIRMED, true)
                else ProviderArchiveUpdate(ConversationArchiveOutcome.UNCONFIRMED, null)
            }
        }
        lateinit var state: NativeWorkspaceState
        compose.setContent {
            val scope = rememberCoroutineScope()
            state = remember { NativeWorkspaceState(source, scope) }
            LaunchedEffect(state) { state.refresh() }
            ChudTheme() {
                NativeWorkspaceScreen(state, BranchDraftStore(context, draftDatabase), signIn = {}, openExternal = { false })
            }
        }
        val title = requireNotNull(fixture.title)
        val landing = hasAnyAncestor(hasTestTag("workspace_landing"))
        awaitText(title)
        compose.onNode(hasText(title) and landing).performClick()
        awaitText("Weekends are quieter in early spring.")
        compose.onNodeWithContentDescription("Reading tools").performClick()
        compose.onNodeWithText("Archive chat").performClick()
        compose.onNodeWithTag("confirm_archive_change").performClick()
        compose.waitUntil(7_000) { compose.onAllNodesWithText("Cancel").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithContentDescription("Chat home").performClick()
        compose.onNode(hasText(title) and landing).assertDoesNotExist()
        compose.onNodeWithContentDescription("Open history").performClick()
        compose.onNodeWithText("Settings").performClick()
        compose.onNodeWithText("Archived chats").performClick()
        awaitText("Load more archived chats")
        compose.onNodeWithText("Load more archived chats").performClick()
        awaitText(title)
        saveFixturePreview("archived-chats")
        compose.onNodeWithText(title).performClick()
        awaitText("Weekends are quieter in early spring.")
        compose.runOnUiThread { state.back() }
        awaitText("Load more archived chats")
        compose.onNodeWithText("Load more archived chats").performClick()
        awaitText(title)
        compose.onNodeWithContentDescription("Restore $title").performClick()
        compose.onNodeWithTag("confirm_archive_change").performClick()
        awaitText("Check status")
        compose.onNodeWithTag("confirm_archive_change").performClick()
        awaitText("Load more archived chats")
        compose.onNodeWithText("Load more archived chats").performClick()
        compose.onNode(hasText(title) and hasAnyAncestor(hasTestTag("archived_chats"))).assertDoesNotExist()
        compose.onNodeWithContentDescription("Back to settings").performClick()
        compose.onNodeWithContentDescription("Close settings").performClick()
        compose.onNode(hasText(title) and landing).assertIsDisplayed()
        compose.runOnUiThread { assertEquals(listOf(true, false), writes) }
    }

    @Test
    @OptIn(UnstableApi::class)
    fun historySearchPagesBeyondRecentsAndJumpsToTheMatchingBranch() {
        val account = "a".repeat(64)
        val recent = ProviderConversation("00000000-0000-4000-8000-a00000001014", "Recent notes")
        val first = "00000000-0000-4000-8000-a00000001012"
        val archive = "00000000-0000-4000-8000-a00000001025"
        val message = "00000000-0000-4000-8000-a00000001007"
        val obsoleteStarted = CompletableDeferred<Unit>()
        val obsoleteCancelled = CompletableDeferred<Unit>()
        val source = object : FixtureFeed() {
            override suspend fun list(offset: Int, scope: String?) = ProviderConversationPage(account, listOf(recent), null)

            override suspend fun search(scope: String, query: String, cursor: String?): ProviderCursorPage<ProviderHistoryMatch> {
                assertEquals(account, scope)
                if (query == "obsolete") {
                    obsoleteStarted.complete(Unit)
                    try {
                        awaitCancellation()
                    } finally {
                        obsoleteCancelled.complete(Unit)
                    }
                }
                assertEquals("alpine", query)
                val payload = when (cursor) {
                    null -> """{"items":[{"id":"$first","title":"Weekend packing list","snippet":"Bring alpine boots and spare socks."}],"cursor":"page-2"}"""
                    "page-2" -> """{"items":[{"id":"$archive","title":"Trail conditions","message":"$message","snippet":"The alpine route is clear after sunrise.","archived":true}],"cursor":null}"""
                    else -> error("Unexpected search cursor")
                }
                return ProviderResponse.parse("""{"scope":"$scope","payload":$payload}""").historyMatches()
            }

            override suspend fun thread(id: String, scope: String): ProviderThread {
                assertEquals(archive, id)
                assertEquals(account, scope)
                return ProviderResponse.parse(
                    """{"scope":"$scope","payload":{"id":"$id","title":"Trail conditions","is_archived":true,"mapping":{
                        "prompt":{"message":{"author":{"role":"user"},"content":"When is the trail open?"}},
                        "default":{"parent":"prompt","message":{"author":{"role":"assistant"},"content":"Default trail report"}},
                        "alternate":{"parent":"prompt","message":{"id":"$message","author":{"role":"assistant"},"content":"Matching reply about alpine conditions"}}
                    },"current_node":"default"}}""",
                ).thread(id)
            }

            override suspend fun models(scope: String): List<ProviderModel> = error("Unexpected model lookup")
        }
        compose.setContent {
            val scope = rememberCoroutineScope()
            val state = remember { NativeWorkspaceState(source, scope) }
            LaunchedEffect(state) { state.refresh() }
            ChudTheme() {
                NativeWorkspaceScreen(state, BranchDraftStore(context, draftDatabase), signIn = {}, openExternal = { false })
            }
        }
        awaitText(requireNotNull(recent.title))
        compose.onNodeWithContentDescription("Open history").performClick()
        val input = compose.onNodeWithContentDescription("Search chats")
        input.performTextInput("obsolete")
        compose.waitUntil(7_000) { obsoleteStarted.isCompleted }
        input.performTextReplacement("alpine")
        compose.waitUntil(7_000) { obsoleteCancelled.isCompleted }
        awaitText("Bring alpine boots and spare socks.")
        compose.onNodeWithText("More results").performClick()
        awaitText("The alpine route is clear after sunrise.")
        compose.onNodeWithText("Archived").assertIsDisplayed()
        saveFixturePreview("history-search")
        compose.onNodeWithText("Trail conditions").performClick()
        awaitText("Matching reply about alpine conditions")
        compose.onNodeWithText("Default trail report").assertDoesNotExist()
    }

    @Test
    @OptIn(UnstableApi::class)
    fun composerShowsCachedTiersWhileTheLiveCatalogueRefreshes() {
        val account = "a".repeat(64)
        val standard = ProviderThinkingEffort("standard", "Standard", null)
        val high = ProviderThinkingEffort("high", "High", null)
        val old = ProviderModel(
            "old-sol", "GPT-6.1 Sol", null,
            listOf(standard, ProviderThinkingEffort("extended", "High", null)), "standard",
        )
        val fresh = ProviderModel(
            "gpt-6.2-astra", "GPT-6.2 Astra", null,
            listOf(ProviderThinkingEffort("min", "Light", null), high, ProviderThinkingEffort("max", "Max", null),
                ProviderThinkingEffort("ultra", "Ultra", null, available = false)),
            "high", workMode = true,
        )
        val additional = ProviderModel("additional", "Example additional model", null)
        val cached = ModelCatalogue(listOf(old), old, listOf(ModelRelease("6.1", mapOf(ModelTier.SOL to old))), emptyList())
        val replacement = ModelCatalogue(
            listOf(fresh, old, additional), fresh,
            listOf(ModelRelease("6.2", mapOf(ModelTier.ASTRA to fresh))) + cached.releases,
            listOf(additional),
        )
        val requested = CompletableDeferred<Unit>()
        val response = CompletableDeferred<ModelCatalogue>()
        val keptFile = kotlinx.coroutines.runBlocking {
            ComposerDraftStore(context, composerDirectory).stage(
                ComposerAddress(account), "picker-fixture.txt", "text/plain", "Keep this attachment.".byteInputStream(),
            )
        }
        val source = object : FixtureFeed() {
            override suspend fun list(offset: Int, scope: String?) = ProviderConversationPage(account, emptyList(), null)
            override suspend fun thread(id: String, scope: String): ProviderThread = error("Unexpected thread read")
            override suspend fun models(scope: String): List<ProviderModel> = error("Use the merged model catalogue")
            override suspend fun cachedModelCatalogue(scope: String): ModelCatalogue {
                assertEquals(account, scope)
                return cached
            }
            override suspend fun modelCatalogue(scope: String): ModelCatalogue {
                assertEquals(account, scope)
                requested.complete(Unit)
                return response.await()
            }
        }
        compose.setContent {
            val scope = rememberCoroutineScope()
            val state = remember { NativeWorkspaceState(source, scope) }
            LaunchedEffect(state) { state.refresh() }
            ChudTheme() {
                val composerStore = remember { ComposerDraftStore(context, composerDirectory) }
                NativeWorkspaceScreen(
                    state, BranchDraftStore(context, draftDatabase), signIn = {}, openExternal = { false }, composerStore = composerStore,
                )
            }
        }
        val model = compose.onNodeWithTag("composer_model_choice")
        awaitText(old.title)
        compose.waitUntil(7_000) { requested.isCompleted }
        model.assertTextContains("Standard").performClick()
        compose.onNodeWithTag("model_tier_sol").assertIsEnabled()
        compose.onNodeWithTag("model_tier_luna").assertIsNotEnabled()
        compose.onNodeWithText("Loading models…").assertDoesNotExist()
        response.complete(replacement)
        awaitText("6.2")
        val newest = compose.onNodeWithTag("model_release_6.2")
        val older = compose.onNodeWithTag("model_release_6.1")
        newest.assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, true))
        check(older.fetchSemanticsNode().boundsInRoot.right <= newest.fetchSemanticsNode().boundsInRoot.left)
        val tierBounds = listOf("luna", "tera", "sol", "astra").map { tier ->
            compose.onNodeWithTag("model_tier_$tier").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        }
        check(tierBounds.zipWithNext().all { (left, right) -> left.right <= right.left }) {
            "Expected Luna, Tera, Sol, and Astra in a single left-to-right row"
        }
        compose.onNodeWithTag("model_tier_sol").assertIsNotEnabled()
        compose.onNodeWithTag("model_tier_astra").assertIsEnabled()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, true))
        compose.onNodeWithTag("active_picker_model").assertTextContains(fresh.title)
        model.assertTextContains("High")
        compose.onNodeWithText("Use ${fresh.title} from account").assertDoesNotExist()
        val picker = compose.onNodeWithTag("composer_model_picker")
        val scale = compose.onNodeWithTag("composer_effort_scale")
        val pickerBounds = picker.fetchSemanticsNode().boundsInRoot
        val scaleBounds = scale.fetchSemanticsNode().boundsInRoot
        scale.performTouchInput {
            down(Offset(width * 0.4f, centerY))
            moveTo(Offset(width * 0.98f, centerY))
        }
        scale.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Ultra, unavailable"))
        assertEquals(pickerBounds, picker.fetchSemanticsNode().boundsInRoot)
        assertEquals(scaleBounds, scale.fetchSemanticsNode().boundsInRoot)
        scale.performTouchInput { moveTo(Offset(width * 0.81f, centerY)) }
        scale.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Max"))
        compose.onNodeWithTag("composer_effort_description").assertTextContains("FrontierCode 2.0 (Codex) · 44.2%", substring = true)
        assertEquals(pickerBounds, picker.fetchSemanticsNode().boundsInRoot)
        assertEquals(scaleBounds, scale.fetchSemanticsNode().boundsInRoot)
        scale.performTouchInput {
            moveTo(Offset(width * 0.98f, centerY))
            up()
        }
        scale.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "High"))
        model.assertTextContains("High")
        saveFixturePreview("model-tiers")
        older.performClick()
        compose.waitUntil(7_000) {
            compose.onAllNodes(hasTestTag("active_picker_model") and hasText(old.title)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Done").performClick()
        model.assertTextContains(old.title).assertTextContains("High")
        model.performClick()
        older.assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, true))
        newest.assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, false))
        compose.onNodeWithTag("model_tier_sol").assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, true))
        scale.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "High"))
        newest.performClick()
        compose.waitUntil(7_000) {
            compose.onAllNodes(hasTestTag("active_picker_model") and hasText(fresh.title)).fetchSemanticsNodes().isNotEmpty()
        }
        scale.performTouchInput { click(Offset(width * 0.81f, centerY)) }
        compose.waitUntil(7_000) {
            compose.onAllNodes(hasTestTag("composer_model_choice") and hasText("Max") and isEnabled())
                .fetchSemanticsNodes().isNotEmpty()
        }
        older.performClick()
        compose.waitUntil(7_000) {
            compose.onAllNodes(hasTestTag("active_picker_model") and hasText(old.title)).fetchSemanticsNodes().isNotEmpty()
        }
        scale.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Max, unavailable"))
        model.assertTextContains("Max", substring = true)
        compose.onNodeWithText("Other models").performClick()
        compose.onNodeWithTag("model_other_additional").performScrollTo().performClick()
        compose.waitUntil(7_000) {
            compose.onAllNodes(hasTestTag("active_picker_model") and hasText(additional.title))
                .fetchSemanticsNodes().isNotEmpty()
        }
        model.assertTextContains("Max", substring = true)
        compose.onNodeWithText("Done").performClick()
        model.performClick()
        compose.onNodeWithTag("model_other_additional").assertIsDisplayed().assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, true))
        newest.performClick()
        compose.waitUntil(7_000) {
            compose.onAllNodes(hasTestTag("active_picker_model") and hasText(fresh.title)).fetchSemanticsNodes().isNotEmpty()
        }
        scale.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Max"))
        compose.onNodeWithText("Done").performClick()
        model.assertTextContains(fresh.title).assertTextContains("Max")
        val stored = kotlinx.coroutines.runBlocking { ComposerDraftStore(context, composerDirectory).read(ComposerAddress(account)) }
        assertEquals("max", stored.choice?.effort)
        assertEquals("gpt-6.2-astra", stored.choice?.model)
        assertEquals(listOf(keptFile), stored.attachments)
    }

    @Test
    @OptIn(UnstableApi::class)
    fun releaseChipsImmediatelySelectTheSameTierOrTheNearestAvailableOffer() {
        val account = "a".repeat(64)
        val high = ProviderThinkingEffort("high", "High", null)
        fun model(id: String, title: String) = ProviderModel(id, title, null, listOf(high), "high")
        val oldSol = model("old-sol", "GPT-6.1 Sol")
        val oldAstra = model("old-astra", "GPT-6.1 Astra")
        val newSol = model("new-sol", "GPT-6.2 Sol")
        val newAstra = model("new-astra", "GPT-6.2 Astra")
        val tera = model("legacy-tera", "GPT-6.0 Tera")
        val astra = model("legacy-astra", "GPT-6.0 Astra")
        val catalogue = ModelCatalogue(listOf(oldSol, oldAstra, newSol, newAstra, tera, astra), newAstra,
            listOf(ModelRelease("6.2", mapOf(ModelTier.SOL to newSol, ModelTier.ASTRA to newAstra)),
                ModelRelease("6.1", mapOf(ModelTier.SOL to oldSol, ModelTier.ASTRA to oldAstra)),
                ModelRelease("6.0", mapOf(ModelTier.TERA to tera, ModelTier.ASTRA to astra)),
                ModelRelease("5.9", emptyMap())), emptyList())
        val store = ComposerDraftStore(context, composerDirectory)
        kotlinx.coroutines.runBlocking {
            store.choose(ComposerAddress(account), ComposerModelChoice(oldSol.id, oldSol.title, "high", "High"))
        }
        val source = object : FixtureFeed() {
            override suspend fun list(offset: Int, scope: String?) = ProviderConversationPage(account, emptyList(), null)
            override suspend fun modelCatalogue(scope: String) = catalogue
            override suspend fun models(scope: String): List<ProviderModel> = error("Use the merged model catalogue")
            override suspend fun thread(id: String, scope: String): ProviderThread = error("Unexpected thread read")
        }
        compose.setContent {
            val scope = rememberCoroutineScope()
            val state = remember { NativeWorkspaceState(source, scope) }
            LaunchedEffect(state) { state.refresh() }
            ChudTheme() {
                NativeWorkspaceScreen(state, BranchDraftStore(context, draftDatabase), signIn = {}, openExternal = { false }, composerStore = store)
            }
        }
        val control = compose.onNodeWithTag("composer_model_choice")
        awaitText(oldSol.title)
        control.performClick()
        fun assertActive(model: ProviderModel) {
            compose.waitUntil(7_000) {
                compose.onAllNodes(hasTestTag("active_picker_model") and hasText(model.title)).fetchSemanticsNodes().isNotEmpty()
            }
            control.assertTextContains(model.title).assertTextContains("High")
            compose.onNodeWithTag("composer_model_picker").assertIsDisplayed()
        }
        compose.onNodeWithTag("model_release_6.2").performClick()
        assertActive(newSol)
        compose.onNodeWithTag("model_tier_sol").assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, true))
        compose.onNodeWithTag("model_release_6.1").performClick()
        assertActive(oldSol)
        compose.onNodeWithTag("model_tier_astra").performClick()
        assertActive(oldAstra)
        compose.onNodeWithTag("model_release_6.2").performClick()
        assertActive(newAstra)
        compose.onNodeWithTag("model_release_6.1").performClick()
        assertActive(oldAstra)
        compose.onNodeWithTag("model_tier_sol").performClick()
        assertActive(oldSol)
        compose.onNodeWithTag("model_release_6.0").performClick()
        assertActive(tera)
        compose.onNodeWithTag("model_tier_tera").assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, true))
        compose.onNodeWithTag("model_release_5.9").assertIsNotEnabled()
        saveFixturePreview("immediate-release-selection")
        compose.onNodeWithText("Done").performClick()
        val stored = kotlinx.coroutines.runBlocking { store.read(ComposerAddress(account)) }
        assertEquals(tera.id, stored.choice?.model)
        assertEquals("high", stored.choice?.effort)
    }

    @Test
    @OptIn(UnstableApi::class)
    fun editsAnEarlierPromptWithoutReplacingItsBranchOrTheOrdinaryDraft() = editsPromptAndPreservesDraft(false)

    @Test
    @OptIn(UnstableApi::class)
    fun editsAWorkPromptAtItsOwnNodeAndPreservesTheOriginalBranch() = editsPromptAndPreservesDraft(true)

    @Test
    @OptIn(UnstableApi::class)
    fun readingEarlierWorkDuringAnEditKeepsTheViewportWhenItsReplyFinishes() = editsPromptAndPreservesDraft(true, true)

    @Test
    @OptIn(UnstableApi::class)
    fun findingAnEarlierPromptDuringAnEditKeepsTheViewportWhenItsReplyFinishes() = editsPromptAndPreservesDraft(true, true, true)

    @OptIn(UnstableApi::class)
    private fun editsPromptAndPreservesDraft(work: Boolean, reading: Boolean = false, navigation: Boolean = false) {
        val account = "e".repeat(64)
        val id = "00000000-0000-4000-8000-a00000001009"
        val model = ProviderModel(if (work) "fixture-work" else "fixture-chat", if (work) "Fixture Work model" else "Fixture Chat model", null,
            listOf(ProviderThinkingEffort("high", "High", null)), workMode = work)
        val store = ComposerDraftStore(context, composerDirectory)
        val drafts = BranchDraftStore(context, draftDatabase)
        val address = ComposerAddress(account, id, "old-reply")
        kotlinx.coroutines.runBlocking {
            store.choose(address, ComposerModelChoice(model.id, model.title, "high", "High"))
            store.stageLibraryFile(address, ProviderLibraryFile("kept-node", "kept-file", "Draft.txt", "text/plain"))
            drafts.save(DraftConversation(account, id), "old-reply", "Keep the ordinary draft")
        }
        var sent: app.chud.core.TurnRequest? = null
        val finish = CompletableDeferred<Unit>()
        var sends = 0
        fun thread(): ProviderThread {
            val wire = org.json.JSONObject("""{"scope":"$account","payload":{"conversation_origin":"${if (work) "tpp" else "chat"}","conversation_id":"$id",
                "current_node":"old-reply","title":"Editable fixture","mapping":{
                "root":{"message":null},"original":{"parent":"root","message":{"id":"original","author":{"role":"user"},
                    "content":{"content_type":"text","parts":["Original prompt"]},"metadata":{"attachments":[
                        {"id":"file_original","name":"Original.txt","mime_type":"text/plain"}]}}},
                "old-reply":{"parent":"original","message":{"id":"old-reply","author":{"role":"assistant"},"content":"Original answer","end_turn":true}}
            }}}""")
            sent?.takeIf { finish.isCompleted }?.let { request ->
                val payload = wire.getJSONObject("payload")
                val mapping = payload.getJSONObject("mapping")
                val message = org.json.JSONObject(mapping.getJSONObject("original").getJSONObject("message").toString())
                    .put("id", request.operationId).put("content", org.json.JSONObject().put("content_type", "text")
                        .put("parts", org.json.JSONArray().put(request.text)))
                mapping.put(request.operationId, org.json.JSONObject().put("parent", request.parentMessageId).put("message", message))
                mapping.put("edited-reply", org.json.JSONObject("""{"parent":"${request.operationId}","message":{"id":"edited-reply",
                    "author":{"role":"assistant"},"content":"Edited answer","end_turn":true}}"""))
                payload.put("current_node", "edited-reply")
            }
            return ProviderResponse.parse(wire.toString()).thread(id)
        }
        val original = thread()
        val source = object : FixtureFeed() {
            override suspend fun list(offset: Int, scope: String?) = ProviderConversationPage(account, listOf(ProviderConversation(id, "Editable fixture")), null)
            override suspend fun models(scope: String) = listOf(model)
            override suspend fun thread(id: String, scope: String) = thread()
            override suspend fun submit(request: app.chud.core.TurnRequest, observe: suspend (TurnStreamEvent) -> Unit): TurnStreamEnd {
                sends++; sent = request
                observe(TurnStreamEvent.Ready)
                observe(TurnStreamEvent.Dispatched)
                observe(TurnStreamEvent.Input(id))
                finish.await()
                return TurnStreamEnd(true, "done")
            }
        }
        compose.setContent {
            val scope = rememberCoroutineScope()
            val state = remember { NativeWorkspaceState(source, scope) }
            LaunchedEffect(state) { state.refresh() }
            ChudTheme() {
                NativeWorkspaceScreen(state, drafts, {}, { false }, composerStore = store, turnDatabase = draftDatabase)
            }
        }
        awaitText("Editable fixture")
        compose.onNode(hasText("Editable fixture") and hasAnyAncestor(hasTestTag("workspace_landing"))).performClick()
        awaitText("Original answer")
        awaitText(model.title)
        compose.onNodeWithTag("reply_composer").assertTextContains("Keep the ordinary draft")
        compose.onNodeWithText("Edit", substring = false).performClick()
        compose.onNodeWithTag("edit_prompt_field").performTextReplacement("Edited prompt")
        compose.onNodeWithText("Cancel", substring = false).performClick()
        compose.waitUntil(7_000) { compose.onAllNodesWithTag("edit_prompt_field").fetchSemanticsNodes().isEmpty() }
        // Removing Compose dialog nodes can precede Android returning touch focus.
        compose.waitUntil(7_000) { compose.runOnUiThread { compose.activity.hasWindowFocus() } }
        assertEquals(0, sends)
        compose.onNodeWithTag("reply_composer").assertTextContains("Keep the ordinary draft")
        compose.onNodeWithText("Edit", substring = false).performClick()
        compose.waitUntil(7_000) { compose.onAllNodesWithTag("edit_prompt_field").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("edit_prompt_field").assertTextContains("Edited prompt")
        saveFixturePreview(if (work) "work-prompt-edit" else "prompt-edit")
        compose.onNodeWithTag("edit_prompt_send").performClick()
        awaitText("Edited prompt")
        compose.onAllNodes(hasTestTag("message_attachment_download_0") and !isEnabled()).assertCountEquals(1)
        val request = requireNotNull(sent)
        assertEquals(if (work) "original" else "root", request.parentMessageId)
        assertEquals(model.id, request.configuration?.model)
        assertEquals("high", request.configuration?.effort)
        assertEquals(emptyList<app.chud.core.TurnFile>(), request.configuration?.files)
        assertEquals(original.promptEdit("original"), request.configuration?.promptEdit)
        if (reading && navigation) {
            compose.onNodeWithContentDescription("Reading tools").performClick()
            compose.onNodeWithText("Find in conversation").performClick()
            compose.onNodeWithText("Search text").performTextInput("Original prompt")
            compose.onNodeWithText("Go to match").performClick()
        } else if (reading) compose.onNodeWithTag("native_message_list").performTouchInput { swipeDown() }
        finish.complete(Unit)
        assertTrue(thread().retainsEditSource(requireNotNull(request.configuration?.promptEdit)))
        assertTrue(thread().retainsEditedAttachments(requireNotNull(request.configuration?.promptEdit), request.operationId))
        assertTrue(thread().containsInput(request.operationId, request.parentMessageId, request.text))
        assertEquals("edited-reply", thread().completedReplyHead(request.operationId))
        if (reading) {
            // Operation status is opt-in now; wait for the actual reader affordance instead.
            compose.waitUntil(7_000) { runCatching {
                compose.onNodeWithContentDescription("Jump to latest message").assertIsDisplayed()
            }.isSuccess }
            compose.onNodeWithContentDescription("Jump to latest message").assertIsDisplayed().performClick()
        }
        awaitText("Edited answer")
        compose.onNodeWithTag("reply_composer").assertTextContains("Keep the ordinary draft")
        compose.onNodeWithText("Draft at an earlier reply point").assertIsDisplayed()
        assertEquals(1, sends)
        assertTrue(thread().retainsEditSource(requireNotNull(request.configuration?.promptEdit)))
        assertEquals(listOf("original", "old-reply"), thread().visibleMessages("old-reply").map { it.sourceMessageId })
        kotlinx.coroutines.runBlocking {
            assertEquals("Keep the ordinary draft", drafts.read(DraftConversation(account, id), "old-reply")?.text)
            assertEquals("kept-file", (store.read(address).attachments.single() as ComposerAttachment.Library).file.fileId)
        }
        SqliteTurnJournal(context, draftDatabase).use { journal ->
            val reference = requireNotNull(journal.dependencyReference(request.scope, request.operationId))
            assertEquals(app.chud.core.turnInputDigest(request.text), reference.inputDigest)
            assertTrue(reference.finished)
            assertEquals(null, journal.unfinished(account))
        }
        compose.onNodeWithText("Branch 1", substring = true).performClick()
        compose.onNodeWithText("Branch 2", substring = false).performClick()
        awaitText("Original answer")
        compose.onNodeWithText("Edited answer").assertDoesNotExist()
    }

    @Test
    @OptIn(UnstableApi::class)
    fun sendsFromNativeComposerAndKeepsTheChosenConfiguration() {
        val account = "a".repeat(64)
        val conversation = "00000000-0000-4000-8000-a00000001028"
        val store = ComposerDraftStore(context, composerDirectory)
        val model = ProviderModel("fixture-send", "Fixture send model", null,
            listOf(ProviderThinkingEffort("high", "High", null)), "high")
        val reference = kotlinx.coroutines.runBlocking {
            store.choose(ComposerAddress(account), ComposerModelChoice(model.id, model.title, "high", "High"))
            store.stageLibraryFile(ComposerAddress(account), app.chud.core.provider.ProviderLibraryFile(
                "library-node", "file-fixture", "Fixture.txt", "text/plain"))
        }
        val captured = CompletableDeferred<app.chud.core.TurnRequest>()
        val finish = CompletableDeferred<Unit>()
        val updateActivity = CompletableDeferred<Unit>()
        val hideActivity = CompletableDeferred<Unit>()
        val restoreActivity = CompletableDeferred<Unit>()
        var followedSource: String? = null
        var sends = 0
        fun thread(request: app.chud.core.TurnRequest): ProviderThread = ProviderResponse.parse(
            """{"scope":"$account","payload":{"conversation_id":"$conversation","current_node":"reply","mapping":{
                "${request.parentMessageId}":{"parent":null,"message":null},
                "${request.operationId}":{"parent":"${request.parentMessageId}","message":{"id":"${request.operationId}",
                    "author":{"role":"user"},"content":"Native send fixture","metadata":{"attachments":[
                        {"id":"file-fixture","library_file_id":"library-node","name":"Fixture.txt","mime_type":"text/plain"}]}}},
                "reply":{"parent":"${request.operationId}","message":{"author":{"role":"assistant"},
                    "content":"Completed fixture answer","end_turn":true}}
            }}}""",
        ).thread(conversation)
        val source = object : FixtureFeed() {
            override suspend fun list(offset: Int, scope: String?) = ProviderConversationPage(account, emptyList(), null)
            override suspend fun models(scope: String) = listOf(model)
            override suspend fun thread(id: String, scope: String): ProviderThread = thread(captured.await())
            override suspend fun submit(request: app.chud.core.TurnRequest, observe: suspend (TurnStreamEvent) -> Unit): TurnStreamEnd {
                sends++
                captured.complete(request)
                observe(TurnStreamEvent.Ready)
                observe(TurnStreamEvent.Dispatched)
                observe(TurnStreamEvent.Input(conversation))
                suspend fun activity(message: String) {
                    val packet = ProviderResponse.parse(
                        """{"scope":"$account","payload":{"message":$message}}""",
                    )
                    observe(TurnStreamEvent.Activity(conversation, packet.messageActivities(), packet.streamMessage().sourceMessageId,
                        packet.messageActivityTiming(), packet.messageHidesActivity()))
                }
                activity("""{"id":"thinking","author":{"role":"assistant"},"channel":"analysis","status":"in_progress",
                    "content":{"content_type":"thoughts","thoughts":[{"summary":"Comparing official sources.","finished":false}]}}""")
                activity("""{"id":"spawn","author":{"role":"assistant"},"metadata":{"codex_collab_agent_tool_call":{
                    "id":"spawn-checker","tool":"spawnAgent","status":"completed","senderThreadId":"main","receiverThreadIds":["checker"],
                    "agentsStates":{"checker":{"status":"running"}}}}}""")
                hideActivity.await()
                activity("""{"id":"visibility","author":{"role":"assistant"},"content":{"content_type":"reasoning_recap","content":"Never display this"},
                    "metadata":{"reasoning_recap_type":"hide_all"}}""")
                restoreActivity.await()
                activity("""{"id":"visibility","author":{"role":"assistant"},"content":{"content_type":"reasoning_recap","content":""},"metadata":{}}""")
                updateActivity.await()
                activity("""{"id":"thinking","author":{"role":"assistant"},"channel":"analysis","status":"finished_successfully",
                    "content":{"content_type":"thoughts","thoughts":[{"summary":"Checked the official sources.","finished":true}]}}""")
                activity("""{"id":"spawn","author":{"role":"assistant"},"metadata":{"codex_collab_agent_tool_call":{
                    "id":"spawn-checker","tool":"spawnAgent","status":"completed","senderThreadId":"main","receiverThreadIds":["checker"],
                    "agentsStates":{"checker":{"status":"completed","message":"Sources checked."}}}}}""")
                activity("""{"id":"search-display","author":{"role":"assistant"},"metadata":{"rich_reasoning_titles":["Used fixture Library and search"],"dil_v2_reasoning":{
                    "code":"Display code is never executed","appData":{"version":1,"items":[
                        {"id":"connector","type":"connector_call","label":"Reading native fixture reference","isActive":false,"connectorId":"fixture-library","toolName":"read"},
                        {"id":"search","type":"web_search",
                        "label":"Searching documentation","isActive":false,"queries":["Android lifecycle documentation"],
                        "resources":[{"title":"Android lifecycle documentation","url":"https://developer.android.com/guide/components/activities/activity-lifecycle"}]}]}}}}""")
                observe(TurnStreamEvent.Message(conversation, ProviderResponse.parse(
                    """{"scope":"$account","payload":{"message":{"id":"reply","author":{"role":"assistant"},
                        "content":{"content_type":"text","parts":["Streaming fixture answer"]}}}}""",
                ).streamMessage()))
                finish.await()
                return TurnStreamEnd(true, "done")
            }
        }
        compose.setContent {
            val scope = rememberCoroutineScope()
            val state = remember { NativeWorkspaceState(source, scope) }
            LaunchedEffect(state) { state.refresh() }
            ChudTheme() {
                NativeWorkspaceScreen(state, BranchDraftStore(context, draftDatabase), {}, { destination -> followedSource = destination.url; true },
                    composerStore = store, turnDatabase = draftDatabase)
            }
        }
        awaitText(model.title)
        compose.onNodeWithTag("home_composer").performTextInput("Native send fixture")
        compose.onNodeWithContentDescription("Send message").performClick()
        awaitText("Comparing official sources.")
        compose.onNodeWithText("Thinking").assertIsDisplayed()
        compose.onNodeWithText("Comparing official sources.").assertIsDisplayed()
        compose.onNodeWithText("Completed fixture answer").assertDoesNotExist()
        assertFalse(finish.isCompleted)
        saveFixturePreview("live-activity")
        hideActivity.complete(Unit)
        compose.waitUntil(7_000) { compose.onAllNodesWithText("Comparing official sources.").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithText("Thinking").assertIsDisplayed()
        compose.onNodeWithText("Never display this").assertDoesNotExist()
        restoreActivity.complete(Unit)
        awaitText("Comparing official sources.")
        updateActivity.complete(Unit)
        awaitText("Streaming fixture answer")
        awaitText("Checked the official sources.")
        compose.onNodeWithTag("activity_rows").performScrollToNode(hasText("Reading native fixture reference"))
        compose.onNodeWithText("Reading native fixture reference").assertIsDisplayed()
        compose.onNodeWithText("Comparing official sources.").assertDoesNotExist()
        compose.onNodeWithTag("activity_rows").performScrollToNode(hasText("Sources (1)"))
        compose.onNodeWithText("Sources (1)").performClick()
        compose.onNode(hasText("Android lifecycle documentation") and hasClickAction()).performScrollTo().performClick()
        assertEquals("https://developer.android.com/guide/components/activities/activity-lifecycle", followedSource)
        compose.onNodeWithText("Close activity").performClick()
        assertEquals(1, sends)
        val request = kotlinx.coroutines.runBlocking { captured.await() }
        assertEquals("high", request.configuration?.effort)
        assertEquals(model.id, request.configuration?.model)
        assertEquals("file-fixture", request.configuration?.files?.single()?.fileId)
        assertEquals(emptyList<ComposerAttachment>(), kotlinx.coroutines.runBlocking { store.read(ComposerAddress(account)).attachments })
        compose.onNodeWithTag("message_attachments").assertExists()
        compose.onNodeWithTag("message_attachment_download_0").assertIsNotEnabled()
        saveFixturePreview("native-send")
        finish.complete(Unit)
        awaitText("Completed fixture answer")
        compose.onNodeWithTag("new_chat_context").assertDoesNotExist()
        compose.waitUntil(7_000) { compose.onAllNodes(hasTestTag("native_turn_status")).fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithTag("composer_model_choice").assertTextContains(model.title).assertTextContains("High")
        compose.onNodeWithTag("reply_composer").assertIsDisplayed()
        compose.onNodeWithTag("message_attachment_download_0").assertIsEnabled()
        assertEquals(1, sends)
        compose.onNodeWithContentDescription("Open activity").performClick()
        compose.onNodeWithText("Request details").performClick()
        compose.onNodeWithText("Saved input").assertIsDisplayed()
        compose.onNodeWithText("Delivery").assertIsDisplayed()
        compose.onNodeWithText("Message ID").assertDoesNotExist()
        compose.onNodeWithText("Bridge message updates").assertDoesNotExist()
        compose.onNodeWithText("Read ChatGPT message").performScrollTo().performClick()
        compose.onNodeWithText("Streaming fixture answer").assertIsDisplayed()
        compose.onNodeWithText("Received text").assertIsDisplayed()
        compose.onNodeWithText("Native block type").assertDoesNotExist()
        compose.onNodeWithText("Provider message ID").assertDoesNotExist()
        saveFixturePreview("message-transformation")
        compose.onNodeWithText("Close").performClick()
        SqliteTurnJournal(context, draftDatabase).use { journal ->
            assertEquals(null, journal.unfinished(account))
            assertEquals(app.chud.core.TurnState.ACKNOWLEDGED, journal.dependencyReference(request.scope, request.operationId)?.state)
        }
        assertEquals("library-node", reference.file.id)
    }

    @Test
    fun liveActivityRejectsAnotherConversationAndClearsWhenItsSessionLeaves() = kotlinx.coroutines.runBlocking {
        val account = "c".repeat(64)
        val conversation = "00000000-0000-4000-8000-a00000001030"
        val foreign = "00000000-0000-4000-8000-a00000001022"
        val firstActivity = CompletableDeferred<Unit>()
        val nextActivity = CompletableDeferred<Unit>()
        val model = ProviderModel("activity-test", "Activity test", null)
        val update = app.chud.core.provider.ProviderActivity("summary", app.chud.core.provider.ActivityKind.SUMMARY,
            "Thinking", app.chud.core.provider.ActivityState.ACTIVE, text = "Correct scoped summary")
        val source = object : FixtureFeed() {
            override suspend fun list(offset: Int, scope: String?) = ProviderConversationPage(account, emptyList(), null)
            override suspend fun models(scope: String) = listOf(model)
            override suspend fun thread(id: String, scope: String): ProviderThread = error("No graph read expected")
            override suspend fun submit(request: app.chud.core.TurnRequest, observe: suspend (TurnStreamEvent) -> Unit): TurnStreamEnd {
                observe(TurnStreamEvent.Ready)
                observe(TurnStreamEvent.Input(conversation))
                observe(TurnStreamEvent.Activity(conversation, listOf(update)))
                firstActivity.complete(Unit)
                nextActivity.await()
                observe(TurnStreamEvent.Activity(foreign, listOf(update.copy(text = "Foreign summary"))))
                return TurnStreamEnd(true, "done")
            }
        }
        val jobs = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main.immediate)
        try {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main.immediate) {
                val workspace = NativeWorkspaceState(source, jobs)
                workspace.refresh()
                kotlinx.coroutines.withTimeout(7_000) { while (workspace.accountScope == null) kotlinx.coroutines.delay(10) }
                val composer = ComposerSession(ComposerDraftStore(context, composerDirectory))
                val entry = composer.entry(ComposerAddress(account, conversation, "original-parent"))
                composer.load(entry)
                composer.choose(entry, ComposerModelChoice(model.id, model.title))
                val turns = NativeTurnSession(context, workspace, jobs, draftDatabase)
                turns.restore(account, workspace.workspaceGeneration, composer)
                turns.send(entry, TextFieldState("Scope fixture"), composer)
                kotlinx.coroutines.withTimeout(7_000) { firstActivity.await() }
                assertEquals("Correct scoped summary", turns.activity.single().activity.text)
                nextActivity.complete(Unit)
                kotlinx.coroutines.withTimeout(7_000) { while (turns.running) kotlinx.coroutines.delay(10) }
                assertEquals("Correct scoped summary", turns.activity.single().activity.text)
                assertEquals(app.chud.core.TurnState.ACKNOWLEDGED, turns.pending?.state)
                turns.restore(null, workspace.workspaceGeneration + 1)
                assertEquals(emptyList<app.chud.core.provider.ActivityEntry>(), turns.activity)
                assertEquals(emptyList<app.chud.core.provider.ActivityRow>(), turns.activityRows)
            }
        } finally { jobs.coroutineContext[kotlinx.coroutines.Job]?.cancel() }
    }

    @Test
    @OptIn(UnstableApi::class)
    fun nativeQuestionsPreserveDraftsReviewChangesAndSendOnlyExplicitAnswers() {
        compose.runOnUiThread {
            compose.activity.enableEdgeToEdge()
            compose.activity.window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        val account = "e".repeat(64)
        val conversation = "00000000-0000-4000-8000-a00000001031"
        val store = ComposerDraftStore(context, composerDirectory)
        val address = ComposerAddress(account, conversation, "waiting")
        val drafts = BranchDraftStore(context, draftDatabase)
        val model = ProviderModel("question-fixture", "Question fixture model", null,
            listOf(ProviderThinkingEffort("high", "High", null)), "high")
        kotlinx.coroutines.runBlocking {
            drafts.save(DraftConversation(account, conversation), "waiting", "Ordinary draft stays here")
            store.stageLibraryFile(address, ProviderLibraryFile("keep-node", "keep-file", "Keep.txt", "text/plain"))
        }
        var changed = false
        var saved: app.chud.core.TurnRequest? = null
        var sends = 0
        fun thread(): ProviderThread {
            val title = if (changed) "Which color do you prefer?" else "Which color?"
            val wire = org.json.JSONObject("""{"scope":"$account","payload":{"conversation_id":"$conversation","current_node":"waiting","mapping":{
                "root":{"message":null},"question":{"parent":"root","message":{"id":"question","author":{"role":"assistant"},"channel":"analysis",
                    "metadata":{"working_turn_id":"work-fixture","requested_model_slug":"${model.id}","thinking_effort":"high",
                    "codex_request_user_input_async":{"item_id":"call-fixture","questions":[{"title":"$title","options":["Indigo","Amber"]},{"title":"Any detail?"}]}}}},
                "waiting":{"parent":"question","message":{"id":"waiting","author":{"role":"assistant"},"content":"Please choose the details.","end_turn":true}}
            }}}""")
            saved?.let { request ->
                val payload = wire.getJSONObject("payload")
                payload.getJSONObject("mapping").put(request.operationId, org.json.JSONObject().put("parent", request.parentMessageId)
                    .put("message", org.json.JSONObject().put("id", request.operationId).put("author", org.json.JSONObject().put("role", "user"))
                        .put("content", request.text)))
                    .put("answer", org.json.JSONObject().put("parent", request.operationId).put("message", org.json.JSONObject()
                        .put("id", "answer").put("author", org.json.JSONObject().put("role", "assistant"))
                        .put("content", "Your choices are saved.").put("end_turn", true)))
                payload.put("current_node", "answer")
            }
            return ProviderResponse.parse(wire.toString()).thread(conversation)
        }
        val source = object : FixtureFeed() {
            override suspend fun list(offset: Int, scope: String?) = ProviderConversationPage(account, listOf(ProviderConversation(conversation, "Question fixture")), null)
            override suspend fun models(scope: String) = listOf(model)
            override suspend fun thread(id: String, scope: String) = thread()
            override suspend fun submit(request: app.chud.core.TurnRequest, observe: suspend (TurnStreamEvent) -> Unit): TurnStreamEnd {
                sends++
                observe(TurnStreamEvent.Ready)
                observe(TurnStreamEvent.Dispatched)
                saved = request
                observe(TurnStreamEvent.Input(conversation))
                return TurnStreamEnd(true, "done")
            }
        }
        compose.setContent {
            val scope = rememberCoroutineScope()
            val state = remember { NativeWorkspaceState(source, scope) }
            LaunchedEffect(state) { state.refresh() }
            ChudTheme() {
                NativeWorkspaceScreen(state, drafts, {}, { false }, composerStore = store, turnDatabase = draftDatabase)
            }
        }
        awaitText("Question fixture")
        compose.onNode(hasText("Question fixture") and hasAnyAncestor(hasTestTag("workspace_landing"))).performClick()
        awaitText("Answer 2 questions")
        compose.onNodeWithTag("reply_composer").assertIsDisplayed()
        compose.onNodeWithTag("send_question_answers").assertDoesNotExist()
        compose.onNodeWithText("Answer 2 questions").performClick()
        awaitText("Which color?")
        compose.onNodeWithTag("send_question_answers").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Close ChatGPT’s question").performClick()
        awaitText("Ordinary draft stays here")
        compose.onNodeWithTag("reply_composer").assertTextContains("Ordinary draft stays here")
        compose.onNodeWithText("Answer 2 questions").performClick()
        compose.onNodeWithText("Write an answer").performClick()
        compose.onNodeWithTag("question_answer").performTextInput("A custom color")
        compose.onNodeWithText("Amber").performClick()
        compose.onNodeWithText("Write an answer").performClick()
        compose.onNodeWithTag("question_answer").assertTextContains("A custom color")
        compose.onNodeWithText("Indigo").performClick()
        compose.onNodeWithText("Next").performClick()
        compose.onNodeWithTag("question_answer").performClick()
        compose.onNodeWithTag("question_answer").performTextInput("Use the darker shade")
        compose.waitUntil(8_000) {
            compose.runOnUiThread { compose.activity.window.decorView.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true }
        }
        compose.onNodeWithTag("send_question_answers").assertIsDisplayed().assertIsEnabled()
        saveFixturePreview("native-question-keyboard")
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        compose.waitUntil(8_000) {
            compose.runOnUiThread {
                compose.activity.window.decorView.rootWindowInsets?.let {
                    !it.isVisible(WindowInsets.Type.ime()) && it.getInsets(WindowInsets.Type.ime()).bottom == 0
                } == true
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Previous").performClick()
        changed = true
        compose.onNodeWithText("Refresh", useUnmergedTree = true).performClick()
        awaitText("Which color do you prefer?")
        compose.onNodeWithTag("send_question_answers").assertIsNotEnabled()
        compose.onNodeWithText("Review updated questions").performScrollTo().performClick()
        compose.onNodeWithTag("send_question_answers").assertIsEnabled()
        saveFixturePreview("native-question")
        compose.onNodeWithTag("send_question_answers").performClick()
        awaitText("Your choices are saved.")
        compose.waitUntil(7_000) { compose.onAllNodes(hasTestTag("native_questions")).fetchSemanticsNodes().isEmpty() }
        assertEquals(1, sends)
        val request = requireNotNull(saved)
        assertEquals("waiting", request.parentMessageId)
        assertEquals(listOf("Indigo", "Use the darker shade"), request.configuration?.questionReply?.answers?.map { it.answer })
        assertEquals(model.id, request.configuration?.model)
        assertEquals("high", request.configuration?.effort)
        assertEquals(emptyList<app.chud.core.TurnFile>(), request.configuration?.files)
        compose.onNodeWithText(request.text).assertDoesNotExist()
        kotlinx.coroutines.runBlocking {
            assertEquals("Ordinary draft stays here", drafts.read(DraftConversation(account, conversation), "waiting")?.text)
            assertEquals("keep-file", (store.read(address).attachments.single() as ComposerAttachment.Library).file.fileId)
        }
        SqliteTurnJournal(context, draftDatabase).use { assertEquals(null, it.unfinished(account)) }
    }

    @Test
    @OptIn(UnstableApi::class)
    fun followsExternalWorkAndSendsTheRetainedDraftAfterItsCompletedReply() {
        val account = "d".repeat(64)
        val id = "00000000-0000-4000-8000-a00000001038"
        val phase = java.util.concurrent.atomic.AtomicInteger(0)
        val finish = CompletableDeferred<Unit>()
        val start = CompletableDeferred<Unit>()
        val submitted = CompletableDeferred<app.chud.core.TurnRequest>()
        var followCalls = 0
        val store = ComposerDraftStore(context, composerDirectory)
        val oldAddress = ComposerAddress(account, id, "old")
        kotlinx.coroutines.runBlocking {
            store.stageLibraryFile(oldAddress, ProviderLibraryFile("kept-node", "kept-file", "Keep.txt", "text/plain"))
            store.choose(oldAddress, ComposerModelChoice("fixture", "Fixture model", null, null))
        }
        fun thread(): ProviderThread {
            val wire = org.json.JSONObject("""{"scope":"$account","payload":{"conversation_id":"$id","current_node":"old","mapping":{
                "old-user":{"message":{"id":"old-user","author":{"role":"user"},"content":"Earlier prompt"}},
                "old":{"parent":"old-user","message":{"id":"old","author":{"role":"assistant"},"content":"Saved answer","end_turn":true}}
            }}}""")
            val payload = wire.getJSONObject("payload")
            if (phase.get() > 0) {
                payload.getJSONObject("mapping").put("new-user", org.json.JSONObject("""{"parent":"old","message":{"id":"new-user","author":{"role":"user"},"content":"Prompt from another client","metadata":{"turn_exchange_id":"fixture-exchange"}}}"""))
                payload.put("current_node", "new-user")
            }
            if (phase.get() > 1) {
                payload.getJSONObject("mapping").put("progress", org.json.JSONObject("""{"parent":"new-user","message":{"id":"progress","author":{"role":"assistant"},"channel":"commentary","status":"finished_successfully","content":{"content_type":"text","parts":["Checking references."]}}}"""))
                    .put("answer", org.json.JSONObject("""{"parent":"progress","message":{"id":"answer","author":{"role":"assistant"},"channel":"final","content":"External answer completed","end_turn":true}}"""))
                payload.put("current_node", "answer")
            }
            return ProviderResponse.parse(wire.toString()).thread(id)
        }
        val source = object : FixtureFeed() {
            override val followsConversations = true
            override suspend fun list(offset: Int, scope: String?) = ProviderConversationPage(account, listOf(ProviderConversation(id, "External fixture")), null)
            override suspend fun models(scope: String) = listOf(ProviderModel("fixture", "Fixture model", null, emptyList()))
            override suspend fun thread(id: String, scope: String) = thread()
            override suspend fun streamStatus(id: String, scope: String) = if (phase.get() == 1) app.chud.core.provider.ProviderStreamStatus.STREAMING else app.chud.core.provider.ProviderStreamStatus.COMPLETE
            override suspend fun changes(scope: String, id: String, observe: suspend (TurnStreamEvent) -> Unit) {
                observe(TurnStreamEvent.FeedState(true))
                start.await()
                phase.set(1)
                observe(TurnStreamEvent.Handoff(id, "conv-turn-low-ttl-fixture", "fixture-exchange"))
                awaitCancellation()
            }
            override suspend fun follow(target: ConversationFollowTarget, observe: suspend (TurnStreamEvent) -> Unit): TurnStreamEnd {
                followCalls++
                assertEquals("new-user", target.prompt)
                assertEquals("conv-turn-low-ttl-fixture", target.topic)
                assertEquals("fixture-exchange", target.exchange)
                observe(TurnStreamEvent.Ready)
                val progress = ProviderResponse.parse("""{"scope":"$account","payload":{"message":{"id":"progress","author":{"role":"assistant"},"channel":"commentary","content":{"content_type":"text","parts":["Checking references."]}}}}""")
                observe(TurnStreamEvent.Activity(id, progress.messageActivities(), "progress"))
                observe(TurnStreamEvent.Message(id, progress.streamMessage()))
                observe(TurnStreamEvent.Message(id, ProviderResponse.parse("""{"scope":"$account","payload":{"message":{"id":"answer","author":{"role":"assistant"},"channel":"final","status":"in_progress","content":"Streaming external answer"}}}""").streamMessage()))
                finish.await()
                phase.set(2)
                return TurnStreamEnd(false, "done")
            }
            override suspend fun submit(request: app.chud.core.TurnRequest, observe: suspend (TurnStreamEvent) -> Unit): TurnStreamEnd {
                observe(TurnStreamEvent.Ready)
                observe(TurnStreamEvent.Dispatched)
                submitted.complete(request)
                awaitCancellation()
            }
        }
        compose.setContent {
            val scope = rememberCoroutineScope()
            val state = remember { NativeWorkspaceState(source, scope) }
            val follower = remember { NativeConversationFollower(state, 50, 150) }
            LaunchedEffect(state) { state.refresh() }
            ChudTheme() {
                NativeWorkspaceScreen(state, BranchDraftStore(context, draftDatabase), {}, { false }, composerStore = store,
                    turnDatabase = draftDatabase, conversationFollower = follower)
            }
        }
        awaitText("External fixture")
        compose.onNode(hasText("External fixture") and hasAnyAncestor(hasTestTag("workspace_landing"))).performClick()
        awaitText("Saved answer")
        awaitText("Fixture model")
        compose.onNodeWithTag("reply_composer").performTextInput("Keep my unsent draft")
        compose.runOnUiThread { compose.activity.window.insetsController?.hide(WindowInsets.Type.ime()) }
        start.complete(Unit)
        awaitText("Streaming external answer")
        awaitText("Checking references.")
        compose.onNode(hasText("Checking references.") and hasAnyAncestor(hasTestTag("native_activity"))).assertIsDisplayed()
        compose.onNode(hasText("Checking references.") and hasAnyAncestor(hasTestTag("native_message"))).assertDoesNotExist()
        compose.onAllNodes(hasContentDescription("Copy reply") and hasAnyAncestor(hasTestTag("native_activity"))).assertCountEquals(0)
        compose.onNodeWithContentDescription("Send message").assertIsNotEnabled()
        compose.onNodeWithTag("reply_composer").assertTextContains("Keep my unsent draft")
        compose.onNodeWithText("Draft at an earlier reply point").assertDoesNotExist()
        saveFixturePreview("external-live")
        finish.complete(Unit)
        awaitText("External answer completed")
        compose.waitUntil(7_000) { compose.onAllNodes(hasContentDescription("Send message") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("reply_composer").assertTextContains("Keep my unsent draft")
        assertEquals(1, followCalls)
        assertEquals("kept-file", kotlinx.coroutines.runBlocking { (store.read(oldAddress).attachments.single() as ComposerAttachment.Library).file.fileId })
        compose.onNodeWithText("Worked").performClick()
        awaitText("Checking references.")
        compose.onNode(hasText("Checking references.") and hasAnyAncestor(hasTestTag("native_message"))).assertDoesNotExist()
        saveFixturePreview("historical-thinking")
        compose.onNodeWithContentDescription("Save draft").performClick()
        awaitText("Draft saved")
        kotlinx.coroutines.runBlocking {
            val drafts = BranchDraftStore(context, draftDatabase)
            assertEquals("Keep my unsent draft", drafts.read(DraftConversation(account, id), "answer")?.text)
            assertEquals(null, drafts.read(DraftConversation(account, id), "old"))
        }
        compose.onNodeWithContentDescription("Send message").performClick()
        compose.waitUntil(5_000) { submitted.isCompleted }
        val request = kotlinx.coroutines.runBlocking { submitted.await() }
        assertEquals("answer", request.parentMessageId)
        assertEquals("old", request.configuration?.composerParent)
        assertEquals("fixture", request.configuration?.model)
        assertEquals("kept-file", request.configuration?.files?.single()?.fileId)
        assertEquals("Keep my unsent draft", request.text)
        assertEquals(null, request.configuration?.steering)
    }

    @Test
    fun sameTaskWorkInstructionsKeepTheSubscriptionButAnotherTaskRequiresARead() = kotlinx.coroutines.runBlocking {
        val account = "c".repeat(64)
        val id = "00000000-0000-4000-8000-a00000001036"
        val accepted = CompletableDeferred<Unit>()
        val rejected = CompletableDeferred<Boolean>()
        var subscriptions = 0
        var stops = 0
        var submissions = 0
        val thread = ProviderResponse.parse("""{"scope":"$account","payload":{"conversation_id":"$id","conversation_origin":"tpp","current_node":"progress","mapping":{
            "prompt":{"message":{"id":"prompt","author":{"role":"user"},"content":"Synthetic Work prompt"}},
            "progress":{"parent":"prompt","message":{"id":"progress","author":{"role":"assistant"},"channel":"commentary","content":"Working",
                "metadata":{"chime_version":3,"turn_id":"fixture-task","turn_exchange_id":"fixture-exchange"}}}
        }}}""").thread(id)
        fun instruction(task: String) = ProviderResponse.parse("""{"scope":"$account","payload":{"message":{"id":"instruction-$task","author":{"role":"user"},
            "content":"Synthetic instruction","metadata":{"chime_version":3,"turn_id":"$task","turn_exchange_id":"fixture-exchange"}}}}""").streamMessage()
        val source = object : FixtureFeed() {
            override val followsConversations = true
            override suspend fun list(offset: Int, scope: String?) = ProviderConversationPage(account, emptyList(), null)
            override suspend fun models(scope: String) = emptyList<ProviderModel>()
            override suspend fun thread(id: String, scope: String) = thread
            override suspend fun streamStatus(id: String, scope: String) = app.chud.core.provider.ProviderStreamStatus.STREAMING
            override fun stopTurn() { stops++ }
            override suspend fun submit(request: app.chud.core.TurnRequest, observe: suspend (TurnStreamEvent) -> Unit): TurnStreamEnd {
                submissions++
                error("A reader must never submit an instruction")
            }
            override suspend fun follow(target: ConversationFollowTarget, observe: suspend (TurnStreamEvent) -> Unit): TurnStreamEnd {
                subscriptions++
                assertEquals("prompt", target.prompt)
                observe(TurnStreamEvent.Connected)
                observe(TurnStreamEvent.Message(id, instruction("fixture-task")))
                accepted.complete(Unit)
                try {
                    observe(TurnStreamEvent.Message(id, instruction("different-task")))
                    rejected.complete(false)
                } catch (failure: ProviderReadFailure) {
                    rejected.complete(failure.code == 412)
                    throw failure
                }
                awaitCancellation()
            }
        }
        withContext(kotlinx.coroutines.Dispatchers.Main.immediate) {
            val jobs = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main.immediate)
            try {
                val workspace = NativeWorkspaceState(source, jobs)
                workspace.refresh()
                kotlinx.coroutines.withTimeout(5_000) { while (workspace.accountScope == null) kotlinx.coroutines.delay(10) }
                workspace.displayTurn(account, workspace.workspaceGeneration, thread)
                val follower = NativeConversationFollower(workspace, 1_000, 2_000)
                val watching = jobs.launch { follower.watch(account, workspace.workspaceGeneration, id) }
                kotlinx.coroutines.withTimeout(5_000) { accepted.await(); assertEquals(true, rejected.await()) }
                assertEquals(1, subscriptions)
                assertEquals(listOf("instruction-fixture-task"), follower.messages.map { it.sourceMessageId })
                assertEquals(0, submissions)
                assertEquals(0, stops)
                watching.cancel()
                watching.join()
            } finally { jobs.cancel() }
        }
    }

    @Test
    fun leavingAFollowedConversationCancelsTheReadAndRejectsLateMessages() = kotlinx.coroutines.runBlocking {
        val account = "e".repeat(64)
        val id = "00000000-0000-4000-8000-a00000001041"
        val started = CompletableDeferred<Unit>()
        val lateRejected = CompletableDeferred<Boolean>()
        var stops = 0
        val thread = ProviderResponse.parse("""{"scope":"$account","payload":{"conversation_id":"$id","current_node":"prompt","mapping":{
            "prompt":{"message":{"id":"prompt","author":{"role":"user"},"content":"External prompt"}}
        }}}""").thread(id)
        val source = object : FixtureFeed() {
            override val followsConversations = true
            override suspend fun list(offset: Int, scope: String?) = ProviderConversationPage(account, emptyList(), null)
            override suspend fun models(scope: String) = emptyList<ProviderModel>()
            override suspend fun thread(id: String, scope: String) = thread
            override suspend fun streamStatus(id: String, scope: String) = app.chud.core.provider.ProviderStreamStatus.STREAMING
            override fun stopTurn() { stops++ }
            override suspend fun follow(target: ConversationFollowTarget, observe: suspend (TurnStreamEvent) -> Unit): TurnStreamEnd {
                observe(TurnStreamEvent.Ready)
                started.complete(Unit)
                try { awaitCancellation() }
                finally {
                    withContext(NonCancellable) {
                        lateRejected.complete(runCatching {
                            observe(TurnStreamEvent.Message(id, app.chud.core.ConversationMessage("late", "late", null,
                                listOf(app.chud.core.ConversationBlock("text", "{}", "Late result")), authorRole = "assistant")))
                        }.isFailure)
                    }
                }
            }
        }
        withContext(kotlinx.coroutines.Dispatchers.Main.immediate) {
            val jobs = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main.immediate)
            try {
                val workspace = NativeWorkspaceState(source, jobs)
                workspace.refresh()
                kotlinx.coroutines.withTimeout(5_000) { while (workspace.accountScope == null) kotlinx.coroutines.delay(10) }
                workspace.displayTurn(account, workspace.workspaceGeneration, thread)
                val follower = NativeConversationFollower(workspace, 20, 40)
                val watching = jobs.launch { follower.watch(account, workspace.workspaceGeneration, id) }
                kotlinx.coroutines.withTimeout(5_000) { started.await() }
                workspace.home()
                watching.cancel()
                watching.join()
                assertEquals(true, lateRejected.await())
                assertEquals(null, follower.target)
                assertEquals(emptyList<app.chud.core.ConversationMessage>(), follower.messages)
                assertEquals(false, follower.active)
                assertEquals(0, stops)
                assertEquals(null, workspace.thread)
            } finally { jobs.coroutineContext[kotlinx.coroutines.Job]?.cancel() }
        }
    }

    @Test
    fun restoredWorkEditRetainsConfigurationAndReportsAnUnsentPreparationFailure() = kotlinx.coroutines.runBlocking {
        val account = "f".repeat(64)
        val conversation = "00000000-0000-4000-8000-a00000001027"
        val model = ProviderModel("saved-work-model", "Saved Work model", null,
            listOf(ProviderThinkingEffort("high", "High", null)), workMode = true)
        var preparations = 0
        val source = object : FixtureFeed() {
            override suspend fun list(offset: Int, scope: String?) = ProviderConversationPage(account, emptyList(), null)
            override suspend fun models(scope: String) = listOf(model)
            override suspend fun thread(id: String, scope: String): ProviderThread = error("Ready recovery cannot read or submit a reply")
            override suspend fun submit(request: app.chud.core.TurnRequest, observe: suspend (TurnStreamEvent) -> Unit): TurnStreamEnd {
                preparations++
                return TurnStreamEnd(false, "edit_changed", issue = "edit_head")
            }
        }
        val jobs = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main.immediate)
        try { withContext(kotlinx.coroutines.Dispatchers.Main.immediate) {
            val workspace = NativeWorkspaceState(source, jobs)
            workspace.refresh()
            kotlinx.coroutines.withTimeout(7_000) { while (workspace.accountScope == null) kotlinx.coroutines.delay(10) }
            workspace.modelsForReplyDetails(account, workspace.workspaceGeneration)
            val edit = app.chud.core.PromptEdit(conversation, "old-head", "original-user", "original-user", "original-parent",
                """{"author":{"role":"user"},"content":{"content_type":"text","parts":["Original fixture"]}}""",
                app.chud.core.PromptEditMode.WORK_FOLLOWUP)
            val request = app.chud.core.TurnRequest("saved-edit-operation",
                app.chud.core.TurnScope(app.chud.core.ConversationKey(account, account, conversation), workspace.workspaceGeneration),
                edit.submissionParent, "Revised fixture", app.chud.core.TurnConfiguration(model.id, "high", true, conversation, promptEdit = edit))
            SqliteTurnJournal(context, draftDatabase).use { it.activate(request.scope); it.stage(request) }
            val composer = ComposerSession(ComposerDraftStore(context, composerDirectory))
            val restored = NativeTurnSession(context, workspace, jobs, draftDatabase)
            restored.restore(account, workspace.workspaceGeneration, composer)
            val controls = composer.entry(ComposerAddress(account, conversation, edit.submissionParent))
            assertEquals(model.id, controls.choice?.model)
            assertEquals("high", controls.choice?.effort)
            assertEquals(0, preparations)
            restored.checkResponse()
            kotlinx.coroutines.withTimeout(7_000) { while (restored.running) kotlinx.coroutines.delay(10) }
            assertEquals(1, preparations)
            assertEquals(false, restored.dispatchObserved)
            assertEquals(app.chud.core.TurnState.READY, restored.pending?.state)
            assertEquals("edit_head", restored.end?.issue)
            assertTrue(restored.error?.contains("conversation moved") == true)
            SqliteTurnJournal(context, draftDatabase).use { assertEquals(app.chud.core.TurnState.READY, it.read(request.scope, request.operationId).state) }
            val later = ComposerModelChoice("later-model", "Later model", "max", "Max")
            composer.choose(controls, later)
            val reopened = NativeTurnSession(context, workspace, jobs, draftDatabase)
            reopened.restore(account, workspace.workspaceGeneration, composer)
            assertEquals(later, controls.choice)
            assertEquals(request, reopened.pending?.request)
            assertEquals(1, preparations)
        } } finally { jobs.cancel() }
    }

    @Test
    fun uncertainNativeSendReopensWithoutResendingAndPreservesLaterTyping() = kotlinx.coroutines.runBlocking {
        val account = "b".repeat(64)
        val conversation = "00000000-0000-4000-8000-a00000001029"
        val captured = CompletableDeferred<app.chud.core.TurnRequest>()
        val disconnect = CompletableDeferred<Unit>()
        var reveal = false
        var sends = 0
        val model = ProviderModel("fixed-test", "Fixed test", null)
        val source = object : FixtureFeed() {
            override suspend fun list(offset: Int, scope: String?) = ProviderConversationPage(account,
                if (reveal) listOf(ProviderConversation(conversation, "Recovered fixture")) else emptyList(), null)
            override suspend fun models(scope: String) = listOf(model)
            override suspend fun submit(request: app.chud.core.TurnRequest, observe: suspend (TurnStreamEvent) -> Unit): TurnStreamEnd {
                sends++
                captured.complete(request)
                observe(TurnStreamEvent.Ready)
                observe(TurnStreamEvent.Dispatched)
                disconnect.await()
                throw java.io.IOException("Synthetic lost acknowledgment")
            }
            override suspend fun thread(id: String, scope: String): ProviderThread {
                val request = captured.await()
                return ProviderResponse.parse("""{"scope":"$account","payload":{"conversation_id":"$conversation",
                    "current_node":"final","mapping":{
                      "${request.parentMessageId}":{"parent":null,"message":null},
                      "${request.operationId}":{"parent":"${request.parentMessageId}","message":{"id":"${request.operationId}","author":{"role":"user"},"content":"Original fixture"}},
                      "final":{"parent":"${request.operationId}","message":{"author":{"role":"assistant"},"content":"Recovered answer","end_turn":true}}
                    }}}""").thread(conversation)
            }
        }
        val jobs = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main.immediate)
        try {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main.immediate) {
                val workspace = NativeWorkspaceState(source, jobs)
                workspace.refresh()
                kotlinx.coroutines.withTimeout(7_000) { while (workspace.accountScope == null) kotlinx.coroutines.delay(10) }
                val composer = ComposerSession(ComposerDraftStore(context, composerDirectory))
                val entry = composer.entry(ComposerAddress(account))
                composer.load(entry)
                composer.choose(entry, ComposerModelChoice(model.id, model.title))
                composer.stageLibraryFile(entry, ProviderLibraryFile("submitted-node", "submitted-file", "Submitted.txt", "text/plain"))
                val submittedFile = entry.files.single()
                val field = TextFieldState("Original fixture")
                val first = NativeTurnSession(context, workspace, jobs, draftDatabase)
                first.restore(account, workspace.workspaceGeneration)
                first.send(entry, field, composer)
                val request = captured.await()
                field.setTextAndPlaceCursorAtEnd("Later typing")
                composer.stageLibraryFile(entry, ProviderLibraryFile("later-node", "later-file", "Later.txt", "text/plain"))
                val laterFile = entry.files.single { it.id != submittedFile.id }
                assertEquals(submittedFile.id, request.configuration?.files?.single()?.attachmentId)
                disconnect.complete(Unit)
                kotlinx.coroutines.withTimeout(7_000) { while (first.running) kotlinx.coroutines.delay(10) }
                assertEquals(app.chud.core.TurnState.ACCEPTANCE_UNKNOWN, first.pending?.state)
                assertEquals("Later typing", field.text.toString())
                reveal = true
                val reopened = NativeTurnSession(context, workspace, jobs, draftDatabase)
                reopened.restore(account, workspace.workspaceGeneration, composer)
                kotlinx.coroutines.withTimeout(7_000) { while (reopened.running) kotlinx.coroutines.delay(10) }
                assertEquals(null, reopened.pending)
                assertEquals(1, sends)
                assertEquals("Later typing", field.text.toString())
                assertEquals(listOf(laterFile), entry.files)
                assertEquals(listOf(laterFile), ComposerDraftStore(context, composerDirectory).read(entry.address).attachments)
                SqliteTurnJournal(context, draftDatabase).use { journal ->
                    assertEquals(app.chud.core.TurnState.ACKNOWLEDGED, journal.dependencyReference(request.scope, request.operationId)?.state)
                    assertTrue(runCatching { journal.read(request.scope, request.operationId) }.isFailure)
                }
            }
        } finally { jobs.coroutineContext[kotlinx.coroutines.Job]?.cancel() }
    }

    @Test
    @OptIn(UnstableApi::class)
    fun rendersScopedImageAndAlignedTableInTheReply() {
        val account = "a".repeat(64)
        val id = "00000000-0000-4000-8000-a00000001010"
        val pointer = "sediment://file_fixture_image"
        val thread = ProviderResponse.parse(
            """
            {"scope":"$account","payload":{"conversation_id":"$id","title":"Chart fixture","current_node":"rich","mapping":{
              "root":{"parent":null,"message":{"author":{"role":"user"},"content":"Show a short chart and the values."}},
              "rich":{"parent":"root","message":{"author":{"role":"assistant"},"content":{"content_type":"multimodal_text","parts":[
                  "## Test series",
                  {"content_type":"image_asset_pointer","asset_pointer":"$pointer","width":240,"height":128},
                  {"content_type":"image_asset_pointer","asset_pointer":"$pointer","width":240,"height":128},
                  "| Sample | Reading |\n| :--- | ---: |\n| A | 12 |\n| Longer sample B | 27 |"
              ]}}},
              "alternate":{"parent":"root","message":{"author":{"role":"assistant"},"content":"Alternative summary."}}
            }}}
            """.trimIndent(),
        ).thread(id)
        val poster = Bitmap.createBitmap(240, 128, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.rgb(20, 31, 33))
            val canvas = android.graphics.Canvas(this)
            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(153, 224, 195)
            }
            canvas.drawRect(46f, 69f, 98f, 104f, paint)
            canvas.drawRect(133f, 25f, 185f, 104f, paint)
            paint.color = Color.LTGRAY
            paint.strokeWidth = 2f
            canvas.drawLine(24f, 105f, 215f, 105f, paint)
        }
        val bytes = java.io.ByteArrayOutputStream().use { output ->
            check(poster.compress(Bitmap.CompressFormat.PNG, 100, output))
            output.toByteArray()
        }
        poster.recycle()
        val requested = CompletableDeferred<EmbeddedImageTarget>()
        val source = object : FixtureFeed() {
            override suspend fun list(offset: Int, scope: String?) =
                ProviderConversationPage(account, listOf(app.chud.core.provider.ProviderConversation(id, "Chart fixture")), null)
            override suspend fun models(scope: String): List<ProviderModel> = emptyList()
            override suspend fun thread(id: String, scope: String): ProviderThread = thread
            override suspend fun embeddedImage(target: EmbeddedImageTarget): ByteArray {
                requested.complete(target)
                return bytes.copyOf()
            }
        }
        compose.setContent {
            val scope = rememberCoroutineScope()
            val state = remember { NativeWorkspaceState(source, scope) }
            LaunchedEffect(state) { state.refresh() }
            ChudTheme() {
                NativeWorkspaceScreen(state, BranchDraftStore(context, draftDatabase), signIn = {}, openExternal = { false })
            }
        }
        awaitText("Chart fixture")
        compose.onNode(hasText("Chart fixture") and hasAnyAncestor(hasTestTag("workspace_landing"))).performClick()
        compose.waitUntil(7_000) { requested.isCompleted }
        assertEquals(EmbeddedImageTarget(account, id, "rich", "rich", "rich", pointer, false),
            kotlinx.coroutines.runBlocking { requested.await() })
        awaitDescription("ChatGPT image")
        compose.onNodeWithTag("native_reply_image").assertIsDisplayed()
        compose.onAllNodes(hasTestTag("native_reply_image")).assertCountEquals(1)
        val first = compose.onNodeWithText("Reading").fetchSemanticsNode().boundsInRoot
        val last = compose.onNodeWithText("27").fetchSemanticsNode().boundsInRoot
        assertEquals(first.left, last.left)
        saveFixturePreview("embedded-reply")
        compose.onNodeWithTag("native_reply_image").performClick()
        compose.onNodeWithText("Close image").performClick()
        compose.onNodeWithText("Branch 1").performClick()
        compose.onNodeWithText("Branch 2").performClick()
        awaitText("Alternative summary.")
        compose.onNodeWithTag("native_reply_image").assertDoesNotExist()
    }

    @Test
    @OptIn(UnstableApi::class)
    fun stagedFileChecksTheExistingLibraryUploadAfterAnInterruptedResponse() {
        val account = "a".repeat(64)
        val file = ProviderLibraryFile("libfile_fixture", "file-fixture", "Fixture notes.txt", "text/plain")
        val bytes = "A synthetic attachment for the workspace fixture.".toByteArray()
        val store = ComposerDraftStore(context, composerDirectory)
        val address = ComposerAddress(account)
        val attachment = kotlinx.coroutines.runBlocking {
            bytes.inputStream().use { store.stage(address, file.name, file.mime, it) }
        }
        var uploads = 0
        var checks = 0
        val source = object : FixtureFeed() {
            override suspend fun list(offset: Int, scope: String?) = ProviderConversationPage(account, emptyList(), null)
            override suspend fun thread(id: String, scope: String): ProviderThread = error("Unexpected thread read")
            override suspend fun models(scope: String): List<ProviderModel> = emptyList()
            override suspend fun uploadToLibrary(
                address: ComposerAddress, attachment: ComposerAttachment.Local, body: ByteArray,
                checkpoint: suspend (AttachmentUpload) -> Unit,
            ): ProviderLibraryUpload {
                assertEquals(account, address.scope)
                assertEquals(null, address.conversation)
                assertEquals(file.name, attachment.name)
                check(body.contentEquals(bytes))
                uploads++
                checkpoint(AttachmentUpload(file.fileId))
                checkpoint(AttachmentUpload(file.fileId, file.id))
                throw ProviderReadFailure(0)
            }
            override suspend fun libraryNode(scope: String, libraryId: String, fileId: String): ProviderLibraryFile {
                assertEquals(account, scope)
                assertEquals(file.id, libraryId)
                assertEquals(file.fileId, fileId)
                checks++
                return file
            }
        }
        compose.setContent {
            val scope = rememberCoroutineScope()
            val state = remember { NativeWorkspaceState(source, scope) }
            LaunchedEffect(state) { state.refresh() }
            ChudTheme() {
                NativeWorkspaceScreen(
                    state, BranchDraftStore(context, draftDatabase), signIn = {}, openExternal = { false }, composerStore = store,
                )
            }
        }
        awaitText("Staged locally")
        compose.onNodeWithText("Staged locally").performClick()
        val confirm = compose.onNodeWithTag("composer_library_upload_confirm")
        confirm.assertTextContains("Upload to Library").performClick()
        awaitText("Check Library")
        val pending = kotlinx.coroutines.runBlocking { store.read(address).attachments.single() } as ComposerAttachment.Local
        assertEquals(attachment.id, pending.id)
        assertEquals(AttachmentUpload(file.fileId, file.id), pending.upload)
        compose.onNodeWithText("Check Library").performClick()
        confirm.assertTextContains("Check Library").performClick()
        awaitText("Uploaded to Library")
        compose.runOnUiThread {
            assertEquals(1, uploads)
            assertEquals(1, checks)
        }
        val confirmed = kotlinx.coroutines.runBlocking { store.read(address).attachments.single() } as ComposerAttachment.Local
        assertEquals(AttachmentUpload(file.fileId, file.id, AttachmentUploadState.CONFIRMED), confirmed.upload)
        saveFixturePreview("library-upload")
    }

    @Test
    @OptIn(UnstableApi::class)
    fun unknownUploadCannotAllocateAgainAndARefusedUploadCanRetryExplicitly() {
        val account = "a".repeat(64)
        val store = ComposerDraftStore(context, composerDirectory)
        val address = ComposerAddress(account)
        kotlinx.coroutines.runBlocking {
            store.stage(address, "unknown.txt", "text/plain", "Unknown allocation".byteInputStream())
            store.stage(address, "refused.txt", "text/plain", "Explicit refusal".byteInputStream())
        }
        val model = ProviderModel("fixture-chat", "Fixture Chat", null)
        kotlinx.coroutines.runBlocking { store.choose(address, ComposerModelChoice(model.id, model.title)) }
        val uploads = mutableMapOf<String, Int>()
        var submissions = 0
        var unavailableTransfers = 0
        val source = object : FixtureFeed() {
            override suspend fun list(offset: Int, scope: String?) = ProviderConversationPage(account, emptyList(), null)
            override suspend fun thread(id: String, scope: String): ProviderThread = error("Unexpected thread read")
            override suspend fun models(scope: String) = listOf(model)
            override suspend fun uploadToLibrary(address: ComposerAddress, attachment: ComposerAttachment.Local, body: ByteArray,
                checkpoint: suspend (AttachmentUpload) -> Unit): ProviderLibraryUpload {
                if (attachment.name == "unknown.txt" && attachment.upload != null) {
                    unavailableTransfers++
                    throw LibraryUploadFailure("preflight", -9, "upload_resume_unavailable", false)
                }
                val count = uploads.getOrDefault(attachment.name, 0) + 1
                uploads[attachment.name] = count
                checkpoint(AttachmentUpload())
                if (attachment.name == "unknown.txt") throw LibraryUploadFailure("allocation", 0, null, false)
                if (count == 1) throw LibraryUploadFailure("allocation", 429, null, true)
                checkpoint(AttachmentUpload("file-exact"))
                checkpoint(AttachmentUpload("file-exact", "node-exact"))
                return ProviderLibraryUpload("file-exact", "node-exact")
            }
            override suspend fun libraryNode(scope: String, libraryId: String, fileId: String) =
                ProviderLibraryFile("node-exact", "file-exact", "refused.txt", "text/plain")
            override suspend fun submit(request: app.chud.core.TurnRequest, observe: suspend (TurnStreamEvent) -> Unit): TurnStreamEnd {
                submissions++; error("An unresolved file must not reach Send")
            }
        }
        compose.setContent {
            val scope = rememberCoroutineScope()
            val state = remember { NativeWorkspaceState(source, scope) }
            LaunchedEffect(state) { state.refresh() }
            ChudTheme() {
                NativeWorkspaceScreen(state, BranchDraftStore(context, draftDatabase), signIn = {}, openExternal = { false }, composerStore = store)
            }
        }
        awaitText("unknown.txt")
        val confirm = compose.onNodeWithTag("composer_library_upload_confirm")
        compose.onNodeWithText("unknown.txt").performClick()
        confirm.performClick()
        awaitText("Upload unconfirmed")
        compose.onNodeWithText("Upload unconfirmed").performClick()
        confirm.assertTextContains("Check Library").performClick()
        compose.waitForIdle()
        compose.runOnUiThread { assertEquals(1, uploads["unknown.txt"]) }
        compose.onNodeWithText("Upload unconfirmed").performClick()
        compose.onNodeWithTag("composer_library_transfer_retry").performClick()
        awaitText("This upload’s transfer receipt is unavailable. Check Library before replacing the attachment.")
        compose.onNodeWithText("refused.txt").performClick()
        confirm.performClick()
        awaitText("Upload declined")
        compose.onNodeWithText("Upload declined").performClick()
        confirm.assertTextContains("Upload to Library").performClick()
        awaitText("Uploaded to Library")
        compose.onNodeWithTag("home_composer").performTextInput("Native unknown-file fixture")
        compose.onNodeWithContentDescription("Send message").performClick()
        awaitText("The upload result is unknown. Review ChatGPT Library before replacing this attachment.")
        compose.runOnUiThread {
            assertEquals(1, uploads["unknown.txt"])
            assertEquals(2, uploads["refused.txt"])
            assertEquals(0, submissions)
            assertEquals(1, unavailableTransfers)
        }
        val files = kotlinx.coroutines.runBlocking { store.read(address).attachments.filterIsInstance<ComposerAttachment.Local>() }
        assertEquals(AttachmentUploadState.ALLOCATION_UNKNOWN, files.first { it.name == "unknown.txt" }.upload?.state)
        assertEquals(AttachmentUploadState.CONFIRMED, files.first { it.name == "refused.txt" }.upload?.state)
        saveFixturePreview("upload-allocation-states")
    }

    @Test
    @OptIn(UnstableApi::class)
    fun personalizationKeepsEditsThroughAConflictAndChecksAnUncertainSave() {
        val account = "a".repeat(64)
        val field = InstructionField.INSTRUCTIONS
        var current = ProviderInstructions(true, mapOf(field to "Use plain language."))
        var writes = 0
        val source = object : FixtureFeed() {
            override suspend fun list(offset: Int, scope: String?) = ProviderConversationPage(account, emptyList(), null)
            override suspend fun thread(id: String, scope: String): ProviderThread = error("Unexpected thread read")
            override suspend fun models(scope: String): List<ProviderModel> = emptyList()
            override suspend fun memorySettings(scope: String): ProviderMemorySettings {
                assertEquals(account, scope)
                return ProviderMemorySettings(true, null, null)
            }
            override suspend fun instructions(scope: String): ProviderInstructions {
                assertEquals(account, scope)
                return current
            }
            override suspend fun updateInstructions(
                scope: String, before: ProviderInstructions, edited: ProviderInstructions,
            ): ProviderInstructionsUpdate {
                assertEquals(account, scope)
                assertEquals("Include a worked example.", edited[field])
                if (before[field] == "Use plain language.") {
                    current = current.copy(entries = current.entries + (field to "Use short sentences."))
                    return ProviderInstructionsUpdate(InstructionsUpdateOutcome.CONFLICT, current)
                }
                assertEquals("Use short sentences.", before[field])
                writes++
                current = edited
                return ProviderInstructionsUpdate(InstructionsUpdateOutcome.UNCONFIRMED, null)
            }
            override suspend fun savedMemories(scope: String): ProviderSavedMemories {
                assertEquals(account, scope)
                return ProviderSavedMemories(
                    listOf(ProviderSavedMemory("a", "Enjoys alpine walks."), ProviderSavedMemory("b", "Uses dark mode.")), 23,
                )
            }
        }
        compose.setContent {
            val scope = rememberCoroutineScope()
            val state = remember { NativeWorkspaceState(source, scope) }
            LaunchedEffect(state) { state.refresh() }
            ChudTheme() {
                NativeWorkspaceScreen(state, BranchDraftStore(context, draftDatabase), signIn = {}, openExternal = { false })
            }
        }
        compose.onNodeWithContentDescription("Open history").performClick()
        compose.onNodeWithText("Settings").performClick()
        compose.onNodeWithText("Personalization").performScrollTo().performClick()
        awaitText("Use plain language.")
        val input = compose.onNodeWithTag("instructions_instructions")
        input.assertTextContains("Use plain language.").performTextReplacement("Include a worked example.")
        val save = compose.onNodeWithText("Save instructions")
        save.performScrollTo().performClick()
        input.performScrollTo()
        awaitText("Saved in ChatGPT · Use short sentences.")
        input.assertTextContains("Include a worked example.")
        compose.runOnUiThread { assertEquals(0, writes) }
        save.performScrollTo().performClick()
        awaitText("Check saved instructions")
        save.assertIsNotEnabled()
        compose.onNodeWithText("Check saved instructions").performScrollTo().performClick()
        awaitText("Saved to ChatGPT.")
        compose.runOnUiThread { assertEquals(1, writes) }
        compose.onNodeWithText("Saved memories").performScrollTo().performClick()
        awaitText("Enjoys alpine walks.")
        compose.onNodeWithText("Uses dark mode.").assertIsDisplayed()
        saveFixturePreview("saved-memories")
        compose.onNodeWithText("Search saved memories").performTextInput("alpine")
        compose.onNodeWithText("Enjoys alpine walks.").assertIsDisplayed()
        compose.onNodeWithText("Uses dark mode.").assertDoesNotExist()
        compose.onNodeWithContentDescription("Back to personalization").performClick()
        awaitText("Include a worked example.")
        saveFixturePreview("personalization")
    }

    @Test
    @OptIn(UnstableApi::class)
    fun dataControlsRechecksAnUncertainChangeAndOpensTheSharedSnapshot() {
        val account = "a".repeat(64)
        val first = ProviderSharedLink("00000000-0000-4000-8000-a00000001032", "Shared reading list", null, false)
        val second = ProviderSharedLink("00000000-0000-4000-8000-a00000001034", "Shared trail notes", null, true)
        var training = true
        val writes = mutableListOf<Boolean>()
        val source = object : FixtureFeed() {
            override suspend fun list(offset: Int, scope: String?) = ProviderConversationPage(account, emptyList(), null)
            override suspend fun thread(id: String, scope: String): ProviderThread = error("Unexpected owned conversation")
            override suspend fun models(scope: String): List<ProviderModel> = emptyList()

            override suspend fun dataControls(scope: String): ProviderDataControls {
                assertEquals(account, scope)
                return ProviderDataControls(training, codexTrainingAllowed = false, personal = true, trainingEditable = true)
            }

            override suspend fun setTrainingPreference(scope: String, allowed: Boolean): ProviderTrainingUpdate {
                assertEquals(account, scope)
                writes += allowed
                training = allowed
                return ProviderTrainingUpdate(TrainingUpdateOutcome.UNCONFIRMED, null)
            }

            override suspend fun sharedLinks(scope: String, offset: Int): ProviderSharedLinkPage {
                assertEquals(account, scope)
                return when (offset) {
                    0 -> ProviderSharedLinkPage(listOf(first), 1)
                    1 -> ProviderSharedLinkPage(listOf(second), null)
                    else -> error("Unexpected shared links offset")
                }
            }

            override suspend fun sharedThread(id: String, scope: String): ProviderThread {
                assertEquals(account, scope)
                assertEquals(second.id, id)
                return ProviderResponse.parse(
                    """{"scope":"$scope","payload":{"conversation_id":"$id","title":"Shared trail notes","current_node":"reply",
                        "mapping":{"reply":{"message":{"author":{"role":"assistant"},"content":"An exact shared snapshot."}}}}}""",
                ).sharedThread(id)
            }
        }
        lateinit var state: NativeWorkspaceState
        compose.setContent {
            val scope = rememberCoroutineScope()
            state = remember { NativeWorkspaceState(source, scope) }
            LaunchedEffect(state) { state.refresh() }
            ChudTheme() {
                val composerStore = remember { ComposerDraftStore(context, composerDirectory) }
                NativeWorkspaceScreen(
                    state, BranchDraftStore(context, draftDatabase), signIn = {}, openExternal = { false }, composerStore = composerStore,
                )
            }
        }
        awaitText("Wot’s the plan?")
        compose.onNodeWithContentDescription("Open history").performClick()
        compose.onNodeWithText("Settings").performClick()
        compose.onNodeWithText("Data controls").performClick()
        awaitText("Improve the model for everyone")
        val trainingSwitch = compose.onNodeWithTag("change_chatgpt_training")
        trainingSwitch.assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))
        saveFixturePreview("data-controls")
        trainingSwitch.performClick()
        compose.onNodeWithTag("confirm_training_change").performClick()
        awaitText("Check setting")
        compose.onNodeWithTag("confirm_training_change").performClick()
        trainingSwitch.assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Off))
        compose.onNodeWithText("Shared links").performClick()
        awaitText("Shared reading list")
        compose.onNodeWithText("More links").performClick()
        awaitText("Shared trail notes")
        saveFixturePreview("shared-links-no-account-data")
        compose.onNodeWithText("Shared trail notes").performClick()
        awaitText("An exact shared snapshot.")
        compose.onNodeWithTag("reply_composer").assertDoesNotExist()
        compose.runOnUiThread { state.back() }
        awaitText("Shared reading list")
        compose.onNodeWithContentDescription("Back to data controls").performClick()
        awaitText("Codex model improvement")
        compose.runOnUiThread { assertEquals(listOf(false), writes) }
    }

    @Test
    @OptIn(UnstableApi::class)
    fun voiceSettingsKeepProviderSelectionAndResolveAnUncertainUpdate() {
        val account = "a".repeat(64)
        val meadow = ProviderVoice("meadow", "Meadow", "Warm and measured", null)
        val harbor = ProviderVoice("harbor", "Harbor", "Bright and direct", java.net.URI("https://persistent.oaistatic.com/synthetic.mp3"))
        var remote = meadow.id
        val writes = mutableListOf<String>()
        val source = object : FixtureFeed() {
            override suspend fun list(offset: Int, scope: String?) = ProviderConversationPage(account, emptyList(), null)
            override suspend fun thread(id: String, scope: String): ProviderThread = error("Unexpected thread read")
            override suspend fun models(scope: String): List<ProviderModel> = emptyList()

            override suspend fun voices(scope: String): ProviderVoiceCatalogue {
                assertEquals(account, scope)
                return ProviderVoiceCatalogue(remote, listOf(meadow, harbor))
            }

            override suspend fun setVoice(scope: String, voice: String): ProviderVoiceUpdate {
                assertEquals(account, scope)
                assertEquals(harbor.id, voice)
                writes += voice
                remote = voice
                return ProviderVoiceUpdate(VoiceUpdateOutcome.UNCONFIRMED, null)
            }
        }
        compose.setContent {
            val scope = rememberCoroutineScope()
            val state = remember { NativeWorkspaceState(source, scope) }
            LaunchedEffect(state) { state.refresh() }
            ChudTheme() {
                val composerStore = remember { ComposerDraftStore(context, composerDirectory) }
                NativeWorkspaceScreen(
                    state, BranchDraftStore(context, draftDatabase), signIn = {}, openExternal = { false }, composerStore = composerStore,
                )
            }
        }
        awaitText("Wot’s the plan?")
        compose.onNodeWithContentDescription("Open history").performClick()
        compose.onNodeWithText("Settings").performClick()
        compose.onNodeWithText("Voice").performClick()
        awaitText("Meadow")
        val selected = SemanticsMatcher.expectValue(SemanticsProperties.Selected, true)
        compose.onNodeWithTag("voice_meadow").assert(selected)
        compose.onNodeWithContentDescription("Play Harbor sample").assertIsDisplayed()
        compose.onNodeWithContentDescription("Play Meadow sample").assertDoesNotExist()
        saveFixturePreview("voice-settings")
        val chosen = compose.onNodeWithTag("voice_harbor")
        chosen.performClick()
        awaitText("Check voice")
        compose.onNodeWithTag("voice_meadow").assert(selected)
        chosen.assertIsNotEnabled()
        compose.onNodeWithText("Check voice").performClick()
        chosen.assert(selected)
        compose.runOnUiThread { assertEquals(listOf(harbor.id), writes) }
    }

    @Test
    fun dictationAppendsToTheLatestDraftAndDiscardsALateCancelledResult() {
        val accepted = CompletableDeferred<String>()
        val cancelled = CompletableDeferred<String>()
        val uploads = mutableListOf<DictationRecording>()
        val input = object : DictationInput {
            private var active = false

            override fun start(interrupted: () -> Unit) {
                check(!active)
                active = true
            }

            override fun finish(): DictationRecording {
                check(active)
                active = false
                return DictationRecording(UUID.randomUUID().toString(), byteArrayOf(1, 2, 3), 900)
            }

            override fun cancel() {
                active = false
            }
        }
        compose.setContent {
            val scope = rememberCoroutineScope()
            val field = remember { TextFieldState("Original prompt") }
            val control = remember {
                ComposerDictation(
                    input, scope, transcribe = { recording ->
                        uploads += recording
                        val response = if (uploads.size == 1) accepted else cancelled
                        withContext(NonCancellable) { response.await() }
                    }, append = field::appendDictation, showError = { check(it == null) },
                )
            }
            ChudTheme() {
                HomePromptBar(field) {
                    if (control.phase == DictationPhase.IDLE) {
                        WorkspaceIconButton(WorkspaceGlyph.MICROPHONE, "Dictate", control::start)
                    } else {
                        DictationStatusRow(control)
                    }
                }
            }
        }
        val draft = compose.onNodeWithTag("home_composer")
        compose.onNodeWithContentDescription("Dictate").performClick()
        saveFixturePreview("dictation-recording")
        compose.onNodeWithContentDescription("Cancel dictation").performClick()
        compose.runOnUiThread { check(uploads.isEmpty()) }
        compose.onNodeWithContentDescription("Dictate").performClick()
        compose.onNodeWithText("Transcribe").performClick()
        awaitText("Transcribing…")
        draft.performTextReplacement("Typed while waiting")
        accepted.complete("A dictated sentence.")
        compose.waitUntil(7_000) {
            compose.onAllNodes(hasTestTag("home_composer") and hasText("Typed while waiting A dictated sentence."))
                .fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription("Dictate").performClick()
        compose.onNodeWithText("Transcribe").performClick()
        awaitText("Transcribing…")
        compose.onNodeWithContentDescription("Cancel dictation").performClick()
        cancelled.complete("Discard this result.")
        compose.waitUntil(7_000) { compose.runOnUiThread { uploads.size == 2 && uploads.last().audio.all { it == 0.toByte() } } }
        draft.assertTextContains("Typed while waiting A dictated sentence.")
        compose.onNodeWithText("Discard this result.").assertDoesNotExist()
    }

    @Test
    fun savingAnEarlierSnapshotKeepsLaterEditorChanges() {
        compose.runOnUiThread {
            val draft = InlineReplyDraft()
            draft.replaceSaved("Saved earlier")
            draft.field.setTextAndPlaceCursorAtEnd("Save this version")
            val requested = draft.field.text.toString()
            draft.field.setTextAndPlaceCursorAtEnd("Saved earlier")
            draft.recordSave(requested)
            assertEquals("Save this version", draft.saved)
            assertEquals("Saved earlier", draft.field.text.toString())
        }
    }


    @Test
    @OptIn(UnstableApi::class)
    fun sandboxImagesRenderInNativeReplyFlowAndKeepTheirSourceAcrossBranches() {
        val account = "a".repeat(64)
        val id = "00000000-0000-4000-8000-a00000001010"
        val svgHref = "sandbox:/mnt/data/flow.svg"
        val pngHref = "sandbox:/mnt/data/plot.png"
        val document = checkNotNull(context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, "Chud synthetic native vector.svg")
            put(MediaStore.Downloads.MIME_TYPE, "image/svg+xml")
        }))
        fixtureDocument = document
        var saves = 0
        val picker = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
                    val intent = contract.createIntent(context, input)
                    assertEquals(Intent.ACTION_CREATE_DOCUMENT, intent.action)
                    assertEquals("flow.svg", intent.getStringExtra(Intent.EXTRA_TITLE))
                    assertEquals("image/svg+xml", intent.type)
                    saves++
                    dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(document))
                }
            }
        }
        val richText = "Intro **before ![Native flow]($svgHref) after**. [Open SVG]($svgHref) [Packet](sandbox:/mnt/data/packet.zip)\n\n" +
            "1. ![Plot]($pngHref)\n\n![External image](https://example.invalid/image.png)\n\n`![Inert](sandbox:/mnt/data/inert.png)`"
        val tableText = "| Kind | Preview |\n| --- | --- |\n| SVG | ![Table diagram]($svgHref) |"
        fun graph(text: String, earlierImage: Boolean = false): ProviderThread {
            fun message(value: String) = org.json.JSONObject().put("author", org.json.JSONObject().put("role", "assistant"))
                .put("content", org.json.JSONObject().put("content_type", "text").put("parts", org.json.JSONArray().put(value)))
            val mapping = org.json.JSONObject()
                .put("root", org.json.JSONObject().put("parent", org.json.JSONObject.NULL).put("message",
                    org.json.JSONObject().put("author", org.json.JSONObject().put("role", "user")).put("content", "Diagram.")))
                .put("before", org.json.JSONObject().put("parent", "root").put("message", org.json.JSONObject()
                    .put("author", org.json.JSONObject().put("role", "tool")).put("recipient", "assistant")
                    .put("content", if (earlierImage) org.json.JSONObject().put("content_type", "multimodal_text").put("parts", org.json.JSONArray()
                        .put(org.json.JSONObject().put("content_type", "image_asset_pointer").put("asset_pointer", "sediment://file_fixture_earlier").put("width",160).put("height",100)))
                        else org.json.JSONObject().put("content_type", "execution_output").put("text", "Private tool placeholder"))))
                .put("rich", org.json.JSONObject().put("parent", "before").put("message", message(text)))
                .put("table", org.json.JSONObject().put("parent", "root").put("message", message(tableText)))
                .put("plain", org.json.JSONObject().put("parent", "root").put("message", message("Plain alternative. [View SVG]($svgHref)")))
            return ProviderResponse.parse(org.json.JSONObject().put("scope", account).put("payload", org.json.JSONObject()
                .put("conversation_id", id).put("title", "Native media fixture").put("current_node", "rich").put("mapping", mapping)).toString()).thread(id)
        }
        var current = graph(richText)
        lateinit var workspace: NativeWorkspaceState
        var external = 0
        val requests = java.util.concurrent.CopyOnWriteArrayList<EmbeddedImageTarget>()
        val vector = """<svg xmlns="http://www.w3.org/2000/svg" width="300" height="180" viewBox="0 0 300 180">
            <rect width="300" height="180" fill="#eef5f0"/><rect x="20" y="55" width="90" height="60" rx="8" fill="#397156"/>
            <path d="M110 85H190m-10-8 10 8-10 8" fill="none" stroke="#29493d" stroke-width="4"/>
            <rect x="190" y="55" width="90" height="60" rx="8" fill="#397156"/>
            <text x="32" y="90" font-size="15" fill="white">Source</text><text x="201" y="90" font-size="15" fill="white">Native</text></svg>""".toByteArray()
        val poster = Bitmap.createBitmap(160, 100, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(51, 82, 104)) }
        val raster = java.io.ByteArrayOutputStream().use { output -> poster.compress(Bitmap.CompressFormat.PNG, 100, output); output.toByteArray() }
        poster.recycle()
        val source = object : FixtureFeed() {
            override suspend fun list(offset: Int, scope: String?) = ProviderConversationPage(account,
                listOf(ProviderConversation(id, "Native media fixture")), null)
            override suspend fun models(scope: String): List<ProviderModel> = emptyList()
            override suspend fun thread(id: String, scope: String) = current
            override suspend fun downloadFile(target: ReplyFileTarget, maximum: Long,
                metadata: (ReplyFileMetadata) -> Unit, write: suspend (ByteArray) -> Unit): Long {
                check(target is GeneratedFileTarget)
                assertEquals(svgHref, target.file.href)
                assertFalse(target.preview)
                metadata(ReplyFileMetadata("image/svg+xml", vector.size.toLong()))
                write(vector.copyOf())
                return vector.size.toLong()
            }
            override suspend fun embeddedImage(target: EmbeddedImageTarget): ByteArray {
                assertEquals(account, target.scope)
                val m = current.visibleMessages(target.head).first { it.id == target.node }
                val qualified = m.blocks.flatMap { listOfNotNull(it.image) + it.markdownImages } + m.files.mapNotNull { it.imagePreview() }
                assertTrue(qualified.any { it.file == target.file && it.assetPointer == target.pointer })
                requests += target
                return when (target.pointer) { svgHref -> vector.copyOf(); pngHref, "sediment://file_fixture_earlier" -> raster.copyOf(); else -> error("Unqualified image fetch") }
            }
        }
        compose.setContent {
            val jobs = rememberCoroutineScope()
            val state = remember { NativeWorkspaceState(source, jobs).also { workspace = it } }
            LaunchedEffect(state) { state.refresh() }
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
            ChudTheme() {
                NativeWorkspaceScreen(state, BranchDraftStore(context, draftDatabase), signIn = {}, openExternal = { external++; true })
            }
            }
        }
        awaitText("Native media fixture")
        compose.onNode(hasText("Native media fixture") and hasAnyAncestor(hasTestTag("workspace_landing"))).performClick()
        awaitDescription("Native flow")
        compose.onNodeWithTag("native_reply_image").assertIsDisplayed()
        compose.onAllNodes(hasTestTag("native_reply_image")).assertCountEquals(1)
        val before = compose.onNodeWithText("Intro before", substring = true).fetchSemanticsNode().boundsInRoot
        val image = compose.onNodeWithTag("native_reply_image").fetchSemanticsNode().boundsInRoot
        val after = compose.onNodeWithText(" after", substring = true).fetchSemanticsNode().boundsInRoot
        assertTrue(before.bottom <= image.top && image.bottom <= after.top)
        awaitDescription("Image 2 of 2")
        compose.onNodeWithContentDescription("Image 2 of 2").performClick()
        awaitDescription("Plot")
        compose.onNodeWithTag("native_reply_image").assertIsDisplayed()
        compose.runOnUiThread { assertEquals(0, external); assertEquals(2, requests.size) }
        compose.onNodeWithTag("native_inline_image").performScrollTo().performClick()
        awaitText("2 / 2")
        compose.runOnUiThread { current = graph(richText, earlierImage = true); workspace.reloadThread() }
        awaitText("3 / 3")
        compose.runOnUiThread { current = graph(richText); workspace.reloadThread() }
        awaitText("2 / 2")
        compose.onNodeWithText("Previous image").performClick()
        awaitText("1 / 2")
        compose.onNodeWithText("Close image").performClick()
        compose.onNodeWithText("Open SVG", substring = true).performFirstLinkClick()
        awaitText("1 / 2")
        compose.onNodeWithText("Save image").performClick()
        compose.waitUntil(7_000) { compose.runOnUiThread { saves == 1 } }
        compose.waitUntil(7_000) { compose.onAllNodesWithText("flow.svg").fetchSemanticsNodes().isEmpty() }
        assertTrue(vector.contentEquals(checkNotNull(context.contentResolver.openInputStream(document)).use { it.readBytes() }))
        saveFixturePreview("sandbox-gallery")
        compose.runOnUiThread { current = graph(richText + "\n\nAdditional note."); workspace.reloadThread() }
        awaitText("Additional note.")
        awaitDescription("Native flow")
        compose.onNodeWithTag("native_reply_image").assertIsDisplayed()
        compose.onNodeWithText("Branch 1").performClick()
        compose.onNodeWithText("Branch 2").performClick()
        awaitDescription("Table diagram")
        compose.onNodeWithTag("native_inline_image").assertIsDisplayed()
        compose.onNodeWithTag("native_reply_image").assertDoesNotExist()
        compose.onNodeWithTag("native_inline_image").performClick()
        awaitText("1 / 1")
        compose.onNodeWithText("Close image").performClick()
        saveFixturePreview("sandbox-table")
        compose.onNodeWithText("Branch 2").performClick()
        compose.onNodeWithText("Branch 3").performClick()
        awaitText("Plain alternative. View SVG")
        compose.onNodeWithText("Plain alternative. View SVG").performFirstLinkClick()
        awaitText("1 / 1")
        compose.onNodeWithText("Save image").assertIsDisplayed()
        compose.onNodeWithText("Close image").performClick()
        compose.onNodeWithTag("native_reply_image").assertDoesNotExist()
        compose.onNodeWithTag("native_inline_image").assertDoesNotExist()
    }

    @Test
    fun longReplyDoesNotFetchEveryOffscreenInlineFigure() {
        val sources = (1..12).map { n ->
            app.chud.core.ReplyImageSource("reply", "reply", app.chud.core.ConversationImage("sediment://file_figure_$n", 160, 100, alt = "Figure $n"))
        }
        val requests = java.util.concurrent.CopyOnWriteArrayList<String>()
        val poster = Bitmap.createBitmap(160, 100, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.CYAN) }
        val bytes = java.io.ByteArrayOutputStream().use { output -> poster.compress(Bitmap.CompressFormat.PNG, 100, output); output.toByteArray() }
        poster.recycle()
        compose.setContent {
            val images = remember { ReplyImages(compose.activity) { target -> requests += target.pointer; bytes.copyOf() } }
            DisposableEffect(images) { onDispose { images.close() } }
            ChudTheme() {
                androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.height(320.dp)
                    .verticalScroll(androidx.compose.foundation.rememberScrollState())) {
                    for (source in sources) ReplyInlineImage(images, EmbeddedImageTarget("a".repeat(64), "fixture", "head", source.node,
                        source.message, source.image.assetPointer, false), source.image) {}
                }
            }
        }
        compose.waitUntil(7_000) { requests.isNotEmpty() }
        compose.waitForIdle()
        compose.runOnUiThread { assertTrue(requests.size < 5); assertFalse(requests.contains(sources.last().image.assetPointer)) }
        compose.onNodeWithContentDescription("Figure 12").performScrollTo()
        compose.waitUntil(7_000) { requests.contains(sources.last().image.assetPointer) }
        compose.waitUntil(7_000) {
            compose.onAllNodes(hasTestTag("decoded_reply_image") and hasContentDescription("Figure 12"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        compose.runOnUiThread { assertTrue(requests.size < sources.size) }
    }

    @Test
    fun aPendingImageRetriesOnSavedHeadWithoutInvalidatingAnAlreadyLoadedImage() {
        val head = androidx.compose.runtime.mutableStateOf("pending")
        val source = app.chud.core.ReplyImageSource("image", "message", app.chud.core.ConversationImage("sediment://file_fixture_pending", 80, 40))
        val poster = Bitmap.createBitmap(80, 40, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GREEN) }
        val bytes = java.io.ByteArrayOutputStream().use { output -> poster.compress(Bitmap.CompressFormat.PNG, 100, output); output.toByteArray() }
        poster.recycle()
        var reads = 0
        compose.setContent {
            val images = remember { ReplyImages(compose.activity) { target -> reads++; if (target.head == "pending") throw ProviderReadFailure(409) else bytes.copyOf() } }
            DisposableEffect(images) { onDispose { images.close() } }
            ChudTheme() {
                ReplyGallery(images, listOf(source), { EmbeddedImageTarget("a".repeat(64), "fixture", head.value, "image", "message", source.image.assetPointer, false) }, "ChatGPT image")
            }
        }
        awaitText("Image unavailable · Retry")
        compose.runOnUiThread { assertEquals(1, reads); head.value = "saved" }
        awaitDescription("ChatGPT image")
        compose.onNodeWithTag("native_reply_image").assertIsDisplayed()
        compose.runOnUiThread { assertEquals(2, reads); head.value = "newer" }
        compose.waitForIdle()
        compose.runOnUiThread { assertEquals(2, reads) }
    }

    @Test
    fun galleryKeepsItsSelectionAcrossNewImagesAndGraphRefreshes() {
        fun image(n: Int) = app.chud.core.ReplyImageSource("tool-$n", "message-$n",
            app.chud.core.ConversationImage("sediment://file_fixture_$n", 240, 160))
        val initial = listOf(image(1), image(2))
        val sources = androidx.compose.runtime.mutableStateOf(initial)
        val head = androidx.compose.runtime.mutableStateOf("head-1")
        val loads = java.util.concurrent.ConcurrentHashMap<String, Int>()
        fun pixels(pointer: String): ByteArray {
            val n = pointer.takeLast(1).toInt()
            val poster = Bitmap.createBitmap(240, 160, Bitmap.Config.ARGB_8888).apply {
                eraseColor(listOf(Color.rgb(51, 82, 104), Color.rgb(100, 70, 48), Color.rgb(65, 104, 51))[n - 1])
                val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(210, 232, 218) }
                val canvas = android.graphics.Canvas(this)
                for (bar in 0..3) canvas.drawRect(22f + bar * 36, 142f - (bar + n) * 16, 44f + bar * 36, 142f, paint)
                paint.textSize = 40f
                canvas.drawText(n.toString(), 192f, 48f, paint)
            }
            return java.io.ByteArrayOutputStream().use { output ->
                try { check(poster.compress(Bitmap.CompressFormat.PNG, 100, output)); output.toByteArray() }
                finally { poster.recycle() }
            }
        }
        compose.setContent {
            val cache = remember { ReplyImages(compose.activity) { target -> loads.merge(target.pointer, 1, Int::plus); pixels(target.pointer) } }
            DisposableEffect(cache) { onDispose { cache.close() } }
            ChudTheme() {
                androidx.compose.material3.Surface {
                    androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.padding(18.dp)) {
                        androidx.compose.material3.Text("Synthetic reply gallery")
                        ReplyGallery(cache, sources.value, { source ->
                            EmbeddedImageTarget("a".repeat(64), "fixture", head.value, source.node, source.message,
                                source.image.assetPointer, false)
                        }, "ChatGPT image")
                    }
                }
            }
        }
        awaitDescription("Image 2 of 2")
        compose.onNodeWithContentDescription("Image 2 of 2").performClick()
        awaitText("2 / 2")
        compose.runOnUiThread { sources.value = initial + image(3); head.value = "head-2" }
        awaitText("2 / 3")
        awaitDescription("Image 3 of 3")
        compose.onNodeWithContentDescription("Image 3 of 3").performClick()
        compose.runOnUiThread { sources.value = listOf(image(1), image(3)) }
        awaitText("2 / 2")
        saveFixturePreview("reply-gallery")
        compose.onNodeWithTag("native_reply_image").performClick()
        compose.onNodeWithText("Previous image").performClick()
        awaitText("1 / 2")
        compose.onNodeWithTag("native_gallery_pager").performTouchInput {
            swipe(Offset(width * 0.8f, centerY), Offset(width * 0.2f, centerY), 300)
        }
        awaitText("2 / 2")
        compose.onNodeWithTag("native_gallery_pager").performTouchInput {
            down(0, Offset(width * 0.4f, centerY))
            down(1, Offset(width * 0.6f, centerY))
            moveTo(0, Offset(width * 0.15f, centerY))
            moveTo(1, Offset(width * 0.85f, centerY))
            up(0); up(1)
        }
        awaitText("Reset zoom")
        compose.onNodeWithText("Reset zoom").performClick()
        compose.onNodeWithText("Previous image").performClick()
        awaitText("1 / 2")
        compose.onNodeWithText("Next image").performClick()
        awaitText("2 / 2")
        compose.runOnUiThread { sources.value = listOf(image(1), image(2), image(3)) }
        awaitText("3 / 3")
        compose.runOnUiThread { sources.value = listOf(image(1), image(3)) }
        awaitText("2 / 2")
        compose.onNodeWithText("Close image").performClick()
        compose.runOnUiThread { assertTrue(loads.values.all { it == 1 }) }
        compose.runOnUiThread { sources.value = listOf(image(1)) }
        compose.onNodeWithContentDescription("Image 2 of 2").assertDoesNotExist()
        compose.onNodeWithTag("native_reply_image").assertIsDisplayed()
    }

    @Test
    @OptIn(UnstableApi::class)
    fun citationsOpenNativeSourcesAndKeepTheirReplyAndBranchIdentity() {
        val account = "a".repeat(64)
        val id = "00000000-0000-4000-8000-a00000001010"
        val marker = "\uE200cite\uE202turn0search0\uE201"
        val text = "😀 **A sourced claim** $marker\n\n| Detail | Evidence |\n| --- | --- |\n| Native | Preserved |"
        fun reply(title: String, url: String): org.json.JSONObject {
            val item = org.json.JSONObject().put("title", title).put("url", url)
                .put("attribution", "Synthetic research").put("snippet", "The original reference context.")
                .put("supporting_websites", org.json.JSONArray().put(org.json.JSONObject().put("title", "Supporting reference")
                    .put("url", "https://support.example.org/evidence")))
            val reference = org.json.JSONObject()
                .put("type", "grouped_webpages_v2").put("start_idx", text.codePointCount(0, text.indexOf(marker)))
                .put("end_idx", text.codePointCount(0, text.indexOf(marker) + marker.length)).put("matched_text", marker)
                .put("items", org.json.JSONArray().put(item))
            return org.json.JSONObject().put("id", title)
                .put("author", org.json.JSONObject().put("role", "assistant")).put("channel", "final")
                .put("content", org.json.JSONObject().put("content_type", "text").put("parts", org.json.JSONArray().put(text)))
                .put("metadata", org.json.JSONObject().put("content_references", org.json.JSONArray().put(reference)))
        }
        val graph = ProviderResponse.parse(org.json.JSONObject().put("scope", account).put("payload", org.json.JSONObject()
            .put("id", id).put("title", "Citation fixture").put("current_node", "a")
            .put("mapping", org.json.JSONObject()
                .put("input", org.json.JSONObject().put("message", org.json.JSONObject().put("author", org.json.JSONObject().put("role", "user"))
                    .put("content", "Show source-linked results.")))
                .put("a", org.json.JSONObject().put("parent", "input").put("message", reply("Primary reference", "https://example.org/primary")))
                .put("b", org.json.JSONObject().put("parent", "input").put("message", reply("Other branch reference", "https://example.net/other")))
            )).toString()).thread(id)
        val opened = mutableListOf<String>()
        val source = object : FixtureFeed() {
            override suspend fun list(offset: Int, scope: String?) = ProviderConversationPage(account, listOf(ProviderConversation(id, graph.title)), null)
            override suspend fun models(scope: String) = emptyList<ProviderModel>()
            override suspend fun thread(id: String, scope: String) = graph
        }
        compose.setContent {
            val jobs = rememberCoroutineScope()
            val workspace = remember { NativeWorkspaceState(source, jobs) }
            LaunchedEffect(workspace) { workspace.refresh() }
            ChudTheme() { NativeWorkspaceScreen(workspace, BranchDraftStore(context, draftDatabase), signIn = {}, openExternal = { opened += it.url; true }) }
        }
        awaitText("Wot’s the plan?")
        compose.onNode(hasText("Citation fixture") and hasAnyAncestor(hasTestTag("workspace_landing"))).performClick()
        awaitText("😀 A sourced claim 〔1〕")
        saveFixturePreview("citation-inline")
        compose.onNodeWithText("😀 A sourced claim 〔1〕").performFirstLinkClick()
        awaitText("Primary reference")
        compose.onNodeWithText("Supporting reference").assertIsDisplayed()
        compose.onNodeWithText("Other branch reference").assertDoesNotExist()
        saveFixturePreview("citation-sources")
        compose.onNodeWithTag("citation_1_open_0").performClick()
        assertEquals(listOf("https://example.org/primary"), opened)
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithText("Branch 1").performClick()
        compose.onNodeWithText("Branch 2").performClick()
        awaitText("😀 A sourced claim 〔1〕")
        compose.onNodeWithTag("reply_sources_button").performClick()
        awaitText("Other branch reference")
        compose.onNodeWithText("Primary reference").assertDoesNotExist()
        compose.onNodeWithTag("citation_1_open_0").performClick()
        assertEquals(listOf("https://example.org/primary", "https://example.net/other"), opened)
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithText("Native").assertIsDisplayed()
    }

    @Test
    @OptIn(UnstableApi::class)
    fun streamedSourceChangesKeepSelectionsUntilTheirExactReferenceChanges() {
        val marker = "\uE200url\uE202opaque-synthetic-pointer\uE201"
        val text = "A streamed claim $marker"
        val reference = app.chud.core.MessageReference("webpage", 17, text.length, marker,
            listOf(app.chud.core.CitationSource("Initial reference", "Example", "https://example.org/initial", "Original snippet")), "initial")
        val initial = app.chud.core.ConversationMessage("reply", "revision", null,
            listOf(app.chud.core.ConversationBlock("text", "", text, citations = listOf(app.chud.core.CitationAnchor(17, text.length, 0, marker)))),
            authorRole = "assistant", references = listOf(reference))
        val current = androidx.compose.runtime.mutableStateOf(initial)
        val opened = mutableListOf<String>()
        compose.setContent {
            ChudTheme() {
                androidx.compose.foundation.layout.Column {
                    MessageContent(current.value, { opened += it }, null, {}, {})
                }
            }
        }
        compose.onNodeWithText("A streamed claim 〔1〕").performFirstLinkClick()
        awaitText("Initial reference")
        compose.runOnUiThread {
            current.value = initial.copy(references = initial.references + reference.copy(kind = "sources_footnote", originalPayload = "additional"))
        }
        compose.onNodeWithText("Initial reference").assertIsDisplayed()
        compose.onNodeWithTag("reply_sources").assertIsDisplayed()
        compose.runOnUiThread {
            current.value = initial.copy(references = listOf(reference.copy(sources = listOf(
                app.chud.core.CitationSource("Changed reference", null, "javascript:alert(1)", "Updated snippet")), originalPayload = "changed")))
        }
        compose.waitUntil(7_000) { compose.onAllNodes(hasTestTag("reply_sources")).fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithTag("reply_sources_button").performClick()
        awaitText("Changed reference")
        compose.onNodeWithTag("citation_1_open_0").assertIsNotEnabled()
        compose.runOnUiThread { current.value = initial.copy(references = emptyList(), blocks = listOf(initial.blocks.single().copy(citations = emptyList()))) }
        compose.waitUntil(7_000) { compose.onAllNodes(hasTestTag("reply_sources")).fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithTag("reply_sources_button").assertDoesNotExist()
        assertTrue(opened.isEmpty())
    }

    @Test
    @OptIn(UnstableApi::class)
    fun postedAttachmentsKeepSameNameFilesAndBranchOwnershipThroughNativeSaving() {
        val account = "a".repeat(64)
        val id = "00000000-0000-4000-8000-a00000001010"
        val originals = mapOf("file-one" to "First original bytes".toByteArray(), "file-two" to "Second original bytes".toByteArray(),
            "file-branch" to "A separate branch original".toByteArray())
        fun attachment(file: String) = org.json.JSONObject().put("id", file).put("library_file_id", "node-$file")
            .put("name", "report.txt").put("mime_type", "text/plain").put("size", originals.getValue(file).size)
        fun user(source: String, files: org.json.JSONArray) = org.json.JSONObject().put("id", source)
            .put("author", org.json.JSONObject().put("role", "user")).put("content", "Read these files.")
            .put("metadata", org.json.JSONObject().put("attachments", files))
        val mapping = org.json.JSONObject()
            .put("root", org.json.JSONObject().put("parent", org.json.JSONObject.NULL).put("message", org.json.JSONObject.NULL))
            .put("input", org.json.JSONObject().put("parent", "root").put("message", user("source", org.json.JSONArray()
                .put(attachment("file-one")).put(attachment("file-one").put("future", "Preserve this additional metadata"))
                .put(attachment("file-two")).put(org.json.JSONObject().put("name", "Legacy.bin").put("id", "unsupported/id")))))
            .put("thinking", org.json.JSONObject().put("parent", "input").put("message", org.json.JSONObject()
                .put("author", org.json.JSONObject().put("role", "assistant")).put("channel", "analysis")
                .put("metadata", org.json.JSONObject().put("attachments", org.json.JSONArray().put(attachment("file-one").put("name", "Hidden.txt"))))))
            .put("reply", org.json.JSONObject().put("parent", "thinking").put("message", org.json.JSONObject()
                .put("author", org.json.JSONObject().put("role", "assistant")).put("content", "Completed file review.")))
            .put("other-input", org.json.JSONObject().put("parent", "root").put("message", user("other-source", org.json.JSONArray().put(attachment("file-branch")))))
            .put("other-reply", org.json.JSONObject().put("parent", "other-input").put("message", org.json.JSONObject()
                .put("author", org.json.JSONObject().put("role", "assistant")).put("content", "Separate branch review.")))
        val graph = ProviderResponse.parse(org.json.JSONObject().put("scope", account).put("payload", org.json.JSONObject()
            .put("id", id).put("title", "Posted attachment fixture").put("current_node", "reply").put("mapping", mapping)).toString()).thread(id)
        val document = checkNotNull(context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, "Chud synthetic posted attachment.txt")
            put(MediaStore.Downloads.MIME_TYPE, "text/plain")
        }))
        fixtureDocument = document
        val targets = mutableListOf<AttachmentFileTarget>()
        var saves = 0
        val picker = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
                    val intent = contract.createIntent(context, input)
                    assertEquals(Intent.ACTION_CREATE_DOCUMENT, intent.action)
                    assertEquals("report.txt", intent.getStringExtra(Intent.EXTRA_TITLE))
                    assertEquals("text/plain", intent.type)
                    saves++
                    dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(document))
                }
            }
        }
        val source = object : FixtureFeed() {
            override suspend fun list(offset: Int, scope: String?) = ProviderConversationPage(account, listOf(ProviderConversation(id, graph.title)), null)
            override suspend fun thread(id: String, scope: String) = graph
            override suspend fun models(scope: String) = emptyList<ProviderModel>()
            override suspend fun downloadFile(target: ReplyFileTarget, maximum: Long, metadata: (ReplyFileMetadata) -> Unit,
                write: suspend (ByteArray) -> Unit): Long {
                check(target is AttachmentFileTarget)
                assertEquals(account, target.scope)
                assertEquals(id, target.conversation)
                val message = graph.visibleMessages(target.head).single { it.id == target.node }
                assertEquals(message.sourceMessageId, target.message)
                assertTrue(target.attachment in message.attachments)
                targets += target
                val bytes = originals.getValue(checkNotNull(target.attachment.reference).fileId)
                metadata(ReplyFileMetadata("text/plain", bytes.size.toLong()))
                write(bytes.copyOf())
                return bytes.size.toLong()
            }
        }
        compose.setContent {
            val jobs = rememberCoroutineScope()
            val workspace = remember { NativeWorkspaceState(source, jobs) }
            LaunchedEffect(workspace) { workspace.refresh() }
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                ChudTheme() { NativeWorkspaceScreen(workspace, BranchDraftStore(context, draftDatabase), signIn = {}, openExternal = { error("No browser for attachments") }) }
            }
        }
        awaitText("Posted attachment fixture")
        compose.onNode(hasText("Posted attachment fixture") and hasAnyAncestor(hasTestTag("workspace_landing"))).performClick()
        awaitText("Completed file review.")
        compose.onNodeWithText("Hidden.txt").assertDoesNotExist()
        saveFixturePreview("posted-attachments")
        fun save(index: Int, file: String, expectedSource: String) {
            compose.onNodeWithTag("message_attachments").performScrollToNode(hasTestTag("message_attachment_download_$index"))
            compose.onNodeWithTag("message_attachment_download_$index").performClick()
            compose.waitUntil(7_000) { compose.runOnUiThread { targets.size == saves && targets.lastOrNull()?.attachment?.reference?.fileId == file } &&
                compose.onAllNodes(hasTestTag("reply_file_download")).fetchSemanticsNodes().isEmpty() }
            assertEquals(expectedSource, targets.last().message)
            assertTrue(originals.getValue(file).contentEquals(checkNotNull(context.contentResolver.openInputStream(document)).use { it.readBytes() }))
        }
        save(0, "file-one", "source")
        save(1, "file-two", "source")
        compose.onNodeWithTag("message_attachments").performScrollToNode(hasTestTag("message_attachment_download_2"))
        compose.onNodeWithTag("message_attachment_download_2").assertIsNotEnabled()
        saveFixturePreview("posted-attachments-legacy")
        compose.onNodeWithText("Branch 1").performClick()
        compose.onNodeWithText("Branch 2").performClick()
        awaitText("Separate branch review.")
        save(0, "file-branch", "other-source")
        assertEquals(3, saves)
        assertEquals(listOf("reply", "reply", "other-reply"), targets.map { it.head })
    }

    @Test
    fun generatedFileWaitsForCompleteBytesAndRetriesBeforeOpeningTheNativeSavePicker() {
        val account = "a".repeat(64)
        val document = checkNotNull(context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, "Chud synthetic download fixture.bin")
            put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream")
        }))
        fixtureDocument = document
        val expected = ByteArray(140_031) { (it * 31).toByte() }
        val markdown = "[Download packet][packet]\n\n[packet]: sandbox:/mnt/data/fixture.bin"
        val file = app.chud.core.generatedFiles(markdown).single()
        val expectedTarget = GeneratedFileTarget(account, "fixture", "head", "node", "message", file, false)
        var attempts = 0
        var pickerCalls = 0
        val source = object : FixtureFeed() {
            override suspend fun list(offset: Int, scope: String?) = ProviderConversationPage(account, emptyList(), null)
            override suspend fun thread(id: String, scope: String): ProviderThread = error("Unexpected fixture thread read")
            override suspend fun models(scope: String): List<ProviderModel> = emptyList()
            override suspend fun downloadFile(target: ReplyFileTarget, maximum: Long,
                metadata: (ReplyFileMetadata) -> Unit, write: suspend (ByteArray) -> Unit): Long {
                assertEquals(expectedTarget, target)
                assertTrue(maximum > expected.size)
                attempts++
                metadata(ReplyFileMetadata("application/octet-stream", expected.size.toLong()))
                if (attempts == 1) {
                    write(expected.copyOfRange(0, 65536))
                    throw ProviderReadFailure(503)
                }
                for (offset in expected.indices step 65536) write(expected.copyOfRange(offset, minOf(offset + 65536, expected.size)))
                return expected.size.toLong()
            }
        }
        val picker = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I,
                    options: ActivityOptionsCompat?) {
                    val intent = contract.createIntent(context, input)
                    assertEquals(Intent.ACTION_CREATE_DOCUMENT, intent.action)
                    assertEquals("fixture.bin", intent.getStringExtra(Intent.EXTRA_TITLE))
                    assertEquals("application/octet-stream", intent.type)
                    pickerCalls++
                    dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(document))
                }
            }
        }
        compose.setContent {
            val jobs = rememberCoroutineScope()
            val state = remember { NativeWorkspaceState(source, jobs) }
            LaunchedEffect(state) { state.refresh() }
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                ChudTheme() {
                    val download = rememberReplyFileDownload(state, state.workspaceGeneration)
                    NativeMarkdown(markdown, { download(expectedTarget) }, setOf(file.href))
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Download packet").performFirstLinkClick()
        awaitText("Retry")
        compose.runOnUiThread { assertEquals(0, pickerCalls) }
        saveFixturePreview("reply-download-retry")
        compose.onNodeWithText("Retry").performClick()
        compose.waitUntil(7_000) { compose.runOnUiThread { pickerCalls == 1 } }
        compose.waitUntil(7_000) { compose.onAllNodesWithText("fixture.bin").fetchSemanticsNodes().isEmpty() }
        val actual = checkNotNull(context.contentResolver.openInputStream(document)).use { it.readBytes() }
        assertTrue(expected.contentEquals(actual))
        assertEquals(2, attempts)
        val namedParts = context.cacheDir.listFiles().orEmpty().filter { it.name.startsWith("reply-file-") }
        assertTrue(namedParts.isEmpty())
    }

    @kotlin.OptIn(ExperimentalTestApi::class)
    private fun saveFixturePreview(scene: String) {
        if (InstrumentationRegistry.getArguments().getString("fixture-preview") != "true") return
        val layer = if (compose.onAllNodesWithTag("question_panel").fetchSemanticsNodes().isNotEmpty()) compose.onNodeWithTag("question_panel") else compose.onRoot()
        val bitmap = layer.captureToImage().asAndroidBitmap()
        File(context.cacheDir, "chud-fixture-$scene.png").outputStream().use {
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }

    private fun awaitText(text: String) {
        compose.waitUntil(7_000) {
            compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun awaitDescription(description: String) {
        compose.waitUntil(7_000) { compose.onAllNodes(hasContentDescription(description)).fetchSemanticsNodes().isNotEmpty() }
    }
}
