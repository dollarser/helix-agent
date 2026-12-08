package com.hilex.tools.framework

import com.hilex.core.model.CancelSignal
import com.hilex.core.model.Clock
import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.NoCancellation
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class ExecutionOwnershipCancellationTest {
    @Test
    fun guardedNativeExecutorPreservesReceiptAfterWatchdogObservesStop() {
        val receipt = ToolExecutorResult.CancelledWithEffectTruth("confirmed", false, true)
        assertEquals(
            receipt,
            runCooperative(30_000) { stopObserved ->
                assertTrue(stopObserved.await(5, TimeUnit.SECONDS))
                receipt
            },
        )
    }

    @Test
    fun guardedEarlyStopIsKnownSideEffectFreeWithoutEnteringExecutor() {
        val result = runCooperative(30_000, alreadyCancelled = true) { error("must not start") }
        require(result is ToolExecutorResult.CancelledWithEffectTruth)
        assertTrue(result.sideEffectFree && !result.requiresReview)
    }

    @Test
    fun cooperativeWaitCannotExtendHardDeadline() {
        assertEquals(
            ToolExecutorResult.TimedOut,
            runCooperative(400) {
                CountDownLatch(1).await()
                error("unreachable")
            },
        )
    }

    @Test
    fun cooperativeExecutorWithoutReceiptHasBoundedStop() {
        assertEquals(
            ToolExecutorResult.Cancelled,
            runCooperative(30_000) {
                CountDownLatch(1).await()
                error("unreachable")
            },
        )
    }

    private fun runCooperative(
        deadlineMillis: Long,
        alreadyCancelled: Boolean = false,
        action: (CountDownLatch) -> ToolExecutorResult,
    ): ToolExecutorResult? {
        val gate =
            ExecutionOwnership(
                object : ExecutionOwnership.Store {
                    override fun owners(): Set<ExecutionOwnership.Owner> = emptySet()

                    override fun update(
                        expected: Set<ExecutionOwnership.Owner>,
                        replacement: Set<ExecutionOwnership.Owner>,
                    ) = error("native execution must not persist a detached owner")
                },
            )
        val entered = CountDownLatch(1)
        val stopObserved = CountDownLatch(1)
        val executor =
            object : ToolExecutor {
                override val supportsCooperativeCancellation = true

                override fun execute(call: ExecutableToolCall): ToolExecutorResult {
                    entered.countDown()
                    return action(stopObserved)
                }
            }
        val now = Instant.EPOCH
        val clock =
            object : Clock {
                override fun now() = now
            }
        val call =
            ExecutableToolCall(
                "js",
                "code_javascript_run",
                "1",
                buildJsonObject { put("access", "native") },
                ExecutionTargetType.LOCAL_QUICKJS,
                now.plusMillis(deadlineMillis),
                object : CancelSignal {
                    override fun isCancelled() =
                        alreadyCancelled || (entered.count == 0L).also { if (it) stopObserved.countDown() }
                },
            )
        val workers = Executors.newSingleThreadExecutor()
        val callers = Executors.newSingleThreadExecutor()
        return try {
            callers
                .submit<ToolExecutorResult?> {
                    ToolDeadlineRunner(
                        clock,
                        workers,
                    ).executeWithinDeadline(gate.guard(gate.nativeExecutor(executor)), call)
                }.get(8, TimeUnit.SECONDS)
        } finally {
            workers.shutdownNow()
            callers.shutdownNow()
            assertTrue(workers.awaitTermination(5, TimeUnit.SECONDS))
            assertTrue(callers.awaitTermination(5, TimeUnit.SECONDS))
        }
    }

    @Suppress("SwallowedException") // Deliberately emulate native IO that ignores interrupt until it actually exits.
    @Test
    fun cancellationCannotFreeAnExecutorThatHasNotExited() {
        val store =
            object : ExecutionOwnership.Store {
                override fun owners(): Set<ExecutionOwnership.Owner> = emptySet()

                override fun update(
                    expected: Set<ExecutionOwnership.Owner>,
                    replacement: Set<ExecutionOwnership.Owner>,
                ): Boolean = error("ordinary execution must not persist a detached owner")
            }
        val gate = ExecutionOwnership(store)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val cancelled = AtomicBoolean(false)
        val executor =
            object : ToolExecutor {
                override fun execute(call: ExecutableToolCall): ToolExecutorResult {
                    entered.countDown()
                    while (release.count != 0L) {
                        try {
                            release.await()
                        } catch (_: InterruptedException) {
                            // Still executing: cancellation is a request, not an exit proof.
                        }
                    }
                    return ToolExecutorResult.Completed(buildJsonObject {})
                }
            }
        val workers = Executors.newSingleThreadExecutor()
        val callers = Executors.newSingleThreadExecutor()
        val now = Instant.parse("2026-09-18T00:00:00Z")
        val clock =
            object : Clock {
                override fun now(): Instant = now
            }
        val call =
            ExecutableToolCall(
                "call",
                "write",
                "1",
                buildJsonObject {},
                ExecutionTargetType.LOCAL_PROOT,
                now.plusSeconds(30),
                object : CancelSignal {
                    override fun isCancelled() = cancelled.get()
                },
            )
        try {
            val outcome =
                callers.submit<ToolExecutorResult?> {
                    ToolDeadlineRunner(clock, workers).executeWithinDeadline(gate.guard(executor), call)
                }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            cancelled.set(true)
            assertEquals(ToolExecutorResult.Cancelled, outcome.get(5, TimeUnit.SECONDS))
            requireNotNull(gate.acquire("next-write")).close()
            requireNotNull(gate.acquire("next-read")).close()
        } finally {
            release.countDown()
            workers.shutdown()
            callers.shutdown()
            assertTrue(workers.awaitTermination(5, TimeUnit.SECONDS))
            assertTrue(callers.awaitTermination(5, TimeUnit.SECONDS))
        }
        requireNotNull(gate.acquire("after-real-exit")).close()
    }

    @Suppress("SwallowedException") // Deliberately emulate native IO that ignores interrupt until it actually exits.
    @Test
    fun timeoutCannotFreeAnExecutorThatHasNotExited() {
        val store =
            object : ExecutionOwnership.Store {
                override fun owners(): Set<ExecutionOwnership.Owner> = emptySet()

                override fun update(
                    expected: Set<ExecutionOwnership.Owner>,
                    replacement: Set<ExecutionOwnership.Owner>,
                ): Boolean = error("ordinary execution must not persist a detached owner")
            }
        val gate = ExecutionOwnership(store)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val executor =
            object : ToolExecutor {
                override fun execute(call: ExecutableToolCall): ToolExecutorResult {
                    entered.countDown()
                    while (release.count != 0L) {
                        try {
                            release.await()
                        } catch (_: InterruptedException) {
                            // Still executing: deadline expiry is not executor-exit proof.
                        }
                    }
                    return ToolExecutorResult.Completed(buildJsonObject {})
                }
            }
        val workers = Executors.newSingleThreadExecutor()
        val callers = Executors.newSingleThreadExecutor()
        val now = Instant.parse("2026-09-18T00:00:00Z")
        val clock =
            object : Clock {
                override fun now(): Instant = now
            }
        val call =
            ExecutableToolCall(
                "call-timeout",
                "write",
                "1",
                buildJsonObject {},
                ExecutionTargetType.LOCAL_PROOT,
                now.plusMillis(150),
                NoCancellation,
            )
        try {
            val outcome =
                callers.submit<ToolExecutorResult?> {
                    ToolDeadlineRunner(clock, workers).executeWithinDeadline(gate.guard(executor), call)
                }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            assertEquals(ToolExecutorResult.TimedOut, outcome.get(5, TimeUnit.SECONDS))
            requireNotNull(gate.acquire("next-write-after-timeout")).close()
            requireNotNull(gate.acquire("next-read-after-timeout")).close()
        } finally {
            release.countDown()
            workers.shutdown()
            callers.shutdown()
            assertTrue(workers.awaitTermination(5, TimeUnit.SECONDS))
            assertTrue(callers.awaitTermination(5, TimeUnit.SECONDS))
        }
        requireNotNull(gate.acquire("after-timeout-executor-exit")).close()
    }
}
