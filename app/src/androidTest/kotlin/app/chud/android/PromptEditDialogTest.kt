package app.chud.android

import androidx.activity.ComponentActivity
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.chud.core.*
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class PromptEditDialogTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun changedOriginalRequiresReviewAndRetainsTheTypedEdit() {
        val target = PromptEdit("conversation", "head", "node", "message", "parent", "{}")
        val original = ConversationMessage("node", "revision", "parent", emptyList(), authorRole = "user",
            editablePrompt = EditablePrompt("Original fixture", "{}"))
        val updated = original.copy(editablePrompt = EditablePrompt("Changed fixture", "{\"changed\":true}"))
        var draft by mutableStateOf(PromptEditDraft(target, original))
        var current by mutableStateOf(false)
        var sent: String? = null
        compose.setContent {
            ChudTheme() {
                NativePromptEdit(draft, current, true, updated, review = {
                    val replacement = PromptEditDraft(target.copy(source = updated.editablePrompt!!.source), updated)
                    replacement.field.setTextAndPlaceCursorAtEnd(draft.field.text.toString())
                    draft = replacement
                    current = true
                }, dismiss = {}, send = { sent = draft.field.text.toString() })
            }
        }
        compose.onNodeWithTag("edit_prompt_field").performTextReplacement("Keep my typed correction")
        compose.onNodeWithTag("edit_prompt_send").assertIsNotEnabled()
        compose.onNodeWithText("Review updated original").performClick()
        compose.onNodeWithText("Changed fixture").assertIsDisplayed()
        compose.onNodeWithText("Keep my edit").performClick()
        compose.onNodeWithTag("edit_prompt_field").assertTextContains("Keep my typed correction")
        compose.onNodeWithTag("edit_prompt_send").assertIsEnabled().performClick()
        assertEquals("Keep my typed correction", sent)
    }
}
