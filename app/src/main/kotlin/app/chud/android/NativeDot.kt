package app.chud.android

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.chud.core.provider.ProviderDot
import app.chud.core.provider.messageTarget
import kotlinx.coroutines.delay
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@Composable
internal fun NativeDotWorkspace(workspace: NativeWorkspaceState, openLink: (String) -> Unit) {
    val dot = workspace.dot
    val account=workspace.accountScope?:return
    val generation=workspace.workspaceGeneration
    val context=LocalContext.current
    val jobs=rememberCoroutineScope()
    val sender=remember(account,generation) { DotSendSession(account,DotSendJournal(context),jobs,
        {intent,grant->workspace.sendDot(intent,generation,grant)}, {intent,receipt->workspace.dotDelivery(intent,generation,receipt)},
        {dot.isOpen && workspace.accountScope==account && workspace.workspaceGeneration==generation},
        {target->dot.snapshot?.let { it.sendAvailable && !it.paused && it.identity.messageTarget()==target }==true},dot::refresh) }
    LaunchedEffect(sender){sender.restore()}
    DisposableEffect(sender){onDispose{sender.close()}}
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(dot, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            try { while (true) { dot.refresh(); delay(10_000) } }
            finally { dot.pause() }
        }
    }
    Dialog(onDismissRequest = dot::close,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(Modifier.fillMaxSize().testTag("dot_workspace")) {
            Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                MekToolbar(leading={WorkspaceIconButton(WorkspaceGlyph.BACK,"Close Dot",dot::close,plated=true)},
                    title={Text(dot.snapshot?.name?:"Your Dot",style=MaterialTheme.typography.titleLarge,maxLines=2,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)},
                    actions={TextButton(onClick=dot::refresh,enabled=!dot.refreshing,modifier=Modifier.heightIn(min=48.dp)) {
                        WorkspaceIcon(WorkspaceGlyph.REFRESH);Spacer(Modifier.width(6.dp));Text("Refresh")
                    }})
                if (dot.refreshing) LinearProgressIndicator(Modifier.fillMaxWidth())
                dot.error?.let { Text(it, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error) }
                val snapshot = dot.snapshot
                if (snapshot != null) key(snapshot.identity.messageTarget()) { DotMessages(snapshot, openLink) }
                else if (!dot.refreshing && dot.error == null) Text("Your Dot’s messages will appear here.", Modifier.padding(20.dp))
                DotComposer(sender,snapshot)
            }
        }
    }
}

@Composable
private fun ColumnScope.DotMessages(dot: ProviderDot, openLink: (String) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(if (dot.paused) "Paused" else "Not paused", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.secondary)
    }
    val list = rememberLazyListState()
    LaunchedEffect(dot.messages.lastOrNull()?.id) {
        val last = list.layoutInfo.visibleItemsInfo.lastOrNull()?.index
        if (last == null || last >= list.layoutInfo.totalItemsCount - 2) {
            if (dot.messages.isNotEmpty()) list.scrollToItem(dot.messages.size)
        }
    }
    LazyColumn(state = list, modifier = Modifier.weight(1f).fillMaxWidth().testTag("dot_messages"),
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
        if (dot.messages.isEmpty()) item { Text("No recent messages.") }
        else item { Text("Recent messages", style = MaterialTheme.typography.labelMedium) }
        items(dot.messages, key = { it.id }) { message ->
            Column(Modifier.fillMaxWidth().testTag("dot_message_${message.id}")) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (message.sender == dot.identity.owner) "You" else "Participant",
                        Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                    Text(DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT).withZone(ZoneId.systemDefault()).format(message.createdAt),
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                SelectionContainer {
                    val text = message.text
                    if (text != null) NativeMarkdown(text, openLink)
                    else Text("This message contains content Chud can’t display yet.")
                }
                message.attachments.forEachIndexed { index, attachment ->
                    Surface(Modifier.fillMaxWidth().padding(top = 6.dp), color = MaterialTheme.colorScheme.surfaceContainer,
                        shape = MaterialTheme.shapes.medium) {
                        Text(attachment.name?.takeIf { it.isNotBlank() } ?: "Attachment ${index + 1}", Modifier.padding(12.dp))
                    }
                }
            }
        }
        if (dot.nextCursor != null || dot.messages.size == 32) item {
            Text("Showing the latest available messages. Older messages aren’t available in Chud yet.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    HorizontalDivider()
    Text("Task controls and calls are still being added.", Modifier.padding(16.dp),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun DotComposer(sender: DotSendSession, dot: ProviderDot?) {
    Column(Modifier.fillMaxWidth().imePadding().padding(horizontal=16.dp,vertical=8.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
        sender.notice?.let{Text(it,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)}
        val pending=sender.pending
        if(pending!=null&&!pending.terminal) Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            if(pending.phase==DotSendPhase.READY) {
                TextButton(onClick=sender::retryReady,enabled=!sender.busy){Text("Try sending")}
                TextButton(onClick=sender::cancelReady,enabled=!sender.busy){Text("Cancel unsent message")}
            } else {
                TextButton(onClick=sender::check,enabled=!sender.busy){Text("Check delivery")}
                TextButton(onClick=sender::dismiss,enabled=!sender.busy){Text("Dismiss delivery warning")}
            }
        }
        Row(verticalAlignment=Alignment.Bottom,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(sender.draft,{sender.draft=it},Modifier.weight(1f).testTag("dot_composer"),
                placeholder={Text("Message your Dot…")},minLines=1,maxLines=5)
            WorkspaceIconButton(WorkspaceGlyph.SEND,"Send to Dot",{dot?.let{sender.submit(it.identity.messageTarget())}},
                enabled=dot?.sendAvailable==true&&!dot.paused&&!sender.busy&&!sender.loading&&sender.draft.isNotBlank()&&pending?.terminal!=false)
        }
        if(dot?.paused==true)Text("Your Dot is paused.",style=MaterialTheme.typography.bodySmall)
    }
}
