package com.hilex.app.diagnostics

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class AppLogSnapshotTest {
    @Test(timeout = 5000)
    fun cancellingAnIdleReaderReapsTheProcess() =
        runBlocking {
            val process = ProcessBuilder("cat").start()
            try {
                withTimeout(3000) { AppLogReader.follow { process }.first() }
                assertFalse(process.isAlive)
            } finally {
                process.destroyForcibly()
            }
        }

    @Test(timeout = 5000)
    fun unexpectedEndFailsTheReader() {
        assertThrows(IOException::class.java) {
            runBlocking { AppLogReader.follow { ProcessBuilder("false").start() }.toList() }
        }
    }

    @Test
    fun evictsOldestPhysicalLines() {
        val window = AppLogWindow()
        repeat(501) { window.append(it.toString()) }
        assertEquals((1..500).map { it.toString() }, window.lines())
    }

    @Test
    fun evictsByUtf8BytesIncludingLineSeparators() {
        val window = AppLogWindow()
        val text = "界".repeat(1024)
        window.append("oldest")
        repeat(86) { window.append(text) }
        assertEquals(List(85) { text }, window.lines())
    }

    @Test
    fun masksPrivateKeyBodyEvenAfterHeaderHasBeenEvicted() {
        val window = AppLogWindow()
        val pemType = "PRIVATE KEY"
        window.append("I/test: -----BEGIN $pemType-----")
        repeat(501) { window.append("I/test: sensitive body") }
        window.append("I/test: -----END $pemType-----")
        window.append("I/test: next message")
        assertFalse(window.lines().any { "sensitive" in it })
        assertEquals("I/test: next message", window.lines().last())
    }
}
