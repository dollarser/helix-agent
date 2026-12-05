package com.hilex.app.export

import com.hilex.app.diagnostics.DiagnosticFilter
import com.hilex.app.diagnostics.DiagnosticGap
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import java.io.OutputStream

internal data class RuntimeLogCoverage(
    val events: Long,
    val unreadableRanges: Int,
)

/** Header records the exact inclusive scope. Only a final coverage row marks a completed scan. */
internal fun writeRuntimeLogExport(
    filter: DiagnosticFilter,
    output: OutputStream,
    checkpoint: () -> Unit,
    scan: (DiagnosticFilter, () -> Unit, (String) -> Unit) -> List<DiagnosticGap>,
): RuntimeLogCoverage {
    var count = 0L
    var bytes = 0L

    fun line(value: String) {
        checkpoint()
        val data = value.toByteArray(Charsets.UTF_8)
        bytes += data.size + 1L
        check(bytes <= MAX_EXPORT_BYTES) { "Runtime export staging limit exceeded" }
        output.write(data)
        output.write(10)
    }
    line(
        buildJsonObject {
            put("type", "scope")
            put("formatVersion", 1)
            put("scope", filter.exportScope())
            put("coverage", "retained-runtime-events-only")
        }.toString(),
    )
    val gaps =
        scan(filter, checkpoint) { record ->
            line(record)
            count++
        }
    gaps.forEach { gap ->
        line(
            buildJsonObject {
                put("type", "unreadableRange")
                put("segment", gap.segment)
                put("byteStart", gap.start)
                put("byteEndExclusive", gap.endExclusive)
            }.toString(),
        )
    }
    line(
        buildJsonObject {
            put("type", "coverage")
            put("events", count)
            put("unreadableRanges", gaps.size)
            put("historicalCompleteness", "unknown")
        }.toString(),
    )
    return RuntimeLogCoverage(count, gaps.size)
}

private const val MAX_EXPORT_BYTES = 3L * 1024 * 1024 * 1024 // Archive budget ceiling plus coverage metadata.

internal fun DiagnosticFilter.exportScope() =
    buildJsonObject {
        put("from", from)
        put("through", through)
        source?.let { put("source", it) }
        event?.let { put("event", it) }
        level?.let { put("level", it) }
        sessionId?.let { put("sessionId", it) }
        turnId?.let { put("turnId", it) }
        modelCallId?.let { put("modelCallId", it) }
        toolCallId?.let { put("toolCallId", it) }
        owner?.let { put("owner", it) }
        toolName?.let { put("toolName", it) }
        operationClass?.let { put("operationClass", it) }
        put("keyword", keyword)
        put("keywordAliases", JsonArray(keywordAliases.sorted().map(::JsonPrimitive)))
    }

internal fun restoreExportScope(snapshot: String): DiagnosticFilter {
    val fields = Json.parseToJsonElement(snapshot).jsonObject

    fun text(key: String) = fields[key]?.jsonPrimitive?.content
    return DiagnosticFilter(
        from = fields.getValue("from").jsonPrimitive.long,
        through = fields.getValue("through").jsonPrimitive.long,
        source = text("source"),
        event = text("event"),
        level = text("level"),
        owner = text("owner"),
        sessionId = text("sessionId"),
        turnId = text("turnId"),
        modelCallId = text("modelCallId"),
        toolCallId = text("toolCallId"),
        toolName = text("toolName"),
        operationClass = text("operationClass"),
        keyword = fields.getValue("keyword").jsonPrimitive.content,
        keywordAliases =
            fields
                .getValue("keywordAliases")
                .jsonArray
                .map { it.jsonPrimitive.content }
                .toSet(),
    )
}
