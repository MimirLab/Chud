package app.chud.android

import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.chud.core.provider.ProviderPlugin
import app.chud.core.provider.ProviderProject

@Composable
internal fun NewChatContextBar(
    entry: ComposerControlsState?, workMode: Boolean, plugins: List<ProviderPlugin>?,
    project: () -> Unit, files: () -> Unit, selectPlugins: () -> Unit,
) {
    val chosen = entry?.context?.project
    val eligible = plugins?.filter { it.available }
    val selected = eligible?.count { it.id !in entry?.context?.disabledPluginIds.orEmpty() }
    val enabled = entry?.loaded == true && !entry.busy
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("new_chat_context"), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FilterChip(selected = chosen != null, enabled = enabled, onClick = project,
            modifier = Modifier.weight(1f).semantics { contentDescription = chosen?.title?.let { "Project: $it" } ?: "Choose project" },
            label = { Text(chosen?.title ?: "Project", maxLines = 1, overflow = TextOverflow.Ellipsis) })
        FilterChip(selected = entry?.files?.isNotEmpty() == true, enabled = enabled, onClick = files,
            modifier = Modifier.weight(1f).semantics { contentDescription = "Choose new-chat files" },
            label = { Text(if (entry?.files.isNullOrEmpty()) "Files" else "Files ${entry?.files?.size}", maxLines = 1, overflow = TextOverflow.Ellipsis) })
        FilterChip(selected = workMode && entry?.context?.disabledPluginIds != null, enabled = enabled, onClick = selectPlugins,
            modifier = Modifier.weight(1f).semantics { contentDescription = "Choose plugins" },
            label = { Text(if (workMode && selected != null) "Plugins $selected" else "Plugins", maxLines = 1, overflow = TextOverflow.Ellipsis) })
    }
}

@Composable
internal fun NewChatProjectPicker(
    directory: ProjectDirectory, current: ProviderProject?, workMode: Boolean, busy: Boolean,
    choose: (ProviderProject?) -> Unit, close: () -> Unit, create: (() -> Unit)? = null, error: String? = null,
) {
    var query by remember { mutableStateOf("") }
    val listing = directory.projects
    val ids = listing.snapshot.items.map { it.id }
    LaunchedEffect(directory) { directory.refreshProjects() }
    LaunchedEffect(directory, ids) { ids.forEach { directory.refreshDetails(it, force = true) } }
    AlertDialog(onDismissRequest = close, title = { Text("Project") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(query, { query = it }, placeholder = { Text("Search projects") }, singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("new_chat_project_search"))
            if (create != null) TextButton(onClick = create, enabled = !busy) { Text("New project") }
            TextButton(onClick = { choose(null) }, enabled = !busy, modifier = Modifier.testTag("new_chat_no_project")) { Text("Don’t work in a project") }
            if (!listing.snapshot.loaded && listing.refreshing) LinearProgressIndicator(Modifier.fillMaxWidth())
            listing.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp).testTag("new_chat_project_list")) {
                items(listing.snapshot.items.filter { query.isBlank() || it.title.orEmpty().contains(query, ignoreCase = true) }, key = { it.id }) { item ->
                    val availability = directory.availability(item.id)
                    val details = availability.details
                    val allowed = !availability.unavailable && details != null && if (workMode) details.supportsWork else details.chatCompatible
                    val note = when {
                        availability.code == 423 -> "Locked"
                        availability.unavailable -> "Unavailable"
                        details == null && availability.refreshing -> "Checking availability…"
                        details == null -> "Couldn’t check this project"
                        workMode && !details.supportsWork -> "Unavailable for Work"
                        !details.chatCompatible -> "Unavailable for Chat"
                        availability.code != null -> "Last available settings"
                        else -> null
                    }
                    Row(Modifier.fillMaxWidth().clickable(enabled = allowed && !busy, role = Role.RadioButton) { choose(details?.project ?: item) }
                        .padding(vertical = 8.dp).semantics { selected = current?.id == item.id }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = current?.id == item.id, onClick = null, enabled = allowed && !busy)
                        Column(Modifier.weight(1f).padding(start = 8.dp)) {
                            Text(details?.project?.title ?: item.title ?: "Untitled project", color = if (allowed) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
                            note?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        }
                    }
                }
            }
        }
    }, confirmButton = { TextButton(onClick = close) { Text("Done") } })
}

@Composable
internal fun NewChatPluginPicker(
    catalog: PluginCatalog, preference: List<String>?, workMode: Boolean, busy: Boolean,
    apply: (List<String>?) -> Unit, close: () -> Unit, error: String? = null,
) {
    var disabled by remember { mutableStateOf(preference?.toSet().orEmpty()) }
    var explicit by remember { mutableStateOf(preference != null) }
    var dirty by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    LaunchedEffect(catalog) { catalog.refresh() }
    fun done() {
        val known = catalog.items?.map { it.id }?.toSet()
        val value = if (explicit) disabled.filter { known == null || it in known }.sorted() else null
        if (!dirty && value == preference?.sorted()) close()
        else if (!busy) apply(value)
    }
    AlertDialog(onDismissRequest = ::done, title = { Text("Plugins") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!workMode) Text("Choose a Work model to change plugins for a new chat.", style = MaterialTheme.typography.bodyMedium)
            OutlinedTextField(query, { query = it }, placeholder = { Text("Search plugins") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            if (catalog.items == null && catalog.refreshing) LinearProgressIndicator(Modifier.fillMaxWidth())
            catalog.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (workMode) TextButton(onClick = { disabled = emptySet(); explicit = false; dirty = true }, enabled = !busy) { Text("Use account defaults") }
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp).testTag("new_chat_plugin_list")) {
                items(catalog.items.orEmpty().filter { query.isBlank() || it.title.contains(query, true) }, key = { it.id }) { item ->
                    val available = item.available && workMode && !busy
                    Row(Modifier.fillMaxWidth().toggleable(value = item.available && item.id !in disabled, enabled = available, role = Role.Checkbox) { checked ->
                        disabled = if (checked) disabled - item.id else disabled + item.id
                        explicit = true
                        dirty = true
                    }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = item.available && item.id !in disabled, onCheckedChange = null, enabled = available)
                        Column(Modifier.weight(1f).padding(start = 8.dp)) {
                            Text(item.title)
                            val text = when {
                                item.requiresLocalExecutor == true -> "Requires a connected computer"
                                item.enabled != true -> "Disabled in account"
                                item.status != "ENABLED" -> "Unavailable in account"
                                else -> item.description
                            }
                            text?.let { Text(it, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        }
                    }
                }
            }
            if (catalog.error != null) TextButton(onClick = catalog::refresh, enabled = !catalog.refreshing) { Text("Retry plugins") }
        }
    }, confirmButton = { TextButton(onClick = ::done, enabled = !busy) { Text("Done") } })
}

@Composable
internal fun NewChatFilesPicker(entry: ComposerControlsState, photos: () -> Unit, files: () -> Unit, library: () -> Unit,
                               remove: (ComposerAttachment) -> Unit, close: () -> Unit) {
    AlertDialog(onDismissRequest = close, title = { Text("Files") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = photos, enabled = !entry.busy) { Text("Photos") }
            TextButton(onClick = files, enabled = !entry.busy) { Text("Device files") }
            TextButton(onClick = library, enabled = !entry.busy) { Text("Add from library") }
            if (entry.files.isNotEmpty()) {
                HorizontalDivider()
                Text("Attached", style = MaterialTheme.typography.labelMedium)
                LazyColumn(Modifier.heightIn(max = 220.dp)) { items(entry.files, key = { it.id }) { file ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(file.name, Modifier.weight(1f).padding(vertical = 6.dp))
                        WorkspaceIconButton(WorkspaceGlyph.CLOSE, "Remove ${file.name}", { remove(file) }, enabled = !entry.busy)
                    }
                } }
            }
            entry.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }, confirmButton = { TextButton(onClick = close) { Text("Done") } })
}

@Composable
internal fun NewProjectDialog(session: NewProjectSession, workMode: Boolean, canUse: Boolean,
                             use: (PendingProjectCreate) -> Unit, checkProjects: () -> Unit, close: () -> Unit) {
    var name by remember { mutableStateOf("") }
    val pending = session.pending
    val phase = pending?.phase
    AlertDialog(onDismissRequest = close, title = { Text("New project") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (pending == null) OutlinedTextField(name, { if (it.length <= 50) name = it }, label = { Text("Project name") },
                singleLine = true, enabled = !session.busy, supportingText = { Text("${name.length}/50") },
                modifier = Modifier.fillMaxWidth().testTag("new_project_name"))
            else {
                Text(pending.project?.title ?: pending.intent.name, style = MaterialTheme.typography.titleMedium)
                Text(when (phase) {
                    ProjectCreatePhase.READY -> "Ready to create."
                    ProjectCreatePhase.UNKNOWN -> "ChatGPT may have created this project. Check your projects before creating another."
                    ProjectCreatePhase.RECEIPT -> "Created. Checking project availability…"
                    ProjectCreatePhase.CONFIRMED -> "Project created."
                    else -> ""
                })
            }
            if (session.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            session.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (!session.busy && phase == ProjectCreatePhase.UNKNOWN) {
                TextButton(onClick = checkProjects) { Text("Check projects") }
                TextButton(onClick = session::reviewedUnknown) { Text("I’ve checked projects") }
            }
            if (!session.busy && (phase == ProjectCreatePhase.RECEIPT || phase == ProjectCreatePhase.CONFIRMED && !canUse))
                TextButton(onClick = session::check) { Text("Check availability") }
            if (phase == ProjectCreatePhase.CONFIRMED && !canUse) Text("This project isn’t currently available for the selected model.")
        }
    }, confirmButton = {
        when (phase) {
            null -> TextButton(onClick = { session.create(name, workMode) }, enabled = !session.busy && name.trim().length in 1..50) { Text("Create") }
            ProjectCreatePhase.READY -> TextButton(onClick = session::continueReady, enabled = !session.busy) { Text("Create") }
            ProjectCreatePhase.CONFIRMED -> TextButton(onClick = { if (pending != null) use(pending) }, enabled = !session.busy && canUse) { Text("Use project") }
            else -> TextButton(onClick = close) { Text("Done") }
        }
    }, dismissButton = {
        if (phase == ProjectCreatePhase.READY) TextButton(onClick = session::cancelReady, enabled = !session.busy) { Text("Cancel creation") }
        else TextButton(onClick = close) { Text("Close") }
    })
}
