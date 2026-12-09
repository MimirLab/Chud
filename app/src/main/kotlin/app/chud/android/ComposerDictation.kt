package app.chud.android

import android.Manifest
import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal enum class DictationPhase { IDLE, RECORDING, READY, TRANSCRIBING }

internal class ComposerDictation(
    private val input: DictationInput,
    private val scope: CoroutineScope,
    private val transcribe: suspend (DictationRecording) -> String,
    private val append: (String) -> Unit,
    private val showError: (String?) -> Unit,
) {
    var phase by mutableStateOf(DictationPhase.IDLE)
        private set
    var startedAt by mutableLongStateOf(0L)
        private set
    private var ready: DictationRecording? = null
    private var upload: Job? = null
    private var operation = 0L

    fun start() {
        if (phase != DictationPhase.IDLE) return
        showError(null)
        val request = ++operation
        try {
            input.start {
                if (request == operation && phase == DictationPhase.RECORDING) {
                    cancel()
                    showError("Android stopped the microphone recording.")
                }
            }
            startedAt = SystemClock.elapsedRealtime()
            phase = DictationPhase.RECORDING
        } catch (_: Exception) {
            showError("Chud couldn’t start the microphone.")
        }
    }

    fun finishAtLimit() {
        if (phase == DictationPhase.RECORDING) {
            ready = finishCapture()
            if (ready != null) phase = DictationPhase.READY
        }
    }

    fun transcribe() {
        val recording = when (phase) {
            DictationPhase.RECORDING -> finishCapture()
            DictationPhase.READY -> ready.also { ready = null }
            else -> null
        } ?: return
        phase = DictationPhase.TRANSCRIBING
        val request = ++operation
        upload = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                val text = transcribe(recording)
                if (operation != request) return@launch
                if (text.isBlank()) showError("ChatGPT didn’t detect any words.")
                else append(text)
            } catch (_: TimeoutCancellationException) {
                if (operation == request) showError("ChatGPT took too long to transcribe the recording.")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: ProviderReadFailure) {
                if (operation == request) showError(when (failure.code) {
                    401, 409 -> "Check your ChatGPT connection before dictating."
                    413 -> "The recording is too large. Try a shorter dictation."
                    429 -> "ChatGPT is limiting dictation. Try again shortly."
                    else -> "ChatGPT couldn’t transcribe the recording."
                })
            } catch (_: Exception) {
                if (operation == request) showError("Chud couldn’t read the transcription.")
            } finally {
                recording.audio.fill(0)
                if (operation == request) phase = DictationPhase.IDLE
            }
        }
    }

    private fun finishCapture(): DictationRecording? = try {
        input.finish()
    } catch (_: Exception) {
        phase = DictationPhase.IDLE
        showError("The recording was too short or interrupted.")
        null
    }

    fun cancel() {
        operation++
        input.cancel()
        ready?.audio?.fill(0)
        ready = null
        upload?.cancel()
        upload = null
        phase = DictationPhase.IDLE
    }
}

internal fun TextFieldState.appendDictation(text: String) = edit {
    val transcript = text.trim()
    if (transcript.isNotEmpty()) {
        val separator = if (length == 0 || asCharSequence().last().isWhitespace()) "" else " "
        replace(length, length, separator + transcript)
        selection = TextRange(length)
    }
}

internal data class DictationActions(val state: ComposerDictation, val enabled: Boolean, val start: () -> Unit)

@Composable
internal fun rememberComposerDictation(
    workspace: NativeWorkspaceState,
    address: ComposerAddress,
    generation: Long,
    field: TextFieldState,
    visible: Boolean,
    enabled: Boolean,
    showError: (String?) -> Unit,
): DictationActions {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val keyboard = LocalSoftwareKeyboardController.current
    val scope = rememberCoroutineScope()
    val currentError by rememberUpdatedState(showError)
    val canStart by rememberUpdatedState(visible && enabled)
    var permissionPending by remember(address, generation) { mutableStateOf(false) }
    val control = remember(workspace, address, generation, field) {
        ComposerDictation(
            DictationCapture(context), scope, { workspace.transcribe(address, generation, it) },
            field::appendDictation, { currentError(it) },
        )
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (permissionPending && canStart) {
            if (granted) control.start()
            else currentError("Allow microphone access to use dictation.")
        }
        permissionPending = false
    }
    DisposableEffect(owner, control) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                permissionPending = false
                control.cancel()
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            permissionPending = false
            control.cancel()
        }
    }
    LaunchedEffect(visible, control) {
        if (!visible) {
            permissionPending = false
            control.cancel()
        }
    }
    return DictationActions(control, enabled = canStart && !permissionPending) {
        if (!canStart || permissionPending) return@DictationActions
        keyboard?.hide()
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            control.start()
        } else {
            permissionPending = true
            permission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
}

@Composable
internal fun DictationStatusRow(control: ComposerDictation) {
    val phase = control.phase
    var elapsed by remember(control) { mutableLongStateOf(0L) }
    LaunchedEffect(control, phase) {
        if (phase == DictationPhase.RECORDING) {
            while (control.phase == DictationPhase.RECORDING) {
                elapsed = SystemClock.elapsedRealtime() - control.startedAt
                if (elapsed >= DICTATION_LIMIT_MILLIS) control.finishAtLimit()
                else delay(250)
            }
        }
    }
    val seconds = elapsed / 1_000
    val time = "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
    Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(when (phase) {
                DictationPhase.RECORDING -> "Recording · $time"
                DictationPhase.READY -> "Recording ready"
                DictationPhase.TRANSCRIBING -> "Transcribing…"
                DictationPhase.IDLE -> ""
            }, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
            if (phase != DictationPhase.TRANSCRIBING) TextButton(onClick = control::transcribe) { Text("Transcribe") }
            WorkspaceIconButton(WorkspaceGlyph.CLOSE, "Cancel dictation", control::cancel)
        }
        if (phase == DictationPhase.TRANSCRIBING) LinearProgressIndicator(Modifier.fillMaxWidth())
    }
}
