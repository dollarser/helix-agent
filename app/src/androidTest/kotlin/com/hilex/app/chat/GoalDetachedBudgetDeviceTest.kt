package com.hilex.app.chat

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.hilex.app.agent.GoalDetachedBudget
import com.hilex.app.agent.GoalLeaseControl
import com.hilex.app.agent.GoalTimeBudget
import com.hilex.app.agent.TurnStartSpec
import com.hilex.app.infrastructure.agent.GoalTurnStart
import com.hilex.app.infrastructure.agent.RoomGoalRunCommands
import com.hilex.core.agent.GoalWakeReason
import com.hilex.core.agent.runtime.GoalDeadlineControl
import com.hilex.core.model.Clock
import com.hilex.core.model.GoalBudgets
import com.hilex.core.model.TurnBudgets
import com.hilex.core.model.TurnState
import com.hilex.core.storage.HelixStorage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.time.Instant
import java.util.UUID

class GoalDetachedBudgetDeviceTest {
    @Test fun activeNoStartRestoresOrdinaryClockAndNeverChargesTheIntervalTwice() =
        Fixture().use { f ->
            assertTrue(f.timer.start())
            f.now = 400
            assertEquals(8_000L, f.bridge.prepare("session", "turn", "execution", 8_000))
            val lease = requireNotNull(f.storage.goalUsageReservations.byId("proot-lease-execution"))
            assertEquals("turn", lease.leaseTurnId)
            assertEquals(400L, lease.leaseStartedElapsedMs)
            assertEquals(8_000L, lease.leaseDurationMs)
            assertEquals(
                1,
                f.storage.goalUsageReservations
                    .pendingForRun(lease.runId)
                    .count { it.id == lease.id },
            )
            f.now = 800
            f.bridge.reject("session", "turn", "execution")
            assertEquals(700L, f.used())
            assertEquals(
                "TIME",
                f.storage.goalUsageReservations
                    .pendingForRun(f.runId)
                    .single()
                    .kind,
            )
            f.bridge.reject("session", "turn", "execution")
            assertEquals(700L, f.used())
        }

    @Test fun lateNoStartSettlesOriginalTerminatedTurnWithoutStartingAnotherRun() =
        Fixture().use { f ->
            assertTrue(f.timer.start())
            assertEquals(8_000L, f.bridge.prepare("session", "turn", "execution", 8_000))
            f.now = 800
            f.timer.finish()
            f.live = false
            val original = f.storage.turns.resolve("turn")
            val cancelling = f.storage.turns.updateState(original, TurnState.CANCELLING, original.stepCount, null, null)
            f.storage.turns.updateState(cancelling, TurnState.CANCELLED, cancelling.stepCount, 2_000, null)
            f.now = 1_000
            f.bridge.reject("session", "turn", "execution")
            assertEquals(900L, f.used())
            assertTrue(
                f.storage.goalUsageReservations
                    .pendingForRun(f.runId)
                    .isEmpty(),
            )
            assertNotNull(
                f.storage.goalRuns
                    .resolve(f.runId)
                    .endedAt,
            )
        }

    @Test fun missingLiveGoalClockCannotFallBackToUnbudgetedWork() =
        Fixture().use { f ->
            f.live = false
            assertEquals(0L, f.bridge.prepare("session", "turn", "execution", 8_000))
            f.bridge.reject("session", "turn", "execution")
            assertTrue(
                f.storage.goalUsageReservations
                    .pendingForRun(f.runId)
                    .isEmpty(),
            )
        }

    @Test fun deadlineWithoutLeaseCapabilityCannotStartUnbudgetedDetachedWork() =
        Fixture().use { f ->
            assertTrue(f.timer.start())
            val held = f.storage.goalUsageReservations.pendingForRun(f.runId)
            f.deadlineOnly = true
            assertEquals(0L, f.bridge.prepare("session", "turn", "execution", 8000L))
            assertEquals(held, f.storage.goalUsageReservations.pendingForRun(f.runId))
            assertEquals(0L, f.used())
        }

    @Test fun foreignSessionCannotAllocateOrReleaseTheOriginalGoalLease() =
        Fixture().use { f ->
            assertTrue(f.timer.start())
            assertThrows(IllegalStateException::class.java) { f.bridge.prepare("other", "turn", "execution", 8_000) }
            assertEquals(8_000L, f.bridge.prepare("session", "turn", "execution", 8_000))
            assertThrows(IllegalStateException::class.java) { f.bridge.reject("other", "turn", "execution") }
            assertEquals(
                "TIME_LEASE",
                f.storage.goalUsageReservations
                    .pendingForRun(f.runId)
                    .single()
                    .kind,
            )
        }

    @Test fun leaseMetadataFailureRollsBackBothTheLedgerAndLiveClock() =
        Fixture().use { f ->
            assertTrue(f.timer.start())
            f.now = 400
            assertThrows(IOException::class.java) {
                f.timer.transferToLease("lease", 8_000) { throw IOException("metadata write failed") }
            }
            assertEquals(0L, f.used())
            assertEquals(
                "TIME",
                f.storage.goalUsageReservations
                    .pendingForRun(f.runId)
                    .single()
                    .kind,
            )
            assertTrue(f.timer.pulse())
            assertEquals(300L, f.used())
            assertFalse(
                f.storage.goalUsageReservations
                    .pendingForRun(f.runId)
                    .any { it.id == "lease" },
            )
        }

    @Test fun ordinaryTurnUsesItsApprovedWindowWithoutCreatingGoalAccounting() =
        Fixture().use { f ->
            f.storage.turns.start("ordinary", "session", 2_000)
            assertEquals(8_000L, f.bridge.prepare("session", "ordinary", "execution", 8_000))
            f.bridge.reject("session", "ordinary", "execution")
            assertTrue(
                f.storage.goalUsageReservations
                    .pendingForRun(f.runId)
                    .isEmpty(),
            )
        }

    @Test fun jobAfterTurnUsesItsActualTerminalStampInsteadOfTheLaterQueryTime() =
        Fixture().use { f ->
            assertTrue(f.timer.start())
            f.bridge.prepare("session", "turn", "execution", 8_000)
            f.now = 800
            f.timer.finish()
            f.live = false
            f.now = 100_000
            f.bridge.settle("session", "turn", "execution", 2_100)
            assertEquals(2_000L, f.used())
            f.bridge.settle("session", "turn", "execution", 2_100)
            assertEquals(2_000L, f.used())
        }

    @Test fun turnAfterJobPreservesTheAlreadyChargedUnion() =
        Fixture().use { f ->
            assertTrue(f.timer.start())
            f.bridge.prepare("session", "turn", "execution", 8_000)
            f.now = 2_100
            assertTrue(f.timer.pulse())
            f.now = 3_100
            f.timer.finish()
            f.live = false
            f.bridge.settle("session", "turn", "execution", 800)
            assertEquals(3_000L, f.used())
        }

    @Test fun activeTurnReturnsToOrdinaryClockAndLaterRunSettlementIsRetryable() =
        Fixture().use { f ->
            assertTrue(f.timer.start())
            f.bridge.prepare("session", "turn", "execution", 8_000)
            f.now = 1_600
            f.bridge.settle("session", "turn", "execution", 800)
            assertEquals(1_500L, f.used())
            assertEquals(
                "TIME",
                f.storage.goalUsageReservations
                    .pendingForRun(f.runId)
                    .single()
                    .kind,
            )
            f.timer.finish()
            f.live = false
            val original = f.storage.turns.resolve("turn")
            val cancelling = f.storage.turns.updateState(original, TurnState.CANCELLING, original.stepCount, null, null)
            f.storage.turns.updateState(cancelling, TurnState.CANCELLED, cancelling.stepCount, 2_000, null)
            f.bridge.settle("session", "turn", "execution", 800)
            assertNotNull(
                f.storage.goalRuns
                    .resolve(f.runId)
                    .endedAt,
            )
            assertEquals(1_500L, f.used())
        }

    @Test fun unknownJobTimeConsumesOnlyItsRemainingReservationOnce() =
        Fixture().use { f ->
            assertTrue(f.timer.start())
            f.bridge.prepare("session", "turn", "execution", 8_000)
            val reservations =
                com.hilex.app.recovery
                    .GoalUsageReservations(f.storage)
            assertTrue(
                reservations.reserve(
                    com.hilex.app.recovery.GoalUsageReservations.Request(
                        "other-model",
                        f.runId,
                        com.hilex.app.recovery.GoalUsageReservations.Kind.MODEL,
                        tokens = 20,
                    ),
                ),
            )
            f.now = 800
            f.timer.finish()
            f.live = false
            f.now = 100_000
            f.bridge.settle("session", "turn", "execution", null)
            assertEquals(8_000L, f.used())
            assertEquals(
                "INTERRUPTED",
                f.storage.goalUsageReservations
                    .byId("proot-lease-execution")
                    ?.state,
            )
            assertEquals(
                "other-model",
                f.storage.goalUsageReservations
                    .pendingForRun(f.runId)
                    .single()
                    .id,
            )
            f.bridge.settle("session", "turn", "execution", null)
            assertEquals(8_000L, f.used())
        }

    @Test fun anIncoherentTerminalClockCannotReleaseTheLease() =
        Fixture().use { f ->
            assertTrue(f.timer.start())
            f.bridge.prepare("session", "turn", "execution", 8_000)
            assertThrows(IllegalStateException::class.java) { f.bridge.settle("session", "turn", "execution", 99) }
            assertEquals(
                "TIME_LEASE",
                f.storage.goalUsageReservations
                    .pendingForRun(f.runId)
                    .single()
                    .kind,
            )
        }

    private class Fixture : AutoCloseable {
        private val context = ApplicationProvider.getApplicationContext<Context>()
        private val name = "goal-detached-${UUID.randomUUID()}"
        private val content = File(context.cacheDir, name)
        val storage = HelixStorage.open(context, name, content)
        var now = 100L
        var live = true
        var deadlineOnly = false
        private val deadline: GoalDeadlineControl =
            object : GoalDeadlineControl {
                override fun expiredCode(): String? = null

                override fun checkActive() = Unit

                override fun remainingExecutionMillis(): Long = Long.MAX_VALUE
            }
        private val clock =
            object : Clock {
                override fun now(): Instant = Instant.ofEpochMilli(2_000)
            }
        val runId: String
        private val goalId: String
        val timer: GoalTimeBudget
        val bridge: GoalDetachedBudget

        init {
            storage.sessions.create("session", "Detached goal", null, null, 1_000)
            val coordinator = RoomGoalRunCommands(storage, clock) { UUID.randomUUID().toString() }
            goalId = coordinator.create("Result", listOf("Verified"), GoalBudgets(maxGoalRounds = 256))
            runId =
                requireNotNull(
                    coordinator.start(
                        GoalTurnStart(
                            goalId,
                            GoalWakeReason.USER_OPEN,
                            TurnStartSpec("session", "turn", "model", "snapshot", "run"),
                            TurnBudgets(maxOutputTokens = 800),
                        ),
                    ),
                ).runId
            timer = GoalTimeBudget(storage, clock, runId) { now }
            bridge =
                GoalDetachedBudget(
                    storage,
                    clock,
                    { if (!live) null else (if (deadlineOnly) deadline else timer) as? GoalLeaseControl },
                    { now },
                )
        }

        fun used() = storage.goals.resolve(goalId).runTimeMillis

        override fun close() {
            timer.finish()
            storage.close()
            context.deleteDatabase(name)
            content.deleteRecursively()
        }
    }
}
