package com.helix.extensions.documents

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

/** Independently exported by Spire.Presentation 11.8.1. No runtime or test library dependency. */
class PptBinaryReaderTest {
    @Test
    fun readsSlideTextAndAssociatedSpeakerNotesThroughShortReads() {
        val input =
            object : ByteArrayInputStream(sample("Ordered")) {
                override fun read(
                    b: ByteArray,
                    off: Int,
                    len: Int,
                ): Int = super.read(b, off, minOf(7, len))
            }
        val result = PptReader.read(input, "read").metadata
        assertEquals(2, result.getValue("slideCount").jsonPrimitive.int)
        val rows = result.getValue("slides").jsonArray
        assertSlide(rows[0].jsonObject, 1, "Cobalt opening", "Speaker cobalt only")
        assertSlide(rows[1].jsonObject, 2, "Amber closing 月", "Speaker amber only")
        assertFalse(result.toString().contains("Click to edit Master"))
        assertFalse(result.containsKey("nextCursor"))
        assertEquals("false", result.getValue("truncated").jsonPrimitive.content)
        assertEquals("true", result.getValue("partial").jsonPrimitive.content)
    }

    @Test
    fun newestDocumentOrdersSlidesWhileOlderEditSuppliesTheirPersistMappings() {
        // Append-only save of Ordered: only document persist ID 1 is remapped. A second reader
        // (Spire) opened this save as Amber/Speaker amber first, Cobalt/Speaker cobalt second.
        val result = read("Incremental", "read").getValue("slides").jsonArray
        assertSlide(result[0].jsonObject, 1, "Amber closing 月", "Speaker amber only")
        assertSlide(result[1].jsonObject, 2, "Cobalt opening", "Speaker cobalt only")
        assertEquals(2, result.size)
        val info = read("Incremental", "inspect")
        assertEquals(2, info.getValue("slideCount").jsonPrimitive.int)
        assertFalse(info.containsKey("slides"))
        assertFalse(info.toString().contains("Cobalt"))
    }

    @Test
    fun defersOverflowSlideToNextCursorThenDisclosesClipping() {
        val first = read("OversizeSlide", "read")
        assertEquals(2, first.getValue("nextCursor").jsonPrimitive.int)
        assertEquals(
            "false",
            first
                .getValue("slides")
                .jsonArray
                .single()
                .jsonObject["truncated"]
                .toString(),
        )
        val middle = read("OversizeSlide", "read", 2)
        assertEquals(3, middle.getValue("nextCursor").jsonPrimitive.int)
        assertEquals("true", middle.getValue("truncated").jsonPrimitive.content)
        assertTrue(middle.getValue("warnings").toString().contains("clipped"))
        assertEquals(
            "true",
            middle
                .getValue("slides")
                .jsonArray
                .single()
                .jsonObject["truncated"]
                .toString(),
        )
        val text =
            middle
                .getValue("slides")
                .jsonArray
                .single()
                .jsonObject
                .getValue("text")
                .jsonPrimitive.content
        assertEquals(DocumentLimits.TEXT, text.length)
        assertTrue(text.contains("Ω"))
        val last = read("OversizeSlide", "read", 3)
        assertTrue(
            last
                .getValue("slides")
                .jsonArray
                .single()
                .toString()
                .contains("after limit"),
        )
        assertFalse(last.containsKey("nextCursor"))
    }

    @Test
    fun refusesEncryptedAndInvalidRequestsWithoutReturningContent() {
        failure("ENCRYPTED_OR_UNSUPPORTED_SECURITY") { read("Encrypted", "inspect") }
        failure("RANGE_OUT_OF_BOUNDS") { read("Ordered", "read", 3) }
        failure("RANGE_OUT_OF_BOUNDS") { read("Ordered", "read", 0) }
        failure("UNSUPPORTED_OPERATION") { read("Ordered", "view") }
    }

    @Test
    fun rejectsTruncatedSectorAndCyclicDirectoryChain() {
        val bytes = sample("Ordered")
        failure("MALFORMED_DOCUMENT") { PptReader.read(bytes.copyOf(bytes.size - 1).inputStream(), "read") }
        val size = 1 shl bytes.pptU16(30)
        val directory = bytes.pptInt(48)
        val fatOffset = (bytes.pptInt(76) + 1) * size
        writeInt(bytes, fatOffset + directory * 4, directory)
        failure("MALFORMED_DOCUMENT") { PptReader.read(bytes.inputStream(), "inspect") }
    }

    @Test
    fun rejectsEditSelfReferenceAndBrokenPersistPointer() {
        val cfb = PptBinaryCompound(sample("Incremental").inputStream())
        val stream = cfb.stream("PowerPoint Document")
        val current = cfb.stream("Current User")
        val edit = current.pptInt(16)
        val cyclic = stream.clone().also { writeInt(it, edit + 16, edit) }
        failure("MALFORMED_DOCUMENT") { PptBinaryRecords(cyclic, current) }
        writeInt(stream, edit + 20, Int.MAX_VALUE)
        failure("MALFORMED_DOCUMENT") { PptBinaryRecords(stream, current) }
    }

    private fun assertSlide(
        row: JsonObject,
        number: Int,
        text: String,
        notes: String,
    ) {
        assertEquals(number, row.getValue("slide").jsonPrimitive.int)
        val body = row.getValue("text").jsonPrimitive.content
        assertTrue(body.contains(text))
        assertFalse(body.contains(notes))
        assertEquals(notes, row.getValue("notes").jsonPrimitive.content)
    }

    private fun read(
        name: String,
        operation: String,
        start: Int = 1,
    ): JsonObject = PptReader.read(sample(name).inputStream(), operation, start).metadata

    private fun sample(name: String): ByteArray =
        requireNotNull(javaClass.getResourceAsStream("/PptBinary$name.ppt")).use { it.readBytes() }

    private fun failure(
        code: String,
        block: () -> Unit,
    ) {
        assertEquals(code, assertThrows(DocumentException::class.java) { block() }.code)
    }

    private fun writeInt(
        bytes: ByteArray,
        offset: Int,
        value: Int,
    ) {
        repeat(4) { bytes[offset + it] = (value ushr (it * 8)).toByte() }
    }
}
