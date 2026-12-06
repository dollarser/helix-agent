package com.hilex.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hilex.app.R
import com.hilex.app.approval.SessionPermissionEditService
import com.hilex.app.chat.TaskDashboardProjection
import com.hilex.app.tool.ToolPipeline
import com.hilex.core.agent.turn.TurnStopSource
import com.hilex.core.model.OperationEffect
import com.hilex.core.model.OperationRule
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.model.ToolAvailabilityScope
import com.hilex.core.policy.SessionPermissionConfig
import com.hilex.core.storage.repository.SessionPermissionDraft
import com.hilex.feature.conversation.application.ChatService
import com.hilex.feature.conversation.presentation.SESSION_PERMISSION_PRESETS
import com.hilex.feature.conversation.presentation.labelRes
import com.hilex.tools.framework.BashBackgroundPermission
import com.hilex.tools.framework.ToolDescriptor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import com.hilex.feature.conversation.R as ConversationR
import com.hilex.ui.shared.R as SharedR

/**
 * The HXA-209 session-authorization settings section (ADR-PERMISSIONS-001). The UI's ONLY path
 * to a mode / rule-set / tool-availability change is the [SessionPermissionEditService]
 * ("UI 经服务操作，不直接写 DAO"); the repositories are read here, always off the main thread
 * (HelixStorage allows no main-thread queries).
 *
 * What it offers and, deliberately, what it does NOT:
 * - the NEW-SESSION DEFAULT (a preset only — the write service refuses a CUSTOM default);
 * - an app-wide (GLOBAL) tool enable/disable list.
 *
 * There is NO per-tool ASK or risk-level toggle (the two-state availability model has no ASK to
 * restore), and a mode switch never re-enables a disabled tool (a pre-existing B2 property — the
 * mode and the tool rows are independent stores). Every change here produces an independent audit
 * event via the service.
 */
@Composable
@Suppress("FunctionName", "LongParameterList")
internal fun SessionPermissionSection(
    edit: SessionPermissionEditService,
    toolPipeline: ToolPipeline,
) {
    val tools = remember(toolPipeline) { toolPipeline.registry.all() }
    val controller = rememberPermissionController(edit, tools, null)
    SettingsGroup {
        Text(stringResource(R.string.settings_perm_default_label), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.settings_default_permissions_hint), style = MaterialTheme.typography.bodySmall)
        if (controller.failed.value) {
            Text(stringResource(SharedR.string.common_operation_failed), color = MaterialTheme.colorScheme.error)
        }
        PermissionDefaultPicker(controller)
    }
    PermissionToolList(controller)
}

/** Current-session authorization only; app defaults and GLOBAL tool availability stay in Settings. */
@Composable
@Suppress("FunctionName")
internal fun SessionPermissionSessionSection(
    edit: SessionPermissionEditService,
    chatService: ChatService,
    dashboard: TaskDashboardProjection,
) {
    val controller = rememberPermissionController(edit, emptyList(), chatService)
    val screen by chatService.screen.collectAsStateWithLifecycle()
    SettingsGroup {
        if (controller.failed.value) {
            Text(stringResource(SharedR.string.common_operation_failed), color = MaterialTheme.colorScheme.error)
        }
        if (controller.sessionId != null) {
            PermissionSessionPicker(controller)
            PermissionCustomEditor(
                draft = controller.draft.value,
                onCopyPreset = { controller.copyPresetIntoDraft(it) },
                onSetRule = { effect, rule -> controller.setDraftRule(effect, rule) },
            )
            PermissionTighteningNotice(controller, chatService, dashboard)
        } else {
            Text(
                stringResource(
                    if (screen.openSessionId ==
                        null
                    ) {
                        R.string.settings_perm_session_absent
                    } else {
                        ConversationR.string.composer_permission_loading
                    },
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * The section's state + actions, kept out of the composable so the render tree stays a thin list
 * of pickers. Backed by [SessionPermissionEditService]; every Room read/write runs on IO and any
 * change re-loads so the UI shows the REAL stored state, never an optimistic guess.
 */
@Composable
@Suppress("FunctionName", "LongParameterList")
private fun rememberPermissionController(
    edit: SessionPermissionEditService,
    tools: List<ToolDescriptor>,
    chatService: ChatService?,
): SessionPermissionController {
    val scope = rememberCoroutineScope()
    val sessionFlow =
        remember(chatService) {
            chatService?.screen?.map { it.openSessionId }?.distinctUntilChanged()
                ?: kotlinx.coroutines.flow.flowOf<String?>(null)
        }
    val sessionId = sessionFlow.collectAsStateWithLifecycle(initialValue = null).value
    val defaultMode = remember { mutableStateOf<SessionPermissionMode?>(null) }
    val sessionMode = remember { mutableStateOf<SessionPermissionMode?>(null) }
    val sessionHasStored = remember { mutableStateOf(false) }
    val toolsDisabled = remember { mutableStateOf<Map<String, Boolean>>(emptyMap()) }
    val draft = remember { mutableStateOf<SessionPermissionDraft?>(null) }
    val controller =
        remember(edit, tools, sessionId, scope) {
            SessionPermissionController(
                edit,
                scope,
                sessionId,
                tools,
                defaultMode,
                sessionMode,
                sessionHasStored,
                toolsDisabled,
                draft,
            )
        }
    LaunchedEffect(controller) { controller.load() }
    return controller
}

/** The NEW-SESSION DEFAULT picker — a preset only (the write service refuses a CUSTOM default). */
@Composable
@Suppress("FunctionName")
private fun PermissionDefaultPicker(controller: SessionPermissionController) {
    Column(Modifier.selectableGroup()) {
        SESSION_PERMISSION_PRESETS.forEach { mode ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("settings-perm-default-${mode.name}")
                    .selectable(controller.defaultMode.value == mode, role = Role.RadioButton) {
                        controller.chooseDefault(mode)
                    },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(controller.defaultMode.value == mode, onClick = null)
                Text(stringResource(mode.labelRes()), Modifier.padding(start = 12.dp))
            }
        }
    }
}

/** The current session's REAL mode: a four-mode picker, its provenance, and a reset-to-default. */
@Composable
@Suppress("FunctionName")
private fun PermissionSessionPicker(controller: SessionPermissionController) {
    val provenance =
        if (controller.sessionHasStored.value) RES_SESSION_CUSTOMIZED else RES_SESSION_USING_DEFAULT
    Text(
        stringResource(provenance),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    SettingsActions {
        ALL_MODES.forEach { mode ->
            ModeButton(
                mode = mode,
                selected = controller.sessionMode.value == mode,
                testTag = "settings-perm-mode-${mode.name}",
                onClick = { controller.chooseSessionMode(mode) },
            )
        }
    }
    if (controller.sessionMode.value == SessionPermissionMode.CUSTOM && controller.draft.value == null) {
        Text(stringResource(R.string.settings_perm_custom_hint), style = MaterialTheme.typography.bodySmall)
    }
    OutlinedButton(onClick = { controller.resetSession() }, Modifier.testTag("settings-perm-reset")) {
        Text(stringResource(R.string.settings_perm_reset))
    }
}

/** The app-wide (GLOBAL) tool enable/disable list. */
@Composable
@Suppress("FunctionName")
private fun PermissionToolList(controller: SessionPermissionController) {
    ToolAvailabilityGroups(controller.tools, { it.name.value }, { it.discovery.category ?: "other" }) { descriptor ->
        BashBackgroundPermission.keys(descriptor, background = true).forEach { key ->
            val label =
                if (key ==
                    descriptor.name.value
                ) {
                    key
                } else {
                    stringResource(R.string.settings_perm_background_command)
                }
            ToolRow(
                toolName = label,
                disabled = controller.toolsDisabled.value[toolKey(descriptor, key)] == true,
                testTag = "settings-perm-tool-$key",
                onToggle = { controller.toggleTool(descriptor, key) },
            )
        }
    }
}

/** A mode option: the selected one renders filled, the rest outlined. */
@Composable
@Suppress("FunctionName")
private fun ModeButton(
    mode: SessionPermissionMode,
    selected: Boolean,
    testTag: String,
    onClick: () -> Unit,
) {
    val label = stringResource(mode.labelRes())
    if (selected) {
        Button(onClick = onClick, modifier = Modifier.testTag(testTag)) { Text(label) }
    } else {
        OutlinedButton(onClick = onClick, modifier = Modifier.testTag(testTag)) { Text(label) }
    }
}

/** One tool in the app-wide availability list: its name, its state, and the enable/disable toggle. */
@Composable
@Suppress("FunctionName")
private fun ToolRow(
    toolName: String,
    disabled: Boolean,
    testTag: String,
    onToggle: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column {
            Text(toolName)
            val stateRes = if (disabled) R.string.settings_perm_tool_disabled else R.string.settings_perm_tool_enabled
            Text(
                stringResource(stateRes),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        OutlinedButton(onClick = onToggle, modifier = Modifier.testTag(testTag)) {
            Text(stringResource(R.string.settings_perm_tool_toggle))
        }
    }
}

/**
 * The section's state + actions. Reads the repositories (via [SessionPermissionEditService]) on
 * [Dispatchers.IO]; a change writes through the service then re-[load]s, so the UI always shows
 * the stored state. The state fields are Compose [MutableState] so the pickers track them.
 */
private class SessionPermissionController(
    private val edit: SessionPermissionEditService,
    private val scope: CoroutineScope,
    val sessionId: String?,
    val tools: List<ToolDescriptor>,
    val defaultMode: MutableState<SessionPermissionMode?>,
    val sessionMode: MutableState<SessionPermissionMode?>,
    val sessionHasStored: MutableState<Boolean>,
    val toolsDisabled: MutableState<Map<String, Boolean>>,
    val draft: MutableState<SessionPermissionDraft?>,
) {
    val failed = mutableStateOf(false)
    private val edits = Mutex()

    private fun perform(block: suspend () -> Unit) {
        scope.launch {
            edits.withLock {
                try {
                    block()
                    failed.value = false
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    failed.value = true
                }
            }
        }
    }

    fun load() {
        perform {
            withContext(Dispatchers.IO) {
                defaultMode.value = edit.appDefault().mode
                toolsDisabled.value =
                    buildMap {
                        for (descriptor in tools) {
                            for (key in BashBackgroundPermission.keys(descriptor, background = true)) {
                                put(
                                    toolKey(descriptor, key),
                                    edit.globalToolDisabled(descriptor.origin.canonicalOf(), key),
                                )
                            }
                        }
                    }
                val id = sessionId
                val stored = id?.let { edit.activeConfigFor(it) }
                sessionMode.value = (stored ?: edit.appDefault()).mode
                sessionHasStored.value = stored != null
                draft.value = id?.let { edit.customDraftFor(it) }
            }
        }
    }

    fun chooseDefault(mode: SessionPermissionMode) {
        perform {
            withContext(Dispatchers.IO) { edit.setNewSessionDefault(mode, System.currentTimeMillis()) }
            load()
        }
    }

    fun chooseSessionMode(mode: SessionPermissionMode) {
        val id = sessionId ?: return
        perform {
            withContext(Dispatchers.IO) {
                val before = edit.activeConfigFor(id) ?: edit.appDefault()
                val now = System.currentTimeMillis()
                if (mode == SessionPermissionMode.CUSTOM) {
                    edit.activateCustomDraft(id, now)
                } else {
                    edit.saveSessionConfig(id, SessionPermissionConfig.of(mode), now)
                }
                markTightened((edit.activeConfigFor(id) ?: edit.appDefault()).tightens(before))
            }
            load()
        }
    }

    fun resetSession() {
        val id = sessionId ?: return
        perform {
            withContext(Dispatchers.IO) { edit.resetSessionToDefault(id, System.currentTimeMillis()) }
            load()
        }
    }

    fun toggleTool(
        descriptor: ToolDescriptor,
        toolName: String,
    ) {
        val sourceRef = descriptor.origin.canonicalOf()
        perform {
            withContext(Dispatchers.IO) {
                val disableNext = !edit.globalToolDisabled(sourceRef, toolName)
                edit.setToolAvailability(
                    sourceRef,
                    toolName,
                    ToolAvailabilityScope.GLOBAL,
                    "",
                    disableNext,
                    System.currentTimeMillis(),
                )
            }
            load()
        }
    }

    /**
     * Copies a preset into this session's CUSTOM draft (section 4 — "copy a preset then edit
     * rules"): the preset's fixed rule table is materialized and saved as the draft. The write
     * service then syncs the active config if the session is already CUSTOM, so the draft and the
     * active rules never drift.
     */
    fun copyPresetIntoDraft(preset: SessionPermissionMode) {
        val id = sessionId ?: return
        perform {
            withContext(Dispatchers.IO) {
                val before = edit.activeConfigFor(id) ?: edit.appDefault()
                edit.saveCustomDraft(
                    id,
                    preset,
                    SessionPermissionConfig.copyPreset(preset),
                    System.currentTimeMillis(),
                )
                markTightened((edit.activeConfigFor(id) ?: edit.appDefault()).tightens(before))
            }
            load()
        }
    }

    /**
     * Sets one operation effect's rule in the session's CUSTOM draft (a user change, audited by
     * the write service). A missing draft is a no-op — there is nothing to edit until a preset
     * has been copied.
     */
    fun setDraftRule(
        effect: OperationEffect,
        rule: OperationRule,
    ) {
        val id = sessionId ?: return
        perform {
            withContext(Dispatchers.IO) {
                val before = edit.activeConfigFor(id) ?: edit.appDefault()
                edit.setCustomRule(id, effect, rule, System.currentTimeMillis())
                markTightened((edit.activeConfigFor(id) ?: edit.appDefault()).tightens(before))
            }
            load()
        }
    }

    /** True while a rule tightening in this session should be surfaced (the notice + precise stop). */
    val tightened = mutableStateOf(false)

    /** Bumped on each tightening so the notice re-reads the running-task count (0 = none yet). */
    val tighteningSeq = mutableStateOf(0)

    /** Records whether the just-applied change tightened the session's effective rules (off-main). */
    private fun markTightened(next: Boolean) {
        tightened.value = next
        if (next) tighteningSeq.value += 1
    }

    /** Dismisses the tightening notice (after the user stops the tasks, or once they are all done). */
    fun clearTightened() {
        tightened.value = false
    }
}

/**
 * The HXA-209 rule-tightening notice (ADR-PERMISSIONS-001 section 4). After the session's rules
 * tighten it says "subsequent operations now take effect" and — for the still-running turns that
 * started under the looser rules — "there are still N previously started tasks", with a precise
 * stop. It never claims retroactive revocation: a started process keeps running until it is
 * stopped, so the only offered action is to stop the specific still-running tasks. The running-task
 * read is a Room read, run off the main thread.
 */
@Composable
@Suppress("FunctionName")
private fun PermissionTighteningNotice(
    controller: SessionPermissionController,
    chatService: ChatService?,
    dashboard: TaskDashboardProjection,
) {
    val sessionId = controller.sessionId
    val service = chatService
    val scope = rememberCoroutineScope()
    val runningCount = remember { mutableStateOf(-1) }
    LaunchedEffect(controller.tighteningSeq.value, sessionId) {
        if (controller.tightened.value && sessionId != null && service != null) {
            withContext(Dispatchers.IO) {
                runningCount.value = dashboard.runningTurnIdsForSession(sessionId).size
            }
        }
    }
    if (controller.tightened.value && sessionId != null && service != null) {
        Column(
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(stringResource(R.string.settings_perm_tightened_effective))
            if (runningCount.value > 0) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        stringResource(R.string.settings_perm_tightened_still_running, runningCount.value),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                withContext(Dispatchers.IO) {
                                    dashboard.runningTurnIdsForSession(sessionId).forEach {
                                        service.stopTask(it, source = TurnStopSource.PERMISSION_CHANGE_STOP)
                                    }
                                }
                                controller.clearTightened()
                            }
                        },
                        modifier = Modifier.testTag("settings-perm-tightened-stop"),
                    ) {
                        Text(stringResource(R.string.settings_perm_tightened_stop))
                    }
                }
            }
        }
    }
}

/** A stable, collision-free key for a tool identity (source ref + name). */
private fun toolKey(
    descriptor: ToolDescriptor,
    key: String,
): String = descriptor.origin.canonicalOf() + " " + key

/** All four selectable modes for a session. */
private val ALL_MODES =
    listOf(
        SessionPermissionMode.APPROVAL_REQUIRED,
        SessionPermissionMode.WORKSPACE_TRUSTED,
        SessionPermissionMode.FULL_ACCESS,
        SessionPermissionMode.READ_ONLY,
        SessionPermissionMode.CUSTOM,
    )

/** The session caption when it carries its own stored config. */
private val RES_SESSION_CUSTOMIZED = R.string.settings_perm_session_customized

/** The session caption when it resolves to the app default. */
private val RES_SESSION_USING_DEFAULT = R.string.settings_perm_session_using_default
