package com.hilex.core.storage

import com.hilex.core.model.input.InputRecoveryClaim
import com.hilex.core.model.input.InputRecoveryPolicy
import com.hilex.core.model.input.InputRecoveryStore
import com.hilex.core.model.input.RecoveryInputCandidate
import com.hilex.core.model.input.SessionInputDelivery
import com.hilex.core.storage.repository.SessionInputRecord
import com.hilex.core.storage.repository.SessionInputState
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Stop and recovery serialize on the same executor gate; Room owns every durable decision. */
class RoomInputRecoveryStore(
    private val storage: HelixStorage,
    private val executionGate: Any,
) : InputRecoveryStore {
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
            val id = "input-recovery:${input.inputId}"
            val existing = storage.auditEvents.find(id)
            if (existing != null) {
                if (!claimedFor(input)) return@command InputRecoveryClaim.Unavailable
                if (storage.auditEvents.find("input-recovery-resumed:${input.inputId}") != null) {
                    return@command InputRecoveryClaim.AlreadyClaimed
                }
                if (revisionClaimed(input)) return@command InputRecoveryClaim.Claimed(input)
            }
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
            storage.auditEvents.append(
                if (existing == null) id else revisionClaimId(claimed),
                input.sessionId,
                "input.recovery_started",
                "SYSTEM",
                claimRevision(claimed),
                at,
            )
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
                storage.auditEvents.append(
                    "input-recovery-resumed:${input.inputId}",
                    input.sessionId,
                    "input.recovery_resumed",
                    "SYSTEM",
                    claimRevision(input),
                    at,
                )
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
            if (!unchanged(input) || stopped(input.sessionId) || !claimedFor(input)) return@command false
            if (!revisionClaimed(input) &&
                (
                    reason != "INPUT_RECOVERY_INTERRUPTED" ||
                        storage.auditEvents.find("input-recovery-resumed:${input.inputId}") == null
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
            storage.auditEvents.append(
                "input-recovery-ended:${input.inputId}",
                input.sessionId,
                "input.recovery_ended",
                "SYSTEM",
                JsonObject(mapOf("reason" to JsonPrimitive(reason))).toString(),
                at,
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
        listOf("input-recovery:${input.inputId}", revisionClaimId(input)).any { id ->
            storage.auditEvents.find(id)?.let {
                it.correlationId == input.sessionId && it.type == "input.recovery_started" &&
                    it.actor == "SYSTEM" && it.redactedPayload == claimRevision(input)
            } == true
        }

    private fun claimedFor(input: RecoveryInputCandidate): Boolean =
        storage.auditEvents.find("input-recovery:${input.inputId}")?.let {
            it.correlationId == input.sessionId && it.type == "input.recovery_started" && it.actor == "SYSTEM"
        } == true

    private fun <T> command(block: () -> T): T =
        synchronized(executionGate) {
            var result: T? = null
            storage.withTransaction { result = block() }
            @Suppress("UNCHECKED_CAST")
            result as T
        }
}

private fun claimRevision(input: RecoveryInputCandidate) =
    JsonObject(mapOf("revision" to JsonPrimitive(input.revision))).toString()

private fun SessionInputRecord.candidate() =
    RecoveryInputCandidate(
        inputId,
        sessionId,
        revision,
        delivery,
        expectedTurnId,
        blockedReason,
    )

private fun revisionClaimId(input: RecoveryInputCandidate) =
    "input-recovery-revision:${input.revision}:${input.inputId}"
