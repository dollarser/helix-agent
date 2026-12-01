package com.helix.runtime.quickjs

import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.Process
import app.cash.zipline.InterruptHandler
import app.cash.zipline.QuickJs
import app.cash.zipline.QuickJsException
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * HXA-052 production QuickJS execution service (architecture doc local-code-execution
 * §2.2/§3/§4). HXA-051's raw-evaluate path evolved into the §3.2 IIFE wrapper ABI
 * (assembled by [JsAbiAssembly]): the caller's source is the `helixMain` body, the
 * input enters as a host-encoded string literal argument (never a global), and the
 * result is always the `JSON.stringify(...)` text — a JSON document.
 *
 * Process model (doc 03 §2.2): `isolatedProcess=true`, `exported=false`,
 * `stopWithTask=false`, no permissions, no host bridge. Every execution binds a UNIQUE
 * instance through `Context.bindIsolatedService` with an instance name derived from the
 * execution ID ([JsInstanceName]); each instance serves EXACTLY ONE execution for its
 * lifetime (one-shot slot), so no QuickJS state is ever shared across tasks (doc 03 §4.1).
 *
 * Execution control (doc 03 §4): a brand-new `QuickJs` instance is created ON THE
 * DEDICATED EXECUTION THREAD (native stack 16 MiB) — the thread-baseline constraint
 * pinned by ADR-0015 — with `memoryLimit` (default 64 MiB) and an `InterruptHandler`
 * (monotonic deadline + client interrupt flag) set before `evaluate`, and closed on
 * the same thread.
 *
 * Isolated executions use interrupt/deadline and unbind + system reclamation. The explicit
 * native subclass additionally has a private-process watchdog: blocked Java calls or Binder
 * starvation cannot disable its hard lifetime deadline. Native process termination does not
 * roll back effects. The separate DEBUG crash-injection seam is only for device tests.
 */
open class JsExecutionService : Service() {
    protected open val nativeAccess: Boolean = false
    private val nativeWatchdog by lazy {
        if (nativeAccess) {
            check(android.app.Application.getProcessName() == packageName + ":helix_js_native")
            JsNativeWatchdog(45_000L) { Process.killProcess(Process.myPid()) }.also { it.start() }
        } else {
            null
        }
    }
    private val binder by lazy {
        val watchdog = nativeWatchdog
        if (watchdog == null) {
            ExecutionBinder(null, null)
        } else {
            JsNativeClaimBinder(watchdog) { owner -> ExecutionBinder(this, watchdog, owner) }
        }
    }

    override fun onBind(intent: Intent): IBinder = binder

    /**
     * One instance per bound `bindIsolatedService` call; one execution per instance.
     * The binder (and therefore this class) lives in the isolated process.
     */
    @Suppress("TooManyFunctions") // one method per protocol phase
    private class ExecutionBinder(
        private val nativeContext: android.content.Context?,
        private val nativeWatchdog: JsNativeWatchdog?,
        private val owner: String? = null,
    ) : Binder() {
        private val slot = AtomicReference<SlotState>(SlotState.IDLE)
        private val interruptRequested = AtomicBoolean(false)

        @Volatile private var executionId: String? = null

        @Volatile private var worker: Thread? = null

        @Volatile private var enteredEvaluation = false

        private fun state(id: String?): JsExecutionState? =
            when {
                id == null || id != executionId -> null
                worker?.state == Thread.State.TERMINATED -> JsExecutionState.FINISHED
                slot.get() == SlotState.DONE && worker == null -> JsExecutionState.FINISHED
                enteredEvaluation -> JsExecutionState.EVALUATING
                else -> JsExecutionState.PREPARING
            }

        @Suppress("TooGenericExceptionCaught") // fail-closed: never let a transaction failure kill the process
        override fun onTransact(
            code: Int,
            data: Parcel,
            reply: Parcel?,
            flags: Int,
        ): Boolean =
            when (code) {
                JsProtocol.CODE_TERMINATE_NATIVE -> {
                    check(nativeContext != null && Binder.getCallingUid() == Process.myUid())
                    check(android.app.Application.getProcessName() == nativeContext.packageName + ":helix_js_native")
                    requireNotNull(nativeWatchdog).requestStop()
                    true
                }

                JsProtocol.CODE_STATE -> {
                    requireNotNull(reply).writeString(state(data.readString())?.name)
                    true
                }

                JsProtocol.CODE_INFO -> {
                    val r = requireNotNull(reply) { "INFO reply parcel is null" }
                    JsExecutionWire.writeInfo(r, Process.myPid(), Process.myUid())
                    true
                }

                JsProtocol.CODE_EXECUTE -> {
                    val r = requireNotNull(reply) { "EXECUTE reply parcel is null" }
                    try {
                        handleExecute(data, r, interruptRequested)
                    } catch (t: Throwable) {
                        // Defensive backstop: the reply must ALWAYS carry a stable status.
                        // An unexpected failure degrades to UNKNOWN, never to success.
                        JsExecutionWire.writeResult(
                            r,
                            JsExecutionResult.serviceFailure(
                                executionId = "",
                                status = JsExecutionStatus.UNKNOWN,
                                detail = "service internal failure: $t",
                                inputSha256Hex = "",
                                servicePid = Process.myPid(),
                                serviceUid = Process.myUid(),
                            ),
                        )
                    }
                    true
                }

                JsProtocol.CODE_INTERRUPT -> {
                    interruptRequested.set(true)
                    true
                }

                else -> {
                    super.onTransact(code, data, reply, flags)
                }
            }

        @Suppress("ReturnCount", "TooGenericExceptionCaught") // one return per distinct rejection path
        private fun handleExecute(
            data: Parcel,
            reply: Parcel,
            interruptRequested: AtomicBoolean,
        ) {
            val (request, envelope) =
                runCatching { JsExecutionWire.readExecute(data) }
                    .getOrElse { t: Throwable ->
                        replyWith(reply, JsExecutionStatus.REQUEST_REJECTED, "malformed EXECUTE parcel: $t", "", null)
                        return
                    }
            envelope.use {
                if (owner != null && request.executionId != owner) {
                    replyWith(reply, JsExecutionStatus.REQUEST_REJECTED, "Native claim identity mismatch", "", request)
                } else {
                    executeOwnedEnvelope(request, it, reply, interruptRequested)
                }
            }
        }

        private fun executeOwnedEnvelope(
            request: JsExecutionRequest,
            envelope: JsExecutionWire.ExecuteEnvelope,
            reply: Parcel,
            interruptRequested: AtomicBoolean,
        ) {
            val rejection = JsServiceValidation.validateRequest(request, envelope)
            if (rejection != null) {
                slot.compareAndSet(SlotState.IDLE, SlotState.DONE)
                replyWith(reply, JsExecutionStatus.REQUEST_REJECTED, rejection, "", request)
                return
            }
            val acquired = slot.compareAndSet(SlotState.IDLE, SlotState.RUNNING)
            if (!acquired) {
                val reason =
                    if (slot.get() == SlotState.RUNNING) {
                        "instance busy"
                    } else {
                        "instance already used; bind a new instance name"
                    }
                replyWith(reply, JsExecutionStatus.REQUEST_REJECTED, reason, "", request)
                return
            }
            executionId = request.executionId
            // Arm before reading payloads or entering Java/native code; invalid later payloads
            // must not leave an unbounded private process either.
            nativeWatchdog?.shortenTo(request.deadlineNanos + 2_000_000_000L)
            runPayloadAndExecute(request, envelope, reply, interruptRequested)
        }

        @Suppress("TooGenericExceptionCaught") // payload read must fail closed on any I/O error
        private fun runPayloadAndExecute(
            request: JsExecutionRequest,
            envelope: JsExecutionWire.ExecuteEnvelope,
            reply: Parcel,
            interruptRequested: AtomicBoolean,
        ) {
            var sourcePfd: ParcelFileDescriptor? = null
            var inputPfd: ParcelFileDescriptor? = null
            var outputPfd: ParcelFileDescriptor? = null
            try {
                sourcePfd = envelope.sourcePfd
                inputPfd = envelope.inputPfd
                outputPfd = envelope.outputPfd
                val sourceBytes: ByteArray
                val inputBytes: ByteArray
                try {
                    sourceBytes =
                        if (sourcePfd != null) {
                            readBounded(sourcePfd, envelope.sourceTotalBytes.toLong())
                        } else {
                            request.sourceUtf8
                        }
                    inputBytes =
                        if (inputPfd != null) readBounded(inputPfd, envelope.inputTotalBytes) else request.inputJsonUtf8
                } catch (t: Throwable) {
                    replyWith(
                        reply,
                        JsExecutionStatus.REQUEST_REJECTED,
                        "payload unreadable: $t",
                        "",
                        request,
                    )
                    return
                }
                val payloadError = JsServiceValidation.validatePayload(sourceBytes, inputBytes)
                if (payloadError != null) {
                    replyWith(reply, JsExecutionStatus.REQUEST_REJECTED, payloadError, "", request)
                    return
                }
                if ((envelope.flags and JsProtocol.FLAG_CRASH_INJECTION) != 0) {
                    startCrashSeam(envelope.crashAfterMs)
                }
                val executed =
                    runOnExecutionThread(
                        request,
                        sourceBytes,
                        inputBytes,
                        outputPfd,
                        interruptRequested,
                        envelope.toolBridge,
                    )
                replyWith(reply, executed.status, executed.detail, JsHash.sha256Hex(inputBytes), request, executed)
            } finally {
                markUsed()
                sourcePfd?.closeQuietly()
                inputPfd?.closeQuietly()
                outputPfd?.closeQuietly()
            }
        }

        private fun replyWith(
            reply: Parcel,
            status: JsExecutionStatus,
            detail: String,
            inputSha256Hex: String,
            request: JsExecutionRequest?,
            executed: JsExecutionResult? = null,
        ) {
            val result =
                executed
                    ?: JsExecutionResult.serviceFailure(
                        executionId = request?.executionId ?: "",
                        status = status,
                        detail = detail,
                        inputSha256Hex = inputSha256Hex,
                        servicePid = Process.myPid(),
                        serviceUid = Process.myUid(),
                    )
            JsExecutionWire.writeResult(reply, result)
        }

        private fun markUsed() {
            slot.set(SlotState.DONE)
        }

        /** Reads exactly [totalBytes] bytes from a read-only PFD; fails on truncation. */
        private fun readBounded(
            pfd: ParcelFileDescriptor,
            totalBytes: Long,
        ): ByteArray {
            val buffer = ByteArray(PFD_READ_CHUNK_BYTES)
            val out = ByteArrayOutputStream(totalBytes.toInt())
            var remaining = totalBytes
            ParcelFileDescriptor.AutoCloseInputStream(pfd).use { input ->
                while (remaining > 0) {
                    val n = input.read(buffer, 0, minOf(buffer.size, remaining.toInt()))
                    if (n < 0) throw IOException("payload truncated: declared $totalBytes bytes, stream ended early")
                    out.write(buffer, 0, n)
                    remaining -= n
                }
            }
            return out.toByteArray()
        }

        /**
         * Runs the whole QuickJS lifecycle on a dedicated execution thread (ADR-0015
         * thread-baseline constraint: create, evaluate and close on the SAME thread).
         *
         * The thread's native stack is 16 MiB (HXA-050 verified value, comfortably above
         * Zipline's 6 MiB minimum) so a JS `stack overflow` terminates as a JS-level
         * [QuickJsException] instead of a process crash. The wall-time deadline is
         * enforced by the interrupt handler (monotonic clock), so the join is bounded:
         * `timeoutMs + EXECUTION_JOIN_GRACE_MS`.
         */
        @Suppress("ReturnCount", "TooGenericExceptionCaught") // one return per terminal state; thread boundary
        private fun runOnExecutionThread(
            request: JsExecutionRequest,
            sourceBytes: ByteArray,
            inputBytes: ByteArray,
            outputPfd: ParcelFileDescriptor?,
            interruptRequested: AtomicBoolean,
            toolBridge: android.os.IBinder?,
        ): JsExecutionResult {
            val resultHolder = AtomicReference<JsExecutionResult?>(null)
            val errorHolder = AtomicReference<Throwable?>(null)
            val thread =
                Thread(
                    null,
                    {
                        try {
                            resultHolder.set(
                                execute(request, sourceBytes, inputBytes, outputPfd, interruptRequested, toolBridge),
                            )
                        } catch (t: Throwable) {
                            errorHolder.set(t)
                        }
                    },
                    EXECUTION_THREAD_NAME,
                    EXECUTION_THREAD_STACK_BYTES,
                )
            worker = thread
            thread.start()
            try {
                thread.join(request.limits.timeoutMs + EXECUTION_JOIN_GRACE_MS)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
            }
            val error = errorHolder.get()
            if (error != null) {
                // A Java StackOverflowError here means Zipline's JS→JVM value conversion
                // overflowed on a cyclic/too-deep result — the output-contract rejection
                // of doc 03 §4.6, not a JS-level error (JS stack overflow is a
                // QuickJsException and stays JS_ERROR).
                val status =
                    if (error is StackOverflowError) JsExecutionStatus.OUTPUT_LIMIT else JsExecutionStatus.UNKNOWN
                val detail =
                    if (error is StackOverflowError) {
                        "result is not JSON-encodable (circular or too deep)"
                    } else {
                        "execution thread failure: $error"
                    }
                return JsExecutionResult.serviceFailure(
                    executionId = request.executionId,
                    status = status,
                    detail = detail,
                    inputSha256Hex = JsHash.sha256Hex(inputBytes),
                    servicePid = Process.myPid(),
                    serviceUid = Process.myUid(),
                )
            }
            val result = resultHolder.get()
            if (result != null) return result
            // The deadline-driven interrupt must have fired long before this join bound;
            // if the thread is somehow still running the instance is abandoned to
            // unbind/reclamation (never killed from here).
            return JsExecutionResult.serviceFailure(
                executionId = request.executionId,
                status = JsExecutionStatus.TIMEOUT,
                detail = "execution thread did not return after interrupt grace",
                inputSha256Hex = JsHash.sha256Hex(inputBytes),
                servicePid = Process.myPid(),
                serviceUid = Process.myUid(),
            )
        }

        /** The QuickJS lifecycle itself; MUST run on the dedicated execution thread. */
        @Suppress("ReturnCount") // one return per distinct assembly/delivery outcome
        private fun execute(
            request: JsExecutionRequest,
            sourceBytes: ByteArray,
            inputBytes: ByteArray,
            outputPfd: ParcelFileDescriptor?,
            interruptRequested: AtomicBoolean,
            toolBridge: android.os.IBinder?,
        ): JsExecutionResult {
            // HXA-052 ABI: the caller's source is the helixMain body; the program that
            // actually runs is the §3.2 wrapper (input as host-encoded literal argument,
            // result as JSON.stringify text). The payload was validated just before
            // (source UTF-8, input JSON), so the decodes below are total.
            val program =
                JsAbiAssembly.build(
                    userSource = String(sourceBytes, StandardCharsets.UTF_8),
                    inputLiteral = JsAbiAssembly.inputLiteral(inputBytes),
                    maxOutputBytes = request.limits.maxOutputBytes,
                )
            // Bounded-after-assembly check: the §4.1 source/input limits must keep the
            // WHOLE evaluated program under control, not just the user source.
            if (program.toByteArray(StandardCharsets.UTF_8).size >
                JsAbiAssembly.maxWrappedBytes(request.limits.maxSourceBytes, request.limits.maxInputBytes)
            ) {
                return JsExecutionResult.serviceFailure(
                    executionId = request.executionId,
                    status = JsExecutionStatus.REQUEST_REJECTED,
                    detail = "assembled program exceeds the bounded size for the given limits",
                    inputSha256Hex = JsHash.sha256Hex(inputBytes),
                    servicePid = Process.myPid(),
                    serviceUid = Process.myUid(),
                )
            }
            val js = QuickJs.create()
            val session = JsToolBridge.Session(toolBridge)
            try {
                js.memoryLimit = request.limits.memoryBytes
                var evaluatingUserProgram = false
                js.interruptHandler =
                    InterruptHandler {
                        if (evaluatingUserProgram && !enteredEvaluation) enteredEvaluation = true
                        interruptRequested.get() || System.nanoTime() >= request.deadlineNanos
                    }
                nativeContext?.let { context ->
                    JsNativeHost.install(js, context, request.deadlineNanos, interruptRequested, session)
                }
                session.install(js, ownsChannel = nativeContext == null)
                evaluatingUserProgram = true
                js.evaluate(program, JS_FILE_NAME)
                enteredEvaluation = true
                val value = JsPromiseResult.await(js, session, request.deadlineNanos, interruptRequested)
                return deliverResult(request, inputBytes, outputPfd, value)
            } catch (e: JsPromiseResult.Stopped) {
                return JsExecutionResult.serviceFailure(
                    request.executionId,
                    e.status,
                    e.status.name,
                    JsHash.sha256Hex(inputBytes),
                    Process.myPid(),
                    Process.myUid(),
                )
            } catch (e: QuickJsException) {
                return classifyEngineError(request, inputBytes, interruptRequested, e)
            } finally {
                try {
                    session.close()
                } finally {
                    js.close()
                }
            }
        }

        /** Encodes the evaluated value and delivers it (inline or through the output PFD). */
        @Suppress("ReturnCount") // one return per distinct delivery outcome
        private fun deliverResult(
            request: JsExecutionRequest,
            inputBytes: ByteArray,
            outputPfd: ParcelFileDescriptor?,
            value: Any?,
        ): JsExecutionResult {
            val encoded: ByteArray =
                try {
                    JsResultJson.encode(value)
                } catch (e: JsResultJson.EncodingFailure) {
                    return outputLimit(request, inputBytes, "result is not JSON-encodable: ${e.message}")
                }
            if (encoded.size > request.limits.maxOutputBytes) {
                return outputLimit(
                    request,
                    inputBytes,
                    "output ${encoded.size} exceeds maxOutputBytes ${request.limits.maxOutputBytes}",
                )
            }
            if (outputPfd == null && encoded.size > JsProtocol.PARCEL_INLINE_MAX_BYTES) {
                // No output PFD and the result cannot ride the inline parcel cap:
                // fail closed — never silently truncate (doc 03 §4.6).
                return outputLimit(
                    request,
                    inputBytes,
                    "output ${encoded.size} exceeds the inline parcel cap " +
                        "${JsProtocol.PARCEL_INLINE_MAX_BYTES} and no output PFD was provided",
                )
            }
            if (outputPfd != null) {
                ParcelFileDescriptor.AutoCloseOutputStream(outputPfd).use { it.write(encoded) }
            }
            val inline =
                if (encoded.size <= JsProtocol.PARCEL_INLINE_MAX_BYTES) encoded else ByteArray(0)
            return JsExecutionResult(
                executionId = request.executionId,
                status = JsExecutionStatus.SUCCESS,
                outputUtf8 = inline,
                outputBytes = encoded.size.toLong(),
                outputSha256Hex = JsHash.sha256Hex(encoded),
                inputSha256Hex = JsHash.sha256Hex(inputBytes),
                detail = "",
                servicePid = Process.myPid(),
                serviceUid = Process.myUid(),
            )
        }

        private fun outputLimit(
            request: JsExecutionRequest,
            inputBytes: ByteArray,
            detail: String,
        ): JsExecutionResult =
            JsExecutionResult.serviceFailure(
                executionId = request.executionId,
                status = JsExecutionStatus.OUTPUT_LIMIT,
                detail = detail,
                inputSha256Hex = JsHash.sha256Hex(inputBytes),
                servicePid = Process.myPid(),
                serviceUid = Process.myUid(),
            )

        /**
         * Classifies a [QuickJsException] with the deadline-first rule: the watchdog's
         * timeout-interrupt and the service-side deadline land on the same monotonic
         * instant, so a deadline breach classifies as TIMEOUT even if the interrupt flag
         * is also set. Explicit cancels carry a distant deadline and therefore classify
         * as INTERRUPTED.
         *
         * HXA-052 wrapper markers: the wrapper throws the stable strings
         * [JsAbiAssembly.OUTPUT_LIMIT_MARKER] (its conservative code-unit bound) and,
         * for a cyclic result, the engine's [JsAbiAssembly.CIRCULAR_RESULT_MARKER]
         * from the stringify step — both reclassify as OUTPUT_LIMIT, never JS_ERROR.
         */
        private fun classifyEngineError(
            request: JsExecutionRequest,
            inputBytes: ByteArray,
            interruptRequested: AtomicBoolean,
            error: QuickJsException,
        ): JsExecutionResult {
            val deadlinePassed = System.nanoTime() >= request.deadlineNanos
            val message = error.message.orEmpty()
            val status =
                when {
                    deadlinePassed -> JsExecutionStatus.TIMEOUT
                    interruptRequested.get() -> JsExecutionStatus.INTERRUPTED
                    isOutOfMemory(error) -> JsExecutionStatus.OOM
                    message.contains(JsAbiAssembly.OUTPUT_LIMIT_MARKER) -> JsExecutionStatus.OUTPUT_LIMIT
                    message.contains(JsAbiAssembly.CIRCULAR_RESULT_MARKER) -> JsExecutionStatus.OUTPUT_LIMIT
                    else -> JsExecutionStatus.JS_ERROR
                }
            return JsExecutionResult.serviceFailure(
                executionId = request.executionId,
                status = status,
                detail = message.ifBlank { "<empty message>" },
                inputSha256Hex = JsHash.sha256Hex(inputBytes),
                servicePid = Process.myPid(),
                serviceUid = Process.myUid(),
            )
        }

        /**
         * OOM is normally the message `out of memory` (both APIs). HXA-050 pinned that on
         * API 29 a 64 MiB heap exhaustion can fail to allocate the JS Error object itself
         * and surface the SAME JS-level OOM with an EMPTY message.
         *
         * The two forms are classified by message shape: the engine's `memoryUsage`
         * counter is NOT a usable discriminator — it reports current usage, which falls
         * back to baseline (~94 KiB observed on API 29) after the failed allocation.
         *
         * HXA-052 wrapper semantics: user errors are rethrown by the wrapper as
         * NON-BLANK strings (see [JsAbiAssembly]). An engine OOM caught by the
         * wrapper's catch takes one of two paths depending on what the engine puts in
         * the catch variable: normally an Error whose message contains "out of memory"
         * (the wrapper prefixes it, the substring survives); but on API 29 a BULK
         * allocation (e.g. a 256 MiB `Array.fill`) that exhausts the heap can fail to
         * allocate the Error object itself and the catch variable is literal null —
         * the wrapper rethrows it verbatim and the host receives the EMPTY-message
         * form. Both hit this shape check. The HXA-051 raw-mode ambiguity (user
         * `throw new Error()` = empty message = OOM label) no longer exists in
         * production mode. The remaining indistinguishable cases are a user `throw ""`
         * (stringifies to empty → verbatim rethrow) and a user `throw null` (the API
         * 29 OOM surface form): both keep the OOM label — documented, accepted, and
         * pinned by the attack suite.
         */
        private fun isOutOfMemory(error: QuickJsException): Boolean {
            val message = error.message.orEmpty()
            return message.contains("out of memory", ignoreCase = true) || message.isBlank()
        }

        /**
         * TEST-ONLY crash-injection seam.
         *
         * Simulates an external crash of the isolated process (native abort, OOM-killer,
         * ANR killer) so instrumented tests can exercise the Binder-death path. It is
         * doubly gated: (1) compiled out unless [BuildConfig.DEBUG] and (2) armed only by
         * the explicit `FLAG_CRASH_INJECTION` request flag, which only instrumented tests
         * set. HXA-053's production tool path never sets the flag, and this is the ONLY
         * place in the module where `Process.killProcess` is called — it is crash
         * SIMULATION, not control flow.
         */
        private fun startCrashSeam(delayMs: Int) {
            if (!BuildConfig.DEBUG) return
            val killer =
                Thread(
                    {
                        try {
                            Thread.sleep(delayMs.coerceAtLeast(0).toLong())
                        } catch (e: InterruptedException) {
                            return@Thread
                        }
                        Process.killProcess(Process.myPid())
                    },
                    CRASH_SEAM_THREAD_NAME,
                )
            killer.isDaemon = true
            killer.start()
        }
    }

    private enum class SlotState {
        IDLE,
        RUNNING,
        DONE,
    }

    companion object {
        /** Dedicated execution thread; ADR-0015: create/evaluate/close QuickJs on it. */
        private const val EXECUTION_THREAD_NAME: String = "helix-js-execution"

        /** 16 MiB native stack (HXA-050 verified; > Zipline's 6 MiB minimum). */
        private const val EXECUTION_THREAD_STACK_BYTES: Long = 16L * 1024 * 1024

        private const val EXECUTION_JOIN_GRACE_MS: Long = 5_000L

        private const val PFD_READ_CHUNK_BYTES: Int = 8 * 1024

        private const val JS_FILE_NAME: String = "helix.js"

        private const val CRASH_SEAM_THREAD_NAME: String = "helix-js-crash-seam"
    }
}

private fun ParcelFileDescriptor.closeQuietly() {
    runCatching { close() }
}
