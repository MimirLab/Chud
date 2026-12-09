package app.chud.core.provider

import com.google.gson.JsonParser
import kotlin.test.*

class TemporaryChatSaveTest {
    private val original = "00000000-0000-4000-8000-000000000081"
    private val saved = "00000000-0000-4000-8000-000000000082"
    private fun packet() = JsonParser.parseString("""{"scope":"${"a".repeat(64)}","payload":{
        "conversation_id":"$original","is_temporary_chat":true,"is_archived":false,"current_node":"reply",
        "mapping":{"prompt":{"parent":null,"message":{"id":"prompt","author":{"role":"user"},"content":{"content_type":"text","parts":["A synthetic question"]}}},
        "reply":{"parent":"prompt","message":{"id":"reply","author":{"role":"assistant"},"content":{"content_type":"text","parts":["A synthetic answer"]},"end_turn":true}},
        "other":{"parent":"prompt","message":{"id":"other","author":{"role":"assistant"},"content":{"content_type":"text","parts":["A different branch"]},"end_turn":true}}}}}""").asJsonObject
    private fun parse(value: com.google.gson.JsonObject) = ProviderResponse.parse(value.toString()).thread(value.getAsJsonObject("payload").get("conversation_id").asString)
    @Test fun explicitTemporarySelectedBranchIsRequired() {
        val p = packet(); val source = parse(p)
        assertNotNull(source.temporarySaveTarget())
        assertNotEquals(source.temporarySaveTarget(), source.temporarySaveTarget("other"))
        assertNull(source.temporarySaveTarget("missing"))
        for (temporary in listOf(false, null)) {
            p.getAsJsonObject("payload").apply { if (temporary == null) remove("is_temporary_chat") else addProperty("is_temporary_chat", temporary) }
            assertNull(parse(p).temporarySaveTarget())
        }
        p.getAsJsonObject("payload").apply { addProperty("is_temporary_chat", true); addProperty("is_archived", true) }
        assertNull(parse(p).temporarySaveTarget())
        assertNull(source.copy(sharedSnapshot = true).temporarySaveTarget())
    }
    @Test fun returnedIdentityMayBeSameOrDifferentButMustBeRegularAndMatchTheSelectedPrefix() {
        val target = requireNotNull(parse(packet()).temporarySaveTarget())
        for (id in listOf(original, saved)) {
            val copy = packet().also { it.getAsJsonObject("payload").apply { addProperty("conversation_id", id); addProperty("is_temporary_chat", false) } }
            assertEquals("reply", parse(copy).confirmsTemporarySave(target))
            copy.getAsJsonObject("payload").getAsJsonObject("mapping").getAsJsonObject("reply").getAsJsonObject("message")
                .getAsJsonObject("content").add("parts", JsonParser.parseString("[\"Changed\"]"))
            assertNull(parse(copy).confirmsTemporarySave(target))
        }
        assertNull(parse(packet()).confirmsTemporarySave(target))
    }
    @Test fun remappedCopyNodesUseKnownReceiptAndMatchingContentRatherThanEqualNodeIds() {
        val target = requireNotNull(parse(packet()).temporarySaveTarget("other"))
        val copy = packet(); val body = copy.getAsJsonObject("payload"); body.addProperty("conversation_id", saved); body.addProperty("is_temporary_chat", false)
        val mapping = body.getAsJsonObject("mapping"); val reply = mapping.remove("other").asJsonObject
        reply.getAsJsonObject("message").addProperty("id", "copied-reply")
        mapping.add("copied-reply", reply); body.addProperty("current_node", "copied-reply")
        assertEquals("copied-reply", parse(copy).confirmsTemporarySave(target))
        assertNull(parse(copy).copy(sharedSnapshot = true).confirmsTemporarySave(target))
    }
}
