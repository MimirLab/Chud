package app.chud.core.provider

import com.google.gson.JsonObject

enum class InstructionField(val parameter: String, val maxLength: Int) {
    INSTRUCTIONS("traits_model_message", 5_000),
    NAME("name_user_message", 1_500),
    ROLE("role_user_message", 1_500),
    ABOUT("other_user_message", 1_500),
}

data class ProviderInstructions(val enabled: Boolean?, val entries: Map<InstructionField, String>) {
    operator fun get(field: InstructionField): String = entries[field].orEmpty()
}

enum class InstructionsUpdateOutcome { CONFIRMED, CONFLICT, DECLINED, UNCONFIRMED }

data class ProviderInstructionsUpdate(val outcome: InstructionsUpdateOutcome, val observed: ProviderInstructions?)

data class ProviderMemorySettings(val unified: Boolean?, val saved: Boolean?, val history: Boolean?)
data class ProviderSavedMemory(val id: String, val text: String)
data class ProviderSavedMemories(val items: List<ProviderSavedMemory>, val usagePercent: Int?)

fun ProviderResponse.instructions(): ProviderInstructions = payload.instructions()

fun ProviderResponse.instructionsUpdate(): ProviderInstructionsUpdate {
    val outcome = when (payload.string("outcome")) {
        "confirmed" -> InstructionsUpdateOutcome.CONFIRMED
        "conflict" -> InstructionsUpdateOutcome.CONFLICT
        "declined" -> InstructionsUpdateOutcome.DECLINED
        "unconfirmed" -> InstructionsUpdateOutcome.UNCONFIRMED
        else -> error("Unknown instructions update result")
    }
    val observed = payload.get("observed")?.takeIf { it.isJsonObject }?.asJsonObject?.instructions()
    require(outcome == InstructionsUpdateOutcome.UNCONFIRMED || observed != null)
    return ProviderInstructionsUpdate(outcome, observed)
}

fun ProviderResponse.memorySettings(): ProviderMemorySettings =
    ProviderMemorySettings(payload.boolean("m3m"), payload.boolean("sunshine"), payload.boolean("moonshine"))

fun ProviderResponse.savedMemories(): ProviderSavedMemories {
    val items = requireNotNull(payload.array("items")).map { row ->
        val entry = row.asJsonObject
        val id = requireNotNull(entry.string("id")).also { require(it.isNotBlank()) }
        ProviderSavedMemory(id, requireNotNull(entry.string("text")))
    }.distinctBy(ProviderSavedMemory::id)
    val used = payload.nonnegativeNumber("used")
    val capacity = payload.nonnegativeNumber("capacity")?.takeIf { it > 0 }
    val percentage = if (used != null && capacity != null) (100 * (used / capacity)).coerceAtMost(100.0).toInt() else null
    return ProviderSavedMemories(items, percentage)
}

private fun JsonObject.nonnegativeNumber(name: String): Double? =
    get(name)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asDouble
        ?.takeIf { it.isFinite() && it >= 0 }

private fun JsonObject.instructions(): ProviderInstructions {
    val enabled = boolean("enabled")
    val entries = InstructionField.entries.mapNotNull { field -> string(field.parameter)?.let { field to it } }.toMap()
    require(enabled != null || entries.isNotEmpty())
    return ProviderInstructions(enabled, entries)
}
