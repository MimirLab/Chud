package app.chud.core.provider

import kotlin.test.*

class ReplyActionTargetTest {
    private val conversation = "00000000-0000-0000-0000-000000000001"
    private val project = "g-p-" + "1".repeat(32)
    private fun graph(metadata: String = "\"can_save\":true", channel: String = "final", text: String = "Synthetic answer") =
        ProviderResponse.parse("""{"scope":"${"a".repeat(64)}","payload":{"conversation_id":"$conversation","gizmo_id":"$project","current_node":"reply","mapping":{
          "root":{"parent":null,"message":null},
          "prompt":{"parent":"root","message":{"id":"prompt-source","author":{"role":"user"},"content":"Question"}},
          "reply":{"parent":"prompt","message":{"id":"reply-source","author":{"role":"assistant"},"channel":"$channel","status":"finished_successfully","end_turn":true,
              "content":{"content_type":"text","parts":["$text"]},"metadata":{$metadata}}},
          "sibling":{"parent":"prompt","message":{"id":"sibling-source","author":{"role":"assistant"},"content":"Other answer","end_turn":true}}
        }}}""").thread(conversation)

    @Test fun exactSourceComesOnlyFromTheCompleteSelectedAncestry() {
        val thread = graph()
        val target = assertNotNull(thread.replyActionTarget("reply"))
        assertEquals(project, target.project); assertEquals("reply-source", target.message)
        assertTrue(target.source.canSave)
        assertNull(thread.replyActionTarget("reply", "sibling"))
        assertNull(thread.replyActionTarget("missing"))
        assertNull(thread.replyActionTarget("prompt"))
    }
    @Test fun hiddenProgressAndOptimisticMessagesDoNotAcquireActions() {
        assertNull(graph(channel = "analysis").replyActionTarget("reply"))
        for (flags in listOf("\"is_thinking_preamble_message\":true", "\"is_visually_hidden_from_conversation\":true", "\"codex_optimistic_steering_assistant\":true", "\"is_message_fragment\":true")) {
            assertNull(graph(metadata = "\"can_save\":true,$flags").replyActionTarget("reply"))
        }
        assertFalse(assertNotNull(graph(metadata = "\"can_save\":\"true\"").replyActionTarget("reply")).source.canSave)
    }
    @Test fun contentChangesAreDistinctButUnconsumedTimingMetadataDoesNotChangeTheTarget() {
        val original = assertNotNull(graph().replyActionTarget("reply")).source
        val timing = assertNotNull(graph(metadata = "\"can_save\":true,\"create_time\":123").replyActionTarget("reply")).source
        assertTrue(original.sameContent(timing))
        assertFalse(original.sameContent(assertNotNull(graph(text = "Different answer").replyActionTarget("reply")).source))
    }
    @Test fun savedSourcePagesRetainExactReplyIdentitiesAndOpaquePagination() {
        val packet = ProviderResponse.parse("""{"scope":"${"a".repeat(64)}","payload":{"items":[{"id":"save-1","conversation_id":"$conversation","message_id":"reply-source","title":""}],"cursor":"opaque-next"}}""")
        val page = packet.projectSources()
        assertEquals("opaque-next", page.nextCursor); assertEquals("reply-source", page.items.single().message)
    }
    @Test fun anUnfamiliarCursorCannotBeMistakenForACompleteSourceList() {
        val packet = ProviderResponse.parse("""{"scope":"${"a".repeat(64)}","payload":{"items":[],"cursor":17}}""")
        assertFailsWith<IllegalArgumentException> { packet.projectSources() }
    }
}
