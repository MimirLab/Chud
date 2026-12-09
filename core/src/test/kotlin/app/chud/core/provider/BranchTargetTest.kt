package app.chud.core.provider

import app.chud.core.BranchReceipt
import com.google.gson.JsonParser
import kotlin.test.*

class BranchTargetTest {
    private val original = "00000000-0000-0000-0000-000000000001"
    private val fork = "00000000-0000-0000-0000-000000000002"
    private val project = "g-p-" + "1".repeat(32)
    private fun packet() = JsonParser.parseString("""{"scope":"${"a".repeat(64)}","payload":{"conversation_id":"$original","gizmo_id":"$project","current_node":"later","mapping":{
      "root":{"parent":null},
      "prompt":{"parent":"root","message":{"id":"input-source","author":{"role":"user"},"content":{"parts":["Question"],"content_type":"text"},"metadata":{"attachments":[{"id":"file-one","name":"same.txt","size":5}]}}},
      "thinking":{"parent":"prompt","message":{"id":"analysis-source","author":{"role":"assistant"},"channel":"analysis","content":"Hidden"}},
      "reply":{"parent":"thinking","message":{"id":"reply-source","author":{"role":"assistant"},"content":{"content_type":"text","parts":["Answer"]},"end_turn":true}},
      "later":{"parent":"reply","message":{"id":"later-source","author":{"role":"user"},"content":"Later question"}},
      "sibling":{"parent":"prompt","message":{"id":"sibling-source","author":{"role":"assistant"},"content":"Other answer","end_turn":true}}
    }}}""").asJsonObject
    private fun parse(value: com.google.gson.JsonObject, id: String = original) = ProviderResponse.parse(value.toString()).thread(id)
    private fun copy() = packet().also { p -> p.getAsJsonObject("payload").apply {
        addProperty("conversation_id", fork); addProperty("current_node", "reply")
        getAsJsonObject("mapping").apply { remove("later"); remove("sibling") }
    } }
    @Test fun selectedReplyTruncatesTheCopiedPrefixAndNeverIncludesItsLaterOrSiblingMessages() {
        val thread = parse(packet()); val target = assertNotNull(thread.branchTarget("reply"))
        assertEquals(2, target.prefix.visibleCount); assertEquals("later", target.reply.head)
        assertEquals("reply-source", target.reply.message)
        assertEquals(target, thread.branchTargets()["reply"])
        assertNull(thread.branchTarget("reply", "sibling")); assertNull(thread.branchTarget("thinking"))
        assertEquals("reply", parse(copy(), fork).confirmsBranch(target, BranchReceipt(fork, "reply")))
        val draft = assertNotNull(thread.branchDraft(target, fork))
        assertEquals(fork, draft.id); assertEquals("reply", draft.selectedHead)
        assertFalse(draft.hasNode("later")); assertFalse(draft.hasNode("sibling"))
        assertEquals(target.prefix, draft.branchPrefix("reply"))
    }
    @Test fun aCopiedGraphCanRemapNodeAndMessageIdsWithoutChangingItsVisibleContext() {
        val target = assertNotNull(parse(packet()).branchTarget("reply"))
        val value = copy(); val graph = value.getAsJsonObject("payload").getAsJsonObject("mapping")
        val reply = graph.remove("reply").asJsonObject
        reply.getAsJsonObject("message").addProperty("id", "copied-provider-message")
        graph.add("copied-node", reply); value.getAsJsonObject("payload").addProperty("current_node", "copied-node")
        assertEquals("copied-node", parse(value, fork).confirmsBranch(target, BranchReceipt(fork, "copied-node")))
    }
    @Test fun mutationsOfAnEarlierPromptOrAttachmentFailEvenWhenTheSelectedReplyMatches() {
        val target = assertNotNull(parse(packet()).branchTarget("reply"))
        for (attachment in listOf(false, true)) {
            val value = copy(); val prompt = value.getAsJsonObject("payload").getAsJsonObject("mapping").getAsJsonObject("prompt").getAsJsonObject("message")
            if (attachment) prompt.getAsJsonObject("metadata").getAsJsonArray("attachments")[0].asJsonObject.addProperty("id", "another-file")
            else prompt.addProperty("content", "Different earlier question")
            assertNull(parse(value, fork).confirmsBranch(target, BranchReceipt(fork, "reply")))
        }
    }
    @Test fun absentReceiptHeadCanRecoverTheExactCopiedPrefixAfterTheNewChatGrows() {
        val target = assertNotNull(parse(packet()).branchTarget("reply"))
        val value = packet(); value.getAsJsonObject("payload").addProperty("conversation_id", fork)
        assertEquals("reply", parse(value, fork).confirmsBranch(target, BranchReceipt(fork, null)))
        assertNull(parse(value, fork).confirmsBranch(target, BranchReceipt(fork, "later")))
    }
    @Test fun hiddenBodiesAndVolatileTimingDoNotBecomeVisibleContextButProjectAndIdentityMustMatch() {
        val target = assertNotNull(parse(packet()).branchTarget("reply"))
        val value = copy(); val mapping = value.getAsJsonObject("payload").getAsJsonObject("mapping")
        mapping.getAsJsonObject("thinking").getAsJsonObject("message").addProperty("content", "Different hidden body")
        mapping.getAsJsonObject("reply").getAsJsonObject("message").addProperty("update_time", 170.25)
        assertEquals("reply", parse(value, fork).confirmsBranch(target, BranchReceipt(fork, "reply")))
        value.getAsJsonObject("payload").remove("gizmo_id")
        assertNull(parse(value, fork).confirmsBranch(target, BranchReceipt(fork, "reply")))
        assertNull(parse(packet()).confirmsBranch(target, BranchReceipt(original, "reply")))
    }
    @Test fun attachmentNumbersAndObjectOrderHaveStructuralEquality() {
        val target = assertNotNull(parse(packet()).branchTarget("reply"))
        val value = copy(); val prompt = value.getAsJsonObject("payload").getAsJsonObject("mapping").getAsJsonObject("prompt").getAsJsonObject("message")
        prompt.getAsJsonObject("metadata").getAsJsonArray("attachments")[0].asJsonObject.addProperty("size", 5.0)
        assertEquals("reply", parse(value, fork).confirmsBranch(target, BranchReceipt(fork, "reply")))
    }
}
