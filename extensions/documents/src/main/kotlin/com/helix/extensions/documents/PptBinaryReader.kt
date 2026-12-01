package com.helix.extensions.documents

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.io.InputStream

/** Text-only reader for unencrypted PowerPoint 97–2003 binary presentations. */
object PptReader {
    fun read(
        source: InputStream,
        operation: String,
        startSlide: Int = 1,
    ): DocumentResult {
        val reading = operation == "read"
        checkDocument(reading || operation == "inspect", "UNSUPPORTED_OPERATION")
        val compound = PptBinaryCompound(source)
        val records = PptBinaryRecords(compound.stream("PowerPoint Document"), compound.stream("Current User"))
        val count = records.slides.size
        val page = PptBinaryPage()
        if (reading) {
            checkDocument(startSlide in 1..count, "RANGE_OUT_OF_BOUNDS")
            for (i in startSlide - 1 until count) {
                if (page.full || !page.add(i + 1, records.text(records.slides[i]))) break
            }
        }
        val last = startSlide + page.entries.size - 1
        return DocumentResult(
            buildJsonObject {
                put("status", if (reading) "CONTENT_READ" else "INSPECTED")
                put("slideCount", count)
                put("partial", true)
                put("truncated", reading && (page.clipped || last < count))
                put(
                    "coverage",
                    if (reading) "current slides $startSlide..$last: text and notes" else "slide list only",
                )
                putJsonArray("warnings") {
                    add(
                        "Outline and textbox text only; no layout, charts, masters, media or embedded objects.",
                    )
                    if (page.clipped) add("Oversized slide text or speaker notes clipped at the text limit.")
                }
                if (reading) {
                    put("slides", JsonArray(page.entries))
                    if (last < count) put("nextCursor", last + 1)
                }
            },
        )
    }
}

internal class PptBinaryPage {
    val entries = mutableListOf<JsonObject>()
    var clipped = false
    private var remaining = DocumentLimits.TEXT
    val full: Boolean get() = remaining == 0 || entries.size == DocumentLimits.BLOCKS

    fun add(
        number: Int,
        slide: PptBinaryRecords.SlideText,
    ): Boolean {
        val overflow = slide.clipped || slide.body.length + slide.notes.length > remaining
        if (overflow && entries.isNotEmpty()) return false
        clipped = clipped || overflow
        val body = take(slide.body)
        val notes = take(slide.notes)
        entries +=
            buildJsonObject {
                put("slide", number)
                put("text", body)
                put("truncated", overflow)
                if (notes.isNotEmpty()) put("notes", notes)
            }
        return true
    }

    private fun take(value: String): String {
        var n = minOf(remaining, value.length)
        if (n in 1 until value.length && value[n - 1].isHighSurrogate()) n--
        remaining -= n
        return value.take(n)
    }
}
