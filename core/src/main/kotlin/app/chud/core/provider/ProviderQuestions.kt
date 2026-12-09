package app.chud.core.provider

import app.chud.core.AsyncQuestion
import app.chud.core.AsyncQuestionRequest
import app.chud.core.ConversationMessage
import app.chud.core.PendingQuestions
import app.chud.core.RemoteTurnIdentity
import com.google.gson.JsonElement
import com.google.gson.JsonObject

internal fun JsonObject.remoteTurnIdentity(): RemoteTurnIdentity? = RemoteTurnIdentity(
    questionString("working_turn_id"), questionString("turn_exchange_id"), questionString("turn_id"),
    get("chime_version")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber && it.asString in setOf("1", "2", "3") }?.asInt,
).takeIf { it.working != null || it.exchange != null || it.turn != null || it.chime != null }

internal fun JsonObject.asyncQuestionRequest(): AsyncQuestionRequest? = runCatching {
    if (getAsJsonObject("author")?.questionString("role") != "assistant") return null
    val metadata = get("metadata")?.takeIf(JsonElement::isJsonObject)?.asJsonObject ?: return null
    if (metadata.get("is_visually_hidden_from_conversation")?.let { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean && it.asBoolean } == true) return null
    val value = metadata.get("codex_request_user_input_async")?.takeIf(JsonElement::isJsonObject)?.asJsonObject ?: return null
    val item = requireNotNull(value.questionString("item_id"))
    AsyncQuestionRequest(item, requireNotNull(questionString("id")), metadata.remoteTurnIdentity() ?: RemoteTurnIdentity(),
        value.getAsJsonArray("questions").mapIndexed { index, element ->
            val question = element.asJsonObject
            AsyncQuestion(AsyncQuestionRequest.questionId(item, index), requireNotNull(question.questionString("title")),
                question.get("options")?.let { options -> options.asJsonArray.map { require(it.isJsonPrimitive && it.asJsonPrimitive.isString); it.asString } }.orEmpty())
        }, metadata.questionString("requested_model_slug") ?: metadata.questionString("model_slug"), metadata.questionString("thinking_effort"))
}.getOrNull()

/** Answer recognition and turn boundaries are derived from the actual selected ancestry. */
fun pendingQuestions(messages: List<ConversationMessage>): List<PendingQuestions> {
    val requests = linkedMapOf<String, AsyncQuestionRequest>()
    val answers = mutableMapOf<String, String>()
    var identity: RemoteTurnIdentity? = null
    for (message in messages) {
        if (message.authorRole == "user") {
            val addressesQuestion = message.questionReplies.any { answer -> requests.values.any { request ->
                request.questions.any { it.id == answer.questionItemId }
            } }
            val replies = message.questionReplies.filter { answer -> answer.answer.isNotBlank() && requests.values.any { request ->
                request.questions.any { it.id == answer.questionItemId && it.title == answer.question }
            } }
            if (addressesQuestion) for (answer in replies) answers[answer.questionItemId] = answer.answer
            else if (message.remoteTurn?.sharesWork(identity) != true) { requests.clear(); answers.clear() }
        }
        message.questionRequest?.let { request ->
            val previous = requests.put(request.itemId, request)
            // A changed question with the same wire ID requires a fresh explicit answer.
            for (question in request.questions) {
                if (previous != null && previous.questions.singleOrNull { it.id == question.id } != question) answers.remove(question.id)
            }
            val current = requests.values.flatMap { it.questions }.mapTo(hashSetOf(), AsyncQuestion::id)
            answers.keys.retainAll(current)
        }
        if (message.remoteTurn?.working != null || message.remoteTurn?.exchange != null) identity = message.remoteTurn
    }
    return requests.values.map { request -> PendingQuestions(request, answers.filterKeys { key -> request.questions.any { it.id == key } }) }
        .filter { it.unanswered.isNotEmpty() }
}

private fun JsonObject.questionString(key: String): String? = get(key)
    ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
