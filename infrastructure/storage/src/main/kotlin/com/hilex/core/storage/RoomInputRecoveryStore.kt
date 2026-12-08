package com.hilex.core.storage

import com.hilex.core.model.input.InputRecoveryClaim
import com.hilex.core.model.input.InputRecoveryPolicy
import com.hilex.core.model.input.InputRecoveryStore
import com.hilex.core.model.input.RecoveryInputCandidate
import com.hilex.core.model.input.SessionInputDelivery
import com.hilex.core.storage.repository.SessionInputRecord
import com.hilex.core.storage.repository.SessionInputState

/** Stop and recovery serialize on the same executor gate; Room owns every durable decision. */
class RoomInputRecoveryStore(
    private val storage: HelixStorage,
    private val executionGate: Any,
) : InputRecoveryStore {
    private val inputs = storage.database.sessionInputDao()

    override fun candidates(sessionId: String): List<RecoveryInputCandidate> =
        command {
            if (stopped(sessionId)) {
                emptyList()
            } else {
                storage.sessionInputs
                    .listPending(sessionId)
                    .filter {
                        it.state == SessionInputState.NEEDS_ATTENTION &&
                            InputRecoveryPolicy.recoverable(it.blockedReason)
                    }.map { it.candidate() }
            }
        }

    override fun claim(
        input: RecoveryInputCandidate,
        at: Long,
    ): InputRecoveryClaim =
        command {
            if (!unchanged(input) || stopped(input.sessionId)) {
                return@command InputRecoveryClaim.Unavailable
            }
            val row = requireNotNull(inputs.byId(input.inputId))
            if (row.recoveryResumedAt != null) return@command InputRecoveryClaim.AlreadyClaimed
            if (row.recoveryClaimRevision == input.revision) return@command InputRecoveryClaim.Claimed(input)
            val claimed =
                if (input.delivery == SessionInputDelivery.STEER) {
                    if (!storage.sessionInputs.requeueAfterTargetFinished(input.inputId, input.revision, at)) {
                        return@command InputRecoveryClaim.Unavailable
                    } else {
                        // This is our own CAS result inside this transaction, never a newer external edit.
                        requireNotNull(storage.sessionInputs.get(input.inputId)).candidate()
                    }
                } else {
                    input
                }
            val current = requireNotNull(inputs.byId(claimed.inputId))
            check(current.revision == claimed.revision)
            check(inputs.update(current.copy(recoveryClaimRevision = claimed.revision)) == 1)
            InputRecoveryClaim.Claimed(claimed)
        }

    override fun resume(
        input: RecoveryInputCandidate,
        at: Long,
    ): Boolean =
        command {
            if (!unchanged(input) || stopped(input.sessionId) || !revisionClaimed(input)) return@command false
            val resumed = storage.sessionInputs.resumePending(input.inputId, input.revision, at)
            if (resumed) {
                val current = requireNotNull(inputs.byId(input.inputId))
                check(current.recoveryResumedAt == null && inputs.update(current.copy(recoveryResumedAt = at)) == 1)
            }
            resumed
        }

    override fun park(
        input: RecoveryInputCandidate,
        reason: String,
        at: Long,
    ): Boolean =
        command {
            unchanged(input) && !stopped(input.sessionId) && revisionClaimed(input) &&
                storage.sessionInputs.markNeedsAttention(input.inputId, input.revision, reason, at)
        }

    override fun fail(
        input: RecoveryInputCandidate,
        reason: String,
        notice: String,
        at: Long,
    ): Boolean =
        command {
            if (!unchanged(input) || stopped(input.sessionId)) return@command false
            val row = inputs.byId(input.inputId) ?: return@command false
            if (row.recoveryClaimRevision == null) return@command false
            if (row.recoveryClaimRevision != input.revision &&
                (
                    reason != "INPUT_RECOVERY_INTERRUPTED" ||
                        row.recoveryResumedAt == null
                )
            ) {
                return@command false
            }
            if (!storage.sessionInputs.failPending(input.inputId, input.revision, reason, at)) {
                return@command false
            }
            storage.messages.append(
                "input-ended:${input.inputId}",
                input.sessionId,
                null,
                "SYSTEM",
                InputRecoveryPolicy.NOTICE_KIND,
                notice,
            )
            true
        }

    private fun unchanged(input: RecoveryInputCandidate): Boolean =
        storage.sessionInputs.get(input.inputId)?.let {
            it.state == SessionInputState.NEEDS_ATTENTION && it.candidate() == input &&
                InputRecoveryPolicy.recoverable(it.blockedReason)
        } == true

    private fun stopped(sessionId: String): Boolean {
        val session = storage.sessions.find(sessionId) ?: return true
        return if (session.archivedAt != null) {
            true
        } else {
            val latest = storage.turns.listBySession(sessionId).lastOrNull()
            latest?.state == "CANCELLED" || latest?.pauseRequestedAt != null || latest?.errorCode == "USER_STOP"
        }
    }

    private fun revisionClaimed(input: RecoveryInputCandidate): Boolean =
        inputs.byId(input.inputId)?.recoveryClaimRevision == input.revision

    private fun <T> command(block: () -> T): T =
        synchronized(executionGate) {
            var result: T? = null
            storage.withTransaction { result = block() }
            @Suppress("UNCHECKED_CAST")
            result as T
        }
}

private fun SessionInputRecord.candidate() =
    RecoveryInputCandidate(
        inputId,
        sessionId,
        revision,
        delivery,
        expectedTurnId,
        blockedReason,
    )
