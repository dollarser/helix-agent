package com.hilex.runtime.quickjs.tool

import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.JsonInputLimits
import com.hilex.core.model.ToolName
import com.hilex.core.model.ToolOperationClass
import com.hilex.core.model.ToolVersion
import com.hilex.runtime.quickjs.JsCancellation
import com.hilex.runtime.quickjs.JsExecuteParams
import com.hilex.runtime.quickjs.JsExecutionLimits
import com.hilex.runtime.quickjs.JsExecutionResult
import com.hilex.runtime.quickjs.JsExecutionStatus
import com.hilex.runtime.quickjs.JsHash
import com.hilex.tools.framework.CanonicalArgs
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.HostToolBridge
import com.hilex.tools.framework.Idempotency
import com.hilex.tools.framework.ToolDescriptor
import com.hilex.tools.framework.ToolDiscoveryHints
import com.hilex.tools.framework.ToolExecutor
import com.hilex.tools.framework.ToolExecutorResult
import com.hilex.tools.framework.ToolJsonBudget
import com.hilex.tools.framework.ToolOrigin
import com.hilex.tools.framework.ToolRegistry
import com.hilex.tools.framework.withModelInputShape
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.nio.charset.StandardCharsets
import java.util.UUID
import kotlin.time.Duration.Companion.seconds

/**
 * The synchronous, bounded execution seam the `code_javascript_run` tool calls (HXA-053).
 *
 * Production is backed by [com.hilex.runtime.quickjs.JsExecutionClient] (the HXA-051/052
 * isolated-service protocol); tests inject a fake that returns canned [JsExecutionResult]s.
 * The contract is exactly the client's: one call = one execution = one stable
 * [JsExecutionResult] with one [JsExecutionStatus] value. The client never
 * retries and never fakes success. Concurrency is the CALLER's (the Tool Scheduler's QuickJS
 * lane) responsibility — this seam never parallelizes on its own.
 */
fun interface JsExecutor {
    fun execute(
        params: JsExecuteParams,
        cancellation: JsCancellation?,
    ): JsExecutionResult
}

/**
 * The `code_javascript_run` built-in tool (roadmap HXA-053): runs Agent-generated JavaScript
 * in a fresh QuickJS engine in the isolated or native process and backfills the bounded JSON result.
 *
 * Contract (doc 03 §4.1 / §5, mobile-tool-orchestration §3.1):
 * - [ToolOperationClass.CODE_EXECUTION]: current session effect rules determine approval.
 *   Required approval binds the exact call and never comes from model output.
 * - [ExecutionTargetType.LOCAL_QUICKJS]: the non-reentrant QuickJS engine is serialized by
 *   the host scheduler. Physical capacity and original execution ownership govern admission;
 *   code and file effects do not introduce a global execution lock.
 * - The model supplies `code`, optional JSON `input` and optional `access`. The executor
 *   applies [JsExecutionLimits.DEFAULTS] for both execution modes.
 *
 * [JsExecutionStatus] maps to the dispatcher's stable ToolResult semantics:
 * SUCCESS → a bounded JSON result; TIMEOUT → the dispatcher timeout; CANCELLED → the
 * dispatcher cancellation; every other non-success is a stable failure that never claims
 * success. Each attempt also emits a bounded, redacted [JsExecutionResult]-derived audit block
 * (source/output SHA-256, input summary, applied limits, terminal status — doc 03 §4.8).
 */
@Suppress("TooManyFunctions") // one helper per schema / result-mapping concern
object CodeJavascriptRunTool {
    const val NAME: String = "code_javascript_run"

    const val VERSION: Int = 1

    /** The §4.1 source limit, expressed as a coarse validation-time code-point ceiling. */
    private const val MAX_SOURCE_CODE_POINTS: Long = JsExecutionLimits.DEFAULT_MAX_SOURCE_BYTES.toLong()

    /** Model-visible error detail is bounded well below the client's own 2048-char cap. */
    private const val MAX_DETAIL_CHARS: Int = 512

    /**
     * Runs a JavaScript function body with optional input and access mode. The result
     * contains the serialized JSON document and its UTF-8 byte length.
     */
    fun descriptor(): ToolDescriptor =
        ToolDescriptor(
            name = ToolName(NAME),
            version = ToolVersion(VERSION),
            description =
                "Fresh QuickJS function body; await or return promises. Access defaults to settings. " +
                    "With native enabled (app permissions), call APIs directly: " +
                    "return native.java.staticField('android.os.Build','MODEL'); " +
                    "For opaque handles use native.java.call(native.android.context,'getPackageName'). " +
                    "native.java: create(type,types=[],args=[]), call, " +
                    "staticCall(type,method,types=[],args=[]), field, staticField. " +
                    "Use exact Java types (java.lang.String, int). native.files: " +
                    "readText/writeText/list/mkdirs/delete; " +
                    "native.net.request(url,method='GET',body=null,headers={}). " +
                    "Delegate other Helix tools with hilex.call or await hilex.callAsync: " +
                    "const r=hilex.call('read',{path,offset,maxBytes:131072}); " +
                    "if(r.status!=='SUCCEEDED') throw Error(JSON.stringify(r)); const page=r.output; " +
                    "use page.text, page.nextOffset, page.eof. Reduce maxBytes for escape-heavy text. " +
                    "write creates, write(append=true) appends, edit replaces. Compare small " +
                    "readbacks in one window. " +
                    "10 s, 256 KiB JSON request/reply and output, 64 MiB JS heap.",
            inputSchema = inputSchema(),
            outputSchema = outputSchema(),
            operationClass = ToolOperationClass.CODE_EXECUTION,
            // Framework hard bound, comfortably above the isolated client's own bounded
            // duration (10 s wall + bounded bind/grace) so the client — not the dispatcher —
            // is what settles the QuickJS deadline.
            timeout = 45.seconds,
            // result (≤ 256 KiB JSON document) + the small metadata headroom.
            maxOutputBytes =
                JsExecutionLimits.DEFAULT_MAX_OUTPUT_BYTES.toLong() + 16L * 1024L,
            requiredCapabilities = emptySet(),
            idempotency = Idempotency.NON_IDEMPOTENT,
            executionTarget = ExecutionTargetType.LOCAL_QUICKJS,
            origin = ToolOrigin.BuiltInOrigin,
            discovery = ToolDiscoveryHints(category = "code"),
        ).withModelInputShape(fieldDescriptions = true)

    private fun inputSchema(): JsonObject =
        buildJsonObject {
            put("type", JsonPrimitive("object"))
            put(
                "properties",
                buildJsonObject {
                    put("access", accessSchema())
                    put(
                        "code",
                        buildJsonObject {
                            put("type", JsonPrimitive("string"))
                            put("maxLength", JsonPrimitive(MAX_SOURCE_CODE_POINTS))
                            put(
                                "description",
                                JsonPrimitive(
                                    "JavaScript function body, up to 256 KiB of UTF-8 source. Read the " +
                                        "variable `input` and `return` a JSON-" +
                                        "serializable value.",
                                ),
                            )
                        },
                    )
                    put(
                        "input",
                        buildJsonObject {
                            put(
                                "description",
                                JsonPrimitive(
                                    "Any JSON value (up to 2 MiB). Omitted or explicit null gives " +
                                        "the script `input === null`.",
                                ),
                            )
                        },
                    )
                },
            )
            put("required", JsonArray(listOf(JsonPrimitive("code"))))
            put("additionalProperties", JsonPrimitive(false))
        }

    private fun accessSchema(): JsonObject =
        buildJsonObject {
            put("type", "string")
            put("enum", JsonArray(listOf(JsonPrimitive("isolated"), JsonPrimitive("native"))))
            put(
                "description",
                "Omit to use the Runtime setting. Mode native uses the app UID for the entire script; " +
                    "isolated uses a separate UID.",
            )
        }

    private fun outputSchema(): JsonObject =
        buildJsonObject {
            put("type", JsonPrimitive("object"))
            put(
                "properties",
                buildJsonObject {
                    put(
                        "result",
                        buildJsonObject {
                            put("type", JsonPrimitive("string"))
                            put(
                                "description",
                                JsonPrimitive("The JSON document the code returned (stringified)."),
                            )
                        },
                    )
                    put(
                        "outputBytes",
                        buildJsonObject {
                            put("type", JsonPrimitive("integer"))
                            put("description", JsonPrimitive("Byte length of `result`."))
                        },
                    )
                },
            )
            put(
                "required",
                JsonArray(listOf(JsonPrimitive("result"), JsonPrimitive("outputBytes"))),
            )
            put("additionalProperties", JsonPrimitive(false))
        }

    /** The implementation bound to [descriptor]; [runner] is the execution seam (production or fake). */
    fun executor(runner: JsExecutor): ToolExecutor =
        object : ToolExecutor {
            override val supportsCooperativeCancellation = true

            override fun execute(call: ExecutableToolCall): ToolExecutorResult {
                if (call.cancel.isCancelled()) {
                    return ToolExecutorResult.CancelledWithEffectTruth(
                        "Cancelled before JavaScript execution started.",
                        sideEffectFree = true,
                        requiresReview = false,
                    )
                }
                return executeOnce(runner, call)
            }
        }

    /**
     * One execution attempt. Absent `input` → null (no input); present `input` → exactly one
     * canonicalized JSON document. The §4.1 limits are the fixed [JsExecutionLimits.DEFAULTS] —
     * never model arguments. A fresh id per attempt: the isolated instance is one-shot and its
     * reclamation is asynchronous, so reusing an id (e.g. the toolCallId) across a retry could
     * rebind a not-yet-reclaimed instance. The id is internal (never bound into the approval
     * hash), so it is free to be random.
     */
    private fun executeOnce(
        runner: JsExecutor,
        call: ExecutableToolCall,
    ): ToolExecutorResult {
        val code =
            (call.args["code"] as? JsonPrimitive)?.content
                ?: return ToolExecutorResult.Failed("invalid 'code_javascript_run' arguments: 'code' must be a string")
        val inputBytes: ByteArray? =
            call.args["input"]?.let { CanonicalArgs.canonicalize(it).toByteArray(StandardCharsets.UTF_8) }
        val nativeAccess = (call.args["access"] as? JsonPrimitive)?.content == "native"
        val bridge = call.hostToolBridge?.let(::ExecutionBridge)
        val limits = JsExecutionLimits.DEFAULTS
        val params =
            JsExecuteParams(
                executionId = UUID.randomUUID().toString(),
                source = code,
                inputJsonUtf8 = inputBytes,
                limits = limits,
                nativeAccess = nativeAccess,
                toolBridge = bridge,
            )
        val result =
            try {
                runner.execute(params, JsCancellation { call.cancel.isCancelled() })
            } finally {
                bridge?.finish()
            }
        val effectful = nativeAccess || bridge?.attempted == true
        val childCount = if (bridge == null) 0 else bridge.admittedChildCount
        val audit = executionDetail(result, code, inputBytes, limits, nativeAccess, childCount)
        // The isolated engine acknowledges an in-flight interrupt as INTERRUPTED. Only the
        // live caller cancellation signal authorizes interpreting that acknowledgement as Stop.
        return if (result.status == JsExecutionStatus.INTERRUPTED && call.cancel.isCancelled()) {
            ToolExecutorResult.CancelledWithEffectTruth(
                detail = "JavaScript execution was cancelled; check any native or delegated effects.",
                sideEffectFree = !effectful,
                requiresReview = effectful,
                auditDetail = audit,
            )
        } else {
            mapResult(result, audit, effectful)
        }
    }

    /** Registers both the contract and the implementation in the given registries. */
    fun register(
        registry: ToolRegistry,
        runner: JsExecutor,
    ) {
        val d = descriptor()

        registry.register(d, executor(runner))
    }

    /**
     * Maps the closed set of [JsExecutionResult] to the dispatcher's stable ToolResult
     * semantics (the catch-all never returns success).
     */
    private fun mapResult(
        result: JsExecutionResult,
        audit: JsonObject,
        effectful: Boolean,
    ): ToolExecutorResult =
        when (result.status) {
            JsExecutionStatus.SUCCESS -> {
                successResult(result, audit)
            }

            JsExecutionStatus.TIMEOUT -> {
                ToolExecutorResult.TimedOutWithEffectTruth(
                    detail =
                        "JavaScript execution exceeded its deadline; check any native or delegated effects.",
                    sideEffectFree = !effectful,
                    requiresReview = effectful,
                    auditDetail = audit,
                )
            }

            JsExecutionStatus.CANCELLED -> {
                ToolExecutorResult.CancelledWithEffectTruth(
                    detail = "JavaScript execution was cancelled; check any native or delegated effects.",
                    sideEffectFree = !effectful,
                    requiresReview = effectful,
                    auditDetail = audit,
                )
            }

            else -> {
                failureResult(result, audit, effectful)
            }
        }

    /** SUCCESS → the bounded JSON result (the only success path). */
    private fun successResult(
        result: JsExecutionResult,
        audit: JsonObject,
    ): ToolExecutorResult.Completed {
        val text = String(result.outputUtf8, StandardCharsets.UTF_8)
        return ToolExecutorResult.Completed(
            output =
                buildJsonObject {
                    put("result", JsonPrimitive(text))
                    put("outputBytes", JsonPrimitive(result.outputBytes))
                },
            auditDetail = audit,
            modelContent = modelResult(text),
        )
    }

    private fun modelResult(text: String): JsonObject {
        val decoded =
            try {
                JsonInputLimits.requireSafeNesting(text)
                buildJsonObject { put("result", Json.parseToJsonElement(text)) }
            } catch (_: IllegalArgumentException) {
                null
            }
        return decoded?.takeIf { ToolJsonBudget.violation(it) == null }
            ?: buildJsonObject { put("result", JsonPrimitive(text)) }
    }

    /** Any non-success, non-timeout, non-cancelled status → a stable failure (never a fake success). */
    private fun failureResult(
        result: JsExecutionResult,
        audit: JsonObject,
        effectful: Boolean,
    ): ToolExecutorResult.Failed {
        val (detail, sideEffectFree) = failureSpec(result)
        val rejectedBeforeExecution =
            result.status in
                setOf(
                    JsExecutionStatus.REQUEST_REJECTED,
                    JsExecutionStatus.BIND_FAILED,
                    JsExecutionStatus.NATIVE_HOST_BUSY,
                )
        return ToolExecutorResult.Failed(
            detail,
            sideEffectFree = sideEffectFree && (!effectful || rejectedBeforeExecution),
            auditDetail = audit,
        )
    }

    /** The (model-visible message, confirmed side-effect-free?) for each failure status. */
    private fun failureSpec(result: JsExecutionResult): Pair<String, Boolean> =
        when (result.status) {
            JsExecutionStatus.INTERRUPTED -> {
                "JavaScript execution was interrupted before it could finish." to true
            }

            JsExecutionStatus.OOM -> {
                "JavaScript execution ran out of memory (heap limit 64 MiB)." to true
            }

            JsExecutionStatus.JS_ERROR -> {
                "JavaScript error: ${boundedDetail(result.detail)}" to true
            }

            JsExecutionStatus.OUTPUT_LIMIT -> {
                "JavaScript output exceeded the 256 KiB output limit." to true
            }

            JsExecutionStatus.CRASHED -> {
                "The isolated JavaScript process crashed before the result could be recovered." to false
            }

            JsExecutionStatus.REQUEST_REJECTED -> {
                "JavaScript request was rejected before execution: ${boundedDetail(result.detail)}" to true
            }

            JsExecutionStatus.NATIVE_HOST_BUSY -> {
                "Native JavaScript host is busy. This execution did not start." to true
            }

            JsExecutionStatus.BIND_FAILED -> {
                "Could not start the isolated JavaScript executor." to true
            }

            JsExecutionStatus.UNKNOWN -> {
                "The JavaScript execution result is unknown; nothing was verified." to false
            }

            // SUCCESS / TIMEOUT / CANCELLED are handled by [mapResult] before this point; reaching
            // them here would be a routing bug — fail closed, never map a failure to a success.
            else -> {
                error("failureSpec called for a non-failure status: ${result.status}")
            }
        }

    /**
     * The bounded, REDACTED §4.8 execution audit block (doc 03 §4.8): source SHA-256, input
     * summary (size + hash, never the body), the applied limits, the terminal JS status and the
     * output SHA-256. No code or input body ever enters it.
     */
    private fun executionDetail(
        result: JsExecutionResult,
        code: String,
        inputBytes: ByteArray?,
        limits: JsExecutionLimits,
        nativeAccess: Boolean,
        childCount: Int?,
    ): JsonObject =
        buildJsonObject {
            put("status", JsonPrimitive(result.status.name))
            put("access", if (nativeAccess) "native" else "isolated")
            childCount?.let { put("admittedChildCount", it) }
            put("executionId", result.executionId)
            put("servicePid", result.servicePid)
            put("sourceSha256", JsonPrimitive(JsHash.sha256Utf8(code)))
            put("sourceBytes", JsonPrimitive(code.toByteArray(StandardCharsets.UTF_8).size.toLong()))
            put("inputBytes", JsonPrimitive((inputBytes?.size ?: 0).toLong()))
            put("inputSha256", JsonPrimitive(inputBytes?.let(JsHash::sha256Hex) ?: ""))
            put("outputBytes", JsonPrimitive(result.outputBytes))
            put("outputSha256", JsonPrimitive(result.outputSha256Hex))
            put(
                "limits",
                buildJsonObject {
                    put("timeoutMs", JsonPrimitive(limits.timeoutMs))
                    put("memoryBytes", JsonPrimitive(limits.memoryBytes))
                    put("maxSourceBytes", JsonPrimitive(limits.maxSourceBytes.toLong()))
                    put("maxInputBytes", JsonPrimitive(limits.maxInputBytes.toLong()))
                    put("maxOutputBytes", JsonPrimitive(limits.maxOutputBytes.toLong()))
                },
            )
            // The service identity is present (>= 0) only when an isolated instance actually ran.
            put("isolated", JsonPrimitive(!nativeAccess && result.serviceUid >= 0))
        }

    /** Bounds the engine detail for the model-visible message (never the audit, which keeps it raw). */
    private fun boundedDetail(detail: String): String {
        val trimmed = detail.trim()
        return if (trimmed.length <= MAX_DETAIL_CHARS) trimmed else trimmed.take(MAX_DETAIL_CHARS) + "…"
    }
}

/** Serializes child admission with final effect accounting, not with child execution or cancellation. */
private class ExecutionBridge(
    private val host: HostToolBridge,
) : HostToolBridge by host {
    private var finished = false
    var attempted = false
        private set

    override fun request(json: String): String {
        synchronized(this) {
            check(!finished) { "BRIDGE_CLOSED" }
            attempted = true
        }
        return host.request(json)
    }

    @Synchronized fun finish() {
        finished = true
    }
}
