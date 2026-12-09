package app.chud.android

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.chud.core.provider.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** Four visible prefixes per reader, discarded offscreen/background/detail view. No durable cache. */
@Composable
internal fun NativeWritingPreview(
    target: WritingLibraryTarget?,
    permits: Semaphore,
    active: Boolean,
    load: suspend (WritingLibraryTarget, WritingLibraryVersion?) -> WritingLibraryPreview,
    openLink: (String) -> Unit,
) {
    val read by rememberUpdatedState(load)
    val currentTarget by rememberUpdatedState(target)
    val currentActive by rememberUpdatedState(active)
    var visible by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    val currentlyVisible by rememberUpdatedState(visible)
    val session = remember { WritingLibrarySession { source, known -> read(source, known) } }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // Freeze the demand that keyed this effect. Layout may update `visible` before
    // that composition's coroutine starts; reading it again would start an obsolete visit.
    val demand = active && visible && target != null
    SideEffect { session.bind(if (active && visible) target else null) }
    DisposableEffect(session) { onDispose { session.bind(null) } }
    LaunchedEffect(target?.copy(head = ""), permits, demand, lifecycle, refresh) {
        try {
            if (demand) lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                try { permits.withPermit {
                    while (true) {
                        session.bind(currentTarget); session.refresh(); delay(15_000)
                    }
                } } finally {
                    if (!currentlyVisible || !currentActive || !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) session.bind(null)
                }
            }
        } finally { if (!currentlyVisible || !currentActive) session.bind(null) }
    }
    val observation = session.observation.takeIf { active && visible && session.target.sameLibraryBinding(target) }
    Column(Modifier.fillMaxWidth().testTag("writing_library_preview").onGloballyPositioned {
        val bounds = it.boundsInWindow()
        visible = bounds.width > 0 && bounds.height > 0
    }, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (session.busy && observation == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        Text(session.error ?: if (observation != null) "Current Library preview · Open for the full document" else if (target == null)
            "This document is still arriving." else "Loading current preview…", style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        observation?.content?.let { body ->
            // A prefix has no original-message citation, image or sandbox-file authority.
            NativeMarkdown(body, openLink, writing = true)
            if (observation.truncated) Text("More in the full document", style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (session.error != null) TextButton(onClick = { refresh++ }, enabled = active && visible && target != null && !session.busy) { Text("Retry preview") }
    }
}
