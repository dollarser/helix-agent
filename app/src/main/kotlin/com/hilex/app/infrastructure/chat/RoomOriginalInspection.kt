package com.hilex.app.infrastructure.chat

import com.hilex.app.agent.WorkflowReviewTarget
import com.hilex.app.automation.AutomationModule
import com.hilex.app.tool.ToolPipeline
import com.hilex.core.model.ToolOperationClass
import com.hilex.core.policy.AutomationSessionScope
import com.hilex.core.storage.HelixStorage
import com.hilex.core.storage.entity.ToolCallEntity
import com.hilex.core.workspace.FileScopePath
import com.hilex.feature.conversation.application.recovery.OriginalInspectionTarget
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant

/** Select observations only; this adapter neither runs a tool nor grants access to its target. */
internal class RoomOriginalInspection(
    private val storage: HelixStorage,
    private val pipeline: ToolPipeline,
    private val sharedDirectory: (String) -> String?,
) {
    @Suppress("ReturnCount") // Reject a different Turn/session or disabled chat tools before selection.
    fun targets(
        turnId: String,
        sessionId: String,
    ): List<OriginalInspectionTarget> {
        val turn = storage.turns.resolve(turnId)
        if (turn.sessionId != sessionId || turn.state !in parked) return emptyList()
        if (storage.turnRuntimeRecords.find(turnId)?.chatToolsEnabled != true) return emptyList()
        val selection = OriginalTargetSelection()
        val current = storage.workspaces.binding(sessionId)
        val workspace =
            current?.takeIf {
                FileScopePath(it.workspaceId, it.relativePath).toModelReference() == sharedDirectory(sessionId)
            }
        val rounds = storage.modelCalls.listByTurn(turnId)
        val models = rounds.associateBy { it.id }
        val reviewed = storage.toolCallReviews.listByTurn(turnId).mapTo(mutableSetOf()) { it.toolCallId }
        val calls = storage.toolCalls.listByTurn(turnId)
        calls.filterNot { it.id in reviewed }.forEach { call ->
            val model = models[call.modelCallId] ?: return@forEach
            fact(call, model, workspace)?.let(selection::record)
        }
        val lastCall = calls.lastOrNull()
        val followUp = rounds.lastOrNull()
        val previous = rounds.getOrNull(rounds.lastIndex - 1)
        val unfinished =
            unfinishedMoveReadback(
                lastCall?.modelCallId,
                previous?.id,
                followUp?.state,
            )
        return selection.targets(lastCall?.callId?.takeIf { unfinished }).filter { available(sessionId, it) }
    }

    @Suppress("ReturnCount") // Only an executed call from the original request may supply evidence.
    private fun fact(
        call: ToolCallEntity,
        model: com.hilex.core.storage.entity.ModelCallEntity,
        workspace: com.hilex.core.storage.entity.SessionWorkspaceEntity?,
    ): OriginalCallFact? {
        if (call.state !in parked && call.state != "COMPLETED") return null
        val owner = originalOwner(model.id, model.requestManifest, call) ?: return null
        val args = parseEvidenceObject(call.argsJson) ?: return null
        val result = storage.toolResults.byToolCall(call.id)
        val directory = storage.workspaces.requestBinding(model.id)
        val verified = call.state == "COMPLETED" && result?.status == "SUCCEEDED" && result.verified
        val bound =
            workspace?.takeIf {
                directory?.workspaceId == it.workspaceId && directory.relativePath == it.relativePath &&
                    directory.bindingRevision == it.revision
            }
        return OriginalCallFact(call.callId, call.name, owner, call.state, args, bound?.workspaceId, verified) {
            try {
                result?.let { storage.toolResults.readContent(it, MAX_OBSERVATION_BYTES) }?.let(::parseEvidenceObject)
            } catch (_: IllegalArgumentException) {
                null // An absent or over-budget body cannot bind a UI token.
            }
        }
    }

    @Suppress("ReturnCount") // Each owner, availability or grant mismatch vetoes this observer.
    private fun available(session: String, target: OriginalInspectionTarget): Boolean {
        val observer = pipeline.registry.resolveLatestBinding(target.tool) ?: return false
        val mobile = target.tool == "ui_find"
        val owner = if (mobile) WorkflowReviewTarget.owner else WorkflowReviewTarget.builtIn
        if (observer.ref.owner != owner || observer.descriptor.operationClass != ToolOperationClass.READ_ONLY ||
            !pipeline.modelAvailability(session)(observer.descriptor)
        ) {
            return false
        }
        val workflow = target.arguments.string("path")?.startsWith("scope:mobile-use:") == true
        if (!mobile && !workflow) return true
        val pkg =
            if (mobile) {
                target.arguments.string("packageName")
            } else {
                target.arguments
                    .string("path")
                    ?.removePrefix("scope:mobile-use:")
                    ?.substringBefore('/')
            }
        val scope =
            if (mobile) {
                AutomationModule.scopeFor(
                    target.tool,
                    session,
                )
            } else {
                AutomationModule.workflowScope(session)
            }
        return pkg != null && scope is AutomationSessionScope && Instant.now() < scope.expiresAt &&
            scope.permitsPackage(pkg)
    }

    @Suppress("ReturnCount") // A missing, ambiguous or remapped manifest entry cannot identify the executor.
    private fun originalOwner(modelId: String, manifest: String?, call: ToolCallEntity): String? {
        val original = manifest?.let(::parseEvidenceObject) ?: return null
        if (original.string("c") != modelId) return null
        val binding =
            (original["tools"] as? JsonArray)?.filterIsInstance<JsonArray>()?.singleOrNull {
                it.size == BINDING_FIELDS && it[0] == JsonPrimitive(call.name)
            } ?: return null
        if (binding[1] != JsonPrimitive(call.name) || binding[2] != JsonPrimitive(call.version)) return null
        return (binding[4] as? JsonPrimitive)?.content
    }

    private companion object {
        const val BINDING_FIELDS = 7
        const val MAX_OBSERVATION_BYTES = 512 * 1024
    }
}
