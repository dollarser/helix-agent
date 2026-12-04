package com.hilex.feature.conversation.presentation

import com.hilex.core.model.ToolCallPresentation
import com.hilex.core.policy.ForbiddenContentGuard
import com.hilex.feature.conversation.R
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Display only: neither a shell parser nor a source of execution/approval arguments. */
internal object CommandTitle {
    val launchers = setOf("bash", "code_linux_job_start")
    private const val LOG_READ = "code_linux_job_read_log"
    val controls =
        mapOf(
            "code_linux_job_status" to R.string.tool_job_status,
            "code_linux_job_cancel" to R.string.tool_job_cancel,
            "code_linux_job_collect" to R.string.tool_job_collect,
            "jobs_await" to R.string.tool_job_await,
            LOG_READ to R.string.tool_job_read_log,
        )
    private const val LIMIT = 120
    private val sensitive =
        Regex(
            "(?i)pass(?:word|wd)|secret|token|api[-_]?key|authorization|bearer|cookie|" +
                "private[-_ ]?key|://[^/\\s]+@|\\[redacted:",
        )

    fun title(
        arguments: String,
        description: String?,
    ): String? = description?.takeIf { it.isNotBlank() } ?: preview(arguments)

    private fun preview(arguments: String): String? =
        fields(arguments)
            ?.takeUnless { "argv" in it }
            ?.let { stringValue(it["script"]) }
            ?.takeUnless { it.isBlank() || unsafe(it) || it.any(::unsafeControl) }
            ?.trim()
            ?.let(::firstLine)

    private fun firstLine(text: String): String {
        val first = text.lineSequence().first().replace('\t', ' ')
        return if (first.length == text.length && first.length <= LIMIT) {
            first
        } else {
            first.take(LIMIT - 1).trimEnd { it.isWhitespace() || it.isHighSurrogate() } + "…"
        }
    }

    private fun unsafeControl(char: Char) = char !in "\n\r\t" && ToolCallPresentation.isForbiddenCharacter(char)

    private fun unsafe(text: String) = sensitive.containsMatchIn(text) || ForbiddenContentGuard.reasonFor(text) != null

    private fun fields(arguments: String): JsonObject? =
        try {
            Json.parseToJsonElement(arguments) as? JsonObject
        } catch (_: IllegalArgumentException) {
            null
        }

    /** Only attach a title for one unambiguous launcher in this session's current window. */
    fun attachOriginalTitles(rows: List<ToolTimelineRow>): List<ToolTimelineRow> {
        val sources = rows.filter { it.toolName in COMMAND_TOOL_NAMES }
        if (sources.isEmpty()) return rows
        val calls = sources.filter { it.toolName == "code_linux_job_start" }.groupBy { it.callId }
        val logRefs = sources.groupBy { it.turnId to it.callId }
        return rows.map { row ->
            if (row.toolName !in controls) return@map row
            val args = fields(row.requestSummary) ?: return@map row
            val original =
                when (row.toolName) {
                    LOG_READ -> {
                        val parts = stringValue(args["logRef"])?.split('/')
                        if (parts?.size == 2) logRefs[parts[0] to parts[1]]?.singleOrNull() else null
                    }

                    "jobs_await" -> {
                        calls[stringValue((args["handles"] as? JsonArray)?.singleOrNull())]?.singleOrNull()
                    }

                    else -> {
                        calls[stringValue(args["originalCallId"])]?.singleOrNull()
                    }
                }
            if (original ==
                null
            ) {
                row
            } else {
                row.copy(
                    originalJob = ToolTitleSource(original.toolName, original.requestSummary, original.modelIntent),
                )
            }
        }
    }

    private fun stringValue(value: kotlinx.serialization.json.JsonElement?): String? =
        (value as? JsonPrimitive)?.takeIf { it.isString }?.content
}
