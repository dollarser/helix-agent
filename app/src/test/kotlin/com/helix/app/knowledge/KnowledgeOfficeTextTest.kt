package com.helix.app.knowledge

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class KnowledgeOfficeTextTest {
    @Test fun boundedTablePreviewKeepsWordLocationsAndRetainsWholeCodePoints() {
        val page =
            KnowledgeOfficePage(
                "docx",
                Json
                    .parseToJsonElement(
                        """{
          "blockCount":4,"warnings":[],"blocks":[
          {"location":"block:1","kind":"paragraph","text":"one","truncated":false},
          {"location":"block:2","kind":"tableRow","table":1,"row":2,"text":"A\n😀B","truncated":false}]}
        """,
                    ).jsonObject,
                1,
            )
        val collector = OfficeImportText("docx", 8)
        collector.append(page)
        val result = collector.result(4, null)
        assertEquals("one\n\nA\n", result.text)
        val range =
            result.coverage
                .getValue("blocks")
                .jsonArray
                .last()
                .jsonObject
        assertEquals(1, range.getValue("table").jsonPrimitive.int)
        assertEquals(2, range.getValue("row").jsonPrimitive.int)
        assertEquals(2, range.getValue("block").jsonPrimitive.int)
        assertEquals("partial", range.getValue("state").jsonPrimitive.content)
        assertEquals(
            "A\n",
            result.text.substring(range.getValue("start").jsonPrimitive.int, range.getValue("end").jsonPrimitive.int),
        )
        assertTrue(result.incomplete)
        assertFalse(collector.hasCapacity)
    }

    @Test fun slidesReadOnlyOneOriginalLocationAndContinueByCodePointThroughNotes() {
        for (format in listOf("ppt", "pptx")) {
            val page = slides(format, false)
            val original = page.read(1, 1)
            assertEquals("😀", original.getValue("text").jsonPrimitive.content)
            assertEquals(2, original.getValue("nextOffset").jsonPrimitive.int)
            val rest = page.read(2, 4096)
            assertEquals("\n\nSpeaker notes:\nFirst", rest.getValue("text").jsonPrimitive.content)
            assertFalse(rest.getValue("truncated").jsonPrimitive.boolean)
            assertEquals(2, rest.getValue("slide").jsonPrimitive.int)
            val preview = OfficeImportText(format, 1024).also { it.append(page) }.result(3, null)
            val first =
                preview.coverage
                    .getValue("slides")
                    .jsonArray
                    .first()
                    .jsonObject
            assertEquals(
                page
                    .read(0, 4096)
                    .getValue("text")
                    .jsonPrimitive.content,
                preview.text.substring(
                    first.getValue("start").jsonPrimitive.int,
                    first.getValue("end").jsonPrimitive.int,
                ),
            )
            assertThrows(IllegalArgumentException::class.java) { page.read(Int.MAX_VALUE, 1) }
        }
    }

    @Test fun parserClippingDiffersFromPaginationAndFailureRetainsObservedCoverage() {
        val page = slides("ppt", true)
        val last = page.read(0, 4096)
        assertTrue(last.getValue("truncated").jsonPrimitive.boolean)
        assertFalse("nextOffset" in last)
        assertFalse("totalCharacters" in last)
        val result = OfficeImportText("ppt", 1024).also { it.append(page) }.result(3, "TIMED_OUT")
        assertEquals(
            "TIMED_OUT",
            result.coverage
                .getValue("reason")
                .jsonPrimitive.content,
        )
        assertEquals(
            2,
            result.coverage
                .getValue("processedSlides")
                .jsonPrimitive.int,
        )
        assertEquals(
            "application/vnd.ms-powerpoint",
            result.coverage
                .getValue("confirmedMime")
                .jsonPrimitive.content,
        )
        val failed = OfficeImportText("ppt", 0).result(null, "MALFORMED_DOCUMENT").coverage
        assertFalse("confirmedMime" in failed)
        assertFalse("totalSlides" in failed)
        assertEquals(0, failed.getValue("processedSlides").jsonPrimitive.int)
        assertTrue(failed.getValue("truncated").jsonPrimitive.boolean)
    }

    @Test fun emptySlidesCannotExhaustMetadataOrInventSearchableContent() {
        val collector = OfficeImportText("pptx", 16)
        for (start in 1..257 step 32) {
            val slides =
                (start..minOf(start + 31, 257)).joinToString(",") {
                    """{"slide":$it,"text":"","truncated":false}"""
                }
            val raw = Json.parseToJsonElement("""{"slideCount":257,"slides":[$slides],"warnings":[]}""").jsonObject
            collector.append(KnowledgeOfficePage("pptx", raw, start))
        }
        val result = collector.result(257, null)
        assertEquals("", result.text)
        assertFalse(collector.hasCapacity)
        assertEquals(
            256,
            result.coverage
                .getValue("processedSlides")
                .jsonPrimitive.int,
        )
        assertTrue(
            result.coverage
                .getValue("truncated")
                .jsonPrimitive.boolean,
        )
    }

    @Test fun genericMimeUsesOnlyKnownExtensionsAndExplicitMimeWins() {
        for ((mime, format) in knowledgeOfficeTypes) {
            assertEquals(mime, knowledgeImportMime("application/octet-stream", "My File.${format.uppercase()}"))
            assertEquals(mime, knowledgeImportMime("$mime; parameter=1", "other.pdf"))
        }
        assertEquals("text/plain", knowledgeImportMime("text/plain", "wrong.pptx"))
        assertEquals("application/octet-stream", knowledgeImportMime("application/octet-stream", "x.pptx.exe"))
    }

    private fun slides(
        format: String,
        clipped: Boolean,
    ) = KnowledgeOfficePage(
        format,
        Json
            .parseToJsonElement(
                """{
        "slideCount":3,"warnings":[],"slides":[
        {"slide":2,"text":"A😀","notes":"First","truncated":$clipped},
        {"slide":3,"text":"second","truncated":false}]}
    """,
            ).jsonObject,
        2,
    )
}
