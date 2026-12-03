package com.hilex.app.projects.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.helix.core.workspace.FileScopePath
import com.hilex.app.AppContainer
import com.hilex.app.R
import com.hilex.app.projects.ProjectParentDirectory
import com.hilex.app.ui.FileConversationHandoff
import com.hilex.app.ui.FilesScreen
import com.hilex.app.ui.MemoryDialog
import com.hilex.app.ui.SettingsActions
import com.helix.ui.shared.R as SharedR

@Composable
@Suppress("FunctionName", "LongMethod", "CyclomaticComplexMethod")
internal fun ProjectDetailScreen(
    container: AppContainer,
    id: String,
    onOpenSession: (String) -> Unit,
    onDeleted: () -> Unit,
    onOpenTask: (String) -> Unit,
    onOpenCommand: (String, String) -> Unit,
    onOpenDraft: () -> Unit = {},
) {
    val service = container.projects ?: return
    val projects by service.projects.collectAsStateWithLifecycle(emptyList())
    val memberships by service.memberships.collectAsStateWithLifecycle(emptyList())
    val project = projects.firstOrNull { it.id == id }
    if (project == null) {
        Text(stringResource(R.string.project_missing))
        return
    }
    val members = memberships.filter { it.projectId == id }.map { it.sessionId }.toSet()
    var tab by androidx.compose.runtime.saveable
        .rememberSaveable(id) { mutableStateOf(0) }
    var editing by androidx.compose.runtime.saveable
        .rememberSaveable(id) { mutableStateOf(false) }
    var deleting by remember(id) { mutableStateOf(false) }
    var memoryOpen by androidx.compose.runtime.saveable
        .rememberSaveable(id) { mutableStateOf(false) }
    val actions = rememberProjectActions()
    val context = LocalContext.current
    val parent = remember(context, container) { ProjectParentDirectory(context, container) }
    var expectedSession by rememberSaveable(id) { mutableStateOf<String?>(null) }
    val directory = FileScopePath(project.workspaceId, project.relativePath).toModelReference()
    val access =
        rememberProjectAccess(parent, actions) { operation ->
            when (operation) {
                "files" -> {
                    tab = 1
                }

                "draft" -> {
                    check(container.chatService.newProjectDraft(id, expectedSession) != null) { "PROJECT_CHANGED" }
                    onOpenDraft()
                }
            }
        }
    Column(Modifier.fillMaxSize().testTag("screen-project-detail")) {
        Column(Modifier.padding(12.dp)) {
            Text(project.name, style = MaterialTheme.typography.titleLarge, maxLines = 2)
            if (project.description.isNotBlank()) Text(project.description, maxLines = 3)
            if (project.archivedAt != null) Text(stringResource(R.string.project_archived))
            SettingsActions {
                TextButton(
                    { editing = true },
                    enabled = !actions.busy,
                    modifier = Modifier.testTag("project-edit"),
                ) {
                    Text(stringResource(R.string.project_settings))
                }
                TextButton({
                    actions.run { service.archive(project, project.archivedAt == null) }
                }, enabled = !actions.busy, modifier = Modifier.testTag("project-archive")) {
                    val label =
                        if (project.archivedAt == null) R.string.project_archive else R.string.project_restore
                    Text(stringResource(label))
                }
                TextButton({ memoryOpen = true }) { Text(stringResource(R.string.memory_title)) }
                TextButton(
                    { deleting = true },
                    enabled = !actions.busy,
                    modifier = Modifier.testTag("project-delete"),
                ) {
                    Text(stringResource(R.string.project_delete))
                }
            }
            actions.error?.let { Text(stringResource(it)) }
            SettingsActions {
                val tabs =
                    listOf(
                        R.string.nav_sessions,
                        R.string.nav_files,
                        R.string.project_tasks,
                        R.string.project_results,
                    )
                tabs.forEachIndexed { index, label ->
                    TextButton(
                        { if (index == 1) actions.run { access("files", directory, false) } else tab = index },
                        enabled = tab != index && !actions.busy,
                        modifier = Modifier.testTag("project-tab-$index"),
                    ) { Text(stringResource(label)) }
                }
            }
        }
        when (tab) {
            0 -> {
                ProjectSessions(service, id, members, project.archivedAt != null, onNew = {
                    expectedSession = container.chatService.screen.value.openSessionId
                    actions.run {
                        access("draft", directory, false)
                    }
                }, onOpenSession)
            }

            1 -> {
                FilesScreen(
                    container.fileManager,
                    container.safTree,
                    container.featureFiles,
                    initialDirectory = FileScopePath(project.workspaceId, project.relativePath),
                    handoff =
                        FileConversationHandoff(
                            container.chatService,
                            id,
                            FileScopePath(project.workspaceId, project.relativePath).toModelReference(),
                        ) {
                            onOpenDraft()
                        },
                )
            }

            2, 3 -> {
                ProjectHistory(container, members, tab, onOpenSession, onOpenTask, onOpenCommand)
            }
        }
    }
    if (editing) {
        ProjectEditor(service, container.fileManager, parent, project, { editing = false }) { editing = false }
    }
    if (memoryOpen) {
        container.memory?.let { memory ->
            MemoryDialog(memory, null, projectId = id) { memoryOpen = false }
        }
    }
    if (deleting) {
        AlertDialog(
            onDismissRequest = { if (!actions.busy) deleting = false },
            title = { Text(stringResource(R.string.project_delete)) },
            text = {
                Column {
                    Text(stringResource(R.string.project_delete_hint))
                    actions.error?.let { Text(stringResource(it)) }
                }
            },
            confirmButton = {
                TextButton(
                    {
                        actions.run {
                            service.delete(project)
                            onDeleted()
                        }
                    },
                    enabled = !actions.busy,
                    modifier = Modifier.testTag("project-delete-confirm"),
                ) { Text(stringResource(R.string.project_delete)) }
            },
            dismissButton = {
                TextButton({ deleting = false }, enabled = !actions.busy) {
                    Text(stringResource(SharedR.string.common_cancel))
                }
            },
        )
    }
}
