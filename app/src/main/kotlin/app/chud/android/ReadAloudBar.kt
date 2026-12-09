package app.chud.android

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.media3.common.util.UnstableApi

@OptIn(ExperimentalMaterial3Api::class)
@UnstableApi
@Composable
internal fun ReplyAudioTimeline(audio: ReadAloudPlayback, item: ReadAloudItem) {
    var scrub by remember(item) { mutableStateOf<Float?>(null) }
    val duration = audio.durationMs
    val position = scrub?.toLong() ?: audio.positionMs
    val buffered = audio.bufferedPositionMs
    val enabled = audio.seekable && audio.captureState != AudioCaptureState.FAILED
    Column(Modifier.fillMaxWidth().padding(horizontal=4.dp).testTag("reply_audio_timeline")) {
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
            Box(Modifier.weight(1f).height(48.dp),contentAlignment=Alignment.Center) {
                if(duration>0) {
                    val playedFraction=(position.toFloat()/duration).coerceIn(0f,1f)
                    val bufferedFraction=(buffered.toFloat()/duration).coerceIn(0f,1f)
                    val summary="${audioTime(position)} of ${audioTime(duration)}, buffered to ${audioTime(buffered.coerceAtMost(duration))}"
                    val colors=MaterialTheme.colorScheme
                    Slider(value=playedFraction,onValueChange={scrub=it*duration},
                        onValueChangeFinished={
                            val target=scrub;scrub=null
                            if(target!=null&&audio.current?.matches(item)==true)audio.seek(target.toLong())
                        },enabled=enabled,
                        modifier=Modifier.fillMaxWidth().testTag("reply_audio_seek").semantics {
                            contentDescription="Read Aloud position";stateDescription=summary
                        },
                        thumb={Box(Modifier.size(14.dp).background(if(enabled)colors.primary else colors.outline,MekCutShape(3.dp)))},
                        track={AudioTimelineTrack(playedFraction,bufferedFraction)},
                    )
                } else if(audio.captureState!=AudioCaptureState.FAILED) {
                    LinearProgressIndicator(Modifier.fillMaxWidth().testTag("reply_audio_buffering").semantics {
                        contentDescription="Buffering Read Aloud"
                        stateDescription="Buffered to ${audioTime(buffered)}"
                    })
                }
            }
            val time=when {
                duration>0->"${audioTime(position.coerceAtMost(duration))} / ${audioTime(duration)}"
                audio.captureState==AudioCaptureState.FAILED->null
                else->"Buffering…"
            }
            if(time!=null)Text(time,style=MaterialTheme.typography.labelSmall.copy(fontFeatureSettings="tnum"),
                color=MaterialTheme.colorScheme.onSurfaceVariant,maxLines=1)
        }
        audio.error?.let {Text(it,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.error)}
    }
}

@Composable
private fun AudioTimelineTrack(played: Float, buffered: Float) {
    val colors = MaterialTheme.colorScheme
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Canvas(Modifier.fillMaxWidth().height(6.dp).padding(horizontal = 3.dp)) {
        val y = size.height / 2
        val start = if (rtl) size.width else 0f
        val direction = if (rtl) -1 else 1
        fun segment(fraction: Float, color: androidx.compose.ui.graphics.Color) {
            if (fraction > 0f) drawLine(color, Offset(start, y), Offset(start + size.width * direction * fraction, y),
                strokeWidth = size.height, cap = StrokeCap.Round)
        }
        segment(1f, colors.surfaceContainerHighest)
        segment(buffered, colors.primary.copy(alpha = 0.37f))
        segment(played, colors.primary)
    }
}

@UnstableApi
@Composable
internal fun ReadAloudQueueBar(
    audio: ReadAloudPlayback,
    conversationTitles: Map<String, String>,
) {
    var showQueue by remember { mutableStateOf(false) }
    var expanded by remember(audio) { mutableStateOf(true) }
    val current = audio.current
    val outsideReply = current != null
    val showBar = outsideReply || audio.queue.isNotEmpty() || audio.queueError != null
    if (showBar) {
        Column(Modifier.fillMaxWidth().padding(horizontal=12.dp,vertical=4.dp).testTag("read_aloud_player")
            .mekPlate(role=MekPlateRole.FRAME,cut=12.dp).padding(horizontal=8.dp,vertical=4.dp)) {
        Row(
            Modifier.fillMaxWidth().testTag("read_aloud_queue_bar"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.End,
        ) {
            if (outsideReply) {
                val pause = audio.playRequested
                val label = when {
                    pause -> "Pause playing reply"
                    audio.captureState == AudioCaptureState.FAILED -> "Retry playing reply"
                    else -> "Resume playing reply"
                }
                if(!expanded) WorkspaceIconButton(if (pause) WorkspaceGlyph.PAUSE else WorkspaceGlyph.PLAY, label, audio::toggle)
                Column(Modifier.weight(1f).padding(start=4.dp)) {
                    MekSectionLabel("Read Aloud")
                    Text(current.name.ifBlank {"Current reply"},style=MaterialTheme.typography.labelSmall,
                        color=MaterialTheme.colorScheme.onSurfaceVariant,maxLines=1,overflow=TextOverflow.Ellipsis,
                        modifier=Modifier.testTag("read_aloud_source"))
                }
            }
            TextButton(onClick = { showQueue = true },modifier=Modifier.heightIn(min=48.dp)) {
                Text(if (audio.queue.isEmpty()) "Audio queue" else "Audio queue · ${audio.queue.size}",style=MaterialTheme.typography.labelMedium)
            }
            if(current!=null)WorkspaceIconButton(if(expanded)WorkspaceGlyph.DOWN else WorkspaceGlyph.FULLSCREEN,
                if(expanded)"Minimize player" else "Expand player",{expanded=!expanded})
        }
        if(current!=null&&expanded) {
            val pause=audio.playRequested
            val label=when {pause->"Pause playing reply";audio.captureState==AudioCaptureState.FAILED->"Retry playing reply";else->"Resume playing reply"}
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceEvenly,verticalAlignment=Alignment.CenterVertically) {
                TextButton(onClick={audio.seek((audio.positionMs-15_000).coerceAtLeast(0))},enabled=audio.seekable,
                    modifier=Modifier.heightIn(min=48.dp).semantics{contentDescription="Back 15 seconds"},contentPadding=androidx.compose.foundation.layout.PaddingValues(horizontal=4.dp)) {WorkspaceIcon(WorkspaceGlyph.SKIP_BACK);Text("15 s")}
                MekIconButton(if(pause)WorkspaceGlyph.PAUSE else WorkspaceGlyph.PLAY,label,audio::toggle,modifier=Modifier.size(56.dp))
                TextButton(onClick={audio.seek((audio.positionMs+15_000).coerceAtMost(audio.durationMs))},enabled=audio.seekable,
                    modifier=Modifier.heightIn(min=48.dp).semantics{contentDescription="Forward 15 seconds"},contentPadding=androidx.compose.foundation.layout.PaddingValues(horizontal=4.dp)) {WorkspaceIcon(WorkspaceGlyph.SKIP_FORWARD);Text("15 s")}
                AudioSpeedMenu(audio,current)
            }
            ReplyAudioTimeline(audio,current)
        }
        }
    }
    if (showQueue) AlertDialog(
        onDismissRequest = { showQueue = false },
        title = { Text("Audio queue") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                audio.queueError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (audio.queue.isEmpty()) Text("No queued replies.")
                else LazyColumn(Modifier.fillMaxWidth().heightIn(max = 160.dp)) {
                    itemsIndexed(audio.queue, key = { _, item ->
                        "${item.target.conversation}.${item.target.message}.${item.revision}"
                    }) { index, item ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            val ordinal = "Queued reply ${index + 1}"
                            Column(Modifier.weight(1f)) {
                                Text(item.name.ifBlank {
                                    if (item.privacy == app.chud.core.ConversationPrivacy.Unknown) ordinal
                                    else conversationTitles[item.target.conversation]?.let { "$it · $ordinal" } ?: ordinal
                                }, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                if (!item.privacy.permitsAutomaticPersistence) Text("For this visit", style = MaterialTheme.typography.labelSmall)
                            }
                            TextButton(onClick = { audio.remove(item) }) { Text("Remove") }
                        }
                    }
                }
                if (current != null) TextButton(onClick = audio::stop) { Text("Stop audio") }
                if (audio.queue.isNotEmpty()) TextButton(onClick = audio::next) {
                    Text(if (current == null) "Play queue" else "Next reply")
                }
            }
        },
        confirmButton = { TextButton(onClick = { showQueue = false }) { Text("Close") } },
    )
}

@UnstableApi
@Composable
private fun AudioSpeedMenu(audio: ReadAloudPlayback,item: ReadAloudItem) {
    var open by remember(item){mutableStateOf(false)}
    Box {
        TextButton(onClick={open=true},modifier=Modifier.heightIn(min=48.dp).mekPlate(role=MekPlateRole.INSET,cut=6.dp).semantics {
            contentDescription="Playback speed";stateDescription=speedLabel(audio.speed)
        }) {Text(speedLabel(audio.speed),style=MaterialTheme.typography.labelMedium)}
        DropdownMenu(expanded=open,onDismissRequest={open=false}) {
            for(speed in listOf(.75f,1f,1.25f,1.5f,1.75f,2f,2.5f,3f))DropdownMenuItem(text={Text(speedLabel(speed))},onClick={
                if(audio.current?.matches(item)==true)audio.changeSpeed(speed)
                open=false
            })
        }
    }
}

internal fun ReadAloudItem.matches(item: ReadAloudItem): Boolean = node == item.node && sameReply(item)

private fun speedLabel(speed: Float): String = "${speed.toString().removeSuffix(".0")}×"

private fun audioTime(ms: Long): String {
    val seconds = ms / 1_000
    return "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
}
