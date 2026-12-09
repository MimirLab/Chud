package app.chud.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import app.chud.core.ChatGptSettingsPage
import app.chud.core.provider.ProviderDataControls
import app.chud.core.provider.TrainingUpdateOutcome
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch

@Composable
internal fun DataControlsSettings(workspace: NativeWorkspaceState) {
    val account = workspace.accountScope
    val generation = workspace.workspaceGeneration
    var settings by remember(account, generation) { mutableStateOf<ProviderDataControls?>(null) }
    var failure by remember(account, generation) { mutableStateOf<String?>(null) }
    var loading by remember(account, generation) { mutableStateOf(true) }
    var attempt by remember(account, generation) { mutableIntStateOf(0) }
    var proposed by remember(account, generation) { mutableStateOf<Boolean?>(null) }

    if (account == null) {
        DataControlsConnection(workspace)
        return
    }

    LaunchedEffect(account, generation, attempt) {
        loading = true
        failure = null
        try {
            settings = workspace.dataControls(account, generation)
        } catch (_: TimeoutCancellationException) {
            failure = "ChatGPT took too long to load Data controls."
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failure = "ChatGPT couldn’t load Data controls."
        } finally {
            loading = false
        }
    }

    if (loading) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 20.dp))
    val current = settings
    if (current != null) {
        val allowed = current.trainingAllowed
        ListItem(
            headlineContent = { Text("Improve the model for everyone") },
            supportingContent = {
                Text(when {
                    current.trainingEditable -> "Allow eligible ChatGPT conversations to help improve models."
                    current.personal -> "ChatGPT limits changes to this setting for your account."
                    else -> "Your workspace may apply additional training policies."
                })
            },
            trailingContent = {
                if (allowed != null && current.trainingEditable) {
                    Switch(
                        checked = allowed,
                        enabled = !loading && failure == null,
                        onCheckedChange = { proposed = it },
                        modifier = Modifier.testTag("change_chatgpt_training")
                            .semantics { contentDescription = "Improve the model for everyone" },
                    )
                } else {
                    Text(preferenceLabel(allowed))
                }
            },
        )
        ListItem(
            headlineContent = { Text("Codex model improvement") },
            supportingContent = { Text("Account preference reported by ChatGPT") },
            trailingContent = { Text(preferenceLabel(current.codexTrainingAllowed)) },
        )
    }
    failure?.let {
        Text(it, Modifier.padding(horizontal = 20.dp, vertical = 8.dp), color = MaterialTheme.colorScheme.error)
        TextButton(enabled = !loading, onClick = { attempt++ }, modifier = Modifier.padding(horizontal = 12.dp)) {
            Text("Retry Data controls")
        }
    }
    SettingsRow("Archived chats", "Open or restore archived conversations") {
        workspace.showSettings(ChatGptSettingsPage.ARCHIVED_CHATS)
    }
    SettingsRow("Shared links", "View links to shared conversations") {
        workspace.showSettings(ChatGptSettingsPage.SHARED_LINKS)
    }

    proposed?.let { allowed ->
        TrainingPreferenceDialog(workspace, account, generation, allowed, observe = { settings = it }) {
            proposed = null
        }
    }
}

@Composable
internal fun DataControlsConnection(workspace: NativeWorkspaceState) {
    Column(Modifier.padding(20.dp)) {
        Text("Connect ChatGPT to load your account settings.")
        TextButton(onClick = { workspace.showSettings(ChatGptSettingsPage.ACCOUNT) }) { Text("Open account settings") }
    }
}

@Composable
private fun TrainingPreferenceDialog(
    workspace: NativeWorkspaceState,
    account: String,
    generation: Long,
    allowed: Boolean,
    observe: (ProviderDataControls) -> Unit,
    close: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var check by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    val action = if (allowed) "Turn on" else "Turn off"

    fun submit() {
        if (busy) return
        busy = true
        failure = null
        scope.launch {
            try {
                if (check) {
                    val current = workspace.dataControls(account, generation)
                    observe(current)
                    if (current.trainingAllowed == allowed) close()
                    else {
                        check = current.trainingAllowed == null
                        failure = if (check) "ChatGPT didn’t report the current setting."
                        else "ChatGPT still shows the setting as ${preferenceLabel(current.trainingAllowed).lowercase()}."
                    }
                } else {
                    val result = workspace.updateTraining(account, generation, allowed)
                    result.observation?.let(observe)
                    when (result.outcome) {
                        TrainingUpdateOutcome.CONFIRMED -> close()
                        TrainingUpdateOutcome.DECLINED -> failure = "ChatGPT declined the change."
                        TrainingUpdateOutcome.UNCONFIRMED -> {
                            check = true
                            failure = "Chud couldn’t confirm the change. Check the setting before retrying."
                        }
                    }
                }
            } catch (_: TimeoutCancellationException) {
                check = true
                failure = "ChatGPT took too long to respond. Check the setting before retrying."
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                check = true
                failure = "Chud couldn’t verify the change."
            } finally {
                busy = false
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) close() },
        properties = DialogProperties(dismissOnBackPress = !busy, dismissOnClickOutside = !busy),
        title = { Text("$action model improvement?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(if (allowed) "Eligible chats from this account can be used to improve OpenAI models."
                    else "You’re updating the model improvement preference for this ChatGPT account.")
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                failure?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy, onClick = ::submit, modifier = Modifier.testTag("confirm_training_change")) {
                Text(if (check) "Check setting" else action)
            }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = close) { Text("Cancel") } },
    )
}

private fun preferenceLabel(value: Boolean?): String = when (value) {
    true -> "On"
    false -> "Off"
    null -> "Unavailable"
}
