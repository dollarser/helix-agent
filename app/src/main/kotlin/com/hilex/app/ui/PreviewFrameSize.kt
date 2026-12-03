package com.hilex.app.ui

/** Hysteresis prevents tiny layout/rounding changes from repeatedly switching encoding tiers. */
internal fun previewFrameWidth(
    pixels: Float,
    current: Int,
): Int =
    when {
        pixels > 480f -> 720
        pixels <= 224f -> 240
        current == 720 && pixels > 464f -> 720
        current == 240 && pixels <= 240f -> 240
        else -> 480
    }
