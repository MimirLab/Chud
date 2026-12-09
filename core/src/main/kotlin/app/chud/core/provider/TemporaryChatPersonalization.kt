package app.chud.core.provider

/** The signed-in account's offered choice and remembered first-party default, not a retention grant. */
data class TemporaryChatPersonalization(val available: Boolean, val defaultPersonalized: Boolean) {
    init { require(available || !defaultPersonalized) }
}

fun ProviderResponse.temporaryChatPersonalization() = TemporaryChatPersonalization(
    requireNotNull(payload.boolean("personalization_available")),
    requireNotNull(payload.boolean("default_personalized")),
)
