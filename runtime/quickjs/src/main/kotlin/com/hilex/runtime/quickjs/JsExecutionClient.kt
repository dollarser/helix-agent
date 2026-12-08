package com.hilex.runtime.quickjs

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.DeadObjectException
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Cancellation token for an execution. HXA-053 wires the Dispatcher's own signal. */
fun interface JsCancellation {
    fun isCancelled(): Boolean
}

/**
 * HXA-052 execution parameters for [JsExecutionClient.execute].
 *
 * [source] is the `helixMain` body of the §3.2 wrapper (the service assembles the full
 * program with [JsAbiAssembly]; the client pre-checks that it fits [JsExecutionLimits]
 * BEFORE assembly). [inputJsonUtf8] must be null/empty (no input → the wrapper argument
 * literal is `null`) or exactly one valid JSON document — an invalid document is
 * rejected pre-bind (REQUEST_REJECTED, no instance spawned). On [JsExecutionStatus.SUCCESS]
 * the output is the wrapper's `JSON.stringify(...)` text: exactly one JSON document,
 * re-validated by the client ([JsOutputContract]).
 *
 * Payloads above [JsProtocol.PARCEL_INLINE_MAX_BYTES] are transparently moved to
 * read-only `ParcelFileDescriptor`s by the client. [outputFile], when present, receives
 * the full result bytes (write PFD); the client re-materializes them into the returned
 * [JsExecutionResult].
 *
 * [debugInjectCrash]/[debugCrashAfterMs] arm the test-only crash seam — they are inert
 * unless both this flag and `BuildConfig.DEBUG` are set, and only instrumented tests set
 * them (HXA-053's production path never does).
 *
 * The native service admits one execution per process. This client never retries or replays an execution.
 */
data class JsExecuteParams(
    val executionId: String,
    val source: String,
    val inputJsonUtf8: ByteArray? = null,
    val limits: JsExecutionLimits = JsExecutionLimits.DEFAULTS,
    val outputFile: File? = null,
    val debugInjectCrash: Boolean = false,
    val debugCrashAfterMs: Long = CRASH_SEAM_DEFAULT_DELAY_MS,
    val nativeAccess: Boolean = false,
    val toolBridge: com.hilex.tools.framework.HostToolBridge? = null,
) {
    companion object {
        const val CRASH_SEAM_DEFAULT_DELAY_MS: Long = 250L
    }
}

/**
 * HXA-051 main-process client for the QuickJS execution protocol (doc 03 §4).
 *
 * One [execute] call = one execution = one unique `bindIsolatedService` instance
 * ([JsInstanceName] derived from the execution ID). The call blocks until a stable
 * [JsExecutionResult] with exactly one status:
 *
 * - pre-flight failures (limits, sizes, non-JSON input, blank ID, pre-start cancel)
 *   are rejected BEFORE any bind, so no isolated process is spawned;
 * - a SUCCESS reply is re-validated against the output contract (exactly one JSON
 *   document, ≤ `maxOutputBytes`): a violation degrades to [JsExecutionStatus.UNKNOWN]
 *   — the client never truncates and never interprets the bytes as raw text/base64;
 * - bind failures → [JsExecutionStatus.BIND_FAILED];
 * - in-flight cancel → the client sends the interrupt transaction and reports the
 *   service's [JsExecutionStatus.INTERRUPTED] (never a blind retry);
 * - timeout → the client waits to the monotonic deadline, sends the interrupt
 *   ("timeout first interrupts"), then gives up on the Binder interaction after a 1 s
 *   grace window, unbinds, and returns [JsExecutionStatus.TIMEOUT] (system reclamation
 *   takes over; no `killProcess`/`System.exit` anywhere in this control plane);
 * - Binder death mid-execution → [JsExecutionStatus.CRASHED] (outcome unknown, no
 *   replay; a later execution uses a fresh instance);
 * - anything unclassifiable → [JsExecutionStatus.UNKNOWN]. The catch-all never returns
 *   success.
 *
 * Bind and result waits are bounded. Native cleanup keeps the executor's effect permit
 * until the original Binder death is observed; the service has an independent hard-lifetime
 * watchdog. In a kernel/runtime failure with no exit proof, cleanup deliberately stays
 * fail-closed while the outer Dispatcher may time out. No PID-based kill is sent by this client.
 */
@Suppress("TooManyFunctions") // one method per protocol phase (preflight / transport / bind / wait / finalize)
class JsExecutionClient(
    private val context: Context,
) {
    private val bindings = JsExecutionBindings()

    /** A missing live observation never establishes that an execution has stopped. */
    fun executionState(executionId: String): JsExecutionState? = bindings.state(executionId)

    @Suppress("ReturnCount", "TooGenericExceptionCaught") // one return per phase; catch-all is fail-closed
    fun execute(
        params: JsExecuteParams,
        cancellation: JsCancellation? = null,
    ): JsExecutionResult {
        val access = JsNativeAccessSettings(context)
        val revision = access.revision
        if (params.nativeAccess && !access.allows(revision)) {
            return JsExecutionResult.clientFailure(
                params.executionId,
                JsExecutionStatus.REQUEST_REJECTED,
                "QUICKJS_NATIVE_ACCESS_DISABLED: native access is disabled in Settings → Permissions & safety. " +
                    "Not executed. Use read/write/files_mkdir for workspace files, " +
                    "or access=isolated for offline computation; " +
                    "isolated code cannot access files. Do not retry native access without a user settings change.",
                params.inputJsonUtf8?.let(JsHash::sha256Hex) ?: "",
            )
        }
        val effectiveCancellation =
            JsCancellation {
                cancellation?.isCancelled() == true || (params.nativeAccess && !access.allows(revision))
            }
        return executeAuthorized(params, effectiveCancellation)
    }

    /** A fresh host may be reserved for retirement. A host claimed by another ID stays untouched. */
    @Suppress("TooGenericExceptionCaught") // A bind or malformed retirement reply cannot settle ownership.
    fun retireNativeHost(originalExecutionId: String): Boolean {
        return try {
            val bound = bindInstance(originalExecutionId, null, "", true) ?: return false
            try {
                if (bound.claimNative(originalExecutionId, JsProtocol.CODE_CLAIM_RETIREMENT)) {
                    stopNative(bound)
                    bound.dead.isObserved()
                } else {
                    false
                }
            } finally {
                unbind(bound)
            }
        } catch (_: Exception) {
            false
        }
    }

    @Suppress("ReturnCount", "TooGenericExceptionCaught") // Every transport failure retains execution truth.
    private fun executeAuthorized(
        params: JsExecuteParams,
        cancellation: JsCancellation,
    ): JsExecutionResult {
        val inputSha = params.inputJsonUtf8?.let(JsHash::sha256Hex) ?: ""
        val preflight = JsClientPreflight.preflightReject(params, cancellation, inputSha)
        if (preflight != null) return preflight

        val limits = params.limits.validate()
        val sourceBytes = params.source.toByteArray(StandardCharsets.UTF_8)
        val inputBytes = params.inputJsonUtf8
        val crashSeam = BuildConfig.DEBUG && params.debugInjectCrash
        val deadlineNanos = System.nanoTime() + limits.timeoutMs * NANOS_PER_MS

        val tempFiles = mutableListOf<File>()
        val pfdHolders = mutableListOf<ParcelFileDescriptor>()
        var bound: BoundInstance? = null
        try {
            val boundInstance = bindForExecution(params, cancellation, inputSha)
            bound = boundInstance
            requireNativeClaim(params, boundInstance, inputSha)
            val transport =
                JsTransportPreparation(
                    context,
                ).prepareTransport(params, sourceBytes, inputBytes, tempFiles, pfdHolders)
            val request =
                JsExecutionRequest(
                    executionId = params.executionId,
                    sourceUtf8 = transport.inlineSource,
                    inputJsonUtf8 = transport.inlineInput,
                    limits = limits,
                    deadlineNanos = deadlineNanos,
                )
            val envelope =
                prepareEnvelope(params, transport, sourceBytes.size, inputBytes?.size ?: 0, crashSeam)

            params.toolBridge?.let { bindToolPeer(boundInstance, it) }

            val outcome =
                bindings.observe(params.executionId, boundInstance.endpoint) {
                    awaitResult(boundInstance, request, envelope, deadlineNanos, cancellation, inputSha)
                }
            return finalizeResult(outcome, params, inputSha)
        } catch (e: JsClientFailure) {
            return e.result
        } catch (e: Throwable) {
            // Fail closed: an unexpected client-side exception (IO, protocol, OOM) is a
            // stable UNKNOWN, never a success and never an unhandled throw.
            return clientUnknown(params.executionId, inputSha, e)
        } finally {
            try {
                bound?.let(::release)
            } finally {
                pfdHolders.forEach { it.closeQuietly() }
                tempFiles.forEach { it.delete() }
            }
        }
    }

    private fun bindForExecution(
        params: JsExecuteParams,
        cancellation: JsCancellation,
        inputSha: String,
    ): BoundInstance =
        bindInstance(params.executionId, cancellation, inputSha, params.nativeAccess)
            ?: bindFailure(
                params.executionId,
                JsExecutionStatus.BIND_FAILED,
                "bindIsolatedService failed for ${JsInstanceName.forExecution(params.executionId)}",
                inputSha,
            )

    private fun requireNativeClaim(
        params: JsExecuteParams,
        bound: BoundInstance,
        inputSha: String,
    ) {
        if (params.nativeAccess && !bound.claimNative(params.executionId, JsProtocol.CODE_CLAIM_NATIVE)) {
            bindFailure(
                params.executionId,
                JsExecutionStatus.NATIVE_HOST_BUSY,
                "Native JavaScript host is already claimed. This execution did not start.",
                inputSha,
            )
        }
    }

    /** Carries a pre-built failure result through the `finally` cleanup without a throw. */
    private class JsClientFailure(
        val result: JsExecutionResult,
    ) : RuntimeException("client failure result")

    private data class BoundInstance(
        val binder: IBinder,
        val connection: ServiceConnection,
        val dead: JsProcessDeath,
        val deathRecipient: IBinder.DeathRecipient,
    ) {
        var nativeEndpoint: IBinder? = null
        val endpoint: IBinder get() = nativeEndpoint ?: binder

        fun claimNative(
            executionId: String,
            code: Int,
        ): Boolean {
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            try {
                data.writeString(executionId)
                check(binder.transact(code, data, reply, 0)) { "Native service did not handle claim" }
                reply.readException()
                check(reply.dataAvail() >= Int.SIZE_BYTES) { "Missing native claim disposition" }
                when (reply.readInt()) {
                    JsProtocol.CLAIM_BUSY -> return false
                    JsProtocol.CLAIM_GRANTED -> nativeEndpoint = requireNotNull(reply.readStrongBinder())
                    else -> error("Invalid native claim disposition")
                }
                return true
            } finally {
                data.recycle()
                reply.recycle()
            }
        }
    }

    @Suppress("SwallowedException") // a raced death is recorded on the dead flag, not an error
    private fun bindInstance(
        executionId: String,
        cancellation: JsCancellation?,
        inputSha: String,
        nativeAccess: Boolean,
    ): BoundInstance? {
        val instanceName = JsInstanceName.forExecution(executionId)
        val connected = CountDownLatch(1)
        val binderHolder = AtomicReference<IBinder?>(null)
        val connection =
            object : ServiceConnection {
                override fun onServiceConnected(
                    name: ComponentName,
                    service: IBinder,
                ) {
                    binderHolder.set(service)
                    connected.countDown()
                }

                override fun onServiceDisconnected(name: ComponentName) {
                    binderHolder.set(null)
                    connected.countDown()
                }

                override fun onNullBinding(name: ComponentName) {
                    connected.countDown()
                }

                override fun onBindingDied(name: ComponentName) {
                    binderHolder.set(null)
                    connected.countDown()
                }
            }
        var handedOff = false
        try {
            if (!bindService(nativeAccess, instanceName, connection)) return null
            val startedAt = System.nanoTime()
            while (!connected.await(POLL_MS, TimeUnit.MILLISECONDS)) {
                if (cancellation?.isCancelled() == true) {
                    bindFailure(executionId, JsExecutionStatus.CANCELLED, "cancelled during bind", inputSha)
                }
                if (System.nanoTime() - startedAt > BIND_TIMEOUT_MS * NANOS_PER_MS) {
                    bindFailure(
                        executionId,
                        JsExecutionStatus.BIND_FAILED,
                        "service did not connect within ${BIND_TIMEOUT_MS} ms",
                        inputSha,
                    )
                }
            }
            val binder =
                binderHolder.get()
                    ?: bindFailure(
                        executionId,
                        JsExecutionStatus.BIND_FAILED,
                        "onServiceConnected delivered no binder",
                        inputSha,
                    )
            val dead = JsProcessDeath()
            val deathRecipient =
                object : IBinder.DeathRecipient {
                    override fun binderDied() {
                        dead.record()
                    }
                }
            try {
                binder.linkToDeath(deathRecipient, 0)
            } catch (e: RemoteException) {
                // linkToDeath specifically reports that the target process has already died.
                dead.record()
            }
            val instance = BoundInstance(binder, connection, dead, deathRecipient)
            handedOff = true
            return instance
        } finally {
            // execute() cannot release a binding until bindInstance returns it.
            // Cancel, timeout and callback failures before handoff still own it here.
            if (!handedOff) runCatching { context.unbindService(connection) }
        }
    }

    private fun bindService(
        nativeAccess: Boolean,
        instanceName: String,
        connection: ServiceConnection,
    ): Boolean =
        if (nativeAccess) {
            context.bindService(
                Intent(context, JsNativeExecutionService::class.java),
                Context.BIND_AUTO_CREATE,
                context.mainExecutor,
                connection,
            )
        } else {
            context.bindIsolatedService(
                Intent(context, JsExecutionService::class.java),
                Context.BIND_AUTO_CREATE,
                instanceName,
                context.mainExecutor,
                connection,
            )
        }

    /** A bind-phase failure carries a pre-built failure result through the finally cleanup. */
    private fun bindFailure(
        executionId: String,
        status: JsExecutionStatus,
        detail: String,
        inputSha: String,
    ): Nothing = throw JsClientFailure(JsExecutionResult.clientFailure(executionId, status, detail, inputSha))

    private fun release(bound: BoundInstance) {
        try {
            if (bound.nativeEndpoint != null) stopNative(bound)
        } finally {
            unbind(bound)
        }
    }

    private fun stopNative(bound: BoundInstance) {
        checkNotNull(bound.nativeEndpoint)
        bound.dead.stopAndAwait { sendControl(bound, JsProtocol.CODE_TERMINATE_NATIVE) }
    }

    private fun unbind(bound: BoundInstance) {
        runCatching { bound.binder.unlinkToDeath(bound.deathRecipient, 0) }
        runCatching { context.unbindService(bound.connection) }
    }

    /**
     * The bounded wait: worker thread blocks on the EXECUTE transact; this thread polls
     * until the monotonic deadline, watching cancellation (→ interrupt transaction) and
     * death. After the deadline a 1 s grace window lets the service's deadline-interrupt
     * reply land; then the client gives up on the Binder interaction entirely.
     */
    private fun awaitResult(
        bound: BoundInstance,
        request: JsExecutionRequest,
        envelope: JsExecutionWire.ExecuteEnvelope,
        deadlineNanos: Long,
        cancellation: JsCancellation?,
        inputSha: String,
    ): JsExecutionResult {
        val workerDone = CountDownLatch(1)
        val workerHolder = AtomicReference<Any?>(UNSTARTED)
        launchExecuteWorker(bound, request, envelope, workerDone, workerHolder)

        var interruptSent = false
        var cancelledAtNanos: Long? = null
        var giveUp = false
        val deadlineGiveUpAt = deadlineNanos + GIVE_UP_GRACE_MS * NANOS_PER_MS
        while (!giveUp && !workerDone.await(POLL_MS, TimeUnit.MILLISECONDS)) {
            val now = System.nanoTime()
            if (cancellation?.isCancelled() == true && cancelledAtNanos == null) {
                // Record caller intent even if control delivery fails. It is not exit proof.
                cancelledAtNanos = now
                if (sendInterrupt(bound)) {
                    interruptSent = true
                } else {
                    giveUp = true
                }
            }
            if (now >= deadlineNanos && !interruptSent && sendInterrupt(bound)) {
                interruptSent = true
            }
            val cancelGiveUpAt = cancelledAtNanos?.plus(CANCEL_GRACE_MS * NANOS_PER_MS) ?: Long.MAX_VALUE
            if (now >= deadlineGiveUpAt || now >= cancelGiveUpAt) giveUp = true
        }
        val outcome = workerHolder.get()
        if (outcome is DeadObjectException && !bound.dead.isObserved()) {
            // Transaction failure can beat binderDied. Only the callback proves process exit;
            // a transport failure without it remains UNKNOWN after this bounded grace.
            bound.dead.awaitObserved(GIVE_UP_GRACE_MS)
        }
        return classifyOutcome(outcome, bound, request.executionId, inputSha, cancelledAtNanos)
    }

    private fun prepareEnvelope(
        params: JsExecuteParams,
        transport: JsTransportPreparation.Transport,
        sourceSize: Int,
        inputSize: Int,
        crashSeam: Boolean,
    ) = JsExecutionWire.ExecuteEnvelope(
        sourcePfd = transport.sourcePfd,
        inputPfd = transport.inputPfd,
        outputPfd = transport.outputPfd,
        sourceTotalBytes = sourceSize,
        inputTotalBytes = inputSize.toLong(),
        flags = if (crashSeam) JsProtocol.FLAG_CRASH_INJECTION else 0,
        crashAfterMs = params.debugCrashAfterMs.toInt(),
        toolBridge = params.toolBridge?.let(JsToolBridge::hostBinder),
    )

    private fun bindToolPeer(
        bound: BoundInstance,
        bridge: com.hilex.tools.framework.HostToolBridge,
    ) {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            check(bound.endpoint.transact(JsProtocol.CODE_INFO, data, reply, 0))
            val (pid, uid) = JsExecutionWire.readInfo(reply)
            bridge.bindPeer(pid, uid)
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    /** Blocks the EXECUTE transact off the calling thread so the wait loop stays responsive. */
    @Suppress("TooGenericExceptionCaught") // worker thread boundary: every failure becomes an observable result
    private fun launchExecuteWorker(
        bound: BoundInstance,
        request: JsExecutionRequest,
        envelope: JsExecutionWire.ExecuteEnvelope,
        workerDone: CountDownLatch,
        workerHolder: AtomicReference<Any?>,
    ) {
        Thread(
            {
                try {
                    val data = Parcel.obtain()
                    val reply = Parcel.obtain()
                    try {
                        JsExecutionWire.writeExecute(data, request, envelope)
                        bound.endpoint.transact(JsProtocol.CODE_EXECUTE, data, reply, 0)
                        workerHolder.set(JsExecutionWire.readResult(reply))
                    } finally {
                        data.recycle()
                        reply.recycle()
                    }
                } catch (t: DeadObjectException) {
                    workerHolder.set(t)
                } catch (t: RemoteException) {
                    workerHolder.set(t)
                } catch (t: Throwable) {
                    workerHolder.set(t)
                } finally {
                    workerDone.countDown()
                }
            },
            "helix-js-client-execute",
        ).apply { isDaemon = true }.start()
    }

    /** Maps the worker's terminal state to the closed status set (the catch-all never succeeds). */
    private fun classifyOutcome(
        holder: Any?,
        bound: BoundInstance,
        executionId: String,
        inputSha: String,
        cancelledAtNanos: Long?,
    ): JsExecutionResult =
        when {
            holder is JsExecutionResult -> {
                holder
            }

            bound.dead.isObserved() -> {
                clientCrashed(executionId, inputSha)
            }

            holder is Throwable -> {
                clientUnknown(executionId, inputSha, holder)
            }

            cancelledAtNanos != null -> {
                JsExecutionResult.clientFailure(
                    executionId,
                    JsExecutionStatus.UNKNOWN,
                    "cancellation requested; execution reply unavailable, effects are not assumed rolled back",
                    inputSha,
                )
            }

            else -> {
                JsExecutionResult.clientFailure(
                    executionId,
                    JsExecutionStatus.TIMEOUT,
                    "no reply within deadline + ${GIVE_UP_GRACE_MS} ms grace; instance abandoned to unbind/reclamation",
                    inputSha,
                )
            }
        }

    private fun sendInterrupt(bound: BoundInstance): Boolean = sendControl(bound, JsProtocol.CODE_INTERRUPT)

    @Suppress("TooGenericExceptionCaught") // Delivery failure is unknown, not process-death evidence.
    private fun sendControl(bound: BoundInstance, code: Int): Boolean {
        val data = Parcel.obtain()
        return try {
            bound.endpoint.transact(code, data, null, IBinder.FLAG_ONEWAY)
        } catch (_: Exception) {
            false
        } finally {
            data.recycle()
        }
    }

    private fun clientCrashed(
        executionId: String,
        inputSha: String,
    ): JsExecutionResult =
        JsExecutionResult.clientFailure(
            executionId,
            JsExecutionStatus.CRASHED,
            "isolated service process died; outcome unknown — the same execution is never replayed",
            inputSha,
        )

    private fun clientUnknown(
        executionId: String,
        inputSha: String,
        error: Throwable,
    ): JsExecutionResult =
        JsExecutionResult.clientFailure(
            executionId,
            JsExecutionStatus.UNKNOWN,
            "client-side protocol failure: $error",
            inputSha,
        )

    /**
     * Materializes the full output for the caller: when an [JsExecuteParams.outputFile]
     * was provided the service wrote the result through the PFD, so the client reads the
     * file back and verifies the verified artifact (size + independently recomputed
     * SHA-256 + output contract, [JsOutputArtifact]) before reporting SUCCESS
     * (fail-closed to UNKNOWN on any mismatch — never accepted, never truncated).
     */
    private fun finalizeResult(
        result: JsExecutionResult,
        params: JsExecuteParams,
        inputSha: String,
    ): JsExecutionResult {
        if (result.status != JsExecutionStatus.SUCCESS) return result
        val outcome: JsExecutionResult =
            try {
                val bytes =
                    if (params.outputFile != null) {
                        JsBoundedOutput.read(
                            params.outputFile.absoluteFile,
                            result.outputBytes,
                            params.limits.maxOutputBytes.toLong(),
                        )
                    } else {
                        result.outputUtf8
                    }
                // Verified artifact (doc 03 §4.6/§4.8): exact size + host-side
                // SHA-256 recompute + the HXA-052 output contract (exactly one JSON
                // document within maxOutputBytes). Any mismatch degrades the SUCCESS to
                // a stable UNKNOWN — no truncation and no raw-text/base64 fallback.
                val artifactError =
                    JsOutputArtifact.verify(
                        bytes,
                        result.outputBytes,
                        result.outputSha256Hex,
                        params.limits.maxOutputBytes,
                    )
                if (artifactError != null) {
                    JsExecutionResult.clientFailure(
                        result.executionId,
                        JsExecutionStatus.UNKNOWN,
                        artifactError,
                        inputSha,
                    )
                } else {
                    JsExecutionResult(
                        executionId = result.executionId,
                        status = result.status,
                        outputUtf8 = bytes,
                        outputBytes = result.outputBytes,
                        outputSha256Hex = result.outputSha256Hex,
                        inputSha256Hex = result.inputSha256Hex,
                        detail = result.detail,
                        servicePid = result.servicePid,
                        serviceUid = result.serviceUid,
                    )
                }
            } catch (e: IOException) {
                clientUnknown(result.executionId, inputSha, e)
            }
        return outcome
    }

    companion object {
        private const val NANOS_PER_MS: Long = 1_000_000L

        /** Bounded bind/connect wait (HXA-050 probe: cold isolated starts finish well inside this). */
        const val BIND_TIMEOUT_MS: Long = 15_000L

        /** Doc 03 §4.5: after the deadline, give up on the Binder interaction after 1 s. */
        const val GIVE_UP_GRACE_MS: Long = 1_000L

        /** After an in-flight cancel interrupt, give up on the reply after 2 s. */
        const val CANCEL_GRACE_MS: Long = 2_000L

        private const val POLL_MS: Long = 50L

        /** Characters that could redirect a temp file name outside the cache directory. */

        private val UNSTARTED = Object()
    }
}

private fun ParcelFileDescriptor.closeQuietly() {
    runCatching { close() }
}
