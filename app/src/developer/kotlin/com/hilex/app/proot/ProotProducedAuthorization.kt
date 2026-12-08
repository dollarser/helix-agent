package com.hilex.app.proot

import com.hilex.app.APP_SCOPE_ID
import com.hilex.app.approval.SessionPermissionService
import com.hilex.app.tool.SessionToolEffectClassifier
import com.hilex.core.model.OperationEffect
import com.hilex.core.model.ToolAvailabilityState
import com.hilex.core.policy.OperationFootprint
import com.hilex.core.policy.SessionPermissionResolution
import com.hilex.core.policy.SessionPermissionResolver
import com.hilex.core.policy.effectiveAvailability
import com.hilex.core.storage.HelixStorage
import com.hilex.core.workspace.FileScopePath
import com.hilex.tools.framework.BashBackgroundPermission
import com.hilex.tools.framework.ToolOrigin

/** Rechecks an original authorized Job's deferred files. Does not grant permission or execute code. */
internal class ProotProducedAuthorization(
    private val storage: HelixStorage,
) {
    private val workspaceFor: (String) -> String? = { storage.sessions.resolve(it).directoryRef ?: APP_SCOPE_ID }
    private val permissions =
        SessionPermissionService(storage.sessionPermissionConfigs, storage.toolAvailability, workspaceFor)

    fun checkBeforePublish(
        turnId: String,
        callId: String,
        path: FileScopePath = FileScopePath(APP_SCOPE_ID, "output/jobs"),
        readOnly: Boolean = false,
    ) {
        val session = storage.turns.resolve(turnId).sessionId
        val call = requireNotNull(storage.toolCalls.byTurnAndCallId(turnId, callId))
        check(call.name in setOf(LinuxRunTool.NAME, SkillScriptRunTool.NAME)) {
            "Not an original Linux Job"
        }
        val keys =
            if (call.isDetachedBash()) {
                BashBackgroundPermission.keys(LinuxRunTool.descriptor(), background = true)
            } else {
                listOf(call.name)
            }
        for (name in keys) {
            val states = permissions.statesFor(ToolOrigin.BuiltInOrigin.canonicalOf(), name, session, path.scopeId)
            val available = effectiveAvailability(states.global, states.workspace, states.session)
            check(available != ToolAvailabilityState.DISABLED) {
                "Original Job tool is disabled; produced files were not published"
            }
        }
        val effect =
            if (SessionToolEffectClassifier(workspaceFor).isWorkspacePath(path, session)) {
                if (readOnly) OperationEffect.FILE_READ_WORKSPACE else OperationEffect.FILE_MUTATION_WORKSPACE
            } else {
                if (readOnly) OperationEffect.FILE_READ_EXTERNAL else OperationEffect.FILE_MUTATION_EXTERNAL
            }
        // Original execution admitted deferred output. A later DENY invalidates that authority;
        // an ASK does not mint a new grant or require replay of the original command.
        val resolution =
            SessionPermissionResolver.resolve(
                permissions.configFor(session),
                OperationFootprint(setOf(effect)),
                rmCommandHit = false,
            )
        check(resolution !is SessionPermissionResolution.Denied) { "Current session denies produced-file publication" }
    }
}
