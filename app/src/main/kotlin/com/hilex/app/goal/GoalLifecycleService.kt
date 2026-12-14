package com.hilex.app.goal

import com.hilex.app.diagnostics.DiagnosticArchives
import com.hilex.app.diagnostics.DiagnosticContext
import com.hilex.app.diagnostics.DiagnosticKind
import com.hilex.app.infrastructure.agent.RoomGoalEditSettlement
import com.hilex.app.infrastructure.agent.RoomGoalOwnership
import com.hilex.app.infrastructure.agent.RoomGoalRoundAllowance
import com.hilex.app.infrastructure.agent.RoomGoalRunCommands
import com.hilex.core.model.Clock
import com.hilex.core.model.GoalBudgets
import com.hilex.core.storage.HelixStorage
import com.hilex.core.storage.mapping.StoredGoal
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolExecutorResult
import com.hilex.tools.framework.ToolJsonNumbers
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** Edits are CAS-protected and settle between rounds. No persisted edit is authority to wake a process. */
@Suppress("TooManyFunctions") // One owner for transactional create/read/edit, ownership and settlement.
internal class GoalLifecycleService(
    private val storage: HelixStorage,
    private val clock: Clock,
    private val ids: () -> String,
    private val authorize: (ExecutableToolCall) -> GoalBudgets?,
    private val staged: (String, String, String, Boolean?) -> Unit,
    private val armed: (String, String) -> Boolean = { _, _ -> false },
) {
    fun execute(call: ExecutableToolCall): ToolExecutorResult =
        if (call.cancel.isCancelled()) ToolExecutorResult.Cancelled else executeActive(call)

    @Suppress("SwallowedException") // Invalid model arguments become a bounded tool rejection.
    private fun executeActive(call: ExecutableToolCall): ToolExecutorResult {
        var output: JsonObject? = null
        try {
            storage.withTransaction {
                val turn = storage.turns.resolve(requireNotNull(call.turnId))
                require(turn.sessionId == call.sessionId && turn.endedAt == null) { "No owned live turn" }
                output =
                    when (call.toolName) {
                        "goal_get" -> {
                            currentForTurn(turn.id, turn.sessionId)?.let(::snapshot)
                                ?: buildJsonObject { put("goal", JsonNull) }
                        }

                        "goal_create" -> {
                            create(call)
                        }

                        "goal_update" -> {
                            update(call)
                        }

                        else -> {
                            error("Unsupported Goal operation")
                        }
                    }
            }
        } catch (error: IllegalArgumentException) {
            return ToolExecutorResult.Failed(error.message ?: "Goal request rejected", sideEffectFree = true)
        }
        val result = requireNotNull(output)
        val goal = result["goal"] as? JsonObject
        if (goal != null && call.toolName != "goal_get") {
            val event = if (call.toolName == "goal_create") "goal.model_created" else "goal.edit_staged"
            recordGoalChange(
                goal.getValue("id").jsonPrimitive.content,
                event,
                sessionId = call.sessionId,
                turnId = call.turnId,
            )
        }
        return ToolExecutorResult.Completed(result)
    }

    fun bind(
        goalId: String,
        sessionId: String,
    ) = RoomGoalOwnership(storage).bind(goalId, sessionId)

    fun current(sessionId: String): StoredGoal? = RoomGoalOwnership(storage).current(sessionId)

    private fun currentForTurn(
        turnId: String,
        sessionId: String,
    ): StoredGoal? =
        storage.goalTurnBindings.byTurn(turnId)?.let { binding ->
            storage.goals.resolve(storage.goalRuns.resolve(binding.runId).goalId)
        } ?: current(sessionId)

    private fun create(call: ExecutableToolCall): JsonObject {
        require(call.args.keys.all { it == "objective" || it == "max_goal_rounds" }) { "Unexpected create field" }
        val defaults = requireUser(call)
        val session = requireNotNull(call.sessionId)
        require(current(session)?.state.let { it == null || it in TERMINAL }) {
            "An unfinished Goal already exists; read and update it instead"
        }
        val objective =
            call.args
                .getValue("objective")
                .jsonPrimitive.content
        require(objective.isNotBlank() && objective.length <= com.hilex.core.agent.Goal.MAX_OBJECTIVE_LENGTH)
        val budgets = budgets(call.args, defaults)
        val id = RoomGoalRunCommands(storage, clock, ids).create(objective, emptyList(), budgets, null, null)
        bind(id, session)
        val pending = buildJsonObject { put("action", "resume") }
        check(storage.goalControls.stage(id, 0, call.turnId, pending.toString()) == 1)
        staged(session, requireNotNull(call.turnId), id, true)
        return snapshot(storage.goals.resolve(id))
    }

    private fun report(
        call: ExecutableToolCall,
        id: String,
        status: String,
    ): JsonObject {
        require(
            call.args["summary"]
                ?.jsonPrimitive
                ?.content
                ?.isNotBlank() == true,
        ) { "Provide a summary" }
        val binding = storage.goalTurnBindings.byTurn(requireNotNull(call.turnId))
        require(
            binding != null &&
                storage.goalRuns.resolve(binding.runId).let {
                    it.goalId == id && it.endedAt == null
                },
        ) { "Reports require this turn's active Goal" }
        require(
            status != "complete" ||
                storage.goalUsageReservations
                    .pendingForRun(binding.runId)
                    .none { it.kind == "TIME_LEASE" },
        ) { "Collect the pending Job before reporting completion" }
        return call.args
    }

    private fun update(call: ExecutableToolCall): JsonObject {
        val id = requireNotNull(call.args["goal_id"]?.jsonPrimitive?.content) { "Provide goal_id from goal_get" }
        val revision =
            requireNotNull(
                ToolJsonNumbers.longOrNull(call.args["revision"]),
            ) { "Provide an exact revision from goal_get" }
        val control = requireNotNull(storage.goalControls.find(id)) { "Goal changed; read goal_get again" }
        require(control.sessionId == call.sessionId) { "Goal belongs to another session" }
        require(control.revision == revision) { "Goal changed; read goal_get again" }
        require(control.pendingJson == null) { "A change is already pending settlement" }
        val goal = currentForTurn(requireNotNull(call.turnId), control.sessionId)
        require(goal != null && goal.id == id) { "Goal changed; read goal_get again" }
        require(goal.state !in TERMINAL) { "Goal is terminal; create a new Goal" }
        val action = validatedAction(call.args)
        if (action in REPORT_ACTIONS) {
            require(goal.state == "RUNNING") { "Reports require a running Goal" }
            return report(call, id, action)
        }
        requireUser(call)
        require(goal.planId == null || "objective" !in call.args) { "Edit and review the bound plan first" }
        call.args["objective"]?.jsonPrimitive?.content?.let {
            require(it.isNotBlank() && it.length <= com.hilex.core.agent.Goal.MAX_OBJECTIVE_LENGTH) {
                "Objective must be 1..16384 nonblank characters"
            }
        }
        budgets(call.args, goal.budgets)
        check(storage.goalControls.stage(id, revision, call.turnId, call.args.toString()) == 1)
        val activate =
            when (action) {
                "resume" -> true
                "pause" -> false
                else -> null
            }
        staged(requireNotNull(call.sessionId), requireNotNull(call.turnId), id, activate)
        return snapshot(goal)
    }

    private fun validatedAction(args: JsonObject): String {
        val action = requireNotNull(args["action"]?.jsonPrimitive?.content) { "Provide action" }
        val fields = args.keys - setOf("goal_id", "revision", "action")
        when (action) {
            in REPORT_ACTIONS -> {
                require(fields == setOf("summary")) { "Report with summary only" }
            }

            "edit" -> {
                require(fields.isNotEmpty() && fields.all { it == "objective" || it == "max_goal_rounds" }) {
                    "Edit objective and/or max_goal_rounds only"
                }
            }

            "pause", "resume" -> {
                require(fields.isEmpty()) { "No additional fields for $action" }
            }

            else -> {
                throw IllegalArgumentException("Unknown Goal action")
            }
        }
        return action
    }

    /** Called after durable turn settlement, under the host's admission gate. */
    fun settle(turnId: String) {
        RoomGoalEditSettlement(storage).settle(turnId).forEach {
            staged(it.sessionId, turnId, it.goalId, false)
        }
    }

    private fun requireUser(call: ExecutableToolCall): GoalBudgets =
        requireNotNull(authorize(call)) { "This action requires a direct current human request" }

    private fun snapshot(goal: StoredGoal): JsonObject =
        buildJsonObject {
            put(
                "goal",
                buildJsonObject {
                    put("id", goal.id)
                    put("objective", goal.objective)
                    put("state", goal.state)
                    val control = requireNotNull(storage.goalControls.find(goal.id))
                    put("revision", control.revision)
                    put("armed", armed(control.sessionId, goal.id))
                    put("pending_change", control.pendingJson?.let(Json::parseToJsonElement) ?: JsonNull)
                    put(
                        "last_outcome",
                        storage.goalRuns
                            .listByGoal(goal.id)
                            .lastOrNull()
                            ?.outcome
                            ?.let { kotlinx.serialization.json.JsonPrimitive(it) } ?: JsonNull,
                    )
                    put(
                        "rounds_started",
                        RoomGoalRoundAllowance(storage)
                            .used(goal.id),
                    )
                    put("model_calls", goal.modelCalls)
                    put("tool_calls", goal.toolCalls)
                    put("tokens", goal.totalTokens)
                    put("runtime_millis", goal.runTimeMillis)
                    put("max_goal_rounds", goal.budgets.maxGoalRounds)
                    put("blocker_code", if (goal.finishReason == "BLOCKED(round-limit)") "round-limit" else null)
                },
            )
        }

    private fun budgets(
        args: JsonObject,
        previous: GoalBudgets,
    ): GoalBudgets =
        previous.copy(
            maxGoalRounds =
                args["max_goal_rounds"]?.let {
                    requireNotNull(ToolJsonNumbers.intOrNull(it)) { "max_goal_rounds must be an exact 32-bit integer" }
                }
                    ?: previous.maxGoalRounds,
        )

    companion object {
        val TERMINAL =
            com.hilex.core.model.GoalState.TERMINAL
                .map { it.name }
                .toSet()
    }
}

/** Call from the committing business entry point, never from a nested mutation. No objective or user text. */
internal fun recordGoalChange(
    goalId: String,
    event: String,
    detail: String = "{}",
    sessionId: String? = null,
    turnId: String? = null,
) {
    DiagnosticArchives.record(
        DiagnosticKind.LOG,
        event,
        detail,
        owner = goalId.takeIf(DiagnosticContext.ID::matches),
        context =
            DiagnosticContext(
                sessionId = sessionId?.takeIf(DiagnosticContext.ID::matches),
                turnId = turnId?.takeIf(DiagnosticContext.ID::matches),
            ),
    )
}
