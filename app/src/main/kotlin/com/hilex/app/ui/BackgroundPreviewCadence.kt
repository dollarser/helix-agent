package com.hilex.app.ui

import android.os.SystemClock
import kotlinx.coroutines.delay

/** Match the 100 ms ImageReader sampling period, with one read in flight and no catch-up bursts. */
internal suspend inline fun paceBackgroundPreviewFrame(render: () -> Boolean) {
    val started = SystemClock.uptimeMillis()
    val available = render()
    val elapsed = SystemClock.uptimeMillis() - started
    delay(previewFrameDelayMillis(available, elapsed))
}

internal fun previewFrameDelayMillis(
    available: Boolean,
    elapsedMillis: Long,
): Long = if (available) (100L - elapsedMillis).coerceAtLeast(16L) else 250L
