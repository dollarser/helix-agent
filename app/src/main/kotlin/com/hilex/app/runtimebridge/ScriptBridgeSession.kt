package com.hilex.app.runtimebridge

import android.net.LocalSocket
import android.os.Process
import com.hilex.app.application.tools.ScriptReadObservations
import com.hilex.app.application.tools.ScriptReadOwner
import com.hilex.core.model.CancelSignal
import com.hilex.core.model.ToolDispatchOutcome
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.HostToolBridge
import com.hilex.tools.framework.ToolBridgeEndpoint
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant
import java.util.Collections
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Ephemeral transport owner only. Room/gateway remain the task, permission and result authorities. */
internal class ScriptBridgeSession(
    private val parent: ExecutableToolCall,
    private val active: (Boolean) -> Boolean,
    private val dispatch: (ExecutableToolCall, String, String, JsonObject, CancelSignal) -> ToolDispatchOutcome,
    private val jobPeer: (String, Int, Int) -> Boolean,
    private val jobActive: (String) -> Boolean,
) : HostToolBridge,
    ScriptReadOwner {
    override val reads = ScriptReadObservations()
    private val channel = UUID.randomUUID().toString().replace("-", "")
    private val linuxEndpoint = lazy { ScriptBridgeListener.register(this) }
    override val endpoint: ToolBridgeEndpoint
        @Synchronized get() {
            check(!closed.get()) { "BRIDGE_CLOSED" }
            return linuxEndpoint.value
        }
    private val closed = AtomicBoolean(false)
    private val clients = Collections.synchronizedSet(mutableSetOf<LocalSocket>())
    private val seen = ConcurrentHashMap.newKeySet<String>()
    private val unresolved = ConcurrentHashMap.newKeySet<String>()
    private val review = AtomicBoolean(false)
    override val reviewRequired: Boolean get() = review.get()
    override val admittedChildCount: Int get() = seen.size
    override val unresolvedCallIds: Set<String> get() = unresolved.toSet()
    private val workers = Executors.newFixedThreadPool(4) { Thread(it, "helix-script-rpc").apply { isDaemon = true } }
    private var retirement: java.util.concurrent.ScheduledFuture<*>? = null

    @Volatile private var peer: Pair<Int, Int>? = null

    @Volatile private var job: String? = null

    @Volatile private var detached = false

    @Volatile override var executionDeadline: Instant = parent.deadline
        private set
    override val retainingExecution: Boolean get() =
        detached &&
            try {
                job?.let(jobActive) == true
            } catch (_: java.io.IOException) {
                false
            } catch (_: RuntimeException) {
                false
            }

    private fun live(): Boolean =
        !closed.get() && !reviewRequired && !parent.cancel.isCancelled() &&
            Instant.now().isBefore(executionDeadline) &&
            try {
                active(retainingExecution)
            } catch (_: RuntimeException) {
                false
            }

    override fun bindPeer(
        pid: Int,
        uid: Int,
    ) {
        check(pid > 1 && uid >= 10_000 && (peer == null || peer == (pid to uid))) { "BRIDGE_PEER_CHANGED" }
        peer = pid to uid
    }

    override fun bindJob(
        jobId: String,
        detached: Boolean,
        deadline: Instant,
    ) {
        require(jobId.matches(Regex("[A-Za-z0-9_-]{1,64}")))
        check(job == null) { "BRIDGE_JOB_ALREADY_BOUND" }
        job = jobId
        this.detached = detached
        executionDeadline = if (detached) deadline else minOf(parent.deadline, deadline)
    }

    override fun acceptsPeer(
        pid: Int,
        uid: Int,
    ): Boolean =
        live() &&
            try {
                peer?.let { it == (pid to uid) }
                    ?: (uid == Process.myUid() && job?.let { jobPeer(it, pid, uid) } == true)
            } catch (_: java.io.IOException) {
                false
            } catch (_: RuntimeException) {
                false
            }

    override fun request(json: String): String {
        val request =
            try {
                ScriptBridgeProtocol.decode(json, null)
            } catch (_: IllegalArgumentException) {
                return ScriptBridgeProtocol.failure("BRIDGE_REQUEST_INVALID")
            }
        return invoke(request, AtomicBoolean(false))
    }

    @Suppress("ReturnCount") // Revocation and duplicates precede dispatch.
    private fun invoke(request: ScriptBridgeProtocol.Frame, abandoned: AtomicBoolean): String {
        if (!live()) return ScriptBridgeProtocol.failure("BRIDGE_CLOSED")
        when (request) {
            is ScriptBridgeProtocol.Receipt -> {
                reads.acknowledge(request.token)
                return """{"status":"RECEIVED"}"""
            }

            is ScriptBridgeProtocol.Request -> {
                Unit
            }
        }
        if (!seen.add(request.id)) return ScriptBridgeProtocol.failure("BRIDGE_REQUEST_ALREADY_SEEN")
        val id = "script-$channel-${request.id}"
        unresolved.add(id)
        val cancel =
            object : CancelSignal {
                override fun isCancelled() = abandoned.get() || !live()
            }
        return try {
            val outcome = dispatch(parent.copy(hostToolBridge = this), id, request.tool, request.args, cancel)
            val reply = bridgeResult(id, outcome, reads.receipt(id))
            if (outcome is ToolDispatchOutcome.ExecutionFailed && outcome.requiresReview) {
                review.set(true)
            } else {
                unresolved.remove(id)
            }
            reply
        } catch (_: com.hilex.core.model.ApprovalWaitCancelledException) {
            unresolved.remove(id)
            bridgeResult(id, ToolDispatchOutcome.Cancelled)
        } catch (_: Exception) {
            review.set(true)
            // Gateway failures can follow an effect or durable commit. Never claim no dispatch or retry.
            buildJsonObject {
                put("status", "UNKNOWN")
                put("callId", id)
                put("requiresReview", true)
                put("sideEffectFree", false)
            }.toString()
        } finally {
            if (id in unresolved) review.set(true)
        }
    }

    internal fun serve(
        socket: LocalSocket,
        input: java.io.InputStream,
        body: String,
    ): Boolean {
        synchronized(clients) {
            if (closed.get() || clients.size >= 4) return false
            clients.add(socket)
        }
        val abandoned = AtomicBoolean(false)
        var attempted = false
        try {
            val request = ScriptBridgeProtocol.decode(body, endpoint.proof)
            val credentials = socket.peerCredentials
            val peerDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (!acceptsPeer(credentials.pid, credentials.uid) && live() && System.nanoTime() < peerDeadline) {
                Thread.sleep(10)
            }
            check(acceptsPeer(credentials.pid, credentials.uid)) { "BRIDGE_PEER_REFUSED" }
            attempted = true
            val future = workers.submit<String> { invoke(request, abandoned) }
            sendResult(socket, input, future, abandoned)
        } catch (_: Exception) {
            abandoned.set(true)
            if (!attempted) {
                try {
                    val refusal = ScriptBridgeProtocol.failure("BRIDGE_REQUEST_OR_PEER_REFUSED") + "\n"
                    socket.outputStream.write(refusal.toByteArray(Charsets.UTF_8))
                    socket.outputStream.flush()
                } catch (_: java.io.IOException) {
                    // Peer already closed; no dispatch occurred.
                }
            }
            // No request body, endpoint proof or exception text is logged.
        } finally {
            clients.remove(socket)
        }
        return true
    }

    private fun sendResult(
        socket: LocalSocket,
        input: java.io.InputStream,
        future: java.util.concurrent.Future<String>,
        abandoned: AtomicBoolean,
    ) {
        val descriptor =
            android.system.StructPollfd().apply {
                fd = socket.fileDescriptor
                events =
                    (
                        android.system.OsConstants.POLLIN or android.system.OsConstants.POLLHUP or
                            android.system.OsConstants.POLLERR
                    ).toShort()
            }
        while (!future.isDone && live()) {
            // LocalSocket's read timeout is not a portable SocketTimeoutException.
            // Poll the kernel descriptor: no readability means the peer is still waiting,
            // not EOF. A close or unexpected second request abandons only this attempt.
            if (input.available() > 0 || android.system.Os.poll(arrayOf(descriptor), 100) > 0) {
                abandoned.set(true)
                return
            }
        }
        if (!live()) {
            abandoned.set(true)
            return
        }
        val reply = future.get()
        socket.outputStream.write((reply + "\n").toByteArray(Charsets.UTF_8))
        socket.outputStream.flush()
    }

    @Synchronized
    override fun close() {
        if (!retainingExecution || !live()) {
            closeNow()
        } else if (retirement == null) {
            retirement =
                retirementWorker.scheduleWithFixedDelay({ if (!live()) closeNow() }, 250, 250, TimeUnit.MILLISECONDS)
        }
    }

    @Synchronized
    private fun closeNow() {
        if (!closed.compareAndSet(false, true)) return
        val failures = mutableListOf<java.io.IOException>()

        fun closeResource(resource: () -> Unit) {
            try {
                resource()
            } catch (error: java.io.IOException) {
                failures.add(error)
            }
        }
        if (linuxEndpoint.isInitialized()) ScriptBridgeListener.unregister(linuxEndpoint.value)
        synchronized(clients) {
            clients.toList().forEach { socket -> closeResource { socket.close() } }
            clients.clear()
        }
        retirement?.cancel(false)
        // Active gateway calls keep their own physical ownership and settle after cancellation.
        workers.shutdown()
        failures.firstOrNull()?.let { first ->
            failures.drop(1).forEach(first::addSuppressed)
            throw first
        }
    }

    private companion object {
        val retirementWorker =
            Executors.newSingleThreadScheduledExecutor {
                Thread(it, "helix-script-owner").apply {
                    isDaemon =
                        true
                }
            }
    }
}
