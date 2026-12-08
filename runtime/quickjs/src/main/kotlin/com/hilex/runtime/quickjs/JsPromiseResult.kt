package com.hilex.runtime.quickjs

import app.cash.zipline.QuickJs
import java.util.concurrent.atomic.AtomicBoolean

/** Drives QuickJS jobs and delivers Binder completions on the engine's owning thread. */
internal object JsPromiseResult {
    class Stopped(
        val status: JsExecutionStatus,
    ) : Exception()

    private const val JOBS_PER_TURN = 32
    private const val MAX_WAIT_MS = 20L

    fun await(
        js: QuickJs,
        session: JsToolBridge.Session,
        deadlineNanos: Long,
        interrupted: AtomicBoolean,
    ): String {
        var document: String? = null
        while (true) {
            checkRunning(deadlineNanos, interrupted)
            var jobs = 0
            while (jobs < JOBS_PER_TURN && JsPendingJobs.executeOne(js)) jobs++
            checkRunning(deadlineNanos, interrupted)
            if (document == null) document = js.evaluate("__helixReadResult()", "helix-result.js") as String?
            if (document != null && !session.hasPending && jobs < JOBS_PER_TURN) return document
            val wait = if (jobs == JOBS_PER_TURN) 0L else MAX_WAIT_MS
            if (session.hasPending) {
                session.deliverNext(js, wait)
            } else if (wait > 0) {
                // An unresolved user Promise can have neither jobs nor external events.
                Thread.sleep(wait)
            }
        }
    }

    private fun checkRunning(
        deadlineNanos: Long,
        interrupted: AtomicBoolean,
    ) {
        if (System.nanoTime() >= deadlineNanos) throw Stopped(JsExecutionStatus.TIMEOUT)
        if (interrupted.get()) throw Stopped(JsExecutionStatus.INTERRUPTED)
    }
}
