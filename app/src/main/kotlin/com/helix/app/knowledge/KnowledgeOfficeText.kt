package com.helix.app.knowledge

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

internal val knowledgeOfficeTypes =
    mapOf(
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document" to "docx",
        "application/vnd.ms-powerpoint" to "ppt",
        "application/vnd.openxmlformats-officedocument.presentationml.presentation" to "pptx",
    )

internal fun knowledgeOfficeFormat(
    mime: String,
    name: String = "",
): String? = knowledgeOfficeTypes[knowledgeImportMime(mime, name)]

/** A provider name can select a candidate parser for an untyped file, never validate its contents. */
internal fun knowledgeImportMime(
    type: String,
    name: String,
): String {
    val mime = type.substringBefore(';').trim().lowercase()
    val ext = name.substringAfterLast('.', "").lowercase()
    val candidate =
        when (mime) {
            "application/octet-stream", "*/*" -> true
            "application/zip" -> ext in setOf("docx", "pptx")
            "application/x-ole-storage" -> ext == "ppt"
            else -> false
        }
    if (candidate) {
        return knowledgeOfficeTypes.entries.firstOrNull { it.value == ext }?.key ?: mime
    }
    return mime
}

/** The same canonical location text feeds the indexed preview and verified original reads. */
internal class KnowledgeOfficePage(
    private val format: String,
    private val page: JsonObject,
    start: Int,
) {
    private val word = format == "docx"
    val total = page.getValue(if (word) "blockCount" else "slideCount").jsonPrimitive.int
    val locations =
        page.getValue(if (word) "blocks" else "slides").jsonArray.mapIndexed { index, value ->
            val entry = value.jsonObject
            val number =
                if (word) {
                    entry
                        .getValue("location")
                        .jsonPrimitive.content
                        .removePrefix("block:")
                        .toInt()
                } else {
                    entry.getValue("slide").jsonPrimitive.int
                }
            require(number == start + index && number in 1..total)
            val body = entry.getValue("text").jsonPrimitive.content
            val notes = entry["notes"]?.jsonPrimitive?.content.orEmpty()
            OfficeLocation(
                if (notes.isEmpty()) body else "$body\n\nSpeaker notes:\n$notes",
                entry.getValue("truncated").jsonPrimitive.boolean,
                buildJsonObject {
                    put(if (word) "block" else "slide", number)
                    for (key in listOf("kind", "table", "row")) entry[key]?.let { put(key, it) }
                },
            )
        }

    init {
        require(format in knowledgeOfficeTypes.values && locations.isNotEmpty())
    }

    fun read(
        offset: Int,
        limit: Int,
    ): JsonObject {
        val location = locations.first()
        val text = location.text
        val available = text.codePointCount(0, text.length)
        require(offset in 0..available && limit in 1..4096) { "RANGE_OUT_OF_BOUNDS" }
        val end = minOf(available, offset + limit)
        return buildJsonObject {
            location.identity.forEach { (key, value) -> put(key, value) }
            put("format", format)
            put("text", text.substring(text.offsetByCodePoints(0, offset), text.offsetByCodePoints(0, end)))
            put("offset", offset)
            put("endOffset", end)
            put("availableCharacters", available)
            if (!location.clipped) put("totalCharacters", available)
            put("truncated", location.clipped || end < available)
            put("partial", true)
            if (end < available) put("nextOffset", end)
            put("warnings", page.getValue("warnings"))
        }
    }
}

internal data class OfficeLocation(
    val text: String,
    val clipped: Boolean,
    val identity: JsonObject,
)

/** Metadata is bounded independently of prose, including for documents of entirely empty paragraphs. */
internal class OfficeImportText(
    private val format: String,
    private val budget: Int,
) {
    private val text = StringBuilder()
    private val entries = mutableListOf<JsonObject>()
    private var clipped = false
    val count get() = entries.size
    val hasCapacity get() = count < 256 && text.length < budget && !budgetExhausted
    private var budgetExhausted = false

    fun append(page: KnowledgeOfficePage) {
        for (location in page.locations) {
            if (!hasCapacity) break
            val separator = if (text.isNotEmpty() && location.text.isNotEmpty()) "\n\n" else ""
            if (separator.length > budget - text.length) {
                budgetExhausted = true
                return
            }
            text.append(separator)
            val start = text.length
            val kept = knowledgeTextPrefix(location.text, budget - start)
            text.append(kept)
            budgetExhausted = kept.length < location.text.length
            val partial = budgetExhausted || location.clipped
            clipped = clipped || partial
            entries +=
                buildJsonObject {
                    location.identity.forEach { (key, value) -> put(key, value) }
                    put("start", start)
                    put("end", text.length)
                    put(
                        "state",
                        when {
                            partial -> "partial"
                            kept.isBlank() -> "no_text"
                            else -> "text_extracted"
                        },
                    )
                }
        }
    }

    fun result(
        total: Int?,
        failure: String?,
    ): KnowledgePdfExtraction.Result {
        val word = format == "docx"
        val limited = failure != null || total != count || clipped
        return KnowledgePdfExtraction.Result(
            text.toString(),
            buildJsonObject {
                put("format", format)
                total?.let {
                    // Only a successful inspection supplies the location count, including zero.
                    put(if (word) "totalBlocks" else "totalSlides", it)
                    put("confirmedMime", knowledgeOfficeTypes.entries.single { entry -> entry.value == format }.key)
                }
                put(if (word) "processedBlocks" else "processedSlides", count)
                put(if (word) "blocks" else "slides", JsonArray(entries))
                put("offsetUnit", "utf16")
                put("textOnly", true)
                put("reason", failure ?: if (limited) "preview_limit" else "text_only")
                put("truncated", limited)
            },
            true,
        )
    }
}
