package com.hilex.tools.framework

import com.hilex.core.model.AgentMode
import com.hilex.core.model.CancelSignal
import com.hilex.core.model.Capability
import com.hilex.core.model.Clock
import com.hilex.core.model.DispatchOutcomeCode
import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.NoCancellation
import com.hilex.core.model.OperationEffect
import com.hilex.core.model.OperationRule
import com.hilex.core.model.SafetyProfile
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.model.ToolAvailabilityStates
import com.hilex.core.model.ToolDispatchOutcome
import com.hilex.core.model.ToolName
import com.hilex.core.model.ToolOperationClass
import com.hilex.core.model.ToolVersion
import com.hilex.core.policy.ApprovalProof
import com.hilex.core.policy.CapabilityCenter
import com.hilex.core.policy.CapabilityGrant
import com.hilex.core.policy.CapabilityResolver
import com.hilex.core.policy.DataOrigin
import com.hilex.core.policy.GrantState
import com.hilex.core.policy.OperationFootprint
import com.hilex.core.policy.PolicyEngine
import com.hilex.core.policy.SessionPermissionConfig
import com.hilex.core.policy.SessionPermissionSource
import com.hilex.core.policy.ToolAvailabilitySource
import com.hilex.tools.framework.ToolScheduler.BatchSettlement
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.Instant
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.seconds

/**
 * HXA-037 acceptance (verification-matrix row `:tools:framework:test`): the deterministic
 * Tool Scheduler — bounded platform-decided parallelism from EffectFootprints, the
 * engine-scoped coordination, overlapping reads/writes, queue-order fairness,
 * the call-sequence back-fill barrier (results in original order, completion out of
 * order), the resource gate (lower-only), cancellation (an unstarted call ends in the
 * durable CANCELLED_BEFORE_START; one failing item never cancels the others) and the
 * queuedAt/attemptId durable-audit fields.
 */
class ToolSchedulerTest {
    private lateinit var clock: FakeClock
    private lateinit var registry: ToolRegistry

    private lateinit var broker: ScriptedBroker
    private lateinit var sink: RecordingSink
    private lateinit var dispatcher: ToolDispatcher
    private val usableCaps = mutableSetOf<Capability>()

    @Before
    fun setUp() {
        clock = FakeClock(Instant.parse("2026-01-01T00:00:00Z"))
        registry = ToolRegistry()

        val center = CapabilityCenter(RecordingResolver(usableCaps, clock))
        broker = ScriptedBroker()
        sink = RecordingSink()
        dispatcher = ToolDispatcher(clock, registry, center, PolicyEngine(clock), broker, sink)
    }

    /** An executor that holds its slot for [holdMillis] and returns the fixed payload. */
    private class TimingExecutor(
        private val holdMillis: Long,
        private val payload: JsonObject,
        private val inFlight: AtomicInteger,
        private val maxSeen: AtomicInteger,
    ) : ToolExecutor {
        override fun execute(call: ExecutableToolCall): ToolExecutorResult {
            val now = inFlight.incrementAndGet()
            maxSeen.accumulateAndGet(now, Math::max)
            Thread.sleep(holdMillis)
            inFlight.decrementAndGet()
            return ToolExecutorResult.Completed(payload)
        }
    }

    private fun json(raw: String): JsonObject = Json.parseToJsonElement(raw).jsonObject

    private fun register(
        name: String,
        operationClass: ToolOperationClass,
        executor: ToolExecutor,
    ) {
        val d =
            ToolDescriptor(
                name = ToolName(name),
                version = ToolVersion(1),
                description = "test tool",
                inputSchema = json("""{"type":"object"}"""),
                outputSchema = json("""{"type":"object"}"""),
                operationClass = operationClass,
                timeout = 30.seconds,
                maxOutputBytes = 1024L,
                requiredCapabilities = emptySet(),
                idempotency = Idempotency.IDEMPOTENT,
                executionTarget = ExecutionTargetType.LOCAL_ANDROID,
                origin = ToolOrigin.BuiltInOrigin,
            )

        registry.register(d, executor)
    }

    private fun call(
        id: String,
        name: String,
        target: ExecutionTargetType = ExecutionTargetType.LOCAL_ANDROID,
        cancel: CancelSignal = NoCancellation,
    ) = ToolDispatchRequest(
        toolCallId = id,
        turnId = "turn-1",
        sessionId = "session-1",
        toolName = ToolName(name),
        toolVersion = ToolVersion(1),
        args = json("{}"),
        mode = AgentMode.ACT,
        profile = SafetyProfile.STANDARD,
        executionTarget = target,
        dataOrigin = DataOrigin.WORKSPACE,
        scope = null,
        uiToken = "ui:t",
        cancel = cancel,
    )

    // ------------------------------------------------------------------ back-fill barrier

    @Test fun hostContinuationRetainsParentWhileSoftGateStillBlocksUnrelatedRoots() {
        lateinit var scheduler: ToolScheduler
        val childFinished = CountDownLatch(1)
        val releaseParent = CountDownLatch(1)
        val unrelated = AtomicInteger()
        register(
            "r_child",
            ToolOperationClass.READ_ONLY,
            TimingExecutor(0, json("{}"), AtomicInteger(), AtomicInteger()),
        )
        register(
            "r_other",
            ToolOperationClass.READ_ONLY,
            object : ToolExecutor {
                override fun execute(call: ExecutableToolCall): ToolExecutorResult {
                    unrelated.incrementAndGet()
                    return ToolExecutorResult.Completed(json("{}"))
                }
            },
        )
        register(
            "r_parent",
            ToolOperationClass.READ_ONLY,
            object : ToolExecutor {
                override fun execute(call: ExecutableToolCall): ToolExecutorResult {
                    val child =
                        scheduler.scheduleBatch(
                            listOf(this@ToolSchedulerTest.call("child", "r_child")),
                            call.toolCallId,
                        )
                    val settlement = child.settlements.single() as BatchSettlement.Outcome
                    assertTrue(settlement.outcome is ToolDispatchOutcome.Succeeded)
                    childFinished.countDown()
                    check(releaseParent.await(5, TimeUnit.SECONDS))
                    return ToolExecutorResult.Completed(json("{}"))
                }
            },
        )
        scheduler = ToolScheduler(clock, dispatcher, registry, maxConcurrency = 4, resourceGate = { 1 })
        val parent = CompletableFuture.supplyAsync { scheduler.scheduleBatch(listOf(call("parent", "r_parent"))) }
        try {
            assertTrue(childFinished.await(5, TimeUnit.SECONDS))
            val other = CompletableFuture.supplyAsync { scheduler.scheduleBatch(listOf(call("other", "r_other"))) }
            Thread.sleep(100)
            assertEquals(0, unrelated.get())
            releaseParent.countDown()
            val parentSlot = parent.get(5, TimeUnit.SECONDS).settlements.single() as BatchSettlement.Outcome
            assertTrue(parentSlot.outcome is ToolDispatchOutcome.Succeeded)
            val otherSlot = other.get(5, TimeUnit.SECONDS).settlements.single() as BatchSettlement.Outcome
            assertTrue(otherSlot.outcome is ToolDispatchOutcome.Succeeded)
        } finally {
            releaseParent.countDown()
        }
    }

    @Test fun saturatedContinuationCancellationSettlesWithoutRunningOrReleasingAnyParent() {
        val started = CountDownLatch(4)
        val release = CountDownLatch(1)
        val active = AtomicInteger()
        val childEffects = AtomicInteger()
        register(
            "r_held",
            ToolOperationClass.READ_ONLY,
            object : ToolExecutor {
                override fun execute(call: ExecutableToolCall): ToolExecutorResult {
                    active.incrementAndGet()
                    started.countDown()
                    check(release.await(5, TimeUnit.SECONDS))
                    active.decrementAndGet()
                    return ToolExecutorResult.Completed(json("{}"))
                }
            },
        )
        register(
            "r_child",
            ToolOperationClass.READ_ONLY,
            object : ToolExecutor {
                override fun execute(call: ExecutableToolCall): ToolExecutorResult {
                    childEffects.incrementAndGet()
                    return ToolExecutorResult.Completed(json("{}"))
                }
            },
        )
        val scheduler = ToolScheduler(clock, dispatcher, registry, maxConcurrency = 4, resourceGate = { 4 })
        val parents =
            CompletableFuture.supplyAsync {
                scheduler.scheduleBatch((1..4).map { call("held-$it", "r_held") })
            }
        val cancelled =
            java.util.concurrent.atomic
                .AtomicBoolean()
        try {
            assertTrue(started.await(5, TimeUnit.SECONDS))
            val child =
                CompletableFuture.supplyAsync {
                    scheduler.scheduleBatch(
                        listOf(
                            call(
                                "child",
                                "r_child",
                                cancel =
                                    object : CancelSignal {
                                        override fun isCancelled() = cancelled.get()
                                    },
                            ),
                        ),
                        "held-1",
                    )
                }
            cancelled.set(true)
            val childSlot = child.get(3, TimeUnit.SECONDS).settlements.single() as BatchSettlement.Outcome
            assertEquals(ToolDispatchOutcome.Cancelled, childSlot.outcome)
            assertEquals(4, active.get())
            assertEquals(0, childEffects.get())
        } finally {
            release.countDown()
            parents.get(5, TimeUnit.SECONDS)
        }
    }

    @Test
    fun resultsComeBackInCallOrderEvenWhenCompletionIsOutOfOrder() {
        // Hold call-1 until both later calls have recorded settlement, independent
        // of host load or thread start order. Its returned result must still be first.
        val laterCallsSettled = CountDownLatch(2)
        register(
            "r_slow",
            ToolOperationClass.READ_ONLY,
            object : ToolExecutor {
                override fun execute(call: ExecutableToolCall): ToolExecutorResult {
                    assertTrue("later calls must settle", laterCallsSettled.await(10, TimeUnit.SECONDS))
                    return ToolExecutorResult.Completed(json("""{"i":1}"""))
                }
            },
        )
        register(
            "r_fast1",
            ToolOperationClass.READ_ONLY,
            TimingExecutor(0, json("""{"i":2}"""), AtomicInteger(), AtomicInteger()),
        )
        register(
            "r_fast2",
            ToolOperationClass.READ_ONLY,
            TimingExecutor(0, json("""{"i":3}"""), AtomicInteger(), AtomicInteger()),
        )
        val scheduler = ToolScheduler(clock, dispatcher, registry)
        val calls = listOf(call("call-1", "r_slow"), call("call-2", "r_fast1"), call("call-3", "r_fast2"))
        val batch =
            scheduler.scheduleBatch(calls) { index, _ ->
                if (index > 0) laterCallsSettled.countDown()
            }
        assertNull(batch.firstError)
        assertEquals(
            "results must come back in CALL sequence",
            listOf("""{"i":1}""", """{"i":2}""", """{"i":3}"""),
            batch.settlements.map {
                val outcome = (it as BatchSettlement.Outcome).outcome as ToolDispatchOutcome.Succeeded
                outcome.result.payload
            },
        )
        // The completion order was NOT the call order (proves the barrier re-ordered):
        val completedOrder = sink.events.map { it.correlationId }
        assertEquals(3, completedOrder.size)
        assertEquals(setOf("call-2", "call-3"), completedOrder.take(2).toSet())
        assertEquals("call-1", completedOrder.last())
    }

    // ------------------------------------------------------------------ concurrency rules

    @Test
    fun nonConflictingReadOnlyCallsOverlapAndTheCapBoundsThem() {
        val inFlight = AtomicInteger()
        val maxSeen = AtomicInteger()
        register("r_a", ToolOperationClass.READ_ONLY, TimingExecutor(120, json("{}"), inFlight, maxSeen))
        register("r_b", ToolOperationClass.READ_ONLY, TimingExecutor(120, json("{}"), inFlight, maxSeen))
        register("r_c", ToolOperationClass.READ_ONLY, TimingExecutor(120, json("{}"), inFlight, maxSeen))
        val scheduler = ToolScheduler(clock, dispatcher, registry)
        val batch =
            scheduler.scheduleBatch(
                listOf(call("call-a", "r_a"), call("call-b", "r_b"), call("call-c", "r_c")),
            )
        assertNull(batch.firstError)
        val successes =
            batch.settlements.count { it is BatchSettlement.Outcome && it.outcome is ToolDispatchOutcome.Succeeded }
        assertEquals(3, successes)
        // Default total concurrency is 2: exactly two overlap, the third waits.
        assertEquals("cap 2 must be honored", 2, maxSeen.get())
    }

    @Test
    fun sharedUserResourceKeysDoNotSerializeReadOnlyCalls() {
        val inFlight = AtomicInteger()
        val maxSeen = AtomicInteger()
        register("r_f1", ToolOperationClass.READ_ONLY, TimingExecutor(60, json("{}"), inFlight, maxSeen))
        register("r_f2", ToolOperationClass.READ_ONLY, TimingExecutor(60, json("{}"), inFlight, maxSeen))
        val extractor = ResourceKeyExtractor { _, _ -> setOf("file:a.txt") }
        val scheduler = ToolScheduler(clock, dispatcher, registry, resourceKeyExtractor = extractor)
        val batch = scheduler.scheduleBatch(listOf(call("call-1", "r_f1"), call("call-2", "r_f2")))
        assertNull(batch.firstError)
        assertEquals("user-file conflict is not a harness result lock", 2, maxSeen.get())
    }

    @Test
    fun writesOverlapWithinCapacityWithoutChangingAuthorization() {
        val inFlight = AtomicInteger()
        val maxSeen = AtomicInteger()
        // One read + two writes: the writes are exclusive (first version: full barrier).
        register("r_x", ToolOperationClass.READ_ONLY, TimingExecutor(50, json("{}"), inFlight, maxSeen))
        register(
            "w_y",
            ToolOperationClass.LOCAL_MUTATION,
            TimingExecutor(50, json("{}"), inFlight, maxSeen),
        )
        register(
            "w_z",
            ToolOperationClass.LOCAL_MUTATION,
            TimingExecutor(50, json("{}"), inFlight, maxSeen),
        )
        broker.script(
            ApprovalAcquisition.Approved(ApprovalProof("call-w1", "1".repeat(64))),
            ApprovalAcquisition.Approved(ApprovalProof("call-w2", "2".repeat(64))),
        )
        val scheduler = ToolScheduler(clock, dispatcher, registry, maxConcurrency = 2)
        val batch =
            scheduler.scheduleBatch(
                listOf(call("call-r", "r_x"), call("call-w1", "w_y"), call("call-w2", "w_z")),
            )
        assertNull(batch.firstError)
        assertEquals("writes may overlap within physical capacity", 2, maxSeen.get())
    }

    @Test
    fun anApprovalCoversExactlyOneCallInABatch() {
        // HXA-200 Gap 4 (proof reuse is scoped to the EXACT call): two identical high-risk
        // calls in one batch (same tool, same arguments, different toolCallIds) each get
        // their OWN card — the approval of the first never covers the second, because the
        // toolCallId is part of the binding hash.
        val inFlight = AtomicInteger()
        val maxSeen = AtomicInteger()
        register(
            "b_a",
            ToolOperationClass.LOCAL_MUTATION,
            TimingExecutor(30, json("{}"), inFlight, maxSeen),
        )
        broker.script(
            ApprovalAcquisition.Approved(ApprovalProof("call-b1", "1".repeat(64))),
            ApprovalAcquisition.Approved(ApprovalProof("call-b2", "2".repeat(64))),
        )
        val scheduler = ToolScheduler(clock, dispatcher, registry, maxConcurrency = 2)
        val batch = scheduler.scheduleBatch(listOf(call("call-b1", "b_a"), call("call-b2", "b_a")))
        assertEquals(2, batch.settlements.size)
        assertTrue(
            batch.settlements.all {
                it is BatchSettlement.Outcome && it.outcome is ToolDispatchOutcome.Succeeded
            },
        )
        // Two cards, with DIFFERENT binding hashes despite identical tool + args.
        assertEquals(2, broker.acquireCalls.size)
        assertEquals(setOf("call-b1", "call-b2"), broker.acquireCalls.map { it.binding.toolCallId }.toSet())
        assertNotEquals(
            "identical tool + args in one batch are still distinct bindings",
            broker.acquireCalls[0].binding.hash,
            broker.acquireCalls[1].binding.hash,
        )
        // Each proof is spent on its own call: two distinct proofs, never one proof twice,
        // and no refund/re-mint ever happened (nothing failed).
        assertEquals(2, broker.consumeCalls.size)
        assertEquals(
            2,
            broker.consumeCalls
                .map { it.approvalId }
                .toSet()
                .size,
        )
    }

    @Test
    fun failedBatchActionSpendsOneProofAndSettlesWithoutReplay() {
        val attempts = AtomicInteger()
        register(
            "b_once",
            ToolOperationClass.LOCAL_MUTATION,
            object : ToolExecutor {
                override fun execute(c: ExecutableToolCall): ToolExecutorResult {
                    attempts.incrementAndGet()
                    return ToolExecutorResult.Failed("temporary failure", sideEffectFree = true)
                }
            },
        )
        broker.script(ApprovalAcquisition.Approved(ApprovalProof("call-once", "3".repeat(64))))
        val scheduler = ToolScheduler(clock, dispatcher, registry, maxConcurrency = 2)
        val batch = scheduler.scheduleBatch(listOf(call("call-once", "b_once")))
        val settled = batch.settlements.single() as BatchSettlement.Outcome
        assertTrue(settled.outcome is ToolDispatchOutcome.ExecutionFailed)
        assertEquals(1, attempts.get())
        assertEquals(1, broker.acquireCalls.size)
        assertEquals(1, broker.consumeCalls.size)
        assertEquals(1, sink.events.size)
    }

    @Test
    fun isolatedQuickJsCallsOverlapWithinCapacity() {
        val inFlight = AtomicInteger()
        val maxSeen = AtomicInteger()
        register("js_a", ToolOperationClass.READ_ONLY, TimingExecutor(60, json("{}"), inFlight, maxSeen))
        register("js_b", ToolOperationClass.READ_ONLY, TimingExecutor(60, json("{}"), inFlight, maxSeen))
        val scheduler = ToolScheduler(clock, dispatcher, registry, maxConcurrency = 2)
        val batch =
            scheduler.scheduleBatch(
                listOf(
                    call("call-1", "js_a", ExecutionTargetType.LOCAL_QUICKJS),
                    call("call-2", "js_b", ExecutionTargetType.LOCAL_QUICKJS),
                ),
            )
        assertNull(batch.firstError)
        assertEquals("isolated instances must not share a global lane", 2, maxSeen.get())
    }

    // ------------------------------------------------------------------ budget / gate / fairness

    @Test
    fun maxConcurrencyAboveTheHardCapIsRejected() {
        register(
            "r_a",
            ToolOperationClass.READ_ONLY,
            TimingExecutor(1, json("{}"), AtomicInteger(), AtomicInteger()),
        )
        assertThrows(IllegalArgumentException::class.java) {
            ToolScheduler(clock, dispatcher, registry, maxConcurrency = 5)
        }
        ToolScheduler(clock, dispatcher, registry, maxConcurrency = 4)
    }

    @Test
    fun resourceGateOnlyLowersAndNeverRaises() {
        val inFlight = AtomicInteger()
        val maxSeen = AtomicInteger()
        register("g_a", ToolOperationClass.READ_ONLY, TimingExecutor(60, json("{}"), inFlight, maxSeen))
        register("g_b", ToolOperationClass.READ_ONLY, TimingExecutor(60, json("{}"), inFlight, maxSeen))
        // Gate 1 with cap 2: effective 1 (the gate lowers).
        var gate = 1
        val lowering = ToolScheduler(clock, dispatcher, registry, maxConcurrency = 2, resourceGate = { gate })
        val batch = lowering.scheduleBatch(listOf(call("call-1", "g_a"), call("call-2", "g_b")))
        assertNull(batch.firstError)
        assertEquals("gate 1 must serialize", 1, maxSeen.get())
        // Gate 4 with cap 1: effective 1 (the gate can never raise).
        maxSeen.set(0)
        gate = 4
        val capped = ToolScheduler(clock, dispatcher, registry, maxConcurrency = 1, resourceGate = { gate })
        capped.scheduleBatch(listOf(call("call-1", "g_a"), call("call-2", "g_b")))
        assertEquals("gate must never raise the cap", 1, maxSeen.get())
    }

    @Test
    fun admissionFollowsQueueOrder() {
        // Slots = 1: while call-1 holds the slot, the queue must admit call-2 before
        // call-3 (FIFO admission, no re-queueing).
        val starts = mutableListOf<String>()
        val recording =
            object : ToolExecutor {
                override fun execute(call: ExecutableToolCall): ToolExecutorResult {
                    synchronized(starts) { starts += call.toolCallId }
                    Thread.sleep(40)
                    return ToolExecutorResult.Completed(json("{}"))
                }
            }
        register("q_a", ToolOperationClass.READ_ONLY, recording)
        register("q_b", ToolOperationClass.READ_ONLY, recording)
        register("q_c", ToolOperationClass.READ_ONLY, recording)
        val scheduler = ToolScheduler(clock, dispatcher, registry, maxConcurrency = 1)
        val batch =
            scheduler.scheduleBatch(
                listOf(call("call-1", "q_a"), call("call-2", "q_b"), call("call-3", "q_c")),
            )
        assertNull(batch.firstError)
        assertEquals(listOf("call-1", "call-2", "call-3"), starts)
    }

    // ------------------------------------------------------------------ cancellation / independence

    @Test
    fun cancelledUnstartedCallEndsInDurableAbortedBeforeStart() {
        val gate = CountDownLatch(1)
        register(
            "c_slow",
            ToolOperationClass.READ_ONLY,
            object : ToolExecutor {
                override fun execute(call: ExecutableToolCall): ToolExecutorResult {
                    gate.countDown()
                    Thread.sleep(120)
                    return ToolExecutorResult.Completed(json("{}"))
                }
            },
        )
        register(
            "c_fast",
            ToolOperationClass.READ_ONLY,
            TimingExecutor(1, json("{}"), AtomicInteger(), AtomicInteger()),
        )
        val cancel = ManualCancel()
        // call-2 is queued behind call-1 (concurrency 1) and cancelled before it starts.
        val scheduler = ToolScheduler(clock, dispatcher, registry, maxConcurrency = 1)
        val calls =
            listOf(
                call("call-1", "c_slow"),
                call("call-2", "c_fast", cancel = cancel),
            )
        val batchFuture =
            CompletableFuture.supplyAsync {
                scheduler.scheduleBatch(calls)
            }
        // Wait until the SLOW call has actually started, then cancel the turn while the
        // queued call has not started yet.
        assertTrue("the slow call must start", gate.await(5, TimeUnit.SECONDS))
        cancel.cancelled = true
        val batch = batchFuture.join()
        assertNull(batch.firstError)
        assertTrue((batch.settlements[0] as BatchSettlement.Outcome).outcome is ToolDispatchOutcome.Succeeded)
        assertTrue(
            "the queued cancelled call must be durably CANCELLED",
            (batch.settlements[1] as BatchSettlement.Outcome).outcome is ToolDispatchOutcome.Cancelled,
        )
        // The durable audit (doc 11: CANCELLED_BEFORE_START): the unstarted call's row is
        // CANCELLED_BEFORE_START with its queuedAt stamp and the attempt metadata.
        val aborted = sink.events.first { it.correlationId == "call-2" }
        assertEquals(DispatchOutcomeCode.CANCELLED_BEFORE_START, aborted.code)
        assertEquals(1, aborted.attemptId)
        assertTrue(
            "queuedAt must be stamped and precede startedAt",
            aborted.queuedAt != null && aborted.startedAt >= aborted.queuedAt,
        )
        // The started call's audit carries the same queue/attempt metadata.
        val ran = sink.events.first { it.correlationId == "call-1" }
        assertEquals(DispatchOutcomeCode.SUCCESS, ran.code)
        assertEquals(1, ran.attemptId)
        assertEquals("startedAt must follow queuedAt", true, ran.queuedAt != null && ran.startedAt >= ran.queuedAt)
    }

    // ----------------- HXA-209 B4: the session config flips while a call is queued
    //
    // The dispatcher re-resolves the session permission config LIVE at dispatch start
    // (never at enqueue), so a flip that lands while the call sits in the queue is
    // honored at the moment the call starts (ADR section 2: the same ONE resolver).

    @Test
    fun aDenyConfigFlippedWhileQueuedBlocksTheCallWithoutACard() {
        val gate = CountDownLatch(1)
        register(
            "q_slow",
            ToolOperationClass.LOCAL_MUTATION,
            object : ToolExecutor {
                override fun execute(call: ExecutableToolCall): ToolExecutorResult {
                    gate.countDown()
                    Thread.sleep(150)
                    return ToolExecutorResult.Completed(json("{}"))
                }
            },
        )
        register(
            "q_victim",
            ToolOperationClass.READ_ONLY,
            TimingExecutor(1, json("{}"), AtomicInteger(), AtomicInteger()),
        )
        val source = FlipConfigSource(SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS))
        val scheduler =
            ToolScheduler(
                clock,
                dispatcherWithSessionSource(source),
                registry,
                maxConcurrency = 1,
            )
        val batchFuture =
            CompletableFuture.supplyAsync {
                scheduler.scheduleBatch(listOf(call("call-1", "q_slow"), call("call-2", "q_victim")))
            }
        // The victim is provably still in the queue (concurrency 1, the barrier holds
        // the only slot); flip its session mode FULL_ACCESS -> a DENY on its effect now.
        assertTrue("the barrier call must start", gate.await(5, TimeUnit.SECONDS))
        source.config =
            SessionPermissionConfig.custom(
                mapOf(OperationEffect.FILE_MUTATION_EXTERNAL to OperationRule.DENY),
            )
        val batch = batchFuture.join()
        assertNull(batch.firstError)
        assertTrue((batch.settlements[0] as BatchSettlement.Outcome).outcome is ToolDispatchOutcome.Succeeded)
        val denied = (batch.settlements[1] as BatchSettlement.Outcome).outcome as? ToolDispatchOutcome.Denied
        assertNotNull("a DENY flipped while queued must block the call at start", denied)
        assertEquals(DispatchOutcomeCode.OPERATION_DENIED, denied!!.code)
        assertEquals("the flipped DENY stops the call before any card", 0, broker.acquireCalls.size)
        assertEquals(0, broker.consumeCalls.size)
        val row = sink.events.first { it.correlationId == "call-2" }
        assertEquals(DispatchOutcomeCode.OPERATION_DENIED, row.code)
        assertEquals(DecisionSource.USER, row.decisionSource)
        assertNull(row.executionStartedAt)
        assertTrue("the queue stamp must survive the flip", row.queuedAt != null && row.startedAt >= row.queuedAt)
    }

    @Test
    fun anAskConfigFlippedWhileQueuedPresentsACardAtDispatchStart() {
        val gate = CountDownLatch(1)
        register(
            "q_slow",
            ToolOperationClass.LOCAL_MUTATION,
            object : ToolExecutor {
                override fun execute(call: ExecutableToolCall): ToolExecutorResult {
                    gate.countDown()
                    Thread.sleep(150)
                    return ToolExecutorResult.Completed(json("{}"))
                }
            },
        )
        register(
            "q_victim",
            ToolOperationClass.READ_ONLY,
            TimingExecutor(1, json("{}"), AtomicInteger(), AtomicInteger()),
        )
        val source = FlipConfigSource(SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS))
        broker.script(ApprovalAcquisition.Approved(ApprovalProof("call-2", "2".repeat(64))))
        val scheduler =
            ToolScheduler(
                clock,
                dispatcherWithSessionSource(source),
                registry,
                maxConcurrency = 1,
            )
        val batchFuture =
            CompletableFuture.supplyAsync {
                scheduler.scheduleBatch(listOf(call("call-1", "q_slow"), call("call-2", "q_victim")))
            }
        // Policy alone would run the victim card-free; the flip FULL_ACCESS -> WORKSPACE
        // while it is queued must force exactly one card when it starts.
        assertTrue("the barrier call must start", gate.await(5, TimeUnit.SECONDS))
        source.config = SessionPermissionConfig.of(SessionPermissionMode.WORKSPACE_TRUSTED)
        val batch = batchFuture.join()
        assertNull(batch.firstError)
        assertTrue((batch.settlements[0] as BatchSettlement.Outcome).outcome is ToolDispatchOutcome.Succeeded)
        assertTrue((batch.settlements[1] as BatchSettlement.Outcome).outcome is ToolDispatchOutcome.Succeeded)
        assertEquals("the flipped ASK forces exactly one card at start", 1, broker.acquireCalls.size)
        assertEquals(1, broker.consumeCalls.size)
        val row = sink.events.first { it.correlationId == "call-2" }
        assertEquals(DispatchOutcomeCode.SUCCESS, row.code)
        assertEquals(DecisionSource.USER, row.decisionSource)
    }

    @Test
    fun oneFailingItemNeverCancelsTheOthers() {
        register(
            "f_bad",
            ToolOperationClass.READ_ONLY,
            object : ToolExecutor {
                override fun execute(call: ExecutableToolCall): ToolExecutorResult = ToolExecutorResult.Failed("boom")
            },
        )
        register(
            "f_ok",
            ToolOperationClass.READ_ONLY,
            TimingExecutor(60, json("{}"), AtomicInteger(), AtomicInteger()),
        )
        val scheduler = ToolScheduler(clock, dispatcher, registry)
        val batch =
            scheduler.scheduleBatch(
                listOf(call("call-1", "f_bad"), call("call-2", "f_ok")),
            )
        assertNull("a tool failure is a settled outcome, not a batch error", batch.firstError)
        assertTrue((batch.settlements[0] as BatchSettlement.Outcome).outcome is ToolDispatchOutcome.ExecutionFailed)
        assertTrue((batch.settlements[1] as BatchSettlement.Outcome).outcome is ToolDispatchOutcome.Succeeded)
    }

    @Test
    fun dispatcherControlFlowSurfacesAsBatchErrorWithSettledOutcomes() {
        // A turn stop during the approval wait: the dispatcher throws the control flow;
        // the scheduler must surface it as [ToolScheduler.BatchResult.firstError] while still
        // returning the settled outcomes of the independent calls.
        register(
            "t_a",
            ToolOperationClass.READ_ONLY,
            TimingExecutor(1, json("{}"), AtomicInteger(), AtomicInteger()),
        )
        register(
            "t_b",
            ToolOperationClass.LOCAL_MUTATION,
            TimingExecutor(1, json("{}"), AtomicInteger(), AtomicInteger()),
        )

        class ThrowingBroker : ApprovalBroker {
            override fun acquire(request: ApprovalRequest): ApprovalAcquisition = throw TurnStopForTest("stop")

            override fun consume(proof: ApprovalProof) {
                Unit
            }
        }
        val throwingDispatcher =
            ToolDispatcher(
                clock,
                registry,
                CapabilityCenter(RecordingResolver(usableCaps, clock)),
                PolicyEngine(clock),
                ThrowingBroker(),
                sink,
            )
        val scheduler = ToolScheduler(clock, throwingDispatcher, registry)
        val batch =
            scheduler.scheduleBatch(
                listOf(call("call-a", "t_a"), call("call-b", "t_b")),
            )
        assertTrue(batch.firstError is TurnStopForTest)
        // The independent read still settled SUCCEEDED; the aborted slot is null.
        assertTrue((batch.settlements[0] as BatchSettlement.Outcome).outcome is ToolDispatchOutcome.Succeeded)
        assertTrue((batch.settlements[1] as BatchSettlement.Thrown).cause is TurnStopForTest)
    }

    @Test
    fun localCancellationSettlesInOrderOnEitherSideOfExecutorEntry() {
        val exits = AtomicInteger()
        register(
            "r_cancel",
            ToolOperationClass.READ_ONLY,
            object : ToolExecutor {
                override fun execute(call: ExecutableToolCall): ToolExecutorResult {
                    try {
                        throw CancellationException("executor cancelled")
                    } finally {
                        exits.incrementAndGet()
                    }
                }
            },
        )
        register("r_ok", ToolOperationClass.READ_ONLY, TimingExecutor(0, json("{}"), AtomicInteger(), AtomicInteger()))
        val before = call("before", "r_cancel").copy(onExecutionStarting = { throw CancellationException("local") })
        val calls = listOf(before, call("after", "r_cancel"), call("ok", "r_ok"))
        val batch = ToolScheduler(clock, dispatcher, registry).scheduleBatch(calls)

        assertEquals(ToolDispatchOutcome.Cancelled, batch.settlements[0].outcome)
        val after = batch.settlements[1].outcome as ToolDispatchOutcome.ExecutionFailed
        assertEquals(DispatchOutcomeCode.CANCELLED_AFTER_START, after.code)
        assertTrue(after.requiresReview)
        assertFalse(after.sideEffectFree)
        assertTrue(batch.settlements[2].outcome is ToolDispatchOutcome.Succeeded)
        assertEquals(1, exits.get())
        val beforeAudit = sink.events.single { it.correlationId == "before" }
        assertNull(beforeAudit.executionStartedAt)
        assertEquals(DispatchOutcomeCode.CANCELLED_BEFORE_START, beforeAudit.code)
        assertEquals(after.code, sink.events.single { it.correlationId == "after" }.code)
    }

    @Test
    fun undeliverableApprovalNeverStartsExecutorOrRecordsUserDenial() {
        val entries = AtomicInteger()
        register("w_card", ToolOperationClass.LOCAL_MUTATION, TimingExecutor(0, json("{}"), AtomicInteger(), entries))
        broker.script(ApprovalAcquisition.DeliveryFailed, ApprovalAcquisition.Denied)
        val scheduler = ToolScheduler(clock, dispatcher, registry)
        val first = scheduler.scheduleBatch(listOf(call("card", "w_card")))
        val failure = first.settlements.single().outcome as ToolDispatchOutcome.ExecutionFailed
        assertTrue(failure.sideEffectFree)
        assertFalse(failure.requiresReview)
        assertTrue(failure.detail.contains("Approval request delivery failed"))
        val audit = sink.events.single()
        assertNull(audit.executionStartedAt)
        assertEquals(DecisionSource.FRAMEWORK, audit.decisionSource)
        val second = scheduler.scheduleBatch(listOf(call("second", "w_card")))
        val denial = second.settlements.single().outcome as ToolDispatchOutcome.Denied
        assertEquals(DispatchOutcomeCode.APPROVAL_DENIED, denial.code)
        assertEquals(0, entries.get())
        assertTrue(broker.consumeCalls.isEmpty())
    }

    @Test
    fun everyExceptionalSlotKeepsItsOwnCauseInCallOrder() {
        register(
            "t_first",
            ToolOperationClass.LOCAL_MUTATION,
            TimingExecutor(1, json("{}"), AtomicInteger(), AtomicInteger()),
        )
        register(
            "t_second",
            ToolOperationClass.LOCAL_MUTATION,
            TimingExecutor(1, json("{}"), AtomicInteger(), AtomicInteger()),
        )

        class PerCallThrowingBroker : ApprovalBroker {
            override fun acquire(request: ApprovalRequest): ApprovalAcquisition {
                if (request.binding.toolName == "t_first") throw FirstFailure()
                throw SecondFailure()
            }

            override fun consume(proof: ApprovalProof) = Unit
        }
        val throwingDispatcher =
            ToolDispatcher(
                clock,
                registry,
                CapabilityCenter(RecordingResolver(usableCaps, clock)),
                PolicyEngine(clock),
                PerCallThrowingBroker(),
                sink,
            )

        val batch =
            ToolScheduler(clock, throwingDispatcher, registry).scheduleBatch(
                listOf(call("call-first", "t_first"), call("call-second", "t_second")),
            )

        assertTrue((batch.settlements[0] as BatchSettlement.Thrown).cause is FirstFailure)
        assertTrue((batch.settlements[1] as BatchSettlement.Thrown).cause is SecondFailure)
        assertTrue(batch.firstError is FirstFailure)
    }

    @Test
    fun duplicateToolCallIdsFailBeforeAnyDispatch() {
        register(
            "t_read",
            ToolOperationClass.READ_ONLY,
            TimingExecutor(1, json("{}"), AtomicInteger(), AtomicInteger()),
        )
        val scheduler = ToolScheduler(clock, dispatcher, registry)

        assertThrows(IllegalArgumentException::class.java) {
            scheduler.scheduleBatch(listOf(call("same-id", "t_read"), call("same-id", "t_read")))
        }
        assertTrue(sink.events.isEmpty())
    }

    private class TurnStopForTest(
        message: String,
    ) : RuntimeException(message)

    private class FirstFailure : RuntimeException()

    private class SecondFailure : RuntimeException()

    // ------------------------------------------------------------------ cross-batch liveness

    @Test
    fun releaseDuringFailedAdmissionCannotBeLostBeforeWaitSubscription() {
        register(
            "r_wake",
            ToolOperationClass.READ_ONLY,
            TimingExecutor(0, json("{}"), AtomicInteger(), AtomicInteger()),
        )
        var armed = false
        lateinit var scheduler: ToolScheduler
        val release =
            ToolScheduler::class.java.getDeclaredMethod("releaseSlot", String::class.java).apply {
                isAccessible = true
            }
        scheduler =
            ToolScheduler(clock, dispatcher, registry, maxConcurrency = 1, resourceGate = {
                if (armed) {
                    armed = false
                    // Occupancy was evaluated before effectiveConcurrency. Release that slot
                    // now: the admission still fails, precisely before wait subscription.
                    release.invoke(scheduler, "held")
                }
                1
            })
        val claim =
            ToolScheduler::class.java
                .getDeclaredMethod(
                    "tryClaimSlot",
                    String::class.java,
                    EffectFootprint::class.java,
                    String::class.java,
                ).apply { isAccessible = true }
        val footprint =
            EffectFootprint(
                ToolOperationClass.READ_ONLY,
                ExecutionTargetType.LOCAL_ANDROID,
                emptySet(),
                emptySet(),
                emptySet(),
                emptySet(),
            )
        assertEquals(true, claim.invoke(scheduler, "held", footprint, null))
        armed = true
        val result = CompletableFuture<ToolScheduler.BatchResult>()
        val worker =
            batchThread("release-window") {
                result.complete(scheduler.scheduleBatch(listOf(call("wake", "r_wake"))))
            }
        try {
            val resultSlot = result.get(5, TimeUnit.SECONDS).settlements.single() as BatchSettlement.Outcome
            assertTrue(resultSlot.outcome is ToolDispatchOutcome.Succeeded)
        } finally {
            release.invoke(scheduler, "held")
            worker.join(5_000)
        }
    }

    @Test
    fun dependentReadInALaterBatchObservesCompletedWrite() {
        val firstStarted = CountDownLatch(1)
        val releaseFirst = CountDownLatch(1)
        val value = AtomicInteger()
        val observed = AtomicInteger(-1)

        fun executor(body: () -> Unit) =
            object : ToolExecutor {
                override fun execute(call: ExecutableToolCall): ToolExecutorResult {
                    body()
                    return ToolExecutorResult.Completed(json("{}"))
                }
            }
        register(
            "r_before",
            ToolOperationClass.READ_ONLY,
            executor {
                firstStarted.countDown()
                check(releaseFirst.await(5, TimeUnit.SECONDS))
            },
        )
        register("w_change", ToolOperationClass.LOCAL_MUTATION, executor { value.set(42) })
        register("r_after", ToolOperationClass.READ_ONLY, executor { observed.set(value.get()) })
        broker.script(ApprovalAcquisition.Approved(ApprovalProof("write-proof", "1".repeat(64))))
        val scheduler = ToolScheduler(clock, dispatcher, registry, maxConcurrency = 2)
        val result = CompletableFuture<ToolScheduler.BatchResult>()
        val worker =
            batchThread("queued-write") {
                result.complete(
                    scheduler.scheduleBatch(
                        listOf(
                            call("before", "r_before"),
                            call("write", "w_change"),
                        ),
                    ),
                )
            }
        try {
            assertTrue(firstStarted.await(5, TimeUnit.SECONDS))
            releaseFirst.countDown()
            val batch = result.get(5, TimeUnit.SECONDS)
            assertNull(batch.firstError)
            val allSucceeded =
                batch.settlements.all { it is BatchSettlement.Outcome && it.outcome is ToolDispatchOutcome.Succeeded }
            assertTrue(allSucceeded)
            val next = scheduler.scheduleBatch(listOf(call("after", "r_after")))
            assertTrue((next.settlements.single() as BatchSettlement.Outcome).outcome is ToolDispatchOutcome.Succeeded)
            assertEquals(42, observed.get())
        } finally {
            releaseFirst.countDown()
            worker.join(5_000)
        }
    }

    @Test
    fun aBatchBlockedOnTheOnlySlotIsWokenByAnotherBatchsRelease() {
        val a1Started = CountDownLatch(1)
        val bGo = CountDownLatch(1)
        val hold = CountDownLatch(1)
        val starts = mutableListOf<String>()
        registerCrossBatchReadTools(a1Started, hold, starts)
        val scheduler = ToolScheduler(clock, dispatcher, registry, maxConcurrency = 1)
        // Batch A takes the only slot and holds it; batch B starts only once a-1 is in
        // flight, so B CANNOT admit before it enters the admission wait. Before the
        // cross-batch wake-up, B's waiter observed only its own (never-submitted)
        // future and stalled forever — the slot freed, but nothing woke B.
        val aResult = CompletableFuture<ToolScheduler.BatchResult>()
        val bResult = CompletableFuture<ToolScheduler.BatchResult>()
        val a =
            batchThread("cross-batch-a") { aResult.complete(scheduler.scheduleBatch(listOf(call("a-1", "x_a")))) }
        assertTrue("a-1 must start", a1Started.await(5, TimeUnit.SECONDS))
        val b =
            batchThread("cross-batch-b") {
                bGo.await(10, TimeUnit.SECONDS)
                bResult.complete(scheduler.scheduleBatch(listOf(call("b-1", "x_b"))))
            }
        bGo.countDown()
        Thread.sleep(150) // let B reach the admission wait
        synchronized(starts) {
            assertTrue(
                "a-1 must hold the slot while b-1 is blocked: $starts",
                starts == listOf("a-1"),
            )
        }
        hold.countDown()
        a.join(10_000)
        b.join(10_000)
        assertFalse("batch A must terminate", a.isAlive)
        assertFalse(
            "batch B must be woken by A's release, not only by its own (never-submitted) futures",
            b.isAlive,
        )
        assertTrue((aResult.get().settlements[0] as BatchSettlement.Outcome).outcome is ToolDispatchOutcome.Succeeded)
        assertTrue((bResult.get().settlements[0] as BatchSettlement.Outcome).outcome is ToolDispatchOutcome.Succeeded)
    }

    @Test
    fun independentBatchContinuesWhileAnotherWriteIsStillRunning() {
        val a1Started = CountDownLatch(1)
        val bGo = CountDownLatch(1)
        val hold = CountDownLatch(1)
        val starts = mutableListOf<String>()
        registerExclusiveWriteTools(a1Started, hold, starts)
        val scheduler = ToolScheduler(clock, dispatcher, registry, maxConcurrency = 2)
        // Writes are exclusive (full barrier): while A's first write holds the lane,
        // NEITHER A's second write NOR B's write can admit — the conflict is purely
        // cross-batch (capacity 2 is not the constraint, the lane is).
        val aResult = CompletableFuture<ToolScheduler.BatchResult>()
        val bResult = CompletableFuture<ToolScheduler.BatchResult>()
        val a =
            batchThread("cross-lane-a") {
                aResult.complete(scheduler.scheduleBatch(listOf(call("a-1", "w_x"), call("a-2", "w_y"))))
            }
        assertTrue("a-1 must start", a1Started.await(5, TimeUnit.SECONDS))
        val b =
            batchThread("cross-lane-b") {
                bGo.await(10, TimeUnit.SECONDS)
                bResult.complete(scheduler.scheduleBatch(listOf(call("b-1", "w_z"))))
            }
        bGo.countDown()
        val bResultSlot = bResult.get(5, TimeUnit.SECONDS).settlements.single() as BatchSettlement.Outcome
        assertTrue(bResultSlot.outcome is ToolDispatchOutcome.Succeeded)
        synchronized(starts) {
            assertEquals("unrelated writes complete while a-1 is held", setOf("a-1", "a-2", "b-1"), starts.toSet())
        }
        hold.countDown()
        a.join(10_000)
        b.join(10_000)
        assertFalse("batch A must terminate", a.isAlive)
        assertFalse(
            "batch B must be woken by A's release across the exclusive lane",
            b.isAlive,
        )
        val aSettlements = aResult.get().settlements
        val aSuccesses =
            aSettlements.count { it is BatchSettlement.Outcome && it.outcome is ToolDispatchOutcome.Succeeded }
        assertEquals("both of A's writes settle in call order", 2, aSuccesses)
        assertTrue((bResult.get().settlements[0] as BatchSettlement.Outcome).outcome is ToolDispatchOutcome.Succeeded)
        synchronized(starts) {
            assertEquals("every write runs exactly once", setOf("a-1", "a-2", "b-1"), starts.toSet())
        }
    }

    // ------------------------------------------------------------------ fixtures (mirrors ToolDispatcherTest)

    /** The cross-batch tests schedule each batch on its own daemon thread; this is that scaffolding. */
    private fun batchThread(
        name: String,
        body: () -> Unit,
    ): Thread =
        Thread(body, name).apply {
            isDaemon = true
            start()
        }

    /** Two non-exclusive read tools; `x.a`'s execution holds [hold] after signalling [a1Started]. */
    private fun registerCrossBatchReadTools(
        a1Started: CountDownLatch,
        hold: CountDownLatch,
        starts: MutableList<String>,
    ) {
        register(
            "x_a",
            ToolOperationClass.READ_ONLY,
            object : ToolExecutor {
                override fun execute(call: ExecutableToolCall): ToolExecutorResult {
                    synchronized(starts) { starts += call.toolCallId }
                    a1Started.countDown()
                    hold.await(10, TimeUnit.SECONDS)
                    return ToolExecutorResult.Completed(json("{}"))
                }
            },
        )
        register(
            "x_b",
            ToolOperationClass.READ_ONLY,
            object : ToolExecutor {
                override fun execute(call: ExecutableToolCall): ToolExecutorResult {
                    synchronized(starts) { starts += call.toolCallId }
                    return ToolExecutorResult.Completed(json("{}"))
                }
            },
        )
    }

    /** Three exclusive write tools sharing one recording executor; `a-1`'s execution holds [hold]. */
    private fun registerExclusiveWriteTools(
        a1Started: CountDownLatch,
        hold: CountDownLatch,
        starts: MutableList<String>,
    ) {
        val recording =
            object : ToolExecutor {
                override fun execute(call: ExecutableToolCall): ToolExecutorResult {
                    synchronized(starts) { starts += call.toolCallId }
                    if (call.toolCallId == "a-1") {
                        a1Started.countDown()
                        hold.await(10, TimeUnit.SECONDS)
                    }
                    return ToolExecutorResult.Completed(json("{}"))
                }
            }
        register("w_x", ToolOperationClass.LOCAL_MUTATION, recording)
        register("w_y", ToolOperationClass.LOCAL_MUTATION, recording)
        register("w_z", ToolOperationClass.LOCAL_MUTATION, recording)
        broker.script(
            ApprovalAcquisition.Approved(ApprovalProof("a-1", "1".repeat(64))),
            ApprovalAcquisition.Approved(ApprovalProof("a-2", "2".repeat(64))),
            ApprovalAcquisition.Approved(ApprovalProof("b-1", "3".repeat(64))),
        )
    }

    private class FakeClock(
        var instant: Instant,
    ) : Clock {
        override fun now(): Instant = instant
    }

    private class RecordingResolver(
        private val usable: MutableSet<Capability>,
        private val clock: Clock,
    ) : CapabilityResolver {
        override fun resolve(capability: Capability): CapabilityGrant =
            CapabilityGrant(
                capability = capability,
                state = if (capability in usable) GrantState.GRANTED else GrantState.UNAVAILABLE,
                grantedBySystem = true,
                userScope = null,
                checkedAt = clock.now(),
            )
    }

    private class ScriptedBroker : ApprovalBroker {
        val scripted = ArrayDeque<ApprovalAcquisition>()
        val acquireCalls = CopyOnWriteArrayList<ApprovalRequest>()
        val consumeCalls = CopyOnWriteArrayList<ApprovalProof>()

        fun script(vararg acquisitions: ApprovalAcquisition) {
            scripted.addAll(acquisitions)
        }

        @Synchronized
        override fun acquire(request: ApprovalRequest): ApprovalAcquisition {
            acquireCalls += request
            check(scripted.isNotEmpty()) { "scheduler test broker scripted empty" }
            return scripted.removeFirst()
        }

        override fun consume(proof: ApprovalProof) {
            consumeCalls += proof
        }
    }

    private class RecordingSink : AuditSink {
        val events = CopyOnWriteArrayList<DispatchAuditEvent>()
        var afterRecord: (DispatchAuditEvent) -> Unit = {}

        override fun record(event: DispatchAuditEvent) {
            events += event
            afterRecord(event)
        }
    }

    private class ManualCancel : CancelSignal {
        @Volatile
        var cancelled = false

        override fun isCancelled(): Boolean = cancelled
    }

    /** A session source the test flips MID-QUEUE: the flip must be honored at dispatch start. */
    private class FlipConfigSource(
        @Volatile var config: SessionPermissionConfig,
    ) : SessionPermissionSource,
        ToolAvailabilitySource {
        override fun configFor(sessionId: String): SessionPermissionConfig = config

        override fun statesFor(
            sourceRef: String,
            toolName: String,
            sessionId: String?,
            workspaceRef: String?,
        ): ToolAvailabilityStates = ToolAvailabilityStates()
    }

    /** Every call in this file carries the one effect the flip configs react to. */
    private class FixedClassifier : ToolEffectClassifier {
        override fun classify(
            request: ToolDispatchRequest,
            descriptor: ToolDescriptor,
        ): CallEffectClassification =
            CallEffectClassification(OperationFootprint(effects = setOf(OperationEffect.FILE_MUTATION_EXTERNAL)))
    }

    /** A dispatcher over the SAME test broker/registry/sink, with the session seams wired to [source]. */
    private fun dispatcherWithSessionSource(source: FlipConfigSource): ToolDispatcher =
        ToolDispatcher(
            clock,
            registry,
            CapabilityCenter(RecordingResolver(usableCaps, clock)),
            PolicyEngine(clock),
            broker,
            sink,
            { emptySet() },
            sessionPermissions = source,
            toolAvailability = source,
            effectClassifier = FixedClassifier(),
        )

    @Test fun queuedReadCannotSwitchToAReplacementWriteExecutor() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val executions = AtomicInteger()
        register(
            "blocking",
            ToolOperationClass.LOCAL_MUTATION,
            object : ToolExecutor {
                override fun execute(call: ExecutableToolCall): ToolExecutorResult {
                    started.countDown()
                    check(release.await(5, TimeUnit.SECONDS))
                    return ToolExecutorResult.Completed(json("{}"))
                }
            },
        )
        register(
            "queued",
            ToolOperationClass.READ_ONLY,
            object : ToolExecutor {
                override fun execute(call: ExecutableToolCall): ToolExecutorResult {
                    executions.incrementAndGet()
                    return ToolExecutorResult.Completed(json("{}"))
                }
            },
        )
        broker.script(ApprovalAcquisition.Approved(ApprovalProof("first", "a".repeat(64))))
        // Force an actual queue by physical capacity, not by the superseded write barrier.
        val scheduler = ToolScheduler(clock, dispatcher, registry, maxConcurrency = 1)
        val result =
            CompletableFuture.supplyAsync {
                scheduler.scheduleBatch(listOf(call("first", "blocking"), call("second", "queued")))
            }
        try {
            assertTrue(started.await(5, TimeUnit.SECONDS))
            val candidates =
                registry.snapshot().map { registered ->
                    if (registered.descriptor.name.value == "queued") {
                        registered.binding.copy(
                            descriptor = registered.descriptor.copy(operationClass = ToolOperationClass.LOCAL_MUTATION),
                        )
                    } else {
                        registered.binding
                    }
                }
            registry.replaceOwner(candidates.first().owner, candidates)
        } finally {
            release.countDown()
        }
        val batch = result.get(5, TimeUnit.SECONDS)
        val outcome = (batch.settlements[1] as BatchSettlement.Outcome).outcome
        assertEquals(DispatchOutcomeCode.UNKNOWN_TOOL, (outcome as ToolDispatchOutcome.Denied).code)
        assertEquals(0, executions.get())
        assertEquals(1, broker.acquireCalls.size)
    }

    @Test fun missingPinnedBindingCannotBecomeANewlyRegisteredTool() {
        val executions = AtomicInteger()
        val request = call("missing", "late").copy(bindingPinned = true)
        register(
            "late",
            ToolOperationClass.READ_ONLY,
            object : ToolExecutor {
                override fun execute(call: ExecutableToolCall): ToolExecutorResult {
                    executions.incrementAndGet()
                    return ToolExecutorResult.Completed(json("{}"))
                }
            },
        )
        val result = ToolScheduler(clock, dispatcher, registry).scheduleBatch(listOf(request))
        val outcome = (result.settlements.single() as BatchSettlement.Outcome).outcome
        assertEquals(DispatchOutcomeCode.UNKNOWN_TOOL, (outcome as ToolDispatchOutcome.Denied).code)
        assertEquals(0, executions.get())
    }
}
