package app.chud.android

import android.content.Context
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import app.chud.core.provider.*
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class NativeComposerToolsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val name = "tools-ui-fixture-${UUID.randomUUID()}"
    private val jobs = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val first = ProviderModel("model-a", "GPT-6.2 Luna", null, listOf(ProviderThinkingEffort("high", "High", null)), "high")
    private val second = first.copy(id = "model-b", title = "GPT-6.2 Sol")
    private lateinit var workspace: NativeWorkspaceState
    private lateinit var session: ComposerSession
    private lateinit var entry: ComposerControlsState
    private val field = TextFieldState("Synthetic draft 🛠")
    @After fun cleanup() { jobs.cancel(); File(context.noBackupFilesDir, name).deleteRecursively() }
    private fun install() {
        val feed = object : ProjectFixtureFeed() {
            override suspend fun models(scope: String) = listOf(first, second)
            override suspend fun composerTools(scope: String, target: ComposerToolsTarget) = ProviderComposerTools(target, listOf(
                ProviderComposerTool("picture_v2", "Create image", "Generate an image", target.model == first.id, ComposerToolUnavailable.MODEL.takeIf { target.model != first.id }),
                ProviderComposerTool("search", "Web search", "Search the web", true, null)))
        }
        compose.runOnIdle { workspace = NativeWorkspaceState(feed, jobs); workspace.refresh() }
        compose.waitUntil(5_000) { workspace.modelCatalogue != null && workspace.accountScope == feed.account }
        runBlocking { withContext(Dispatchers.Main) {
            session = ComposerSession(ComposerDraftStore(context, name)); entry = session.entry(ComposerAddress(feed.account)); session.load(entry)
            session.choose(entry, ComposerModelChoice(first.id, first.title, "high", "High"))
        } }
        val input = object : DictationInput { override fun start(interrupted: () -> Unit) = Unit; override fun finish(): DictationRecording = error("Disabled fixture"); override fun cancel() = Unit }
        val dictation = DictationActions(ComposerDictation(input, jobs, { error("Disabled fixture") }, {}, {}), false, {})
        compose.setContent { ChudTheme { NativeComposerExpansionHost { Surface(Modifier.fillMaxSize()) { Column {
            HomePromptBar(field, send = {}, sendEnabled = workspace.composerToolReady(entry)) {
                ComposerActions(entry, session, workspace.modelCatalogue, {}, { _, _ -> }, {}, {}, {}, {}, {}, dictation,
                    tools = workspace.composerTools, toolTarget = workspace.composerToolsTarget(entry), modelPicker = {})
            }
        } } } } }
        compose.waitUntil(5_000) { workspace.composerTools.snapshot != null && !workspace.composerTools.busy }
    }
    @Test fun selectingAndClearingAToolKeepsTheTextModelAndEffort() {
        install()
        compose.onNodeWithContentDescription("Open composer actions").performClick()
        if (InstrumentationRegistry.getArguments().getString("fixture-preview") == "true") {
            File(context.cacheDir, "chud-fixture-composer-tools.png").outputStream().use {
                compose.onNodeWithTag("composer_actions_menu").captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
            }
        }
        compose.onNodeWithText("Web search").performClick()
        compose.waitUntil(5_000) { entry.tool?.id == "search" && !entry.busy }
        compose.onNodeWithTag("home_composer").assertTextContains("Synthetic draft 🛠")
        compose.runOnIdle { jobs.launch { session.choose(entry, ComposerModelChoice(second.id, second.title, "high", "High")) } }
        compose.waitUntil(5_000) { workspace.composerTools.snapshot?.target?.model == second.id && !entry.busy }
        assertEquals("search", entry.tool?.id); assertEquals("high", entry.choice?.effort)
        compose.onNodeWithContentDescription("Clear tool choice").performClick()
        compose.waitUntil(5_000) { entry.tool == null && !entry.busy }
        assertEquals(second.id, entry.choice?.model); assertEquals("high", entry.choice?.effort); assertEquals("Synthetic draft 🛠", field.text.toString())
    }
    @Test fun anUnavailableModeStaysSelectedUntilClearedAndCannotSendAsAutomatic() {
        install()
        compose.onNodeWithContentDescription("Open composer actions").performClick(); compose.onNodeWithText("Create image").performClick()
        compose.waitUntil(5_000) { entry.tool?.id == "picture_v2" && !entry.busy }
        compose.runOnIdle { jobs.launch { session.choose(entry, ComposerModelChoice(second.id, second.title, "high", "High")) } }
        compose.waitUntil(5_000) { workspace.composerTools.snapshot?.target?.model == second.id && !entry.busy }
        compose.onNodeWithText("Unavailable here").assertIsDisplayed()
        compose.onNodeWithContentDescription("Send message").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Open composer actions").performClick()
        compose.onNodeWithText("Unavailable for this model").assertIsDisplayed()
        compose.onNodeWithText("Automatic tools").performClick()
        compose.waitUntil(5_000) { entry.tool == null && !entry.busy }
        compose.onNodeWithContentDescription("Send message").assertIsEnabled()
    }
}
