package com.hilex.runtime.cli.app

import com.hilex.core.model.ModelEvent
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AntigravityStreamTest {
    @Test fun bomCommentsMultilineJsonAndBareCrWorkOneByteAtATime() {
        val decoder = AntigravityStreamDecoder(emptyMap()) { _, _ -> error("No replay") }
        val json = frame("""[{"text":"甲\uFEFF乙"}]""", "STOP").removePrefix("data: {").trimEnd()
        val bytes = "\uFEFF: heartbeat\revent: message\rdata: {\rdata: $json\r\r".toByteArray()
        val events = bytes.flatMap { decoder.feed(byteArrayOf(it)) } + decoder.finish()
        assertEquals("甲\uFEFF乙", events.filterIsInstance<ModelEvent.TextDelta>().single().text)
        assertEquals("stop", (events.last() as ModelEvent.Completed).finishReason)
    }

    @Test fun terminalStopsBeforeMalformedTailAndEarlierDeltaSurvivesFailure() {
        val invalid = byteArrayOf(0xff.toByte())
        for (reason in listOf(null, "STOP")) {
            val decoder = AntigravityStreamDecoder(emptyMap()) { _, _ -> error("No replay") }
            val events = decoder.feed(frame("""[{"text":"ok"}]""", reason).toByteArray() + invalid)
            assertEquals("ok", (events.first() as ModelEvent.TextDelta).text)
            if (reason ==
                null
            ) {
                assertTrue(events.last() is ModelEvent.Error)
            } else {
                assertTrue(events.last() is ModelEvent.Completed)
            }
            assertTrue(decoder.finish().isEmpty())
        }
    }

    @Test fun emptyDataAndTruncatedUtf8EndInProtocolError() {
        for (wire in listOf("data:\n\n".toByteArray(), byteArrayOf(0xef.toByte(), 0xbb.toByte()))) {
            val decoder = AntigravityStreamDecoder(emptyMap()) { _, _ -> error("No replay") }
            assertTrue((decoder.feed(wire) + decoder.finish()).single() is ModelEvent.Error)
            assertTrue(decoder.finish().isEmpty())
        }
    }

    @Test fun subscriptionLimitCountsWireBytesForLinesAndChargesDataFieldForFrames() {
        val limit = 2 * 1024 * 1024
        val comment = ":a" + "é".repeat((limit - 2) / 2)
        val terminal = frame("[]", "MAX_TOKENS")
        val decoder = AntigravityStreamDecoder(emptyMap()) { _, _ -> error("No replay") }
        assertEquals(1, decoder.feed((comment + "\n" + terminal).toByteArray()).count { it is ModelEvent.Completed })
        val oversized = AntigravityStreamDecoder(emptyMap()) { _, _ -> error("No replay") }
        assertTrue(oversized.feed((comment + "a").toByteArray()).single() is ModelEvent.Error)

        // The first data line leaves six UTF-16 units of room, including the next field prefix.
        val first = "data:" + " ".repeat(limit - 6) + "\n"
        for ((last, expectedError) in listOf("data: " to false, "data:  " to true)) {
            val decoderForFrame = AntigravityStreamDecoder(emptyMap()) { _, _ -> error("No replay") }
            assertTrue(decoderForFrame.feed(first.toByteArray()).isEmpty())
            assertEquals(
                expectedError,
                decoderForFrame.feed((last + "\n").toByteArray()).any { it is ModelEvent.Error },
            )
        }
    }

    @Test fun emptyTokenLimitedResponseRetainsItsTerminalReason() {
        val decoder = AntigravityStreamDecoder(emptyMap()) { _, _ -> error("No tool replay") }
        val events = decoder.feed(frame("[]", "MAX_TOKENS").toByteArray()) + decoder.finish()
        assertEquals("length", events.filterIsInstance<ModelEvent.Completed>().single().finishReason)
        assertFalse(events.any { it is ModelEvent.Error || it is ModelEvent.TextDelta })
    }

    @Test fun fragmentedUtf8AndCrLfProduceOneTerminal() {
        val decoder = AntigravityStreamDecoder(emptyMap()) { _, _ -> error("No tool replay") }
        val bytes = frame("""[{"text":"你好"}]""", "STOP").replace("\n", "\r\n").toByteArray()
        val events = bytes.flatMap { decoder.feed(byteArrayOf(it)) } + decoder.finish()
        assertEquals("你好", events.filterIsInstance<ModelEvent.TextDelta>().joinToString("") { it.text })
        assertEquals(1, events.count { it is ModelEvent.Completed })
        assertTrue(decoder.finish().isEmpty())
    }

    @Test fun toolCallsWaitForStopAndDurableSignedReplay() {
        var saved = false
        val name = AntigravityRequest.wireName("files_read")
        val decoder =
            AntigravityStreamDecoder(mapOf(name to "files_read")) { _, parts ->
                assertTrue(parts.toString().contains("signature"))
                saved = true
            }
        val first =
            decoder.feed(
                frame(
                    """[{"functionCall":{"name":"$name","args":{}},"thoughtSignature":"signature"}]""",
                ).toByteArray(),
            )
        assertTrue(first.isEmpty())
        assertFalse(saved)
        val last = decoder.feed(frame("[]", "STOP").toByteArray())
        assertTrue(saved)
        assertEquals(1, last.count { it is ModelEvent.ToolCallStarted })
        assertEquals("tool_calls", (last.last() as ModelEvent.Completed).finishReason)
    }

    @Test fun missingStopAndLengthNeverReleasePendingTools() {
        val name = AntigravityRequest.wireName("files_read")
        listOf(false, true).forEach { length ->
            val decoder = AntigravityStreamDecoder(mapOf(name to "files_read")) { _, _ -> error("No replay") }
            val pending = decoder.feed(frame("""[{"functionCall":{"name":"$name","args":{}}}]""").toByteArray())
            val final = if (length) decoder.feed(frame("[]", "MAX_TOKENS").toByteArray()) else decoder.finish()
            assertFalse((pending + final).any { it is ModelEvent.ToolCallStarted })
            assertTrue(final.last() is ModelEvent.Error || final.last() is ModelEvent.Completed)
        }
    }

    @Test fun replayPersistenceFailureCannotPublishSuccessfulTools() {
        val name = AntigravityRequest.wireName("files_read")
        val decoder = AntigravityStreamDecoder(mapOf(name to "files_read")) { _, _ -> error("Disk failure") }
        val events =
            decoder.feed(
                frame(
                    """[{"functionCall":{"name":"$name","args":{}}}]""",
                    "STOP",
                ).toByteArray(),
            )
        assertTrue(events.last() is ModelEvent.Error)
        assertFalse(events.any { it is ModelEvent.ToolCallStarted })
    }

    @Test fun plainLongReplyIsNotLimitedByReplayHistoryOrTotalResponseBytes() {
        val decoder = AntigravityStreamDecoder(emptyMap()) { _, _ -> error("No tool replay") }
        val data = frame("""[{"text":"${"a".repeat(100000)}"}]""").toByteArray()
        var count = 0
        repeat(96) {
            val events = decoder.feed(data)
            assertFalse(events.any { it is ModelEvent.Error })
            count += events.filterIsInstance<ModelEvent.TextDelta>().sumOf { it.text.length }
        }
        assertEquals(9600000, count)
        assertTrue(decoder.feed(frame("[]", "STOP").toByteArray()).last() is ModelEvent.Completed)
    }

    @Test fun malformedOrOversizedFrameHasOneFailure() {
        listOf("data: {broken}\n\n".toByteArray(), ByteArray(2 * 1024 * 1024 + 1) { 65 }).forEach { bytes ->
            val decoder = AntigravityStreamDecoder(emptyMap()) { _, _ -> error("No replay") }
            val events = decoder.feed(bytes)
            assertEquals(1, events.filterIsInstance<ModelEvent.Error>().size)
            assertTrue(decoder.finish().isEmpty())
        }
    }

    @Test fun utf8SpoolEncodingPreservesEmojiAcrossDeltaBoundary() {
        val text = "a".repeat(65535) + "\uD83D\uDE80" + "tail"
        val encoded = antigravityChunks(text).map { it.toByteArray(Charsets.UTF_8).toString(Charsets.UTF_8) }
        assertEquals(text, encoded.joinToString(""))
    }

    @Test fun finalStopFrameWithoutBlankSeparatorStillTerminatesOnce() {
        val decoder = AntigravityStreamDecoder(emptyMap()) { _, _ -> error("No replay") }
        val events = decoder.feed(frame("""[{"text":"done"}]""", "STOP").trimEnd().toByteArray()) + decoder.finish()
        assertEquals(1, events.filterIsInstance<ModelEvent.Completed>().size)
        assertFalse(events.any { it is ModelEvent.Error })
    }

    private fun frame(
        parts: String,
        reason: String? = null,
    ): String {
        val candidate =
            buildJsonObject {
                put(
                    "content",
                    buildJsonObject {
                        put(
                            "parts",
                            kotlinx.serialization.json.Json
                                .parseToJsonElement(parts),
                        )
                    },
                )
                reason?.let { put("finishReason", it) }
            }
        val root =
            buildJsonObject { put("response", buildJsonObject { put("candidates", JsonArray(listOf(candidate))) }) }
        return "data: $root\n\n"
    }
}
