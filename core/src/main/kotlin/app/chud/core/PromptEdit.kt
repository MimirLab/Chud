package app.chud.core

import com.google.gson.JsonObject
import com.google.gson.JsonParser

enum class PromptEditMode { CHAT_BRANCH, WORK_FOLLOWUP }

/** An exact, reviewable source snapshot. It is encrypted with the pending request. */
data class PromptEdit(
    val conversation: String,
    val head: String,
    val node: String,
    val message: String,
    val parent: String,
    val source: String,
    val mode: PromptEditMode = PromptEditMode.CHAT_BRANCH,
) {
    val submissionParent: String get() = if (mode == PromptEditMode.WORK_FOLLOWUP) node else parent
    init {
        require(listOf(conversation, head, node, message, parent).all { it.isNotBlank() && it.length <= 256 })
        require(source.length <= 512 * 1024 && JsonParser.parseString(source).isJsonObject)
        require(mode != PromptEditMode.WORK_FOLLOWUP || node == message)
    }

    fun toJson(): String = JsonObject().apply {
        addProperty("conversation", conversation); addProperty("head", head); addProperty("node", node)
        addProperty("message", message); addProperty("parent", parent); addProperty("source", source)
        addProperty("mode", mode.name)
    }.toString()

    companion object {
        fun parseJson(json: String): PromptEdit = JsonParser.parseString(json).asJsonObject.let {
            PromptEdit(it["conversation"].asString, it["head"].asString, it["node"].asString,
                it["message"].asString, it["parent"].asString, it["source"].asString,
                it["mode"]?.asString?.let(PromptEditMode::valueOf) ?: PromptEditMode.CHAT_BRANCH)
        }
    }
}

data class EditablePrompt(val text: String, val source: String)
