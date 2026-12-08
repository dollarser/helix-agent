package com.hilex.app.eval

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.PixelCopy
import android.view.ViewTreeObserver
import android.view.inspector.WindowInspector
import android.widget.ImageView
import androidx.compose.material3.MaterialTheme
import androidx.core.view.doOnAttach
import androidx.test.core.app.ActivityScenario
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.automation.CrossAppPreviewViewport
import com.hilex.app.automation.CrossAppPreviewWindow
import com.hilex.app.ui.BackgroundDisplayPreview
import com.hilex.app.ui.LocalizedComposeActivity
import com.hilex.feature.conversation.presentation.DisplayExecutionState
import com.hilex.feature.conversation.presentation.DisplayExecutionUi
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Wall-clock numbered frames, independent of polling and of the Compose test clock. No shell/backend required. */
@SdkSuppress(minSdkVersion = 31)
class BackgroundPreviewPlaybackDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val display = DisplayExecutionUi("playback", "turn", DisplayExecutionState.ACTIVE, generation = 1)
    private val frames =
        Array(120) { id ->
            Bitmap.createBitmap(24, 42, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(id + 32, 145, 219)) }
        }

    @Before fun requireBenchmarkRun() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("helixPlaybackAB") == "true")
    }

    private fun currentFrame() = frames[(SystemClock.elapsedRealtime() * 30 / 1000 % frames.size).toInt()]

    @Test fun inAppDistinctPresentedFrames() {
        LocalizedComposeActivity.content = {
            MaterialTheme { BackgroundDisplayPreview(display, readName = { "Playback" }) { _, _ -> currentFrame() } }
        }
        try {
            ActivityScenario.launch(LocalizedComposeActivity::class.java).use { scenario ->
                lateinit var activity: LocalizedComposeActivity
                scenario.onActivity { activity = it }
                instrumentation.waitForIdleSync()
                measurePixels(PreviewPixels(activity.window))
            }
        } finally {
            LocalizedComposeActivity.content = {}
        }
    }

    private fun measurePixels(reader: PreviewPixels) {
        val ready = SystemClock.elapsedRealtime() + 5_000
        while (reader.pixel() == null) {
            check(SystemClock.elapsedRealtime() < ready) { "No numbered preview pixel" }
            SystemClock.sleep(30)
        }
        val changes = mutableListOf<Int>()
        val start = SystemClock.elapsedRealtime()
        while (SystemClock.elapsedRealtime() - start < SAMPLE_MS) {
            val id = reader.pixel()
            if (id != null && changes.lastOrNull() != id) changes += id
            SystemClock.sleep(16)
        }
        report("in_app_pixelcopy", changes, SystemClock.elapsedRealtime() - start)
    }

    @Test fun overlayDistinctDrawnFrames() {
        // Never inherit an unknown launcher, setup wizard or overlay-suppressing settings page.
        ActivityScenario.launch(LocalizedComposeActivity::class.java).use {
            instrumentation.waitForIdleSync()
            measureOverlay()
        }
    }

    private fun measureOverlay() {
        val context = instrumentation.targetContext.applicationContext
        check(Settings.canDrawOverlays(context)) { "Fixture requires SYSTEM_ALERT_WINDOW" }
        check(context.getSystemService(android.os.PowerManager::class.java).isInteractive) { "Screen asleep" }
        check(!context.getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked) { "Keyguard locked" }
        val probe = OverlayDrawProbe()
        lateinit var window: CrossAppPreviewWindow
        instrumentation.runOnMainSync {
            window = CrossAppPreviewWindow(context, context.resources.configuration, display)
        }
        try {
            instrumentation.runOnMainSync {
                val active = MutableStateFlow(listOf(display))
                check(
                    window.show(active, { true }, { _, _ ->
                        probe.reads.incrementAndGet()
                        currentFrame()
                    }) { probe.closed = true },
                ) { "Window rejected matching ACTIVE identity or overlay grant" }
                val panel = WindowInspector.getGlobalWindowViews().filterIsInstance<CrossAppPreviewViewport>().single()
                probe.observe(panel)
            }
            if (!probe.ready.await(8, TimeUnit.SECONDS)) {
                var facts = ""
                instrumentation.runOnMainSync { facts = probe.diagnostic() }
                error("No numbered overlay draw: $facts")
            }
            var start = 0L
            instrumentation.runOnMainSync {
                probe.changes.clear()
                start = SystemClock.elapsedRealtime()
            }
            SystemClock.sleep(SAMPLE_MS)
            instrumentation.runOnMainSync {
                report("secure_overlay_draw", probe.changes, SystemClock.elapsedRealtime() - start)
            }
        } finally {
            instrumentation.runOnMainSync { window.close() }
        }
    }

    private fun report(
        path: String,
        changes: List<Int>,
        elapsed: Long,
    ) {
        check(changes.size > 1 && changes.all { it in frames.indices }) { "No distinct numbered frames: $changes" }
        val sample = "elapsedMs=$elapsed distinctSamples=${changes.size} ids=${changes.joinToString()}"
        Log.i("HelixPlaybackAB", "path=$path $sample")
    }

    private companion object {
        const val SAMPLE_MS = 5_000L
    }
}

private class PreviewPixels(
    private val window: android.view.Window,
) {
    private val pixels = Bitmap.createBitmap(48, 80, Bitmap.Config.ARGB_8888)
    private val sample = IntArray(pixels.width * pixels.height)
    private val handler = Handler(Looper.getMainLooper())

    fun pixel(): Int? {
        val latch = CountDownLatch(1)
        var result = PixelCopy.ERROR_UNKNOWN
        PixelCopy.request(window, pixels, {
            result = it
            latch.countDown()
        }, handler)
        check(latch.await(2, TimeUnit.SECONDS))
        if (result != PixelCopy.SUCCESS) return null
        pixels.getPixels(sample, 0, pixels.width, 0, 0, pixels.width, pixels.height)
        // Pick an interior pixel (not antialiased at a rounded corner).
        val index =
            (1 until sample.size).firstOrNull { i ->
                val color = sample[i]
                color == sample[i - 1] && Color.green(color) == 145 && Color.blue(color) == 219 &&
                    Color.red(color) in 32..151
            }
        return index?.let { Color.red(sample[it]) - 32 }
    }
}

private class OverlayDrawProbe {
    val ready = CountDownLatch(1)
    val changes = mutableListOf<Int>()
    val reads =
        java.util.concurrent.atomic
            .AtomicInteger()
    var closed = false
    private var draws = 0
    private lateinit var panel: CrossAppPreviewViewport
    private lateinit var image: ImageView

    fun observe(viewport: CrossAppPreviewViewport) {
        panel = viewport
        image = panel.getChildAt(0) as ImageView
        panel.doOnAttach {
            panel.viewTreeObserver.addOnDrawListener(
                ViewTreeObserver.OnDrawListener {
                    draws++
                    val frame = (image.drawable as? BitmapDrawable)?.bitmap ?: return@OnDrawListener
                    val id = Color.red(frame.getPixel(0, 0)) - 32
                    if (changes.lastOrNull() != id) changes += id
                    ready.countDown()
                },
            )
        }
    }

    fun diagnostic(): String {
        val bitmap = (image.drawable as? BitmapDrawable)?.bitmap
        return "reads=${reads.get()} draws=$draws closed=$closed attached=${panel.isAttachedToWindow} " +
            "shown=${panel.isShown} windowVisibility=${panel.windowVisibility} size=${panel.width}x${panel.height} " +
            "drawable=${image.drawable?.javaClass?.simpleName} bitmap=${bitmap != null}"
    }
}
