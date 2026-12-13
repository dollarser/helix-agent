package com.hilex.extensions.mobileuse.automation.backend

import com.hilex.extensions.mobileuse.automation.AutomationDeviceOperation
import com.hilex.extensions.mobileuse.automation.AutomationDeviceRequest
import com.hilex.extensions.mobileuse.automation.AutomationDisplayTarget
import com.hilex.extensions.mobileuse.automation.AutomationNodeBounds
import com.hilex.extensions.mobileuse.automation.AutomationPoint
import com.hilex.extensions.mobileuse.automation.AutomationStroke
import com.hilex.extensions.mobileuse.automation.AutomationWindowRegion
import com.hilex.extensions.mobileuse.automation.PrivilegedGestureReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivilegedGestureGuardTest {
    @Test fun wholeTaskCoordinatesNeedTheSameTaskAndNeverBecomeRestrictedWindowCoordinates() {
        val visual =
            target.copy(
                windowId = -1,
                displayId = 7,
                displaySession = "owned",
                semanticAvailable = false,
                taskId = 42,
            )
        val original = request.copy(target = visual)
        val guard = PrivilegedGestureGuard(original, { visual }, { visual.gestureDisplay() }, { emptyList() })
        assertTrue(guard.ready(false))
        val moved =
            PrivilegedGestureGuard(original, { visual.copy(taskId = 43) }, { visual.gestureDisplay() }, { emptyList() })
        assertFalse(moved.ready(false))
        val restricted =
            PrivilegedGestureGuard(
                original.copy(wholeDisplay = false),
                { visual },
                { visual.gestureDisplay() },
                { emptyList() },
            )
        assertFalse(restricted.ready(false))
    }

    private val target = AutomationDisplayTarget("app", 7, 0, 100, 200, 0, AutomationNodeBounds(0, 0, 100, 200))
    private val own = AutomationWindowRegion(7, 1, "app", target.bounds)
    private val shade = target.copy(packageName = "system", windowId = 8, bounds = AutomationNodeBounds(0, 0, 100, 140))
    private val request =
        AutomationDeviceRequest(
            AutomationDeviceOperation.GESTURE,
            target,
            listOf(AutomationStroke(listOf(AutomationPoint(50f, 1f), AutomationPoint(50f, 130f)), 0, 100)),
            wholeDisplay = true,
        )

    @Test fun directPressAcceptsAuthorizedWindowChangesAndKeepsTheDownPackage() {
        val first = target.copy(packageName = "com.example.first")
        val second = shade.copy(packageName = "com.example.second")
        val scope =
            com.hilex.core.policy.AutomationSessionScope(
                setOf(first.packageName, second.packageName),
                emptySet(),
                10,
                java.time.Instant.MAX,
            )
        val press =
            request.copy(
                target = null,
                wholeDisplay = false,
                pressScope = scope,
                strokes = listOf(AutomationStroke(listOf(AutomationPoint(50f, 50f)), 0, 100)),
            )
        var current = first
        var mapping = first.gestureDisplay()
        var covering = listOf(own)
        val guard = PrivilegedGestureGuard(press, { current }, { mapping }, { covering })
        current = second
        covering = listOf(own.copy(windowId = second.windowId))
        assertTrue(guard.ready(false))
        current = first
        covering = listOf(own)
        assertTrue(guard.ready(true))
        assertEquals(second.packageName, guard.pressTarget?.packageName)
        current = first.copy(packageName = "com.example.denied")
        assertFalse(guard.ready(true))
        assertEquals("TARGET_NOT_ALLOWLISTED", guard.refusal)
        current = first
        covering = listOf(own, own.copy(windowId = 22, layer = 2))
        assertFalse(guard.ready(false))
        assertEquals("GESTURE_OCCLUDED", guard.refusal)
        mapping = mapping.copy(rotation = 1)
        assertFalse(guard.ready(false))
        assertEquals(PrivilegedGestureReason.DISPLAY_MAPPING_CHANGED, guard.reason)
    }

    @Test fun shadeTakingFocusAfterDownDoesNotCancelTheWholeDisplaySwipe() {
        var current: AutomationDisplayTarget? = target
        val guard = PrivilegedGestureGuard(request, { current }, { target.gestureDisplay() }, { listOf(own) })
        var time = 0L
        val events = mutableListOf<Int>()
        val runner =
            PrivilegedGestureRunner({ time }, { time += it }, { true }, guard::ready, { event, _ ->
                events += event.action
                // A disappearing root during the transition must not cancel an already authorized touch.
                current = if (event.action == 0) null else shade
                true
            })
        assertEquals("DISPATCHED", runner.execute(privilegedGesturePlan(request.strokes)))
        assertEquals(0, events.first())
        assertEquals(1, events.last())
        assertTrue(3 !in events)
    }

    @Test fun changedWindowOrMappingBeforeDownRejectsWithoutInput() {
        for (current in listOf(null, shade, target.copy(rotation = 1), target.copy(displaySession = "replaced"))) {
            val guard = PrivilegedGestureGuard(request, { current }, { target.gestureDisplay() }, { listOf(own) })
            val runner =
                PrivilegedGestureRunner(
                    { 0 },
                    {},
                    { true },
                    guard::ready,
                    { _, _ -> error("Unexpected input") },
                    { guard.refusal },
                )
            assertEquals(
                "TARGET_CHANGED",
                runner.execute(privilegedGesturePlan(request.strokes)),
            )
            assertEquals(
                if (current?.rotation ==
                    1
                ) {
                    PrivilegedGestureReason.DISPLAY_MAPPING_CHANGED
                } else {
                    PrivilegedGestureReason.WINDOW_MISMATCH
                },
                guard.reason,
            )
        }
    }

    @Test fun missingOriginalWindowIsDistinctBeforeDownAndAfterInput() {
        for (afterDown in listOf(false, true)) {
            var time = 0L
            val events = mutableListOf<Int>()
            val guard =
                PrivilegedGestureGuard(
                    request.copy(wholeDisplay = false),
                    { target },
                    { target.gestureDisplay() },
                    { if (afterDown && events.isEmpty()) listOf(own) else emptyList() },
                )
            val runner =
                PrivilegedGestureRunner(
                    { time },
                    { time += it },
                    { true },
                    guard::ready,
                    { event, _ -> events.add(event.action) },
                    { guard.refusal },
                )
            assertEquals(
                if (afterDown) "OUTCOME_UNKNOWN" else "TARGET_CHANGED",
                runner.execute(privilegedGesturePlan(request.strokes)),
            )
            assertEquals(if (afterDown) listOf(0, 3) else emptyList<Int>(), events)
            assertEquals(PrivilegedGestureReason.ORIGINAL_WINDOW_MISSING, guard.reason)
        }
    }

    @Test fun aSecondTapChecksIdentityAndDoesNotReplayAPartialAction() {
        val taps =
            listOf(
                AutomationStroke(listOf(AutomationPoint(50f, 50f)), 0, 60),
                AutomationStroke(listOf(AutomationPoint(50f, 50f)), 160, 60),
            )
        for (switchWindow in listOf(false, true)) {
            var current = target
            var reads = 0
            var time = 0L
            val events = mutableListOf<Int>()
            val guard =
                PrivilegedGestureGuard(
                    request.copy(strokes = taps),
                    {
                        reads++
                        current
                    },
                    { target.gestureDisplay() },
                    { listOf(own) },
                )
            val runner =
                PrivilegedGestureRunner(
                    { time },
                    { time += it },
                    { true },
                    guard::ready,
                    { event, _ ->
                        events += event.action
                        if (switchWindow && event.action == 1) current = shade
                        true
                    },
                    { guard.refusal },
                )
            assertEquals(
                if (switchWindow) "OUTCOME_UNKNOWN" else "DISPATCHED",
                runner.execute(privilegedGesturePlan(taps)),
            )
            assertEquals(if (switchWindow) listOf(0, 1) else listOf(0, 1, 0, 1), events.filter { it != 2 })
            assertEquals(if (switchWindow) PrivilegedGestureReason.WINDOW_MISMATCH else null, guard.reason)
            assertEquals(2, reads)
        }
    }

    @Test fun displayMappingChangeAfterDownCancelsAndRemainsUnknown() {
        val original = target.gestureDisplay()
        for (changed in listOf(
            original.copy(id = 1),
            original.copy(width = 99),
            original.copy(height = 199),
            original.copy(rotation = 1),
        )) {
            var display = original
            var time = 0L
            val events = mutableListOf<Int>()
            val guard = PrivilegedGestureGuard(request, { target }, { display }, { listOf(own) })
            val runner =
                PrivilegedGestureRunner({ time }, { time += it }, { true }, guard::ready, { event, _ ->
                    events += event.action
                    display = changed
                    true
                })
            assertEquals("OUTCOME_UNKNOWN", runner.execute(privilegedGesturePlan(request.strokes)))
            assertEquals(listOf(0, 3), events)
            assertEquals(PrivilegedGestureReason.DISPLAY_MAPPING_CHANGED, guard.reason)
        }
    }

    @Test fun provenOcclusionBeforeFirstDownOrWhileHeldNeverReplaysInput() {
        for (afterDown in listOf(false, true)) {
            var time = 0L
            val events = mutableListOf<Int>()
            val panel = AutomationWindowRegion(8, 2, "system", shade.bounds)
            val guard =
                PrivilegedGestureGuard(request.copy(wholeDisplay = false), { target }, { target.gestureDisplay() }, {
                    if (afterDown && events.isEmpty()) listOf(own) else listOf(own, panel)
                })
            val runner =
                PrivilegedGestureRunner({
                    time
                }, { time += it }, { true }, guard::ready, { step, _ -> events.add(step.action) }, { guard.refusal })
            assertEquals(
                if (afterDown) "OUTCOME_UNKNOWN" else "GESTURE_OCCLUDED",
                runner.execute(privilegedGesturePlan(request.strokes)),
            )
            assertEquals(if (afterDown) listOf(0, 3) else emptyList<Int>(), events)
            assertEquals(PrivilegedGestureReason.GESTURE_OCCLUDED, guard.reason)
        }
    }

    @Test fun ambiguousWindowListDoesNotEstablishOcclusion() {
        val guard =
            PrivilegedGestureGuard(request.copy(wholeDisplay = false), {
                target
            }, { target.gestureDisplay() }, { listOf(own, own) })
        assertFalse(guard.ready(false))
        assertEquals("GESTURE_OCCLUDED", guard.refusal)
        assertEquals(null, guard.reason)
    }

    @Test fun restrictedGesturesStillBindAppAndRejectCoveringPanels() {
        var current = target
        var windows = listOf(own)
        val guard =
            PrivilegedGestureGuard(
                request.copy(wholeDisplay = false),
                { current },
                { target.gestureDisplay() },
                { windows },
            )
        assertTrue(guard.ready(true))
        current = shade
        assertFalse(guard.ready(true))
        current = target
        windows = listOf(own, AutomationWindowRegion(8, 2, "system", shade.bounds))
        assertFalse(guard.ready(true))
    }

    @Test fun restrictedGestureMayOpenAnotherWindowInsideTheSameApp() {
        var current = target
        val guard =
            PrivilegedGestureGuard(
                request.copy(wholeDisplay = false),
                { current },
                { target.gestureDisplay() },
                { listOf(own.copy(windowId = current.windowId)) },
            )
        var time = 0L
        val events = mutableListOf<Int>()
        val runner =
            PrivilegedGestureRunner({ time }, { time += it }, { true }, guard::ready, { event, _ ->
                events += event.action
                current = target.copy(windowId = 8)
                true
            })
        assertEquals("DISPATCHED", runner.execute(privilegedGesturePlan(request.strokes)))
        assertEquals(1, events.last())
        assertTrue(3 !in events)
    }
}
