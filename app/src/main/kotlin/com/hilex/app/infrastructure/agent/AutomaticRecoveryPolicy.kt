package com.hilex.app.infrastructure.agent

import com.hilex.core.agent.RecoveryInspectionIdentity
import com.hilex.core.model.TurnBudgets
import com.hilex.core.storage.HelixStorage
import com.hilex.core.storage.entity.MessageEntity
import com.hilex.core.storage.entity.TurnEntity

internal object AutomaticRecoveryPolicy {
    fun requestId(parent: String) = RecoveryInspectionIdentity.requestId(parent)

    fun isInspection(turn: TurnEntity): Boolean =
        turn.recoveryFromTurnId?.let { turn.clientRequestId == requestId(it) } == true

    fun requiresReadOnlyTools(
        storage: HelixStorage,
        turn: TurnEntity,
    ): Boolean = isInspection(turn) || storage.toolCallReviews.hasUnresolvedEffects(turn.id)

    fun eligible(turn: TurnEntity): Boolean =
        turn.state in setOf("NEEDS_REVIEW", "INTERRUPTED") && turn.pauseRequestedAt == null &&
            turn.errorCode != "USER_STOP" && !isInspection(turn)

    /** Attempt cleanup stays separate; only its original task owns the user notice. */
    fun noticeOwner(
        turn: TurnEntity,
        resolve: (String) -> TurnEntity,
    ): TurnEntity {
        if (!isInspection(turn)) return turn
        val original = resolve(requireNotNull(turn.recoveryFromTurnId))
        require(original.id == turn.recoveryFromTurnId && original.sessionId == turn.sessionId) {
            "Recovery notice owner mismatch"
        }
        require(!isInspection(original)) { "Recovery inspection cannot own another inspection" }
        return original
    }

    fun limits(snapshot: TurnRuntimeSnapshot): TurnBudgets? = snapshot.control.budgets
}

/** The initial row predates the marker in some sessions; later human steering in that Turn is not recovery. */
internal fun HelixStorage.recoveryInspectionPromptIds(rows: List<MessageEntity>): Set<String> {
    val marked = rows.filter { it.kind == RecoveryInspectionIdentity.PROMPT_KIND }.map { it.id }
    val unmarked = rows.filter { it.turnId != null && it.role == "USER" && it.kind == "TEXT" }.map { it.id }
    return messages.inspectionInputs(unmarked) + marked
}
