package app.chud.android

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.chud.core.*
import app.chud.core.provider.*
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

internal open class ShareFixtureFeed:ProjectFixtureFeed(){
    val conversation="00000000-0000-0000-0000-000000000001"
    val conversationShare="00000000-0000-0000-0000-000000000002"
    val post="post_fixture_native"
    var writes=0;var starts=0;var changed=false;var promptChanged=false;var snapshotFails=false;var missingLink=false;var wrongSnapshot=false;var workspaceOnly=false
    var last:ReplyShareIntent?=null
    override suspend fun list(offset:Int,scope:String?)=ProviderConversationPage(account,listOf(ProviderConversation(conversation,"Native Share fixture")),null)
    override suspend fun models(scope:String)=listOf(ProviderModel("fixture-model","Fixture model",null))
    override suspend fun thread(id:String,scope:String)=ProviderResponse.parse("""{"scope":"$account","payload":{"conversation_id":"$id","title":"Native Share fixture","current_node":"final-node","mapping":{
      "root":{"parent":null},"question":{"parent":"root","message":{"id":"question-provider","author":{"role":"user"},"content":"${if(promptChanged)"Changed question"else"Original question"}"}},
      "thinking":{"parent":"question","message":{"id":"hidden-provider","author":{"role":"assistant"},"channel":"analysis","content":"Hidden reasoning"}},
      "final-node":{"parent":"thinking","message":{"id":"final-provider","author":{"role":"assistant"},"content":"${if(changed)"Changed answer"else"Original answer"}","status":"finished_successfully","end_turn":true}}
    }}}""").thread(id)
    override suspend fun shareAudience(scope:String)=if(workspaceOnly)ShareAudience.WORKSPACE else ShareAudience.PUBLIC
    override suspend fun createReplyShare(intent:ReplyShareIntent,grant:suspend()->Boolean):ReplyShareResult {
        starts++;if(!grant())throw ProviderReadFailure(409);writes++;last=intent;missingLink=false
        return ReplyShareResult(ReplyShareReceipt(if(intent.kind==ReplyShareKind.REPLY)post else conversationShare,intent.kind),false,true)
    }
    override suspend fun sharedPost(id:String,scope:String):ProviderThread {
        if(missingLink)throw ProviderReadFailure(404)
        if(snapshotFails)throw IOException("Synthetic failed readback")
        return ProviderResponse.parse("""{"scope":"$account","payload":{"conversation_id":"$id","shared_post":"$id","post_audience":"${if(workspaceOnly)"workspace"else"public"}","current_node":"reply","mapping":{
          "root":{"parent":null},"reply":{"parent":"root","message":{"id":"final-provider","author":{"role":"assistant"},"content":"${if(wrongSnapshot)"Other answer"else"Original answer"}","status":"finished_successfully","end_turn":true}}
        }}}""").sharedPostThread(id)
    }
    override suspend fun ownedShareIds(scope:String,kind:ReplyShareKind)=if(missingLink)emptySet()else setOf(if(kind==ReplyShareKind.REPLY)post else conversationShare)
    override suspend fun sharedThread(id:String,scope:String)=thread(conversation,scope).copy(id=id,sharePublic=true,shareVisible=true)
    override suspend fun sharedLinks(scope:String,offset:Int)=ProviderSharedLinkPage(listOf(ProviderSharedLink(conversationShare,"Synthetic shared conversation",null,workspaceOnly)),null)
}
class ReplyShareSessionTest {
    private val context=ApplicationProvider.getApplicationContext<Context>()
    private suspend fun until(check:()->Boolean)=withTimeout(8_000){while(!check())delay(5)}
    private fun run(test:suspend CoroutineScope.(String)->Unit)=runBlocking{withContext(Dispatchers.Main){
        val name="share-session-fixture-${UUID.randomUUID()}";val jobs=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
        try{jobs.test(name)}finally{jobs.cancel();File(context.noBackupFilesDir,name).deleteRecursively()}
    }}
    private suspend fun CoroutineScope.open(feed:ShareFixtureFeed,name:String):Pair<NativeWorkspaceState,ReplyShareSession>{
        val workspace=NativeWorkspaceState(feed,this);workspace.refresh();until{workspace.accountScope!=null}
        workspace.open(ProviderConversation(feed.conversation,"Native Share fixture"));until{workspace.thread!=null}
        val session=ReplyShareSession(workspace,this,ReplyShareJournal(context,name));session.bind(feed.account,workspace.workspaceGeneration);until{!session.busy}
        session.view(feed.conversation,"final-node");session.open(requireNotNull(workspace.thread?.branchTarget("final-node")));until{!session.busy}
        return workspace to session
    }
    @Test fun bothScopesAndAudiencesRequireExplicitCreationAndIndependentSnapshotProof()=run{name->
        for(workspaceOnly in listOf(false,true))for(kind in ReplyShareKind.entries){
            val feed=ShareFixtureFeed().apply{this.workspaceOnly=workspaceOnly};val(_,session)=open(feed,name)
            session.choose(kind);until{!session.busy};assertEquals(0,feed.writes);assertNull(session.verified)
            session.create();until{!session.busy};assertEquals(1,feed.writes);assertNotNull(session.usableLink())
            assertEquals(if(workspaceOnly)ShareAudience.WORKSPACE else ShareAudience.PUBLIC,session.verified?.audience)
            assertEquals(ReplySharePhase.CONFIRMED,session.pending?.phase);assertEquals("final-provider",feed.last?.target?.source?.reply?.message)
            assertEquals(listOf("final-provider"),feed.last?.target?.messages?.map{it.message})
            File(context.noBackupFilesDir,name).deleteRecursively()
        }
    }
    @Test fun aKnownReceiptSurvivesReopeningAndOnlyReadsUntilItsSnapshotMatches()=run{name->
        val feed=ShareFixtureFeed().apply{snapshotFails=true};val(workspace,session)=open(feed,name)
        session.create();until{!session.busy};assertEquals(ReplySharePhase.UNKNOWN,session.pending?.phase);assertNotNull(session.pending?.receipt)
        val restored=ReplyShareSession(workspace,this,ReplyShareJournal(context,name));restored.bind(feed.account,workspace.workspaceGeneration);until{!restored.busy}
        assertEquals(1,feed.writes);feed.snapshotFails=false;restored.reopen();until{!restored.busy}
        assertNotNull(restored.usableLink());assertEquals(1,feed.writes)
    }
    @Test fun aLostCreationResultCannotGuessALinkOrAutomaticallyCreateAnother()=run{name->
        val feed=object:ShareFixtureFeed(){override suspend fun createReplyShare(intent:ReplyShareIntent,grant:suspend()->Boolean):ReplyShareResult{
            starts++;if(!grant())throw ProviderReadFailure(409);writes++;throw IOException("Synthetic lost create")
        }}
        val(workspace,session)=open(feed,name);session.create();until{!session.busy}
        assertEquals(ReplySharePhase.UNKNOWN,session.pending?.phase);assertNull(session.pending?.receipt)
        val restored=ReplyShareSession(workspace,this,ReplyShareJournal(context,name));restored.bind(feed.account,workspace.workspaceGeneration);until{!restored.busy}
        restored.reopen();until{!restored.busy};restored.check();until{!restored.busy};restored.create();assertEquals(1,feed.writes);assertNull(restored.verified)
        restored.reviewOriginal();until{!restored.busy};assertTrue(restored.reviewed);restored.leaveUnconfirmed();until{!restored.busy}
        assertNull(restored.pending);assertEquals(ReplySharePhase.REVIEWED,ReplyShareJournal(context,name).read(feed.account)?.phase)
    }
    @Test fun aChangedEarlierContextAtReadyCannotClaimOrPublish()=run{name->
        val feed=object:ShareFixtureFeed(){override suspend fun createReplyShare(intent:ReplyShareIntent,grant:suspend()->Boolean):ReplyShareResult{
            promptChanged=true;return super.createReplyShare(intent,grant)
        }}
        val(_,session)=open(feed,name);session.create();until{!session.busy}
        assertEquals(0,feed.writes);assertEquals(ReplySharePhase.READY,session.pending?.phase)
        session.cancelReady();until{!session.busy};assertFalse(session.unresolved)
    }
    @Test fun unrelatedSharedContentNeverEnablesCopyOrDistribution()=run{name->
        val feed=ShareFixtureFeed().apply{wrongSnapshot=true};val(_,session)=open(feed,name);session.create();until{!session.busy}
        assertEquals(1,feed.writes);assertNull(session.usableLink());assertEquals(ReplySharePhase.UNKNOWN,session.pending?.phase)
        session.check();until{!session.busy};assertEquals(1,feed.writes);assertNull(session.verified)
    }
    @Test fun returningToAnArchivedKnownReplyReusesItsVerifiedIdentityWithoutAnotherPost()=run{name->
        val feed=ShareFixtureFeed();val(workspace,session)=open(feed,name);session.create();until{!session.busy};val first=session.pending?.intent?.operation
        session.choose(ReplyShareKind.CONVERSATION);until{!session.busy};session.create();until{!session.busy};assertEquals(2,feed.writes)
        session.choose(ReplyShareKind.REPLY);until{!session.busy};assertNotNull(session.verified);assertEquals(first,session.pending?.intent?.operation);assertEquals(2,feed.writes)
        session.close();session.open(requireNotNull(workspace.thread?.branchTarget("final-node")));until{!session.busy};assertEquals(2,feed.writes)
    }
    @Test fun aPreviouslyConfirmedMissingLinkNeedsAnExplicitNewCreationWhileUnknownMissingResultsNeverDo()=run{name->
        val feed=ShareFixtureFeed();val(workspace,session)=open(feed,name);session.create();until{!session.busy};assertNotNull(session.verified)
        feed.missingLink=true;session.close();session.open(requireNotNull(workspace.thread?.branchTarget("final-node")));until{!session.busy}
        assertEquals(ReplySharePhase.UNAVAILABLE,session.pending?.phase);assertTrue(session.canCreate);assertEquals(1,feed.writes)
        session.create();until{!session.busy};assertNotNull(session.verified);assertEquals(2,feed.writes)
        File(context.noBackupFilesDir,name).deleteRecursively()
        val missing=ShareFixtureFeed().apply{snapshotFails=true};val(_,unknown)=open(missing,name);unknown.create();until{!unknown.busy}
        missing.snapshotFails=false;missing.missingLink=true;unknown.check();until{!unknown.busy}
        assertEquals(ReplySharePhase.UNKNOWN,unknown.pending?.phase);assertFalse(unknown.canCreate);assertEquals(1,missing.writes)
    }
    @Test fun closingThePreviewBeforePermissionWithholdsPublication()=run{name->
        val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
        val feed=object:ShareFixtureFeed(){override suspend fun createReplyShare(intent:ReplyShareIntent,grant:suspend()->Boolean):ReplyShareResult{
            entered.complete(Unit);release.await();return super.createReplyShare(intent,grant)
        }}
        val(_,session)=open(feed,name);session.create();entered.await();session.close();release.complete(Unit);until{!session.busy}
        assertEquals(0,feed.writes);assertEquals(ReplySharePhase.READY,session.pending?.phase);assertFalse(session.dialog)
    }
    @Test fun departureBeforePermissionPreventsCreationAndDoesNotHijackTheNewView()=run{name->
        val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
        val feed=object:ShareFixtureFeed(){override suspend fun createReplyShare(intent:ReplyShareIntent,grant:suspend()->Boolean):ReplyShareResult{
            entered.complete(Unit);release.await();return super.createReplyShare(intent,grant)
        }}
        val(workspace,session)=open(feed,name);session.create();entered.await();workspace.home();session.view(null,null);release.complete(Unit);until{!session.busy}
        assertEquals(0,feed.writes);assertFalse(session.dialog);assertNull(workspace.selected)
    }
}
