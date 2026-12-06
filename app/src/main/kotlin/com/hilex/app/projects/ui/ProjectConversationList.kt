package com.hilex.app.projects.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hilex.app.AppContainer
import com.hilex.app.R
import com.hilex.app.projects.ProjectParentDirectory
import com.hilex.app.ui.NavigationCompletion
import com.hilex.core.storage.entity.ProjectEntity
import com.hilex.core.workspace.FileScopePath
import com.hilex.feature.conversation.application.SessionHistoryActions
import com.hilex.feature.conversation.presentation.ConversationHistoryScreen
import com.hilex.ui.shared.indicatedVerticalScroll
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import com.hilex.feature.conversation.R as ChatR
import com.hilex.ui.shared.R as SharedR

private data class Groups(
    val projects: List<ProjectEntity>,
    val owner: Map<String, String>,
) {
    val byId = projects.associateBy { it.id }
    val active = projects.filter { it.archivedAt == null }
}

@Composable
@Suppress("FunctionName", "LongMethod", "LongParameterList", "CyclomaticComplexMethod")
internal fun ProjectConversationList(
    container: AppContainer,
    focusSearch: Boolean,
    onDetails: (String) -> Unit,
    onManageProjects: () -> Unit,
    completion: () -> NavigationCompletion,
    openChat: () -> Unit,
) {
    val chat = container.chatService
    val service = container.projects
    val actions = rememberProjectActions()
    var retry by remember { mutableStateOf(false) }
    val source =
        remember(service, retry) {
            if (service == null) {
                flowOf(Result.success(Groups(emptyList(), emptyMap())))
            } else {
                combine(service.projects, service.memberships) { projects, members ->
                    Result.success(Groups(projects, members.associate { it.sessionId to it.projectId }))
                }.catch { emit(Result.failure(it)) }
            }
        }
    val snapshot by source.collectAsStateWithLifecycle(null)
    val groups = snapshot?.getOrNull()
    if (groups == null) {
        if (snapshot?.isFailure == true) {
            TextButton({ retry = !retry }) { Text(stringResource(R.string.project_sessions_retry)) }
        } else {
            Text(stringResource(R.string.project_sessions_loading))
        }
        return
    }
    var expanded by rememberSaveable { mutableStateOf<List<String>>(emptyList()) }
    var moving by rememberSaveable { mutableStateOf<String?>(null) }
    var editingId by rememberSaveable { mutableStateOf<String?>(null) }
    var creating by rememberSaveable { mutableStateOf(false) }
    var creationSource by rememberSaveable { mutableStateOf<String?>(null) }

    val context = LocalContext.current.applicationContext
    val parent = remember(container, context) { ProjectParentDirectory(context, container) }
    var expectedSource by rememberSaveable { mutableStateOf<String?>(null) }

    suspend fun openDraft(
        id: String?,
        global: Boolean,
        expected: String?,
    ) {
        val admission = completion()
        try {
            val opened =
                if (global) {
                    chat.newGlobalDraft(expected, admission::isActive)
                } else {
                    chat.newProjectDraft(id, expected, admission::isActive)
                }
            if (admission.isActive()) {
                checkNotNull(opened) { "PROJECT_CHANGED" }
                admission.complete(openChat)
            }
        } finally {
            admission.invalidate()
        }
    }

    val access = rememberProjectAccess(parent, actions) { id -> openDraft(id, false, expectedSource) }

    fun draft(
        global: Boolean,
        target: ProjectEntity? = null,
    ) {
        val expected = chat.screen.value.openSessionId
        expectedSource = expected
        actions.run {
            if (!global && target != null) {
                val directory = FileScopePath(target.workspaceId, target.relativePath).toModelReference()
                access(target.id, directory, false)
            } else {
                openDraft(null, global, expected)
            }
        }
    }

    fun LazyListScope.projectRows(
        projects: List<ProjectEntity>,
        search: Boolean,
        showSessions: (String) -> Unit,
    ) {
        projects.forEach { project ->
            val id = project.id
            val isExpanded = id in expanded
            item("project:$id", contentType = "project") {
                HistoryProjectRow(
                    project,
                    if (search) "history-project-hit-$id" else "history-project-$id",
                    isExpanded,
                    open = { expanded = if (id in expanded) expanded - id else expanded + id },
                    settings = { editingId = id },
                    create = { draft(false, project) }.takeIf { project.archivedAt == null },
                    enabled = !actions.busy,
                )
            }
            if (isExpanded) showSessions(id)
        }
    }

    ConversationHistoryScreen(
        directory = chat.directory,
        actions = SessionHistoryActions(chat::archiveSession, chat::restoreSession, chat::renameSession),
        focusSearch = focusSearch,
        onOpenConversation = { id ->
            completion().complete {
                chat.openSession(id)
                openChat()
            }
        },
        onNewConversation = { draft(false) },
        sessionProject = groups.owner::get,
        searchAction = {
            if (service != null) {
                TextButton({
                    creationSource = chat.screen.value.openSessionId
                    creating = true
                }, Modifier.testTag("history-create-project"), enabled = !actions.busy) {
                    Text(stringResource(R.string.project_create))
                }
            }
            FilledTonalButton(
                { draft(true) },
                Modifier.testTag("history-new-chat"),
                enabled = !actions.busy,
            ) { Text(stringResource(ChatR.string.chat_new_session)) }
        },
        sections = { showSessions ->
            if (moving == null) actions.error?.let { error -> item("action-error") { Text(stringResource(error)) } }
            if (service != null) {
                item("project-heading") {
                    HistorySectionHeading(stringResource(R.string.nav_projects)) {
                        TextButton(onManageProjects, Modifier.testTag("history-manage-projects")) {
                            Text(stringResource(R.string.history_manage_projects))
                        }
                    }
                }
                projectRows(groups.active, false, showSessions)
            }
            item("session-group") {
                HistorySectionHeading(stringResource(R.string.history_unassigned)) {
                    TextButton({ draft(false) }, Modifier.testTag("history-new-in-group"), enabled = !actions.busy) {
                        Text(stringResource(R.string.history_new_unassigned))
                    }
                }
            }
        },
        rowActions = { id, dismiss ->
            if (service != null) {
                DropdownMenuItem({ Text(stringResource(R.string.project_change)) }, {
                    dismiss()
                    moving = id
                }, Modifier.testTag("history-move-$id"))
            }
        },
        projectMatches = { query ->
            query.isNotBlank() && groups.projects.any { it.name.contains(query.trim(), true) }
        },
        searchProjects = { query, showSessions ->
            projectRows(groups.projects.filter { it.name.contains(query.trim(), true) }, true, showSessions)
        },
        hitContext = { id ->
            Text(
                groups.byId[groups.owner[id]]?.name
                    ?: stringResource(R.string.history_unassigned),
            )
        },
    )
    groups.byId[editingId]?.let { project ->
        if (service != null) {
            ProjectEditor(service, container.fileManager, parent, project, { editingId = null }) { editingId = null }
        }
    }
    moving?.let { id ->
        if (service != null) {
            MembershipDialog(groups, id, actions, dismiss = { moving = null }) { target ->
                actions.run {
                    service.assign(id, target)
                    moving = null
                }
            }
        }
    }
    if (creating && service != null) {
        ProjectCreateDialog(
            service,
            container.fileManager,
            parent,
            onDismiss = { creating = false },
            existingAction = R.string.project_open,
            onExisting = {
                creating = false
                onDetails(it)
            },
            onCreated = {
                creating = false
                actions.run { openDraft(it, false, creationSource) }
            },
        )
    }
}

@Composable
@Suppress("FunctionName")
private fun MembershipDialog(
    groups: Groups,
    session: String,
    actions: ProjectActions,
    dismiss: () -> Unit,
    move: (String?) -> Unit,
) {
    val current = groups.owner[session]
    AlertDialog(
        onDismissRequest = { if (!actions.busy) dismiss() },
        title = { Text(stringResource(R.string.project_change)) },
        text = {
            Column(Modifier.indicatedVerticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.project_membership_hint))
                if (current !=
                    null
                ) {
                    TextButton({ move(null) }, Modifier.testTag("history-move-none"), enabled = !actions.busy) {
                        Text(stringResource(R.string.project_remove_session))
                    }
                }
                groups.active.filter { it.id != current }.forEach { item ->
                    TextButton(
                        { move(item.id) },
                        Modifier.testTag("history-move-to-${item.id}"),
                        enabled = !actions.busy,
                    ) {
                        Text(item.name)
                    }
                }
                actions.error?.let { Text(stringResource(it)) }
            }
        },
        confirmButton = {
            TextButton(
                dismiss,
                enabled = !actions.busy,
            ) { Text(stringResource(SharedR.string.common_cancel)) }
        },
    )
}
