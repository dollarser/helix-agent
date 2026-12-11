package com.hilex.app.chat

import com.hilex.app.tool.ToolPipeline
import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.ToolName
import com.hilex.core.model.ToolOperationClass
import com.hilex.core.model.ToolVersion
import com.hilex.core.storage.HelixStorage
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.Idempotency
import com.hilex.tools.framework.ToolDescriptor
import com.hilex.tools.framework.ToolDiscoveryHints
import com.hilex.tools.framework.ToolExecutor
import com.hilex.tools.framework.ToolExecutorResult
import com.hilex.tools.framework.ToolJsonNumbers
import com.hilex.tools.framework.ToolOrigin
import com.hilex.tools.framework.withModelInputShape
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.IOException
import java.time.Instant
import kotlin.time.Duration.Companion.seconds

/** Reads only already-settled results owned by the dispatcher's trusted session. Never executes the original tool. */
internal object ToolResultReadTool {
    const val NAME = "tools_read_result"
    const val PAGINATION_HINT =
        "Read tools_read_result with this resultRef and offset=nextOffset until truncated=false " +
            "before complete-result claims. " +
            "This only completes saved text; source truncation remains and UI tokens are not refreshed."
    private const val PAGE_CHARACTERS = 2048
    internal const val MAX_PAGE_CHARACTERS = 8192

    val outputSchema =
        Json
            .parseToJsonElement(
                """{
        "type":"object",
        "properties":{
            "contentKind":{"type":"string","enum":["tool_result"]},
            "paginationScope":{"type":"string","enum":["result_body"]},
            "logContent":{"type":"object","properties":{
                "stdout":{"type":"string","enum":["inline_preview","absent_from_result_body","unknown"]},
                "stderr":{"type":"string","enum":["inline_preview","absent_from_result_body","unknown"]}
            },"required":["stdout","stderr"],"additionalProperties":false},
            "resultRef":{"type":"string"},
            "offset":{"type":"integer","minimum":0},
            "totalCharacters":{"type":"integer","minimum":0},
            "content":{"type":"string","maxLength":8192},
            "truncated":{"type":"boolean"},
            "nextOffset":{"type":"integer","minimum":0},
            "readHint":{"type":"string","maxLength":256},
            "sourceStatus":{"type":"string"},"sourceVerified":{"type":"boolean"},
            "logRef":{"type":"string"},"logReadTool":{"type":"string"},
            "exitCode":{"type":"integer"},"logTruncated":{"type":"boolean"}
        },
        "required":["contentKind","paginationScope","resultRef","offset","totalCharacters","content","truncated"],
        "additionalProperties":false
        }""",
            ).jsonObject

    val descriptor =
        ToolDescriptor(
            ToolName(NAME),
            ToolVersion(1),
            "Read more text from an already saved tool result without re-running it. " +
                "Use resultRef returned by a truncated result, not a file path or jobId; use read for files. " +
                "Read only needed pages. Complete-result claims require reaching truncated=false. " +
                "This pages the saved body only: original source truncation remains and UI tokens are not refreshed. " +
                "Separate stdout/stderr may require the returned logReadTool with logRef. " +
                "Reading a failed result does not establish successful effects.",
            Json
                .parseToJsonElement(
                    """{
                        "type":"object",
                        "properties":{
                            "resultRef":{
                                "type":"string","minLength":3,"maxLength":260,
                                "description":"Exact resultRef from a previous result in this conversation, not a file path."
                            },
                            "offset":{
                                "type":"integer","minimum":0,"maximum":2147483647,"default":0,
                                "description":"Unicode code-point offset, not bytes. Omit initially; then copy nextOffset."
                            },
                            "maxCharacters":{
                                "type":"integer","minimum":1,"default":8192,
                                "description":"Requested Unicode code points. Defaults to 8192 and returns at most 8192 per page."
                            }
                        },
                        "required":["resultRef"],"additionalProperties":false
                    }""",
                ).jsonObject,
            outputSchema,
            ToolOperationClass.READ_ONLY,
            5.seconds,
            65_536,
            emptySet(),
            Idempotency.IDEMPOTENT,
            ExecutionTargetType.LOCAL_ANDROID,
            ToolOrigin.BuiltInOrigin,
            discovery = ToolDiscoveryHints(category = "tools"),
        ).withModelInputShape(fieldDescriptions = true)

    fun register(
        pipeline: ToolPipeline,
        storage: HelixStorage,
    ) {
        pipeline.registry.register(
            descriptor,
            object : ToolExecutor {
                override fun execute(call: ExecutableToolCall): ToolExecutorResult =
                    read(storage, call) { session ->
                        ToolResultContract.visible(pipeline, session, ToolResultContract.LOG_READ_TOOL)
                    }
            },
        )
    }

    internal fun requestedOffset(args: JsonObject): Int =
        if ("offset" !in args) {
            0
        } else {
            requireNotNull(ToolJsonNumbers.intOrNull(args["offset"])) {
                "offset must be an exact 32-bit integer"
            }.also { require(it >= 0) { "offset must be nonnegative" } }
        }

    internal fun requestedMaxCharacters(args: JsonObject): Int =
        args["maxCharacters"]?.let { requireNotNull(ToolJsonNumbers.positiveWindowOrNull(it, MAX_PAGE_CHARACTERS)) }
            ?: MAX_PAGE_CHARACTERS

    @Suppress("ReturnCount") // Cancellation and deadline must short-circuit before storage access.
    fun read(
        storage: HelixStorage,
        call: ExecutableToolCall,
        logReaderVisible: (String) -> Boolean = { false },
    ): ToolExecutorResult {
        if (call.cancel.isCancelled()) return ToolExecutorResult.Cancelled
        if (!Instant.now().isBefore(call.deadline)) return ToolExecutorResult.TimedOut
        return try {
            val reference =
                call.args
                    .getValue("resultRef")
                    .jsonPrimitive.content
            val parts = reference.split('/')
            require(parts.size == 2 && call.sessionId != null && call.turnId != null)
            require(storage.turns.resolve(requireNotNull(call.turnId)).sessionId == call.sessionId)
            require(storage.turns.resolve(parts[0]).sessionId == call.sessionId)
            val source = requireNotNull(storage.toolCalls.byTurnAndCallId(parts[0], parts[1]))
            val result = requireNotNull(storage.toolResults.byToolCall(source.id))
            require(readable(source.state, result.status, result.verified))
            val content = requireNotNull(storage.toolResults.readContent(result))
            val logAvailable =
                ToolResultContract.logAvailable(storage, parts[0], parts[1], source.name) {
                    logReaderVisible(requireNotNull(call.sessionId))
                }
            if (call.cancel.isCancelled()) return ToolExecutorResult.Cancelled
            if (!Instant.now().isBefore(call.deadline)) return ToolExecutorResult.TimedOut
            val limit = requestedMaxCharacters(call.args)
            val page = page(reference, content, requestedOffset(call.args), source.name, limit, logAvailable)
            ToolExecutorResult.Completed(
                buildJsonObject {
                    page.forEach { (key, value) -> put(key, value) }
                    put("sourceStatus", result.status)
                    put("sourceVerified", result.verified)
                },
            )
        } catch (_: IllegalArgumentException) {
            ToolExecutorResult.Failed(
                "Result unavailable in this session or invalid offset. " +
                    "Use the exact resultRef from a prior result " +
                    "and its nextOffset; omit offset for the first page. File paths belong to read.",
                sideEffectFree = true,
            )
        } catch (_: IOException) {
            ToolExecutorResult.Failed("Saved result could not be read.", sideEffectFree = true)
        }
    }

    /** Result execution still re-enters the dispatcher and rechecks scope; this is suggestion eligibility only. */
    @Suppress("ReturnCount") // Each missing local ownership or publication fact independently disqualifies the action.
    fun available(
        storage: HelixStorage,
        sessionId: String,
        reference: String,
    ): Boolean {
        val parts = reference.split('/')
        if (parts.size != 2) return false
        val source = storage.toolCalls.byTurnAndCallId(parts[0], parts[1]) ?: return false
        if (storage.turns.resolve(parts[0]).sessionId != sessionId) return false
        val result = storage.toolResults.byToolCall(source.id) ?: return false
        val content = result.contentRef ?: return false
        return readable(source.state, result.status, result.verified) &&
            storage.contentStore.exists(
                com.hilex.core.storage.content.ContentRef
                    .parse(content),
            )
    }

    private fun readable(
        state: String,
        status: String,
        verified: Boolean,
    ): Boolean =
        when (state) {
            "COMPLETED" -> verified && status == "SUCCEEDED"
            "FAILED", "NEEDS_REVIEW", "INTERRUPTED" -> !verified && status == state
            else -> false
        }

    fun page(
        reference: String,
        content: String,
        offset: Int,
        toolName: String? = null,
        maxCharacters: Int = PAGE_CHARACTERS,
        logAvailable: Boolean = false,
    ): JsonObject {
        val page = textPage(content, offset, maxCharacters)
        return buildJsonObject {
            put("contentKind", "tool_result")
            put("paginationScope", "result_body")
            put("resultRef", reference)
            if (toolName in ToolResultContract.executionTools) {
                if (logAvailable) {
                    put("logRef", reference)
                    put("logReadTool", ToolResultContract.LOG_READ_TOOL)
                }
                val execution = runCatching { Json.parseToJsonElement(content) as? JsonObject }.getOrNull()
                put(
                    "logContent",
                    buildJsonObject {
                        for (stream in listOf("stdout", "stderr")) {
                            val value = execution?.get(stream)
                            val status =
                                when {
                                    execution == null -> "unknown"
                                    value == null || value == JsonNull -> "absent_from_result_body"
                                    value is JsonPrimitive && value.isString -> "inline_preview"
                                    else -> "unknown"
                                }
                            put(stream, status)
                        }
                    },
                )
                (execution?.get("exitCode") as? JsonPrimitive)?.intOrNull?.let { put("exitCode", it) }
                (execution?.get("logTruncated") as? JsonPrimitive)?.booleanOrNull?.let { put("logTruncated", it) }
            }
            page.forEach { (key, value) -> put(key, value) }
            if ("nextOffset" in page) put("readHint", PAGINATION_HINT)
        }
    }

    /** Identity, source status and continuation instructions belong to the requesting tool. */
    fun textPage(
        content: String,
        offset: Int,
        maxCharacters: Int = PAGE_CHARACTERS,
    ): JsonObject {
        require(maxCharacters in 1..MAX_PAGE_CHARACTERS)
        val count = content.codePointCount(0, content.length)
        require(offset in 0..count)
        val end = minOf(count.toLong(), offset.toLong() + maxCharacters).toInt()
        return buildJsonObject {
            put("offset", offset)
            put("totalCharacters", count)
            put("content", content.substring(content.offsetByCodePoints(0, offset), content.offsetByCodePoints(0, end)))
            put("truncated", end < count)
            if (end < count) {
                put("nextOffset", end)
            }
        }
    }
}
