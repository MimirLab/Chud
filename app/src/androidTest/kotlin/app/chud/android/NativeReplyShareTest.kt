package app.chud.android

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.annotation.OptIn
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.TextRange
import androidx.media3.common.util.UnstableApi
import androidx.test.platform.app.InstrumentationRegistry
import app.chud.core.*
import app.chud.core.provider.*
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

@OptIn(UnstableApi::class)
class NativeReplyShareTest {
    @get:Rule val compose=createAndroidComposeRule<ComponentActivity>()
    private val database="share-ui-fixture-${UUID.randomUUID()}"
    private val context get()=compose.activity
    private lateinit var workspace:NativeWorkspaceState
    private val distributed=mutableListOf<String>()
    private fun ready(matcher:SemanticsMatcher)=compose.waitUntil(10_000){compose.onAllNodes(matcher and isEnabled()).fetchSemanticsNodes().isNotEmpty()}
    private fun show(feed:ShareFixtureFeed){
        runBlocking{ComposerDraftStore(context,"$database.composer").apply{
            val address=ComposerAddress(feed.account,feed.conversation,"final-node")
            choose(address,ComposerModelChoice("fixture-model","Fixture model"))
            stageLibraryFile(address,ProviderLibraryFile("synthetic-library","file-fixture","Keep staged file.txt","text/plain"))
        }}
        compose.setContent{
            val jobs=rememberCoroutineScope();workspace=remember{NativeWorkspaceState(feed,jobs)}
            LaunchedEffect(Unit){workspace.refresh()}
            ChudTheme(){NativeWorkspaceScreen(workspace,BranchDraftStore(context,database),{},{error("Unexpected browser")},
                composerStore=remember{ComposerDraftStore(context,"$database.composer")},turnDatabase="$database.turns",shareLink={distributed+=it})}
        }
        ready(hasText("Native Share fixture") and hasAnyAncestor(hasTestTag("workspace_landing")))
        compose.onNode(hasText("Native Share fixture") and hasAnyAncestor(hasTestTag("workspace_landing"))).performClick()
        ready(hasContentDescription("Share reply"));ready(hasTestTag("reply_composer"))
    }
    @Test fun directSharePreviewsBothScopesThenExplicitlyDistributesAProvenLinkAndPreservesTheDraft(){
        val feed=ShareFixtureFeed();show(feed)
        compose.onNodeWithTag("reply_composer").performTextInput("Keep the independent draft")
        compose.onNodeWithTag("reply_composer").performTextInputSelection(TextRange(5,5));hideKeyboard()
        compose.onNodeWithContentDescription("Share reply").performClick();ready(hasText("Create link"))
        compose.onNodeWithTag("reply_share_dialog").assertExists();compose.onAllNodesWithText("Hidden reasoning").assertCountEquals(0)
        assertEquals(0,feed.writes);assertTrue(distributed.isEmpty())
        compose.onNodeWithText("Conversation",useUnmergedTree=true).performClick();ready(hasText("Create link"))
        compose.onNode(hasText("Original question") and hasAnyAncestor(hasTestTag("reply_share_preview"))).assertExists();assertEquals(0,feed.writes)
        compose.onNodeWithText("This reply",useUnmergedTree=true).performClick();ready(hasText("Create link"))
        compose.onAllNodesWithText("Original question").filter(hasAnyAncestor(hasTestTag("reply_share_preview"))).assertCountEquals(0)
        capture("share-preview")
        compose.onNodeWithText("Create link").performClick();ready(hasText("Share link"))
        assertEquals(1,feed.writes);assertTrue(distributed.isEmpty());capture("share-link")
        compose.onNodeWithText("Share link").performClick();assertEquals(listOf("https://chatgpt.com/s/${feed.post}"),distributed)
        compose.onNodeWithText("Close").performClick();compose.onNodeWithTag("reply_composer").assertTextContains("Keep the independent draft")
        assertEquals(TextRange(5,5),compose.onNodeWithTag("reply_composer").fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange])
        val stored=runBlocking{ComposerDraftStore(context,"$database.composer").read(ComposerAddress(feed.account,feed.conversation,"final-node"))}
        assertEquals("fixture-model",stored.choice?.model);assertEquals("Keep staged file.txt",stored.attachments.single().name)
        compose.runOnUiThread{workspace.followLink(distributed.single()){error("Unexpected browser")}}
        compose.waitUntil(8_000){compose.runOnUiThread{workspace.thread?.sharedPost==feed.post}}
        compose.onNodeWithText("Original answer").assertExists();compose.onAllNodesWithTag("reply_composer").assertCountEquals(0)
        compose.onAllNodesWithContentDescription("Share reply").assertCountEquals(0);assertEquals(1,feed.writes)
    }
    @Test fun lostCreationKeepsAVisibleRecoveryActionAndNeverOffersAnotherImplicitCreate(){
        val feed=object:ShareFixtureFeed(){override suspend fun createReplyShare(intent:ReplyShareIntent,grant:suspend()->Boolean):ReplyShareResult{
            if(!grant())throw ProviderReadFailure(409);writes++;throw IOException("Synthetic lost result")
        }}
        show(feed);compose.onNodeWithContentDescription("Share reply").performClick();ready(hasText("Create link"))
        compose.onNodeWithText("Create link").performClick();ready(hasText("Check link"))
        compose.onAllNodesWithText("Create link").assertCountEquals(0);compose.onAllNodesWithText("Share link").assertCountEquals(0)
        compose.onNodeWithText("Close").performClick();compose.onNodeWithContentDescription("Open activity").performClick();ready(hasText("Review share"));compose.onNodeWithText("Review share").performClick();ready(hasText("Check link"))
        assertEquals(1,feed.writes);assertTrue(distributed.isEmpty())
    }
    private fun hideKeyboard(){
        compose.runOnUiThread{compose.activity.window.insetsController?.hide(android.view.WindowInsets.Type.ime())}
        compose.waitUntil(8_000){compose.runOnUiThread{compose.activity.window.decorView.rootWindowInsets?.let{!it.isVisible(android.view.WindowInsets.Type.ime())&&it.getInsets(android.view.WindowInsets.Type.ime()).bottom==0}==true}}
    }
    @kotlin.OptIn(ExperimentalTestApi::class)
    private fun capture(name:String){
        if(InstrumentationRegistry.getArguments().getString("fixture-preview")!="true")return
        compose.waitForIdle();File(context.cacheDir,"chud-fixture-$name.png").outputStream().use{
            compose.onNodeWithTag("reply_share_dialog").captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG,100,it)
        }
    }
    @After fun cleanup(){
        listOf(database,"$database.turns","$database.turns.steering","$database.turns.regenerations").forEach(context::deleteDatabase)
        listOf("$database.composer","$database.turns.sources","$database.turns.projects","$database.turns.shares").forEach{File(context.noBackupFilesDir,it).deleteRecursively()}
    }
}
