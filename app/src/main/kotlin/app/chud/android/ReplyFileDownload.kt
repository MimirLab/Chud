package app.chud.android

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.StatFs
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.chud.core.downloadName
import java.io.File
import java.io.RandomAccessFile
import kotlinx.coroutines.*

internal data class ReplySaveName(val name: String, val mime: String)
internal class SaveReplyFile : ActivityResultContract<ReplySaveName, Uri?>() {
    override fun createIntent(context: Context, input: ReplySaveName) = Intent(Intent.ACTION_CREATE_DOCUMENT)
        .addCategory(Intent.CATEGORY_OPENABLE).setType(input.mime).putExtra(Intent.EXTRA_TITLE, downloadName(input.name))
    override fun parseResult(resultCode: Int, intent: Intent?): Uri? =
        intent?.data?.takeIf { resultCode == android.app.Activity.RESULT_OK }
}

/** Unlinked storage cannot leave a named private export after cancellation or process death. */
internal class ReplyFileCapture(context: Context) : AutoCloseable {
    private val storage: RandomAccessFile
    init {
        val path = File.createTempFile("reply-file-", ".part", context.cacheDir)
        val opened = RandomAccessFile(path, "rw")
        if (!path.delete()) { opened.close(); error("Could not unlink download capture") }
        storage = opened
    }
    val length: Long get() = storage.length()
    fun write(bytes: ByteArray) { storage.write(bytes) }
    suspend fun save(context: Context, uri: Uri) = withContext(Dispatchers.IO) {
        storage.seek(0)
        context.contentResolver.openOutputStream(uri, "wt")?.use { output ->
            val buffer = ByteArray(65536)
            try {
                var left = storage.length()
                while (left > 0) {
                    currentCoroutineContext().ensureActive()
                    val count = storage.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
                    check(count > 0)
                    output.write(buffer, 0, count)
                    left -= count
                }
                output.flush()
            } finally { buffer.fill(0) }
        } ?: error("No document stream")
    }
    override fun close() { storage.close() }
}

@Composable
internal fun rememberReplyFileDownload(workspace: NativeWorkspaceState, generation: Long): (ReplyFileTarget) -> Unit {
    val context = LocalContext.current
    val jobs = rememberCoroutineScope()
    var target by remember(workspace, generation) { mutableStateOf<ReplyFileTarget?>(null) }
    var info by remember(workspace, generation) { mutableStateOf<ReplyFileMetadata?>(null) }
    var received by remember(workspace, generation) { mutableLongStateOf(0) }
    var busy by remember(workspace, generation) { mutableStateOf(false) }
    var saving by remember(workspace, generation) { mutableStateOf(false) }
    var error by remember(workspace, generation) { mutableStateOf<String?>(null) }
    var ready by remember(workspace, generation) { mutableStateOf<ReplyFileCapture?>(null) }
    var job by remember(workspace, generation) { mutableStateOf<Job?>(null) }
    val chooseLocation = rememberLauncherForActivityResult(SaveReplyFile()) { uri ->
        val capture = ready
        if (uri == null || capture == null) {
            capture?.close(); ready = null; target = null
        } else {
            saving = true; error = null
            job = jobs.launch {
                try {
                    if (target?.scope != workspace.accountScope || generation != workspace.workspaceGeneration) throw CancellationException("Workspace changed")
                    capture.save(context, uri)
                    capture.close(); ready = null; target = null
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { error = "Couldn’t save the complete file. Choose another location to try again." }
                finally { saving = false }
            }
        }
    }
    fun choose() {
        val file = target ?: return
        chooseLocation.launch(ReplySaveName(file.name, info?.mime ?: "application/octet-stream"))
    }
    val begin: (ReplyFileTarget) -> Unit = { requested ->
        if (!busy && !saving && ready == null) {
            target = requested; received = 0; info = null; error = null; busy = true
            job = jobs.launch {
                var capture: ReplyFileCapture? = null
                try {
                    val free = withContext(Dispatchers.IO) { StatFs(context.cacheDir.path).availableBytes }
                    val maximum = free - 32L * 1024 * 1024
                    if (maximum < 1) error("Storage full")
                    val next = withContext(Dispatchers.IO) { ReplyFileCapture(context) }.also { capture = it }
                    val count = workspace.downloadFile(requested, generation, maximum, { info = it }) { bytes ->
                        withContext(Dispatchers.IO) { next.write(bytes) }
                        received += bytes.size
                    }
                    check(count == received && withContext(Dispatchers.IO) { next.length } == count)
                    check(info?.length == null || info?.length == count)
                    ready = next; capture = null
                    choose()
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: ProviderReadFailure) {
                    error = when (failure.code) {
                        401 -> "Sign in to ChatGPT again to download this file."
                        409 -> "This message or workspace changed. Refresh the conversation and try its file again."
                        425 -> "ChatGPT is still preparing this file. Retry in a moment."
                        403, 404, 410 -> "ChatGPT couldn’t provide this file. It may have expired. Retry checks for a fresh download link."
                        -2 -> "The download was incomplete or exceeded available storage. Free space and retry."
                        else -> "Couldn’t download this file. Retry checks for a fresh download link."
                    }
                } catch (_: Exception) { error = "Couldn’t download this file. Check your connection and available storage, then retry." }
                finally { capture?.close(); busy = false }
            }
        }
    }
    DisposableEffect(workspace, generation) {
        onDispose { job?.cancel(); ready?.close() }
    }
    if (target != null) AlertDialog(
        modifier = Modifier.testTag("reply_file_download"),
        onDismissRequest = { if (!saving) { job?.cancel(); ready?.close(); ready = null; target = null } },
        title = { Text(target?.name.orEmpty()) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (busy || saving) {
                    val length = info?.length
                    if (!saving && length != null && length > 0) LinearProgressIndicator(
                        progress = { (received.toDouble() / length).toFloat().coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                    else LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(if (saving) "Saving file…" else if (info == null) "Preparing file…" else if (length != null) "${received.fileSize()} of ${length.fileSize()}" else "${received.fileSize()} downloaded")
                } else if (error != null) Text(error.orEmpty())
                else if (ready != null) Text("${received.fileSize()} ready to save")
            }
        },
        confirmButton = {
            if (!busy && !saving) TextButton(onClick = { if (ready != null) choose() else target?.let(begin) }) {
                Text(if (ready != null) "Choose location" else "Retry")
            }
        },
        dismissButton = {
            if (!saving) TextButton(onClick = { job?.cancel(); ready?.close(); ready = null; target = null }) { Text("Cancel") }
        },
    )
    return begin
}

internal fun Long.fileSize(): String = when {
    this < 1024 -> "$this B"
    this < 1024 * 1024 -> "${this / 1024} KB"
    else -> "${this / (1024 * 1024)} MB"
}
