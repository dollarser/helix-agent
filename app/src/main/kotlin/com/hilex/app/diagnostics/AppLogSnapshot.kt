package com.hilex.app.diagnostics

import android.os.Process
import android.os.SystemClock
import com.hilex.core.policy.DiagnosticRedaction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.IOException

internal object AppLogReader {
    private fun startLogcat(): java.lang.Process =
        ProcessBuilder("logcat", "-T", "500", "--pid=${Process.myPid()}", "-v", "brief").start()

    fun follow(start: () -> java.lang.Process = ::startLogcat): Flow<List<String>> =
        callbackFlow {
            val process = start()
            try {
                launch {
                    val window = AppLogWindow()
                    var lastUpdate = 0L
                    try {
                        process.inputStream.bufferedReader(Charsets.UTF_8).use { input ->
                            trySend(emptyList())
                            while (isActive) {
                                // Android bounds individual entries. Count physical lines for the viewer limit.
                                val line = input.readLine() ?: throw IOException("APP_LOG_STREAM_ENDED")
                                window.append(line)
                                val now = SystemClock.elapsedRealtime()
                                if (!input.ready() || now - lastUpdate >= UPDATE_INTERVAL_MS) {
                                    trySend(window.lines())
                                    lastUpdate = now
                                }
                            }
                        }
                    } catch (failure: IOException) {
                        ensureActive()
                        close(failure)
                    }
                }
                awaitClose()
            } finally {
                // Kill before closing the pipe so an idle blocking read can exit on cancellation.
                process.destroyForcibly()
                process.waitFor()
                process.inputStream.close()
                process.errorStream.close()
                process.outputStream.close()
            }
        }.conflate().flowOn(Dispatchers.IO)

    private const val UPDATE_INTERVAL_MS = 100L
}

internal class AppLogWindow {
    private data class Line(
        val text: String,
        val bytes: Int,
    )

    private val retained = ArrayDeque<Line>()
    private var bytes = 0
    private var privateKey = false

    fun append(raw: String) {
        if (raw.contains("-----BEGIN ") && raw.contains("PRIVATE KEY-----")) privateKey = true
        val text = if (privateKey) "[redacted: private key]" else DiagnosticRedaction.redact(raw)
        if (raw.contains("-----END ") && raw.contains("PRIVATE KEY-----")) privateKey = false
        val line = Line(text, text.toByteArray(Charsets.UTF_8).size + 1)
        retained.addLast(line)
        bytes += line.bytes
        while (retained.size > 500 || bytes > 256 * 1024) bytes -= retained.removeFirst().bytes
    }

    fun lines(): List<String> = retained.map { it.text }
}
