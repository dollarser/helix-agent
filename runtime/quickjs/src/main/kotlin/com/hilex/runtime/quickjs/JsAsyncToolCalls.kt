package com.hilex.runtime.quickjs

import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** The engine owner submits immutable wire messages and consumes completed replies. Workers never hold QuickJs. */
internal class JsAsyncToolCalls(
    private val transact: (String) -> String,
) : AutoCloseable {
    data class Delivery(
        val ticket: Long,
        val reply: String?,
    )

    private val workers =
        Executors.newFixedThreadPool(CAPACITY) { work ->
            Thread(work, "helix-js-tool").apply { isDaemon = true }
        }
    private val replies = LinkedBlockingQueue<Delivery>(CAPACITY)
    private var pending = 0
    private var nextTicket = 0L
    private var closed = false

    val hasPending: Boolean get() = pending != 0

    fun submit(body: String): Long {
        check(!closed)
        if (pending == CAPACITY) return 0
        val ticket = ++nextTicket
        pending++
        workers.execute {
            val reply =
                try {
                    transact(body)
                } catch (_: Exception) {
                    // A transport failure after dispatch has unknown effects. Never replay it.
                    null
                }
            replies.add(Delivery(ticket, reply))
        }
        return ticket
    }

    fun next(waitMillis: Long): Delivery? {
        check(!closed)
        if (!hasPending) return null
        return replies.poll(waitMillis, TimeUnit.MILLISECONDS)?.also { pending-- }
    }

    override fun close() {
        closed = true
        workers.shutdownNow()
    }

    companion object {
        // Same per-execution transport fan-out as the Android script socket bridge.
        const val CAPACITY = 4
    }
}
