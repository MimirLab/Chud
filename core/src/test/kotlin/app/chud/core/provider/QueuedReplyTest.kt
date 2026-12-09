package app.chud.core.provider

import app.chud.core.QueuedReplyAnchor
import app.chud.core.QueuedReplyResolution
import app.chud.core.QueuedReplyChange
import app.chud.core.QueuedReplyWait
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class QueuedReplyTest {
    private val id = "00000000-0000-4000-8000-a00000001024"
    private val scope = "a".repeat(64)
    private val task = """{"chime_version":3,"turn_id":"task","turn_exchange_id":"exchange"}"""

    private fun node(id: String, parent: String?, role: String, metadata: String = "{}", terminal: Boolean = false) =
        """"$id":{"parent":${parent?.let { "\"$it\"" } ?: "null"},"message":{"id":"source-$id","author":{"role":"$role"},"content":"Synthetic $id","metadata":$metadata,"end_turn":$terminal}}"""

    private fun graph(head: String = "progress", follow: String? = null, finalMetadata: String = task,
                      artifact: Boolean = false, origin: String = "tpp", rootMetadata: String = "{}", progressMetadata: String = task,
                      earlyMetadata: String = finalMetadata): ProviderThread {
        val nodes = mutableListOf(node("prompt", null, "user", rootMetadata), node("progress", "prompt", "assistant", progressMetadata))
        var parent = "progress"
        if (follow != null) { nodes += node("follow", parent, "user", follow); parent = "follow" }
        nodes += node("early", parent, "assistant", earlyMetadata, true)
        nodes += node("final", "early", "assistant", finalMetadata, true)
        if (artifact) nodes += node("artifact", "final", "tool")
        nodes += node("sibling", "prompt", "assistant", task, true)
        return ProviderResponse.parse("""{"scope":"$scope","payload":{"conversation_origin":"$origin","current_node":"$head","mapping":{${nodes.joinToString(",")}}}}""").thread(id)
    }

    @Test fun queueWaitsForStatusAndUsesTheLatestSelectedHeadRatherThanAnEarlyOrSiblingTerminal() {
        val anchor = requireNotNull(graph().queuedReplyAnchor())
        val finished = graph(head = "artifact", artifact = true)
        assertEquals(QueuedReplyResolution.Waiting(QueuedReplyWait.RUNNING), finished.resolveQueuedReply(anchor, ProviderStreamStatus.STREAMING))
        assertEquals(QueuedReplyResolution.Ready(id, "artifact"), finished.resolveQueuedReply(anchor, ProviderStreamStatus.COMPLETE))
        assertEquals(QueuedReplyResolution.Changed(QueuedReplyChange.BRANCH), graph(head = "sibling").resolveQueuedReply(anchor, ProviderStreamStatus.COMPLETE))
        assertEquals(QueuedReplyResolution.Waiting(QueuedReplyWait.SAVING), graph().resolveQueuedReply(anchor, ProviderStreamStatus.COMPLETE))
    }

    @Test fun exactWorkInstructionsCanContinueTheDependencyButAnotherUserOrTaskCannot() {
        val anchor = requireNotNull(graph().queuedReplyAnchor())
        assertEquals(QueuedReplyResolution.Ready(id, "final"), graph(head = "final", follow = task,
            finalMetadata = """{"turn_id":"task","turn_exchange_id":"exchange"}""").resolveQueuedReply(anchor, ProviderStreamStatus.COMPLETE))
        for (changed in listOf("{}", """{"chime_version":3,"turn_id":"other"}""", task.dropLast(1) + ",\"codex_optimistic_steering_user\":true}")) {
            assertEquals(QueuedReplyResolution.Changed(QueuedReplyChange.TASK), graph(head = "final", follow = changed).resolveQueuedReply(anchor, ProviderStreamStatus.COMPLETE))
        }
        assertEquals(QueuedReplyResolution.Waiting(QueuedReplyWait.SAVING), graph(head = "final", finalMetadata = "{}").resolveQueuedReply(anchor, ProviderStreamStatus.COMPLETE))
    }

    @Test fun ordinaryChatCanCompleteWithoutTaskMetadataButDoesNotCrossAnotherPrompt() {
        val anchor = QueuedReplyAnchor(id, "prompt", "source-prompt", "prompt", "chat")
        val ordinary = graph(head = "final", origin = "chat", progressMetadata = "{}", finalMetadata = "{}").copy(selectedHead = "prompt")
        val untagged = anchor.copy(task = null)
        assertEquals(QueuedReplyResolution.Waiting(QueuedReplyWait.SAVING), ordinary.resolveQueuedReply(untagged, ProviderStreamStatus.COMPLETE))
        assertEquals(QueuedReplyResolution.Ready(id, "final"), graph(head = "final", origin = "chat", progressMetadata = "{}", finalMetadata = "{}").resolveQueuedReply(untagged, ProviderStreamStatus.COMPLETE))
        assertEquals(QueuedReplyResolution.Changed(QueuedReplyChange.TASK), graph(head = "final", origin = "chat", follow = task).resolveQueuedReply(untagged, ProviderStreamStatus.COMPLETE))
    }

    @Test fun failureUnknownScopeAndChangedPromptCannotGrantBinding() {
        val anchor = requireNotNull(graph().queuedReplyAnchor())
        for (status in listOf(ProviderStreamStatus.UNKNOWN, ProviderStreamStatus.UNAVAILABLE))
            assertEquals(QueuedReplyResolution.Waiting(QueuedReplyWait.STATUS_UNAVAILABLE), graph(head = "final").resolveQueuedReply(anchor, status))
        assertEquals(QueuedReplyResolution.Waiting(QueuedReplyWait.FAILED), graph(head = "final").resolveQueuedReply(anchor, ProviderStreamStatus.FAILED))
        assertEquals(QueuedReplyResolution.Changed(QueuedReplyChange.CONVERSATION), graph(head = "final").resolveQueuedReply(anchor.copy(conversation = "different"), ProviderStreamStatus.COMPLETE))
        assertEquals(QueuedReplyResolution.Changed(QueuedReplyChange.PROMPT), graph(head = "final").resolveQueuedReply(anchor.copy(promptMessage = "changed-source"), ProviderStreamStatus.COMPLETE))
        assertNull(graph(rootMetadata = """{"is_visually_hidden_from_conversation":true}""").queuedReplyAnchor())
    }

    @Test fun malformedAnchorsAndTaskChangesAtTheOriginalInputAreRejected() {
        val anchor = requireNotNull(graph().queuedReplyAnchor())
        assertFailsWith<IllegalArgumentException> { anchor.copy(head = "bad id") }
        assertEquals(QueuedReplyResolution.Changed(QueuedReplyChange.TASK), graph(head = "final",
            rootMetadata = """{"chime_version":3,"turn_id":"changed"}""").resolveQueuedReply(anchor, ProviderStreamStatus.COMPLETE))
    }

    @Test fun anInterruptedOrFailedTerminalHoldsTheQueueUntilALaterSuccessfulCompletion() {
        val anchor = requireNotNull(graph().queuedReplyAnchor())
        for (failed in listOf(
            task.dropLast(1) + ",\"finish_details\":{\"type\":\"interrupted\"}}",
            task.dropLast(1) + ",\"is_error\":true}",
        )) {
            assertEquals(QueuedReplyResolution.Waiting(QueuedReplyWait.FAILED),
                graph(head = "final", finalMetadata = failed).resolveQueuedReply(anchor, ProviderStreamStatus.COMPLETE))
        }
        val partial = graph(head = "final", earlyMetadata = task.dropLast(1) + ",\"finish_details\":{\"type\":\"interrupted\"}}")
        assertEquals(QueuedReplyResolution.Ready(id, "final"), partial.resolveQueuedReply(anchor, ProviderStreamStatus.COMPLETE))
    }
}
