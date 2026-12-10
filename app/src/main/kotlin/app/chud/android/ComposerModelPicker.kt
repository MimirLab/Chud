package app.chud.android

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.chud.core.provider.ModelCatalogue
import app.chud.core.provider.ModelRelease
import app.chud.core.provider.ModelTier
import app.chud.core.provider.ProviderModel
import app.chud.core.provider.ProviderThinkingEffort
import app.chud.core.provider.ThinkingLevel
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

internal fun ModelCatalogue?.activeModel(choice: ComposerModelChoice?): ProviderModel? =
    if (choice == null) this?.defaultModel else this?.models?.firstOrNull { it.id == choice.model }

@Composable
internal fun ComposerModelPicker(workspace: NativeWorkspaceState, entry: ComposerControlsState, session: ComposerSession) {
    val scope = rememberCoroutineScope()
    val catalogue = workspace.modelCatalogue
    val active = catalogue.activeModel(entry.choice)
    val activeId = active?.id?.let { catalogue?.displayedId(it) }
    var chosenRelease by remember(entry) { mutableStateOf<String?>(null) }
    val releases = catalogue?.releases.orEmpty()
    val release = releases.firstOrNull { it.version == chosenRelease }
        ?: releases.firstOrNull { group -> group.models.values.any { it.id == activeId } }
        ?: releases.firstOrNull { it.models.isNotEmpty() } ?: releases.firstOrNull()
    var otherChoice by remember(entry) { mutableStateOf<Boolean?>(null) }
    val otherOpen = otherChoice ?: (activeId != null && catalogue?.otherModels?.any { it.id == activeId } == true)

    fun choose(model: ProviderModel, effort: String? = null, changingModel: Boolean = false) {
        val current = workspace.modelCatalogue ?: return
        if ((!current.allows(model.id) && current.defaultModel?.id != model.id) || entry.busy) return
        val offer = current.models.firstOrNull { it.id == model.id } ?: return
        val previous = current.activeModel(entry.choice)
        val preference = entry.choice?.effort ?: previous?.defaultEffort
        val effortId = if (changingModel) preference else effort
        val effortOption = offer.effort(effortId)
        if (!changingModel && effortId != null && effortOption?.available != true) return
        val label = effortOption?.label ?: entry.choice?.effortLabel ?: previous?.effort(preference)?.label
        val choice = ComposerModelChoice(offer.id, offer.title, effortId, label.takeIf { effortId != null })
        if (entry.choice != choice) scope.launch { session.choose(entry, choice) }
    }

    DropdownMenu(
        expanded = true,
        onDismissRequest = { if (!entry.busy) workspace.closeModels() },
        modifier = Modifier.width((LocalConfiguration.current.screenWidthDp - 24).coerceIn(1, 336).dp)
            .heightIn(max = 470.dp).testTag("composer_model_picker"),
        offset = DpOffset(x = 0.dp, y = (-6).dp),
        shape = MekCutShape(14.dp,uneven=true),
    ) {
        Column(Modifier.fillMaxWidth().mekPlate(role=MekPlateRole.FRAME,cut=14.dp).padding(horizontal = 14.dp,vertical=8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            MekPanelTitle("Models")
            if (catalogue == null) {
                val error = workspace.modelError
                if (error == null) {
                    Text("Loading models…", style = MaterialTheme.typography.bodyMedium)
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                } else {
                    Text(error, color = MaterialTheme.colorScheme.error)
                    TextButton(onClick = { workspace.refreshModels(force = true) }) { Text("Retry") }
                }
                return@Column
            }
            if (release != null) {
                val chronological = releases.asReversed()
                val strip = rememberScrollState()
                val selectedRelease = remember { BringIntoViewRequester() }
                LaunchedEffect(chronological.map(ModelRelease::version), release.version, chosenRelease) {
                    if (chosenRelease == null) {
                        withFrameNanos { }
                        selectedRelease.bringIntoView()
                    }
                }
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(strip).selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    chronological.forEach { candidate ->
                        val selected = candidate.version == release.version
                        FilterChip(
                            selected = selected,
                            onClick = {
                                val current = workspace.modelCatalogue ?: return@FilterChip
                                val model = current.modelForRelease(candidate.version, current.activeModel(entry.choice)?.id)
                                    ?: return@FilterChip
                                chosenRelease = candidate.version
                                choose(model, changingModel = true)
                            },
                            enabled = !entry.busy && candidate.models.isNotEmpty(),
                            label = { Text(candidate.version) },
                            shape = MekCutShape(6.dp),
                            colors = FilterChipDefaults.filterChipColors(selectedContainerColor=MaterialTheme.colorScheme.primaryContainer,selectedLabelColor=MaterialTheme.colorScheme.onPrimaryContainer),
                            modifier = Modifier.testTag("model_release_${candidate.version}")
                                .then(if (selected) Modifier.bringIntoViewRequester(selectedRelease) else Modifier),
                        )
                    }
                }
                ModelTierGrid(release, activeId, enabled = !entry.busy) { model ->
                    if (activeId != model.id) choose(model, changingModel = true)
                }
            }
            if (catalogue.otherModels.isNotEmpty()) {
                val chatModels = catalogue.releases.flatMap { it.models.values }.let { models ->
                    models.isNotEmpty() && models.all { it.workMode } && catalogue.otherModels.none { it.workMode }
                }
                val otherLabel = if (chatModels) "Chat models" else "Other models"
                if (release != null) TextButton(onClick = { otherChoice = !otherOpen }) {
                    Text(if (otherOpen) "Hide ${otherLabel.lowercase()}" else otherLabel)
                }
                if (release == null || otherOpen) {
                    Column(Modifier.selectableGroup()) {
                        catalogue.otherModels.forEach { model ->
                            val selected = activeId == model.id
                            Column(
                                Modifier.fillMaxWidth().selectable(selected, enabled = !entry.busy, role = Role.RadioButton) {
                                    if (!selected) choose(model, changingModel = true)
                                }.padding(vertical = 10.dp).testTag("model_other_${model.id}"),
                            ) {
                                Text(model.title, style = MaterialTheme.typography.bodyMedium)
                                model.description?.let { description ->
                                    Text(description, style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 3, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
            }
            val effortId = entry.choice?.effort ?: active?.defaultEffort
            if (active != null) {
                Text(active.title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.testTag("active_picker_model"))
                if (active.efforts.isNotEmpty() && (catalogue.allows(active.id) || active.id == catalogue.defaultModel?.id)) {
                    EffortScale(active, effortId, entry.choice?.effortLabel, enabled = !entry.busy) { target ->
                        val current = workspace.modelCatalogue.activeModel(entry.choice)
                        if (current?.id == active.id && target != effortId) choose(current, target)
                    }
                } else if (effortId != null) {
                    Text(
                        "${entry.choice?.effortLabel ?: effortId} is kept for models that support it.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (entry.choice != null && (!catalogue.allows(entry.choice?.model.orEmpty()) &&
                    catalogue.defaultModel?.id != entry.choice?.model)
            ) Text("The selected model is unavailable in this workspace.", color = MaterialTheme.colorScheme.error)
            entry.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Button(onClick = workspace::closeModels, enabled = !entry.busy, shape=MekCutShape(9.dp),modifier = Modifier.fillMaxWidth()) { Text("Done") }
        }
    }
}

@Composable
private fun ModelTierGrid(release: ModelRelease, selected: String?, enabled: Boolean, choose: (ProviderModel) -> Unit) {
    Row(
        Modifier.fillMaxWidth().selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        for (tier in ModelTier.entries) {
            val model = release.models[tier]
            val active = model != null && model.id == selected
            val shape = MekCutShape(if(active)10.dp else 6.dp)
            Surface(
                color = androidx.compose.ui.graphics.Color.Transparent,
                shape = shape,
                modifier = Modifier.weight(1f).clip(shape).mekPlate(active=active,role=MekPlateRole.INSET,cut=if(active)10.dp else 6.dp)
                    .testTag("model_tier_${tier.name.lowercase()}")
                    .selectable(selected = active, enabled = enabled && model != null, role = Role.RadioButton) {
                        model?.let(choose)
                    }
                    .semantics { if (model == null) stateDescription = "Unavailable" },
            ) {
                Box(Modifier.heightIn(min = 48.dp).padding(horizontal = 3.dp), contentAlignment = Alignment.Center) {
                    Text(
                        tier.label, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelMedium,
                        color = when {
                            active -> MaterialTheme.colorScheme.onPrimaryContainer
                            model != null -> MaterialTheme.colorScheme.onSurface
                            else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.52f)
                        },
                    )
                }
            }
        }
    }
}

private data class EffortStop(
    val offer: ProviderThinkingEffort?,
    val level: ThinkingLevel? = null,
) {
    val label: String get() = level?.label ?: offer?.label ?: "Model effort"
    val available: Boolean get() = offer?.available ?: (level == null)
}

private fun ProviderModel.effortStops(): List<EffortStop> = buildList {
    if (defaultEffort == null) add(EffortStop(null))
    if (workMode && efforts.any { ThinkingLevel.fromId(it.id) != null }) {
        val known = efforts.groupBy { ThinkingLevel.fromId(it.id) }
        for (level in ThinkingLevel.entries) {
            val offers = known[level].orEmpty()
            if (level != ThinkingLevel.INSTANT || offers.isNotEmpty()) {
                val offer = offers.firstOrNull { it.id == defaultEffort } ?: offers.firstOrNull { it.available } ?: offers.firstOrNull()
                add(EffortStop(offer, level))
            }
        }
        for (effort in known[null].orEmpty()) add(EffortStop(effort))
    } else {
        for (effort in efforts) add(EffortStop(effort))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EffortScale(model: ProviderModel, effortId: String?, effortLabel: String?, enabled: Boolean, commit: (String?) -> Unit) {
    val stops = remember(model) { model.effortStops() }
    val resolved = model.effort(effortId)
    val current = stops.indexOfFirst {
        if (effortId == null) it.offer == null && it.level == null
        else it.offer?.id == resolved?.id && (resolved != null || it.level == ThinkingLevel.fromId(effortId))
    }
    val resting = current.takeIf { it >= 0 }
        ?: stops.indexOfFirst { it.offer?.id == model.defaultEffort && it.available }.coerceAtLeast(0)
    var preview by remember(model.id, effortId, stops) { mutableStateOf<Int?>(null) }
    val position = preview ?: resting
    val selected = stops[position]
    val unavailable = !selected.available || (preview == null && effortId != null && current < 0)
    val label = if (preview == null && effortId != null && current < 0) effortLabel ?: effortId else selected.label
    val colors = MaterialTheme.colorScheme
    Text(
        label, style = MaterialTheme.typography.titleMedium, color = if (unavailable) colors.onSurfaceVariant else colors.primary,
        maxLines = 1, overflow = TextOverflow.Ellipsis,
    )
    if (stops.size > 1) {
        Slider(
            value = position.toFloat(),
            onValueChange = { preview = it.roundToInt().coerceIn(stops.indices) },
            onValueChangeFinished = {
                val target = preview?.let(stops::get)
                preview = null
                if (target?.available == true) commit(target.offer?.id)
            },
            modifier = Modifier.fillMaxWidth().testTag("composer_effort_scale").semantics {
                contentDescription = "Thinking effort"
                stateDescription = if (unavailable) "$label, unavailable" else label
                if (enabled) customActions = stops.filter { it.available && it.offer?.id != effortId }.map { stop ->
                    CustomAccessibilityAction("Select ${stop.label}") {
                        commit(stop.offer?.id)
                        true
                    }
                }
            },
            enabled = enabled,
            valueRange = 0f..stops.lastIndex.toFloat(),
            steps = stops.size - 2,
            thumb = {
                val color = if (enabled && !unavailable) colors.primary else colors.outline
                Box(Modifier.size(18.dp).background(color, CircleShape))
            },
            track = { EffortTrack(stops, position) },
        )
    }
    val description = if (unavailable) "Unavailable for this model or workspace." else selected.description(model)
    Text(
        description, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
        modifier = Modifier.testTag("composer_effort_description"),
        minLines = 3, maxLines = 3, overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun EffortTrack(stops: List<EffortStop>, position: Int) {
    val colors = MaterialTheme.colorScheme
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Canvas(Modifier.fillMaxWidth().height(10.dp)) {
        val center = size.height / 2
        val start = if (rtl) size.width else 0f
        val step = (if (rtl) -size.width else size.width) / stops.lastIndex
        val selectedX = start + position * step
        drawLine(colors.surfaceContainerHighest, Offset(0f, center), Offset(size.width, center), 6.dp.toPx(), StrokeCap.Round)
        if (stops[position].available && position > 0) {
            drawLine(colors.primary.copy(alpha = 0.5f), Offset(start, center), Offset(selectedX, center), 6.dp.toPx(), StrokeCap.Round)
        }
        for ((index, stop) in stops.withIndex()) {
            val point = Offset(start + index * step, center)
            if (stop.available) drawCircle(colors.onSurfaceVariant, 2.dp.toPx(), point)
            else drawCircle(colors.outlineVariant, 3.dp.toPx(), point, style = Stroke(1.dp.toPx()))
        }
    }
}

// Each row follows Light, Medium, High, Extra High, Max in Cognition's Codex runs.
private val frontierCodeScores = mapOf(
    "gpt-6.2-astra" to listOf("38.1", "42.2", "43.6", "44.1", "44.2"),
    "gpt-6.2-sol" to listOf("33.1", "38.3", "39.7", "39.8", "43.8"),
    "gpt-6.1-sol" to listOf("25.7", "30.3", "35.1", "33.0", "39.6"),
    "gpt-6-astra" to listOf("31.1", "37.3", "38.8", "41.7", "44.0"),
    "gpt-6-sol" to listOf("10.5", "22.1", "23.3", "30.4", "34.9"),
    "gpt-6-luna" to listOf("4.0", "16.1", "16.5", "18.4", "22.7"),
)

private fun EffortStop.description(model: ProviderModel): String {
    val note = when (level) {
        ThinkingLevel.INSTANT -> "Responds without an extended reasoning pass."
        ThinkingLevel.LIGHT -> "Uses a short reasoning pass for focused tasks."
        ThinkingLevel.MEDIUM -> "Allows more planning while keeping response time moderate."
        ThinkingLevel.HIGH -> "Gives multi-step tasks more room for analysis."
        ThinkingLevel.EXTRA_HIGH -> "Allows deeper analysis and checking on difficult tasks."
        ThinkingLevel.MAX -> "Gives one agent more time to reason through a single task."
        ThinkingLevel.ULTRA -> "Uses subagents to work on parts of a complex task in parallel."
        null -> offer?.description ?: if (offer == null) "Uses this model’s default reasoning effort." else ""
    }
    val index = (level ?: return note).ordinal - ThinkingLevel.LIGHT.ordinal
    val score = frontierCodeScores[model.id]?.getOrNull(index) ?: return note
    return "$note\nFrontierCode 2.0 (Codex) · $score%"
}
