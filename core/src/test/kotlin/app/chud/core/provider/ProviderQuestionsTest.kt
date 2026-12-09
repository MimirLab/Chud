package app.chud.core.provider

import app.chud.core.AsyncQuestion
import app.chud.core.AsyncQuestionRequest
import app.chud.core.QuestionReply
import app.chud.core.questionAnswers
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ProviderQuestionsTest {
    private val scope = "a".repeat(64)
    private val thread = "00000000-0000-4000-8000-a00000001040"
    private fun message(value: String) = ProviderResponse.parse("""{"scope":"$scope","payload":{"message":$value}}""").streamMessage()
    private fun request(title: String = "Which color?") = message("""{"id":"question","author":{"role":"assistant"},"channel":"analysis",
        "metadata":{"working_turn_id":"work","turn_exchange_id":"exchange","chime_version":3,"turn_id":"turn","requested_model_slug":"fixture-model",
        "codex_request_user_input_async":{"item_id":"call_question","questions":[{"title":"$title","options":["Indigo","Amber"]},{"title":"Any detail?"}]}}}""")

    @Test
    fun explicitQuestionsRemainTypedWhileAnalysisStaysHidden() {
        val message = request()
        assertTrue(message.isHidden)
        assertTrue(message.blocks.isEmpty())
        val request = requireNotNull(message.questionRequest)
        assertEquals("fixture-model", request.model)
        assertEquals("work", request.identity.working)
        assertEquals("[\"request_user_input_async\",\"call_question\",0]", request.questions.first().id)
        assertEquals(emptyList(), request.questions.last().options)
    }

    @Test
    fun answersRoundTripWithExactQuestionsAndRejectForgedOrEmptyReplies() {
        val request = requireNotNull(request().questionRequest)
        val reply = QuestionReply.fromAnswers(request, mapOf(request.questions.first().id to "Indigo", request.questions.last().id to "Text with <tags> and \"quotes\""))
        assertEquals(reply, QuestionReply.parseJson(reply.toJson()))
        assertEquals(reply.answers, questionAnswers(reply.messageText()))
        assertNull(questionAnswers("A quote: ${reply.messageText()}"))
        assertFailsWith<IllegalArgumentException> { QuestionReply.fromAnswers(request, mapOf("other-question" to "Indigo")) }
        assertFailsWith<IllegalArgumentException> { QuestionReply.fromAnswers(request, mapOf(request.questions.first().id to " ")) }
        assertFailsWith<IllegalArgumentException> { QuestionReply(request, listOf(reply.answers.first().copy(question = "Changed question"))) }
        assertFailsWith<IllegalArgumentException> { AsyncQuestionRequest("call", "source", request.identity, listOf(AsyncQuestion("wrong", "Title", emptyList()))) }
    }

    @Test
    fun selectedAncestryAnswersAndTurnBoundariesDeterminePendingQuestions() {
        val asked = request()
        val request = requireNotNull(asked.questionRequest)
        val reply = QuestionReply.fromAnswers(request, mapOf(request.questions.first().id to "Amber"))
        val answered = message("""{"id":"answer","author":{"role":"user"},"content":${com.google.gson.Gson().toJson(reply.messageText())}}""")
        val pending = pendingQuestions(listOf(asked, answered)).single()
        assertEquals(listOf("Any detail?"), pending.unanswered.map(AsyncQuestion::title))
        val steering = message("""{"id":"steering","author":{"role":"user"},"content":"Keep going","metadata":{"working_turn_id":"work"}}""")
        assertEquals(pending, pendingQuestions(listOf(asked, answered, steering)).single())
        val unrelated = message("""{"id":"later","author":{"role":"user"},"content":"Different task"}""")
        assertTrue(pendingQuestions(listOf(asked, unrelated)).isEmpty())
        val changed = this.request("A new color question?")
        assertEquals(2, pendingQuestions(listOf(changed, answered)).single().unanswered.size)
    }

    @Test
    fun pendingFormsFollowTheirOwnBranchAndIncludeQualifiedHiddenQuestions() {
        val asked = """{"id":"q","author":{"role":"assistant"},"channel":"analysis","metadata":{
            "codex_request_user_input_async":{"item_id":"request","questions":[{"title":"Choose","options":["One","Two"]}]}}}"""
        val graph = ProviderResponse.parse("""{"scope":"$scope","payload":{"conversation_id":"$thread","current_node":"q","mapping":{
            "root":{"message":null},"q":{"parent":"root","message":$asked},
            "alternate":{"parent":"root","message":{"author":{"role":"assistant"},"content":"No questions"}}
        }}}""").thread(thread)
        assertEquals("Choose", graph.pendingQuestions("q").single().unanswered.single().title)
        assertTrue(graph.pendingQuestions("alternate").isEmpty())
    }
}
