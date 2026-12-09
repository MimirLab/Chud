package app.chud.core.provider

import kotlin.test.*

class TemporaryChatPersonalizationTest {
    private fun read(fields: String) = ProviderResponse.parse("""{"scope":"${"a".repeat(64)}","payload":{$fields}}""").temporaryChatPersonalization()
    @Test fun onlyAnOfferedChoiceCanHaveAPersonalizedDefault() {
        for (default in listOf(false, true)) assertEquals(TemporaryChatPersonalization(true, default),
            read(""""personalization_available":true,"default_personalized":$default"""))
        assertEquals(TemporaryChatPersonalization(false, false), read(""""personalization_available":false,"default_personalized":false"""))
        assertFailsWith<IllegalArgumentException> { read(""""personalization_available":false,"default_personalized":true""") }
    }
    @Test fun missingOrMalformedFlagsDoNotBecomeDefaults() {
        for (fields in listOf("", """"personalization_available":true""", """"personalization_available":"true","default_personalized":false""",
            """"personalization_available":true,"default_personalized":null""")) assertFailsWith<IllegalArgumentException> { read(fields) }
    }
}
