package app.chud.android

import android.content.Context
import androidx.annotation.OptIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import app.chud.core.ChatGptSettingsPage
import app.chud.core.provider.ProviderVoice
import app.chud.core.provider.ProviderVoiceCatalogue
import app.chud.core.provider.VoiceUpdateOutcome
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch

@Composable
internal fun VoiceSettings(workspace: NativeWorkspaceState) {
    val account = workspace.accountScope
    if (account == null) {
        Column(Modifier.padding(20.dp)) {
            Text("Connect ChatGPT to see your available voices.")
            TextButton(onClick = { workspace.showSettings(ChatGptSettingsPage.ACCOUNT) }) { Text("Open account settings") }
        }
        return
    }
    val generation = workspace.workspaceGeneration
    val context = LocalContext.current
    val preview = remember(context, account, generation) { VoicePreviewPlayback(context) }
    val scope = rememberCoroutineScope()
    var catalogue by remember(account, generation) { mutableStateOf<ProviderVoiceCatalogue?>(null) }
    var attempt by remember(account, generation) { mutableIntStateOf(0) }
    var loading by remember(account, generation) { mutableStateOf(true) }
    var saving by remember(account, generation) { mutableStateOf(false) }
    var mustCheck by remember(account, generation) { mutableStateOf(false) }
    var failure by remember(account, generation) { mutableStateOf<String?>(null) }
    DisposableEffect(preview) { onDispose { preview.release() } }

    LaunchedEffect(account, generation, attempt) {
        loading = true
        failure = null
        try {
            catalogue = workspace.voiceCatalogue(account, generation)
            mustCheck = false
        } catch (_: TimeoutCancellationException) {
            failure = "ChatGPT took too long to load voices."
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failure = "Chud couldn’t load the available voices."
        } finally {
            loading = false
        }
    }

    fun select(voice: ProviderVoice) {
        if (saving || loading || mustCheck || voice.id == catalogue?.selected) return
        saving = true
        failure = null
        scope.launch {
            try {
                val result = workspace.updateVoice(account, generation, voice.id)
                result.catalogue?.let { catalogue = it }
                when (result.outcome) {
                    VoiceUpdateOutcome.CONFIRMED -> Unit
                    VoiceUpdateOutcome.DECLINED -> failure = "ChatGPT declined this voice choice."
                    VoiceUpdateOutcome.UNCONFIRMED -> {
                        mustCheck = true
                        failure = "Chud couldn’t confirm the voice change."
                    }
                }
            } catch (_: TimeoutCancellationException) {
                mustCheck = true
                failure = "ChatGPT took too long to confirm the voice."
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mustCheck = true
                failure = "Chud couldn’t verify the voice choice."
            } finally {
                saving = false
            }
        }
    }

    val options = catalogue
    Text(
        "ChatGPT uses this voice for new Read Aloud audio.",
        Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (loading || saving) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 20.dp))
    failure?.let {
        Text(it, Modifier.padding(horizontal = 20.dp, vertical = 8.dp), color = MaterialTheme.colorScheme.error)
        TextButton(enabled = !loading && !saving, onClick = { loading = true; attempt++ }, modifier = Modifier.padding(horizontal = 12.dp)) {
            Text(if (mustCheck) "Check voice" else "Retry")
        }
    }
    preview.error?.let {
        Text(it, Modifier.padding(horizontal = 20.dp, vertical = 8.dp), color = MaterialTheme.colorScheme.error)
    }
    if (options != null) {
        if (options.voices.isEmpty()) {
            Text("ChatGPT didn’t list any voices for this workspace.", Modifier.padding(20.dp))
        } else Column(Modifier.selectableGroup()) {
            options.voices.forEach { voice ->
                VoiceRow(
                    voice = voice, selected = options.selected == voice.id,
                    selectable = !loading && !saving && !mustCheck,
                    playingSample = preview.active == voice.id,
                    choose = { select(voice) },
                    play = { preview.toggle(voice) },
                )
                HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
            }
        }
    }
}

@Composable
private fun VoiceRow(
    voice: ProviderVoice,
    selected: Boolean,
    selectable: Boolean,
    playingSample: Boolean,
    choose: () -> Unit,
    play: () -> Unit,
) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).testTag("voice_${voice.id}")
                .selectable(selected, enabled = selectable, role = Role.RadioButton, onClick = choose)
                .heightIn(min = 58.dp).padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            RadioButton(selected, onClick = null, enabled = selectable)
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(voice.name, style = MaterialTheme.typography.bodyLarge)
                voice.description?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }
        if (voice.preview != null) {
            WorkspaceIconButton(
                if (playingSample) WorkspaceGlyph.PAUSE else WorkspaceGlyph.SPEAKER,
                if (playingSample) "Stop ${voice.name} sample" else "Play ${voice.name} sample",
                play,
            )
        }
    }
}

@OptIn(UnstableApi::class)
internal class VoicePreviewPlayback(private val context: Context) {
    var active by mutableStateOf<String?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    private var player: ExoPlayer? = null

    private val listener = object : Player.Listener {
        override fun onPlaybackStateChanged(state: Int) {
            if (state == Player.STATE_ENDED) active = null
        }

        override fun onPlayerError(failure: PlaybackException) {
            active = null
            error = "The voice sample couldn’t play."
        }
    }

    fun toggle(voice: ProviderVoice) {
        val url = voice.preview ?: return
        if (active == voice.id) {
            player?.stop()
            active = null
            return
        }
        error = null
        val playback = player ?: ExoPlayer.Builder(context)
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(), true,
            )
            .setHandleAudioBecomingNoisy(true)
            .build().also {
                player = it
                it.addListener(listener)
            }
        playback.stop()
        active = voice.id
        playback.setMediaItem(MediaItem.fromUri(url.toASCIIString()))
        playback.prepare()
        playback.play()
    }

    fun release() {
        player?.release()
        player = null
    }
}
