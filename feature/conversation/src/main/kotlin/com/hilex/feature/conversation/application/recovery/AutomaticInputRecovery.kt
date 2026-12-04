package com.hilex.feature.conversation.application.recovery

import com.hilex.core.model.Clock
import com.hilex.core.model.input.InputRecoveryClaim
import com.hilex.core.model.input.InputRecoveryStore
import com.hilex.core.model.input.InputRecoveryValidation
import com.hilex.core.model.input.RecoveryInputCandidate

/** Revalidates the claimed bytes once. A suspended check cannot retarget a later input revision. */
class AutomaticInputRecovery(
    private val store: InputRecoveryStore,
    private val clock: Clock,
    private val revalidate: suspend (RecoveryInputCandidate) -> InputRecoveryValidation,
    private val failureText: () -> String,
) {
    suspend fun recover(sessionId: String) {
        store.candidates(sessionId).forEach { candidate ->
            when (val claim = store.claim(candidate, now())) {
                InputRecoveryClaim.Unavailable -> {
                    Unit
                }

                InputRecoveryClaim.AlreadyClaimed -> {
                    store.fail(candidate, "INPUT_RECOVERY_INTERRUPTED", failureText(), now())
                }

                is InputRecoveryClaim.Claimed -> {
                    recoverClaimed(claim.input)
                }
            }
        }
    }

    private suspend fun recoverClaimed(input: RecoveryInputCandidate) {
        when (val result = revalidate(input)) {
            InputRecoveryValidation.Ready -> {
                store.resume(input, now())
            }

            is InputRecoveryValidation.Wait -> {
                store.park(input, result.reason, now())
            }

            InputRecoveryValidation.AttachmentChanged -> {
                store.fail(input, "INPUT_ATTACHMENT_CHANGED", failureText(), now())
            }
        }
    }

    private fun now() = clock.now().toEpochMilli()
}
