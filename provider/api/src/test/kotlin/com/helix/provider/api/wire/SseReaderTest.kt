package com.helix.provider.api.wire

import org.junit.Assert.assertEquals
import org.junit.Test

class SseReaderTest {
    @Test
    fun stripsExactlyOneLeadingBomAcrossEveryByteBoundary() {
        val stream = "\uFEFFevent: first\rdata: \uFEFFvalue\r\r\uFEFFdata: ignored\r\r".toByteArray()
        for (split in 0..stream.size) {
            val reader = SseReader()
            val events =
                reader.feed(stream.copyOfRange(0, split)) +
                    reader.feed(stream.copyOfRange(split, stream.size)) + reader.finish()
            assertEquals("split $split", listOf(SseEvent("first", "\uFEFFvalue")), events)
        }
        val reader = SseReader()
        assertEquals(emptyList<SseEvent>(), reader.feed("\uFEFF\uFEFFdata: ignored\n\n".toByteArray()))
    }

    @Test
    fun crlfFramingIsIndependentOfEveryChunkBoundary() {
        val stream = "event: delta\r\ndata: a\r\ndata: b\r\n\r\nevent: delta\r\ndata: c\r\n\r\n".toByteArray()
        for (split in 0..stream.size) {
            val reader = SseReader()
            val actual =
                reader.feed(stream.copyOfRange(0, split)) +
                    reader.feed(stream.copyOfRange(split, stream.size)) + reader.finish()
            assertEquals("split at $split", listOf(SseEvent("delta", "a\nb"), SseEvent("delta", "c")), actual)
        }
    }

    @Test
    fun utf8SurrogateIsRejected() {
        val reader = SseReader()
        reader.feed(
            "data: ".toByteArray() + byteArrayOf(0xED.toByte(), 0xA0.toByte(), 0x80.toByte()) + "\n\n".toByteArray(),
        )
        assertEquals(true, reader.isFailed)
        assertEquals(true, reader.finish().isEmpty())
    }

    @Test
    fun incompleteUtf8AtEofCannotDispatchPendingEvent() {
        val reader = SseReader()
        reader.feed("data: valid\n".toByteArray() + byteArrayOf(0xE2.toByte(), 0x82.toByte()))
        assertEquals(true, reader.finish().isEmpty())
        assertEquals(true, reader.isFailed)
    }

    @Test
    fun lineLimitIsNotAChunkLimit() {
        val reader = SseReader()
        val actual = reader.feed((": ping\n".repeat(160_000) + "data: ok\n\n").toByteArray())
        assertEquals(false, reader.isFailed)
        assertEquals(1, actual.size)
    }

    @Test
    fun framingFailureDiscardsEarlierEventsInTheSameChunkAndStaysFailed() {
        val parser = SseReader()
        val invalid = "data: complete\n\n".toByteArray() + byteArrayOf(0xFF.toByte())
        assertEquals(emptyList<SseEvent>(), parser.feed(invalid))
        assertEquals("malformed utf8 leading byte", parser.failure)
        assertEquals(emptyList<SseEvent>(), parser.feed("data: later\n\n".toByteArray()))
        assertEquals(emptyList<SseEvent>(), parser.finish())
    }

    @Test
    fun cumulativeDataLimitCountsNewlinesAcrossChunks() {
        val parser = SseReader()
        val line = ("data:" + "a".repeat(524_287) + "\n").toByteArray()
        repeat(16) { parser.feed(line) }
        assertEquals(null, parser.failure)
        assertEquals(emptyList<SseEvent>(), parser.feed("data\n\n".toByteArray()))
        assertEquals("sse event data too large", parser.failure)
    }

    private fun types(events: List<SseEvent>): List<Pair<String, String>> = events.map { it.type to it.data }

    @Test
    fun parsesSimpleEvent() {
        val parser = SseReader()
        val events = parser.feed("event: ping\ndata: {\"a\":1}\n\n".toByteArray())
        assertEquals(listOf("ping" to """{"a":1}"""), types(events))
    }

    @Test
    fun eventTypeDefaultsToMessage() {
        val parser = SseReader()
        val events = parser.feed("data: bare\n\n".toByteArray())
        assertEquals(listOf("message" to "bare"), types(events))
    }

    @Test
    fun bareEventFieldYieldsMessageType() {
        // A bare `event` field has an empty value; the spec maps an empty event
        // type to "message".
        val parser = SseReader()
        val events = parser.feed("event\ndata: x\n\n".toByteArray())
        assertEquals(listOf("message" to "x"), types(events))
    }

    @Test
    fun multiLineDataJoinsWithLf() {
        val parser = SseReader()
        val events = parser.feed("data: l1\ndata: l2\n\n".toByteArray())
        assertEquals(listOf("message" to "l1\nl2"), types(events))
    }

    @Test
    fun crlfAndBareCrTerminateLines() {
        val crlf = SseReader().feed("event: a\r\ndata: x\r\n\r\n".toByteArray())
        assertEquals(listOf("a" to "x"), types(crlf))
        val bare = SseReader().feed("data: x\rdata: y\r\r".toByteArray())
        assertEquals(listOf("message" to "x\ny"), types(bare))
    }

    @Test
    fun commentsAreIgnored() {
        val parser = SseReader()
        val events = parser.feed(": keepalive\nevent: ping\ndata: {}\n\n".toByteArray())
        assertEquals(listOf("ping" to "{}"), types(events))
    }

    @Test
    fun leadingSpaceAfterColonIsStrippedOnce() {
        val parser = SseReader()
        val events = parser.feed("data:  double\n\n".toByteArray())
        assertEquals(listOf("message" to " double"), types(events))
    }

    @Test
    fun unknownAndReservedFieldsAreIgnored() {
        val parser = SseReader()
        val events = parser.feed("id: 42\nretry: 3000\ncustom: z\ndata: ok\n\n".toByteArray())
        assertEquals(listOf("message" to "ok"), types(events))
    }

    @Test
    fun arbitraryByteChunkingProducesSameEvents() {
        val fixture =
            buildString {
                append("event: response.output_text.delta\n")
                append("data: {\"delta\":\"héllo😀\"}\n\n")
                append("event: ping\ndata: {}\n\n")
            }.toByteArray()
        val oneByte = SseReader()
        val single =
            buildList {
                for (b in fixture) addAll(oneByte.feed(byteArrayOf(b)))
                addAll(oneByte.finish())
            }
        val whole = SseReader().feed(fixture)
        assertEquals(types(whole), types(single))
    }

    @Test
    fun multiByteUtf8SplitAcrossChunks() {
        // 😀 is F0 9F 98 80; feed it split 2+2, then finish the event.
        val prefix = "data: a".toByteArray()
        val emoji = byteArrayOf(0xF0.toByte(), 0x9F.toByte(), 0x98.toByte(), 0x80.toByte())
        val suffix = "\n\n".toByteArray()
        val parser = SseReader()
        val out = ArrayList<SseEvent>()
        out += parser.feed(prefix + emoji.copyOfRange(0, 2))
        out += parser.feed(emoji.copyOfRange(2, 4) + suffix)
        assertEquals(listOf("message" to "a😀"), types(out))
    }

    @Test
    fun incompleteUtf8TailWaitsForMoreBytes() {
        // The chunk ends inside a 3-byte sequence (é = C3 A9).
        val parser = SseReader()
        val first = parser.feed("data: a".toByteArray() + byteArrayOf(0xC3.toByte()))
        assertEquals(0, first.size)
        val rest = parser.feed(byteArrayOf(0xA9.toByte(), '\n'.code.toByte(), '\n'.code.toByte()))
        assertEquals(listOf("message" to "aé"), types(rest))
    }

    @Test
    fun malformedUtf8FailsParse() {
        val parser = SseReader()
        val events = parser.feed(byteArrayOf('d'.code.toByte(), 0xFF.toByte(), '\n'.code.toByte()))
        assertEquals(0, events.size)
        assertEquals(true, parser.isFailed)
        assertEquals(0, parser.feed("data: x\n\n".toByteArray()).size)
    }

    @Test
    fun overlongLineFailsParse() {
        // 1 MiB per-line bound (the parser's MAX_LINE_LENGTH), tripped as soon as
        // the line buffer crosses it — even before the line is terminated.
        val parser = SseReader()
        parser.feed("data: ".toByteArray() + "x".repeat(1_048_576).toByteArray())
        assertEquals(true, parser.isFailed)
    }

    @Test
    fun pendingEventWithoutFinalBlankLineIsDispatchedByFinish() {
        val parser = SseReader()
        assertEquals(0, parser.feed("event: done\ndata: {\"v\":1}\n".toByteArray()).size)
        assertEquals(listOf("done" to """{"v":1}"""), types(parser.finish()))
    }

    @Test
    fun partialLineWithoutBreakAtEndIsDiscarded() {
        val parser = SseReader()
        val events = parser.feed("data: complete\n\ndata: cut".toByteArray())
        assertEquals(listOf("message" to "complete"), types(events))
        assertEquals(0, parser.finish().size)
    }

    @Test
    fun eventWithoutDataIsNotDispatched() {
        val parser = SseReader()
        val events = parser.feed("event: only\nevent: other\ndata: real\n\n".toByteArray())
        assertEquals(listOf("other" to "real"), types(events))
    }
}
