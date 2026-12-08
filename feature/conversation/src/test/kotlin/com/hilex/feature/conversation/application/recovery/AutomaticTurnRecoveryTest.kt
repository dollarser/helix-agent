package com.hilex.feature.conversation.application.recovery

import com.hilex.core.model.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class AutomaticTurnRecoveryTest {
    private val endings = mutableListOf<Pair<String, Boolean>>()
    private var hasChild = false
    private val store =
        object : TurnRecoveryStore {
            override fun claim(
                turnId: String,
                at: Long,
            ) = TurnRecoveryClaim.Claimed(null)

            override fun hasSuccessor(parentTurnId: String) = hasChild

            override fun finish(
                turnId: String,
                reason: String,
                inspectionFailed: Boolean,
            ) {
                assertEquals("original", turnId)
                endings += reason to inspectionFailed
            }
        }

    private fun recover(inspect: () -> RecoveryDisposition) =
        runBlocking {
            AutomaticTurnRecovery(store, SystemClock(), { parent, snapshot ->
                assertEquals("original", parent)
                assertEquals(null, snapshot)
                inspect()
            }, { throw it }).recover("original")
        }

    @Test fun hostCanFinishWithoutProviderSnapshot() {
        recover { RecoveryDisposition.HOST_FINISHED }
        assertEquals(listOf("RECOVERY_HOST_FINISHED" to false), endings)
    }

    @Test fun unavailableInspectionKeepsItsFailureNotice() {
        recover { RecoveryDisposition.UNAVAILABLE }
        assertEquals(listOf("RECOVERY_UNAVAILABLE" to true), endings)
    }

    @Test fun admittedInspectionRetainsSettlementOwnership() {
        recover { RecoveryDisposition.AGENT_STARTED }
        hasChild = true
        recover { RecoveryDisposition.HOST_FINISHED }
        assertEquals(emptyList<Pair<String, Boolean>>(), endings)
    }

    @Test fun cancellationDoesNotSettleOriginalAsInspected() {
        assertThrows(CancellationException::class.java) { recover { throw CancellationException() } }
        assertEquals(emptyList<Pair<String, Boolean>>(), endings)
    }
}
