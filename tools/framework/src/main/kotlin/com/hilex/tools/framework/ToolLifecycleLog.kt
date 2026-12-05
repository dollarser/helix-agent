package com.hilex.tools.framework

import com.hilex.core.model.ApprovalDecision
import com.hilex.core.model.DispatchOutcomeCode
import com.hilex.core.model.RunLogScope
import com.hilex.core.model.RunObservationSink
import com.hilex.core.model.ToolDispatchOutcome
import com.hilex.core.model.observe
import com.hilex.core.policy.PolicyDecision
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Host observations only: no scope values, arguments, card text, output, or exception messages. */
internal class ToolLifecycleLog(
    private val sink: RunObservationSink,
) {
    fun event(
        request: ToolDispatchRequest,
        name: String,
        failure: Boolean = false,
        fields: JsonObjectBuilder.() -> Unit = {},
    ) {
        val scope =
            RunLogScope(
                request.sessionId,
                request.turnId,
                request.modelCallId,
                request.toolCallId,
                toolName = request.bindingRef?.name?.value,
                operationClass = request.logOperationClass?.name,
            )
        sink.observe(scope, "tool.$name", buildJsonObject(fields), failure)
    }

    fun policy(
        request: ToolDispatchRequest,
        decision: PolicyDecision,
    ) = event(request, "policy_decided") {
        put(
            "decision",
            when (decision) {
                PolicyDecision.Allow -> "ALLOW"
                is PolicyDecision.Deny -> "DENY"
                is PolicyDecision.RequiresApproval -> "REQUIRES_APPROVAL"
            },
        )
        if (decision is PolicyDecision.Deny) put("reason", decision.code.name)
    }

    fun observeApproval(
        approval: ApprovalRequest,
        request: ToolDispatchRequest,
        permission: SessionPermissionDecisionAudit?,
    ): ApprovalRequest {
        // Pending publication and the user's committed decision may arrive on different threads.
        val started =
            java.util.concurrent.atomic
                .AtomicReference<Long?>()
        return approval.copy(
            onWaiting = {
                started.set(System.nanoTime())
                event(request, "authorization_waiting")
            },
            onUserDecision = { decision ->
                val waitMs = started.get()?.let { (System.nanoTime() - it).coerceAtLeast(0L) / 1_000_000 }
                val verdict = if (decision == ApprovalDecision.APPROVED) "ALLOW" else "DENY"
                authorization(request, verdict, "USER", permission, waitMs = waitMs)
            },
        )
    }

    fun authorization(
        request: ToolDispatchRequest,
        decision: String,
        source: String,
        permission: SessionPermissionDecisionAudit?,
        reason: String? = null,
        waitMs: Long? = null,
    ) = event(request, "authorization_decided") {
        put("decision", decision)
        put("source", source)
        reason?.let { put("reason", it) }
        waitMs?.let { put("approvalWaitMs", it) }
        put("executionTarget", request.executionTarget.name)
        permission?.let {
            put("mode", it.mode)
            put("configVersion", it.configVersion)
            put("effects", it.effects.joinToString(","))
            put("policyVerdict", it.outcome)
            if (it.reasons.isNotEmpty()) put("policyReasons", it.reasons.joinToString(","))
            put("undeterminedEffects", it.undeterminedEffects.joinToString(","))
        }
    }

    fun settled(
        request: ToolDispatchRequest,
        outcome: ToolDispatchOutcome,
        fact: DispatchAuditEvent,
        entered: Long?,
    ) {
        val code = fact.code
        val source = fact.decisionSource
        if (outcome is ToolDispatchOutcome.Denied && source != DecisionSource.FRAMEWORK &&
            code != DispatchOutcomeCode.APPROVAL_DENIED
        ) {
            val decisionSource =
                when (code) {
                    DispatchOutcomeCode.SAME_TURN_DENIED -> {
                        "SAME_TURN_DENIAL"
                    }

                    DispatchOutcomeCode.OPERATION_DENIED, DispatchOutcomeCode.OPERATION_DENIED_DOMAIN -> {
                        "SESSION_PERMISSION"
                    }

                    DispatchOutcomeCode.TOOL_DISABLED -> {
                        "TOOL_AVAILABILITY"
                    }

                    else -> {
                        source.name
                    }
                }
            authorization(request, "DENY", decisionSource, fact.sessionPermissionEvaluated, code.name)
        }
        event(
            request,
            if (entered == null) "dispatch_finished" else "execution_finished",
            failure = outcome is ToolDispatchOutcome.ExecutionFailed,
        ) {
            put("resultCode", code.name)
            put("decisionSource", source.name)
            fact.executionDetail
                ?.let(
                    ExecutionDetailLog::project,
                )?.takeIf { it.isNotEmpty() }
                ?.let { put("executionDetail", it) }
            entered?.let { put("durationMs", (System.nanoTime() - it).coerceAtLeast(0L) / 1_000_000) }
            if (outcome is ToolDispatchOutcome.ExecutionFailed) {
                put("requiresReview", outcome.requiresReview)
                put("sideEffectFree", outcome.sideEffectFree)
            }
        }
    }
}
