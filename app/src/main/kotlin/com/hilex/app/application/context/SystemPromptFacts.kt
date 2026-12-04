package com.hilex.app.application.context

import com.hilex.core.model.AgentMode
import com.hilex.core.model.PlanArtifact
import com.hilex.core.workspace.FileScopePath
import com.hilex.core.workspace.memory.MemoryContextSnapshot

/** The execution identity and admitted capabilities used to collect this request's facts. */
internal data class SystemPromptRequest(
    val sessionId: String,
    val turnId: String?,
    val directory: FileScopePath,
    val mode: AgentMode,
    val toolNames: Set<String>,
)

/** Request-local values, never lazy storage/file readers and never cached across model calls. */
internal data class SystemPromptFacts(
    val request: SystemPromptRequest,
    val project: ProjectPromptFacts? = null,
    val memory: MemoryContextSnapshot? = null,
    val projectInstructions: String = "",
    val goal: GoalPromptFacts? = null,
    val expert: ExpertPromptFacts? = null,
)

internal data class ExpertPromptFacts(
    val displayName: String,
    val instruction: String,
    val recommendedMode: AgentMode?,
    val skillCount: Int,
    val connectorCount: Int,
)

internal data class ProjectPromptFacts(
    val id: String,
    val revision: Long,
    val name: String,
    val description: String,
    val instructions: String,
)

internal data class GoalPromptFacts(
    val turnId: String?,
    val runId: String?,
    val goalId: String,
    val objective: String,
    val criteria: List<String>,
    val plan: PlanArtifact?,
)
