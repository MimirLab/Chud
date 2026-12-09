package app.chud.android

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import app.chud.core.provider.*
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class NativeSubagentTest {
    @get:Rule val compose=createAndroidComposeRule<ComponentActivity>()
    private val prefix="agent-ui-${UUID.randomUUID()}"
    private val base get()=compose.activity
    private val root by lazy{File(base.cacheDir,prefix).apply{mkdirs()}}
    private val storage by lazy{object:ContextWrapper(base){
        override fun getApplicationContext():Context=this
        override fun getCacheDir()=root
        override fun getNoBackupFilesDir()=root
        override fun getSharedPreferences(file:String,mode:Int)=base.getSharedPreferences(prefix,mode)
    }}
    @After fun cleanup(){base.databaseList().filter{it.startsWith(prefix)}.forEach(base::deleteDatabase);base.deleteSharedPreferences(prefix);root.deleteRecursively()}

    @Test fun showsAnIntermediateAgentUpdateBeforeCompletionAndReturnsToTheIndependentDraft() {
        val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
        val feed=object:ProjectFixtureFeed(){var reads=0
            override suspend fun thread(id:String,scope:String)=fixtureAgentGraph(scope)
            override suspend fun subagentTurns(scope:String,target:ProviderSubagentSource):ProviderSubagentSnapshot {
                reads++
                if(reads==1)return ProviderSubagentSnapshot(scope,target,listOf(ProviderSubagentTurn("turn","inProgress",listOf(ProviderSubagentMessage("update","commentary","Visible intermediate agent update")))))
                entered.complete(Unit);release.await()
                return fixtureAgentSnapshot(scope,target,"Visible final agent output")
            }
        }
        val workspace=show(feed)
        compose.onNodeWithText("RAW_HIDDEN_CONTROL_BODY").assertDoesNotExist()
        compose.onNodeWithTag("reply_composer").performTextInput("Independent parent draft")
        openAgent()
        awaitText("Visible intermediate agent update")
        compose.waitUntil(5_000){entered.isCompleted}
        compose.onNodeWithText("Visible intermediate agent update").assertIsDisplayed()
        compose.onNodeWithText("Visible final agent output").assertDoesNotExist()
        compose.runOnUiThread{release.complete(Unit)}
        awaitText("Visible final agent output")
        compose.onNodeWithText("Latest update").assertIsDisplayed()
        compose.onNodeWithTag("subagent_workspace").assertIsDisplayed()
        compose.onNodeWithText("Read the synthetic fixture").assertIsDisplayed()
        compose.onNodeWithText("Finished").assertIsDisplayed()
        compose.onNodeWithText("agent-thread").assertDoesNotExist()
        compose.onNodeWithText("Source details").assertDoesNotExist()
        if(InstrumentationRegistry.getArguments().getString("fixture-preview")=="true"){
            File(base.cacheDir,"chud-fixture-subagent.png").outputStream().use{compose.onNodeWithTag("subagent_workspace").captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG,100,it)}
        }
        compose.onNodeWithContentDescription("Close agent thread").performClick()
        compose.onNodeWithText("Independent parent draft").assertExists()
        compose.runOnUiThread{assertNull(workspace.subagents.target);assertNull(workspace.subagents.snapshot)}
    }

    @Test fun graphSourceRetractionDismissesTheAgentViewWithoutReplacingTheConversation() {
        val feed=object:ProjectFixtureFeed(){var retracted=false
            override suspend fun thread(id:String,scope:String)=fixtureAgentGraph(scope,retracted)
            override suspend fun subagentTurns(scope:String,target:ProviderSubagentSource)=fixtureAgentSnapshot(scope,target)
        }
        val workspace=show(feed)
        openAgent();awaitText("Visible agent output")
        compose.runOnUiThread{feed.retracted=true;workspace.reloadThread()}
        compose.waitUntil(8_000){compose.onAllNodesWithTag("subagent_workspace").fetchSemanticsNodes().isEmpty()}
        compose.onNodeWithText("Synthetic parent answer").assertExists()
        compose.runOnUiThread{assertEquals(fixtureAgentConversation,workspace.thread?.id);assertNull(workspace.subagents.target);assertNull(workspace.subagents.snapshot)}
    }

    private fun openAgent(){
        compose.onNodeWithTag("activity_toggle").performClick()
        compose.onNodeWithText("Spawn agent").performClick()
        compose.onNodeWithContentDescription("Inspect Research activity").performClick()
        compose.onNodeWithText("Open agent thread").performClick()
    }
    private fun show(feed:ProjectFixtureFeed):NativeWorkspaceState {
        lateinit var workspace:NativeWorkspaceState
        compose.setContent{
            val jobs=rememberCoroutineScope();workspace=remember{NativeWorkspaceState(feed,jobs)}
            LaunchedEffect(Unit){workspace.refresh()}
            CompositionLocalProvider(LocalContext provides storage){ChudTheme(){
                NativeWorkspaceScreen(workspace,BranchDraftStore(storage,"$prefix.branches"),{},{error("No external fixture destination")},
                    composerStore=remember{ComposerDraftStore(storage,"$prefix.composer")},turnDatabase="$prefix.turns")
            }}
        }
        compose.waitUntil(8_000){workspace.accountScope!=null}
        compose.runOnUiThread{workspace.open(ProviderConversation(fixtureAgentConversation,"Agent fixture parent"))}
        awaitText("Synthetic parent answer")
        return workspace
    }
    private fun awaitText(value:String){compose.waitUntil(8_000){compose.onAllNodesWithText(value).fetchSemanticsNodes().isNotEmpty()}}
}
