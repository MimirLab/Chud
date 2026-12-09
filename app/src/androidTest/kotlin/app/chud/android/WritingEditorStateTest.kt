package app.chud.android

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.ui.text.TextRange
import app.chud.core.provider.WritingLibraryVersion
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalFoundationApi::class)
class WritingEditorStateTest {
    @Test fun programmaticFormattingIsOneNativeUndoStepAndKeepsUnicodeSelection() = runBlocking { withContext(Dispatchers.Main) {
        val editor = WritingEditorState(); editor.open("🛠 draft", null)
        editor.field.edit { selection = TextRange(8, 3) }
        editor.inline("**"); assertEquals("🛠 **draft**", editor.field.text.toString()); assertTrue(editor.field.undoState.canUndo)
        editor.field.undoState.undo(); assertEquals("🛠 draft", editor.field.text.toString())
        editor.field.undoState.redo(); assertEquals("🛠 **draft**", editor.field.text.toString())
        editor.inline("**"); assertEquals("🛠 draft", editor.field.text.toString())
        editor.close(); assertEquals("", editor.field.text.toString()); assertFalse(editor.field.undoState.canUndo)
    } }
    @Test fun multilineFormattingDoesNotIncludeAnUnselectedNextLineAndTogglesCleanly() = runBlocking { withContext(Dispatchers.Main) {
        val editor = WritingEditorState(); editor.open("First\nSecond\nThird", null)
        editor.field.edit { selection = TextRange(0, 13) }; editor.lines("- ")
        assertEquals("- First\n- Second\nThird", editor.field.text.toString())
        editor.lines("- "); assertEquals("First\nSecond\nThird", editor.field.text.toString())
        editor.field.undoState.undo(); assertEquals("- First\n- Second\nThird", editor.field.text.toString())
    } }
    @Test fun acknowledgedSnapshotAdvancesTheBaseWithoutReplacingLaterTypingOrOldHydration() = runBlocking { withContext(Dispatchers.Main) {
        val editor = WritingEditorState(); val v1 = WritingLibraryVersion("file-old", 1); val v2 = WritingLibraryVersion("file-saved", 2)
        editor.open("Base", v1); editor.observe("Base", v1)
        editor.field.edit { replace(0, length, "Submitted plus later typing") }
        editor.saved("Submitted", v2); editor.observe("Base", v1)
        assertFalse(editor.remoteChanged); assertTrue(editor.dirty); assertEquals(v2, editor.version)
        editor.observe("Submitted", v2); assertFalse(editor.remoteChanged); assertTrue(editor.dirty)
        editor.observe("Other device", v2.copy(file = "file-next", number = 3)); assertTrue(editor.remoteChanged)
        assertEquals("Submitted plus later typing", editor.field.text.toString())
    } }
    @Test fun italicAndBoldToggleIndependentlyWithoutErasingEachOther() = runBlocking { withContext(Dispatchers.Main) {
        val editor = WritingEditorState(); editor.open("Draft", null)
        editor.field.edit { selection = TextRange(0, length) }; editor.inline("**"); editor.inline("*")
        assertEquals("***Draft***", editor.field.text.toString())
        editor.inline("**"); assertEquals("*Draft*", editor.field.text.toString())
        editor.inline("*"); assertEquals("Draft", editor.field.text.toString())
        editor.field.undoState.undo(); assertEquals("*Draft*", editor.field.text.toString())
    } }
}
