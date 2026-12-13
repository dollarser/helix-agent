package com.hilex.extensions.mobileuse

import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.app.UiAutomation
import android.content.ComponentName
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inspector.WindowInspector
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.core.model.CancelSignal
import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.NoCancellation
import com.hilex.core.model.TurnState
import com.hilex.extensions.mobileuse.automation.AutomationActionStatus
import com.hilex.extensions.mobileuse.automation.AutomationPoint
import com.hilex.extensions.mobileuse.automation.AutomationRuntimePresentationFactory
import com.hilex.extensions.mobileuse.automation.AutomationServiceController
import com.hilex.extensions.mobileuse.automation.AutomationSnapshotStatus
import com.hilex.extensions.mobileuse.automation.AutomationStopReason
import com.hilex.extensions.mobileuse.automation.AutomationStroke
import com.hilex.extensions.mobileuse.automation.HelixAccessibilityService
import com.hilex.extensions.plugin.PluginConversationLaunchResult
import com.hilex.extensions.plugin.PluginTaskApproval
import com.hilex.extensions.plugin.PluginTaskHost
import com.hilex.extensions.plugin.PluginTaskIdentity
import com.hilex.extensions.plugin.PluginTaskSnapshot
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolExecutor
import com.hilex.tools.framework.ToolExecutorResult
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.FileInputStream
import java.time.Instant
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class MobileUseOverlayDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val automation =
        instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES).apply {
            serviceInfo =
                serviceInfo.apply {
                    flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
                }
        }
    private val context = instrumentation.targetContext
    private val identity = PluginTaskIdentity("overlay-fixture-conversation", "overlay-fixture-turn")
    private val returned = AtomicReference<PluginTaskIdentity?>()
    private val conversationVisible =
        java.util.concurrent.atomic
            .AtomicBoolean()
    private var activeRegistration: AutoCloseable? = null
    private var imageDisclosurePending = false
    private val hostSnapshot = AtomicReference<PluginTaskSnapshot?>()
    private val decisions = java.util.concurrent.CopyOnWriteArrayList<Pair<String, Boolean>>()

    @Test fun replacingApprovalDuringPressRequiresFreshGestureForNewRequest() {
        withOverlay { overlay, _ ->
            for (approve in listOf(false, true)) {
                val first = PluginTaskApproval("first-$approve", "First", "Original request", "")
                val second = PluginTaskApproval("second-$approve", "Second", "Replacement request", "")
                val label = if (approve) R.string.mobile_overlay_approve else R.string.mobile_overlay_deny
                hostSnapshot.set(PluginTaskSnapshot(TurnState.WAITING_MODEL, true, listOf(first, second)))
                overlay.showApproval(identity)
                waitUntil { visibleTextEnabled(first.summary) == true }
                waitUntil { controlBounds(label) != null }
                val bounds = requireNotNull(controlBounds(label))
                val down = SystemClock.uptimeMillis()
                decisions.clear()
                injectTouch(bounds, down, MotionEvent.ACTION_DOWN)
                try {
                    hostSnapshot.set(PluginTaskSnapshot(TurnState.WAITING_MODEL, true, listOf(second)))
                    overlay.refreshSurface()
                    waitUntil { visibleTextEnabled(second.summary) == true }
                } finally {
                    injectTouch(bounds, down, MotionEvent.ACTION_UP)
                }
                instrumentation.waitForIdleSync()
                assertTrue(decisions.isEmpty())
                waitUntil { controlBounds(label) != null }
                val fresh = requireNotNull(controlBounds(label))
                shell("input tap ${fresh.centerX()} ${fresh.centerY()}")
                waitUntil { decisions.isNotEmpty() }
                assertEquals(listOf(second.id to approve), decisions.toList())
            }
        }
    }

    @Test fun readerCanReviewReplacementWithoutRefreshStealingFocus() {
        val originalFlags = automation.serviceInfo.flags
        val reader = InstrumentationRegistry.getArguments().getString("talkbackGesture") == "true"
        try {
            if (!reader) {
                automation.serviceInfo =
                    automation.serviceInfo.apply {
                        flags = flags or AccessibilityServiceInfo.FLAG_REQUEST_TOUCH_EXPLORATION_MODE
                    }
            }
            withOverlay { overlay, _ ->
                val first = PluginTaskApproval("focus-1", "Read file", "Read contents", "", "notes.txt")
                val second = PluginTaskApproval("focus-2", "Send request", "Send data", "", "https://example.test")
                hostSnapshot.set(PluginTaskSnapshot(TurnState.WAITING_MODEL, true, listOf(first, second)))
                overlay.showApproval(identity)

                enterApprovalTitle(first.title)
                if (reader) verifyTalkBackSwipes(first)
                val reject = context.getString(R.string.mobile_overlay_deny)
                val button = approvalNodes(reject).first { it.isClickable && it.isVisibleToUser }
                assertTrue(
                    button.performAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS),
                )
                overlay.refreshSurface()
                waitUntil { hasReaderFocus(reject) }
                hostSnapshot.set(PluginTaskSnapshot(TurnState.WAITING_MODEL, true, listOf(second)))
                overlay.refreshSurface()
                enterApprovalTitle(second.title)
                assertFalse(button.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                assertTrue(decisions.isEmpty())
            }
        } finally {
            automation.serviceInfo = automation.serviceInfo.apply { flags = originalFlags }
        }
    }

    // The keyboard-focused fixture and non-focusable overlay are distinct windows.
    private fun approvalNodes(text: String) =
        automation.windows.flatMap { it.root?.findAccessibilityNodeInfosByText(text).orEmpty() }

    private fun hasReaderFocus(text: String) =
        approvalNodes(text).any { it.refresh() && it.isVisibleToUser && it.isAccessibilityFocused }

    private fun enterApprovalTitle(title: String) {
        fun heading() = approvalNodes(title).firstOrNull { it.isVisibleToUser && it.isHeading }
        waitUntil { heading() != null }
        automation.waitForIdle(250, 5000)
        val node = requireNotNull(heading())
        if (android.os.Build.VERSION.SDK_INT >= 34) assertTrue(node.hasRequestInitialAccessibilityFocus())
        val actual =
            automation.windows.mapNotNull { window ->
                window.root?.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)?.let {
                    "${window.title}: ${it.text ?: it.contentDescription ?: it.className}"
                }
            }
        val initial = node.isAccessibilityFocused
        println("APPROVAL_READER beforeEntry=$title focused=$actual headingFocused=$initial")
        if (!initial) assertTrue(node.performAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS))
        waitUntil { hasReaderFocus(title) }
    }

    private fun verifyTalkBackSwipes(card: PluginTaskApproval) {
        val enabled = shell("settings get secure enabled_accessibility_services")
        assertTrue(enabled.contains("com.google.android.marvin.talkback"))
        for (fact in listOf(card.target, card.summary)) {
            val path =
                android.graphics.Path().apply {
                    moveTo(dp(100).toFloat(), dp(135).toFloat())
                    lineTo(dp(260).toFloat(), dp(135).toFloat())
                }
            val stroke = GestureDescription.StrokeDescription(path, 0, 160)
            val swipe = GestureDescription.Builder().addStroke(stroke).build()
            instrumentation.runOnMainSync {
                val service = AutomationServiceController.overlayContext() as HelixAccessibilityService
                assertTrue(service.dispatchGesture(swipe, null, null))
            }
            waitUntil { hasReaderFocus(fact) }
        }
    }

    @Test fun movingAndTogglingDetailsRequireANewDecisionGesture() {
        withOverlay { overlay, stopped ->
            val card = PluginTaskApproval("move", "Read file", "Target: file", "Original arguments")
            hostSnapshot.set(PluginTaskSnapshot(TurnState.WAITING_MODEL, true, listOf(card)))
            overlay.showApproval(identity)
            waitUntil { controlBounds(R.string.mobile_overlay_approve) != null }
            assertEquals(null, visibleTextEnabled(card.details))
            val move = R.string.mobile_overlay_move_bottom
            val original = requireNotNull(controlBounds(move))
            for (action in listOf(
                move,
                R.string.mobile_overlay_details,
                R.string.mobile_overlay_collapse,
                R.string.mobile_overlay_move_top,
            )) {
                val approve = requireNotNull(controlBounds(R.string.mobile_overlay_approve))
                val down = SystemClock.uptimeMillis()
                injectTouch(approve, down, MotionEvent.ACTION_DOWN)
                try {
                    val node =
                        automation.windows
                            .flatMap { window ->
                                window.root?.findAccessibilityNodeInfosByText(context.getString(action)).orEmpty()
                            }.first { it.isVisibleToUser && it.isClickable }
                    if (action == move) assertEquals(context.getString(move), node.contentDescription)
                    assertTrue(node.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                    instrumentation.waitForIdleSync()
                } finally {
                    injectTouch(approve, down, MotionEvent.ACTION_UP)
                }
                if (action == R.string.mobile_overlay_details) assertEquals(true, visibleTextEnabled(card.details))
                if (action == R.string.mobile_overlay_collapse) assertNull(visibleTextEnabled(card.details))
                if (action == R.string.mobile_overlay_details || action == R.string.mobile_overlay_collapse) {
                    assertTrue(requireNotNull(controlBounds(R.string.mobile_overlay_move_top)).top > original.top)
                }
                assertTrue(decisions.isEmpty())
            }
            // WindowManager publishes the moved accessibility bounds after the click returns.
            waitUntil { controlBounds(move) == original }
            assertNull(stopped.get())
            assertNull(returned.get())
            val fresh = requireNotNull(controlBounds(R.string.mobile_overlay_approve))
            shell("input tap ${fresh.centerX()} ${fresh.centerY()}")
            waitUntil { decisions.toList() == listOf(card.id to true) }
        }
    }

    @Test fun hostCancellingDisablesTakeoverAndPendingApprovalButKeepsNavigation() {
        withOverlay { overlay, stopped ->
            val card = PluginTaskApproval("pending", "Request", "Pending request", "")
            val active = PluginTaskSnapshot(TurnState.WAITING_MODEL, true, listOf(card))
            hostSnapshot.set(active)
            overlay.showApproval(identity)
            waitUntil { visibleTextEnabled(context.getString(R.string.mobile_overlay_approve)) == true }
            hostSnapshot.set(active.copy(state = TurnState.CANCELLING))
            overlay.refreshSurface()
            waitUntil { visibleTextEnabled(chatStatus(R.string.mobile_overlay_stopping)) == true }
            val disabled =
                listOf(R.string.mobile_overlay_take_over, R.string.mobile_overlay_approve, R.string.mobile_overlay_deny)
            for (label in disabled) {
                assertEquals(false, visibleTextEnabled(context.getString(label)))
                waitUntil { controlBounds(label) != null }
                val bounds = requireNotNull(controlBounds(label))
                shell("input tap ${bounds.centerX()} ${bounds.centerY()}")
            }
            val chat = requireNotNull(controlBounds(R.string.mobile_overlay_view_chat))
            shell("input tap ${chat.centerX()} ${chat.centerY()}")
            waitUntil { returned.get() == identity }
            assertNull(stopped.get())
            assertTrue(decisions.isEmpty())
        }
    }

    private fun chatStatus(label: Int) =
        "${context.getString(label)}\n${context.getString(R.string.mobile_overlay_view_chat)}"

    private fun visibleTextEnabled(text: String): Boolean? {
        var enabled: Boolean? = null
        instrumentation.runOnMainSync {
            val views = ArrayList<View>()
            WindowInspector.getGlobalWindowViews().forEach { root ->
                root.findViewsWithText(views, text, View.FIND_VIEWS_WITH_TEXT)
            }
            enabled =
                views
                    .filterIsInstance<TextView>()
                    .firstOrNull { it.isShown && it.text.toString() == text }
                    ?.isEnabled
        }
        return enabled
    }

    private fun injectTouch(
        bounds: Rect,
        down: Long,
        action: Int,
    ) {
        val event =
            MotionEvent.obtain(
                down,
                SystemClock.uptimeMillis(),
                action,
                bounds.exactCenterX(),
                bounds.exactCenterY(),
                0,
            )
        try {
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            assertTrue(automation.injectInputEvent(event, true))
        } finally {
            event.recycle()
        }
    }

    @Test fun imageDisclosureWaitIsShownWithoutBecomingToolApprovalOrCancellation() {
        imageDisclosurePending = true
        try {
            withOverlay { overlay, stopped ->
                overlay.bind(call())
                waitUntil { visibleTextEnabled(chatStatus(R.string.mobile_overlay_image_confirmation)) == true }
                waitUntil { controlBounds(R.string.mobile_overlay_view_chat) != null }
                val bounds = requireNotNull(controlBounds(R.string.mobile_overlay_view_chat))
                shell("input tap ${bounds.centerX()} ${bounds.centerY()}")
                waitUntil { returned.get() != null }
                assertEquals(identity, returned.get())
                assertNull(stopped.get())
                assertTrue(overlay.executionAllowed())
            }
        } finally {
            imageDisclosurePending = false
        }
    }

    @Test fun stoppedWaitRetainsTheRealGestureAndPresentationUntilItsAndroidCallback() {
        withOverlay { overlay, _ ->
            val reference = requireNotNull(AutomationRuntimePresentationFactory.borrow())
            val service =
                com.hilex.extensions.mobileuse.automation.AutomationServiceController
                    .overlayContext() as HelixAccessibilityService
            val physical = com.hilex.extensions.mobileuse.automation.AutomationServiceController.physicalInput
            val ticket = requireNotNull(physical.acquire(reference.retain()))
            physical.attach(ticket, requireNotNull(overlay.hideForOperation(call())))
            val done = java.util.concurrent.CountDownLatch(1)
            val path = android.graphics.Path().apply { moveTo(dp(40).toFloat(), dp(90).toFloat()) }
            val gesture =
                android.accessibilityservice.GestureDescription
                    .Builder()
                    .addStroke(android.accessibilityservice.GestureDescription.StrokeDescription(path, 0, 1500))
                    .build()
            var accepted = false
            try {
                instrumentation.runOnMainSync {
                    accepted =
                        service.dispatchGesture(
                            gesture,
                            object : android.accessibilityservice.AccessibilityService.GestureResultCallback() {
                                override fun onCompleted(description: android.accessibilityservice.GestureDescription) {
                                    physical.release(ticket)
                                    done.countDown()
                                }

                                override fun onCancelled(description: android.accessibilityservice.GestureDescription) {
                                    physical.release(ticket)
                                    done.countDown()
                                }
                            },
                            null,
                        )
                }
                assertTrue("Fixture gesture must really be submitted to Android", accepted)
                requireNotNull(activeRegistration).close()
                reference.close() // Original caller finished waiting; physical gesture remains in progress.
                assertFalse(reference.accepting)
                assertTrue("Cancellation/retirement cannot release Android's original ticket", physical.isOccupied())
                assertNull(AutomationRuntimePresentationFactory.borrow())
                assertTrue(done.await(10, java.util.concurrent.TimeUnit.SECONDS))
                assertFalse(physical.isOccupied())
                assertFalse("Final callback must complete actual presentation cleanup", overlay.bind(call()))
            } finally {
                if (!accepted) physical.release(ticket)
                reference.close()
                if (accepted) assertTrue(done.await(10, java.util.concurrent.TimeUnit.SECONDS))
            }
        }
    }

    @Test fun removeBeforeFirstTraversalAllowsImmediateRegistrationOfSameControls() {
        withOverlay { _, _ ->
            instrumentation.runOnMainSync {
                val service = requireNotNull(AutomationServiceController.overlayContext())
                val windows = MobileUseOverlayWindows(service, {}, {}, { _, _ -> })
                try {
                    windows.show(R.string.mobile_overlay_working, false)
                    windows.remove()
                    windows.show(R.string.mobile_overlay_working, false)
                } finally {
                    windows.remove()
                }
            }
            instrumentation.waitForIdleSync()
            assertFalse(hasControl())
        }
    }

    @Test fun nestedBarePointSuppressionPassesThroughFormerTakeOverUntilLastRelease() {
        withOverlay { overlay, stopped ->
            assertTrue(overlay.bind(call()))
            waitUntil { hasControl() }
            val covered = requireNotNull(controlBounds())
            val args = """{"target":{"point":{"x":${covered.centerX()},"y":${covered.centerY()}}}}"""
            val press = call().copy(toolName = "mobile_long_press", args = Json.parseToJsonElement(args) as JsonObject)
            val outer = requireNotNull(overlay.hideForOperation(press))
            outer.use {
                requireNotNull(overlay.hideForOperation(press)).use {
                    outer.close()
                    tapThroughFormerTakeOver(covered, stopped)
                }
            }
            waitUntil { hasControl() }
        }
    }

    @Test fun compactWindowLeavesFormerStatusAreaUntouchedAndSuppressionRestoresPixels() {
        withOverlay { overlay, stopped ->
            val baseline = awaitScreenshot { Color.red(it.getPixel(dp(40), dp(90))) == 240 }
            try {
                assertTrue(overlay.bind(call()))
                waitUntil { hasControl() }
                val overlayIds =
                    automation.windows
                        .filter {
                            it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY
                        }.map { it.id }
                // Status and navigation are one target in the only overlay window.
                assertEquals(1, overlayIds.size)
                instrumentation.runOnMainSync {
                    overlayIds.forEach { assertTrue(overlay.ownsWindow(it)) }
                }
                val shown = awaitScreenshot { hasBlendedPixel(baseline, it) }
                try {
                    assertTrue("Control bar must visibly cover the fixture", hasBlendedPixel(baseline, shown))
                    assertFixtureColor(shown.getPixel(dp(40), dp(90)))
                } finally {
                    shown.recycle()
                }
                val covered = requireNotNull(controlBounds())
                // A busy UI thread can deliver the clear-frame callback after the ordinary overlay timeout.
                android.os.Handler(android.os.Looper.getMainLooper()).post { android.os.SystemClock.sleep(750) }
                val lease = overlay.hideForOperation(call().copy(toolName = "mobile_capture_series"))
                assertNotNull("Overlay must hide before capture", lease)
                try {
                    assertFalse(hasControl())
                    val hidden = requireNotNull(automation.takeScreenshot())
                    try {
                        if (hasBlendedPixel(baseline, hidden)) saveFailurePixels(baseline, hidden)
                        assertFalse("Hidden status must not contaminate pixels", hasBlendedPixel(baseline, hidden))
                    } finally {
                        hidden.recycle()
                    }
                    tapThroughFormerTakeOver(covered, stopped)
                } finally {
                    lease?.close()
                }
                waitUntil { hasControl() }
                // Check pixels before injecting a touch: system touch visualization can affect
                // this same pixel region. Preserve the independent pass-through assertion.
                val clicks = OverlayFixtureActivity.clicks.get()
                shell("input tap ${dp(40)} ${dp(90)}")
                waitUntil { OverlayFixtureActivity.clicks.get() > clicks }
                assertNull(
                    overlay.hideForOperation(
                        call().copy(
                            cancel =
                                object : CancelSignal {
                                    override fun isCancelled() = true
                                },
                        ),
                    ),
                )
                waitUntil { hasControl() }
            } finally {
                baseline.recycle()
            }
        }
    }

    private fun assertFixtureColor(pixel: Int) {
        // Compositing with another hardware layer may round an unchanged color channel by one.
        assertTrue(Color.red(pixel) in 239..241 && Color.green(pixel) in 219..221 && Color.blue(pixel) in 179..181)
    }

    private fun tapThroughFormerTakeOver(
        covered: Rect,
        stopped: AtomicReference<PluginTaskIdentity?>,
    ) {
        val initialClicks = OverlayFixtureActivity.clicks.get()
        shell("input tap ${covered.centerX()} ${covered.centerY()}")
        waitUntil { OverlayFixtureActivity.clicks.get() == initialClicks + 1 }
        assertNull(stopped.get())
    }

    @Test fun notificationStopWorksWhileControlsAreHidden() {
        withOverlay { overlay, stopped ->
            assertTrue(overlay.bind(call()))
            waitUntil { hasControl() }
            val lease = requireNotNull(overlay.hideForOperation(call()))
            try {
                assertFalse(hasControl())
                overlay.stopBoundTask(PluginTaskIdentity("old-conversation", "old-turn"))
                assertNull(stopped.get())
                assertTrue(overlay.executionAllowed())
                overlay.stopBoundTask(identity)
                assertEquals(identity, stopped.get())
                assertFalse(overlay.executionAllowed())
                assertFalse(overlay.bind(call()))
            } finally {
                lease.close()
            }
        }
    }

    @Test fun semanticObservationsRetainWindowIdentityAndExcludeOverlayNodes() {
        withOverlay { overlay, _ ->
            assertTrue(overlay.bind(call()))
            waitUntil { hasControl() }
            val controller = AutomationServiceController
            controller.replaceAllowlist(context, setOf(context.packageName))
            assertNotNull(controller.startUserSession(context, setOf(context.packageName)).session)
            var ids = emptySet<Int>()
            waitUntil {
                instrumentation.runOnMainSync {
                    ids =
                        automation.windows
                            .filter { overlay.ownsWindow(it.id) }
                            .map { it.id }
                            .toSet()
                }
                ids.isNotEmpty()
            }
            assertTrue(ids.isNotEmpty())
            val executor =
                MobileUsePresentedExecutor(
                    object : ToolExecutor {
                        override fun execute(call: ExecutableToolCall): ToolExecutorResult {
                            val result = controller.snapshot()
                            assertEquals(AutomationSnapshotStatus.SUCCESS, result.status)
                            val snapshot = requireNotNull(result.snapshot)
                            assertEquals(context.packageName, snapshot.packageName)
                            assertFalse(snapshot.windowId in ids)
                            assertTrue(snapshot.nodes.any { it.contentDescription == "Overlay observation fixture" })
                            assertTrue(hasControl())
                            return ToolExecutorResult.Completed(JsonObject(emptyMap()))
                        }
                    },
                    { AutomationRuntimePresentationFactory.borrow() },
                    retainOverlay = { true },
                ) { null }
            try {
                repeat(10) {
                    assertTrue(executor.execute(call()) is ToolExecutorResult.Completed)
                    assertEquals(
                        ids,
                        automation.windows
                            .filter { overlay.ownsWindow(it.id) }
                            .map { it.id }
                            .toSet(),
                    )
                    Thread.sleep(60)
                }
            } finally {
                controller.stop(AutomationStopReason.USER_STOP)
            }
        }
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 30) // AccessibilityService.takeScreenshot starts at API 30.
    @Test
    fun firstWholeDisplayAccessibilityCaptureExcludesCompactBar() {
        withOverlay { overlay, _ ->
            val baseline = awaitScreenshot { Color.red(it.getPixel(dp(40), dp(90))) == 240 }
            try {
                val controller = AutomationServiceController
                val setup = controller.startUserSession(context, emptySet(), allApplications = true)
                val session = requireNotNull(setup.session)
                val device = (controller.overlayContext() as HelixAccessibilityService).deviceAccess
                overlay.bind(call())
                waitUntil { hasControl() }
                awaitScreenshot { hasBlendedPixel(baseline, it) }.recycle()
                val frame = requireNotNull(device.observe(session).frame)
                val result = device.screenshot(session, frame.token, call())
                assertEquals("SAVED", result.status)
                val png = requireNotNull(result.png)
                val bitmap = requireNotNull(android.graphics.BitmapFactory.decodeByteArray(png, 0, png.size))
                try {
                    assertEquals(baseline.width, bitmap.width)
                    assertEquals(baseline.height, bitmap.height)
                    assertFalse(
                        "First whole-display accessibility screenshot contains the bar",
                        hasBlendedPixel(baseline, bitmap),
                    )
                } finally {
                    bitmap.recycle()
                }
            } finally {
                baseline.recycle()
            }
        }
    }

    @Test fun nestedCaptureSuppressionKeepsPixelsClearUntilRealShortGestureCompletes() {
        withOverlay { overlay, _ ->
            val baseline = awaitScreenshot { Color.red(it.getPixel(dp(40), dp(90))) == 240 }
            try {
                overlay.bind(call())
                waitUntil { hasControl() }
                val outer = requireNotNull(overlay.hideForOperation(call()))
                try {
                    repeat(4) { assertNestedCapture(overlay, baseline) }
                    val controller = AutomationServiceController
                    controller.replaceAllowlist(context, setOf(context.packageName))
                    val session =
                        requireNotNull(
                            controller.startUserSession(context, setOf(context.packageName)).session,
                        )
                    val service = controller.overlayContext() as HelixAccessibilityService
                    val frame = requireNotNull(service.deviceAccess.observe(session).frame)
                    val gestureFrame =
                        if (android.os.Build.VERSION.SDK_INT >= 30) {
                            val image = service.deviceAccess.screenshot(session, frame.token, call())
                            assertEquals("SAVED", image.status)
                            val png = requireNotNull(image.png)
                            val bitmap =
                                requireNotNull(android.graphics.BitmapFactory.decodeByteArray(png, 0, png.size))
                            try {
                                assertEquals(240, Color.red(bitmap.getPixel(bitmap.width / 2, bitmap.height / 2)))
                            } finally {
                                bitmap.recycle()
                            }
                            requireNotNull(image.frame)
                        } else {
                            frame.token
                        }
                    val clicks = OverlayFixtureActivity.clicks.get()
                    val result =
                        service.deviceAccess.gesture(
                            session,
                            gestureFrame,
                            listOf(
                                AutomationStroke(listOf(AutomationPoint(dp(40).toFloat(), dp(90).toFloat())), 0, 100),
                            ),
                            call(),
                        )
                    assertEquals(AutomationActionStatus.SUCCEEDED, result.status)
                    waitUntil { OverlayFixtureActivity.clicks.get() == clicks + 1 }
                    assertFalse(hasControl())
                } finally {
                    outer.close()
                }
                waitUntil { hasControl() }
            } finally {
                baseline.recycle()
            }
        }
    }

    @Test fun restartedSessionRequiresFreshObservationBeforeGesture() {
        withOverlay { _, _ ->
            val controller = AutomationServiceController
            val packages = setOf(context.packageName)
            controller.replaceAllowlist(context, packages)
            val first = requireNotNull(controller.startUserSession(context, packages).session)
            val device = (controller.overlayContext() as HelixAccessibilityService).deviceAccess
            awaitFixtureFocus()
            val oldFrame = requireNotNull(device.observe(first).frame)
            controller.stop(AutomationStopReason.USER_STOP)
            val next = requireNotNull(controller.startUserSession(context, packages).session)
            val clicks = OverlayFixtureActivity.clicks.get()
            val stroke = AutomationStroke(listOf(AutomationPoint(dp(40).toFloat(), dp(90).toFloat())), 0, 100)
            val rejected = device.gesture(next, oldFrame.token, listOf(stroke), call())
            assertEquals(AutomationActionStatus.STALE_TOKEN, rejected.status)
            assertEquals(clicks, OverlayFixtureActivity.clicks.get())
            awaitFixtureFocus()
            val freshFrame = requireNotNull(device.observe(next).frame)
            val bounds = freshFrame.target.bounds
            val center = AutomationPoint((bounds.left + bounds.right) / 2f, (bounds.top + bounds.bottom) / 2f)
            val accepted = device.gesture(next, freshFrame.token, listOf(stroke.copy(points = listOf(center))), call())
            assertEquals(AutomationActionStatus.SUCCEEDED, accepted.status)
            waitUntil { OverlayFixtureActivity.clicks.get() == clicks + 1 }
        }
    }

    private fun awaitFixtureFocus() {
        // Foreground service notifications can temporarily take accessibility focus at either start.
        waitUntil {
            automation.rootInActiveWindow
                ?.findAccessibilityNodeInfosByText("Overlay observation fixture")
                ?.any { it.isVisibleToUser } == true
        }
        automation.waitForIdle(250, 5000)
    }

    private fun assertNestedCapture(
        overlay: MobileUseOverlay,
        baseline: Bitmap,
    ) {
        val started = android.os.SystemClock.elapsedRealtimeNanos()
        requireNotNull(overlay.hideForOperation(call())).use {
            println("NESTED_HIDE_NANOS=${android.os.SystemClock.elapsedRealtimeNanos() - started}")
            val pixels = requireNotNull(automation.takeScreenshot())
            try {
                if (hasBlendedPixel(baseline, pixels)) saveFailurePixels(baseline, pixels)
                assertFalse("Confirmed hide must exclude overlay pixels", hasBlendedPixel(baseline, pixels))
                assertFalse(hasControl())
            } finally {
                pixels.recycle()
            }
        }
        overlay.bind(call())
    }

    private fun saveFailurePixels(
        before: Bitmap,
        after: Bitmap,
    ) {
        for ((name, image) in listOf("overlay-baseline.png" to before, "overlay-hidden.png" to after)) {
            java.io.File(context.cacheDir, name).outputStream().use {
                image.compress(Bitmap.CompressFormat.PNG, 100, it)
            }
        }
    }

    @Test fun nativeTakeoverStopsOnlyBoundTaskAndRejectsFurtherBinding() {
        withOverlay { overlay, stopped ->
            overlay.bind(call())
            waitUntil { hasControl() }
            val bounds = controlBounds() ?: error("Control missing")
            shell("input tap ${bounds.centerX()} ${bounds.centerY()}")
            waitUntil { stopped.get() != null }
            assertEquals(identity, stopped.get())
            assertFalse(overlay.executionAllowed())
            assertFalse(overlay.bind(call()))
        }
    }

    @Test fun returningOnlyNavigatesAndServiceCloseRemovesControls() {
        withOverlay { overlay, stopped ->
            overlay.bind(call())
            waitUntil { controlBounds(R.string.mobile_overlay_view_chat) != null }
            val bounds = requireNotNull(controlBounds(R.string.mobile_overlay_view_chat))
            shell("input tap ${bounds.centerX()} ${bounds.centerY()}")
            waitUntil { returned.get() != null }
            assertEquals(identity, returned.get())
            assertNull(stopped.get())
            assertTrue(overlay.executionAllowed())
            overlay.close()
            waitUntil { !hasControl() }
            assertFalse(overlay.bind(call()))
        }
    }

    private fun overlayGrantMode(packageName: String): String =
        Regex("SYSTEM_ALERT_WINDOW: (allow|ignore|deny|default|foreground)")
            .find(shell("cmd appops get $packageName SYSTEM_ALERT_WINDOW"))
            ?.groupValues
            ?.get(1) ?: "default"

    @Test fun applicationOverlayWorksWithoutHelixAccessibilityAndRemovesAfterRevocation() {
        val app = instrumentation.context.applicationContext
        val component = ComponentName(context, HelixAccessibilityService::class.java).flattenToString()
        val original = shell("settings get secure enabled_accessibility_services").trim()
        val remaining =
            original
                .split(
                    ':',
                ).filter { it != component && it != "null" && it.isNotBlank() }
                .joinToString(":")
        val originalMode = overlayGrantMode(app.packageName)
        val overlay =
            MobileUseOverlay(
                app,
                object : PluginTaskHost {
                    override val conversationVisible: Boolean get() =
                        this@MobileUseOverlayDeviceTest
                            .conversationVisible
                            .get()

                    override fun reviewApproval(
                        task: PluginTaskIdentity,
                        approvalId: String,
                        approve: Boolean,
                    ) = Unit

                    override fun snapshot(task: PluginTaskIdentity) =
                        PluginTaskSnapshot(
                            TurnState.WAITING_MODEL,
                            awaitingDataDisclosure = imageDisclosurePending,
                        )

                    override fun requestStop(task: PluginTaskIdentity) = Unit

                    override fun openConversation(
                        task: PluginTaskIdentity,
                        onResult: (PluginConversationLaunchResult) -> Unit,
                    ) = onResult(PluginConversationLaunchResult.OPENED)
                },
                surface = { app.takeIf { android.provider.Settings.canDrawOverlays(it) } },
            ) { true }
        try {
            if (remaining.isEmpty()) {
                shell("settings delete secure enabled_accessibility_services")
            } else {
                shell("settings put secure enabled_accessibility_services $remaining")
            }
            shell("cmd appops set ${app.packageName} SYSTEM_ALERT_WINDOW allow")
            waitUntil { android.provider.Settings.canDrawOverlays(app) }
            context.startActivity(
                Intent(context, OverlayFixtureActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            assertEquals(
                android.view.WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                MobileUseOverlayWindows(app, {}, {}, { _, _ -> }).parameters().type,
            )
            assertTrue(overlay.bind(call()))
            waitUntil { hasControl() }
            val hidden = requireNotNull(overlay.hideForOperation(call()))
            assertFalse(hasControl())
            hidden.close()
            waitUntil { hasControl() }
            shell("cmd appops set ${app.packageName} SYSTEM_ALERT_WINDOW deny")
            waitUntil { !hasControl() }
            // Lack of a presentation grant does not prevent an otherwise authorized backend operation.
            overlay.hideForOperation(call())?.close() ?: error("No-overlay operation was refused")
        } finally {
            overlay.close()
            shell("cmd appops set ${app.packageName} SYSTEM_ALERT_WINDOW $originalMode")
            if (original == "null" || original.isBlank()) {
                shell("settings delete secure enabled_accessibility_services")
            } else {
                shell("settings put secure enabled_accessibility_services $original")
            }
        }
    }

    @Test fun conversationVisibilityHidesAndRestoresWithoutStopping() {
        withOverlay { overlay, stopped ->
            overlay.bind(call())
            waitUntil { hasControl() }
            conversationVisible.set(true)
            overlay.refreshSurface()
            waitUntil { !hasControl() }
            assertNull(stopped.get())
            assertTrue(overlay.executionAllowed())
            conversationVisible.set(false)
            overlay.refreshSurface()
            waitUntil { hasControl() }
            assertNull(stopped.get())
        }
    }

    private fun withOverlay(block: (MobileUseOverlay, AtomicReference<PluginTaskIdentity?>) -> Unit) {
        val component = ComponentName(context, HelixAccessibilityService::class.java).flattenToString()
        val original = shell("settings get secure enabled_accessibility_services").trim()
        val enabled = original.takeUnless { it == "null" || it.isBlank() }.orEmpty()
        val overlay = AtomicReference<MobileUseOverlay?>()
        val stopped = AtomicReference<PluginTaskIdentity?>()
        val presentation =
            MobileUseOverlay(
                context,
                object : PluginTaskHost {
                    override val conversationVisible: Boolean get() =
                        this@MobileUseOverlayDeviceTest
                            .conversationVisible
                            .get()

                    override fun reviewApproval(
                        task: PluginTaskIdentity,
                        approvalId: String,
                        approve: Boolean,
                    ) {
                        assertEquals(identity, task)
                        decisions.add(approvalId to approve)
                    }

                    override fun snapshot(task: PluginTaskIdentity) =
                        hostSnapshot.get() ?: PluginTaskSnapshot(
                            TurnState.WAITING_MODEL,
                            awaitingDataDisclosure = imageDisclosurePending,
                        )

                    override fun requestStop(task: PluginTaskIdentity) {
                        stopped.set(task)
                    }

                    override fun openConversation(
                        task: PluginTaskIdentity,
                        onResult: (PluginConversationLaunchResult) -> Unit,
                    ) {
                        returned.set(task)
                        onResult(PluginConversationLaunchResult.OPENED)
                    }
                },
                surface = {
                    com.hilex.extensions.mobileuse.automation.AutomationServiceController
                        .overlayContext()
                },
            ) { true }.also { overlay.set(it) }
        val resource =
            com.hilex.extensions.plugin.NativeResource<
                com.hilex.extensions.mobileuse.automation.AutomationRuntimePresentation,
            >(presentation) { it.close() }
        val registration = AutomationRuntimePresentationFactory.register(resource)
        val originalSwitch = shell("settings get secure accessibility_enabled").trim()
        activeRegistration = registration
        val restore =
            AutoCloseable {
                activeRegistration = null
                AutoCloseable { restoreSecureSetting("accessibility_enabled", originalSwitch) }.use {
                    restoreSecureSetting("enabled_accessibility_services", original)
                }
                instrumentation.waitForIdleSync()
            }
        val stop = AutoCloseable { AutomationServiceController.stop(AutomationStopReason.USER_STOP) }
        val cleanup = AutoCloseable { restore.use { registration.use { stop.close() } } }
        cleanup.use {
            context.startActivity(
                Intent(context, OverlayFixtureActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            val components = listOf(enabled, component).filter { it.isNotEmpty() }.joinToString(":")
            shell("settings put secure enabled_accessibility_services $components")
            shell("settings put secure accessibility_enabled 1")
            waitUntil {
                com.hilex.extensions.mobileuse.automation.AutomationServiceController
                    .overlayContext() != null
            }
            instrumentation.waitForIdleSync()
            block(requireNotNull(overlay.get()), stopped)
        }
    }

    private fun restoreSecureSetting(
        name: String,
        value: String,
    ) {
        if (value == "null") shell("settings delete secure $name") else shell("settings put secure $name $value")
        assertEquals(value, shell("settings get secure $name").trim())
    }

    private fun call() =
        ExecutableToolCall(
            "overlay-fixture-call",
            "ui.observe",
            "1",
            JsonObject(emptyMap()),
            ExecutionTargetType.LOCAL_ANDROID,
            Instant.now().plusSeconds(30),
            NoCancellation,
            identity.conversationId,
            identity.turnId,
        )

    private fun hasControl(): Boolean = controlBounds() != null

    private fun controlBounds(label: Int = R.string.mobile_overlay_take_over): Rect? {
        for (window in automation.windows) {
            val bounds = window.root?.let { controlBounds(it, label) }
            if (bounds != null) return bounds
        }
        return null
    }

    @Suppress("DEPRECATION")
    private fun controlBounds(
        root: android.view.accessibility.AccessibilityNodeInfo,
        label: Int,
    ): Rect? =
        try {
            val nodes = root.findAccessibilityNodeInfosByText(context.getString(label))
            try {
                nodes.firstOrNull { it.isVisibleToUser }?.let { node -> Rect().also(node::getBoundsInScreen) }
            } finally {
                nodes.forEach { it.recycle() }
            }
        } finally {
            root.recycle()
        }

    private fun hasBlendedPixel(
        before: Bitmap,
        after: Bitmap,
    ): Boolean {
        for (y in dp(50) until dp(130) step 3) {
            for (x in before.width / 2 until before.width - dp(8) step 3) {
                val a = before.getPixel(x, y)
                val b = after.getPixel(x, y)
                if (Color.red(a) == 240 && Color.red(b) in 0..70 && Color.green(b) < Color.green(a)) return true
            }
        }
        return false
    }

    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()

    private fun awaitScreenshot(predicate: (Bitmap) -> Boolean): Bitmap {
        val deadline = System.nanoTime() + 10_000_000_000L
        while (System.nanoTime() < deadline) {
            val screenshot = requireNotNull(automation.takeScreenshot())
            if (predicate(screenshot)) return screenshot
            screenshot.recycle()
            Thread.sleep(50)
        }
        error("Expected fixture pixels did not reach the compositor")
    }

    private fun shell(command: String): String =
        automation.executeShellCommand(command).use {
            FileInputStream(it.fileDescriptor).bufferedReader().readText()
        }

    private fun waitUntil(condition: () -> Boolean) {
        val deadline = System.nanoTime() + 10_000_000_000L
        while (!condition() && System.nanoTime() < deadline) Thread.sleep(50)
        assertTrue("Device condition timed out", condition())
    }
}
