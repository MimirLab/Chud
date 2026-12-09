package app.chud.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import app.chud.core.ChatGptSettingsPage
import app.chud.core.provider.InstructionField
import app.chud.core.provider.InstructionsUpdateOutcome
import app.chud.core.provider.ProviderInstructions
import app.chud.core.provider.ProviderMemorySettings
import app.chud.core.provider.ProviderSavedMemories
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch

@Composable
internal fun PersonalizationSettings(workspace: NativeWorkspaceState) {
    val account = workspace.accountScope
    if (account == null) {
        PersonalizationSignIn(workspace)
        return
    }
    val generation = workspace.workspaceGeneration
    key(account, generation) {
        SettingsRow("Saved memories", "Review details saved by ChatGPT") {
            workspace.showSettings(ChatGptSettingsPage.SAVED_MEMORIES)
        }
        MemorySettingsStatus(workspace, account, generation)
        InstructionsEditor(workspace, account, generation)
    }
}

@Composable
private fun MemorySettingsStatus(workspace: NativeWorkspaceState, account: String, generation: Long) {
    var report by remember { mutableStateOf<ProviderMemorySettings?>(null) }
    var error by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(attempt) {
        error = false
        report = loadPersonalization { workspace.memorySettings(account, generation) }
        error = report == null
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text("Memory settings", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
        val current = report
        when {
            error -> {
                Text("Couldn’t load the memory settings.")
                TextButton(onClick = { attempt++ }) { Text("Retry memory settings") }
            }
            current == null -> Text("Loading memory settings…")
            current.unified != null -> MemoryValue("Memory", current.unified)
            current.saved == null && current.history == null -> Text("Memory settings are unavailable in this workspace.")
            else -> {
                MemoryValue("Reference saved memories", current.saved)
                if (current.saved == true) MemoryValue("Reference chat history", current.history)
            }
        }
    }
}

@Composable
private fun MemoryValue(label: String, value: Boolean?) {
    if (value == null) return
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, Modifier.weight(1f))
        Text(if (value) "On" else "Off", color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun InstructionsEditor(workspace: NativeWorkspaceState, account: String, generation: Long) {
    var saved by remember { mutableStateOf<ProviderInstructions?>(null) }
    var draft by remember { mutableStateOf<ProviderInstructions?>(null) }
    var busy by remember { mutableStateOf(true) }
    var needsCheck by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    var status by remember { mutableStateOf<String?>(null) }
    var conflicts by remember { mutableStateOf<Set<InstructionField>>(emptySet()) }
    var attempt by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()

    fun observe(observed: ProviderInstructions, clearDraft: Boolean) {
        val previous = saved
        val edited = draft
        draft = if (clearDraft || previous == null || edited == null) observed else edited.rebase(previous, observed)
        saved = observed
    }

    LaunchedEffect(attempt) {
        busy = true
        val observed = loadPersonalization { workspace.instructions(account, generation) }
        if (observed == null) {
            problem = "Couldn’t load the saved instructions."
        } else {
            val before = saved
            val edited = draft
            val checked = needsCheck
            val matching = before != null && edited != null && !edited.rebase(before, observed).differsFrom(observed)
            conflicts = if (checked && before != null && edited != null) instructionConflicts(before, edited, observed)
                else emptySet()
            observe(observed, clearDraft = false)
            needsCheck = false
            problem = instructionConflictMessage.takeIf { conflicts.isNotEmpty() }
            if (checked && matching) status = "Saved to ChatGPT."
        }
        busy = false
    }

    Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Custom instructions", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        problem?.let { text ->
            Text(text, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
            if (needsCheck || saved == null) TextButton(onClick = { attempt++ }, enabled = !busy) {
                Text(if (needsCheck) "Check saved instructions" else "Retry instructions")
            }
        }
        status?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
        val before = saved ?: return@Column
        val edited = draft ?: return@Column
        val changed = edited.differsFrom(before)
        val editing = !busy && !needsCheck
        edited.enabled?.let { enabled ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Enable customization", Modifier.weight(1f))
                Switch(
                    checked = enabled,
                    onCheckedChange = {
                        draft = edited.copy(enabled = it)
                        status = null
                    },
                    enabled = editing,
                    modifier = Modifier.semantics { contentDescription = "Enable customization" },
                )
            }
        }
        for (field in InstructionField.entries) {
            val value = edited[field]
            val tooLong = value != before[field] && value.length > field.maxLength
            val conflict = field in conflicts
            OutlinedTextField(
                value = value,
                onValueChange = {
                    draft = edited.copy(entries = edited.entries + (field to it))
                    status = null
                },
                label = { Text(field.title) },
                modifier = Modifier.fillMaxWidth().testTag("instructions_" + field.name.lowercase()),
                enabled = editing,
                singleLine = field == InstructionField.NAME || field == InstructionField.ROLE,
                minLines = if (field == InstructionField.INSTRUCTIONS || field == InstructionField.ABOUT) 3 else 1,
                maxLines = if (field == InstructionField.INSTRUCTIONS || field == InstructionField.ABOUT) 8 else 1,
                isError = tooLong || conflict,
                supportingText = if (tooLong || conflict) {
                    {
                        if (tooLong) Text("Use at most ${field.maxLength} characters.")
                        if (conflict) Text("Saved in ChatGPT · ${before[field].ifEmpty { "Empty" }}")
                    }
                } else null,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                enabled = changed && editing && InstructionField.entries.none { edited[it] != before[it] && edited[it].length > it.maxLength },
                onClick = {
                    busy = true
                    status = null
                    problem = null
                    scope.launch {
                        val update = loadPersonalization { workspace.updateInstructions(account, generation, before, edited) }
                        val confirmed = update?.outcome == InstructionsUpdateOutcome.CONFIRMED
                        val observed = update?.observed
                        if (observed != null && update.outcome != InstructionsUpdateOutcome.UNCONFIRMED) {
                            observe(observed, clearDraft = confirmed)
                        }
                        conflicts = if (update?.outcome == InstructionsUpdateOutcome.CONFLICT && observed != null) {
                            instructionConflicts(before, edited, observed)
                        } else emptySet()
                        when (update?.outcome) {
                            InstructionsUpdateOutcome.CONFIRMED -> status = "Saved to ChatGPT."
                            InstructionsUpdateOutcome.CONFLICT -> problem = instructionConflictMessage
                            InstructionsUpdateOutcome.DECLINED -> problem = "ChatGPT declined the change."
                            else -> {
                                needsCheck = true
                                problem = "Chud couldn’t confirm the save. Check the current instructions before trying again."
                            }
                        }
                        busy = false
                    }
                },
            ) { Text("Save instructions") }
            if (changed) TextButton(onClick = {
                draft = before
                conflicts = emptySet()
                problem = null
            }, enabled = editing) { Text("Discard edits") }
        }
    }
}

@Composable
internal fun SavedMemorySettings(workspace: NativeWorkspaceState) {
    val account = workspace.accountScope
    if (account == null) {
        PersonalizationSignIn(workspace)
        return
    }
    val generation = workspace.workspaceGeneration
    var report by remember(account, generation) { mutableStateOf<ProviderSavedMemories?>(null) }
    var error by remember(account, generation) { mutableStateOf(false) }
    var attempt by remember(account, generation) { mutableIntStateOf(0) }
    var query by remember(account, generation) { mutableStateOf("") }
    LaunchedEffect(account, generation, attempt) {
        error = false
        report = loadPersonalization { workspace.savedMemories(account, generation) }
        error = report == null
    }
    val current = report
    val matched = remember(current, query) {
        current?.items.orEmpty().filter { query.isBlank() || it.text.contains(query.trim(), ignoreCase = true) }
    }
    LazyColumn(contentPadding = PaddingValues(vertical = 12.dp), modifier = Modifier.fillMaxWidth().testTag("saved_memories")) {
        when {
            error -> item {
                Column(Modifier.padding(20.dp)) {
                    Text("Couldn’t load saved memories.")
                    TextButton(onClick = { attempt++ }) { Text("Retry saved memories") }
                }
            }
            current == null -> item { LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) }
            current.items.isEmpty() -> item { Text("No saved memories.", Modifier.padding(20.dp)) }
            else -> {
                item {
                    Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        current.usagePercent?.let { Text("Saved memory space used · $it%") }
                        OutlinedTextField(
                            value = query, onValueChange = { query = it }, label = { Text("Search saved memories") },
                            singleLine = true, modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
                items(matched, key = { it.id }) { memory -> ListItem(headlineContent = { Text(memory.text) }) }
                if (matched.isEmpty()) item { Text("No matching memories.", Modifier.padding(20.dp)) }
            }
        }
    }
}

@Composable
private fun PersonalizationSignIn(workspace: NativeWorkspaceState) {
    Column(Modifier.padding(20.dp)) {
        Text("Connect to ChatGPT to open personalization.")
        TextButton(onClick = { workspace.showSettings(ChatGptSettingsPage.ACCOUNT) }) { Text("Open account settings") }
    }
}

private val InstructionField.title: String
    get() = when (this) {
        InstructionField.INSTRUCTIONS -> "ChatGPT instructions"
        InstructionField.NAME -> "Nickname"
        InstructionField.ROLE -> "Occupation"
        InstructionField.ABOUT -> "More about you"
    }

private fun ProviderInstructions.differsFrom(other: ProviderInstructions): Boolean =
    enabled != other.enabled || InstructionField.entries.any { this[it] != other[it] }

private const val instructionConflictMessage =
    "Instructions changed in ChatGPT. Review the saved values and your edits before saving again."

private fun instructionConflicts(before: ProviderInstructions, edited: ProviderInstructions, current: ProviderInstructions) =
    InstructionField.entries.filter { before[it] != edited[it] && current[it] != before[it] && current[it] != edited[it] }.toSet()

private fun ProviderInstructions.rebase(previous: ProviderInstructions, current: ProviderInstructions): ProviderInstructions {
    val kept = InstructionField.entries.filter { this[it] != previous[it] }.associateWith { this[it] }
    return ProviderInstructions(if (enabled != previous.enabled) enabled else current.enabled, current.entries + kept)
}

private suspend fun <T> loadPersonalization(read: suspend () -> T): T? = try {
    read()
} catch (_: TimeoutCancellationException) {
    null
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    null
}
