package com.hilex.feature.conversation.application.recovery

import com.hilex.core.agent.RecoveryInspectionSnapshot
import com.hilex.core.model.Clock
import kotlinx.coroutines.CancellationException

enum class RecoveryDisposition {
    HOST_FINISHED,
    AGENT_STARTED,
    UNAVAILABLE,
}

/** The existing submission owner runs one bounded original-task inspection, never executor replay. */
class AutomaticTurnRecovery(
    private val store: TurnRecoveryStore,
    private val clock: Clock,
    private val start: suspend (String, RecoveryInspectionSnapshot?) -> RecoveryDisposition,
    private val reportFailure: (Exception) -> Unit,
) {
    // A failed inspection admission closes the original task; it never replays work.
    @Suppress("TooGenericExceptionCaught")
    suspend fun recover(turnId: String) {
        when (val claim = store.claim(turnId, clock.now().toEpochMilli())) {
            TurnRecoveryClaim.Unavailable -> {
                Unit
            }

            TurnRecoveryClaim.AlreadyClaimed -> {
                store.finish(turnId, "RECOVERY_INTERRUPTED", true)
            }

            is TurnRecoveryClaim.InspectionFinished -> {
                store.finish(turnId, "RECOVERY_INSPECTION_FINISHED", claim.failed)
            }

            is TurnRecoveryClaim.Claimed -> {
                val disposition =
                    try {
                        start(turnId, claim.snapshot)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        reportFailure(error)
                        RecoveryDisposition.UNAVAILABLE
                    }
                if (disposition != RecoveryDisposition.AGENT_STARTED && !store.hasSuccessor(turnId)) {
                    val failed = disposition == RecoveryDisposition.UNAVAILABLE
                    store.finish(turnId, if (failed) "RECOVERY_UNAVAILABLE" else "RECOVERY_HOST_FINISHED", failed)
                }
            }
        }
    }
}
