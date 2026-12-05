package com.hilex.core.storage.repository

import com.hilex.core.model.TurnState
import com.hilex.core.storage.dao.TurnDao
import com.hilex.core.storage.entity.TurnEntity

@Suppress("TooManyFunctions") // Typed Turn persistence operations, including nullable cancellation lookup.
class TurnRepository(
    private val dao: TurnDao,
) {
    fun diagnosticProtectedOwners(): Set<String> = dao.diagnosticProtectedOwners().toSet()

    fun start(
        id: String,
        sessionId: String,
        startedAt: Long,
        clientRequestId: String? = null,
        inputFingerprint: String? = null,
        recoveryFromTurnId: String? = null,
    ): TurnEntity {
        require(startedAt >= 0) { "startedAt must be >= 0" }
        val entity =
            TurnEntity(
                id = id,
                sessionId = sessionId,
                state = TurnState.CREATED.name,
                stepCount = 0,
                startedAt = startedAt,
                endedAt = null,
                errorCode = null,
                clientRequestId = clientRequestId,
                inputFingerprint = inputFingerprint,
                recoveryFromTurnId = recoveryFromTurnId,
            )
        dao.insert(entity)
        return entity
    }

    private companion object {
        val NON_BLOCKING_STATES =
            TurnState.entries
                .filter {
                    it.isTerminal || it == TurnState.NEEDS_REVIEW
                }.map { it.name }
    }

    /** The turn [clientRequestId] already started (submit dedup, HX2-01 §2e), or null when the id is new. */
    fun resolveByClientRequestId(clientRequestId: String): TurnEntity? = dao.byClientRequestId(clientRequestId)

    fun resolve(id: String): TurnEntity {
        val entity = dao.byId(id)

        return entity ?: throw IllegalArgumentException("turn not found: $id")
    }

    fun claimRecovery(
        id: String,
        at: Long,
    ): Boolean = dao.claimRecovery(id, at) == 1

    fun endRecovery(
        id: String,
        reason: String,
    ): Boolean = dao.endRecovery(id, reason) == 1

    fun resetLoopProgress(id: String) {
        check(dao.resetLoopProgress(id) == 1)
    }

    fun recordHumanHandoff(
        id: String,
        state: String,
        at: Long,
    ) {
        check(dao.recordHumanHandoff(id, state, at) == 1) { "Unknown handoff Turn" }
    }

    fun find(id: String): TurnEntity? = dao.byId(id)

    fun listBySession(sessionId: String): List<TurnEntity> = dao.listBySession(sessionId)

    fun countForDeletion(sessionId: String): Int {
        check(admissionBlockers(sessionId).isEmpty()) { "SESSION_ACTIVE_STOP_REQUIRED" }
        return dao.countBySession(sessionId)
    }

    fun byIds(ids: Collection<String>): List<TurnEntity> = ids.distinct().chunked(500).flatMap(dao::byIds)

    fun backgroundMetadata(ids: Collection<String>): List<com.hilex.core.storage.entity.BackgroundTurnMetadata> =
        ids.distinct().chunked(500).flatMap(dao::backgroundMetadata)

    /** Unknown persisted states remain blockers and fail closed when interpreted by admission. */
    fun admissionBlockers(sessionId: String): List<TurnEntity> = dao.unsettled(sessionId, NON_BLOCKING_STATES)

    fun latestVisible(
        sessionId: String,
        state: TurnState? = null,
    ): TurnEntity? = dao.latestVisible(sessionId, state?.name)

    fun recentByStates(
        sessionId: String,
        states: Set<TurnState>,
        limit: Int,
    ): List<TurnEntity> {
        require(limit in 1..1000)
        return dao.recentByStates(sessionId, states.map { it.name }, limit).asReversed()
    }

    fun hasLaterCompleted(turnId: String): Boolean = dao.hasLaterCompleted(turnId)

    fun ledgerCandidates(
        sessionId: String,
        offset: Int,
        limit: Int,
    ): List<TurnEntity> {
        require(offset >= 0 && limit in 1..1000)
        return dao.ledgerCandidates(sessionId, offset, limit)
    }

    fun budgetContinuationClear(turnId: String): Boolean = dao.budgetContinuationClear(turnId)

    fun latestForUnarchivedSessions(): List<TurnEntity> = dao.latestForUnarchivedSessions()

    /** Non-terminal turns left by a previous process — the HXA-015 recovery scan. */
    fun listActive(): List<TurnEntity> = dao.listActive()

    fun pendingTasks(): List<TurnEntity> = dao.pendingTasks()

    fun recent(limit: Int = 200): List<TurnEntity> {
        require(limit in 1..1000)
        return dao.recent(limit)
    }

    fun collectResult(
        id: String,
        now: Long,
    ): Boolean = dao.collectResult(id, now) == 1

    fun requestPause(
        id: String,
        now: Long,
    ): Boolean = dao.requestPause(id, now) == 1

    /** [TurnState] name is validated before it hits the column. */
    fun updateState(
        turn: TurnEntity,
        state: TurnState,
        stepCount: Int,
        endedAt: Long?,
        errorCode: String?,
    ): TurnEntity {
        require(stepCount >= turn.stepCount) { "stepCount must never decrease" }
        endedAt?.let { require(it >= turn.startedAt) { "endedAt must be >= startedAt" } }
        val current = TurnState.valueOf(turn.state)
        val valid =
            current == state ||
                current.canTransitionTo(state) ||
                (state == TurnState.INTERRUPTED && current.canBecomeInterruptedOnProcessDeath())
        require(valid) { "illegal turn transition $current -> $state" }
        check(
            dao.updateState(
                turn.id,
                current.name,
                turn.stepCount,
                state.name,
                stepCount,
                endedAt,
                errorCode,
            ) == 1,
        ) {
            "stale turn transition ${turn.id}: expected $current before $state"
        }
        return turn.copy(state = state.name, stepCount = stepCount, endedAt = endedAt, errorCode = errorCode)
    }
}
