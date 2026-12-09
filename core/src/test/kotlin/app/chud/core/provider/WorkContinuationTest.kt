package app.chud.core.provider

import app.chud.core.RemoteTurnIdentity
import app.chud.core.sameTask
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WorkContinuationTest {
    private val id = "00000000-0000-4000-8000-a00000001013"
    private val scope = "a".repeat(64)
    private val task = """{"chime_version":3,"turn_id":"task","turn_exchange_id":"exchange"}"""

    private fun message(id: String, role: String, metadata: String = task, extra: String = "") =
        """{"id":"$id","author":{"role":"$role"},"content":{"content_type":"text","parts":["$id"]},"metadata":$metadata$extra}"""

    private fun thread(follow: String = message("follow", "user"), final: String = message("answer", "assistant", extra = ",\"end_turn\":true"),
                       origin: String = "tpp", inputMetadata: String = "{}", progressMetadata: String = task,
                       extraNodes: String = "", head: String = "answer"): ProviderThread = ProviderResponse.parse(
        """{"scope":"$scope","payload":{"current_node":"$head","conversation_origin":"$origin","mapping":{
            "root":{"message":null},
            "input":{"parent":"root","message":${message("input", "user", inputMetadata)}},
            "progress":{"parent":"input","message":${message("progress", "assistant", progressMetadata, ",\"channel\":\"commentary\"")}},
            "follow":{"parent":"progress","message":$follow},
            "answer":{"parent":"follow","message":$final}$extraNodes
        }}}""").thread(id)

    @Test fun savedWorkFollowUpCanFinishTheOriginalTaskWithoutBecomingAnotherTask() {
        val work = thread()
        assertEquals("answer", work.completedReplyHead("input"))
        assertEquals("answer", work.completedReplyHead("follow"))
        assertEquals("answer", thread(origin = "flora").completedReplyHead("input"))
        assertTrue(work.acceptsTurnPreview("input", "root", setOf("follow", "answer"), "answer"))
        assertFalse(work.acceptsTurnPreview("input", "root", setOf("answer"), "answer"))
        assertFalse(work.acceptsTurnPreview("input", "root", setOf("follow"), "answer"))
    }

    @Test fun taskIdentityCanComeFromTheOriginalUserAndAllowsMissingOptionalIdentifiers() {
        val work = thread(inputMetadata = task, progressMetadata = "{}",
            follow = message("follow", "user", """{"chime_version":3,"turn_id":"task"}"""))
        assertEquals("answer", work.completedReplyHead("input"))
        assertTrue(RemoteTurnIdentity(turn = "task", chime = 3).sameTask(RemoteTurnIdentity(exchange = "exchange", turn = "task", chime = 3)))
    }

    @Test fun anotherTurnLegacyIdentityOrOnlyASharedExchangeCannotSupplyCompletion() {
        for (metadata in listOf("{}", """{"chime_version":3,"turn_id":"another-task","turn_exchange_id":"exchange"}""",
            """{"chime_version":2,"turn_id":"task","turn_exchange_id":"exchange"}""",
            """{"chime_version":3,"turn_exchange_id":"exchange"}""",
            """{"chime_version":3,"turn_id":"task","turn_exchange_id":"another-exchange"}""")) {
            val work = thread(follow = message("follow", "user", metadata))
            assertNull(work.completedReplyHead("input"))
            assertFalse(work.acceptsTurnPreview("input", "root", setOf("follow", "answer"), "answer"))
        }
        assertNull(thread(progressMetadata = "{}").completedReplyHead("input"))
        assertNull(thread(origin = "chat").completedReplyHead("input"))
    }

    @Test fun optimisticOrHiddenInstructionsCannotProveAcceptanceOrBridgeReplyBoundaries() {
        for (flag in listOf("codex_optimistic_steering_user", "is_visually_hidden_from_conversation")) {
            val metadata = task.dropLast(1) + ",\"$flag\":true}"
            val work = thread(follow = message("follow", "user", metadata))
            assertFalse(work.containsInput("follow", "progress", "follow"))
            assertNull(work.completedReplyHead("input"))
            assertNull(work.completedReplyHead("follow"))
        }
        val optimistic = thread(final = message("answer", "assistant", task.dropLast(1) + ",\"codex_optimistic_steering_assistant\":true}", ",\"end_turn\":true"))
        assertNull(optimistic.completedReplyHead("input"))
        assertNull(optimistic.visibleAssistantReply("answer", "answer"))
    }

    @Test fun completionAfterAFollowUpNeedsItsOwnMatchingTaskEvidence() {
        assertEquals("answer", thread(final = message("answer", "assistant", """{"turn_id":"task","turn_exchange_id":"exchange"}""", ",\"end_turn\":true")).completedReplyHead("input"))
        for (metadata in listOf("{}", """{"chime_version":3,"turn_id":"another-task"}"""))
            assertNull(thread(final = message("answer", "assistant", metadata, ",\"end_turn\":true")).completedReplyHead("input"))
        assertNull(thread(final = message("answer", "assistant", extra = ",\"channel\":\"analysis\",\"end_turn\":true")).completedReplyHead("input"))
    }

    @Test fun anotherBranchCannotSupplyTaskEvidenceToTheSelectedSubscription() {
        val work = thread(progressMetadata = "{}", extraNodes = """,
            "other":{"parent":"input","message":${message("other", "assistant", task, ",\"channel\":\"analysis\"")}}""")
        val incoming = ProviderResponse.parse("""{"scope":"$scope","payload":{"message":${message("follow", "user")}}}""").streamMessage()
        assertFalse(work.copy(selectedHead = "progress").acceptsFollowInput("input", incoming))
        assertTrue(thread(head = "progress").acceptsFollowInput("input", incoming))
        assertFalse(thread().acceptsFollowInput("input", incoming)) // Terminal saved answer.
        assertFalse(thread(head = "progress").acceptsFollowInput("missing-input", incoming))
    }

    @Test fun twoAcceptedInstructionsStayOnOneTaskButConflictingEvidenceStopsTheRun() {
        val work = thread(extraNodes = """,
            "second":{"parent":"follow","message":${message("second", "user")}},
            "last":{"parent":"second","message":${message("last", "assistant", extra = ",\"end_turn\":true")}}""", head = "last")
        // Remove the other completed branch so only the two-instruction path supplies a reply.
        val selected = work.copy(heads = listOf("last"))
        assertEquals("last", selected.completedReplyHead("input"))
        assertTrue(selected.acceptsTurnPreview("input", "root", setOf("follow", "second", "last"), "last"))
        assertNull(thread(inputMetadata = task, progressMetadata = """{"chime_version":3,"turn_id":"conflict"}""").completedReplyHead("input"))
    }

    @Test fun malformedTaskIdentifiersAndContradictoryGroupsDoNotMatch() {
        val identity = RemoteTurnIdentity(turn = "task", chime = 3)
        for (invalid in listOf("", " ", "a b", "x".repeat(257), "bad\nvalue")) {
            assertFalse(RemoteTurnIdentity(turn = invalid, chime = 3).sameTask(RemoteTurnIdentity(turn = invalid, chime = 3)))
            assertFalse(identity.sameTask(identity.copy(exchange = invalid)))
        }
        assertFalse(RemoteTurnIdentity(working = "first", turn = "task", chime = 3)
            .sameTask(RemoteTurnIdentity(working = "second", turn = "task", chime = 3)))
        assertFalse(identity.sameTask(null))
    }
}
