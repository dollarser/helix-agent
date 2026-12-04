package com.hilex.extensions.documents

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class PptxReaderTest {
    // Original two-slide python-pptx 1.0.2 fixture; the slide ID list reverses creation order.
    private val deck = checkNotNull(javaClass.getResourceAsStream("/PptxStationChecks.pptx")).use { it.readBytes() }
    private val slidePart = "ppt/slides/slide2.xml"

    private fun changed(
        part: String,
        edit: (String) -> String,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        val parts = linkedMapOf<String, ByteArray>()
        ZipInputStream(deck.inputStream()).use { source ->
            while (true) {
                val entry = source.nextEntry ?: break
                parts[entry.name] = source.readBytes()
            }
        }
        val original = parts.getValue(part).decodeToString()
        val modified = edit(original)
        check(original != modified)
        parts[part] = modified.encodeToByteArray()
        ZipOutputStream(out).use { target ->
            parts.forEach { (name, bytes) ->
                target.putNextEntry(ZipEntry(name))
                target.write(bytes)
                target.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun read(
        bytes: ByteArray = deck,
        start: Int = 1,
    ): JsonObject = PptxReader.read(bytes.inputStream(), "read", start).metadata

    @Test fun readsOrderedShapeTextTableAndMatchingNotes() {
        val result = read()
        val slides = result.getValue("slides").jsonArray
        assertEquals("2", result["slideCount"].toString())
        assertEquals("false", result["truncated"].toString())
        assertEquals("1", slides[0].jsonObject["slide"].toString())
        assertEquals(
            "Field guide\nBefore departure\nCheck the map.\nRecord observations.",
            slides[0]
                .jsonObject
                .getValue("text")
                .jsonPrimitive.content,
        )
        assertEquals(
            "Carry a spare map.",
            slides[0]
                .jsonObject
                .getValue("notes")
                .jsonPrimitive.content,
        )
        val table =
            slides[1]
                .jsonObject
                .getValue("text")
                .jsonPrimitive.content
        assertEquals("Readings\nStation\tStatus\n北站\tReady", table)
        assertEquals(
            "Measure twice.",
            slides[1]
                .jsonObject
                .getValue("notes")
                .jsonPrimitive.content,
        )
        assertEquals(slides[1], read(start = 2).getValue("slides").jsonArray.single())
    }

    @Test fun emptyTableCellsKeepLeadingMiddleTrailingColumnsAndEmptyRows() {
        fun cell(text: String) = "<a:tc><a:txBody><a:p><a:r><a:t>$text</a:t></a:r></a:p></a:txBody></a:tc>"

        fun row(vararg values: String) = values.joinToString("", "<a:tr>", "</a:tr>", transform = ::cell)
        val rows = row("", "产品", "") + row("甲", "", "80") + row("", "", "") + row("", "", "末")
        val bytes =
            changed("ppt/slides/slide1.xml") {
                it.replace(Regex("<a:tr .*?</a:tbl>"), "$rows</a:tbl>").replace("Readings", "")
            }
        val page =
            read(bytes, start = 2)
                .getValue("slides")
                .jsonArray
                .single()
                .jsonObject
        assertEquals("\t产品\t\n甲\t\t80\n\t\t\n\t\t末", page.getValue("text").jsonPrimitive.content)
    }

    @Test fun imageOnlySlideReturnsNoInventedTextOrNotes() {
        val result = checkNotNull(javaClass.getResourceAsStream("/PptxSignal.pptx")).use { PptxReader.read(it, "read") }
        val slide =
            result.metadata
                .getValue("slides")
                .jsonArray
                .single()
                .jsonObject
        assertEquals("", slide.getValue("text").jsonPrimitive.content)
        assertFalse("notes" in slide)
        assertEquals("true", result.metadata["partial"].toString())
        assertTrue("no layout, images" in result.metadata.getValue("warnings").toString())
    }

    @Test fun inspectDoesNotReturnProseAndRangeIsChecked() {
        val inspected = PptxReader.read(deck.inputStream(), "inspect").metadata
        assertFalse("slides" in inspected || "Carry a spare map" in inspected.toString())
        assertEquals("2", inspected["slideCount"].toString())
        assertEquals("RANGE_OUT_OF_BOUNDS", assertThrows(DocumentException::class.java) { read(start = 3) }.code)
    }

    @Test fun clipsOversizedSlideAndAdvancesWithoutLosingFollowingSlide() {
        val large = changed(slidePart) { it.replace("Field guide", "x".repeat(DocumentLimits.TEXT + 1)) }
        val result = read(large)
        val one =
            result
                .getValue("slides")
                .jsonArray
                .single()
                .jsonObject
        assertEquals(
            DocumentLimits.TEXT,
            one
                .getValue("text")
                .jsonPrimitive.content.length,
        )
        assertEquals("true", result["truncated"].toString())
        assertEquals("true", one["truncated"].toString())
        assertEquals("2", result["nextCursor"].toString())
        assertEquals(read(start = 2), read(large, 2))
    }

    @Test fun defersWholeSlideIfOnlyRemainingBudgetWouldClipIt() {
        val large = changed("ppt/slides/slide1.xml") { it.replace("Readings", "x".repeat(DocumentLimits.TEXT - 60)) }
        assertEquals("2", read(large)["nextCursor"].toString())
        assertEquals("false", read(large, 2)["truncated"].toString())
    }

    @Test fun neverUsesNotesFooterOrAnUnrelatedSlideAsNotes() {
        val footer = changed("ppt/notesSlides/notesSlide2.xml") { it.replace("type=\"body\"", "type=\"ftr\"") }
        assertFalse(
            "notes" in
                read(footer)
                    .getValue("slides")
                    .jsonArray
                    .first()
                    .jsonObject,
        )
        val rels = "ppt/slides/_rels/slide2.xml.rels"
        val external =
            changed(rels) {
                it.replace(
                    "Target=\"../notesSlides/notesSlide2.xml\"",
                    "TargetMode=\"External\" Target=\"https://example.invalid/\"",
                )
            }
        assertMalformed(external)
        assertMalformed(changed(rels) { it.replace("../notesSlides/notesSlide2.xml", "slide1.xml") })
    }

    @Test fun rejectsDuplicateSlideIdMissingPartWrongKindAndInvalidXml() {
        assertMalformed(changed("ppt/presentation.xml") { it.replace("id=\"257\"", "id=\"256\"") })
        val relationships = "ppt/_rels/presentation.xml.rels"
        assertMalformed(changed(relationships) { it.replace("slides/slide2.xml", "slides/absent.xml") })
        assertMalformed(changed(relationships) { it.replace("relationships/slide\"", "relationships/image\"") })
        assertMalformed(changed(slidePart) { it.replace("<p:sld ", "<!DOCTYPE sld><p:sld ") })
    }

    @Test fun rejectsOversizedInflatedPart() {
        val large = changed(slidePart) { it.replace("Field guide", "x".repeat(DocxXml.MAX_BYTES)) }
        assertEquals("RESOURCE_LIMIT", assertThrows(DocumentException::class.java) { read(large) }.code)
    }

    private fun assertMalformed(bytes: ByteArray) {
        val failure = assertThrows(DocumentException::class.java) { read(bytes) }
        assertTrue(failure.code, failure.code == "MALFORMED_DOCUMENT")
    }
}
