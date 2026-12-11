package com.hilex.app.ui

import android.os.SystemClock
import com.hilex.app.diagnostics.BackgroundDisplayDiagnostics
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val MISSING_FRAME_TIMEOUT_MS = 2_000L

/** The timer runs on the viewer's main dispatcher while the backend reads on IO. */
internal suspend fun playBackgroundPreview(
    generation: Long,
    onUnavailable: () -> Unit,
    render: suspend () -> Boolean,
): Unit =
    coroutineScope {
        var lastFrame = SystemClock.uptimeMillis()
        var unavailable = false
        var receivedFrame = false
        launch {
            while (true) {
                val remaining = MISSING_FRAME_TIMEOUT_MS - (SystemClock.uptimeMillis() - lastFrame)
                if (remaining <= 0 && !unavailable) {
                    unavailable = true
                    onUnavailable()
                    BackgroundDisplayDiagnostics.record(generation, "preview.frames_unavailable")
                }
                delay(if (remaining > 0) remaining else MISSING_FRAME_TIMEOUT_MS)
            }
        }
        while (true) {
            val started = SystemClock.uptimeMillis()
            val available = render()
            if (available) {
                lastFrame = SystemClock.uptimeMillis()
                if (!receivedFrame || unavailable) {
                    val event = if (receivedFrame) "preview.frames_resumed" else "preview.first_frame"
                    BackgroundDisplayDiagnostics.record(generation, event)
                }
                receivedFrame = true
                unavailable = false
            }
            delay(previewFrameDelayMillis(available, SystemClock.uptimeMillis() - started))
        }
    }

internal fun previewFrameDelayMillis(
    available: Boolean,
    elapsedMillis: Long,
): Long = if (available) (100L - elapsedMillis).coerceAtLeast(16L) else 250L
