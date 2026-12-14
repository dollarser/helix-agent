package com.hilex.extensions.mobileuse.automation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

class AutomationGesturePatternsTest {
    private val center = AutomationPoint(500f, 500f)

    @Test fun pinchScaleAndRotationPreserveTheIntendedCenter() {
        val pinch = AutomationGesturePatterns.pinch(center, 100f, 2f, 300)
        assertEquals(listOf(450f, 550f), pinch.map { it.points.first().x })
        assertEquals(listOf(400f, 600f), pinch.map { it.points.last().x })
        val rotated = AutomationGesturePatterns.rotate(center, 100f, 90f, 300)
        rotated.forEach { stroke ->
            stroke.points.forEach { assertEquals(50f, hypot(it.x - 500, it.y - 500), 0.001f) }
        }
        assertEquals(550f, rotated[0].points.last().y, 0.001f)
        assertEquals(450f, rotated[1].points.last().y, 0.001f)
    }

    @Test fun heldDragKeepsItsTwoEndpointsAndDoubleTapHasARealGap() {
        val end = AutomationPoint(500f, 700f)
        val drag = AutomationGesturePatterns.drag(center, end, 300, 75).single()
        assertEquals(AutomationStroke(listOf(center, end), 0, 375, 75), drag)
        val taps = AutomationGesturePatterns.doubleTap(center)
        assertEquals(listOf(0L, 160L), taps.map { it.startMillis })
        assertTrue(taps.all { it.points == listOf(center) && it.durationMillis == 80L })
    }

    @Test fun invalidGeometryAndOutOfScopeGeneratedPathsAreNotClamped() {
        assertThrows(IllegalArgumentException::class.java) { AutomationGesturePatterns.pinch(center, 0f, 2f, 300) }
        assertThrows(
            IllegalArgumentException::class.java,
        ) { AutomationGesturePatterns.rotate(center, 100f, Float.NaN, 300) }
        assertThrows(IllegalArgumentException::class.java) { AutomationGesturePatterns.drag(center, center, 300) }
        assertThrows(IllegalArgumentException::class.java) {
            AutomationGesturePatterns.drag(center, AutomationPoint(1f, 1f), 600, Long.MAX_VALUE)
        }
        val strokes = AutomationGesturePatterns.pinch(AutomationPoint(10f, 10f), 100f, 2f, 300)
        val target = AutomationDisplayTarget("fixture", 1, 0, 100, 100, 0, AutomationNodeBounds(0, 0, 100, 100))
        assertThrows(
            IllegalArgumentException::class.java,
        ) { validateAutomationGesture(strokes, target, true, 10, 10_000) }
    }
}
