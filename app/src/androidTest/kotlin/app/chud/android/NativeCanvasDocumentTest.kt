package app.chud.android

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.provider.MediaStore
import android.content.ContentValues
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import app.chud.core.provider.*
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.UUID

class NativeCanvasDocumentTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val account = "a".repeat(64)
    private val conversation = "00000000-0000-4000-8000-000000000089"
    private val database = "canvas-fixture-${UUID.randomUUID()}.db"
    private var exported: Uri? = null
    private val target = CanvasTarget(conversation, "answer", "receipt", "receipt-message", "call", "call-message", "canvas-a", "a".repeat(64))
    private val reference = CanvasReference(target, "prompt", "Workshop notes", "document")
    @After fun clean() {
        listOf(database, "$database.audio", "$database.steering").forEach(context::deleteDatabase)
        listOf("$database.appearance", "$database.positions").forEach(context::deleteSharedPreferences)
        File(context.noBackupFilesDir, "$database.composer").deleteRecursively()
        exported?.let { context.contentResolver.delete(it, null, null) }
    }
    private fun document(text: String, title: String = "Workshop notes", type: String = "document") =
        CanvasDocument(target.document, title, type, writingBodyDigest(text), text)

    @Test fun canonicalNativeReadingCopyRefreshAndDownloadUseTheCompleteCurrentBody() {
        val first = "# Workshop notes\n\nCheck the brackets, tighten the bolts, then test the harness.\n\n| Part | Count |\n| --- | --- |\n| Bolts | 12 |"
        val second = "# Revised notes\n\nThe next canonical revision. 🛠"
        var calls = 0; val knowns = mutableListOf<String?>(); var next = first
        val resolver = context.contentResolver
        val destination = requireNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, "Chud synthetic Canvas.md"); put(MediaStore.Downloads.MIME_TYPE, "text/markdown")
        })).also { exported = it }
        val picker = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(code: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
                    val intent = contract.createIntent(context, input)
                    assertEquals(Intent.ACTION_CREATE_DOCUMENT, intent.action)
                    assertEquals("text/markdown", intent.type)
                    assertEquals("Workshop notes.md", intent.getStringExtra(Intent.EXTRA_TITLE))
                    dispatchResult(code, Activity.RESULT_OK, Intent().setData(destination))
                }
            }
        }
        compose.setContent { CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) { ChudTheme {
            NativeCanvasDocument(reference, { source, known ->
                assertEquals(target, source); calls++; knowns += known; document(next)
            }, { error("Unexpected external navigation") }, {})
        } } }
        compose.onNodeWithText("Bolts").assertIsDisplayed()
        compose.onNodeWithContentDescription("Copy Canvas").performClick()
        compose.runOnIdle { assertEquals(first, context.getSystemService(android.content.ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString()) }
        if (InstrumentationRegistry.getArguments().getString("fixture-preview") == "true")
            File(compose.activity.cacheDir, "chud-fixture-canvas.png").outputStream().use {
                compose.onNodeWithTag("canvas_document").captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
            }
        compose.runOnIdle { next = second }
        compose.onNodeWithContentDescription("Refresh Canvas").performClick()
        compose.onNodeWithText("The next canonical revision. 🛠").assertIsDisplayed()
        compose.onNodeWithText("Bolts").assertDoesNotExist()
        compose.onNodeWithContentDescription("Download Canvas").performClick()
        compose.onNodeWithText("Canvas downloaded.").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(second, resolver.openInputStream(destination)!!.bufferedReader().use { it.readText() })
            assertEquals(listOf(null, writingBodyDigest(first)), knowns); assertEquals(2, calls)
        }
    }

    @Test fun nativeCodeStaysLiteralAndDeniedRefreshWithdrawsItsBodyAndActions() {
        var failure: Int? = null
        val code = "<script>window.canvasMarker = 'never executed';</script>"
        compose.setContent { ChudTheme {
            NativeCanvasDocument(reference.copy(type = "code/html"), { _, _ ->
                failure?.let { throw ProviderReadFailure(it) }; document(code, type = "code/html")
            }, { error("Code created navigation") }, {})
        } }
        compose.onNodeWithText(code).assertIsDisplayed()
        compose.onNodeWithText("Canvas · Read only").assertIsDisplayed()
        compose.runOnIdle { failure = 403 }
        compose.onNodeWithContentDescription("Refresh Canvas").performClick()
        compose.onNodeWithText(code).assertDoesNotExist()
        compose.onNodeWithContentDescription("Copy Canvas").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Download Canvas").assertIsNotEnabled()
        compose.onNodeWithText("Couldn’t load this Canvas document. Try again.").assertIsDisplayed()
        compose.runOnIdle { failure = null }
        compose.onNodeWithContentDescription("Refresh Canvas").performClick()
        compose.onNodeWithText(code).assertIsDisplayed()
    }

    @Test fun largeSystemFontKeepsTheRealDialogAndItsControlsUsable() {
        var closed by mutableStateOf(false)
        val content: @Composable () -> Unit = { ChudTheme { if (!closed) NativeCanvasDocument(reference,
            { _, _ -> document("# Workshop\n\nReadable with the Android font setting.") }, {}, { closed = true }) } }
        compose.runOnUiThread {
            val activity = compose.activity; activity.enableEdgeToEdge()
            val config = android.content.res.Configuration(activity.resources.configuration).apply { fontScale = 1.8f }
            val scaled = android.view.ContextThemeWrapper(activity, activity.theme).apply { applyOverrideConfiguration(config) }
            activity.setContentView(ComposeView(scaled).apply { setContent(content) })
        }
        compose.onNodeWithText("Workshop notes").assertIsDisplayed()
        compose.onNodeWithText("Workshop notes").performSemanticsAction(SemanticsActions.GetTextLayoutResult) { action ->
            val result = mutableListOf<androidx.compose.ui.text.TextLayoutResult>(); action(result)
            assertEquals(1.8f, result.single().layoutInput.density.fontScale, 0.001f)
        }
        compose.onNodeWithContentDescription("Copy Canvas").assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithContentDescription("Download Canvas").assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithText("Done").assertIsDisplayed().performClick()
        compose.onNodeWithTag("canvas_document").assertDoesNotExist()
    }

    @Test fun workspaceOpensOnlyTheArtifactAndClosesItWhenItsSourceLeavesTheSelectedThread() {
        var withdrawn = false; val reads = mutableListOf<CanvasTarget>()
        fun thread(): ProviderThread = ProviderResponse.parse("""{"scope":"$account","payload":{
          "conversation_id":"$conversation","title":"Canvas workshop","current_node":"answer","mapping":{
            "prompt":{"parent":null,"message":{"id":"prompt-message","author":{"role":"user"},"content":"Make workshop notes."}},
            "call":{"parent":"prompt","message":{"id":"call-message","author":{"role":"assistant"},"recipient":"${if (withdrawn) "other.tool" else "canmore.create_textdoc"}","channel":"analysis","content":{"content_type":"code","text":"Original hidden tool text"}}},
            "receipt":{"parent":"call","message":{"id":"receipt-message","author":{"role":"tool","name":"canmore.create_textdoc"},"metadata":{"canvas":{"textdoc_id":"canvas-a","title":"Workshop notes","textdoc_type":"document","version":1}},"content":"Created"}},
            "answer":{"parent":"receipt","message":{"id":"answer-message","author":{"role":"assistant"},"content":"Your notes are ready.","end_turn":true,"status":"finished_successfully"}}
          }}}""").thread(conversation)
        val feed = object : FixtureFeed() {
            override suspend fun session() = account
            override suspend fun list(offset: Int, scope: String?) = ProviderConversationPage(account, listOf(ProviderConversation(conversation, "Canvas workshop")), null)
            override suspend fun models(scope: String) = emptyList<ProviderModel>()
            override suspend fun thread(id: String, scope: String) = thread()
            override suspend fun canvasDocument(scope: String, target: CanvasTarget, known: String?): CanvasDocument {
                assertEquals(account, scope); reads += target
                return document("# Canonical notes\n\nThe actual saved document.")
            }
        }
        lateinit var workspace: NativeWorkspaceState
        compose.setContent {
            val jobs = rememberCoroutineScope()
            workspace = remember { NativeWorkspaceState(feed, jobs) }
            LaunchedEffect(Unit) { workspace.refresh() }
            ChudTheme { NativeWorkspaceScreen(workspace, BranchDraftStore(context, database), {}, { false }, turnDatabase = database) }
        }
        compose.onNode(hasText("Canvas workshop") and SemanticsMatcher("on-screen conversation") { it.boundsInRoot.left >= 0f }).performClick()
        compose.onNodeWithText("Open Canvas").performScrollTo().performClick()
        compose.onNodeWithText("The actual saved document.").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(conversation, reads.single().conversation); assertEquals("receipt-message", reads.single().message)
            assertEquals("call-message", reads.single().callMessage)
            withdrawn = true; workspace.reloadThread()
        }
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("canvas_document").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithText("Open Canvas").assertDoesNotExist()
        compose.onNodeWithText("Original hidden tool text").assertDoesNotExist()
        compose.onNodeWithText("Your notes are ready.").assertIsDisplayed()
    }
}
