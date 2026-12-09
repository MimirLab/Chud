package app.chud.core.provider

import app.chud.core.*
import com.google.gson.JsonParser
import kotlin.test.*

class RegenerationTargetTest {
    private val id="00000000-0000-0000-0000-000000000001"
    private val prompt="00000000-0000-0000-0000-000000000002"
    private val reply="00000000-0000-0000-0000-000000000003"
    private fun packet()=JsonParser.parseString("""{"scope":"${"a".repeat(64)}","payload":{"conversation_id":"$id","current_node":"$reply","mapping":{
      "root":{"parent":null},"$prompt":{"parent":"root","children":["$reply"],"message":{"id":"$prompt","author":{"role":"user"},"content":{"content_type":"multimodal_text","parts":["Original request"]},"metadata":{"system_hints":["search"],"attachments":[{"id":"original-file","name":"Original.txt"}]}}},
      "$reply":{"parent":"$prompt","message":{"id":"$reply","author":{"role":"assistant"},"content":"Original answer","status":"finished_successfully","end_turn":true,"metadata":{"model_slug":"original-model","thinking_effort":"extended"}}}
    }}}""").asJsonObject
    private fun graph(p:com.google.gson.JsonObject)=ProviderResponse.parse(p.toString()).thread(id)
    private fun result(parent:String=prompt)=packet().also { value -> val payload=value.getAsJsonObject("payload");val map=payload.getAsJsonObject("mapping")
        map.add("new-analysis",JsonParser.parseString("""{"parent":"$parent","message":{"id":"stream-anchor","author":{"role":"assistant"},"channel":"analysis","content":"Hidden"}}"""))
        map.add("new-final",JsonParser.parseString("""{"parent":"new-analysis","message":{"id":"new-answer","author":{"role":"assistant"},"content":"Another answer","status":"finished_successfully","end_turn":true}}"""));payload.addProperty("current_node","new-final")
    }
    @Test fun frozenTargetUsesTheSavedPromptAndOriginalGenerationWithoutCreatingAnInput() {
        val thread=graph(packet());val target=assertNotNull(thread.regenerationTarget(reply))
        assertEquals(prompt,target.promptMessage);assertEquals("comparison_implicit",target.variantPurpose)
        assertEquals("original-model",target.generation?.reportedModel);assertEquals("extended",target.generation?.thinkingEffort)
        assertTrue(target.promptSource.contains("original-file"));assertTrue(thread.canRegenerate(target))
        val request=TurnRequest("local-operation",TurnScope(ConversationKey("a","a",id),1),prompt,"",TurnConfiguration("original-model","extended",false,id,regeneration=target))
        assertTrue(request.text.isEmpty());assertFailsWith<IllegalArgumentException>{request.copy(text="Do not send another user input")}
        assertFailsWith<IllegalArgumentException>{request.copy(operationId=reply)}
        assertFailsWith<IllegalArgumentException>{request.copy(configuration=request.configuration!!.copy(files=listOf(TurnFile("new-file","node","Never send","text/plain"))))}
    }
    @Test fun onlyANewObservedStreamIdentityCanQualifyTheSiblingAnswer() {
        val target=assertNotNull(graph(packet()).regenerationTarget(reply));val after=graph(result())
        assertEquals("new-final",after.regeneratedReplyHead(target,"stream-anchor"))
        assertEquals("new-final",after.regeneratedReplyHead(target,"new-answer"))
        assertNull(after.regeneratedReplyHead(target,reply));assertNull(after.regeneratedReplyHead(target,"unobserved"))
        assertEquals(target.source.prefix,after.branchPrefix(reply));assertFalse(after.canRegenerate(target))
    }
    @Test fun appendingToTheOldAnswerCannotImpersonateANewVariant() {
        val target=assertNotNull(graph(packet()).regenerationTarget(reply))
        assertNull(graph(result(reply)).regeneratedReplyHead(target,"stream-anchor"))
    }
    @Test fun changedPromptFileOrOriginalAnswerCannotConfirmOrPrepareTheFrozenRetry() {
        val target=assertNotNull(graph(packet()).regenerationTarget(reply))
        for(file in listOf(false,true)) {
            val value=result();val map=value.getAsJsonObject("payload").getAsJsonObject("mapping")
            if(file) map.getAsJsonObject(prompt).getAsJsonObject("message").getAsJsonObject("metadata").getAsJsonArray("attachments")[0].asJsonObject.addProperty("id","other-file")
            else map.getAsJsonObject(reply).getAsJsonObject("message").addProperty("content","Changed old answer")
            assertNull(graph(value).regeneratedReplyHead(target,"stream-anchor"));assertFalse(graph(value).canRegenerate(target))
        }
    }
    @Test fun activityCanvasAndSystemPromptsDoNotGainOrdinaryRetryActions() {
        for(flag in listOf("is_visually_hidden_from_conversation","is_message_fragment","image_gen_async")) {
            val value=packet();value.getAsJsonObject("payload").getAsJsonObject("mapping").getAsJsonObject(reply).getAsJsonObject("message").getAsJsonObject("metadata").addProperty(flag,true)
            assertNull(graph(value).regenerationTarget(reply),flag)
        }
        val canvas=packet();canvas.getAsJsonObject("payload").getAsJsonObject("mapping").add("canvas",JsonParser.parseString("""{"parent":"$prompt","message":{"id":"canvas-source","author":{"role":"tool","name":"canmore.create_textdoc"},"content":"Private tool data"}}"""));assertNull(graph(canvas).regenerationTarget(reply))
        val system=packet();system.getAsJsonObject("payload").getAsJsonObject("mapping").getAsJsonObject(prompt).getAsJsonObject("message").getAsJsonObject("metadata").addProperty("is_user_system_message",true);assertNull(graph(system).regenerationTarget(reply))
    }
    @Test fun theFirstVariantAndLaterRetriesHaveDistinctProviderPurposes() {
        val value=packet();value.getAsJsonObject("payload").getAsJsonObject("mapping").getAsJsonObject(prompt).getAsJsonArray("children").add("second-branch")
        val target=assertNotNull(graph(value).regenerationTarget(reply));assertEquals(2,target.variantCount);assertEquals("none",target.variantPurpose)
    }
    @Test fun observedFinalIdentitySurvivesRetirementOfAnEarlierStreamedFragment() {
        val target=assertNotNull(graph(packet()).regenerationTarget(reply));val value=result();val mapping=value.getAsJsonObject("payload").getAsJsonObject("mapping")
        mapping.remove("new-analysis");mapping.getAsJsonObject("new-final").addProperty("parent",prompt)
        assertNull(graph(value).regeneratedReplyHead(target,"stream-anchor"))
        assertEquals("new-final",graph(value).regeneratedReplyHead(target,listOf("stream-anchor","new-answer")))
    }

}
