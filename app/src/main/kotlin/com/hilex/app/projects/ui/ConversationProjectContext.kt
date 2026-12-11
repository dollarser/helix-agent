package com.hilex.app.projects.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hilex.app.R
import com.hilex.app.files.FileManagerService
import com.hilex.app.projects.ProjectParentDirectory
import com.hilex.app.projects.ProjectService
import com.hilex.core.workspace.FileScopePath
import com.hilex.feature.conversation.application.ChatService
import com.hilex.feature.conversation.presentation.ChatScreenState
import com.hilex.ui.shared.indicatedVerticalScroll
import com.hilex.ui.shared.R as SharedR

/** The composer and session settings share project selection and directory access resolution. */
@Composable
@Suppress("FunctionName", "LongMethod", "LongParameterList", "CyclomaticComplexMethod")
internal fun ConversationProjectContext(
    service: ProjectService,
    files: FileManagerService,
    parentDirectory: ProjectParentDirectory,
    chat: ChatService,
    screen: ChatScreenState,
    entry: @Composable (String?, () -> Unit, (() -> Unit)?) -> Unit = { name, open, _ ->
        com.hilex.app.ui.SettingsEntryRow(
            stringResource(R.string.nav_projects),
            R.drawable.ic_drawer_work,
            open,
            Modifier.testTag("conversation-project"),
            name ?: stringResource(R.string.project_none),
            enabled = !screen.isSending,
        )
    },
) {
    val session = screen.openSessionId ?: return
    val projects by service.projects.collectAsStateWithLifecycle(emptyList())
    val memberships by service.memberships.collectAsStateWithLifecycle(emptyList())
    val current =
        if (screen.isDraft) {
            screen.projectId
        } else {
            memberships
                .firstOrNull { it.sessionId == session }
                ?.projectId
        }
    val project = projects.firstOrNull { it.id == current }
    var selecting by rememberSaveable(session) { mutableStateOf(false) }
    var creating by rememberSaveable(session) { mutableStateOf(false) }
    val actions = rememberProjectActions()

    suspend fun applySelection(id: String?) {
        check(chat.selectConversationProject(session, id)) { "PROJECT_CHANGED" }
        selecting = false
    }
    val access =
        androidx.compose.runtime.key(session) {
            rememberProjectAccess(parentDirectory, actions) { id -> applySelection(id) }
        }

    fun choose(id: String?) {
        val item = projects.firstOrNull { it.id == id }
        if ((screen.isDraft || screen.isNewConversation) && item != null) {
            actions.run {
                access(
                    item.id,
                    FileScopePath(item.workspaceId, item.relativePath).toModelReference(),
                    false,
                )
            }
        } else {
            actions.run { applySelection(id) }
        }
    }
    val clear: (() -> Unit)? =
        if (screen.isNewConversation && current != null) {
            { choose(null) }
        } else {
            null
        }
    entry(project?.name, { selecting = true }, clear)
    if (!selecting) actions.error?.let { Text(stringResource(it)) }

    if (selecting) {
        AlertDialog(
            onDismissRequest = { if (!actions.busy) selecting = false },
            title = { Text(stringResource(R.string.nav_projects)) },
            text = {
                Column(Modifier.heightIn(max = 400.dp).indicatedVerticalScroll(rememberScrollState())) {
                    if (!screen.isNewConversation) Text(stringResource(R.string.project_membership_hint))
                    ProjectChoice(
                        stringResource(R.string.project_none),
                        current == null,
                        !actions.busy,
                        "conversation-project-none",
                    ) { choose(null) }
                    projects.forEach { item ->
                        ProjectChoice(item.name, item.id == current, !actions.busy, "conversation-project-${item.id}") {
                            choose(item.id)
                        }
                    }
                    actions.error?.let { Text(stringResource(it)) }
                }
            },
            confirmButton = {
                TextButton(
                    {
                        selecting = false
                        creating = true
                    },
                    enabled = !actions.busy,
                    modifier = Modifier.testTag("conversation-project-create"),
                ) {
                    Text(stringResource(R.string.project_create))
                }
            },
            dismissButton = {
                TextButton(
                    { selecting = false },
                    enabled = !actions.busy,
                ) { Text(stringResource(SharedR.string.common_cancel)) }
            },
        )
    }
    if (creating) {
        val attach: (String) -> Unit = { id ->
            creating = false
            selecting = true
            choose(id)
        }
        ProjectCreateDialog(
            service,
            files,
            parentDirectory,
            onDismiss = {
                creating = false
                selecting = true
            },
            existingAction = R.string.project_link_chat,
            onExisting = attach,
            onCreated = attach,
        )
    }
}

@Composable
@Suppress("FunctionName", "LongParameterList")
internal fun DraftProjectShortcut(
    service: ProjectService?,
    files: FileManagerService?,
    parentDirectory: ProjectParentDirectory?,
    chat: ChatService,
    screen: ChatScreenState,
    enabled: Boolean,
) {
    if (service == null || files == null || parentDirectory == null) return
    ConversationProjectContext(service, files, parentDirectory, chat, screen) { name, open, clear ->
        Row(Modifier.widthIn(max = 180.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .weight(1f, fill = false)
                    .widthIn(min = 48.dp)
                    .heightIn(min = 48.dp)
                    .testTag("chat-draft-project")
                    .clickable(enabled = enabled, role = Role.Button, onClick = open)
                    .padding(horizontal = 2.dp),
                contentAlignment = if (clear == null) Alignment.CenterStart else Alignment.CenterEnd,
            ) {
                val colors =
                    androidx.compose.material3.ButtonDefaults
                        .textButtonColors()
                Text(
                    name ?: stringResource(R.string.draft_choose_project),
                    style = MaterialTheme.typography.labelLarge,
                    color = if (enabled) colors.contentColor else colors.disabledContentColor,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                )
            }
            if (clear != null) {
                IconButton(clear, Modifier.testTag("chat-draft-project-clear"), enabled = enabled) {
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
                        Icon(
                            painterResource(SharedR.drawable.ic_close),
                            stringResource(R.string.draft_clear_project),
                            Modifier.size(16.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
@Suppress("FunctionName")
private fun ProjectChoice(
    title: String,
    selected: Boolean,
    enabled: Boolean,
    tag: String,
    onSelect: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .testTag(tag)
            .selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onSelect),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected, onClick = null, enabled = enabled)
        Text(title, Modifier.weight(1f))
    }
}
