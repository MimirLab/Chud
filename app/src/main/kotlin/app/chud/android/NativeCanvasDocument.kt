package app.chud.android

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.chud.core.provider.*
import kotlinx.coroutines.*

internal fun CanvasTarget?.sameCanvasBinding(other: CanvasTarget?): Boolean = this === other || this != null && other != null &&
    copy(head = other.head, sourceDigest = other.sourceDigest) == other

/** One open Canvas body, without a resource inventory or durable content cache. */
internal class CanvasDocumentSession(private val read: suspend (CanvasTarget, String?) -> CanvasDocument) {
    var target by mutableStateOf<CanvasTarget?>(null); private set
    var observation by mutableStateOf<CanvasDocument?>(null); private set
    var busy by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null); private set
    private var epoch = 0L
    private var serial = 0L
    fun bind(value: CanvasTarget?) {
        val old = target; target = value
        if (old?.copy(head = value?.head ?: old.head) == value) return
        epoch++; serial++; busy = false; error = null
        if (!old.sameCanvasBinding(value)) observation = null
    }
    suspend fun refresh() {
        val source = target ?: return
        if (busy) return
        val token = epoch; val request = ++serial; val previous = observation
        busy = true; error = null
        try {
            val value = read(source, previous?.digest)
            if (token != epoch || request != serial) return
            check(value.document == source.document)
            if (value.content == null) check(previous != null && previous.digest == value.digest && previous.content != null)
            observation = if (value.content == null) value.copy(content = previous?.content) else value
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) {
            if (token != epoch || request != serial) return
            if (failure is ProviderReadFailure && failure.code in setOf(401, 403, 404, 409, 410, 413, 423)) observation = null
            error = if (failure is ProviderReadFailure && failure.code == 413) "This Canvas document is larger than Chud can open here."
                else if (observation != null) "Couldn’t refresh Canvas. Showing the last loaded document."
                else "Couldn’t load this Canvas document. Try again."
        } finally { if (token == epoch && request == serial) busy = false }
    }
}

@Composable
internal fun NativeCanvasCard(reference: CanvasReference, open: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 12.dp).mekPlate(role = MekPlateRole.INSET, cut = 10.dp).padding(12.dp),
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(if (reference.type?.startsWith("code/") == true) "Canvas code" else "Canvas document",
                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(reference.title?.takeIf(String::isNotBlank) ?: "Untitled Canvas", style = MaterialTheme.typography.titleMedium,
                maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
        TextButton(onClick = open) { Text("Open Canvas") }
    }
}

@Composable
internal fun NativeCanvasDocument(reference: CanvasReference, load: suspend (CanvasTarget, String?) -> CanvasDocument,
    openLink: (String) -> Unit, close: () -> Unit) {
    val context = LocalContext.current
    val jobs = rememberCoroutineScope()
    val read by rememberUpdatedState(load)
    val source by rememberUpdatedState(reference.target)
    val session = remember { CanvasDocumentSession { target, known -> read(target, known) } }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    SideEffect { session.bind(reference.target) }
    DisposableEffect(session) { onDispose { session.bind(null) } }
    // This legacy endpoint returns the conversation's whole document list. Refresh on visit,
    // foreground return, source change or explicit action; do not create a background poller.
    LaunchedEffect(reference.target.copy(head = ""), lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { session.bind(source); session.refresh(); awaitCancellation() }
    }
    val current = session.observation.takeIf { session.target.sameCanvasBinding(reference.target) }
    val body = current?.content
    val title = current?.title?.takeIf(String::isNotBlank) ?: reference.title?.takeIf(String::isNotBlank) ?: "Canvas document"
    val type = current?.type ?: reference.type ?: "document"
    var capture by remember { mutableStateOf<ReplyFileCapture?>(null) }
    var busy by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    val chooseLocation = rememberLauncherForActivityResult(SaveReplyFile()) { uri ->
        val ready = capture
        if (uri == null || ready == null) { ready?.close(); capture = null; busy = false }
        else jobs.launch {
            try { ready.save(context, uri); notice = "Canvas downloaded." }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { notice = "Couldn’t save Canvas. Choose Download to try again." }
            finally { ready.close(); capture = null; busy = false }
        }
    }
    DisposableEffect(Unit) { onDispose { capture?.close(); capture = null } }
    ExpandedMessageWindow(title, "canvas_document", close, actions = {
        WorkspaceIconButton(WorkspaceGlyph.REFRESH, "Refresh Canvas", { jobs.launch { session.refresh() } }, !session.busy)
        WorkspaceIconButton(WorkspaceGlyph.COPY, "Copy Canvas", { if (body != null) copyChatText(context, "Canvas document", body) }, body != null)
        WorkspaceIconButton(WorkspaceGlyph.DOWNLOAD, "Download Canvas", {
            if (body != null && !busy) {
                busy = true; notice = null
                jobs.launch {
                    try {
                        val ready = ReplyFileCapture(context); capture = ready
                        withContext(Dispatchers.IO) { ready.write(body.toByteArray(Charsets.UTF_8)) }
                        val (extension, mime) = canvasDownloadType(type)
                        chooseLocation.launch(ReplySaveName("$title.$extension", mime))
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { capture?.close(); capture = null; busy = false; notice = "Couldn’t prepare the Canvas download." }
                }
            }
        }, body != null && !busy)
    }) {
        if (busy || session.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        Text("Canvas · Read only", Modifier.padding(horizontal = 18.dp, vertical = 8.dp), style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        session.error?.let { Text(it, Modifier.padding(horizontal = 18.dp, vertical = 8.dp)) }
        notice?.let { Text(it, Modifier.padding(horizontal = 18.dp, vertical = 8.dp)) }
        if (body != null) SelectionContainer(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(18.dp)) {
            when {
                body.isEmpty() -> Text("This Canvas document is empty.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                type == "document" -> NativeMarkdown(body, { href ->
                    if (href.startsWith("sandbox:")) notice = "Canvas file downloads aren’t available here yet." else openLink(href)
                }, tableOwner = "canvas:${reference.target.document}")
                else -> CodePanel(body, type.removePrefix("code/").takeIf(String::isNotBlank))
            }
        } else Spacer(Modifier.weight(1f))
    }
}

internal fun canvasDownloadType(type: String): Pair<String, String> {
    if (type == "document") return "md" to "text/markdown"
    val extensions = mapOf("python" to "py", "javascript" to "js", "typescript" to "ts", "react" to "jsx", "kotlin" to "kt",
        "csharp" to "cs", "bash" to "sh", "rust" to "rs", "ruby" to "rb", "objectivec" to "m")
    val language = type.removePrefix("code/")
    val extension = if (type.startsWith("code/")) extensions[language] ?: language.takeIf { it.matches(Regex("[a-z0-9]{1,16}")) } else null
    return (extension ?: "txt") to "text/plain"
}
