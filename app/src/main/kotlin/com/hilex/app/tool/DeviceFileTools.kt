package com.hilex.app.tool

import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.ToolName
import com.hilex.core.model.ToolOperationClass
import com.hilex.core.model.ToolVersion
import com.hilex.core.workspace.FileScopePath
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.Idempotency
import com.hilex.tools.framework.ToolDeadlineEffects
import com.hilex.tools.framework.ToolDescriptor
import com.hilex.tools.framework.ToolDiscoveryHints
import com.hilex.tools.framework.ToolExecutor
import com.hilex.tools.framework.ToolExecutorResult
import com.hilex.tools.framework.ToolOrigin
import com.hilex.tools.framework.ToolRegistry
import com.hilex.tools.framework.withModelInputShape
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlin.time.Duration.Companion.seconds

internal object DeviceFileTools {
    const val SHARE = "device_share"
    const val OPEN = "device_open_file"
    private const val MAX_FILES = 8
    private const val PATH_SCHEMA = """{"type":"string","minLength":1,"maxLength":512}"""

    fun descriptor(open: Boolean) =
        ToolDescriptor(
            name = ToolName(if (open) OPEN else SHARE),
            version = ToolVersion(1),
            description =
                if (open) {
                    "Open one workspace file (path: scope:<scopeId>:<relativePath>) via Android. " +
                        "Waits for the user's chooser result. Selection does not verify file contents were displayed."
                } else {
                    "Share text (optional title) or 1–8 files (paths: scope:<scopeId>:<relativePath>) via Android. " +
                        "Use one form only. The user chooses the recipient, including a notes app. " +
                        "Waits for chooser feedback. Selection does not prove delivery or saving."
                },
            inputSchema = input(open),
            outputSchema =
                Json
                    .parseToJsonElement(
                        """{"type":"object","properties":{
            "status":{"type":"string","enum":["selected","copied","edited","unknown-action","no-handler"]},
            "component":{"type":"string","maxLength":1024},
            "dispatch":{"type":"string","enum":["sent","none"]}},
            "required":["status","dispatch"],"additionalProperties":false}""",
                    ).jsonObject,
            operationClass = ToolOperationClass.EXTERNAL_ACTION,
            timeout = 30.seconds,
            maxOutputBytes = 4096,
            requiredCapabilities = emptySet(),
            idempotency = Idempotency.NON_IDEMPOTENT,
            executionTarget = ExecutionTargetType.LOCAL_ANDROID,
            origin = ToolOrigin.BuiltInOrigin,
            discovery = ToolDiscoveryHints(category = "device"),
        ).withModelInputShape()

    private fun input(open: Boolean): JsonObject {
        val fields =
            if (open) {
                """"path":$PATH_SCHEMA"""
            } else {
                """"text":{"type":"string","minLength":1,"maxLength":10000},
                "title":{"type":"string","maxLength":512},
                "paths":{"type":"array","minItems":1,"maxItems":$MAX_FILES,"items":$PATH_SCHEMA}"""
            }
        val required = if (open) """["path"]""" else "[]"
        return Json
            .parseToJsonElement(
                """{"type":"object","properties":{$fields},"required":$required,"additionalProperties":false}""",
            ).jsonObject
    }

    sealed interface Content {
        data class Text(
            val text: String,
            val title: String?,
        ) : Content

        data class Files(
            val paths: List<FileScopePath>,
            val open: Boolean,
        ) : Content
    }

    private fun parse(
        open: Boolean,
        args: JsonObject,
    ): Content? {
        fun string(key: String) = (args[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
        return when {
            open && args.keys == setOf("path") -> {
                files(listOfNotNull(string("path")), true)
            }

            open -> {
                null
            }

            args.keys == setOf("paths") -> {
                (args["paths"] as? JsonArray)?.let(::parsePaths)
            }

            args.keys == setOf("text") || args.keys == setOf("text", "title") -> {
                val text = string("text")
                val title = string("title")
                val validTitle = "title" !in args || (title != null && title.length <= 512)
                if (!text.isNullOrBlank() && text.length <= 10_000 && validTitle) Content.Text(text, title) else null
            }

            else -> {
                null
            }
        }
    }

    private fun parsePaths(paths: JsonArray): Content.Files? {
        val names = paths.map { (it as? JsonPrimitive)?.takeIf { value -> value.isString }?.content ?: return null }
        return files(names, false)
    }

    private fun files(
        paths: List<String>,
        open: Boolean,
    ): Content.Files? {
        if (paths.size !in 1..MAX_FILES || paths.any { it.length > 512 }) return null
        return try {
            Content.Files(paths.map { FileScopePath.fromModelReference(it) }, open)
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    fun executor(
        open: Boolean,
        handoff: Handoff,
    ) = object : ToolExecutor {
        override val supportsCooperativeCancellation = true
        override val deadlineEffects =
            ToolDeadlineEffects(
                "Chooser not dispatched before deadline",
                "Chooser dispatch started. Callback unconfirmed. Check the result before another request.",
            )

        override fun execute(call: ExecutableToolCall): ToolExecutorResult {
            if (call.cancel.isCancelled()) return ToolExecutorResult.Cancelled
            return parse(open, call.args)?.let { handoff.launch(it, call) } ?: ToolExecutorResult.Failed(
                if (open) "Expected one scoped path" else "Provide text with optional title or 1–8 scoped paths",
                sideEffectFree = true,
            )
        }
    }

    fun register(
        registry: ToolRegistry,
        handoff: Handoff,
    ) {
        listOf(false, true).forEach { open -> registry.register(descriptor(open), executor(open, handoff)) }
    }

    fun interface Handoff {
        fun launch(
            content: Content,
            call: ExecutableToolCall,
        ): ToolExecutorResult
    }
}
