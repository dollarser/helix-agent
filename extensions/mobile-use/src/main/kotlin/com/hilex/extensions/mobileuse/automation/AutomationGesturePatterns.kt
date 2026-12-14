package com.hilex.extensions.mobileuse.automation

import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin

/** Deterministic physical-pixel recipes. Dispatch still validates the generated path and original grant. */
object AutomationGesturePatterns {
    fun doubleTap(at: AutomationPoint): List<AutomationStroke> {
        val first = AutomationStroke(listOf(at), 0, 80)
        return listOf(first, first.copy(startMillis = 160))
    }

    fun drag(
        from: AutomationPoint,
        to: AutomationPoint,
        duration: Long,
        hold: Long = 0,
    ): List<AutomationStroke> {
        require(from != to && duration in 1..10_000 && hold in 0..10_000 - duration)
        return listOf(AutomationStroke(listOf(from, to), 0, duration + hold, hold))
    }

    fun pinch(
        center: AutomationPoint,
        span: Float,
        scale: Float,
        duration: Long,
    ): List<AutomationStroke> {
        require(span.isFinite() && span > 0 && scale.isFinite() && scale > 0)
        require(duration in 1..10_000)
        return listOf(-1f, 1f).map { side ->
            AutomationStroke(
                listOf(
                    AutomationPoint(center.x + side * span / 2, center.y),
                    AutomationPoint(center.x + side * span * scale / 2, center.y),
                ),
                0,
                duration,
            )
        }
    }

    /** Positive degrees rotate clockwise in Android's downward-positive screen coordinates. */
    fun rotate(
        center: AutomationPoint,
        span: Float,
        degrees: Float,
        duration: Long,
    ): List<AutomationStroke> {
        require(span.isFinite() && span > 0 && degrees.isFinite() && degrees in -360f..360f && degrees != 0f)
        require(duration in 1..10_000)
        val segments = ceil(kotlin.math.abs(degrees) / 5).toInt().coerceAtLeast(1)
        return listOf(0.0, PI).map { phase ->
            val points =
                (0..segments).map { index ->
                    val angle = phase + degrees * PI / 180 * index / segments
                    AutomationPoint(
                        center.x + (cos(angle) * span / 2).toFloat(),
                        center.y + (sin(angle) * span / 2).toFloat(),
                    )
                }
            AutomationStroke(points, 0, duration)
        }
    }
}
