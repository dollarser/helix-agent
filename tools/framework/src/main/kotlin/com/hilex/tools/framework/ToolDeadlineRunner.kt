package com.hilex.tools.framework

import com.hilex.core.model.CancelSignal
import com.hilex.core.model.Clock
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

internal class ToolDeadlineRunner(
    private val clock: Clock,
    private val executorService: ExecutorService,
    private val activity: ToolExecutionActivity = ToolExecutionPools.activity,
) {
    /**
     * Enforces the [ToolExecutor] contract: the executor must return within [call.deadline],
     * otherwise the dispatch settles as [ToolExecutorResult.TimedOut]. An implementation
     * blocked in I/O ignores the deadline on its own; without this watchdog the dispatch —
     * and, for a scheduled call, the whole batch — would hang until the kernel gives up.
     *
     * Each dispatch uses a bounded daemon pool without a queue. A stuck executor
     * retains physical capacity until exit; saturation never starts another thread. The
     * [Future.cancel] on timeout is best-effort (an interrupt the executor may ignore);
     * the model-visible outcome is the stable TIMEOUT either way. When the executor
     * throws BEFORE the deadline the original exception propagates unchanged — the
     * attempt is settled by [dispatch] as unknown side-effect state, exactly as with a
     * direct call.
     */
    @Suppress("SwallowedException", "ReturnCount") // Distinguish expired, rejected and actually submitted calls.
    fun executeWithinDeadline(
        executor: ToolExecutor,
        call: ExecutableToolCall,
        onWorkerStart: () -> Unit = {},
        observedStop: (String) -> Unit = {},
    ): ToolExecutorResult? {
        val startedNanos = System.nanoTime()
        val remaining = call.deadline.toEpochMilli() - clock.now().toEpochMilli()
        val effects = executor.deadlineEffects
        // A pre-submission stop never requires review, even for an uninstrumented binding.
        if (remaining <= 0) {
            observedStop("DEADLINE_BEFORE_SUBMISSION")
            return effects?.noEffectTimeout()
        }
        val fence = effects?.let { ToolDeadlineFence(it) }
        val boundCall = if (fence == null) call else call.copy(beginDeadlineEffect = fence::enterEffect)
        val attempt = activity.attempt()
        val future: Future<ToolExecutorResult> =
            try {
                executorService.submit(
                    Callable {
                        attempt.start()
                        try {
                            onWorkerStart()
                            executor.execute(boundCall)
                        } finally {
                            // A timeout's cancel(true) may have flagged this pooled thread; clear the
                            // sticky interrupt so the NEXT dispatch reusing it doesn't fail spuriously.
                            attempt.finish()
                            Thread.interrupted()
                        }
                    },
                )
            } catch (_: java.util.concurrent.RejectedExecutionException) {
                return saturated()
            }
        return try {
            awaitExecution(
                future,
                call.cancel,
                remaining,
                startedNanos,
                executor.supportsCooperativeCancellation,
                observedStop,
            ).also {
                if (it == ToolExecutorResult.Cancelled) attempt.abandon()
            }
        } catch (e: TimeoutException) {
            // The deadline passed: interrupt is best-effort, the outcome is settled as TIMEOUT.
            val timeout =
                fence?.settle()?.let { result ->
                    val elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNanos)
                    result.copy(detail = "${result.detail} elapsedMs=$elapsed budgetMs=$remaining")
                } ?: ToolExecutorResult.TimedOut
            attempt.abandon()
            future.cancel(true)
            observedStop("WATCHDOG_DEADLINE")
            timeout
        } catch (e: ExecutionException) {
            rethrowExecutorFailure(e.cause ?: e)
        } catch (e: InterruptedException) {
            // The dispatch itself was interrupted: keep the interrupt flag, propagate as-is.
            attempt.abandon()
            future.cancel(true)
            observedStop("DISPATCH_THREAD_INTERRUPTED")
            Thread.currentThread().interrupt()
            throw e
        }
    }

    private fun saturated() =
        ToolExecutorResult.Failed(
            "EXECUTOR_SATURATED: execution capacity is occupied; this call was not submitted.",
            sideEffectFree = true,
            auditDetail =
                buildJsonObject {
                    val snapshot = activity.snapshot()
                    put("executorRunning", snapshot.running)
                    put("executorAbandonedRunning", snapshot.abandonedRunning)
                },
        )

    @Suppress("SwallowedException") // polling timeout continues only while the monotonic deadline remains live
    private fun awaitExecution(
        future: Future<ToolExecutorResult>,
        cancel: CancelSignal,
        remainingMillis: Long,
        started: Long,
        cooperative: Boolean,
        observedStop: (String) -> Unit,
    ): ToolExecutorResult {
        val budget = TimeUnit.MILLISECONDS.toNanos(remainingMillis)
        while (true) {
            if (future.isDone) return future.get()
            val cancelled = cancel.isCancelled()
            val remaining = budget - (System.nanoTime() - started)
            if (remaining <= 0) throw TimeoutException()
            try {
                return if (cancelled) {
                    settleCancellation(future, remaining, cooperative, observedStop)
                } else {
                    future.get(minOf(remaining, TimeUnit.MILLISECONDS.toNanos(100)), TimeUnit.NANOSECONDS)
                }
            } catch (e: TimeoutException) {
                if (System.nanoTime() - started >= budget) throw e
            }
        }
    }

    private fun settleCancellation(
        future: Future<ToolExecutorResult>,
        remainingNanos: Long,
        cooperative: Boolean,
        observedStop: (String) -> Unit,
    ): ToolExecutorResult {
        if (cooperative) {
            // Allow the executor to report an acknowledged stop (or a racing success/failure).
            // Four seconds covers QuickJS interrupt acknowledgement and process-death observation.
            val grace = TimeUnit.SECONDS.toNanos(4)
            try {
                return future.get(minOf(remainingNanos, grace), TimeUnit.NANOSECONDS)
            } catch (e: TimeoutException) {
                if (remainingNanos <= grace) throw e // Hard deadline wins; never grant extra time.
            }
        }
        return if (future.cancel(true)) {
            observedStop("WATCHDOG_CANCEL_SIGNAL")
            ToolExecutorResult.Cancelled
        } else {
            future.get()
        }
    }

    /**
     * Unwraps the executor's own exception (thrown inside the submit pool) and rethrows it as if
     * it had been thrown inline — the caller's catch-all settles the attempt from it. A
     * contract-following Kotlin executor can only throw [RuntimeException]/[Error]; the fallback
     * guards a non-Kotlin implementation and keeps the root cause.
     */
    @Suppress("TooGenericExceptionThrown") // the fallback preserves the root cause, never swallows it
    private fun rethrowExecutorFailure(cause: Throwable): Nothing =
        when (cause) {
            is Error -> throw cause

            is RuntimeException -> throw cause

            // Fixed message: a checked cause's toString() may carry real paths (doc 10).
            else -> throw RuntimeException("tool executor threw a checked exception", cause)
        }
}
