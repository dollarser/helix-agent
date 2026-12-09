package com.hilex.app.knowledge

import com.hilex.core.storage.knowledge.CollectedSource
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Bind derived text and original identities together; a path or unchanged preview is not a revision. */
internal fun knowledgeSourceRevision(source: CollectedSource): String {
    val text =
        if (source.edit == null) {
            source.readableText
        } else {
            buildJsonObject {
                put("edit", requireNotNull(source.edit).name)
                put("title", source.title)
                put("body", source.readableText)
            }.toString()
        }
    val hasReport = source.extraction.isNotBlank() && source.extraction != "[]"
    return if (source.filesJson == "[]" && !hasReport && source.postMedia.isEmpty()) {
        knowledgeHash(text)
    } else {
        val files =
            kotlinx.serialization.json.Json.parseToJsonElement(
                source.filesJson,
            ) as kotlinx.serialization.json.JsonArray
        val identities =
            kotlinx.serialization.json.JsonArray(
                files.map {
                    kotlinx.serialization.json.JsonObject((it as kotlinx.serialization.json.JsonObject) - "reference")
                },
            )
        val media = source.postMedia.joinToString("") { "\n${it.index}:${it.kind.name}:${it.hash}" }
        knowledgeHash(text + "\n" + identities + "\n" + source.extraction + media)
    }
}

internal fun knowledgeTextPrefix(
    text: String,
    limit: Int,
): String =
    text.take(limit).let {
        if (it.lastOrNull()?.isHighSurrogate() == true) it.dropLast(1) else it
    }

internal fun knowledgeOriginalMetadata(source: CollectedSource): kotlinx.serialization.json.JsonArray {
    val files =
        kotlinx.serialization.json.Json.parseToJsonElement(
            source.filesJson,
        ) as kotlinx.serialization.json.JsonArray
    return kotlinx.serialization.json.JsonArray(
        files.mapIndexed { index, value ->
            val fields = value as kotlinx.serialization.json.JsonObject
            kotlinx.serialization.json.JsonObject(
                fields - "reference" + (
                    "fileIndex" to kotlinx.serialization.json.JsonPrimitive(index)
                ) + (
                    "availability" to
                        kotlinx.serialization.json.JsonPrimitive(
                            if ((fields["reference"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.startsWith(
                                    "unavailable:backup:",
                                ) ==
                                true
                            ) {
                                "not_in_backup"
                            } else {
                                "check_on_read"
                            },
                        )
                ),
            )
        },
    )
}

/** An address inside one verified original, never a file path or a grant. */
internal data class KnowledgeOriginalLocation(
    val file: Int,
    val unit: String,
    val number: Int,
) {
    init {
        require(file in 0..7 && unit in units && number in 1..1_000_000)
    }

    companion object {
        val units = setOf("page", "block", "slide")
    }
}

private fun JsonObject.integer(key: String) = (this[key] as? JsonPrimitive)?.intOrNull

/** Import reports use UTF-16 positions; model-visible offsets are code points within a single location. */
internal fun knowledgeOriginalReadHint(
    id: String,
    revision: String,
    body: String,
    reports: JsonArray?,
    match: IntRange,
): JsonObject? {
    if (match.isEmpty() || match.first < 0 || match.last >= body.length) return null
    return reports?.filterIsInstance<JsonObject>()?.firstNotNullOfOrNull { report ->
        report.officeMatch(match)?.let { (location, start) ->
            buildJsonObject {
                put("kind", "source")
                put("id", id)
                put("contentHash", revision)
                put("fileIndex", location.file)
                put(location.unit, location.number)
                put("offset", body.codePointCount(start, match.first))
            }
        }
    }
}

private fun JsonObject.officeMatch(match: IntRange): Pair<KnowledgeOriginalLocation, Int>? {
    val unit =
        when ((this["format"] as? JsonPrimitive)?.content) {
            "docx" -> "block"
            "ppt", "pptx" -> "slide"
            else -> null
        }
    val file = integer("fileIndex") ?: -1
    val prefix = integer("textStart") ?: -1
    val utf16 = (this["offsetUnit"] as? JsonPrimitive)?.content == "utf16"
    val validPrefix = utf16 && prefix in 0..match.first
    if (unit == null || file !in 0..7 || !validPrefix) {
        return null
    }
    val spans = this["${unit}s"] as? JsonArray
    return spans?.filterIsInstance<JsonObject>()?.firstNotNullOfOrNull { span ->
        span.matchLocation(file, unit, prefix, match)
    }
}

private fun JsonObject.matchLocation(
    file: Int,
    unit: String,
    prefix: Int,
    match: IntRange,
): Pair<KnowledgeOriginalLocation, Int>? {
    val start = integer("start") ?: -1
    val end = integer("end") ?: -1
    val number = integer(unit) ?: -1
    return if (number in 1..1_000_000 && start in 0..(match.first - prefix) && end > match.last - prefix) {
        KnowledgeOriginalLocation(file, unit, number) to (prefix + start)
    } else {
        null
    }
}
