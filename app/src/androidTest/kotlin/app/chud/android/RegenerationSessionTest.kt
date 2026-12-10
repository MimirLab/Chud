package app.chud.android

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.chud.core.*
import app.chud.core.provider.*
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class RegenerationSessionTest {
    private val context=ApplicationProvider.getApplicationContext<Context>()
    private val id="00000000-0000-0000-0000-000000000001"
    private val prompt="00000000-0000-0000-0000-000000000002"
    private val reply="00000000-0000-0000-0000-000000000003"
    private val analysis="00000000-0000-0000-0000-000000000004"
    private val final="00000000-0000-0000-0000-000000000005"
    private open inner class Feed(val work:Boolean=false):ProjectFixtureFeed() {
        var writes=0;var starts=0;var changed=false;var saved=false;var stopped=0;var request:TurnRequest?=null;var mergeFinal=false
        val model=ProviderModel("original-model","Original model",null,listOf(ProviderThinkingEffort("extended","Extended",null)),"extended",work)
        override suspend fun models(scope:String)=listOf(model,model.copy(id="draft-model",title="Draft model"))
        override suspend fun thread(id:String,scope:String):ProviderThread {
            val extra=if(saved) """, "$analysis":{"parent":"$prompt","message":{"id":"$analysis","author":{"role":"assistant"},"channel":"analysis","content":"Hidden reasoning"}},
              "$final":{"parent":"$analysis","message":{"id":"$final","author":{"role":"assistant"},"content":"Regenerated answer","status":"finished_successfully","end_turn":true,"metadata":{"model_slug":"original-model","thinking_effort":"extended"}}}""" else ""
            val wire= """{"scope":"$account","payload":{"conversation_id":"$id","title":"Retry fixture","conversation_origin":${if(work) "\"tpp\"" else "null"},"current_node":"${if(saved) final else reply}","mapping":{
              "root":{"parent":null},"$prompt":{"parent":"root","message":{"id":"$prompt","author":{"role":"user"},"content":{"content_type":"text","parts":["${if(changed) "Changed prompt" else "Original prompt"}"]},"metadata":{"attachments":[{"id":"original-file","name":"Original.txt"}]}}},
              "$reply":{"parent":"$prompt","message":{"id":"$reply","author":{"role":"assistant"},"content":"Original answer","end_turn":true,"status":"finished_successfully","metadata":{"model_slug":"original-model","thinking_effort":"extended"}}}$extra}}}"""
            val parsed=org.json.JSONObject(wire)
            if(saved&&mergeFinal){val map=parsed.getJSONObject("payload").getJSONObject("mapping");map.remove(analysis);map.getJSONObject(final).put("parent",prompt)}
            return ProviderResponse.parse(parsed.toString()).thread(id)
        }
        fun event(message:String,hidden:Boolean=false)=ProviderResponse.parse("""{"scope":"$account","payload":{"message":{"id":"$message","author":{"role":"assistant"},"channel":"${if(hidden) "analysis" else "final"}","content":"${if(hidden) "Hidden reasoning" else "Regenerated answer"}","status":"${if(hidden) "in_progress" else "finished_successfully"}","end_turn":${!hidden}}}}""").streamMessage()
        override suspend fun regenerate(request:TurnRequest,observe:suspend(TurnStreamEvent)->Unit):TurnStreamEnd {
            starts++;observe(TurnStreamEvent.Ready);writes++;this.request=request;observe(TurnStreamEvent.Dispatched)
            observe(TurnStreamEvent.Message(id,event(reply))) // A historical echo must never become the receipt.
            observe(TurnStreamEvent.Message(id,event(analysis,true)));saved=true
            observe(TurnStreamEvent.Message(id,event(final)));return TurnStreamEnd(true,"done")
        }
        override fun stopRegeneration(){stopped++}
    }
    private suspend fun until(test:()->Boolean)=withTimeout(8_000){while(!test())delay(5)}
    private fun run(test:suspend CoroutineScope.(String)->Unit)=runBlocking {withContext(Dispatchers.Main){
        val name="retry-session-fixture-${UUID.randomUUID()}";val jobs=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
        try{jobs.test(name)}finally{jobs.cancel();context.deleteDatabase(name);File(context.noBackupFilesDir,"$name.composer").deleteRecursively()}
    }}
    private suspend fun CoroutineScope.open(feed:Feed,name:String):Triple<NativeWorkspaceState,RegenerationSession,RegenerationTarget>{
        val workspace=NativeWorkspaceState(feed,this);workspace.refresh();until{workspace.accountScope!=null}
        workspace.open(ProviderConversation(id,"Retry fixture"));until{workspace.thread!=null}
        val session=RegenerationSession(context,workspace,this,name);session.bind(feed.account,workspace.workspaceGeneration);until{!session.busy};session.view(id,reply)
        return Triple(workspace,session,requireNotNull(workspace.thread?.regenerationTarget(reply)))
    }
    @Test fun chatAndWorkRetryReuseOriginalGenerationAndKeepDraftControlsAndOriginalAnswer()=run{name->
        for(work in listOf(false,true)){
            val feed=Feed(work);val(workspace,session,target)=open(feed,name)
            val store=ComposerDraftStore(context,"$name.composer");val address=ComposerAddress(feed.account,id,reply)
            val draft=ComposerModelChoice("draft-model","Draft model");store.choose(address,draft)
            store.stageLibraryFile(address,ProviderLibraryFile("synthetic-library","file-fixture","Keep this file.txt","text/plain"))
            session.retry(target,draft);until{!session.busy}
            assertEquals(1,feed.writes);assertNotNull(session.completed);assertNull(session.pending);assertEquals(final,workspace.thread?.selectedHead)
            val request=requireNotNull(feed.request);assertEquals("",request.text);assertEquals(prompt,request.parentMessageId)
            assertEquals("original-model",request.configuration?.model);assertEquals("extended",request.configuration?.effort);assertEquals(work,request.configuration?.workMode)
            assertTrue(request.configuration!!.files.isEmpty());assertEquals(target,request.configuration?.regeneration)
            val disk=SqliteTurnJournal(context,name);try{
                val stored=requireNotNull(disk.dependencyReference(request.scope,request.operationId))
                assertEquals(request,session.completed?.request);assertEquals(analysis,(stored.receipt as? TurnReceipt.Accepted)?.remoteTurnId);assertTrue(stored.finished)
                assertTrue(runCatching{disk.read(request.scope,request.operationId)}.isFailure)
            }finally{disk.close()}
            assertEquals(target.source.prefix,workspace.thread?.branchPrefix(reply));assertEquals(draft,store.read(address).choice);assertEquals("Keep this file.txt",store.read(address).attachments.single().name)
            context.deleteDatabase(name)
            File(context.noBackupFilesDir,"$name.composer").deleteRecursively()
        }
    }
    @Test fun deletingAnEarlierCompletedChatCannotCancelAnotherChatsRetryPreparation()=run{name->
        val other="00000000-0000-4000-8000-000000000080"
        val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
        var hold=false;var cancelled=false
        val feed=object:Feed(){
            override suspend fun thread(id:String,scope:String):ProviderThread {
                if(id==other&&hold){entered.complete(Unit);try{release.await()}catch(error:CancellationException){cancelled=true;throw error}}
                return super.thread(id,scope)
            }
            override suspend fun regenerate(request:TurnRequest,observe:suspend(TurnStreamEvent)->Unit):TurnStreamEnd {
                if(request.configuration?.conversationId!=other)return super.regenerate(request,observe)
                starts++;observe(TurnStreamEvent.Ready);writes++;this.request=request;observe(TurnStreamEvent.Dispatched)
                saved=true;observe(TurnStreamEvent.Message(other,event(final)));return TurnStreamEnd(true,"done")
            }
        }
        val(workspace,session,target)=open(feed,name)
        session.retry(target,null);until{!session.busy};assertNotNull(session.completed)
        feed.saved=false;workspace.open(ProviderConversation(other,"Another synthetic chat"));until{workspace.thread?.id==other}
        session.view(other,reply);val next=requireNotNull(workspace.thread?.regenerationTarget(reply));hold=true
        session.retry(next,null);entered.await();session.conversationDeleted(feed.account,id)
        assertFalse("Deleting the earlier chat must not cancel another chat's preparation",cancelled)
        hold=false;release.complete(Unit);until{!session.busy}
        assertEquals(2,feed.writes);assertEquals(other,session.completed?.request?.configuration?.conversationId)
    }
    @Test fun aSourceChangedAtReadyNeverClaimsOrDispatches()=run{name->
        val feed=object:Feed(){override suspend fun regenerate(request:TurnRequest,observe:suspend(TurnStreamEvent)->Unit):TurnStreamEnd{changed=true;return super.regenerate(request,observe)}}
        val(workspace,session,target)=open(feed,name);session.retry(target,null);until{!session.busy}
        assertEquals(0,feed.writes);assertEquals(TurnState.READY,session.pending?.state);assertEquals(reply,workspace.thread?.selectedHead)
        session.cancelReady();until{!session.busy};assertNull(session.pending)
    }
    @Test fun writingPatchesUpdateTheRetryPreviewWithoutAddingResponseReceipts()=run{name->
        val captured=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
        val feed=object:Feed(){override suspend fun regenerate(request:TurnRequest,observe:suspend(TurnStreamEvent)->Unit):TurnStreamEnd{
            val result=super.regenerate(request,observe)
            fun patch(message:String)=requireNotNull(ProviderResponse.parse("""{"scope":"$account","payload":{"patch":{"type":"writing_blocks_metadata_patch","message_id":"$message","writing_blocks":{"doc":{"index":0,"content":"Updated retry document"}}}}}""").writingBlockPatch())
            observe(TurnStreamEvent.Writing(id,listOf(patch(final),patch("unobserved-message"))))
            captured.complete(Unit);release.await();return result
        }}
        val(_,session,target)=open(feed,name)
        try{
            session.retry(target,null);withTimeout(5_000){captured.await()}
            assertEquals("Updated retry document",session.messages.flatMap{it.blocks}.flatMap{it.documents}.single().content)
            assertFalse(session.messages.any{it.sourceMessageId=="unobserved-message"})
            val request=requireNotNull(feed.request)
            SqliteTurnJournal(context,name).use{disk->
                assertEquals(listOf(analysis,final),disk.observedRegenerationMessages(request))
                assertEquals(analysis,(disk.read(request.scope,request.operationId).receipt as? TurnReceipt.Accepted)?.remoteTurnId)
            }
            release.complete(Unit);until{!session.busy};assertNotNull(session.completed);assertEquals(1,feed.writes)
        }finally{release.complete(Unit)}
    }
    @Test fun knownStreamIdentitySurvivesRestartAndReconcilesWithoutAnotherVariant()=run{name->
        val feed=object:Feed(){override suspend fun regenerate(request:TurnRequest,observe:suspend(TurnStreamEvent)->Unit):TurnStreamEnd{
            super.regenerate(request,observe);throw ProviderReadFailure(0)
        }}
        val(workspace,session,target)=open(feed,name);session.retry(target,null);until{!session.busy}
        assertEquals(TurnState.ACKNOWLEDGED,session.pending?.state);assertEquals(1,feed.writes)
        val restored=RegenerationSession(context,workspace,this,name);restored.bind(feed.account,workspace.workspaceGeneration);until{!restored.busy};restored.view(id,reply)
        assertFalse("A completed saved retry must not keep ordinary Send occupied after restore", restored.occupied)
        assertNull(restored.pending);assertEquals(final,restored.completedHead);assertEquals(1,feed.writes)
    }
    @Test fun aNewAnswerWithoutItsCapturedIdentityCannotBeAttributedAfterRestart()=run{name->
        val feed=object:Feed(){override suspend fun regenerate(request:TurnRequest,observe:suspend(TurnStreamEvent)->Unit):TurnStreamEnd{
            starts++;observe(TurnStreamEvent.Ready);writes++;saved=true;return TurnStreamEnd(true,"error")
        }}
        val(workspace,session,target)=open(feed,name);session.retry(target,null);until{!session.busy}
        assertEquals(TurnState.ACCEPTANCE_UNKNOWN,session.pending?.state)
        val restored=RegenerationSession(context,workspace,this,name);restored.bind(feed.account,workspace.workspaceGeneration);until{!restored.busy};restored.view(id,reply)
        restored.check();until{!restored.busy};assertFalse(restored.checked);assertNull(restored.completed);assertEquals(TurnState.ACCEPTANCE_UNKNOWN,restored.pending?.state)
        restored.retry(target,null);assertEquals(1,feed.writes)
        restored.review();until{!restored.busy};assertTrue(restored.checked);assertEquals(final,workspace.thread?.selectedHead)
        restored.reviewCurrent();until{!restored.busy};assertNull(restored.pending);assertEquals(1,feed.writes)
    }
    @Test fun leavingTheReaderBeforeReadyCannotGrantPermission()=run{name->
        val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
        val feed=object:Feed(){override suspend fun regenerate(request:TurnRequest,observe:suspend(TurnStreamEvent)->Unit):TurnStreamEnd{entered.complete(Unit);release.await();return super.regenerate(request,observe)}}
        val(workspace,session,target)=open(feed,name);session.retry(target,null);entered.await();workspace.home();session.view(null,null);release.complete(Unit);until{!session.busy}
        assertEquals(0,feed.writes);assertEquals(TurnState.READY,session.pending?.state)
    }
    @Test fun completionAfterNavigationPersistsWithoutTakingOverTheNewReader()=run{name->
        val captured=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
        val feed=object:Feed(){override suspend fun regenerate(request:TurnRequest,observe:suspend(TurnStreamEvent)->Unit):TurnStreamEnd{
            val result=super.regenerate(request,observe);captured.complete(Unit);release.await();return result
        }}
        val(workspace,session,target)=open(feed,name);session.retry(target,null);captured.await();workspace.home();session.view(null,null);release.complete(Unit);until{!session.busy}
        assertNotNull(session.completed);assertFalse(session.published);assertNull(workspace.selected);assertEquals(1,feed.writes)
    }
    @Test fun stopUsesItsOwnTransportAndNeverTheOrdinaryComposer()=run{name->
        val captured=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
        val feed=object:Feed(){override suspend fun regenerate(request:TurnRequest,observe:suspend(TurnStreamEvent)->Unit):TurnStreamEnd{
            val result=super.regenerate(request,observe);captured.complete(Unit);release.await();return result
        }}
        val(_,session,target)=open(feed,name);session.retry(target,null);captured.await();session.stop();assertEquals(1,feed.stopped);release.complete(Unit);until{!session.busy};assertEquals(1,feed.writes)
    }
    @Test fun retiredThinkingFragmentStillRecoversFromItsPersistedFinalIdentityWithoutReplacingTheReceipt()=run{name->
        val feed=object:Feed(){override suspend fun regenerate(request:TurnRequest,observe:suspend(TurnStreamEvent)->Unit):TurnStreamEnd{
            mergeFinal=true;super.regenerate(request,observe);throw ProviderReadFailure(0)
        }}
        val(workspace,session,target)=open(feed,name);session.retry(target,null);until{!session.busy}
        val request=requireNotNull(feed.request);val disk=SqliteTurnJournal(context,name)
        try{
            assertEquals(listOf(analysis,final),disk.observedRegenerationMessages(request))
            assertEquals(analysis,(disk.read(request.scope,request.operationId).receipt as? TurnReceipt.Accepted)?.remoteTurnId)
            assertFalse(feed.thread(id,feed.account).hasNode(analysis))
        }finally{disk.close()}
        val restored=RegenerationSession(context,workspace,this,name);restored.bind(feed.account,workspace.workspaceGeneration);until{!restored.busy};restored.view(id,reply)
        restored.check();until{!restored.busy};assertEquals(final,restored.completedHead);assertNull(restored.pending);assertEquals(1,feed.writes)
    }
    @Test fun versionSixUpgradeKeepsTheFrozenRetryAndItsOriginalReceiptWhileAddingEncryptedObservations()=run{name->
        val feed=Feed();val(_,session,target)=open(feed,name)
        val scope=TurnScope(ConversationKey(feed.account,feed.account,id),1)
        val request=TurnRequest(UUID.randomUUID().toString(),scope,prompt,"",TurnConfiguration("original-model","extended",false,id,regeneration=target))
        SqliteTurnJournal(context,name).use{disk->disk.activate(scope);disk.stage(request);disk.claim(scope,request.operationId)
            disk.settle(TurnReceipt.Accepted(request.operationId,scope,prompt,analysis))
            disk.writableDatabase.execSQL("ALTER TABLE pending_turn DROP COLUMN response_ids");disk.writableDatabase.version=6
        }
        SqliteTurnJournal(context,name).use{disk->
            assertEquals(8,disk.writableDatabase.version);assertEquals(request,disk.read(scope,request.operationId).request)
            assertEquals(listOf(analysis),disk.observedRegenerationMessages(request))
            disk.observeRegeneration(request,final);assertEquals(listOf(analysis,final),disk.observedRegenerationMessages(request))
            val bytes=disk.readableDatabase.rawQuery("SELECT response_ids FROM pending_turn",null).use{it.moveToFirst();it.getBlob(0)}
            assertFalse(bytes.toString(Charsets.ISO_8859_1).contains(final))
            val other=request.copy(operationId=UUID.randomUUID().toString());disk.stage(other);disk.claim(scope,other.operationId)
            disk.writableDatabase.update("pending_turn",android.content.ContentValues().apply{put("response_ids",bytes)},"operation_id=?",arrayOf(other.operationId))
            assertTrue(runCatching{disk.observedRegenerationMessages(other)}.isFailure)
            assertEquals(analysis,(disk.read(scope,request.operationId).receipt as? TurnReceipt.Accepted)?.remoteTurnId)
        }
    }

}
