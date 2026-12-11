package com.hilex.tools.framework

import com.hilex.core.model.CancelSignal
import com.hilex.core.model.Clock
import com.hilex.core.model.ToolDispatchOutcome
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * The deterministic Tool Scheduler (roadmap HXA-037; doc 11 section 3): runs a batch of
 * already-validated [ToolDispatchRequest]s (the model's tool calls for one response)
 * through the single [ToolDispatcher] with BOUNDED, platform-decided parallelism.
 *
 * Concurrency rules (doc 11 section 3.1/3.2):
 * - total concurrency defaults to [DEFAULT_MAX_CONCURRENCY] (2) and never exceeds
 *   [HARD_MAX_CONCURRENCY] (4, pre-real-device-evidence cap);
 * - [resourceGate] lowers admission of new roots (low memory / background / thermal).
 *   Host-bound task continuations retain the parent and count both calls under the hard
 *   capacity; they never change approvals, engine exclusions or result order;
 * - reads and writes may run in parallel within capacity. Only concrete non-reentrant
 *   engine keys serialize; shared user files and origins do not impose result locks;
 *   dependent operations belong in successive model batches, not implicit write barriers;
 * - completion may be OUT OF ORDER, but [scheduleBatch] returns the results in the
 *   ORIGINAL call sequence — model backfill order never depends on completion speed
 *   (doc 11 section 3.2, release blocker section 7);
 * - a failing item does NOT cancel other items; a cancelled turn's unstarted items go
 *   through the dispatcher with the already-set cancel signal and end in the durable
 *   CANCELLED_BEFORE_START outcome (doc 11: 未启动项得到持久 CANCELLED_BEFORE_START, 已启动项
 *   收到 cancel 并等待 terminal/unknown 对账 — the batch always waits for every terminal).
 *
 * The footprints come from [EffectFootprintBuilder] over trusted facts — the model and
 * MCP annotations have no path into the parallelism decision.
 *
 * Concurrency of [scheduleBatch] itself: the in-flight slots are keyed by the call's
 * [ToolDispatchRequest.toolCallId] (globally unique, never a batch-local index), the
 * admission check AND the slot claim happen under ONE lock, and a pool rejection rolls
 * the slot back — so two batches running concurrently on the same scheduler instance
 * cannot double-book a slot, over-admit past [maxConcurrency], or see each other's
 * conflicting calls as absent. A batch blocked on admission waits on the
 * scheduler-global SLOT-STATE SIGNAL (fired by every slot release, from any batch) in
 * addition to its own futures: admission conflicts are cross-batch, so a batch must be
 * woken by ANOTHER batch's releases too — a waiter observing only its own
 * never-submitted futures would stall forever on another batch's held slot or
 * exclusive lane. (The app today serializes turns, so batches never actually overlap;
 * this is the framework contract for when they do.)
 */
@Suppress("TooManyFunctions") // reservation, admission and settlement stay one scheduler invariant
class ToolScheduler(
    private val clock: Clock,
    private val dispatcher: ToolDispatcher,
    private val registry: ToolRegistry,
    private val maxConcurrency: Int = DEFAULT_MAX_CONCURRENCY,
    private val resourceGate: () -> Int = { DEFAULT_MAX_CONCURRENCY },
    private val resourceKeyExtractor: ResourceKeyExtractor = NoResourceKeys,
) {
    init {
        require(maxConcurrency in 1..HARD_MAX_CONCURRENCY) {
            "maxConcurrency must be in 1..$HARD_MAX_CONCURRENCY (pre-evidence hard cap): $maxConcurrency"
        }
    }

    private val pool =
        Executors.newFixedThreadPool(
            HARD_MAX_CONCURRENCY,
        ) { r -> Thread(r, "tool-scheduler").apply { isDaemon = true } }
    private val inFlightLock = Any()

    /** Call ids reserved by every currently executing batch, including calls still queued. */
    private val activeBatchCallIds = mutableSetOf<String>()

    /** In-flight calls as (toolCallId, footprint): keyed by the call's GLOBALLY UNIQUE
     * id (never a batch-local index — two concurrent batches would collide on indices
     * and one batch's completion would free the other's slot). Removing by value would
     * also be wrong: two calls can have value-equal footprints. */
    private val inFlight = mutableListOf<Pair<String, EffectFootprint>>()

    /**
     * The scheduler-global "slot state changed" prompt, fired by EVERY [releaseSlot]
     * (any batch) so a batch blocked on another batch's in-flight footprints is woken.
     * A waiter attaches to the instance it reads: if that instance is already complete
     * the callback fires immediately (no missed wakeup), and a release between the read
     * and the attach completes the read instance too (it is the current one until the
     * release swaps it). Spurious wakeups are harmless — the loop re-checks [admitNext]
     * under the lock. Starts uncompleted: with an empty [inFlight] nothing can be
     * blocked, so no waiter ever sleeps on it before the first release.
     */
    private val slotStateSignal = AtomicReference(CompletableFuture<Void>())

    /** One call's terminal scheduler settlement. Every exceptional slot keeps its own cause. */
    sealed interface BatchSettlement {
        val outcome: ToolDispatchOutcome

        data class Outcome(
            override val outcome: ToolDispatchOutcome,
        ) : BatchSettlement

        data class Thrown(
            val cause: Throwable,
            override val outcome: ToolDispatchOutcome,
        ) : BatchSettlement
    }

    /** The batch's settled view in original call sequence. */
    data class BatchResult(
        val settlements: List<BatchSettlement>,
    ) {
        /** First exceptional settlement in call order, for turn-level propagation only. */
        val firstError: Throwable?
            get() = settlements.filterIsInstance<BatchSettlement.Thrown>().firstOrNull()?.cause
    }

    /**
     * Runs [calls] through the dispatcher with the admission rules above and returns the
     * terminal outcomes IN CALL SEQUENCE, blocking until every call reached a terminal
     * outcome (a call never "disappears": cancel and crash leave durable outcomes,
     * doc 11 section 7). One failing item does NOT cancel the others (pool independence).
     *
     * Each call is stamped with its `queuedAt` (enqueue time) before dispatch so the
     * queue wait is auditable per attempt. A dispatcher throw lands in that call's
     * [BatchSettlement.Thrown] slot; [BatchResult.firstError] is only a propagation summary.
     * The scheduler never swallows a dispatch failure or borrows another slot's cause.
     */
    @Suppress("TooGenericExceptionCaught") // Drain siblings before propagating a writer failure.
    fun scheduleBatch(
        calls: List<ToolDispatchRequest>,
        continuationOf: String? = null,
        onSettled: (Int, BatchSettlement) -> Unit = { _, _ -> },
    ): BatchResult {
        if (calls.isEmpty()) return BatchResult(emptyList())
        require(continuationOf == null || calls.size == 1) { "A synchronous continuation is one original call" }
        val callIds = calls.map { it.toolCallId }
        reserveBatchCallIds(callIds)
        return try {
            var callbackFailure: Exception? = null
            val result =
                scheduleReservedBatch(calls, continuationOf) { index, settlement ->
                    try {
                        onSettled(index, settlement)
                    } catch (failure: Exception) {
                        val first = callbackFailure
                        if (first == null) callbackFailure = failure else first.addSuppressed(failure)
                    }
                }
            callbackFailure?.let { failure ->
                result.firstError?.let(failure::addSuppressed)
                throw failure
            }
            result
        } finally {
            releaseBatchCallIds(callIds)
        }
    }

    private fun scheduleReservedBatch(
        calls: List<ToolDispatchRequest>,
        continuationOf: String?,
        onSettled: (Int, BatchSettlement) -> Unit,
    ): BatchResult {
        val stamped =
            calls.map { call ->
                call
                    .copy(
                        cancel = LatchedCancellation(call.cancel),
                        queuedAt = clock.now().toEpochMilli(),
                        queuedNanos = System.nanoTime(),
                        bindingRef =
                            call.bindingRef ?: if (call.bindingPinned) {
                                null
                            } else {
                                runCatching {
                                    registry.resolveBinding(call.toolName, call.toolVersion).ref
                                }.getOrNull()
                            },
                        bindingPinned = true,
                    ).also { dispatcher.lifecycle.event(it, "queued") }
            }
        val footprints =
            stamped.map { call ->
                EffectFootprintBuilder.build(
                    descriptor = resolveDescriptor(call),
                    args = call.args,
                    executionTarget = call.executionTarget,
                    scope = call.scope,
                    egress = call.egress,
                    extractor = resourceKeyExtractor,
                )
            }
        val futures = Array(stamped.size) { CompletableFuture<BatchSettlement>() }
        val submitted = BooleanArray(stamped.size)
        val pending = futures.indices.toMutableList()
        while (pending.isNotEmpty()) {
            // Capture before checking admission: a release in the check/subscribe gap
            // completes this generation, even when no call in this batch has started.
            val slotSignal = slotStateSignal.get()
            if (admitNext(stamped, footprints, futures, submitted, continuationOf)) continue
            // Nothing new may start (full or all-conflicting): wait for the next
            // completion, then re-evaluate. (A completion can free a slot or a lane.)
            // The waiter completes on the FIRST terminal state of any pending future —
            // success OR failure (a failed item settles, it never aborts the batch) —
            // OR on ANY slot release from ANY batch: the admission conflicts come from
            // the shared inFlight list, so a batch blocked by another batch's footprints
            // must wake on that batch's releases too, not only on its own (possibly
            // never-submitted) futures.
            val waiter = CompletableFuture<Void>()
            pending.forEach { index ->
                futures[index].whenComplete { _, _ -> waiter.complete(null) }
            }
            slotSignal.whenComplete { _, _ -> waiter.complete(null) }
            awaitAdmissionSignal(waiter) {
                stamped.indices.any { !submitted[it] && stamped[it].cancel.isCancelled() }
            }
            // Drop exactly the futures that reached a terminal state.
            pending.removeAll { index ->
                val done = futures[index].isDone
                if (done) onSettled(index, futures[index].join())
                done
            }
        }
        return BatchResult(futures.map { it.join() })
    }

    /**
     * Reserves every id before admission. Duplicate ids inside one response or across two
     * concurrent batches violate the global ToolCall identity contract and fail closed;
     * waiting for the first call to finish would silently execute the same identity twice.
     */
    private fun reserveBatchCallIds(callIds: List<String>) {
        require(callIds.toSet().size == callIds.size) { "duplicate toolCallId in batch" }
        synchronized(inFlightLock) {
            require(callIds.none(activeBatchCallIds::contains)) { "toolCallId is already active in another batch" }
            activeBatchCallIds += callIds
        }
    }

    private fun releaseBatchCallIds(callIds: List<String>) {
        synchronized(inFlightLock) {
            callIds.forEach(activeBatchCallIds::remove)
        }
    }

    /**
     * Scans the queue from the front and starts the EARLIEST eligible calls (fairness:
     * queue order, no re-queueing). Returns true when at least one call was started.
     */
    private fun admitNext(
        calls: List<ToolDispatchRequest>,
        footprints: List<EffectFootprint>,
        futures: Array<CompletableFuture<BatchSettlement>>,
        submitted: BooleanArray,
        continuationOf: String?,
    ): Boolean {
        var started = false
        for (idx in calls.indices) {
            // Preserve queue fairness for the same non-reentrant engine only.
            // User result dependencies are not inferred from read/write labels.
            if (submitted[idx] ||
                (0 until idx).any { !submitted[it] && footprints[it].conflictsWith(footprints[idx]) }
            ) {
                continue
            }
            val cancelled = calls[idx].cancel.isCancelled()
            if (cancelled || tryClaimSlot(calls[idx].toolCallId, footprints[idx], continuationOf)) {
                submitted[idx] = true
                started = true
                // The footprint occupies its slot AT ADMISSION (before the pool thread
                // even starts): the slot count must reflect every admitted-but-not-yet-
                // complete call, including ones still waiting for a pool thread.
                val admitted = if (cancelled) calls[idx].copy(cancel = CancelledAdmission) else calls[idx]
                submitPoolTask(admitted, futures[idx], cancelled)
            }
        }
        return started
    }

    /**
     * Admission CHECK and slot CLAIM as ONE atomic step: a check-then-add split across
     * two lock acquisitions would let two concurrent batches both see "free" and both
     * claim, over-admitting past the cap.
     */
    private fun tryClaimSlot(
        callId: String,
        fp: EffectFootprint,
        continuationOf: String?,
    ): Boolean =
        synchronized(inFlightLock) {
            // Host-bound continuation of an admitted parent. Keep BOTH physical reservations,
            // including the still-resident script, but apply the soft root-admission gate to new roots.
            // The hard pool/ownership ceiling and every non-reentrant engine still apply.
            val limit = if (inFlight.any { it.first == continuationOf }) maxConcurrency else effectiveConcurrency()
            inFlight.size < limit &&
                inFlight
                    .none { (_, other) -> other.conflictsWith(fp) }
                    .also { free ->
                        if (free) {
                            inFlight += callId to fp
                        }
                    }
        }

    private fun awaitAdmissionSignal(
        waiter: CompletableFuture<Void>,
        cancelled: () -> Boolean,
    ) {
        var interrupted = false
        var complete = false
        try {
            while (!complete) {
                try {
                    waiter.get(100, TimeUnit.MILLISECONDS)
                    complete = true
                } catch (_: java.util.concurrent.TimeoutException) {
                    // Reuse this waiter: repeated polls must not accumulate future/slot callbacks.
                    complete = cancelled()
                } catch (_: InterruptedException) {
                    interrupted = true // Interruption alone never releases a physical reservation.
                }
            }
        } finally {
            if (interrupted) Thread.currentThread().interrupt()
        }
    }

    private object CancelledAdmission : CancelSignal {
        override fun isCancelled() = true
    }

    private class LatchedCancellation(
        private val source: CancelSignal,
    ) : CancelSignal {
        private val observed =
            java.util.concurrent.atomic
                .AtomicBoolean()

        val wasCancelled: Boolean get() = observed.get()

        override fun isCancelled(): Boolean = observed.get() || source.isCancelled().also { if (it) observed.set(true) }
    }

    // The pool task must settle its future for ANY dispatcher throw (contract violation
    // included) — the caller reads it as the batch's firstError with a null slot. A pool
    // rejection (JVM shutdown) must likewise roll the claimed slot back: one broad
    // catch per terminal path, hence the single suppression below.
    @Suppress("TooGenericExceptionCaught")
    private fun submitPoolTask(
        call: ToolDispatchRequest,
        future: CompletableFuture<BatchSettlement>,
        cancelledBeforeAdmission: Boolean = false,
    ) {
        val callId = call.toolCallId
        val entered = AtomicBoolean()
        val tracked = call.copy(onExecutorEntry = { entered.set(true) })

        fun failed(cause: Throwable) {
            // The worker may have just failed while reading its cancellation source. Use
            // the latched observation so settling that failure never invokes the source again.
            val cancelled = call.cancel === CancelledAdmission || (call.cancel as LatchedCancellation).wasCancelled
            val outcome = thrownDispatchOutcome(cancelled, entered.get(), cause)
            future.complete(BatchSettlement.Thrown(cause, outcome))
        }
        try {
            val task =
                Runnable {
                    // The dispatcher's contract returns an outcome; ANY throw is a contract
                    // violation that must still settle the future. Release the admission slot
                    // BEFORE completing the future: completion wakes the scheduler waiter,
                    // which must observe the freed slot when it immediately re-evaluates.
                    try {
                        val observation = dispatcher.isCompletion(tracked)
                        val completion = dispatcher.dispatchCompletion(tracked)
                        if (observation) releaseSlot(callId)
                        completion.whenComplete { outcome, failure ->
                            releaseSlot(callId)
                            if (failure == null) {
                                future.complete(BatchSettlement.Outcome(outcome))
                            } else {
                                failed(if (failure is CompletionException) failure.cause ?: failure else failure)
                            }
                        }
                    } catch (t: Throwable) {
                        releaseSlot(callId)
                        failed(t)
                    }
                }
            // All workers may be retained by original parents. A frozen pre-start
            // cancellation only runs normal validation/audit, never an executor or a new slot.
            if (cancelledBeforeAdmission) task.run() else pool.execute(task)
        } catch (t: Throwable) {
            // The pool refused the task (shutdown): no thread will ever run it, so roll
            // the claimed slot back NOW and settle the future — otherwise the slot is
            // occupied forever (permanently lowering admission) and this call's batch
            // never terminates.
            releaseSlot(callId)
            failed(t)
        }
    }

    private fun releaseSlot(callId: String) {
        synchronized(inFlightLock) {
            if (!inFlight.removeAll { it.first == callId }) return
            // Fire the cross-batch wake-up under the lock, paired with the state
            // change: every admission waiter (any batch) attached to the current
            // signal instance wakes and re-checks [admitNext] against the freed slot.
            val signal = slotStateSignal.getAndSet(CompletableFuture())
            signal.complete(null)
        }
    }

    /** The current allowance: the configured cap lowered (never raised) by the resource gate. */
    private fun effectiveConcurrency(): Int = minOf(maxConcurrency, resourceGate().coerceAtLeast(1))

    /**
     * The footprint descriptor MUST be the SAME contract the dispatcher executes: the
     * exact (name, version) from the request, never the registry's newest version. A
     * newer version registered between the model's tool table and the dispatch could
     * carry a different operation class (e.g. a read that is really a write in the
     * pinned version) — deciding parallelism on the wrong descriptor would let
     * conflicting calls run in parallel (doc 11 section 3.1). Unknown (name, version)
     * -> null -> the builder's conservative LOCAL_MUTATION path, the same mapping the
     * dispatcher's validation rejects later. The require is the registry's exact
     * "unknown tool" signal; the null IS the conservative mapping.
     */
    @Suppress("SwallowedException")
    private fun resolveDescriptor(call: ToolDispatchRequest): ToolDescriptor? =
        try {
            call.bindingRef?.let(registry::resolveBinding)?.descriptor
        } catch (e: IllegalArgumentException) {
            null
        }

    companion object {
        /** Default total concurrency (doc 11 section 3.2: 默认总并发 2). */
        const val DEFAULT_MAX_CONCURRENCY = 2

        /** Hard cap before real-device evidence (doc 11: 真机证据前不超过 4). */
        const val HARD_MAX_CONCURRENCY = 4
    }
}
