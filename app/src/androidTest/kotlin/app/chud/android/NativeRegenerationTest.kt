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
import java.util.UUID
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

@OptIn(UnstableApi::class)
class NativeRegenerationTest {
    @get:Rule val compose=createAndroidComposeRule<ComponentActivity>()
    private val database="retry-ui-fixture-${UUID.randomUUID()}.db"
    private val context get()=compose.activity
    private val id="00000000-0000-0000-0000-000000000001"
    private val prompt="00000000-0000-0000-0000-000000000002"
    private val reply="00000000-0000-0000-0000-000000000003"
    private val newReply="00000000-0000-0000-0000-000000000004"
    private val analysis="00000000-0000-0000-0000-000000000005"
    private lateinit var workspace:NativeWorkspaceState
    private open inner class Feed:ProjectFixtureFeed(){
        var successful=false
        var writes=0;var saved=false;var request:TurnRequest?=null
        val release=CompletableDeferred<Unit>()
        private val original=ProviderModel("original-model","Original model",null,listOf(ProviderThinkingEffort("extended","Extended",null)))
        override suspend fun list(offset:Int,scope:String?)=ProviderConversationPage(account,listOf(ProviderConversation(id,"Native Retry fixture")),null)
        override suspend fun models(scope:String)=listOf(original,original.copy(id="draft-model",title="Draft model"))
        override suspend fun thread(id:String,scope:String):ProviderThread {
            val extra=if(saved) """, "$analysis":{"parent":"$prompt","message":{"id":"$analysis","author":{"role":"assistant"},"channel":"analysis","content":"Hidden reasoning"}},
              "$newReply":{"parent":"$analysis","message":{"id":"$newReply","author":{"role":"assistant"},"content":"Regenerated reply","status":"finished_successfully","end_turn":true,"metadata":{"model_slug":"original-model","thinking_effort":"extended"}}}""" else ""
            return ProviderResponse.parse("""{"scope":"$account","payload":{"conversation_id":"$id","title":"Native Retry fixture","current_node":"${if(saved)newReply else reply}","mapping":{
              "root":{"parent":null},"$prompt":{"parent":"root","message":{"id":"$prompt","author":{"role":"user"},"content":{"content_type":"text","parts":["Original question"]}}},
              "$reply":{"parent":"$prompt","message":{"id":"$reply","author":{"role":"assistant"},"content":"Original reply","status":"${if(successful)"finished_successfully"else"finished_error"}","end_turn":true,"metadata":{"model_slug":"original-model","thinking_effort":"extended"}}}$extra}}}""").thread(id)
        }
        fun message(node:String,hidden:Boolean=false)=ProviderResponse.parse("""{"scope":"$account","payload":{"message":{"id":"$node","author":{"role":"assistant"},"channel":"${if(hidden)"analysis"else"final"}","content":"${if(hidden)"Hidden reasoning"else"Regenerated reply"}","status":"${if(hidden)"in_progress"else"finished_successfully"}","end_turn":${!hidden}}}}""").streamMessage()
        override suspend fun regenerate(request:TurnRequest,observe:suspend(TurnStreamEvent)->Unit):TurnStreamEnd{
            observe(TurnStreamEvent.Ready);writes++;this.request=request;observe(TurnStreamEvent.Dispatched)
            observe(TurnStreamEvent.Message(id,message(analysis,true)));release.await();saved=true
            observe(TurnStreamEvent.Message(id,message(newReply)));return TurnStreamEnd(true,"done")
        }
    }
    private fun ready(matcher:SemanticsMatcher)=compose.waitUntil(8_000){compose.onAllNodes(matcher and isEnabled()).fetchSemanticsNodes().isNotEmpty()}
    private fun show(feed:Feed){
        runBlocking{ComposerDraftStore(context,"$database.composer").apply{
            val address=ComposerAddress(feed.account,id,reply);choose(address,ComposerModelChoice("draft-model","Draft model","extended","Extended"))
            stageLibraryFile(address,ProviderLibraryFile("synthetic-library","file-fixture","Keep staged file.txt","text/plain"))
        }}
        compose.setContent{
            val jobs=rememberCoroutineScope();workspace=remember{NativeWorkspaceState(feed,jobs)}
            LaunchedEffect(Unit){workspace.refresh()}
            ChudTheme(){NativeWorkspaceScreen(workspace,BranchDraftStore(context,database),{},{error("Unexpected browser")},
                composerStore=remember{ComposerDraftStore(context,"$database.composer")},turnDatabase="$database.turns")}
        }
        ready(hasText("Native Retry fixture") and hasAnyAncestor(hasTestTag("workspace_landing")))
        compose.onNode(hasText("Native Retry fixture") and hasAnyAncestor(hasTestTag("workspace_landing"))).performClick()
        if (!feed.successful) ready(hasContentDescription("Retry reply"))
        ready(hasTestTag("reply_composer"))
    }
    @Test fun aSuccessfulReplyOffersNoRetryAndTheNormalComposerCanSend() {
        val feed=Feed().apply { successful=true };show(feed)
        compose.onAllNodesWithContentDescription("Retry reply").assertCountEquals(0)
        compose.onNodeWithTag("reply_composer").performTextInput("A normal follow-up")
        compose.onNodeWithContentDescription("Send message").assertIsEnabled()
        compose.onAllNodesWithContentDescription("Save draft").assertCountEquals(0)
        assertEquals(0,feed.writes)
    }
    @Test fun directRetryStreamsThinkingThenOneNewReplyAndPreservesIndependentTextCursorModelAndFiles(){
        val feed=Feed();show(feed)
        compose.onNodeWithTag("reply_composer").performTextInput("Keep my independent draft")
        compose.onNodeWithTag("reply_composer").performTextInputSelection(TextRange(5,5));hideKeyboard()
        compose.onNodeWithContentDescription("Retry reply").performClick()
        compose.waitUntil(10_000){compose.onAllNodesWithText("Thinking").fetchSemanticsNodes().isNotEmpty()}
        assertEquals(1,feed.writes)
        compose.onAllNodesWithText("Hidden reasoning").assertCountEquals(0)
        compose.onAllNodesWithText("Original reply").assertCountEquals(0)
        compose.onAllNodesWithContentDescription("Retry reply").assertCountEquals(0)
        capture("retry-thinking")
        compose.runOnIdle{feed.release.complete(Unit)}
        compose.waitUntil(10_000){compose.onAllNodesWithText("Regenerated reply").fetchSemanticsNodes().isNotEmpty()}
        compose.onNodeWithTag("reply_composer").assertTextContains("Keep my independent draft")
        assertEquals(TextRange(5,5),compose.onNodeWithTag("reply_composer").fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange])
        assertEquals(1,feed.writes);assertEquals("original-model",feed.request?.configuration?.model);assertEquals("",feed.request?.text)
        val stored=runBlocking{ComposerDraftStore(context,"$database.composer").read(ComposerAddress(feed.account,id,reply))}
        assertEquals("draft-model",stored.choice?.model);assertEquals("Keep staged file.txt",stored.attachments.single().name)
        // Streamed text can appear before independent graph verification publishes the new head.
        compose.waitUntil(10_000){compose.runOnUiThread{workspace.thread?.hasNode(reply)==true&&workspace.thread?.selectedHead==newReply}}
        compose.onAllNodesWithContentDescription("Retry reply").assertCountEquals(0)
        capture("retry-complete")
    }
    @Test fun unknownResultNeedsActualAnswerReviewAndCannotSendAgainImplicitly(){
        val feed=object:Feed(){override suspend fun regenerate(request:TurnRequest,observe:suspend(TurnStreamEvent)->Unit):TurnStreamEnd{
            observe(TurnStreamEvent.Ready);writes++;saved=true;return TurnStreamEnd(true,"error")
        }}
        show(feed);compose.onNodeWithContentDescription("Retry reply").performClick();ready(hasContentDescription("Open activity"));compose.onNodeWithContentDescription("Open activity").performClick();ready(hasText("Check new answer"))
        compose.onAllNodesWithText("Keep current answers").assertCountEquals(0)
        compose.onNodeWithText("Check new answer").performClick();ready(hasText("Review current answers"))
        compose.onAllNodesWithText("Keep current answers").assertCountEquals(0)
        compose.onNodeWithText("Review current answers").performClick();ready(hasText("Keep current answers"))
        compose.onNodeWithText("Regenerated reply").assertExists()
        compose.onNodeWithText("Keep current answers").performClick()
        compose.waitUntil(8_000){compose.onAllNodesWithText("Check new answer").fetchSemanticsNodes().isEmpty()}
        assertEquals(1,feed.writes)
    }
    private fun hideKeyboard(){
        compose.runOnUiThread{compose.activity.window.insetsController?.hide(android.view.WindowInsets.Type.ime())}
        compose.waitUntil(8_000){compose.runOnUiThread{compose.activity.window.decorView.rootWindowInsets?.let{!it.isVisible(android.view.WindowInsets.Type.ime())&&it.getInsets(android.view.WindowInsets.Type.ime()).bottom==0}==true}}
    }
    @kotlin.OptIn(ExperimentalTestApi::class)
    private fun capture(name:String){
        if(InstrumentationRegistry.getArguments().getString("fixture-preview")!="true")return
        hideKeyboard();compose.waitForIdle();File(context.cacheDir,"chud-fixture-$name.png").outputStream().use{
            compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG,100,it)
        }
    }
    @After fun clean(){
        listOf(database,"$database.turns","$database.turns.steering","$database.turns.regenerations").forEach(context::deleteDatabase)
        listOf("$database.composer","$database.turns.sources","$database.turns.projects").forEach{File(context.noBackupFilesDir,it).deleteRecursively()}
    }
}
