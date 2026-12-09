package app.chud.core.provider

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlin.test.*
import org.junit.Test

class ProviderSubagentTest {
    private val conversation = "00000000-0000-4000-8000-000000000062"
    private val target = ProviderSubagentSource(conversation, "final", "agent", "agent-message", "agent-thread", "event-1")
    private fun graph(edit: (JsonObject) -> Unit = {}): ProviderResponse {
        val response = ProviderResponse.parse("""{"scope":"${"a".repeat(64)}","payload":{
            "conversation_id":"$conversation","conversation_origin":"tpp","current_node":"final","mapping":{
                "prompt":{"parent":null,"message":{"id":"input","author":{"role":"user"},"content":"Fixture task"}},
                "spawn":{"parent":"prompt","message":{"id":"spawn-message","author":{"role":"assistant"},"metadata":{
                    "codex_collab_agent_tool_call":{"id":"call-1","tool":"spawnAgent","status":"completed","senderThreadId":"root-thread",
                    "receiverThreadIds":["agent-thread"],"prompt":"Read the synthetic fixture","agentsStates":{"agent-thread":{"status":"running"}}}}}},
                "agent":{"parent":"spawn","message":{"id":"agent-message","author":{"role":"assistant"},"metadata":{
                    "codex_sub_agent_activity":{"id":"event-1","agentThreadId":"agent-thread","agentPath":"/root/research","kind":"started"}}}},
                "final":{"parent":"agent","message":{"id":"final-message","author":{"role":"assistant"},"content":"Fixture answer","status":"finished_successfully","end_turn":true}},
                "sibling":{"parent":"prompt","message":{"id":"other-message","author":{"role":"assistant"},"content":"Other branch"}}
            }}}""")
        edit(response.payload)
        return response
    }
    private fun agent(thread: ProviderThread) = thread.activityGroups().values.flatten().single { it.entry.activity.kind == ActivityKind.AGENT }.entry.activity
    private fun observation(items: String, source: ProviderSubagentSource = target): ProviderResponse = ProviderResponse.parse("""{
        "scope":"${"a".repeat(64)}","payload":{"source":{
        "conversation":"${source.conversation}","head":"${source.head}","node":"${source.node}","message":"${source.message}","thread":"${source.thread}","event":"${source.event}"},
        "result":{"data":[{"id":"agent-turn","status":"completed","items":$items}]}}}""")

    @Test fun ownedWorkOriginRetainsAnExplicitSourceAndAssignment() {
        for (origin in listOf("tpp", "flora")) {
            val thread = graph { it.addProperty("conversation_origin", origin) }.thread(conversation)
            assertEquals(target, thread.subagentSource(agent(thread)))
            assertTrue(thread.hasSubagentSource(target))
            assertEquals("Read the synthetic fixture", thread.subagentTask(target))
            val spawn = thread.activityGroups().values.flatten().single { it.entry.activity.kind == ActivityKind.AGENT_ACTION }.entry.activity
            assertEquals("Read the synthetic fixture", spawn.requestText)
        }
    }
    @Test fun siblingBranchGuessedThreadAndChangedSourceCannotQualify() {
        val thread=graph().thread(conversation)
        assertNull(thread.subagentSource(agent(thread), "sibling"))
        assertFalse(thread.hasSubagentSource(target.copy(thread="guessed-thread")))
        assertFalse(thread.hasSubagentSource(target.copy(event="another-event")))
        assertFalse(thread.includesSelectedSubagentSource(target,"sibling"))
        val changed=graph { it["mapping"].asJsonObject["agent"].asJsonObject["message"].asJsonObject.remove("metadata") }.thread(conversation)
        assertFalse(changed.hasSubagentSource(target))
    }
    @Test fun retainedDisplayNameDoesNotReplaceTheCurrentSourcesIdentity() {
        val thread=graph { p ->
            val mapping=p["mapping"].asJsonObject
            mapping.add("wait",JsonParser.parseString("""{"parent":"agent","message":{"id":"wait-message","author":{"role":"assistant"},"metadata":{
                "codex_collab_agent_tool_call":{"id":"wait-event","tool":"wait","status":"completed","senderThreadId":"root-thread","receiverThreadIds":["agent-thread"],"agentsStates":{"agent-thread":{"status":"completed","message":"Visible status"}}}}}}"""))
            mapping["final"].asJsonObject.addProperty("parent","wait")
        }.thread(conversation)
        val activity=agent(thread)
        assertEquals("Research",activity.title)
        assertEquals("wait-message",activity.sourceMessageId)
        assertEquals(target.copy(node="wait",message="wait-message",event="wait-event"),thread.subagentSource(activity))
    }
    @Test fun laterHideAllRecapRetractsTheWholeSourceGroup() {
        val thread=graph { p ->
            val mapping=p["mapping"].asJsonObject
            mapping.add("recap",JsonParser.parseString("""{"parent":"agent","message":{"id":"recap-message","author":{"role":"assistant"},"metadata":{"reasoning_recap_type":"hide_all"}}}"""))
            mapping["final"].asJsonObject.addProperty("parent","recap")
        }.thread(conversation)
        assertFalse(thread.hasSubagentSource(target))
    }
    @Test fun sharedSnapshotWithoutPublicFlagsStillCannotBecomeAnOwnedAgentSource() {
        val thread=graph().sharedThread(conversation)
        assertNull(thread.subagentSource(agent(thread)))
    }
    @Test fun onlyDeclaredDisplayMessagesEnterTheLatestTurnProjection() {
        val result=observation("""[
            {"id":"reasoning","type":"reasoning","text":"Hidden analysis"},
            {"id":"raw","type":"agentMessage","phase":"analysis","text":"Hidden analysis"},
            {"id":"tool","type":"mcpToolCall","text":"Unqualified tool body"},
            {"id":"update","type":"agentMessage","phase":"commentary","text":"Visible update"},
            {"id":"answer","type":"agentMessage","phase":"final_answer","text":"Visible answer"}
        ]""").subagentTurns(target)
        assertEquals(listOf("Visible update","Visible answer"),result.turns.single().messages.map{it.text})
        assertEquals("a".repeat(64),result.scope)
        assertEquals(target,result.source)
    }
    @Test fun malformedPhaseDoesNotBecomeAnUnreportedDisplayPhase() {
        val result=observation("""[{"type":"agentMessage","phase":false,"text":"Unknown phase"},{"type":"agentMessage","text":"Unreported phase"}]""").subagentTurns(target)
        assertEquals(listOf("Unreported phase"),result.turns.single().messages.map{it.text})
    }
    @Test fun anotherSourceCannotSupplyThisAgentObservation() {
        val wrong=observation("[]",target.copy(thread="other-thread"))
        assertFailsWith<IllegalArgumentException>{wrong.subagentTurns(target)}
    }
    @Test fun duplicateDisplayIdsAndOversizedItemsAreRejectedRatherThanCollapsed() {
        assertFailsWith<IllegalArgumentException>{observation("""[{"id":"same","type":"agentMessage","text":"First"},{"id":"same","type":"agentMessage","text":"Second"}]""").subagentTurns(target)}
        val items=(0..4096).joinToString(",","[","]"){"""{"id":"item-$it","type":"future-item"}"""}
        assertFailsWith<IllegalArgumentException>{observation(items).subagentTurns(target)}
    }
}
