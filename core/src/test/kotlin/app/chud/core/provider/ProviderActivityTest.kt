package app.chud.core.provider

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ProviderActivityTest {
    @Test fun transcriptHiddenAgentControlsRetainOnlyTheirExplicitDisplayMetadata() {
        val rows=message("""{"id":"hidden-agent","author":{"role":"assistant"},"channel":"analysis","content":{"content_type":"text","parts":["RAW HIDDEN BODY"]},"metadata":{
            "is_visually_hidden_from_conversation":true,"reasoning_titles":["RAW HIDDEN TITLE"],
            "codex_sub_agent_activity":{"id":"event-a","agentThreadId":"thread-a","agentPath":"/root/research","kind":"completed"}}}""")
        assertEquals(1,rows.size)
        assertEquals(ActivityKind.AGENT,rows.single().kind)
        assertEquals("Research",rows.single().title)
        assertEquals(ActivityState.COMPLETE,rows.single().state)
        assertNull(rows.single().text)
        val call=message("""{"id":"hidden-call","author":{"role":"assistant"},"content":"RAW HIDDEN BODY","metadata":{
            "is_visually_hidden_from_conversation":true,"codex_collab_agent_tool_call":{"id":"call-a","tool":"spawnAgent","status":"completed","senderThreadId":"root","receiverThreadIds":["thread-a"],"prompt":"Visible task instructions","agentsStates":{"thread-a":{"status":"running"}}}}}""")
        assertEquals(listOf(ActivityKind.AGENT_ACTION,ActivityKind.AGENT),call.map{it.kind})
        assertEquals("Visible task instructions",call.first().requestText)
        assertTrue(call.none{it.text?.contains("RAW HIDDEN")==true})
    }
    @Test fun protectedReasoningPoliciesStillSuppressActivityAndUnknownAgentKindsStayUnqualified() {
        for(policy in listOf("\"summary_type\":\"raw_cot\"","\"is_visually_hidden_reasoning_group\":true","\"reasoning_recap_type\":\"hide_all\"")){
            assertTrue(message("""{"id":"protected-agent","author":{"role":"assistant"},"metadata":{$policy,"codex_sub_agent_activity":{"id":"event-a","agentThreadId":"thread-a","agentPath":"research","kind":"started"}}}""").isEmpty())
        }
        assertTrue(message("""{"id":"unknown-agent","author":{"role":"assistant"},"metadata":{"is_visually_hidden_from_conversation":true,"codex_sub_agent_activity":{"id":"event-a","agentThreadId":"thread-a","agentPath":"research","kind":"future-kind"}}}""").isEmpty())
    }
    private fun message(value: String) = response("""{"message":$value}""").messageActivities()
    private fun response(value: String) = ProviderResponse.parse("""{"scope":"${"a".repeat(64)}","payload":$value}""")

    @Test
    fun partialSummariesUpdateInPlaceWithoutExposingRawAnalysis() {
        fun summary(text: String, status: String, extra: String = "") = message("""{
            "id":"thinking","author":{"role":"assistant"},"channel":"analysis","status":"$status",
            "content":{"content_type":"thoughts","thoughts":[{"summary":"$text","finished":false,"content":"Private analysis"}]},
            "metadata":{$extra}}""")
        val initial = emptyList<ActivityEntry>().receiveActivities(summary("Checking", "in_progress"), 11)
        val revised = initial.receiveActivities(summary("Checking sources", "in_progress"), 20)
        assertEquals(1, revised.size)
        assertEquals("Checking sources", revised.single().activity.text)
        assertEquals(11L, revised.single().firstReceivedMs)
        assertEquals(20L, revised.single().updatedMs)
        assertEquals(2, revised.single().updates)
        assertEquals(revised, revised.receiveActivities(summary("Checking sources", "in_progress"), 21))
        assertFalse(revised.toString().contains("Private analysis"))
        assertTrue(summary("Raw", "in_progress", "\"summary_type\":\"raw_cot\"").isEmpty())
        assertTrue(summary("Hidden", "in_progress", "\"reasoning_recap_type\":\"hide_all\"").isEmpty())
        assertTrue(message("""{"id":"internal","author":{"role":"assistant"},"channel":"analysis","content":"Private analysis"}""").isEmpty())
        assertTrue(revised.receiveActivities(emptyList(), 22, sourceMessageId = "thinking").isEmpty())
        assertEquals(revised, revised.receiveActivities(emptyList(), 22, sourceMessageId = "unrelated"))
    }

    @Test
    fun toolsAndAgentsRetainExplicitHierarchyDespiteArrivalOrder() {
        val agent = message("""{"id":"agent-event","author":{"role":"assistant"},"metadata":{
            "codex_sub_agent_activity":{"id":"event-a","agentThreadId":"a","agentPath":"research","kind":"started"}}}""")
        val root = message("""{"id":"spawn-root","author":{"role":"assistant"},"metadata":{
            "codex_collab_agent_tool_call":{"id":"spawn-a","tool":"spawnAgent","status":"completed","senderThreadId":"main",
                "receiverThreadIds":["a"],"agentsStates":{"a":{"status":"running"}}}}}""")
        val nested = message("""{"id":"spawn-nested","author":{"role":"assistant"},"metadata":{
            "codex_collab_agent_tool_call":{"id":"spawn-b","tool":"spawnAgent","status":"inProgress","senderThreadId":"a",
                "receiverThreadIds":["b"],"agentsStates":{"b":{"status":"pendingInit"}}}}}""")
        val entries = emptyList<ActivityEntry>().receiveActivities(agent, 1).receiveActivities(nested, 2).receiveActivities(root, 3)
        val rows = entries.activityRows()
        assertEquals(listOf("call:spawn-a", "agent:a", "call:spawn-b", "agent:b"), rows.map { it.entry.activity.key })
        assertEquals(listOf(0, 1, 2, 3), rows.map(ActivityRow::depth))
        assertEquals("Research", rows[1].entry.activity.title)
        assertEquals(ActivityState.WAITING, rows.last().entry.activity.state)
        val cycle = root.map { if (it.kind == ActivityKind.AGENT_ACTION) it.copy(senderThreadId = "b") else it }
        assertEquals(entries.size, entries.receiveActivities(cycle, 4).activityRows().size)
        assertTrue(entries.receiveActivities(cycle, 4).activityRows().all { it.depth == 0 })
    }

    @Test
    fun unknownParentsStayFlatAndFinishingAnInvocationDoesNotClaimItsToolFinished() {
        val call = message("""{"id":"call-message","author":{"role":"assistant"},"recipient":"web.run",
            "status":"finished_successfully","channel":"analysis","content":"Private arguments"}""")
        val result = message("""{"id":"result","author":{"role":"tool","name":"web.run"},"status":"finished_successfully",
            "content":"Unqualified result body","metadata":{"parent_id":"call-message"}}""")
        assertEquals(ActivityState.REQUESTED, call.single().state)
        assertEquals(ActivityState.COMPLETE, result.single().state)
        assertTrue((call + result).all { it.text == null })
        val rows = emptyList<ActivityEntry>().receiveActivities(call + result, 10).activityRows()
        assertEquals(listOf(0, 1), rows.map(ActivityRow::depth))
        assertEquals(listOf(0), emptyList<ActivityEntry>().receiveActivities(result, 10).activityRows().map(ActivityRow::depth))
    }

    @Test
    fun structuredSearchDisplayDataHasNativeQueriesAndQualifiedLinksWithoutExecutingCode() {
        val rows = message("""{"id":"display","author":{"role":"assistant"},"metadata":{"dil_v2_reasoning":{
            "code":"Never execute arbitrary display code","appData":{"version":1,"items":[{
                "type":"web_search","id":"search-1","isActive":true,"label":"Searching official documentation",
                "queries":["Android lifecycle documentation"],"resources":[
                    {"title":"Android lifecycle","url":"https://developer.android.com/guide/components/activities/activity-lifecycle"},
                    {"title":"Invalid","url":"javascript:alert(1)"}]},
                {"type":"unqualified","id":"unknown","label":"Not a qualified activity"}]}}}}""")
        assertEquals(1, rows.size)
        assertEquals(ActivityState.ACTIVE, rows.single().state)
        assertEquals(listOf("Android lifecycle documentation"), rows.single().queries)
        assertEquals(1, rows.single().resources.size)
        assertFalse(rows.toString().contains("Never execute"))
        assertFalse(rows.toString().contains("Not a qualified"))
    }

    @Test
    fun unknownStreamBodiesStayOutsideTheDisplayProjection() {
        assertTrue(response("""{"update":{"type":"unknown","content":"Not a display contract"}}""").streamActivities().isEmpty())
        val rows = response("""{"update":{"type":"async-status","status":"new-provider-status","extra":"Not a display contract"}}""").streamActivities()
        assertEquals(ActivityState.UNKNOWN, rows.single().state)
        assertEquals("new-provider-status", rows.single().providerStatus)
        assertFalse(rows.toString().contains("Not a display contract"))
        assertEquals(ActivityState.COMPLETE, response("""{"update":{"type":"main-stream-complete"}}""").streamActivities().single().state)
    }

    @Test fun readableConnectorOperationsBelongToTheirOwningSummaryAndRetractWithTheSource() {
        val updates = message("""{"id":"summary","author":{"role":"assistant"},"channel":"analysis","status":"finished_successfully",
            "content":{"content_type":"thoughts","thoughts":[{"summary":"Used Library and searched the web","content":"Never project analysis"}]},
            "metadata":{"dil_v2_reasoning":{"appData":{"version":1,"items":[
                {"type":"connector_call","id":"opaque-a","label":"Reading engineering reference","isActive":false,"connectorId":"library","toolName":"read"},
                {"type":"connector_call","id":"opaque-b","label":"Comparing lifecycle designs","isActive":true,"connectorId":"library","toolName":"search"},
                {"type":"web_search","id":"opaque-c","label":"Checking Android documentation","isActive":false,"queries":["Synthetic lifecycle query"]}
            ]}}}}""")
        val entries = emptyList<ActivityEntry>().receiveActivities(updates, 12)
        val rows = entries.activityRows()
        assertEquals(listOf(0,1,1,1), rows.map(ActivityRow::depth))
        assertEquals(ActivityKind.GROUP, rows.first().entry.activity.kind)
        assertEquals("Used Library and searched the web", rows.first().entry.activity.title)
        assertEquals("Reading engineering reference", rows[1].entry.activity.title)
        assertEquals("read", rows[1].entry.activity.toolName)
        assertEquals(ActivityState.INACTIVE, rows[1].entry.activity.state)
        assertEquals(ActivityState.ACTIVE, rows[2].entry.activity.state)
        assertFalse(rows.toString().contains("Never project analysis"))
        assertTrue(entries.receiveActivities(emptyList(), 13, "summary").isEmpty())
    }

    @Test fun agentPathsProduceReadableNamesWhileOpaquePathsRemainSecondaryIdentities() {
        fun agent(path: String) = message("""{"id":"event","author":{"role":"assistant"},"metadata":{
            "codex_sub_agent_activity":{"id":"event-id","agentThreadId":"thread-id","agentPath":"$path","kind":"completed"}}}""")
        assertEquals("Android books", agent("/root/android_books").single().title)
        assertEquals("Agent", agent("/root/00000000-0000-4000-8000-a00000001001").single().title)
        assertEquals("thread-id", agent("/root/android_books").single().threadId)
    }

    @Test fun aMarkedPreambleBelongsToActivityEvenWithoutACommentaryChannel() {
        val body = """{"id":"progress","author":{"role":"assistant"},"content":{"content_type":"text","parts":["Checking a synthetic reference"]},
            "metadata":{"is_thinking_preamble_message":true}}"""
        assertEquals("Checking a synthetic reference", message(body).single().text)
        assertTrue(response("""{"message":$body}""").streamMessage().isHidden)
    }

    @Test fun hideAllRetractsTheTaskViewRatherThanReclassifyingDisplayRowsAsReplies() {
        val body = """{"id":"policy","author":{"role":"assistant"},"content":{"content_type":"thoughts","thoughts":[{"summary":"Not displayed"}]},
            "metadata":{"reasoning_recap_type":"hide_all","dil_v2_reasoning":{"appData":{"version":1,"items":[
                {"type":"connector_call","id":"call","label":"Not displayed either"}]}}}}"""
        assertTrue(message(body).isEmpty())
        assertTrue(response("""{"message":$body}""").messageHidesActivity())
        var sources = emptySet<String>().receiveActivityVisibility("policy", true)
        sources = sources.receiveActivityVisibility("another", true).receiveActivityVisibility("policy", false)
        assertEquals(setOf("another"), sources)
        assertEquals(emptySet(), sources.receiveActivityVisibility("another", false))
        val id = "00000000-0000-4000-8000-a00000001017"
        val thread = response("""{"current_node":"policy","mapping":{
            "prompt":{"message":{"id":"prompt","author":{"role":"user"},"content":"Synthetic"}},
            "earlier":{"parent":"prompt","message":{"id":"earlier","author":{"role":"assistant"},"channel":"commentary","content":{"content_type":"text","parts":["Earlier visible progress"]}}},
            "policy":{"parent":"earlier","message":$body}}}""").thread(id)
        assertEquals(emptyList(), thread.activityGroups().getValue("prompt"))
        assertEquals(setOf("policy"), thread.activitySuppressionSources("prompt"))
    }
}
