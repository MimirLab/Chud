package app.chud.core

import com.google.gson.GsonBuilder
import com.google.gson.JsonParser

/** Frozen intent for a control input to an existing task, independent of its output stream. */
data class TurnSteering(
    val conversation: String,
    val anchor: String,
    val sourceNode: String,
    val sourceMessage: String,
    val identity: RemoteTurnIdentity,
    val promptNode: String = sourceNode,
    val promptMessage: String = sourceMessage,
    val streamProof: SteeringStreamProof? = null,
) {
    init {
        require(listOf(conversation, anchor, sourceNode, sourceMessage, promptNode, promptMessage).all { it.validControlId() })
        require(identity.chime in 1..3)
        require(identity.chime != 3 || identity.turn?.validControlId() == true)
        require(listOf(identity.working, identity.exchange, identity.turn).all { it == null || it.validControlId() })
        streamProof?.let { proof ->
            require(sourceNode == promptNode && sourceMessage == promptMessage && proof.identity == identity)
            require(proof.sourceMessage != promptMessage)
        }
    }

    val asyncTaskId: String get() = if (identity.chime == 2) "pro" else "thinking"
    val sourceIdentity: RemoteTurnIdentity get() = streamProof?.promptIdentity ?: identity
    fun toJson(): String = steeringJson.toJson(this)

    /** Metadata actually carried by the provider's steering input, rather than optimistic state. */
    fun acceptsIdentity(received: RemoteTurnIdentity?): Boolean = received != null && received.chime == identity.chime &&
        (identity.chime != 3 || received.turn == identity.turn) &&
        (identity.exchange == null || received.exchange == identity.exchange)

    companion object {
        fun parseJson(json: String): TurnSteering {
            val root = JsonParser.parseString(json).asJsonObject
            val id = root.getAsJsonObject("identity")
            fun value(key: String) = id.get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
            return TurnSteering(root.get("conversation").asString, root.get("anchor").asString,
                root.get("sourceNode").asString, root.get("sourceMessage").asString,
                RemoteTurnIdentity(value("working"), value("exchange"), value("turn"), id.get("chime").asInt),
                root.get("promptNode")?.asString ?: root.get("sourceNode").asString,
                root.get("promptMessage")?.asString ?: root.get("sourceMessage").asString,
                root.getAsJsonObject("streamProof")?.let { proof ->
                    fun identity(key: String): RemoteTurnIdentity {
                        val record = proof.getAsJsonObject(key)
                        fun text(name: String) = record.get(name)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
                        return RemoteTurnIdentity(text("working"), text("exchange"), text("turn"), record.get("chime")?.asInt)
                    }
                    SteeringStreamProof(proof.get("sourceMessage").asString, identity("identity"), identity("promptIdentity"))
                })
        }
    }
}

/** Only structural version/task fields are retained from a scoped live message, never its body. */
data class SteeringStreamProof(val sourceMessage: String, val identity: RemoteTurnIdentity, val promptIdentity: RemoteTurnIdentity) {
    init {
        require(sourceMessage.validControlId() && identity.sameTask(identity))
        require(listOf(promptIdentity.working, promptIdentity.exchange, promptIdentity.turn).all { it == null || it.validControlId() })
        // The initial prompt's turn ID has a different namespace from the protocol's task ID.
        // Join by the provider's exchange AND the native operation-scoped live channel.
        require(promptIdentity.chime in setOf(null, 3))
        require(promptIdentity.chime != 3 || identity.turn == promptIdentity.turn)
        require(identity.exchange != null && identity.exchange == promptIdentity.exchange)
        require(identity.working == null || promptIdentity.working == null || identity.working == promptIdentity.working)
    }
}

private fun String.validControlId(): Boolean = isNotBlank() && length <= 256 && all { it.code in 33..126 }
private val steeringJson = GsonBuilder().disableHtmlEscaping().create()
