package app.chud.android

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import app.chud.core.provider.ProviderDot
import app.chud.core.provider.DotSendIntent
import app.chud.core.provider.DotSendResult
import app.chud.core.ChatGptLink
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class NativeDotTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val prefix = "dot-ui-${UUID.randomUUID()}"
    private val base get() = compose.activity
    private val root by lazy { File(base.cacheDir, prefix).apply { mkdirs() } }
    private val storage by lazy { object : ContextWrapper(base) {
        override fun getApplicationContext(): Context = this
        override fun getCacheDir() = root
        override fun getNoBackupFilesDir() = root
        override fun getSharedPreferences(file: String, mode: Int) = base.getSharedPreferences(prefix, mode)
    } }
    @After fun cleanup() {
        base.databaseList().filter { it.startsWith(prefix) }.forEach(base::deleteDatabase)
        base.deleteSharedPreferences(prefix); root.deleteRecursively()
    }

    @Test fun nativeDotVisitPreservesTheComposerAndRefreshesWithoutHidingItsPriorMessages() {
        val waiting = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val feed = object : ProjectFixtureFeed() {
            var reads=0
            override suspend fun dot(scope: String): ProviderDot {
                reads++
                if (reads>1) { waiting.complete(Unit); release.await() }
                return fixtureDot(scope, if (reads==1) "Fixture Dot reply" else "New fixture Dot reply", paused=reads>1)
            }
        }
        val workspace=show(feed)
        compose.onNodeWithText("Message ChatGPT…").performTextInput("Independent native draft")
        compose.onNodeWithContentDescription("Open history").performClick()
        compose.onNodeWithText("Your Dot").performClick()
        awaitText("Fixture Dot reply")
        compose.onNodeWithText("Fixture.txt").assertIsDisplayed()
        compose.onNodeWithText("Not paused").assertIsDisplayed()
        compose.onNodeWithText("Message details").assertDoesNotExist()
        compose.onNodeWithText("Dot details").assertDoesNotExist()
        compose.onNodeWithText("\"future\":{\"exact\":true}",substring=true).assertDoesNotExist()
        compose.onNodeWithText("Refresh").performClick()
        compose.waitUntil(5_000){ waiting.isCompleted }
        compose.onNodeWithText("Fixture Dot reply").assertIsDisplayed()
        compose.runOnUiThread { release.complete(Unit) }
        awaitText("New fixture Dot reply")
        compose.onNodeWithText("Fixture Dot reply").assertDoesNotExist()
        compose.onNodeWithText("Paused").assertIsDisplayed()
        if (InstrumentationRegistry.getArguments().getString("fixture-preview")=="true") {
            File(base.cacheDir,"chud-fixture-dot.png").outputStream().use {
                compose.onNodeWithTag("dot_workspace").captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG,100,it)
            }
        }
        compose.onNodeWithContentDescription("Close Dot").performClick()
        compose.onNodeWithText("Independent native draft").assertExists()
        compose.runOnUiThread { assertFalse(workspace.dot.isOpen);assertNull(workspace.dot.snapshot) }
    }

    @Test fun unavailableDotStaysNativeAndDoesNotDiscardTheConnectedWorkspace() {
        val feed=object:ProjectFixtureFeed(){override suspend fun dot(scope:String):ProviderDot=throw ProviderReadFailure(403)}
        val workspace=show(feed)
        compose.onNodeWithContentDescription("Open history").performClick()
        compose.onNodeWithText("Your Dot").performClick()
        awaitText("Dot access is unavailable in this workspace.")
        compose.onNodeWithTag("dot_workspace").assertIsDisplayed()
        compose.runOnUiThread { assertNotNull(workspace.accountScope);assertFalse(workspace.needsSignIn) }
        compose.onNodeWithContentDescription("Close Dot").performClick()
        compose.onNodeWithText("Message ChatGPT…").assertExists()
    }

    @Test fun externalReferenceDoesNotDiscardTheOpenDotVisit() {
        val opened=mutableListOf<String>()
        val feed=object:ProjectFixtureFeed(){override suspend fun dot(scope:String)=fixtureDot(scope,"[External fixture](https://example.org/fixture)")}
        val workspace=show(feed){opened.add(it.url);true}
        compose.onNodeWithContentDescription("Open history").performClick()
        compose.onNodeWithText("Your Dot").performClick()
        awaitText("External fixture")
        compose.onNodeWithText("External fixture").performFirstLinkClick()
        compose.runOnUiThread {
            assertEquals(listOf("https://example.org/fixture"),opened)
            assertTrue(workspace.dot.isOpen);assertNotNull(workspace.dot.snapshot)
        }
        compose.onNodeWithTag("dot_workspace").assertIsDisplayed()
    }

    @Test fun nativeSendUsesItsOwnComposerAndShowsTheIndependentlyConfirmedMessage() {
        var writes=0
        var submitted:DotSendIntent?=null
        val feed=object:ProjectFixtureFeed(){
            override suspend fun dot(scope:String)=fixtureDot(scope,if(submitted==null)"Fixture Dot reply" else "New confirmed Dot message",writable=true)
            override suspend fun sendDot(intent:DotSendIntent,grant:suspend()->Boolean):DotSendResult {
                check(grant());writes++;submitted=intent;return DotSendResult("sent-receipt")
            }
            override suspend fun dotDelivery(intent:DotSendIntent,receipt:String?):String {
                check(intent==submitted&&receipt=="sent-receipt");return "sent-receipt"
            }
        }
        show(feed)
        compose.onNodeWithText("Message ChatGPT…").performTextInput("Independent native draft")
        compose.onNodeWithContentDescription("Open history").performClick()
        compose.onNodeWithText("Your Dot").performClick();awaitText("Fixture Dot reply")
        compose.onNodeWithTag("dot_composer").performTextInput("Synthetic Dot message")
        compose.onNodeWithContentDescription("Send to Dot").performClick()
        awaitText("Sent");awaitText("New confirmed Dot message")
        compose.runOnIdle{assertEquals(1,writes);assertEquals("Synthetic Dot message",submitted?.text)}
        assertEquals("",compose.onNodeWithTag("dot_composer").fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
        if(InstrumentationRegistry.getArguments().getString("fixture-preview")=="true") {
            File(base.cacheDir,"chud-fixture-dot-send.png").outputStream().use {
                compose.onNodeWithTag("dot_workspace").captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG,100,it)
            }
        }
        compose.onNodeWithContentDescription("Close Dot").performClick()
        compose.onNodeWithText("Independent native draft").assertExists()
    }

    @Test fun uncertainDeliveryOffersReadOnlyCheckingAndPausedDotDisablesSend() {
        var writes=0;var reads=0;var delivered=false;var paused=false
        val feed=object:ProjectFixtureFeed(){
            override suspend fun dot(scope:String)=fixtureDot(scope,paused=paused,writable=true)
            override suspend fun sendDot(intent:DotSendIntent,grant:suspend()->Boolean):DotSendResult {
                check(grant());writes++;return DotSendResult()
            }
            override suspend fun dotDelivery(intent:DotSendIntent,receipt:String?):String? {reads++;return if(delivered)"sent-receipt" else null}
        }
        show(feed)
        compose.onNodeWithContentDescription("Open history").performClick();compose.onNodeWithText("Your Dot").performClick()
        awaitText("Fixture Dot reply")
        compose.onNodeWithTag("dot_composer").performTextInput("Synthetic Dot message")
        compose.onNodeWithContentDescription("Send to Dot").performClick();awaitText("Check delivery")
        compose.onNodeWithContentDescription("Send to Dot").assertIsNotEnabled()
        compose.runOnIdle{delivered=true};compose.onNodeWithText("Check delivery").performClick();awaitText("Sent")
        compose.runOnIdle{assertEquals(1,writes);assertEquals(2,reads);paused=true}
        compose.onNodeWithText("Refresh").performClick();awaitText("Your Dot is paused.")
        compose.onNodeWithTag("dot_composer").performTextInput("Another message")
        compose.onNodeWithContentDescription("Send to Dot").assertIsNotEnabled()
        compose.runOnIdle{assertEquals(1,writes)}
    }

    private fun show(feed:ProjectFixtureFeed, openExternal:(ChatGptLink.External)->Boolean={error("Unexpected external link")}):NativeWorkspaceState {
        lateinit var workspace:NativeWorkspaceState
        compose.setContent {
            val jobs=rememberCoroutineScope()
            workspace=remember{NativeWorkspaceState(feed,jobs)}
            LaunchedEffect(Unit){workspace.refresh()}
            CompositionLocalProvider(LocalContext provides storage) {
                ChudTheme(){NativeWorkspaceScreen(workspace,BranchDraftStore(storage,"$prefix.branches"),{},
                    openExternal,composerStore=remember{ComposerDraftStore(storage,"$prefix.composer")},turnDatabase="$prefix.turns")}
            }
        }
        compose.waitUntil(8_000){workspace.accountScope!=null}
        return workspace
    }
    private fun awaitText(value:String){compose.waitUntil(8_000){compose.onAllNodesWithText(value).fetchSemanticsNodes().isNotEmpty()}}
}
