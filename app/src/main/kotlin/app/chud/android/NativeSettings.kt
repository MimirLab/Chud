package app.chud.android

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.chud.core.ChatGptSettingsPage
import app.chud.core.provider.ProviderUsage
import app.chud.core.provider.ProviderUsageWindow
import java.math.BigDecimal
import java.text.DateFormat
import java.text.NumberFormat
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException

@Composable
internal fun NativeSettingsDialog(
    workspace: NativeWorkspaceState,
    page: ChatGptSettingsPage,
    appearance: AppearancePreferences,
    signIn: () -> Unit,
    openLink: () -> Unit,
    appLinkAccess: AppLinkAccess? = null,
    requestDelete: ((ConversationDeleteTarget) -> Unit)? = null,
) {
    var aboutOpen by remember(page) { mutableStateOf(false) }
    val title = when (page) {
        ChatGptSettingsPage.INDEX -> "Settings"
        ChatGptSettingsPage.ACCOUNT -> "Account"
        ChatGptSettingsPage.USAGE -> "Usage"
        ChatGptSettingsPage.APPEARANCE -> "Appearance"
        ChatGptSettingsPage.ARCHIVED_CHATS -> "Archived chats"
        ChatGptSettingsPage.DATA_CONTROLS -> "Data controls"
        ChatGptSettingsPage.SHARED_LINKS -> "Shared links"
        ChatGptSettingsPage.VOICE -> "Voice"
        ChatGptSettingsPage.PERSONALIZATION -> "Personalization"
        ChatGptSettingsPage.SAVED_MEMORIES -> "Saved memories"
        ChatGptSettingsPage.APP_LINKS -> "App links"
    }
    Dialog(
        onDismissRequest = workspace::backSettings,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).testTag("native_settings")) {
                val root=page==ChatGptSettingsPage.INDEX
                MekToolbar(leading={WorkspaceIconButton(if(root)WorkspaceGlyph.CLOSE else WorkspaceGlyph.BACK,
                    if(root)"Close settings" else workspace.settingsBackLabel(),workspace::backSettings,plated=true)},
                    title={Text(title,Modifier.semantics{heading()},style=MaterialTheme.typography.titleLarge,maxLines=2,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)})
                key(page) {
                    val scroll = when (page) {
                        ChatGptSettingsPage.ARCHIVED_CHATS, ChatGptSettingsPage.SHARED_LINKS,
                        ChatGptSettingsPage.SAVED_MEMORIES -> Modifier
                        else -> Modifier.verticalScroll(rememberScrollState()).padding(vertical = 12.dp)
                    }
                    Column(Modifier.fillMaxSize().then(scroll)) {
                        when (page) {
                            ChatGptSettingsPage.INDEX -> SettingsIndex(workspace::showSettings) { aboutOpen = true }
                            ChatGptSettingsPage.ACCOUNT -> AccountSettings(workspace, signIn)
                            ChatGptSettingsPage.USAGE -> UsageSettings(workspace)
                            ChatGptSettingsPage.APPEARANCE -> AppearanceSettings(appearance)
                            ChatGptSettingsPage.ARCHIVED_CHATS -> ArchivedChatSettings(workspace, requestDelete)
                            ChatGptSettingsPage.DATA_CONTROLS -> DataControlsSettings(workspace)
                            ChatGptSettingsPage.SHARED_LINKS -> SharedLinkSettings(workspace)
                            ChatGptSettingsPage.VOICE -> VoiceSettings(workspace)
                            ChatGptSettingsPage.PERSONALIZATION -> PersonalizationSettings(workspace)
                            ChatGptSettingsPage.SAVED_MEMORIES -> SavedMemorySettings(workspace)
                            ChatGptSettingsPage.APP_LINKS -> AppLinkSettings(openLink, appLinkAccess)
                        }
                    }
                }
            }
        }
    }
    if (aboutOpen) ChudAboutDialog { aboutOpen = false }
}

@Composable
private fun SettingsIndex(open: (ChatGptSettingsPage) -> Unit, about: () -> Unit) {
    SettingsSection("ChatGPT")
    SettingsGroup {
        SettingsRow("Account","Connection and session",WorkspaceGlyph.ACCOUNT){open(ChatGptSettingsPage.ACCOUNT)}
        SettingsRow("Usage","Plan allowance and credits",WorkspaceGlyph.USAGE){open(ChatGptSettingsPage.USAGE)}
        SettingsRow("Voice","Listen to samples and choose a Read Aloud voice",WorkspaceGlyph.HEADPHONES){open(ChatGptSettingsPage.VOICE)}
        SettingsRow("Personalization","Custom instructions and memory",WorkspaceGlyph.SKETCH){open(ChatGptSettingsPage.PERSONALIZATION)}
        SettingsRow("Data controls","Model improvement and shared links",WorkspaceGlyph.SHIELD){open(ChatGptSettingsPage.DATA_CONTROLS)}
        SettingsRow("Archived chats","Open or restore archived conversations",WorkspaceGlyph.ARCHIVE){open(ChatGptSettingsPage.ARCHIVED_CHATS)}
    }
    SettingsSection("Chud")
    SettingsGroup {
        SettingsRow("Appearance","Fonts and table layout",WorkspaceGlyph.APPEARANCE){open(ChatGptSettingsPage.APPEARANCE)}
        SettingsRow("App links","Open ChatGPT links directly in Chud",WorkspaceGlyph.LINK){open(ChatGptSettingsPage.APP_LINKS)}
        SettingsRow("About Chud",stringResource(R.string.chud_identity),WorkspaceGlyph.SETTINGS,about)
    }
}

@Composable
internal fun ChudAboutDialog(close: () -> Unit) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text("About Chud") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()).testTag("chud_about"),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.chud_identity), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(R.string.chud_mek_disclaimer), fontFamily = ChudStencilFont,
                    style = MaterialTheme.typography.titleSmall)
                Text(stringResource(R.string.chud_mek_credit))
                Text(stringResource(R.string.chud_parody))
                Text(stringResource(R.string.chud_service_credit))
                Text(stringResource(R.string.chud_connection_explanation))
                Text(stringResource(R.string.chud_affiliation))
            }
        },
        confirmButton = { TextButton(onClick = close) { Text("Done") } },
    )
}

@Composable
private fun SettingsSection(label: String) {
    MekSectionHeading(label,Modifier.padding(start=20.dp,end=20.dp,top=18.dp,bottom=8.dp))
}

@Composable
private fun SettingsGroup(content:@Composable ColumnScope.()->Unit) {
    Surface(modifier=Modifier.fillMaxWidth().padding(horizontal=16.dp),shape=MekCutShape(9.dp),
        color=MaterialTheme.colorScheme.surfaceContainerLow,
        border=androidx.compose.foundation.BorderStroke(1.dp,MaterialTheme.colorScheme.outlineVariant)) {
        Column(content=content)
    }
}

@Composable
internal fun SettingsRow(title: String, detail: String, glyph: WorkspaceGlyph? = null, open: () -> Unit) {
    ListItem(
        headlineContent = { Text(title,style=MaterialTheme.typography.titleSmall) },
        supportingContent = { Text(detail,style=MaterialTheme.typography.bodySmall) },
        leadingContent = glyph?.let{{WorkspaceIcon(it)}},
        trailingContent = { WorkspaceIcon(WorkspaceGlyph.RIGHT) },
        colors=androidx.compose.material3.ListItemDefaults.colors(containerColor=androidx.compose.ui.graphics.Color.Transparent),
        modifier = Modifier.heightIn(min=64.dp).clickable(role = Role.Button, onClick = open),
    )
}

@Composable
private fun AccountSettings(workspace: NativeWorkspaceState, signIn: () -> Unit) {
    Column(Modifier.padding(horizontal = 20.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val connected = workspace.accountScope != null
        Text(if (connected) "Connected to ChatGPT" else "Connect ChatGPT", style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.chud_service_credit), style = MaterialTheme.typography.bodyMedium)
        Text(stringResource(R.string.chud_connection_explanation), style = MaterialTheme.typography.bodySmall)
        workspace.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (workspace.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        Button(enabled = !workspace.loading, onClick = if (connected) workspace::checkConnection else signIn) {
            Text(if (connected) "Check connection" else "Continue with ChatGPT")
        }
    }
}

@Composable
private fun AppearanceSettings(appearance: AppearancePreferences) {
    SettingsSection("Default table layout")
    Text("Applies to tables without a remembered choice. Automatic adapts to the available width.", Modifier.padding(horizontal = 16.dp))
    Column(Modifier.selectableGroup()) {
        for (layout in TableLayout.entries) {
            val selected = appearance.tables.defaultLayout == layout
            ListItem(headlineContent = { Text(layout.label) }, trailingContent = { RadioButton(selected, onClick = null) },
                modifier = Modifier.selectable(selected, role = Role.RadioButton, onClick = { appearance.tables.selectDefault(layout) }))
        }
    }
    TextButton(onClick = appearance.tables::resetSavedChoices) { Text("Reset saved table layouts") }
    SettingsSection("Typeface")
    Column(Modifier.selectableGroup()) {
        for(system in listOf(false,true)) {
            val selected=appearance.systemTypeface==system
            ListItem(headlineContent={Text(if(system)"Android system font" else "Mek lettering")},
                supportingContent={Text(if(system)"Use the device’s standard typeface" else "Readable condensed text and steel-cut headings")},
                trailingContent={RadioButton(selected,onClick=null)},
                modifier=Modifier.selectable(selected,role=Role.RadioButton,onClick={appearance.selectSystemTypeface(system)}))
        }
    }
}

private data class UsageRead(val values: ProviderUsage, val observedAt: Date)

@Composable
private fun UsageSettings(workspace: NativeWorkspaceState) {
    val account = workspace.accountScope
    val generation = workspace.workspaceGeneration
    var snapshot by remember(account, generation) { mutableStateOf<UsageRead?>(null) }
    var retry by remember(account, generation) { mutableIntStateOf(0) }
    var loading by remember(account, generation) { mutableStateOf(account != null) }
    var error by remember(account, generation) { mutableStateOf<String?>(null) }
    LaunchedEffect(account, generation, retry) {
        if (account == null) return@LaunchedEffect
        loading = true
        error = null
        try {
            snapshot = UsageRead(workspace.usage(account, generation), Date())
        } catch (_: TimeoutCancellationException) {
            error = "ChatGPT took too long to return usage."
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: ProviderReadFailure) {
            error = if (failure.code == 401 || failure.code == 409) "Check your ChatGPT connection to load usage."
            else "ChatGPT usage is unavailable right now."
        } catch (_: Exception) {
            error = "Chud couldn’t read ChatGPT usage."
        } finally {
            loading = false
        }
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        val current = snapshot
        if (account == null) {
            Text("Connect ChatGPT to see your usage.")
            TextButton(onClick = { workspace.showSettings(ChatGptSettingsPage.ACCOUNT) }) { Text("Open account settings") }
        } else {
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (current != null) {
                val usage = current.values
                Text("Plan allowance", style = MaterialTheme.typography.titleLarge)
                usage.plan?.let { plan ->
                    Text("Plan · ${plan.replace('_', ' ').replaceFirstChar(Char::titlecase)}", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                usage.primaryWindow?.let { UsageWindow(it, "Primary limit") }
                usage.secondaryWindow?.let { UsageWindow(it, "Secondary limit") }
                if (usage.primaryWindow == null && usage.secondaryWindow == null) Text("Usage windows unavailable")
                UsageCard {
                    Text("Credits", style = MaterialTheme.typography.titleMedium)
                    val credits = usage.credits
                    val balance = credits?.balance
                    Text(when {
                        credits?.unlimited == true -> "Unlimited"
                        balance != null -> number(balance)
                        else -> "Unavailable"
                    }, style = MaterialTheme.typography.headlineSmall)
                }
                Text("Updated ${dateAndTime(current.observedAt)}", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (current != null || error != null) TextButton(enabled = !loading, onClick = { retry++ }) { Text("Refresh usage") }
        }
    }
}

@Composable
private fun UsageWindow(window: ProviderUsageWindow, fallback: String) {
    UsageCard {
        val label = when (window.seconds) {
            18_000L -> "Five-hour limit"
            604_800L -> "Weekly limit"
            2_592_000L -> "30-day limit"
            else -> fallback
        }
        Text(label, style = MaterialTheme.typography.titleMedium)
        val remaining = window.remainingPercent
        if (remaining == null) {
            Text("Remaining allowance unavailable")
        } else {
            Text("${number(remaining)}% left", style = MaterialTheme.typography.headlineSmall)
            LinearProgressIndicator(progress = { remaining.toFloat() / 100f }, modifier = Modifier.fillMaxWidth())
        }
        window.resetsAt?.let { reset ->
            Text("Resets ${dateAndTime(Date(reset * 1_000))}", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun UsageCard(content: @Composable ColumnScope.() -> Unit) {
    Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.medium) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
    }
}

private fun number(value: BigDecimal): String = NumberFormat.getNumberInstance().apply {
    maximumFractionDigits = value.stripTrailingZeros().scale().coerceAtLeast(0)
}.format(value)

private fun dateAndTime(value: Date): String = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(value)
