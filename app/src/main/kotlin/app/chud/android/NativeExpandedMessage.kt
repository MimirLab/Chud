package app.chud.android

import androidx.compose.foundation.layout.*
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.text.TextRange

/** Native alternate view. Closing retains the originating editor; it is not a commit or Send. */
@Composable
internal fun ExpandedMessageWindow(
    title: String,
    tag: String,
    close: () -> Unit,
    actions: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    Dialog(onDismissRequest = close,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        ExpandedMessageSurface(title, tag, close, actions, content)
    }
}

@Composable
internal fun ExpandedMessageSurface(
    title: String, tag: String, close: () -> Unit,
    actions: @Composable RowScope.() -> Unit = {}, content: @Composable ColumnScope.() -> Unit,
) {
    Surface(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures {} }, color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).testTag(tag)) {
            MekToolbar(title={Text(title,Modifier.semantics{heading()},style=MaterialTheme.typography.titleLarge,
                maxLines=2,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)},actions={
                actions()
                TextButton(onClick=close,modifier=Modifier.heightIn(min=48.dp)){Text("Done")}
            })
            Column(Modifier.weight(1f).widthIn(max = 900.dp).fillMaxWidth().align(Alignment.CenterHorizontally), content = content)
        }
    }
}

internal class ComposerExpansionHost {
    class Selection(val field: TextFieldState, val text: String, val range: TextRange)
    private var focused: TextFieldState? = null
    var pendingSelection by mutableStateOf<Selection?>(null)
        private set
    fun focus(field: TextFieldState, focused: Boolean) {
        if (focused) this.focused = field else if (this.focused === field) this.focused = null
    }
    fun captureSelection(): Selection? = pendingSelection ?: focused?.let { Selection(it, it.text.toString(), it.selection) }
    fun restoreSelection(value: Selection?) { if (value != null) pendingSelection = value }
    fun restored(value: Selection) { if (pendingSelection === value) pendingSelection = null }
    fun forget(owner: TextFieldState) { if (focused === owner) focused = null; dismiss(owner) }
    class View(val owner: TextFieldState, val close: () -> Unit, val content: @Composable () -> Unit)
    var current by mutableStateOf<View?>(null)
        private set
    fun open(owner: TextFieldState, close: () -> Unit, content: @Composable () -> Unit) { current = View(owner, close, content) }
    fun dismiss(owner: TextFieldState) { if (current?.owner === owner) current = null }
}

internal val LocalComposerExpansionHost = staticCompositionLocalOf<ComposerExpansionHost?> { null }

/** Keep the editor in this composition/window so its running effects are not restarted. */
@Composable
internal fun NativeComposerExpansionHost(content: @Composable () -> Unit) {
    val host = remember { ComposerExpansionHost() }
    val selection = host.pendingSelection
    LaunchedEffect(selection) {
        if (selection != null) {
            withFrameNanos { }
            if (selection.field.text.contentEquals(selection.text)) selection.field.edit { this.selection = selection.range }
            host.restored(selection)
        }
    }
    CompositionLocalProvider(LocalComposerExpansionHost provides host) {
        Box(Modifier.fillMaxSize()) {
            Box(if (host.current == null) Modifier else Modifier.clearAndSetSemantics {}) { content() }
            host.current?.let { view ->
                BackHandler(onBack = view.close)
                view.content()
            }
        }
    }
}
