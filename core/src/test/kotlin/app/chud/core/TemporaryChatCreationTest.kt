package app.chud.core

import kotlin.test.*

class TemporaryChatCreationTest {
    @Test fun temporaryCreationChoiceCannotBeAppliedToAnExistingConversation() {
        val scope = TurnScope(ConversationKey("fixture-account", "fixture-workspace", "fixture-chat"), 2)
        for (personalized in listOf(null, false, true)) {
            val creation = TemporaryChatCreation(personalized)
            val request = TurnRequest("fixture-operation", scope, "fixture-parent", "Synthetic temporary request",
                TurnConfiguration("fixture-model", "high", true, null, temporaryChat = creation))
            assertEquals(creation, request.configuration?.temporaryChat)
            assertFailsWith<IllegalArgumentException> {
                request.copy(configuration = request.configuration?.copy(conversationId = "fixture-chat"))
            }
        }
    }
}
