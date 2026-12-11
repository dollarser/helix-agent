package com.hilex.app.approval

import com.hilex.core.model.ApprovalDecision
import com.hilex.core.model.Clock
import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.NoCancellation
import com.hilex.core.model.ToolOperationClass
import com.hilex.core.policy.ApprovalBinding
import com.hilex.core.storage.dao.ApprovalDao
import com.hilex.core.storage.entity.ApprovalEntity
import com.hilex.core.storage.repository.ApprovalRepository
import com.hilex.tools.framework.ApprovalAcquisition
import com.hilex.tools.framework.ApprovalRequest
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

class ApprovalRegistrationRaceTest {
    @Test
    fun decisionAfterInsertBeforeWaitRegistrationStillWakesAcquire() {
        val dao = PausingInsertDao()
        val broker =
            StorageApprovalBroker(
                ApprovalRepository(dao),
                object : Clock {
                    override fun now(): Instant = Instant.ofEpochMilli(1000)
                },
                { "race-approval" },
                { _, _ -> },
            )
        val binding = binding()
        val acquired = AtomicReference<Result<ApprovalAcquisition>>()
        val decided = AtomicReference<Result<Unit>>()
        val waiter =
            thread(name = "approval-acquire") {
                acquired.set(
                    runCatching {
                        broker.acquire(ApprovalRequest(binding, "race", ToolOperationClass.READ_ONLY, NoCancellation))
                    },
                )
            }
        var decider: Thread? = null
        try {
            assertTrue(dao.inserted.await(5, TimeUnit.SECONDS))
            decider =
                thread(name = "approval-decide") {
                    decided.set(runCatching { broker.decide("race-approval", ApprovalDecision.APPROVED) })
                }
            assertRegistrationBlocks(decider, dao)
            dao.releaseInsert.countDown()
            assertTrue(dao.decided.await(5, TimeUnit.SECONDS))
            decider.join(5000)
            waiter.join(1000)
            assertTrue("decision was lost between durable insert and wait registration", !waiter.isAlive)
            decided.get().getOrThrow()
            assertTrue(acquired.get().getOrThrow() is ApprovalAcquisition.Approved)
        } finally {
            dao.releaseInsert.countDown()
            broker.cancel("race-approval")
            decider?.join(5000)
            waiter.join(5000)
        }
    }

    @Test
    fun failedDeliveryReleasesWaitWithoutRecordingADecision() {
        val dao = PausingInsertDao().apply { releaseInsert.countDown() }
        val broker =
            StorageApprovalBroker(
                ApprovalRepository(dao),
                object : Clock {
                    override fun now(): Instant = Instant.EPOCH
                },
                { "failed-card" },
                { _, _ -> error("sink failed") },
            )
        val request = ApprovalRequest(binding(), "card", ToolOperationClass.LOCAL_MUTATION, NoCancellation)
        val result = broker.acquire(request)
        org.junit.Assert.assertEquals(ApprovalAcquisition.DeliveryFailed, result)
        org.junit.Assert.assertNull(requireNotNull(dao.byId("failed-card")).decision)
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            broker.decide("failed-card", ApprovalDecision.APPROVED)
        }
    }

    private fun binding() =
        ApprovalBinding(
            toolCallId = "call",
            toolName = "test",
            toolVersion = "1",
            schemaHash = "a".repeat(64),
            contractHash = "b".repeat(64),
            scopeRef = "scope",
            sessionId = "session",
            executionTarget = ExecutionTargetType.LOCAL_ANDROID,
            uiToken = "token",
            argsHash = "c".repeat(64),
        )

    private fun assertRegistrationBlocks(
        decider: Thread,
        dao: PausingInsertDao,
    ) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (decider.isAlive && decider.state != Thread.State.BLOCKED && System.nanoTime() < deadline) {
            Thread.sleep(1)
        }
        assertTrue(decider.state == Thread.State.BLOCKED)
        org.junit.Assert.assertNull(dao.byId("race-approval")!!.decision)
    }

    private class PausingInsertDao : ApprovalDao {
        val inserted = CountDownLatch(1)
        val releaseInsert = CountDownLatch(1)
        val decided = CountDownLatch(1)
        private val row = AtomicReference<ApprovalEntity>()

        override fun insert(approval: ApprovalEntity) {
            row.set(approval)
            inserted.countDown()
            check(releaseInsert.await(10, TimeUnit.SECONDS))
        }

        override fun byId(id: String): ApprovalEntity? = row.get()?.takeIf { it.id == id }

        override fun byToolCall(toolCallId: String): ApprovalEntity? = row.get()?.takeIf { it.toolCallId == toolCallId }

        override fun recordImageSnapshot(
            toolCallId: String,
            argsHash: String,
            sourceHash: String,
            artifactId: String,
            artifactHash: String,
        ): Int = error("No image execution")

        override fun countByToolCall(toolCallId: String): Int = if (byToolCall(toolCallId) != null) 1 else 0

        override fun decide(
            id: String,
            decision: String,
            decidedAt: Long,
        ): Int {
            val previous = byId(id)
            return if (previous != null && previous.decision == null) {
                row.set(previous.copy(decision = decision, decidedAt = decidedAt))
                decided.countDown()
                1
            } else {
                0
            }
        }

        override fun consumeByBinding(
            id: String,
            bindingHash: String,
            consumedAt: Long,
            now: Long,
        ): Int = error("this test never consumes a proof")

        override fun refundByBinding(
            id: String,
            bindingHash: String,
        ): Int = error("this test never refunds a proof")
    }
}
