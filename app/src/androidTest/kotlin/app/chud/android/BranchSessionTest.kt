package app.chud.android

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.compose.foundation.text.input.TextFieldState
import app.chud.core.*
import app.chud.core.provider.*
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class BranchSessionTest {
    private val context=ApplicationProvider.getApplicationContext<Context>()
    private val origin="00000000-0000-0000-0000-000000000001"
    private val created="00000000-0000-0000-0000-000000000002"
    private val point="00000000-0000-0000-0000-000000000003"
    private val answer="00000000-0000-0000-0000-000000000004"
    private val model=ProviderModel("synthetic-model","Synthetic model",null)
    private open inner class Feed : ProjectFixtureFeed() {
        var saved:TurnRequest?=null; var writes=0; var changed=false
        override suspend fun models(scope:String)=listOf(model)
        override suspend fun thread(id:String,scope:String):ProviderThread {
            val extra=if(id==created) requireNotNull(saved).let { ",\"${it.operationId}\":{\"parent\":\"$point\",\"message\":{\"id\":\"${it.operationId}\",\"author\":{\"role\":\"user\"},\"content\":\"${it.text}\"}},\"$answer\":{\"parent\":\"${it.operationId}\",\"message\":{\"id\":\"$answer\",\"author\":{\"role\":\"assistant\"},\"content\":\"New answer\",\"status\":\"finished_successfully\",\"end_turn\":true}}" } else ""
            return ProviderResponse.parse("""{"scope":"$account","payload":{"conversation_id":"$id","title":"Synthetic branch","current_node":"${if(id==created) answer else point}","mapping":{
              "root":{"parent":null},"prompt":{"parent":"root","message":{"id":"input-source","author":{"role":"user"},"content":"${if(changed) "Changed prompt" else "Original prompt"}"}},
              "$point":{"parent":"prompt","message":{"id":"$point","author":{"role":"assistant"},"content":"Original answer","status":"finished_successfully","end_turn":true}}$extra}}}""").thread(id)
        }
        override suspend fun submit(request:TurnRequest,observe:suspend(TurnStreamEvent)->Unit):TurnStreamEnd {
            observe(TurnStreamEvent.Ready); writes++; saved=request; observe(TurnStreamEvent.Dispatched); observe(TurnStreamEvent.Input(created)); return TurnStreamEnd(true,"done")
        }
    }
    private suspend fun until(test:()->Boolean)=withTimeout(8_000){while(!test())delay(5)}
    private fun run(test:suspend CoroutineScope.(String)->Unit)=runBlocking {withContext(Dispatchers.Main){
        val name="branch-session-fixture-${UUID.randomUUID()}";val jobs=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
        try{jobs.test(name)}finally{jobs.cancel();context.deleteDatabase(name);File(context.noBackupFilesDir,"$name.composer").deleteRecursively()}
    }}
    private suspend fun CoroutineScope.open(feed:Feed,name:String):Triple<NativeWorkspaceState,BranchSession,ComposerSession>{
        val workspace=NativeWorkspaceState(feed,this);workspace.refresh();until{workspace.accountScope!=null}
        workspace.open(ProviderConversation(origin,"Original chat"));until{workspace.thread!=null}
        val composer=ComposerSession(ComposerDraftStore(context,"$name.composer"))
        val session=BranchSession(workspace,this);session.bind(feed.account,workspace.workspaceGeneration,composer);session.view(origin,point)
        return Triple(workspace,session,composer)
    }
    @Test fun preparationHasNoProviderMutationAndOnlyFirstSendCreatesASeparateVerifiedConversation()=run{name->
        val feed=Feed();val(workspace,branches,composer)=open(feed,name)
        val target=requireNotNull(workspace.thread?.branchTarget(point));val choice=ComposerModelChoice(model.id,model.title)
        val store=ComposerDraftStore(context,"$name.composer");val old=ComposerAddress(feed.account,origin,point)
        store.choose(old,choice);store.stageLibraryFile(old,ProviderLibraryFile("synthetic-library","file-fixture","Keep me.txt","text/plain"))
        branches.create(target,choice);until{!branches.busy};val draft=requireNotNull(branches.draft)
        assertEquals(0,feed.writes);assertEquals(draft.id,workspace.selected?.id);assertTrue(workspace.conversations.none{it.id==draft.id})
        val entry=composer.entry(ComposerAddress(feed.account,draft.id,point));assertTrue(entry.files.isEmpty());assertEquals(choice,entry.choice)
        val turns=NativeTurnSession(context,workspace,this,name)
        turns.send(entry,TextFieldState("Synthetic branch prompt"),composer);until{!turns.running}
        assertEquals(1,feed.writes);assertNotNull(turns.completed);assertEquals(created,workspace.selected?.id)
        val request=requireNotNull(feed.saved);assertNull(request.configuration?.conversationId);assertEquals(target,request.configuration?.branchTarget)
        assertEquals(draft.id,request.scope.conversation.conversation);assertEquals(point,request.parentMessageId)
        val disk=SqliteTurnJournal(context,name);try{assertEquals(request,disk.read(request.scope,request.operationId).request)}finally{disk.close()}
        workspace.back();until{workspace.thread?.id==origin};assertEquals("Keep me.txt",store.read(old).attachments.single().name)
    }
    @Test fun aChangedSourceBeforeReadyPreventsDispatchAndRetainsTheExactOutboxRequest()=run{name->
        val feed=object:Feed(){override suspend fun submit(request:TurnRequest,observe:suspend(TurnStreamEvent)->Unit):TurnStreamEnd{
            changed=true;return super.submit(request,observe)
        }}
        val(workspace,branches,composer)=open(feed,name);branches.create(requireNotNull(workspace.thread?.branchTarget(point)),ComposerModelChoice(model.id,model.title));until{!branches.busy}
        val draft=requireNotNull(branches.draft);val entry=composer.entry(ComposerAddress(feed.account,draft.id,point));val turns=NativeTurnSession(context,workspace,this,name)
        turns.send(entry,TextFieldState("Keep this unsent prompt"),composer);until{!turns.running}
        assertEquals(0,feed.writes);assertEquals(TurnState.READY,turns.pending?.state);assertEquals(draft.target,turns.pending?.request?.configuration?.branchTarget)
    }
    @Test fun preparationFailureLeavesTheOriginalReaderAndDoesNotAllocateAChat()=run{name->
        val feed=Feed();val(workspace,branches,_)=open(feed,name);val target=requireNotNull(workspace.thread?.branchTarget(point))
        feed.changed=true;branches.create(target,null);until{!branches.busy}
        assertNull(branches.draft);assertEquals(origin,workspace.selected?.id);assertNotNull(branches.error);assertEquals(0,feed.writes)
    }
}
