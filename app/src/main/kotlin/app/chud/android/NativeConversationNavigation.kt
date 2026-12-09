package app.chud.android

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DrawerState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.chud.core.provider.ProviderConversation
import app.chud.core.provider.ProviderProject
import kotlinx.coroutines.CancellationException

internal enum class WorkspaceGlyph {
    HISTORY, OPTIONS, SEARCH, RIGHT, EXPAND, CLOSE, SAVE, HOME, CHAT, COPY, SPEAKER, DOWN, ACCOUNT, LINK, PAUSE, ADD,
    FOLDER, PHOTO, FILE, CAMERA, SKETCH, BACK, MICROPHONE, SEND, SHARE, FULLSCREEN, SETTINGS, ATTACH, PLAY, SKIP_BACK, SKIP_FORWARD, HEADPHONES, USAGE, SHIELD, ARCHIVE, APPEARANCE, REFRESH, DOWNLOAD, STOP,
}

@Composable
internal fun WorkspaceIconButton(glyph: WorkspaceGlyph, label: String, onClick: () -> Unit, enabled: Boolean = true, plated: Boolean = false) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(48.dp).then(if(plated)Modifier.mekPlate(role=MekPlateRole.INSET,cut=7.dp)else Modifier).semantics { contentDescription = label },
    ) { WorkspaceIcon(glyph) }
}

@Composable
internal fun WorkspaceIcon(glyph: WorkspaceGlyph) {
    val asset=when(glyph) {
        WorkspaceGlyph.CHAT -> R.drawable.ic_chud_chat
        WorkspaceGlyph.SETTINGS -> R.drawable.ic_chud_settings
        WorkspaceGlyph.MICROPHONE -> R.drawable.ic_chud_microphone
        WorkspaceGlyph.SEND -> R.drawable.ic_chud_send
        WorkspaceGlyph.ATTACH -> R.drawable.ic_chud_attach
        WorkspaceGlyph.PAUSE -> R.drawable.ic_chud_pause
        WorkspaceGlyph.PLAY -> R.drawable.ic_chud_play
        WorkspaceGlyph.SKIP_BACK -> R.drawable.ic_chud_skip_back
        WorkspaceGlyph.SKIP_FORWARD -> R.drawable.ic_chud_skip_forward
        WorkspaceGlyph.HEADPHONES -> R.drawable.ic_chud_headphones
        WorkspaceGlyph.USAGE -> R.drawable.ic_chud_usage
        WorkspaceGlyph.SHIELD -> R.drawable.ic_chud_shield
        WorkspaceGlyph.ARCHIVE -> R.drawable.ic_chud_archive
        WorkspaceGlyph.APPEARANCE -> R.drawable.ic_chud_appearance
        WorkspaceGlyph.REFRESH -> R.drawable.ic_chud_refresh
        else -> null
    }
    if(asset!=null){Icon(painterResource(asset),contentDescription=null,modifier=Modifier.size(24.dp));return}
    val color = LocalContentColor.current
    Canvas(Modifier.size(24.dp)) {
        fun at(x: Float, y: Float) = Offset(x * size.width / 24f, y * size.height / 24f)
        fun extent(width: Float, height: Float) = Size(width * size.width / 24f, height * size.height / 24f)
        fun stroke(x: Float, y: Float, toX: Float, toY: Float) {
            drawLine(color, at(x, y), at(toX, toY), 1.65.dp.toPx(), StrokeCap.Round)
        }
        when (glyph) {
            WorkspaceGlyph.STOP -> drawRoundRect(color, at(5f, 5f), extent(14f, 14f), androidx.compose.ui.geometry.CornerRadius(2.dp.toPx()))
            WorkspaceGlyph.DOWNLOAD -> {
                stroke(12f, 3f, 12f, 15f); stroke(7f, 10f, 12f, 15f); stroke(17f, 10f, 12f, 15f)
                stroke(4f, 16f, 4f, 21f); stroke(4f, 21f, 20f, 21f); stroke(20f, 21f, 20f, 16f)
            }
            WorkspaceGlyph.ATTACH,WorkspaceGlyph.PLAY,WorkspaceGlyph.SKIP_BACK,WorkspaceGlyph.SKIP_FORWARD,WorkspaceGlyph.HEADPHONES,WorkspaceGlyph.USAGE,WorkspaceGlyph.SHIELD,WorkspaceGlyph.ARCHIVE,WorkspaceGlyph.APPEARANCE,WorkspaceGlyph.REFRESH -> Unit
            WorkspaceGlyph.SETTINGS -> {
                drawCircle(color, 6.8f * size.width / 24f, at(12f, 12f), style = Stroke(1.65.dp.toPx()))
                drawCircle(color, 2.5f * size.width / 24f, at(12f, 12f), style = Stroke(1.65.dp.toPx()))
                for (step in 0..7) {
                    val angle = step * kotlin.math.PI / 4
                    val x = kotlin.math.cos(angle).toFloat(); val y = kotlin.math.sin(angle).toFloat()
                    stroke(12f + 7f * x, 12f + 7f * y, 12f + 10f * x, 12f + 10f * y)
                }
            }
            WorkspaceGlyph.HISTORY -> {
                stroke(4f, 6f, 20f, 6f)
                stroke(4f, 12f, 16f, 12f)
                stroke(4f, 18f, 12f, 18f)
            }
            WorkspaceGlyph.OPTIONS -> for (x in listOf(6f, 12f, 18f)) {
                drawCircle(color, 1.4.dp.toPx(), at(x, 12f))
            }
            WorkspaceGlyph.SEARCH -> {
                drawCircle(color, 5.3.dp.toPx(), at(10.5f, 10.5f),
                    style = Stroke(1.6.dp.toPx()))
                stroke(15f, 15f, 20f, 20f)
            }
            WorkspaceGlyph.RIGHT -> {
                stroke(10f, 6f, 16f, 12f)
                stroke(16f, 12f, 10f, 18f)
            }
            WorkspaceGlyph.BACK -> {
                stroke(19f, 12f, 5f, 12f)
                stroke(5f, 12f, 11f, 6f)
                stroke(5f, 12f, 11f, 18f)
            }
            WorkspaceGlyph.EXPAND -> {
                stroke(6f, 9f, 12f, 15f)
                stroke(12f, 15f, 18f, 9f)
            }
            WorkspaceGlyph.FULLSCREEN -> {
                stroke(14f, 4f, 20f, 4f)
                stroke(20f, 4f, 20f, 10f)
                stroke(20f, 4f, 14f, 10f)
                stroke(4f, 14f, 4f, 20f)
                stroke(4f, 20f, 10f, 20f)
                stroke(4f, 20f, 10f, 14f)
            }
            WorkspaceGlyph.CLOSE -> {
                stroke(6f, 6f, 18f, 18f)
                stroke(18f, 6f, 6f, 18f)
            }
            WorkspaceGlyph.SAVE -> {
                stroke(7f, 5f, 17f, 5f)
                stroke(7f, 5f, 7f, 19f)
                stroke(17f, 5f, 17f, 19f)
                stroke(7f, 19f, 12f, 15f)
                stroke(12f, 15f, 17f, 19f)
            }
            WorkspaceGlyph.HOME -> {
                stroke(3f, 11f, 12f, 4f)
                stroke(12f, 4f, 21f, 11f)
                stroke(5f, 10f, 5f, 20f)
                stroke(5f, 20f, 19f, 20f)
                stroke(19f, 20f, 19f, 10f)
            }
            WorkspaceGlyph.CHAT -> {
                drawRoundRect(color, at(4f, 4f), extent(16f, 13f),
                    cornerRadius = CornerRadius(3.dp.toPx()), style = Stroke(1.65.dp.toPx()))
                stroke(7f, 17f, 7f, 21f)
                stroke(7f, 21f, 11f, 17f)
            }
            WorkspaceGlyph.COPY -> {
                drawRoundRect(color, at(8f, 8f), extent(12f, 12f),
                    cornerRadius = CornerRadius(2.dp.toPx()), style = Stroke(1.65.dp.toPx()))
                stroke(4f, 15f, 4f, 4f)
                stroke(4f, 4f, 15f, 4f)
            }
            WorkspaceGlyph.SPEAKER -> {
                stroke(4f, 10f, 7f, 10f)
                stroke(4f, 10f, 4f, 14f)
                stroke(4f, 14f, 7f, 14f)
                stroke(7f, 10f, 12f, 5f)
                stroke(7f, 14f, 12f, 19f)
                stroke(12f, 5f, 12f, 19f)
                drawArc(color, -53f, 106f, false, at(8.5f, 5f), extent(12f, 14f),
                    style = Stroke(1.65.dp.toPx(), cap = StrokeCap.Round))
            }
            WorkspaceGlyph.MICROPHONE -> {
                val outline = Stroke(1.65.dp.toPx(), cap = StrokeCap.Round)
                drawRoundRect(
                    color, at(9f, 3f), extent(6f, 11f), cornerRadius = CornerRadius(3.dp.toPx()), style = outline,
                )
                drawArc(color, 0f, 180f, false, at(5.5f, 5f), extent(13f, 13f), style = outline)
                stroke(12f, 18f, 12f, 21f)
            }
            WorkspaceGlyph.PAUSE -> {
                stroke(9f, 5f, 9f, 19f)
                stroke(15f, 5f, 15f, 19f)
            }
            WorkspaceGlyph.SEND -> {
                stroke(12f, 20f, 12f, 4f)
                stroke(5f, 11f, 12f, 4f)
                stroke(12f, 4f, 19f, 11f)
            }
            WorkspaceGlyph.ADD -> {
                stroke(12f, 5f, 12f, 19f)
                stroke(5f, 12f, 19f, 12f)
            }
            WorkspaceGlyph.FOLDER -> {
                drawRoundRect(color, at(3f, 8f), extent(18f, 12f), cornerRadius = CornerRadius(2.dp.toPx()),
                    style = Stroke(1.65.dp.toPx()))
                stroke(4f, 8f, 4f, 5f)
                stroke(4f, 5f, 10f, 5f)
                stroke(10f, 5f, 13f, 8f)
            }
            WorkspaceGlyph.PHOTO -> {
                drawRoundRect(color, at(4f, 4f), extent(16f, 16f), cornerRadius = CornerRadius(2.dp.toPx()),
                    style = Stroke(1.65.dp.toPx()))
                drawCircle(color, 1.3.dp.toPx(), at(15.5f, 8.5f))
                stroke(4f, 16f, 9f, 11f)
                stroke(9f, 11f, 17f, 19f)
            }
            WorkspaceGlyph.FILE -> {
                stroke(6f, 4f, 14f, 4f)
                stroke(14f, 4f, 19f, 9f)
                stroke(19f, 9f, 19f, 20f)
                stroke(19f, 20f, 6f, 20f)
                stroke(6f, 20f, 6f, 4f)
                stroke(14f, 4f, 14f, 9f)
                stroke(14f, 9f, 19f, 9f)
                stroke(9f, 15f, 16f, 15f)
            }
            WorkspaceGlyph.CAMERA -> {
                drawRoundRect(color, at(3f, 7f), extent(18f, 13f), cornerRadius = CornerRadius(2.dp.toPx()),
                    style = Stroke(1.65.dp.toPx()))
                drawCircle(color, 3.25.dp.toPx(), at(12f, 13.5f), style = Stroke(1.65.dp.toPx()))
                stroke(7f, 7f, 9f, 4f)
                stroke(9f, 4f, 15f, 4f)
                stroke(15f, 4f, 17f, 7f)
            }
            WorkspaceGlyph.SKETCH -> {
                val path = androidx.compose.ui.graphics.Path().apply {
                    moveTo(at(3f, 14f).x, at(3f, 14f).y)
                    quadraticTo(at(16f, 1f).x, at(16f, 1f).y, at(10f, 13f).x, at(10f, 13f).y)
                    quadraticTo(at(4f, 23f).x, at(4f, 23f).y, at(15f, 14f).x, at(15f, 14f).y)
                    quadraticTo(at(22f, 8f).x, at(22f, 8f).y, at(17f, 18f).x, at(17f, 18f).y)
                    lineTo(at(21f, 17f).x, at(21f, 17f).y)
                }
                drawPath(path, color, style = Stroke(1.65.dp.toPx(), cap = StrokeCap.Round))
            }
            WorkspaceGlyph.DOWN -> {
                stroke(12f, 5f, 12f, 19f)
                stroke(6f, 13f, 12f, 19f)
                stroke(12f, 19f, 18f, 13f)
            }
            WorkspaceGlyph.ACCOUNT -> {
                val outline = Stroke(1.65.dp.toPx(), cap = StrokeCap.Round)
                drawCircle(color, 3.3.dp.toPx(), at(12f, 7.5f), style = outline)
                drawArc(color, 180f, 180f, false, at(4f, 14f), extent(16f, 10f), style = outline)
            }
            WorkspaceGlyph.SHARE -> {
                stroke(12f, 16f, 12f, 3f)
                stroke(7f, 8f, 12f, 3f)
                stroke(12f, 3f, 17f, 8f)
                stroke(4f, 13f, 4f, 21f)
                stroke(4f, 21f, 20f, 21f)
                stroke(20f, 21f, 20f, 13f)
            }
            WorkspaceGlyph.LINK -> {
                val outline = Stroke(1.65.dp.toPx(), cap = StrokeCap.Round)
                drawArc(color, 40f, 220f, false, at(3f, 10f), extent(11f, 11f), style = outline)
                drawArc(color, 220f, 220f, false, at(10f, 3f), extent(11f, 11f), style = outline)
                stroke(9f, 15f, 15f, 9f)
            }
        }
    }
}

@Composable
internal fun ConversationHistoryDrawer(
    drawer: DrawerState,
    workspace: NativeWorkspaceState,
    close: () -> Unit,
    open: (ProviderConversation) -> Unit,
    openProjects: () -> Unit,
    openProject: (ProviderProject) -> Unit,
    openProjectChat: (ProviderProject, ProviderConversation) -> Unit,
    openHome: () -> Unit,
    openSettings: () -> Unit,
    openDot: (() -> Unit)? = null,
    requestDelete: ((ProviderConversation) -> Unit)? = null,
    refresh: () -> Unit,
) {
    val account = workspace.accountScope
    val generation = workspace.workspaceGeneration
    val keyboard = LocalSoftwareKeyboardController.current
    var query by remember(account, generation) { mutableStateOf("") }
    val searching = account != null && query.isNotBlank()
    val search = rememberHistorySearch(workspace, query, drawer.isOpen)
    val directory = workspace.projectDirectory
    val projects = directory.projects
    val project = projects.snapshot.items.firstOrNull { it.id == directory.expandedId }
    val projectChats = project?.let { directory.chats(it.id) }
    LaunchedEffect(drawer.isOpen, searching, account, generation) {
        if (drawer.isOpen && !searching && account != null) directory.refreshProjects()
    }
    LaunchedEffect(drawer.isOpen, searching, account, generation, project?.id, workspace.conversationRevision) {
        if (drawer.isOpen && !searching && account != null && project != null) directory.refreshChats(project.id)
    }
    ModalDrawerSheet(
        drawerState = drawer,
        modifier = Modifier.widthIn(max = 318.dp).testTag("history_drawer"),
        drawerShape = MekCutShape(12.dp,uneven=true),
        drawerContainerColor = MaterialTheme.colorScheme.background,
        windowInsets = WindowInsets.safeDrawing,
    ) {
        MekToolbar(title={Text("History",Modifier.semantics{heading()},style=MaterialTheme.typography.titleLarge)},
            actions={WorkspaceIconButton(WorkspaceGlyph.CLOSE,"Close history",close,plated=true)})
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            placeholder = { Text("Search chats") },
            enabled = account != null,
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
            leadingIcon = { WorkspaceIcon(WorkspaceGlyph.SEARCH) },
            trailingIcon = if (query.isEmpty()) null else {
                { WorkspaceIconButton(WorkspaceGlyph.CLOSE, "Clear search", { query = "" }) }
            },
            shape = MekCutShape(8.dp),
            colors = OutlinedTextFieldDefaults.colors(
                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                unfocusedBorderColor = Color.Transparent,
            ),
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 14.dp)
                .semantics { contentDescription = "Search chats" },
        )
        LazyColumn(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 10.dp).testTag("history_list")) {
            if (searching) {
                historySearchResults(search, workspace.selected?.takeUnless { it.shared }?.id) { match ->
                    workspace.openSearchMatch(match, account, generation)
                    close()
                }
            } else if (account != null) {
                item {
                    Row(Modifier.fillMaxWidth().padding(horizontal=2.dp,vertical=6.dp).height(IntrinsicSize.Min),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        MekNavigationAction("Chat home",WorkspaceGlyph.HOME,openHome,Modifier.weight(1f).fillMaxHeight(),
                            selected=workspace.selected==null&&!workspace.projectsOpen)
                        if(openDot!=null)MekNavigationAction("Your Dot",WorkspaceGlyph.CHAT,openDot,Modifier.weight(1f).fillMaxHeight())
                    }
                }
                item {
                    Row(Modifier.fillMaxWidth().padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        DrawerSectionTitle("Projects", Modifier.weight(1f))
                        TextButton(onClick = openProjects) { Text("All projects") }
                    }
                }
                if (!projects.snapshot.loaded && projects.refreshing) item { DrawerProjectStatus("Loading projects…") }
                projects.error?.let { message -> item {
                    DrawerProjectStatus(message)
                    TextButton(onClick = directory::refreshProjects, enabled = !projects.refreshing) { Text("Retry projects") }
                } }
                projects.snapshot.items.forEach { candidate ->
                    val active = project?.id == candidate.id
                    item(key = "project-${candidate.id}") {
                        Row(
                            Modifier.fillMaxWidth().clip(MekCutShape(7.dp))
                                .background(if (active) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
                                .semantics { stateDescription = if (active) "Expanded" else "Collapsed" }
                                .clickable(role = Role.Button) { directory.expandedId = if (active) null else candidate.id }
                                .heightIn(min = 48.dp).padding(horizontal = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            WorkspaceIcon(WorkspaceGlyph.FOLDER)
                            Text(candidate.title ?: "Untitled project", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            WorkspaceIcon(if (active) WorkspaceGlyph.EXPAND else WorkspaceGlyph.RIGHT)
                        }
                    }
                    if (active) {
                        if (projectChats?.snapshot?.loaded != true) item { DrawerProjectStatus("Loading project chats…") }
                        projectChats?.error?.let { message -> item { DrawerProjectStatus(message) } }
                        if (projectChats?.error != null) item {
                            TextButton(onClick = { directory.refreshChats(candidate.id) }, enabled = !projectChats.refreshing,
                                modifier = Modifier.padding(start = 24.dp)) { Text("Retry project chats") }
                        }
                        items(projectChats?.snapshot?.items.orEmpty(), key = { "project-chat-${candidate.id}-${it.id}" }) { chat ->
                            Box(Modifier.padding(start = 24.dp)) {
                                ConversationLink(chat, workspace.selected?.id == chat.id,
                                    onLongClick = requestDelete?.let { { it(chat) } }) { openProjectChat(candidate, chat) }
                            }
                        }
                        if (projectChats?.snapshot?.nextCursor != null) item {
                            TextButton(onClick = { directory.moreChats(candidate.id) }, enabled = !projectChats.refreshing,
                                modifier = Modifier.padding(start = 24.dp)) { Text("More project chats") }
                        }
                        item { TextButton(onClick = { openProject(candidate) }, modifier = Modifier.padding(start = 24.dp)) { Text("Open project") } }
                    }
                }
                if (projects.snapshot.nextCursor != null) item {
                    if (projects.refreshing) DrawerProjectStatus("Loading more projects…")
                    else TextButton(onClick = directory::moreProjects) { Text("More projects") }
                }
                if (projects.snapshot.loaded && projects.snapshot.items.isEmpty() && projects.error == null && !projects.refreshing) {
                    item { DrawerProjectStatus("No projects in this workspace.") }
                }
                item { DrawerSectionTitle("Recents", Modifier.padding(start = 12.dp, top = 12.dp, bottom = 6.dp)) }
                if (workspace.conversations.isEmpty() && !workspace.loading) {
                    item {
                        Text("No conversations are loaded.", Modifier.padding(12.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                items(workspace.conversations, key = { it.id }) { conversation ->
                    ConversationLink(conversation, workspace.selected?.id == conversation.id,
                        onLongClick = requestDelete?.let { { it(conversation) } }, onClick = { open(conversation) })
                }
                if (workspace.nextOffset != null) {
                    item { TextButton(onClick = workspace::loadMore, enabled = !workspace.loading) { Text("Load more") } }
                }
            }
        }
        HorizontalDivider(color=MaterialTheme.colorScheme.outlineVariant)
        Row(Modifier.fillMaxWidth().padding(8.dp).height(IntrinsicSize.Min),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            MekNavigationAction("Settings",WorkspaceGlyph.SETTINGS,openSettings,Modifier.weight(1f).fillMaxHeight())
            MekNavigationAction("Refresh history",WorkspaceGlyph.REFRESH,refresh,Modifier.weight(1f).fillMaxHeight(),enabled=!workspace.loading)
        }
    }
}

@Composable
private fun DrawerSectionTitle(title: String, modifier: Modifier) {
    MekSectionHeading(title,modifier)
}

@Composable
private fun DrawerProjectStatus(message: String) {
    Text(message, Modifier.padding(start = 36.dp, top = 6.dp, bottom = 6.dp), style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun ConversationLink(
    conversation: ProviderConversation,
    selected: Boolean = false,
    trailingArrow: Boolean = false,
    supportingContent: (@Composable ColumnScope.() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val shape = MekCutShape(8.dp)
    val fill = if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent
    Row(
        Modifier.fillMaxWidth().padding(vertical=3.dp).clip(shape).background(fill)
            .then(if(trailingArrow)Modifier.mekPlate(active=selected,role=MekPlateRole.INSET,cut=8.dp)else Modifier).testTag("native_conversation_row")
            .semantics { this.selected = selected }.combinedClickable(role = Role.Button, onClick = onClick,
                onLongClick = onLongClick, onLongClickLabel = if (onLongClick != null) "Delete chat" else null)
            .heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 9.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (trailingArrow) WorkspaceIcon(WorkspaceGlyph.CHAT)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                conversation.title ?: "Untitled conversation",
                style = MaterialTheme.typography.bodyLarge,
                maxLines = if (supportingContent != null) 2 else 1,
                overflow = TextOverflow.Ellipsis,
            )
            supportingContent?.invoke(this)
        }
        if (trailingArrow) WorkspaceIcon(WorkspaceGlyph.RIGHT)
    }
}

@Composable
internal fun ChudWordmark() {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
        Icon(painterResource(R.drawable.ic_chud_emblem),null,Modifier.size(36.dp),tint=Color.Unspecified)
        Text("CHUD",fontFamily=ChudBrandFont,fontSize=32.sp,lineHeight=38.sp,letterSpacing=.5.sp,
            color=MaterialTheme.colorScheme.onSurface)
    }
}
