package app.chud.core.provider

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlin.test.*
import org.junit.Test

class ProviderInteractiveReplyTest {
    private val conversation = "00000000-0000-4000-8000-000000000063"
    private val scope = "a".repeat(64)
    private fun source(markdown: String? = "Readable **result**", edit: (JsonObject) -> Unit = {}): JsonObject =
        JsonParser.parseString("""{"id":"reply","author":{"role":"assistant"},"channel":"final","recipient":"all",
        "content":{"content_type":"text","parts":["<box>DIL.useState(0)</box>"]},"status":"finished_successfully","end_turn":true,
        "metadata":{"model_dil_v2":{"code":"DIL.render()"}}}""").asJsonObject.apply {
            markdown?.let { getAsJsonObject("metadata").getAsJsonObject("model_dil_v2").addProperty("fallbackMarkdown", it) }; edit(this)
        }
    private fun response(message: JsonObject) = ProviderResponse.parse("""{"scope":"$scope","payload":{"message":$message}}""")
    private fun graph(message: JsonObject) = ProviderResponse.parse("""{"scope":"$scope","payload":{"conversation_id":"$conversation","current_node":"reply",
        "mapping":{"prompt":{"parent":null,"message":{"id":"input","author":{"role":"user"},"content":"Fixture question"}},
        "reply":{"parent":"prompt","message":$message}}}}""").thread(conversation).visibleMessages().last()

    @Test fun savedAndStreamedRepliesUseTheSameReadableVersionAndKeepOriginalContent() {
        val raw=source("Readable **result**\n\n`<escape><</escape>box>`")
        val saved=graph(raw);val streamed=response(raw).streamMessage()
        assertEquals("Readable **result**\n\n`<box>`",saved.blocks.single().displayText)
        assertEquals(saved.blocks,streamed.blocks)
        assertEquals(raw["content"],JsonParser.parseString(saved.blocks.single().originalPayload))
        assertFalse(saved.speechEligible)
        assertFalse(streamed.speechEligible)
    }
    @Test fun filesAndImagesBelongToTheReadableTextRatherThanTheWidgetProgram() {
        val message=graph(source("[Packet](sandbox:/mnt/data/fixture.zip)\n\n![Chart](sandbox:/mnt/data/chart.png)"))
        assertEquals("fixture.zip",message.files.single().name)
        assertEquals("Chart",message.blocks.single().markdownImages.single().alt)
        assertEquals(app.chud.core.generatedFiles(message.blocks.single().displayText!!).single().sourceDigest,message.files.single().sourceDigest)
    }
    @Test fun hiddenProgressAndRawReasoningCannotBecomeReadableFinalOutput() {
        for (key in listOf("is_visually_hidden_from_conversation","is_visually_hidden_reasoning_group","is_thinking_preamble_message")) {
            val message=response(source { it.getAsJsonObject("metadata").addProperty(key,true) }).streamMessage()
            assertTrue(message.isHidden);assertTrue(message.blocks.isEmpty())
        }
        val analysis=response(source { it.addProperty("channel","analysis") }).streamMessage()
        assertTrue(analysis.isHidden);assertTrue(analysis.blocks.isEmpty())
    }
    @Test fun absentEmptyAndMalformedReadableDataStayUnavailableWithoutRenderingTheProgram() {
        for (value in listOf(null,"","  ")) {
            val result=response(source(value)).streamMessage()
            assertNull(result.blocks.single().displayText);assertEquals("interactive",result.blocks.single().kind)
            assertTrue(result.files.isEmpty());assertFalse(result.speechEligible)
        }
        val malformed=response(source { it.getAsJsonObject("metadata").getAsJsonObject("model_dil_v2").addProperty("fallbackMarkdown",false) }).streamMessage()
        assertNull(malformed.blocks.single().displayText)
    }
    @Test fun unrelatedRolesAndContentTypesKeepTheirNormalContentProjection() {
        val user=response(source { it.getAsJsonObject("author").addProperty("role","user") }).streamMessage()
        assertEquals("<box>DIL.useState(0)</box>",user.blocks.single().displayText)
        val multimodal=response(source { it.getAsJsonObject("content").addProperty("content_type","multimodal_text") }).streamMessage()
        assertEquals("<box>DIL.useState(0)</box>",multimodal.blocks.single().displayText)
        val ordinary=response(source { it.getAsJsonObject("metadata").remove("model_dil_v2") }).streamMessage()
        assertTrue(ordinary.speechEligible)
    }
    @Test fun citationsAreValidatedAgainstTheReadableVersionIncludingUnicodeOffsets() {
        val marker="\uE200cite\uE202fixture\uE201";val text="😀 $marker"
        val result=response(source(text) { it.getAsJsonObject("metadata").add("content_references",JsonParser.parseString("""[
            {"type":"webpage","start_idx":2,"end_idx":${2+marker.length},"matched_text":"$marker","url":"https://example.org","title":"Fixture"}]""")) }).streamMessage()
        assertEquals(3,result.blocks.single().citations.single().start)
        val wrong=response(source(text) { it.getAsJsonObject("metadata").add("content_references",JsonParser.parseString("""[
            {"type":"webpage","start_idx":0,"end_idx":${marker.length},"matched_text":"$marker","url":"https://example.org"}]""")) }).streamMessage()
        assertTrue(wrong.blocks.single().citations.isEmpty())
    }
}
