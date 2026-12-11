package com.hilex.runtime.cli.app

import okio.Buffer
import okio.buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class CodexSmokeStreamTest {
    private val delta = "data: {\"type\":\"response.output_text.delta\",\"delta\":\"HELIX_OK\"}\n\n"
    private val completed = "data: {\"type\":\"response.completed\",\"response\":{\"status\":\"completed\"}}\n\n"

    @Test fun completedResponsePasses() {
        assertEquals("HELIX_OK", CodexSmokeStream.read(Buffer().writeUtf8(delta + completed)))
    }

    @Test fun matchingTextWithoutCompletionFails() {
        assertEquals("response-incomplete", failure(delta).stage)
    }

    @Test fun doneMarkerDoesNotProveCompletion() {
        assertEquals("response-incomplete", failure(delta + "data: [DONE]\n\n").stage)
    }

    @Test fun failedTerminalDoesNotPassWithMatchingText() {
        assertEquals("response-terminal", failure(delta + "data: {\"type\":\"response.failed\"}\n\n").stage)
    }

    @Test fun completedEventWithIncompleteStatusFails() {
        val event = "data: {\"type\":\"response.completed\",\"response\":{\"status\":\"incomplete\"}}\n\n"
        assertEquals("response-terminal", failure(delta + event).stage)
    }

    @Test fun oversizedLineIsRejectedBeforeItIsConsumed() {
        val source = Buffer().writeUtf8("x".repeat((CodexSubscriptionSmoke.MAX_STREAM_BYTES * 2).toInt()))
        val original = source.size
        assertEquals(
            "response-too-large",
            assertThrows(CodexSmokeException::class.java) {
                CodexSmokeStream.read(source)
            }.stage,
        )
        org.junit.Assert.assertTrue(source.size >= original - CodexSubscriptionSmoke.MAX_STREAM_BYTES - 1)
    }

    @Test fun completionMustFitWithin256KiB() {
        val terminalLine = completed.removeSuffix("\n")
        val padding = " ".repeat(256 * 1024 - delta.length - terminalLine.length - 2)
        val prefix = ":$padding\n$delta"
        assertEquals("HELIX_OK", CodexSmokeStream.read(Buffer().writeUtf8(prefix + terminalLine)))
        assertEquals("response-too-large", failure(":" + prefix + terminalLine).stage)
    }

    @Test fun malformedEventFailsWithProtocolStage() {
        assertEquals("response-protocol", failure("data: [1,2,3]\n\n").stage)
        assertEquals("response-protocol", failure("data: {broken\n\n").stage)
    }

    @Test fun outputBeyondTextLimitFails() {
        val event = "data: {\"type\":\"response.output_text.delta\",\"delta\":\"" + "x".repeat(65) + "\"}\n\n"
        assertEquals("output-too-large", failure(event + completed).stage)
    }

    @Test fun completionDoesNotReadAgainEvenIfSocketWouldFail() {
        val body = Buffer().writeUtf8(delta + completed)
        val source =
            object : okio.Source {
                override fun read(
                    sink: Buffer,
                    byteCount: Long,
                ): Long {
                    if (body.size == 0L) throw java.io.IOException("socket closed after completed response")
                    return body.read(sink, minOf(byteCount, 1L))
                }

                override fun timeout() = okio.Timeout.NONE

                override fun close() = Unit
            }
        assertEquals("HELIX_OK", CodexSmokeStream.read(source.buffer()))
    }

    private fun failure(body: String): CodexSmokeException =
        assertThrows(CodexSmokeException::class.java) { CodexSmokeStream.read(Buffer().writeUtf8(body)) }
}
