package app.chud.core

import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.google.gson.JsonParser

data class RemoteTurnIdentity(val working: String? = null, val exchange: String? = null, val turn: String? = null, val chime: Int? = null) {
    fun sharesWork(other: RemoteTurnIdentity?): Boolean = other != null &&
        ((working != null && working == other.working) || (exchange != null && exchange == other.exchange))
}

data class AsyncQuestion(val id: String, val title: String, val options: List<String>)

data class AsyncQuestionRequest(
    val itemId: String,
    val sourceMessageId: String,
    val identity: RemoteTurnIdentity,
    val questions: List<AsyncQuestion>,
    val model: String? = null,
    val effort: String? = null,
) {
    init {
        require(itemId.isNotBlank() && sourceMessageId.isNotBlank() && questions.isNotEmpty())
        require(itemId.length <= 512 && itemId.all { it.code in 32..126 })
        require(questions.withIndex().all { (index, question) ->
            question.id == questionId(itemId, index) && question.title.isNotBlank() && question.options.all(String::isNotBlank)
        })
    }

    companion object {
        fun questionId(item: String, index: Int): String = questionJson.toJson(listOf("request_user_input_async", item, index))
    }
}

data class QuestionAnswer(val questionItemId: String, val question: String, val answer: String)

data class QuestionReply(val request: AsyncQuestionRequest, val answers: List<QuestionAnswer>) {
    init {
        require(answers.isNotEmpty() && answers.map(QuestionAnswer::questionItemId).distinct().size == answers.size)
        require(answers.all { answer -> answer.answer.isNotBlank() &&
            request.questions.any { it.id == answer.questionItemId && it.title == answer.question } })
    }

    fun messageText(): String = "$questionReplyStart\n${questionJson.toJson(answers)}\n$questionReplyEnd"
    fun toJson(): String = questionJson.toJson(this)

    companion object {
        fun fromAnswers(request: AsyncQuestionRequest, values: Map<String, String>): QuestionReply {
            require(values.keys.all { key -> request.questions.any { it.id == key } })
            return QuestionReply(request, request.questions.mapNotNull { question ->
                values[question.id]?.trim()?.takeIf(String::isNotBlank)?.let { QuestionAnswer(question.id, question.title, it) }
            })
        }

        fun parseJson(json: String): QuestionReply {
            val root = JsonParser.parseString(json).asJsonObject
            val value = root.getAsJsonObject("request")
            val identity = value.getAsJsonObject("identity")
            val request = AsyncQuestionRequest(value.requiredString("itemId"), value.requiredString("sourceMessageId"),
                RemoteTurnIdentity(identity.optionalString("working"), identity.optionalString("exchange"), identity.optionalString("turn"),
                    identity.get("chime")?.asInt), value.getAsJsonArray("questions").map { element ->
                    val question = element.asJsonObject
                    AsyncQuestion(question.requiredString("id"), question.requiredString("title"),
                        question.getAsJsonArray("options").map { it.asString })
                }, value.optionalString("model"), value.optionalString("effort"))
            return QuestionReply(request, root.getAsJsonArray("answers").map { element ->
                val answer = element.asJsonObject
                QuestionAnswer(answer.requiredString("questionItemId"), answer.requiredString("question"), answer.requiredString("answer"))
            })
        }
    }
}

data class PendingQuestions(val request: AsyncQuestionRequest, val answers: Map<String, String>) {
    val unanswered: List<AsyncQuestion> get() = request.questions.filterNot { it.id in answers }
}

fun questionAnswers(text: String): List<QuestionAnswer>? {
    val value = text.trim()
    if (!value.startsWith(questionReplyStart) || !value.endsWith(questionReplyEnd)) return null
    return runCatching {
        val root = JsonParser.parseString(value.substring(questionReplyStart.length, value.length - questionReplyEnd.length))
        val elements = if (root.isJsonArray) root.asJsonArray.toList() else listOf(root)
        require(elements.isNotEmpty())
        elements.map { element ->
            val answer = element.asJsonObject
            QuestionAnswer(answer.requiredString("questionItemId"), answer.requiredString("question"), answer.requiredString("answer"))
        }.also { answers -> require(answers.map(QuestionAnswer::questionItemId).distinct().size == answers.size) }
    }.getOrNull()
}

private val questionJson = GsonBuilder().disableHtmlEscaping().create()
private const val questionReplyStart = "<send_user_message_question_reply>"
private const val questionReplyEnd = "</send_user_message_question_reply>"
private fun JsonObject.requiredString(key: String): String = requireNotNull(optionalString(key))
private fun JsonObject.optionalString(key: String): String? = get(key)
    ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
