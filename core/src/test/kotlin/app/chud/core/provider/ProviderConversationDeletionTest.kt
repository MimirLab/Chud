package app.chud.core.provider

import kotlin.test.*

class ProviderConversationDeletionTest {
    private val id = "00000000-0000-4000-8000-000000000076"
    private fun packet(fields: String) = ProviderResponse.parse("""{"scope":"${"a".repeat(64)}","payload":{$fields}}""")
    @Test fun exactTargetAndExplicitDeletedStateAreRequired() {
        assertTrue(packet(""""id":"$id","state":"deleted"""").conversationDeleted(id))
        assertFalse(packet(""""id":"$id","state":"present"""").conversationDeleted(id))
        assertFails { packet(""""id":"00000000-0000-4000-8000-000000000077","state":"deleted"""").conversationDeleted(id) }
        assertFails { packet(""""id":"$id","state":"missing"""").conversationDeleted(id) }
    }
    @Test fun fileCapabilityRequiresABoolean() {
        assertTrue(packet(""""delete_files_available":true""").conversationDeleteFilesAvailable())
        assertFalse(packet(""""delete_files_available":false""").conversationDeleteFilesAvailable())
        for (value in listOf("null", "1", "\"true\"")) assertFails { packet("\"delete_files_available\":$value").conversationDeleteFilesAvailable() }
    }
}
