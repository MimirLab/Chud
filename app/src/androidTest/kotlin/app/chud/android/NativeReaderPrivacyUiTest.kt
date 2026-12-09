package app.chud.android

import android.content.Context
import android.content.ContextWrapper
import androidx.activity.ComponentActivity
import androidx.annotation.OptIn
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.media3.common.util.UnstableApi
import app.chud.core.provider.*
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

@OptIn(UnstableApi::class)
class NativeReaderPrivacyUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val prefix = "private-reader-ui-${UUID.randomUUID()}"
    private val base get() = compose.activity
    private val root by lazy { File(base.cacheDir, prefix).apply { mkdirs() } }
    private val storage by lazy { object : ContextWrapper(base) {
        override fun getApplicationContext(): Context = this
        override fun getCacheDir() = root
        override fun getNoBackupFilesDir() = root
        override fun getSharedPreferences(file: String, mode: Int) = base.getSharedPreferences(prefix, mode)
    } }
    private var audio: ReadAloudPlayback? = null

    @After fun cleanup() {
        compose.runOnUiThread { audio?.close() }
        base.databaseList().filter { it.startsWith(prefix) }.forEach(base::deleteDatabase)
        base.deleteSharedPreferences(prefix)
        root.deleteRecursively()
    }

    @Test fun temporaryReaderKeepsPositionsAndQueuedAudioForItsVisitAndDiscardsThemOnHome() {
        val id = "00000000-0000-4000-8000-000000000060"
        val feed = object : ProjectFixtureFeed() {
            val graph = ProviderResponse.parse("""{"scope":"$account","payload":{
                "conversation_id":"$id","title":"Private fixture chat","is_temporary_chat":true,"chud_privacy":{"restricted":false},
                "current_node":"reply","mapping":{
                    "prompt":{"parent":null,"message":{"id":"prompt","author":{"role":"user"},"content":"Private fixture question"}},
                    "reply":{"parent":"prompt","message":{"id":"reply","author":{"role":"assistant"},"content":"Private fixture answer","status":"finished_successfully","end_turn":true}}
                }}}""").thread(id)
            override suspend fun thread(id: String, scope: String) = graph
        }
        lateinit var workspace: NativeWorkspaceState
        val queueStore = ReadAloudQueueStore(storage, "$prefix.audio")
        compose.setContent {
            val jobs = rememberCoroutineScope()
            workspace = remember { NativeWorkspaceState(feed, jobs) }
            val playback = remember {
                ReadAloudPlayback(storage, queueStore, verifyReply = { item ->
                    feed.graph.privacy.takeIf { feed.graph.visibleAssistantReply(item.node, item.target.message)?.readAloudRevision() == item.revision }
                }) { _, write -> val bytes = silentWav(8); write(bytes); bytes.size.toLong() }
            }
            audio = playback
            DisposableEffect(playback) { onDispose(playback::close) }
            LaunchedEffect(Unit) { workspace.refresh() }
            CompositionLocalProvider(LocalContext provides storage) {
                ChudTheme() { NativeWorkspaceScreen(workspace, BranchDraftStore(storage, "$prefix.branches"), {}, { false },
                    audio = playback, composerStore = remember { ComposerDraftStore(storage, "$prefix.composer") }, turnDatabase = "$prefix.turns") }
            }
        }
        compose.waitUntil(8_000) { workspace.accountScope != null }
        compose.runOnUiThread { workspace.open(ProviderConversation(id, "Private fixture chat")) }
        awaitText("Private fixture answer")
        compose.onNodeWithContentDescription("Reading tools").performClick()
        compose.onNodeWithText("For this visit").assertIsDisplayed()
        compose.onNodeWithText("Save reading position").performClick()
        assertTrue(base.getSharedPreferences(prefix, 0).all.keys.none { it.matches(Regex("[0-9a-f]{64}")) })
        compose.onNodeWithContentDescription("More reply actions").performClick()
        compose.onNodeWithText("Queue audio").performClick()
        awaitText("Audio queue · 1")
        compose.onNodeWithText("Audio queue · 1").performClick()
        compose.onNodeWithText("For this visit").assertIsDisplayed()
        assertTrue(runBlocking { ReadAloudQueueStore(storage, "$prefix.audio").load(feed.account).entries.isEmpty() })
        compose.onNodeWithText("Close").performClick()
        compose.onNodeWithContentDescription("Read aloud").performClick()
        compose.waitUntil(8_000) { audio?.captureState == AudioCaptureState.COMPLETE && (audio?.positionMs ?: 0) > 100 }
        compose.onNodeWithContentDescription("Pause audio").assertIsDisplayed()
        compose.onNodeWithContentDescription("Chat home").performClick()
        compose.waitUntil(8_000) { audio?.current == null && audio?.queue?.isEmpty() == true }
        compose.onNodeWithTag("home_composer").assertExists()
        compose.onNodeWithTag("read_aloud_queue_bar").assertDoesNotExist()
    }

    private fun awaitText(text: String) = compose.waitUntil(8_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
}
