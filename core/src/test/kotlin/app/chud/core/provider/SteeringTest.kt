package app.chud.core.provider

import app.chud.core.*
import kotlin.test.*

class SteeringTest {
    private val account = "e".repeat(64)
    private val conversation = "00000000-0000-4000-8000-a00000001018"
    private fun identity(chime: Int) = RemoteTurnIdentity(exchange = "exchange", turn = "task".takeIf { chime == 3 }, chime = chime)
    private fun metadata(chime: Int) = """{"chime_version":$chime,"turn_exchange_id":"exchange"${if (chime == 3) ",\"turn_id\":\"task\"" else ""}}"""
    private fun target(chime: Int = 3) = TurnSteering(conversation, "anchor", "source", "source", identity(chime))
    private fun request(chime: Int = 3, files: List<TurnFile> = emptyList()) = TurnRequest("instruction",
        TurnScope(ConversationKey(account, account, conversation), 7), "anchor", "Revise the result",
        TurnConfiguration("work-model", "high", true, conversation, files = files, steering = target(chime), composerParent = "draft-point"))

    private fun thread(chime: Int = 3, head: String = "anchor", origin: String = "tpp", extra: String = "", instructionParent: String = "anchor", instructionText: String = "Revise the result", mutate: (com.google.gson.JsonObject) -> Unit = {}): ProviderThread = ProviderResponse.parse(
        """{"scope":"$account","payload":{"conversation_origin":"$origin","current_node":"$head","mapping":{
            "source":{"message":{"id":"source","author":{"role":"user"},"content":"Original task","metadata":${metadata(chime)}}},
            "anchor":{"parent":"source","message":{"id":"anchor","author":{"role":"assistant"},"channel":"analysis","content":"Hidden body"}},
            "later":{"parent":"anchor","message":{"id":"later","author":{"role":"assistant"},"channel":"commentary","content":"Checking"}},
            "instruction":{"parent":"$instructionParent","message":{"id":"instruction","author":{"role":"user"},"content":"$instructionText","metadata":${metadata(chime)}}},
            "answer":{"parent":"instruction","message":{"id":"answer","author":{"role":"assistant"},"content":"Revised result","end_turn":true,"metadata":${metadata(chime)}}}$extra
        }}}""".let { wire -> com.google.gson.JsonParser.parseString(wire).asJsonObject.apply {
            mutate(getAsJsonObject("payload").getAsJsonObject("mapping"))
        }.toString() }).thread(conversation)

    @Test fun legacyAndModernTargetsRoundTripWithoutConfusingAsyncKindAndTaskId() {
        for (chime in 1..3) {
            val target = target(chime)
            assertEquals(target, TurnSteering.parseJson(target.toJson()))
            assertEquals(if (chime == 2) "pro" else "thinking", target.asyncTaskId)
            assertEquals(target, thread(chime).steeringTarget())
            assertTrue(thread(chime, "later").canSteer(target))
        }
        assertFailsWith<IllegalArgumentException> { target().copy(identity = RemoteTurnIdentity(chime = 3)) }
        assertFailsWith<IllegalArgumentException> { target().copy(identity = RemoteTurnIdentity(chime = 4)) }
        assertFailsWith<IllegalArgumentException> { target().copy(anchor = " ") }
    }

    @Test fun aNewInputAnotherBranchOrACompletedTaskRequiresAReview() {
        val work = thread(extra = """,
            "foreign":{"parent":"source","message":{"id":"foreign","author":{"role":"assistant"},"channel":"analysis","content":"Other branch"}},
            "new-input":{"parent":"later","message":{"id":"new-input","author":{"role":"user"},"content":"Another task","metadata":${metadata(3)}}}""")
        assertFalse(work.copy(selectedHead = "new-input").canSteer(target()))
        assertFalse(work.copy(selectedHead = "foreign").canSteer(target()))
        assertNull(work.copy(selectedHead = "answer").steeringTarget())
        assertNull(work.copy(archived = true).steeringTarget())
        assertNull(thread(origin = "chat").steeringTarget())
        assertFalse(work.canSteer(target().copy(identity = identity(3).copy(exchange = "different"))))
    }

    @Test fun savedInstructionNeedsItsExactInputParentTextSourceAndSteeringMetadata() {
        for (chime in 1..3) {
            val work = thread(chime, "instruction")
            assertEquals("instruction", work.confirmedInstruction(request(chime))?.id)
            assertNull(work.confirmedInstruction(request(chime).copy(text = "Another instruction")))
            assertNull(work.confirmedInstruction(request(chime).let { original -> original.copy(parentMessageId = "later",
                configuration = original.configuration?.copy(steering = target(chime).copy(anchor = "later"))) }))
            assertNull(work.confirmedInstruction(request(chime).copy(configuration = request(chime).configuration?.copy(
                steering = target(chime).copy(identity = identity(chime).copy(exchange = "changed"))))))
            assertNull(work.confirmedInstruction(request(chime, listOf(TurnFile("file_A", "library_A", "Missing.txt", "text/plain")))))
        }
    }

    @Test fun compactInstructionProofRequalifiesTheSameContentBranchAndTaskWithoutKeepingItsBody() {
        for (chime in 1..3) {
            val saved = thread(chime, "answer", instructionParent = "later")
            val proof = requireNotNull(saved.savedInstructionProof(request(chime)))
            assertEquals("instruction", saved.confirmedInstruction(proof)?.id)
            assertEquals("later", proof.observedParent)
            assertNull(thread(chime, "answer", instructionParent = "later", instructionText = "Changed content").confirmedInstruction(proof))
            assertNull(thread(chime, "answer").confirmedInstruction(proof))
            val changes: List<(com.google.gson.JsonObject) -> Unit> = listOf(
                { it.getAsJsonObject("author").addProperty("role", "assistant") },
                { it.getAsJsonObject("metadata").addProperty("turn_exchange_id", "foreign") },
                { it.addProperty("id", "other") },
                { it.addProperty("channel", "analysis") },
                { it.getAsJsonObject("metadata").addProperty("is_visually_hidden_from_conversation", true) },
            )
            for (change in changes) {
                val changed = thread(chime, "answer", instructionParent = "later", mutate = {
                    change(it.getAsJsonObject("instruction").getAsJsonObject("message"))
                })
                assertNull(changed.confirmedInstruction(proof))
            }
            assertNull(saved.confirmedInstruction(proof.copy(target = proof.target.copy(sourceMessage = "foreign"))))
            assertNull(saved.copy(id = "00000000-0000-4000-8000-a00000001999").confirmedInstruction(proof))
            assertNull(saved.savedInstructionProof(request(chime).copy(text = "Unverified input")))
        }
    }

    @Test fun retiredInputDigestPreservesExactTextAndSourceChecks() {
        val saved = thread()
        assertTrue(saved.containsInputDigest("instruction", "anchor", turnInputDigest("Revise the result")))
        assertFalse(saved.containsInputDigest("instruction", "anchor", turnInputDigest(" Revise the result")))
        assertFalse(saved.containsInputDigest("instruction", "later", turnInputDigest("Revise the result")))
        assertFalse(saved.containsInputDigest("other", "anchor", turnInputDigest("Revise the result")))
        for (role in listOf("assistant", "tool")) {
            val changed = thread(mutate = { it.getAsJsonObject("instruction").getAsJsonObject("message").getAsJsonObject("author").addProperty("role", role) })
            assertFalse(changed.containsInputDigest("instruction", "anchor", turnInputDigest("Revise the result")))
        }
    }

    @Test fun legacyCompletionCanCrossOnlyIndependentlyVerifiedInstructions() {
        for (chime in 1..2) {
            val work = thread(chime, "answer")
            assertNull(work.completedReplyHead("source"))
            val input = requireNotNull(work.confirmedInstruction(request(chime)))
            val verified = setOf(input.sourceMessageId)
            assertEquals("answer", work.completedReplyHead("source", verified))
            assertTrue(work.acceptsTurnPreview("source", "root", setOf("instruction", "answer"), "answer", verified))
            assertFalse(work.acceptsTurnPreview("source", "root", setOf("answer"), "answer", verified))
            assertTrue(work.inputBelongsToTurn("source", "instruction", verified))
            assertFalse(work.inputBelongsToTurn("source", "instruction"))
            assertFalse(work.inputBelongsToTurn("source", "answer", verified))
            assertNull(work.copy(origin = "chat").completedReplyHead("source", verified))
        }
    }

    @Test fun steeringCannotBecomeANewConversationAnEditOrAChatRequest() {
        val original = request()
        assertFailsWith<IllegalArgumentException> { original.copy(configuration = original.configuration?.copy(workMode = false)) }
        assertFailsWith<IllegalArgumentException> { original.copy(configuration = original.configuration?.copy(conversationId = null)) }
        assertFailsWith<IllegalArgumentException> { original.copy(parentMessageId = "another-parent") }
        assertFailsWith<IllegalArgumentException> { original.copy(operationId = "source") }
        assertEquals("draft-point", original.configuration?.composerParent)
    }

    @Test fun providerParentNormalizationStaysInsideTheFrozenTaskAndPreservesRequestedIntent() {
        val request = request()
        val advanced = thread(head = "answer", instructionParent = "later")
        assertEquals("later", advanced.confirmedInstruction(request)?.parent)
        assertEquals("anchor", request.parentMessageId)
        val sibling = thread(extra = """,
            "sibling":{"parent":"source","message":{"id":"sibling","author":{"role":"assistant"},"channel":"analysis"}}""",
            instructionParent = "sibling")
        assertNull(sibling.confirmedInstruction(request))
        val otherInput = thread(extra = """,
            "another-user":{"parent":"anchor","message":{"id":"another-user","author":{"role":"user"},"content":"Different task"}}""",
            instructionParent = "another-user")
        assertNull(otherInput.confirmedInstruction(request))
        val ended = thread(extra = """,
            "earlier-final":{"parent":"anchor","message":{"id":"earlier-final","author":{"role":"assistant"},"content":"Done","end_turn":true}}""",
            instructionParent = "earlier-final")
        assertNull(ended.confirmedInstruction(request))
    }

    @Test fun hiddenProgressProvidesTaskIdentityWhileTheUserRemainsThePromptBoundary() {
        val wire = """{"scope":"$account","payload":{"conversation_origin":"tpp","current_node":"progress","mapping":{
            "prompt":{"message":{"id":"prompt","author":{"role":"user"},"content":"Task","metadata":{"turn_id":"task","turn_exchange_id":"exchange"}}},
            "progress":{"parent":"prompt","message":{"id":"progress","author":{"role":"assistant"},"channel":"analysis","content":"Unexposed body","metadata":${metadata(3)}}},
            "later":{"parent":"progress","message":{"id":"later","author":{"role":"assistant"},"channel":"analysis","metadata":${metadata(3)}}},
            "instruction":{"parent":"progress","message":{"id":"instruction","author":{"role":"user"},"content":"Revise the result","metadata":${metadata(3)}}}
        }}}"""
        val work = ProviderResponse.parse(wire).thread(conversation)
        val target = requireNotNull(work.steeringTarget())
        assertEquals("progress", target.sourceNode)
        assertEquals("prompt", target.promptNode)
        assertEquals(target, TurnSteering.parseJson(target.toJson()))
        assertTrue(work.copy(selectedHead = "later").canSteer(target))
        assertTrue(work.visibleMessages().none { it.id == target.sourceNode })
        val instruction = request().copy(parentMessageId = "progress", configuration = request().configuration?.copy(steering = target))
        assertEquals("instruction", work.confirmedInstruction(instruction)?.id)
        assertNull(work.confirmedInstruction(instruction.copy(configuration = instruction.configuration?.copy(steering = target.copy(promptMessage = "different-prompt")))))
    }

    @Test fun liveProtocolEvidenceJoinsOnlyToItsExactSavedPromptTask() {
        val work = ProviderResponse.parse("""{"scope":"$account","payload":{"conversation_origin":"tpp","current_node":"anchor","mapping":{
            "source":{"message":{"id":"source","author":{"role":"user"},"content":"Task","metadata":{"turn_id":"task","turn_exchange_id":"exchange"}}},
            "anchor":{"parent":"source","message":{"id":"anchor","author":{"role":"assistant"},"channel":"analysis","content":"No saved protocol yet"}},
            "instruction":{"parent":"anchor","message":{"id":"instruction","author":{"role":"user"},"content":"Revise the result","metadata":${metadata(3)}}}
        }}}""").thread(conversation)
        assertNull(work.steeringTarget())
        val target = requireNotNull(work.steeringTargetFromStream("source", "live-message", identity(3)))
        assertNotNull(target.streamProof)
        assertEquals(target, TurnSteering.parseJson(target.toJson()))
        assertFalse(work.canSteer(target)) // A native live channel must still authorize Ready.
        assertNull(work.steeringTargetFromStream("other-prompt", "live-message", identity(3)))
        assertNull(work.steeringTargetFromStream("source", "live-message", identity(3).copy(turn = "")))
        assertNotNull(work.steeringTargetFromStream("source", "live-message", identity(3).copy(turn = "protocol-task-namespace")))
        assertNull(work.steeringTargetFromStream("source", "live-message", identity(3).copy(exchange = "other-exchange")))
        assertNull(work.steeringTargetFromStream("source", "live-message", identity(2)))
        assertEquals("instruction", work.confirmedInstruction(request().copy(configuration = request().configuration?.copy(steering = target)))?.id)
    }
}
