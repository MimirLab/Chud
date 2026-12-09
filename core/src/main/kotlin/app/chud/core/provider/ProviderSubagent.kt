package app.chud.core.provider

/** A displayed source on an exact parent branch, not a receipt for a past agent turn. */
data class ProviderSubagentSource(
    val conversation: String, val head: String, val node: String, val message: String,
    val thread: String, val event: String,
)
data class ProviderSubagentMessage(val id: String?, val phase: String?, val text: String)
data class ProviderSubagentTurn(val id: String?, val status: String?, val messages: List<ProviderSubagentMessage>)
data class ProviderSubagentSnapshot(val scope: String, val source: ProviderSubagentSource, val turns: List<ProviderSubagentTurn>)

fun ProviderResponse.subagentTurns(expected: ProviderSubagentSource): ProviderSubagentSnapshot {
    val source = requireNotNull(payload.get("source")?.takeIf { it.isJsonObject }?.asJsonObject)
    require(listOf("conversation" to expected.conversation, "head" to expected.head, "node" to expected.node,
        "message" to expected.message, "thread" to expected.thread, "event" to expected.event).all { (key, value) -> source.string(key) == value })
    val result = requireNotNull(payload.get("result")?.takeIf { it.isJsonObject }?.asJsonObject)
    val turns = requireNotNull(result.array("data")).also { require(it.size() <= 1) }.map { element ->
        val turn = element.asJsonObject
        val items = requireNotNull(turn.array("items")).also { require(it.size() <= 4096) }
        val seen = mutableSetOf<String>()
        val messages = items.mapNotNull { item ->
            val row = item.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
            // Match the first-party panel's display-message contract. Analysis and
            // arbitrary reasoning/tool payloads never become an assistant response.
            if (row.string("type") != "agentMessage") return@mapNotNull null
            val phase = row.string("phase")
            if (row.has("phase") && !row["phase"].isJsonNull && phase == null) return@mapNotNull null
            if (phase != null && phase !in setOf("commentary", "final_answer")) return@mapNotNull null
            val text = row.string("text")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            require(text.length <= 512 * 1024)
            val id = row.string("id")?.also { require(it.isNotBlank() && it.length <= 512 && seen.add(it)) }
            ProviderSubagentMessage(id, phase, text)
        }
        ProviderSubagentTurn(turn.string("id"), turn.string("status"), messages)
    }
    return ProviderSubagentSnapshot(scope, expected, turns)
}
