package app.chud.android

import app.chud.core.provider.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

internal val fixtureAgentConversation = "00000000-0000-4000-8000-000000000062"
internal fun fixtureAgentGraph(account: String, retracted: Boolean = false): ProviderThread = ProviderResponse.parse("""{
 "scope":"$account","payload":{"conversation_id":"$fixtureAgentConversation","conversation_origin":"tpp","title":"Agent fixture parent","current_node":"final","mapping":{
 "prompt":{"parent":null,"message":{"id":"input","author":{"role":"user"},"content":"Synthetic parent question"}},
 "spawn":{"parent":"prompt","message":{"id":"spawn-message","author":{"role":"assistant"},"metadata":{"codex_collab_agent_tool_call":{
 "id":"call-1","tool":"spawnAgent","status":"completed","senderThreadId":"root-thread","receiverThreadIds":["agent-thread"],"prompt":"Read the synthetic fixture","agentsStates":{"agent-thread":{"status":"running"}}}}}},
 "agent":{"parent":"spawn","message":{"id":"agent-message","author":{"role":"assistant"},"content":"RAW_HIDDEN_CONTROL_BODY","metadata":{"is_visually_hidden_from_conversation":true
 ${if (retracted) "" else ",\"codex_sub_agent_activity\":{\"id\":\"event-1\",\"agentThreadId\":\"agent-thread\",\"agentPath\":\"/root/research\",\"kind\":\"started\"}"}}}},
 "final":{"parent":"agent","message":{"id":"final-message","author":{"role":"assistant"},"content":"Synthetic parent answer","status":"finished_successfully","end_turn":true}}
 }}}""").thread(fixtureAgentConversation)
internal fun fixtureAgentSource(account: String): ProviderSubagentSource {
    val graph=fixtureAgentGraph(account)
    return requireNotNull(graph.subagentSource(graph.activityGroups().values.flatten().single{it.entry.activity.kind==ActivityKind.AGENT}.entry.activity))
}
internal fun fixtureAgentSnapshot(scope:String,target:ProviderSubagentSource,text:String="Visible agent output",status:String="completed") =
    ProviderSubagentSnapshot(scope,target,listOf(ProviderSubagentTurn("fixture-agent-turn",status,listOf(ProviderSubagentMessage("fixture-output","final_answer",text)))))

class SubagentSessionTest {
    private val account="a".repeat(64)
    @Test fun transientFailureKeepsTheObservationButDeniedSourceClearsIt() = runBlocking<Unit> { withContext(Dispatchers.Main) {
        var failure=0
        val feed=object:ProjectFixtureFeed(){override suspend fun subagentTurns(scope:String,target:ProviderSubagentSource):ProviderSubagentSnapshot {
            if(failure!=0)throw ProviderReadFailure(failure)
            return fixtureAgentSnapshot(scope,target)
        }}
        runSession(feed){session->
            session.open(account,1,fixtureAgentSource(account),"Research");session.refresh();await{!session.refreshing}
            assertNotNull(session.snapshot)
            failure=503;session.refresh();await{!session.refreshing};assertNotNull(session.snapshot);assertNotNull(session.error)
            failure=403;session.refresh();await{!session.refreshing};assertNull(session.snapshot);assertNotNull(session.target)
        }
    }}
    @Test fun wrongWorkspaceCannotPublishAndInvalidatesOnlyItsCurrentVisit() = runBlocking<Unit> { withContext(Dispatchers.Main) {
        val failures=mutableListOf<Int>()
        val feed=object:ProjectFixtureFeed(){override suspend fun subagentTurns(scope:String,target:ProviderSubagentSource)=fixtureAgentSnapshot("b".repeat(64),target)}
        runSession(feed,failures::add){session->
            session.open(account,1,fixtureAgentSource(account),"Research");session.refresh();await{!session.refreshing}
            assertNull(session.snapshot);assertNull(session.target);assertEquals(listOf(409),failures)
        }
    }}
    @Test fun anotherSourceCannotReplaceTheSelectedAgentObservation() = runBlocking<Unit> { withContext(Dispatchers.Main) {
        val feed=object:ProjectFixtureFeed(){override suspend fun subagentTurns(scope:String,target:ProviderSubagentSource)=fixtureAgentSnapshot(scope,target.copy(thread="other-agent"))}
        runSession(feed){session->
            session.open(account,1,fixtureAgentSource(account),"Research");session.refresh();await{!session.refreshing}
            assertNull(session.snapshot);assertNotNull(session.error)
        }
    }}
    @Test fun lateAuthenticationAndViewValidationCannotCloseANewerVisitToTheSameSource() = runBlocking<Unit> { withContext(Dispatchers.Main) {
        val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>();val failures=mutableListOf<Int>()
        val feed=object:ProjectFixtureFeed(){override suspend fun subagentTurns(scope:String,target:ProviderSubagentSource):ProviderSubagentSnapshot {
            if(scope==account)return withContext(NonCancellable){entered.complete(Unit);release.await();throw ProviderReadFailure(401)}
            return fixtureAgentSnapshot(scope,target)
        }}
        try { runSession(feed,failures::add){session->
            val target=fixtureAgentSource(account)
            session.open(account,1,target,"Research");val oldVisit=session.visit;session.refresh();entered.await()
            session.open("b".repeat(64),2,target,"Research");session.refresh();await{!session.refreshing}
            session.validate(oldVisit,account,1,target,false);release.complete(Unit);delay(100)
            assertEquals("b".repeat(64),session.snapshot?.scope);assertNotNull(session.target);assertTrue(failures.isEmpty())
        }} finally {release.complete(Unit)}
    }}
    @Test fun pauseAndCloseRejectLateBodiesAndOnlyTheMatchingVisitCanRetractItsView() = runBlocking<Unit> { withContext(Dispatchers.Main) {
        val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>();var calls=0
        val feed=object:ProjectFixtureFeed(){override suspend fun subagentTurns(scope:String,target:ProviderSubagentSource):ProviderSubagentSnapshot {
            calls++;if(calls==1)return withContext(NonCancellable){entered.complete(Unit);release.await();fixtureAgentSnapshot(scope,target,"Stale output")}
            return fixtureAgentSnapshot(scope,target,"Fresh output")
        }}
        try {runSession(feed){session->
            val target=fixtureAgentSource(account)
            session.open(account,1,target,"Research");session.refresh();entered.await();session.pause();release.complete(Unit);delay(100)
            assertNull(session.snapshot);assertNotNull(session.target)
            session.refresh();await{!session.refreshing};assertEquals("Fresh output",session.snapshot?.turns?.single()?.messages?.single()?.text)
            session.validate(session.visit,account,1,target,false);assertNull(session.target);assertNull(session.snapshot)
            session.refresh();assertEquals(2,calls)
        }} finally {release.complete(Unit)}
    }}
    private suspend fun runSession(feed:ConversationFeed,invalid:(Int)->Unit={error("Unexpected invalidation $it")},body:suspend(SubagentSession)->Unit) {
        val jobs=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
        val session=SubagentSession(feed,jobs,invalid)
        try{body(session)}finally{session.close();jobs.cancel()}
    }
    private suspend fun await(test:()->Boolean)=withTimeout(5_000){while(!test())delay(10)}
}
