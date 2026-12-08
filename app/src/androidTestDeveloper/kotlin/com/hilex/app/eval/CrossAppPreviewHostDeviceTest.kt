package com.hilex.app.eval

import android.graphics.Bitmap
import android.provider.Settings
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.automation.CrossAppPreviewWindow
import com.hilex.feature.conversation.presentation.DisplayExecutionState
import com.hilex.feature.conversation.presentation.DisplayExecutionUi
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt

@SdkSuppress(minSdkVersion = 31)
class CrossAppPreviewHostDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext.applicationContext
    private val display = DisplayExecutionUi("preview-fixture", "turn", DisplayExecutionState.ACTIVE, generation = 1)

    @Test fun secureBoundedWindowRejectsLateFrameAfterGenerationChange() {
        val displays = MutableStateFlow(listOf(display))
        val externalForeground = AtomicBoolean()
        val reading = CountDownLatch(1)
        val release = CountDownLatch(1)
        val closed = CountDownLatch(1)
        val callbacks = AtomicInteger()
        lateinit var window: CrossAppPreviewWindow
        try {
            instrumentation.runOnMainSync {
                assertTrue("Fixture needs SYSTEM_ALERT_WINDOW", Settings.canDrawOverlays(context))
                window = CrossAppPreviewWindow(context, context.resources.configuration, display)
                assertTrue(window.parameters.width > 0 && window.parameters.height > 0)
                assertEquals(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, window.parameters.type)
                assertTrue(window.parameters.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
                assertTrue(window.parameters.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE != 0)
                assertTrue(
                    window.show(displays, { true }, { identity, _ ->
                        assertEquals(display, identity)
                        if (externalForeground.get()) {
                            reading.countDown()
                            release.await(10, TimeUnit.SECONDS)
                        }
                        Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
                    }) {
                        callbacks.incrementAndGet()
                        closed.countDown()
                    },
                )
            }
            val ui = instrumentation.uiAutomation
            android.os.ParcelFileDescriptor
                .AutoCloseInputStream(
                    ui.executeShellCommand("am start -W -a android.settings.SETTINGS"),
                ).bufferedReader()
                .use { it.readText() }
            val deadline = android.os.SystemClock.elapsedRealtime() + 5_000
            while (ui.rootInActiveWindow?.packageName != "com.android.settings" &&
                android.os.SystemClock.elapsedRealtime() < deadline
            ) {
                android.os.SystemClock.sleep(50)
            }
            assertEquals("com.android.settings", ui.rootInActiveWindow?.packageName)
            externalForeground.set(true)
            assertTrue(reading.await(5, TimeUnit.SECONDS))
            displays.value = listOf(display.copy(generation = 2))
            assertTrue("Removal must not wait for the old IPC", closed.await(3, TimeUnit.SECONDS))
        } finally {
            release.countDown()
            if (instrumentation.uiAutomation.rootInActiveWindow?.packageName == "com.android.settings") {
                instrumentation.uiAutomation.performGlobalAction(
                    android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK,
                )
            }
            instrumentation.runOnMainSync { window.close() }
        }
        assertEquals(1, callbacks.get())
    }

    @Test fun doubleTapCyclesAllThreeWindowSizesAtDeviceDensity() {
        instrumentation.runOnMainSync {
            val screen =
                context
                    .getSystemService(android.hardware.display.DisplayManager::class.java)
                    .getDisplay(android.view.Display.DEFAULT_DISPLAY)
            val owner = context.createWindowContext(screen, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
            val params = WindowManager.LayoutParams()
            val viewport =
                com.hilex.app.automation.CrossAppPreviewViewport(
                    owner,
                    context,
                    owner.getSystemService(WindowManager::class.java),
                    params,
                ) {}
            val sizes = mutableListOf(params.width)
            val image = viewport.getChildAt(0)
            val now = android.os.SystemClock.uptimeMillis()
            repeat(3) { step ->
                repeat(2) { tap ->
                    val down = now + 1000L * step + 90L * tap
                    dispatchTap(image, down)
                }
                sizes += params.width
            }
            assertTrue("Three distinct widths: $sizes", sizes[0] < sizes[1] && sizes[1] < sizes[2])
            assertEquals(sizes[0], sizes[3])
            val fullWidth = safeWidth(owner)
            assertEquals((fullWidth * 0.8f).roundToInt().toDouble(), sizes[2].toDouble(), 1.0)
            val controls = viewport.getChildAt(2)
            val visibility = controls.visibility
            val down = now + 4000L
            touch(image, down, 0, MotionEvent.ACTION_DOWN, 20f)
            touch(image, down, 20, MotionEvent.ACTION_POINTER_DOWN or (1 shl 8), 20f, 40f)
            touch(image, down, 40, MotionEvent.ACTION_MOVE, 20f, fullWidth.toFloat())
            assertEquals(fullWidth, params.width)
            val position = params.x to params.y
            touch(image, down, 60, MotionEvent.ACTION_POINTER_UP or (1 shl 8), 20f, fullWidth.toFloat())
            touch(image, down, 80, MotionEvent.ACTION_MOVE, 180f)
            touch(image, down, 100, MotionEvent.ACTION_UP, 180f)
            assertEquals(fullWidth, params.width)
            assertEquals(position, params.x to params.y)
            assertEquals(visibility, controls.visibility)
        }
    }

    private fun safeWidth(owner: android.content.Context): Int {
        val metrics = owner.getSystemService(WindowManager::class.java).currentWindowMetrics
        val types = WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
        val bars = metrics.windowInsets.getInsetsIgnoringVisibility(types)
        val margins = 2 * (8 * owner.resources.displayMetrics.density).roundToInt()
        val width = metrics.bounds.width() - bars.left - bars.right - margins
        val height = metrics.bounds.height() - bars.top - bars.bottom - margins
        return minOf(width, (height * (240f / 426f)).roundToInt())
    }

    private fun touch(
        view: View,
        down: Long,
        delta: Long,
        action: Int,
        vararg x: Float,
    ) {
        val properties =
            Array(x.size) {
                MotionEvent.PointerProperties().apply {
                    id = it
                    toolType = MotionEvent.TOOL_TYPE_FINGER
                }
            }
        val coords =
            Array(x.size) {
                MotionEvent.PointerCoords().apply {
                    this.x = x[it]
                    y = 30f
                    pressure = 1f
                }
            }
        val event = MotionEvent.obtain(down, down + delta, action, x.size, properties, coords, 0, 0, 1f, 1f, 0, 0, 0, 0)
        try {
            view.dispatchTouchEvent(event)
        } finally {
            event.recycle()
        }
    }

    private fun dispatchTap(
        view: android.view.View,
        down: Long,
    ) {
        val actions = listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP)
        actions.forEachIndexed { index, action ->
            val event = android.view.MotionEvent.obtain(down, down + index * 20L, action, 24f, 24f, 0)
            try {
                view.dispatchTouchEvent(event)
            } finally {
                event.recycle()
            }
        }
    }

    @Test fun permissionGateCannotOpenOrAutomaticallyReopen() {
        val displays = MutableStateFlow(listOf(display))
        val permitted = AtomicBoolean(false)
        val closed = CountDownLatch(1)
        lateinit var window: CrossAppPreviewWindow
        instrumentation.runOnMainSync {
            window = CrossAppPreviewWindow(context, context.resources.configuration, display)
            assertFalse(window.show(displays, permitted::get, { _, _ -> null }) { error("No window opened") })
            permitted.set(true)
            assertTrue(window.show(displays, permitted::get, { _, _ -> null }, closed::countDown))
        }
        try {
            permitted.set(false)
            assertTrue(closed.await(3, TimeUnit.SECONDS))
        } finally {
            instrumentation.runOnMainSync { window.close() }
        }
    }
}
