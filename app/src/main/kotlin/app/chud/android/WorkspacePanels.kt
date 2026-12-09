package app.chud.android

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

internal data class WorkspaceActivityAccess(val count: Int, val open: () -> Unit)
internal val LocalWorkspaceActivity = staticCompositionLocalOf<WorkspaceActivityAccess?> { null }

@Composable
internal fun WorkspaceActivityButton() {
    val activity = LocalWorkspaceActivity.current ?: return
    if (activity.count == 0) return
    BadgedBox(badge = { Badge(containerColor = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary) { Text(activity.count.toString()) } }) {
        WorkspaceIconButton(WorkspaceGlyph.USAGE, "Open activity", activity.open)
    }
}

/** Explicit, bounded secondary view. Closing it never cancels or dismisses an account operation. */
@Composable
internal fun WorkspacePanel(
    title: String,
    close: () -> Unit,
    tag: String,
    actions: @Composable () -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    val maximum = LocalConfiguration.current.screenHeightDp.dp * .72f
    val keyboard = LocalSoftwareKeyboardController.current
    val parentFocus = LocalFocusManager.current
    val editor = LocalComposerExpansionHost.current
    val selection = remember(editor) { editor?.captureSelection() }
    DisposableEffect(editor, selection) { onDispose { editor?.restoreSelection(selection) } }
    LaunchedEffect(Unit) { keyboard?.hide(); parentFocus.clearFocus() }
    val dismiss = { keyboard?.hide(); close() }
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val panelKeyboard = LocalSoftwareKeyboardController.current
        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
            Column(Modifier.widthIn(max = 640.dp).fillMaxWidth(.94f).heightIn(max = maximum)
                .imePadding().testTag(tag).mekPlate(role = MekPlateRole.FRAME, cut = 14.dp)
                .padding(12.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    WorkspaceIconButton(WorkspaceGlyph.CLOSE, "Close $title", { panelKeyboard?.hide(); dismiss() })
                }
                HorizontalDivider()
                Column(Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(rememberScrollState())
                    .padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
                actions()
            }
        }
    }
}
