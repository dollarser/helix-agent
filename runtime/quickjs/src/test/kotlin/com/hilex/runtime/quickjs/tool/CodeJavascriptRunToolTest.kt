package com.hilex.runtime.quickjs.tool

import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.NoCancellation
import com.hilex.core.model.ToolOperationClass
import com.hilex.runtime.quickjs.JsCancellation
import com.hilex.runtime.quickjs.JsExecuteParams
import com.hilex.runtime.quickjs.JsExecutionLimits
import com.hilex.runtime.quickjs.JsExecutionResult
import com.hilex.runtime.quickjs.JsExecutionStatus
import com.hilex.runtime.quickjs.JsHash
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.HostToolBridge
import com.hilex.tools.framework.Idempotency
import com.hilex.tools.framework.ToolBridgeEndpoint
import com.hilex.tools.framework.ToolExecutorResult
import com.hilex.tools.framework.ToolOrigin
import com.hilex.tools.framework.ToolRegistry
import com.hilex.tools.framework.ToolSchemaValidation
import com.hilex.tools.framework.ToolSchemaValidator
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.time.Instant

/**
 * HXA-053 (JVM): the `code_javascript_run` descriptor contract, the executor's status mapping
 * to stable ToolResult semantics, the redacted §4.8 audit block, and the Plan-mode exclusion.
 * The execution seam is a fake [JsExecutor] that returns a canned [JsExecutionResult] per status,
 * so no Android/Parcel surface is touched.
 */
class CodeJavascriptRunToolTest {
    private class CapturingExecutor(
        var result: JsExecutionResult,
    ) : JsExecutor {
        var lastParams: JsExecuteParams? = null
        var lastCancellation: JsCancellation? = null

        override fun execute(
            params: JsExecuteParams,
            cancellation: JsCancellation?,
        ): JsExecutionResult {
            lastParams = params
            lastCancellation = cancellation
            return result
        }
    }

    private fun jsResult(
        status: JsExecutionStatus,
        output: String = "",
        detail: String = "",
        isolated: Boolean = false,
    ): JsExecutionResult {
        val outBytes = output.toByteArray(StandardCharsets.UTF_8)
        return JsExecutionResult(
            executionId = "exec-1",
            status = status,
            outputUtf8 = outBytes,
            outputBytes = outBytes.size.toLong(),
            outputSha256Hex = if (status == JsExecutionStatus.SUCCESS) JsHash.sha256Hex(outBytes) else "",
            inputSha256Hex = "",
            detail = detail,
            servicePid = if (isolated) 4242 else -1,
            serviceUid = if (isolated) 4242 else -1,
        )
    }

    private fun successArgs(): JsonObject =
        buildJsonObject {
            put("code", JsonPrimitive("return { doubled: input.n * 2 }"))
            put("input", buildJsonObject { put("n", JsonPrimitive(21)) })
        }

    private fun call(args: JsonObject) =
        ExecutableToolCall(
            toolCallId = "call-1",
            toolName = CodeJavascriptRunTool.NAME,
            toolVersion = CodeJavascriptRunTool.VERSION.toString(),
            args = args,
            executionTarget = ExecutionTargetType.LOCAL_QUICKJS,
            deadline = Instant.now().plusSeconds(60),
            cancel = NoCancellation,
        )

    // ---------------------------------------------------------------- descriptor contract

    @Test
    fun descriptorIsL2CodeExecutionOnTheQuickJsLane() {
        val d = CodeJavascriptRunTool.descriptor()
        assertEquals("code_javascript_run", d.name.value)
        assertEquals(1, d.version.value)
        assertEquals(ToolOperationClass.CODE_EXECUTION, d.operationClass)
        assertEquals(ExecutionTargetType.LOCAL_QUICKJS, d.executionTarget)
        assertEquals(Idempotency.NON_IDEMPOTENT, d.idempotency)
        assertTrue("a JS run needs no OS capability gate", d.requiredCapabilities.isEmpty())
        assertTrue(d.origin is ToolOrigin.BuiltInOrigin)
        // 64-hex schema hash, deterministic across constructions.
        assertTrue(d.schemaHash.hex.length == 64)
        assertEquals(CodeJavascriptRunTool.descriptor().schemaHash.hex, d.schemaHash.hex)
        assertEquals(CodeJavascriptRunTool.descriptor().contractHash.hex, d.contractHash.hex)
    }

    @Test
    fun inputSchemaExposesOnlyBusinessInputsNoLimits() {
        val props = CodeJavascriptRunTool.descriptor().inputSchema["properties"]?.jsonObject
        assertNotNull("input schema must declare properties", props)
        // ONLY the model-visible business inputs — NO limit/timeout/memory/source/output param.
        assertEquals(setOf("access", "code", "input"), props!!.keys)
        val codeSchema = props["code"]?.jsonObject
        assertEquals("string", codeSchema?.get("type")?.jsonPrimitive?.content)
        // The code is bounded; `input` is the optional JSON value (a type union, no size param).
        assertNotNull(codeSchema?.get("maxLength"))
        val required = CodeJavascriptRunTool.descriptor().inputSchema["required"]?.jsonArray
        assertEquals(listOf("code"), required?.map { it.jsonPrimitive.content })
        // No additional properties: a model-supplied "timeout"/"memoryBytes" is schema-invalid.
        assertEquals(
            false,
            CodeJavascriptRunTool
                .descriptor()
                .inputSchema["additionalProperties"]
                ?.jsonPrimitive
                ?.booleanOrNull,
        )
    }

    @Test
    fun nativeModeHasAppReachAndNeverClaimsFailedExecutionWasEffectFree() {
        val args = JsonObject(successArgs() + ("access" to JsonPrimitive("native")))
        for (status in listOf(JsExecutionStatus.TIMEOUT, JsExecutionStatus.CANCELLED)) {
            val runner = CapturingExecutor(jsResult(status))
            val result = CodeJavascriptRunTool.executor(runner).execute(call(args))
            assertTrue(runner.lastParams!!.nativeAccess)
            when (result) {
                is ToolExecutorResult.TimedOutWithEffectTruth -> {
                    assertFalse(result.sideEffectFree)
                    assertTrue(result.requiresReview)
                }

                is ToolExecutorResult.CancelledWithEffectTruth -> {
                    assertFalse(result.sideEffectFree)
                    assertTrue(result.requiresReview)
                }

                else -> {
                    error("Expected effect-aware stop")
                }
            }
        }
        for (status in listOf(JsExecutionStatus.JS_ERROR, JsExecutionStatus.OOM, JsExecutionStatus.OUTPUT_LIMIT)) {
            val result = CodeJavascriptRunTool.executor(CapturingExecutor(jsResult(status))).execute(call(args))
            assertFalse((result as ToolExecutorResult.Failed).sideEffectFree)
        }
    }

    @Test
    fun isolatedTimeoutNeedsReviewOnlyIfAChildWasAttempted() {
        var count = 0
        val host =
            object : HostToolBridge {
                override val endpoint: ToolBridgeEndpoint get() = error("QuickJS must not open a Linux endpoint")
                override val executionDeadline: Instant = Instant.MAX
                override val admittedChildCount: Int get() = count

                override fun bindPeer(
                    pid: Int,
                    uid: Int,
                ) = Unit

                override fun acceptsPeer(
                    pid: Int,
                    uid: Int,
                ) = true

                override fun request(json: String): String {
                    count++
                    return "{}"
                }

                override fun close() = Unit
            }
        for (attempt in listOf(false, true)) {
            lateinit var callback: HostToolBridge
            val executor =
                CodeJavascriptRunTool.executor { params, _ ->
                    callback = requireNotNull(params.toolBridge)
                    if (attempt) callback.request("{}")
                    jsResult(JsExecutionStatus.TIMEOUT)
                }
            val result = executor.execute(call(successArgs()).copy(hostToolBridge = host))
            val timeout = result as ToolExecutorResult.TimedOutWithEffectTruth
            assertEquals(!attempt, timeout.sideEffectFree)
            assertEquals(attempt, timeout.requiresReview)
            assertEquals(
                count.toLong(),
                timeout.auditDetail
                    ?.get("admittedChildCount")
                    ?.jsonPrimitive
                    ?.longOrNull,
            )
            assertThrows(IllegalStateException::class.java) { callback.request("{}") }
        }
        assertEquals(1, count)
    }

    // ---------------------------------------------------------------- executor: limits are fixed

    @Test
    fun executorAppliesFixedDefaultLimitsRegardlessOfArgs() {
        val runner = CapturingExecutor(jsResult(JsExecutionStatus.SUCCESS, output = "null", isolated = true))
        val executor = CodeJavascriptRunTool.executor(runner)
        executor.execute(call(successArgs()))
        val params = runner.lastParams!!
        assertEquals(JsExecutionLimits.DEFAULTS, params.limits)
        // Source is the model's `code`; input is canonicalized; execution id is non-blank + fresh.
        assertEquals("return { doubled: input.n * 2 }", params.source)
        assertNotNull(params.inputJsonUtf8)
        assertTrue(params.executionId.isNotBlank())
    }

    @Test
    fun executorUsesNoInputWhenInputArgumentAbsent() {
        val runner =
            CapturingExecutor(jsResult(JsExecutionStatus.SUCCESS, output = "42", isolated = true))
        val executor = CodeJavascriptRunTool.executor(runner)
        executor.execute(
            call(
                buildJsonObject { put("code", JsonPrimitive("return 1 + 1")) },
            ),
        )
        assertNull("absent input must mean no input (null payload)", runner.lastParams?.inputJsonUtf8)
    }

    // ---------------------------------------------------------------- status mapping

    @Test
    fun nonJsonAndDeepDocumentsStayReadableText() {
        for (text in listOf("unquoted", "[".repeat(100) + "0" + "]".repeat(100))) {
            val runner = CapturingExecutor(jsResult(JsExecutionStatus.SUCCESS, output = text, isolated = true))
            val completed =
                CodeJavascriptRunTool
                    .executor(
                        runner,
                    ).execute(call(successArgs())) as ToolExecutorResult.Completed
            assertEquals(JsonPrimitive(text), completed.modelContent.jsonObject.getValue("result"))
            assertEquals(JsonPrimitive(text), completed.output.jsonObject.getValue("result"))
        }
    }

    @Test
    fun successBackfillsBoundedResultWithAuditBlock() {
        val outDoc = """{"doubled":42}"""
        val runner = CapturingExecutor(jsResult(JsExecutionStatus.SUCCESS, output = outDoc, isolated = true))
        val executor = CodeJavascriptRunTool.executor(runner)
        val result = executor.execute(call(successArgs()))
        val completed = result as ToolExecutorResult.Completed
        val out = completed.output.jsonObject
        assertEquals(outDoc, out["result"]?.jsonPrimitive?.content)
        assertEquals(
            outDoc,
            completed.modelContent.jsonObject
                .getValue("result")
                .toString(),
        )
        assertFalse("outputBytes" in completed.modelContent.jsonObject)
        assertEquals(
            outDoc.toByteArray(StandardCharsets.UTF_8).size.toLong(),
            out["outputBytes"]?.jsonPrimitive?.longOrNull,
        )
        // The §4.8 audit block is present, redacted, and correct.
        val audit = completed.auditDetail!!.jsonObject
        assertEquals("SUCCESS", audit["status"]?.jsonPrimitive?.content)
        assertEquals("isolated", audit["access"]?.jsonPrimitive?.content)
        assertEquals("0", audit["admittedChildCount"]?.jsonPrimitive?.content)
        assertEquals(
            JsHash.sha256Utf8("return { doubled: input.n * 2 }"),
            audit["sourceSha256"]?.jsonPrimitive?.content,
        )
        assertTrue((audit["outputBytes"]?.jsonPrimitive?.longOrNull ?: -1L) > 0L)
        assertEquals(
            JsHash.sha256Hex(outDoc.toByteArray(StandardCharsets.UTF_8)),
            audit["outputSha256"]?.jsonPrimitive?.content,
        )
        assertTrue(audit["inputSha256"]?.jsonPrimitive?.content!!.isNotEmpty())
        assertEquals("true", audit["isolated"]?.jsonPrimitive?.content)
        val limits = audit["limits"]?.jsonObject!!
        assertEquals(JsExecutionLimits.DEFAULT_TIMEOUT_MS.toString(), limits["timeoutMs"]?.jsonPrimitive?.content)
        assertEquals(JsExecutionLimits.DEFAULT_MEMORY_BYTES.toString(), limits["memoryBytes"]?.jsonPrimitive?.content)
        assertEquals(
            JsExecutionLimits.DEFAULT_MAX_OUTPUT_BYTES.toString(),
            limits["maxOutputBytes"]?.jsonPrimitive?.content,
        )
    }

    @Test
    fun timeoutMapsToDispatcherTimeout() {
        val executor = CodeJavascriptRunTool.executor(CapturingExecutor(jsResult(JsExecutionStatus.TIMEOUT)))
        val result = executor.execute(call(successArgs())) as ToolExecutorResult.TimedOutWithEffectTruth
        assertTrue(result.sideEffectFree)
        assertFalse(result.requiresReview)
        assertEquals("TIMEOUT", result.auditDetail!!["status"]?.jsonPrimitive?.content)
    }

    @Test
    fun cancelledMapsToDispatcherCancelled() {
        val executor =
            CodeJavascriptRunTool.executor(
                CapturingExecutor(jsResult(JsExecutionStatus.CANCELLED, isolated = true)),
            )
        val result = executor.execute(call(successArgs())) as ToolExecutorResult.CancelledWithEffectTruth
        assertTrue(result.sideEffectFree)
        assertFalse(result.requiresReview)
        val audit = requireNotNull(result.auditDetail)
        assertEquals("CANCELLED", audit["status"]?.jsonPrimitive?.content)
        assertEquals("exec-1", audit["executionId"]?.jsonPrimitive?.content)
        assertEquals("4242", audit["servicePid"]?.jsonPrimitive?.content)
    }

    @Test
    fun cancelledAtEntryDoesNotStartNativeOrClaimAServiceReceipt() {
        val executor = CodeJavascriptRunTool.executor { _, _ -> error("backend must not run") }
        val request =
            call(JsonObject(successArgs() + ("access" to JsonPrimitive("native")))).copy(
                cancel =
                    object : com.hilex.core.model.CancelSignal {
                        override fun isCancelled() = true
                    },
            )
        assertTrue(executor.supportsCooperativeCancellation)
        val result = executor.execute(request) as ToolExecutorResult.CancelledWithEffectTruth
        assertTrue(result.sideEffectFree)
        assertFalse(result.requiresReview)
        assertNull(result.auditDetail)
    }

    @Test
    fun interruptedAfterUserCancellationSettlesAsCancelled() {
        val cancelled =
            java.util.concurrent.atomic
                .AtomicBoolean(false)
        val runner =
            JsExecutor { _, _ ->
                cancelled.set(true)
                jsResult(JsExecutionStatus.INTERRUPTED, isolated = true)
            }
        val request =
            call(successArgs()).copy(
                cancel =
                    object : com.hilex.core.model.CancelSignal {
                        override fun isCancelled(): Boolean = cancelled.get()
                    },
            )
        assertTrue(
            CodeJavascriptRunTool.executor(runner).execute(request) is ToolExecutorResult.CancelledWithEffectTruth,
        )
    }

    @Test
    fun inFlightCancelSignalIsForwardedToTheBackend() {
        val runner = CapturingExecutor(jsResult(JsExecutionStatus.INTERRUPTED))
        val executor = CodeJavascriptRunTool.executor(runner)
        executor.execute(call(successArgs()))
        assertNotNull("the dispatcher cancel signal must be wired into the backend seam", runner.lastCancellation)
    }

    private fun assertFailed(
        status: JsExecutionStatus,
        detail: String = "",
        isolated: Boolean = false,
        expectSideEffectFree: Boolean? = null,
    ) {
        val runner = CapturingExecutor(jsResult(status, detail = detail, isolated = isolated))
        val executor = CodeJavascriptRunTool.executor(runner)
        val result = executor.execute(call(successArgs()))
        val failed = result as? ToolExecutorResult.Failed
        assertNotNull("status $status must map to a stable Failed, was: ${result::class.java.name}", failed)
        expectSideEffectFree?.let { assertEquals("$status sideEffectFree", it, failed!!.sideEffectFree) }
        // Every non-success maps to the matching terminal status in the redacted audit block.
        assertEquals(
            status.name,
            failed!!
                .auditDetail
                ?.get("status")
                ?.jsonPrimitive
                ?.content,
        )
        // The model-visible detail never leaks the raw code body.
        assertFalse("detail must not contain the code", failed.detail.contains("doubled: input.n"))
    }

    @Test
    fun nonSuccessStatusesMapToStableFailures() {
        assertFailed(JsExecutionStatus.INTERRUPTED, isolated = true, expectSideEffectFree = true)
        assertFailed(JsExecutionStatus.OOM, isolated = true, expectSideEffectFree = true)
        assertFailed(
            JsExecutionStatus.JS_ERROR,
            detail = "helixMain threw: TypeError: boom",
            isolated = true,
            expectSideEffectFree = true,
        )
        assertFailed(JsExecutionStatus.OUTPUT_LIMIT, isolated = true, expectSideEffectFree = true)
        assertFailed(JsExecutionStatus.CRASHED, isolated = true, expectSideEffectFree = false)
        assertFailed(
            JsExecutionStatus.REQUEST_REJECTED,
            detail = "source exceeds maxSourceBytes 262144",
            expectSideEffectFree = true,
        )
        assertFailed(JsExecutionStatus.BIND_FAILED, expectSideEffectFree = true)
        assertFailed(JsExecutionStatus.UNKNOWN, expectSideEffectFree = false)
    }

    @Test
    fun busyNativeHostIsConfirmedSideEffectFree() {
        val runner = CapturingExecutor(jsResult(JsExecutionStatus.NATIVE_HOST_BUSY))
        val args = JsonObject(successArgs() + ("access" to JsonPrimitive("native")))
        val failed = CodeJavascriptRunTool.executor(runner).execute(call(args)) as ToolExecutorResult.Failed
        assertTrue(failed.sideEffectFree)
        assertTrue(failed.detail.contains("busy"))
        assertEquals(
            "native",
            failed.auditDetail
                ?.get("access")
                ?.jsonPrimitive
                ?.content,
        )
    }

    @Test
    fun jsErrorDetailIsBoundedButKept() {
        val longDetail = "helixMain threw: " + "x".repeat(2000)
        val runner = CapturingExecutor(jsResult(JsExecutionStatus.JS_ERROR, detail = longDetail, isolated = true))
        val result = CodeJavascriptRunTool.executor(runner).execute(call(successArgs()))
        val failed = result as ToolExecutorResult.Failed
        assertTrue("bounded detail must be shorter than the raw 2000+ char engine text", failed.detail.length < 2000)
        assertTrue(failed.detail.startsWith("JavaScript error: helixMain threw:"))
    }

    // ---------------------------------------------------------------- Plan-mode exclusion

    @Test
    fun codeExecutionToolIsExcludedFromTheReadOnlyPlanView() {
        val registry =
            ToolRegistry().also {
                it.register(
                    CodeJavascriptRunTool.descriptor(),
                    object : com.hilex.tools.framework.ToolExecutor {
                        override fun execute(call: ExecutableToolCall) = ToolExecutorResult.Cancelled
                    },
                )
            }
        val planView = registry.visibleFor(setOf(ToolOperationClass.READ_ONLY))
        assertTrue(
            "a CODE_EXECUTION tool must never appear in the Plan (READ_ONLY) tool table",
            planView.none { it.name.value == CodeJavascriptRunTool.NAME },
        )
        // But it IS present in the full registered set (Act/Goal modes see it).
        assertTrue(registry.all().any { it.name.value == CodeJavascriptRunTool.NAME })
    }

    // ---------------------------------------------------------------- audit redaction

    @Test
    fun auditBlockCarriesNoCodeOrInputBody() {
        val distinctiveCode = "return hxadevRedactionMarkerAlpha(input)"
        val distinctiveInput = "hxadevRedactionMarkerBeta"
        val args =
            buildJsonObject {
                put("code", JsonPrimitive(distinctiveCode))
                put("input", JsonPrimitive(distinctiveInput))
            }
        val runner =
            CapturingExecutor(jsResult(JsExecutionStatus.SUCCESS, output = "null", isolated = true))
        val result = CodeJavascriptRunTool.executor(runner).execute(call(args))
        val audit = (result as ToolExecutorResult.Completed).auditDetail!!.jsonObject
        val flat = allStringValues(audit).joinToString("|")
        // The exact code source and the input body NEVER enter the audit block (hashes only).
        assertFalse("audit must not contain the code body", flat.contains("hxadevRedactionMarkerAlpha"))
        assertFalse("audit must not contain the input body", flat.contains("hxadevRedactionMarkerBeta"))
        // Receipt identity, hashes, sizes, limits and status are allowlisted by construction.
        assertEquals(
            setOf(
                "status",
                "executionId",
                "servicePid",
                "sourceSha256",
                "sourceBytes",
                "inputBytes",
                "inputSha256",
                "outputBytes",
                "outputSha256",
                "limits",
                "isolated",
                "access",
                "admittedChildCount",
            ),
            audit.keys,
        )
    }

    @Test
    fun inputAcceptsEveryJsonTypeWhileOtherArgumentsRemainStrict() {
        val schema = CodeJavascriptRunTool.descriptor().inputSchema

        fun validate(args: String) = ToolSchemaValidator.validate(schema, Json.parseToJsonElement(args))
        for (value in listOf("null", "false", "0", "1.5", "\"text\"", "[]", "{}")) {
            assertEquals(value, ToolSchemaValidation.Valid, validate("""{"code":"return input","input":$value}"""))
        }
        assertTrue(validate("""{"code":"return input","access":null}""") is ToolSchemaValidation.Invalid)
        assertTrue(validate("""{"code":"return input","extra":null}""") is ToolSchemaValidation.Invalid)
    }

    private fun allStringValues(element: kotlinx.serialization.json.JsonElement): List<String> =
        when (element) {
            is JsonPrimitive -> element.takeIf { it.isString }?.content?.let { listOf(it) } ?: emptyList()
            is JsonObject -> element.values.flatMap { allStringValues(it) }
            is JsonArray -> element.flatMap { allStringValues(it) }
            kotlinx.serialization.json.JsonNull -> emptyList()
        }
}
