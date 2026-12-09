package com.hilex.app.infrastructure.prompt

import com.hilex.app.application.context.ExpertPromptFacts
import com.hilex.app.application.context.GoalPromptFacts
import com.hilex.app.application.context.ProjectPromptFacts
import com.hilex.app.application.context.SystemPromptFacts
import com.hilex.app.application.context.SystemPromptRequest
import com.hilex.app.infrastructure.agent.TurnRuntimeRecordCodec
import com.hilex.app.memory.MemoryService
import com.hilex.core.model.OperationEffect
import com.hilex.core.model.OperationRule
import com.hilex.core.storage.HelixStorage
import com.hilex.core.storage.mapping.StoredGoal
import com.hilex.core.workspace.FileScopePath

/** Reads authorized facts once per model request, outside the pure prompt registry mapping. */
internal class StoredSystemPromptFactsProvider(
    private val storage: HelixStorage,
    private val projectInstructionsReader: (FileScopePath) -> String,
    private val memory: MemoryService? = null,
) {
    fun collect(
        request: SystemPromptRequest,
        previewGoal: StoredGoal? = null,
    ): SystemPromptFacts {
        require(previewGoal == null || request.turnId == null)
        val requestId = request.turnId?.let(storage.turns::resolve)?.clientRequestId
        if (com.hilex.feature.conversation.input.KnowledgeDistillation.matches(
                requestId,
            )
        ) {
            return SystemPromptFacts(request)
        }
        val project = storage.projects.forSession(request.sessionId)
        val permissions =
            storage.sessionPermissionConfigs.forSession(request.sessionId)
                ?: storage.sessionPermissionConfigs.appDefault()
        val memorySnapshot =
            if (permissions.ruleFor(OperationEffect.FILE_READ_EXTERNAL) == OperationRule.ALLOW) {
                memory?.contextSnapshot(request.sessionId)
            } else {
                null
            }
        val goal = previewGoal?.promptFacts(null, null) ?: activeGoal(request)
        val workspacePermissions =
            storage.sessionPermissionConfigs.forSession(request.sessionId)
                ?: storage.sessionPermissionConfigs.appDefault()
        val projectInstructions =
            if (workspacePermissions.ruleFor(OperationEffect.FILE_READ_WORKSPACE) == OperationRule.ALLOW) {
                projectInstructionsReader(request.directory)
            } else {
                ""
            }
        return SystemPromptFacts(
            request = request,
            project = project?.let { ProjectPromptFacts(it.id, it.revision, it.name, it.description, it.instructions) },
            memory = memorySnapshot,
            projectInstructions = projectInstructions,
            goal = goal,
            expert = expertFacts(request),
        )
    }

    private fun expertFacts(request: SystemPromptRequest): ExpertPromptFacts? {
        val turnId = request.turnId
        val expert =
            if (turnId == null) {
                storage.sessionExperts.forSession(request.sessionId)
            } else {
                storage.turnRuntimeRecords
                    .find(turnId)
                    ?.let(TurnRuntimeRecordCodec::decode)
                    ?.expert
            } ?: return null
        return ExpertPromptFacts(
            displayName = expert.displayName,
            instruction = expert.instruction,
            recommendedMode = expert.recommendedMode,
            skillCount = expert.recommendedSkillIds.size,
            connectorCount = expert.recommendedConnectorIds.size,
        )
    }

    @Suppress("ReturnCount") // Only the request's active durable binding can contribute a goal.
    private fun activeGoal(request: SystemPromptRequest): GoalPromptFacts? {
        val turn =
            request.turnId?.let(storage.turns::resolve)
                ?: storage.turns.listBySession(request.sessionId).lastOrNull() ?: return null
        require(turn.sessionId == request.sessionId) { "System prompt turn belongs to another session" }
        if (turn.endedAt != null) return null
        val binding = storage.goalTurnBindings.byTurn(turn.id) ?: return null
        val run = storage.goalRuns.resolve(binding.runId)
        if (run.endedAt != null) return null
        val goal = storage.goals.resolve(run.goalId)
        if (goal.state != "RUNNING") return null
        return goal.promptFacts(turn.id, run.id)
    }

    private fun StoredGoal.promptFacts(
        turnId: String?,
        runId: String?,
    ) = GoalPromptFacts(
        turnId = turnId,
        runId = runId,
        goalId = id,
        objective = objective,
        criteria = criteria.map { it.description },
        plan = planId?.let(storage.plans::resolveOrNull),
    )
}
