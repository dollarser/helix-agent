package com.hilex.extensions.documents

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.xml.sax.Attributes
import org.xml.sax.ext.DefaultHandler2
import java.io.InputStream

/** Bounded text extraction; slide numbers are presentation positions, not part filenames. */
object PptxReader {
    internal const val MAIN = "application/vnd.openxmlformats-officedocument.presentationml.presentation.main+xml"
    private const val REL = DocxNamespaces.RELATIONSHIP
    private const val MALFORMED = "MALFORMED_DOCUMENT"

    fun read(
        source: InputStream,
        operation: String,
        startSlide: Int = 1,
    ): DocumentResult {
        checkDocument(operation == "inspect" || operation == "read", "UNSUPPORTED_OPERATION")
        val pack = DocxPackageReader.read(source, MAIN)
        val slides = slideParts(pack)
        val page = Page(startSlide)
        if (operation == "read") {
            checkDocument(startSlide in 1..slides.size, "RANGE_OUT_OF_BOUNDS")
            for (index in startSlide - 1 until slides.size) {
                if (!page.add(pack, slides[index], index + 1)) break
            }
        }
        return DocumentResult(page.metadata(operation, slides.size, pack.warnings))
    }

    internal fun slideParts(pack: DocxPackage): List<String> {
        val order = SlideOrder(pack)
        DocxXml.parse(pack.parts.getValue(pack.main), PRESENTATION to "presentation", order)
        return order.slides.toList()
    }

    private class SlideOrder(
        private val pack: DocxPackage,
    ) : DefaultHandler2() {
        val slides = linkedSetOf<String>()
        private val ids = hashSetOf<Long>()
        private var depth = 0
        private var list = false
        private var seenList = false

        override fun startElement(
            uri: String,
            localName: String,
            qName: String,
            attributes: Attributes,
        ) {
            depth++
            if (uri != PRESENTATION) return
            if (depth == 2 && localName == "sldIdLst") {
                checkDocument(!seenList, MALFORMED)
                seenList = true
                list = true
            }
            if (depth == 3 && list && localName == "sldId") {
                val id = attributes.getValue("id")?.toLongOrNull() ?: throw DocumentException(MALFORMED)
                checkDocument(id in 256L..2147483647L && ids.add(id), MALFORMED)
                val relation = pack.relations[attributes.getValue(REL, "id")] ?: throw DocumentException(MALFORMED)
                checkDocument(!relation.external && relation.type == "$REL/slide", MALFORMED)
                val target = DocxPackageReader.partTarget(pack.main, relation.target)
                checkDocument(target in pack.parts && slides.add(target), MALFORMED)
            }
        }

        override fun endElement(
            uri: String,
            localName: String,
            qName: String,
        ) {
            if (depth-- == 2) list = false
        }
    }

    private class Page(
        private val start: Int,
    ) {
        private val entries = mutableListOf<JsonObject>()
        private var remaining = DocumentLimits.TEXT
        private var clipped = false

        fun add(
            pack: DocxPackage,
            part: String,
            number: Int,
        ): Boolean = remaining > 0 && entries.size < DocumentLimits.BLOCKS && appendSlide(pack, part, number)

        private fun appendSlide(
            pack: DocxPackage,
            part: String,
            number: Int,
        ): Boolean {
            val body = PptxText(false, remaining)
            DocxXml.parse(pack.parts.getValue(part), PRESENTATION to "sld", body)
            val text = body.text()
            val notes = notes(pack, part, remaining - text.length)
            val noteText = notes?.text().orEmpty()
            val overflow = body.clipped || notes?.clipped == true
            if (overflow && entries.isNotEmpty()) return false // Retry this slide on a fresh page.
            clipped = clipped || overflow
            remaining -= text.length + noteText.length
            entries +=
                buildJsonObject {
                    put("slide", number)
                    put("text", text)
                    put("truncated", overflow)
                    if (noteText.isNotEmpty()) put("notes", noteText)
                }
            return true
        }

        private fun notes(
            pack: DocxPackage,
            part: String,
            limit: Int,
        ): PptxText? {
            val rels = DocxPackageReader.relationsFor(pack.parts, part).values.filter { it.type == "$REL/notesSlide" }
            if (rels.isEmpty()) return null
            checkDocument(rels.size == 1 && !rels.single().external, MALFORMED)
            val target = DocxPackageReader.partTarget(part, rels.single().target)
            val bytes = pack.parts[target] ?: throw DocumentException(MALFORMED)
            return PptxText(true, limit).also { DocxXml.parse(bytes, PRESENTATION to "notes", it) }
        }

        fun metadata(
            operation: String,
            count: Int,
            warnings: List<String>,
        ): JsonObject =
            buildJsonObject {
                val reading = operation == "read"
                val last = if (reading) start + entries.size - 1 else 0
                put("status", if (reading) "CONTENT_READ" else "INSPECTED")
                put("slideCount", count)
                put("partial", true)
                put("truncated", reading && (clipped || last < count))
                val coverage = if (reading) "slide text and speaker-note bodies $start..$last" else "slide list only"
                put("coverage", coverage)
                putJsonArray("warnings") {
                    add("Shape and table text in document order; no layout, images, charts, masters or rendering.")
                    add("External content is not fetched; embedded objects are not executed.")
                    if (clipped) add("Oversized slide text or speaker notes clipped at the text limit.")
                    warnings.forEach(::add)
                }
                if (reading) {
                    put("slides", JsonArray(entries))
                    if (last < count) put("nextCursor", last + 1)
                }
            }
    }
}
