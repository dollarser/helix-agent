package com.hilex.app.goal

import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.ToolName
import com.hilex.core.model.ToolOperationClass
import com.hilex.core.model.ToolVersion
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.Idempotency
import com.hilex.tools.framework.ToolDescriptor
import com.hilex.tools.framework.ToolDiscoveryHints
import com.hilex.tools.framework.ToolExecutor
import com.hilex.tools.framework.ToolExecutorResult
import com.hilex.tools.framework.ToolOrigin
import com.hilex.tools.framework.ToolRegistry
import com.hilex.tools.framework.withModelInputShape
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.time.Duration.Companion.seconds

/** Closed, session-bound metadata operations; never file writes or tool authorization. */
internal object GoalLifecycleTools {
    val names = setOf("goal_create", "goal_get", "goal_update")

    fun directNames(
        boundRun: Boolean,
        unfinished: Boolean,
        goalMode: Boolean,
    ): Set<String> =
        when {
            boundRun || unfinished -> setOf("goal_get", "goal_update")
            goalMode -> setOf("goal_get", "goal_create")
            else -> emptySet()
        }

    private const val OBJECTIVE = """{"type":"string","minLength":1,"maxLength":16384,
        "description":"Concrete outcome requested by the user, not a permission grant."}"""
    private const val MAX_ROUNDS = """{"type":"integer","minimum":1,"maximum":2147483647,
        "description":"Total automatic round limit, not extra rounds. Set only when the user requests it."}"""
    private val createSchema = """{"type":"object","properties":{
        "objective":$OBJECTIVE,"max_goal_rounds":$MAX_ROUNDS
    },"required":["objective"],"additionalProperties":false}"""
    private val updateSchema = """{"type":"object","properties":{
        "goal_id":{"type":"string","minLength":1,"description":"Exact goal.id returned by goal_get."},
        "revision":{"type":"integer","minimum":0,"description":"Exact goal.revision returned by the same goal_get."},
        "action":{"type":"string","enum":["edit","pause","resume","complete","blocked","in_progress"],
        "description":"edit: supply objective and/or max_goal_rounds. pause/resume: neither. Reports: summary only."},
        "summary":{"type":"string","minLength":1,"maxLength":4096,
        "description":"Verified progress, outcome or concrete blocker; required only for complete, in_progress or blocked."},
        "objective":$OBJECTIVE,"max_goal_rounds":$MAX_ROUNDS
    },"required":["goal_id","revision","action"],"additionalProperties":false}"""

    fun register(
        registry: ToolRegistry,
        decorate: (ToolExecutor) -> ToolExecutor = { it },
        execute: (ExecutableToolCall) -> ToolExecutorResult,
    ) {
        val descriptions =
            mapOf(
                "goal_create" to "Create and activate a persistent goal only on a direct current human request. " +
                    "Defaults use the user's selected budget; " +
                    "override only if requested. " +
                    "Execution begins after this turn settles. Use goal_get first; " +
                    "only one unfinished goal is allowed.",
                "goal_get" to "Read this session's current goal, revision, pending changes, " +
                    "automatic round allowance and observed usage. " +
                    "Call before goal_update; never use an old revision or another session's goal.",
                "goal_update" to "Use goal.id and goal.revision from one goal_get. Reread on conflict. " +
                    "Only a direct current human request permits edit, pause or resume. " +
                    "Verify staged changes in goal.pending_change. While pending, make no further Goal updates " +
                    "this turn. Current values change after successful settlement. " +
                    "Only when this turn is bound to an active persistent Goal, report complete, in_progress " +
                    "or blocked with a summary after all other tools. Automatic rounds may only report. " +
                    "For ordinary tasks give a normal reply. No change grants tool permissions.",
            )
        descriptions.forEach { (name, description) ->
            val schema =
                when (name) {
                    "goal_create" -> createSchema
                    "goal_update" -> updateSchema
                    else -> """{"type":"object","properties":{},"additionalProperties":false}"""
                }
            val descriptor =
                ToolDescriptor(
                    name = ToolName(name),
                    version = ToolVersion(1),
                    description = description,
                    inputSchema = Json.parseToJsonElement(schema).jsonObject,
                    outputSchema = GoalToolOutputSchema.forTool(name),
                    operationClass =
                        if (name == "goal_get") ToolOperationClass.READ_ONLY else ToolOperationClass.METADATA,
                    timeout = 5.seconds,
                    maxOutputBytes = 131072,
                    requiredCapabilities = emptySet(),
                    idempotency = if (name == "goal_get") Idempotency.IDEMPOTENT else Idempotency.NON_IDEMPOTENT,
                    executionTarget = ExecutionTargetType.LOCAL_ANDROID,
                    origin = ToolOrigin.BuiltInOrigin,
                    discovery = ToolDiscoveryHints(category = "goals"),
                    discoveryCompanions = if (name == "goal_get") emptySet() else setOf(ToolName("goal_get")),
                ).withModelInputShape(
                    if (name == "goal_update") "action.enum" else "additionalProperties",
                    fieldDescriptions = true,
                )

            registry.register(
                descriptor,
                decorate(
                    object : ToolExecutor {
                        override fun execute(call: ExecutableToolCall): ToolExecutorResult = execute.invoke(call)
                    },
                ),
            )
        }
    }
}
