package com.hilex.app.terminal

import com.hilex.runtime.proot.core.PtyOutputBuffer
import com.hilex.runtime.proot.core.PtyOutputPage
import com.hilex.runtime.proot.core.PtyProcessIdentity
import com.hilex.runtime.proot.core.PtySessionOrigin
import com.hilex.runtime.proot.core.PtySessionRecord
import com.hilex.runtime.proot.ipc.PtySessionKey
import com.hilex.runtime.proot.ipc.PtySessionReply
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class TerminalShellReadinessTest {
    private val key = PtySessionKey("new", "g", "new")
    private val running =
        PtySessionRecord(
            PtySessionOrigin("new", "g", "new", "/workspace", "runtime", 1, 1, 1, 60_001),
        ).started(PtyProcessIdentity(123, 42))

    @Test fun newRunningShellRequiresActualPromptAndPreservesReadCursor() {
        val prefix = byteArrayOf(0xff.toByte()) + "/work".toByteArray()
        val pages = ArrayDeque(listOf(PtyOutputPage("1", prefix, false, false), page("space$ ", "2")))
        val cursors = mutableListOf<String?>()
        val reply =
            awaitShellPrompt(key, {
                cursors.add(it)
                PtySessionReply(running, page = pages.removeFirst())
            }, pause = {})
        assertEquals(running, reply.record)
        assertEquals(listOf(null, "1"), cursors)
        val preview = requireNotNull(reply.page)
        assertArrayEquals(prefix + "space$ ".toByteArray(), preview.bytes)
        assertEquals("2", preview.cursor)
    }

    @Test fun firstDisplayUsesPreviewOnceAndResumedDisplayAlwaysUsesItsCursor() {
        val preview = page("/workspace$ ", "1")
        val live = page("more", "2")
        val requests = mutableListOf<String?>()

        fun reader() =
            TerminalOutputReader(preview) {
                requests.add(it)
                live
            }

        val fresh = reader()
        assertEquals(preview, fresh.read(null))
        assertTrue(requests.isEmpty())
        assertEquals(live, fresh.read(preview.cursor))
        assertEquals(live, fresh.read(null))
        val resumed = reader()
        assertEquals(live, resumed.read("saved"))
        assertEquals(live, resumed.read(null))
        assertEquals(listOf("1", null, "saved", null), requests)
    }

    @Test fun statusAloneAndLostOutputCannotPretendInteractiveReadiness() {
        val pages = ArrayDeque(listOf(page("/work", "1"), page("space$ ", "2", gap = true)))
        var time = 0L
        val failure =
            assertThrows(IllegalStateException::class.java) {
                awaitShellPrompt(
                    key,
                    { PtySessionReply(running, page = pages.removeFirst()) },
                    clock = { time },
                    pause = { time += 8_000_000_000L },
                )
            }
        assertEquals("SHELL_START_TIMEOUT", failure.message)
    }

    @Test fun previewRetainsGapAndStartsAtSurvivingBytes() {
        val pages = ArrayDeque(listOf(page("old", "1"), page("/work", "4", gap = true), page("space$ ", "5")))
        val reply = awaitShellPrompt(key, { PtySessionReply(running, page = pages.removeFirst()) }, pause = {})
        val preview = requireNotNull(reply.page)
        assertTrue(preview.gapBefore)
        assertEquals("/workspace$ ", preview.bytes.decodeToString())
        assertEquals("5", preview.cursor)
    }

    @Test fun oversizedStartupOutputLeavesInitialReadToRuntime() {
        val pages = ArrayDeque(listOf(page("x".repeat(PtyOutputBuffer.CHUNK_BYTES), "1"), page("/workspace$ ", "2")))
        val reply = awaitShellPrompt(key, { PtySessionReply(running, page = pages.removeFirst()) }, pause = {})
        assertEquals(running, reply.record)
        assertNull(reply.page)
    }

    @Test fun unknownStoppedMissingAndForeignRecordsNeverReportReady() {
        val foreign = running.copy(origin = running.origin.copy(generation = "another"))
        for (record in listOf(running.runtimeLost(), running.stoppedTree(0), null, foreign)) {
            assertThrows(IllegalStateException::class.java) {
                awaitShellPrompt(key, { PtySessionReply(record, page = page("/workspace$ ", "1")) })
            }
        }
    }

    @Test fun eofFailsAndInterruptionPropagatesWithoutAnotherRead() {
        assertThrows(IllegalStateException::class.java) {
            awaitShellPrompt(key, { PtySessionReply(running, page = page("/workspace$ ", "1", eof = true)) })
        }
        var reads = 0
        assertThrows(InterruptedException::class.java) {
            awaitShellPrompt(
                key,
                {
                    reads++
                    PtySessionReply(running, page = page("", "1"))
                },
                pause = { throw InterruptedException("cancelled") },
            )
        }
        assertEquals(1, reads)
    }

    private fun page(
        text: String,
        cursor: String,
        gap: Boolean = false,
        eof: Boolean = false,
    ) = PtyOutputPage(cursor, text.toByteArray(), gap, eof)
}
