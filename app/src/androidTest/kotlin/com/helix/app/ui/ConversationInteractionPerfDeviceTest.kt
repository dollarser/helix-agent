package com.helix.app.ui

import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.FrameMetrics
import android.view.Window
import android.view.WindowInsets
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.helix.app.HelixApplication
import com.helix.app.MainActivity
import com.helix.core.model.SessionPermissionMode
import com.helix.core.policy.SessionPermissionConfig
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/** Explicit, offline, owned-emulator profile. Seed PersistentConversationDeviceTest before running. */
@SdkSuppress(minSdkVersion = 31)
class ConversationInteractionPerfDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    @Test fun measurePersistentInteractions() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("interactionPerf") == "owned-emulator")
        require(android.os.Build.HARDWARE in setOf("ranchu", "goldfish"))
        val activity = compose.activity
        val fixture = PersistentConversationData(activity.application as HelixApplication)
        val session = fixture.session
        val container = compose.container()
        val chat = container.chatService
        container.sessionPermissionEdit.saveSessionConfig(
            session,
            SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
            System.currentTimeMillis(),
        )
        compose.dismissFirstLaunchIfNeeded()
        chat.openSession(session)
        chat.showLatestMessages()
        visible("chat-timeline-end")
        val rows = JSONArray()

        val frames = JSONArray()
        val handlerThread = HandlerThread("interaction-frame-recorder").apply { start() }
        val listener =
            Window.OnFrameMetricsAvailableListener { _, metrics, lost ->
                synchronized(frames) {
                    frames.put(
                        JSONArray(
                            listOf(
                                metrics.getMetric(FrameMetrics.INTENDED_VSYNC_TIMESTAMP),
                                metrics.getMetric(FrameMetrics.TOTAL_DURATION),
                                metrics.getMetric(FrameMetrics.DEADLINE),
                                lost,
                            ),
                        ),
                    )
                }
            }
        val gestures = JSONArray()
        compose.runOnUiThread {
            activity.window.addOnFrameMetricsAvailableListener(
                listener,
                Handler(handlerThread.looper),
            )
        }
        try {
            measureActions(session, rows)
            measureScrolling(gestures)
        } finally {
            compose.runOnUiThread { activity.window.removeOnFrameMetricsAvailableListener(listener) }
            handlerThread.quitSafely()
            handlerThread.join()
            fixture.report(
                "interaction",
                JSONObject().put("latencies", rows).put("swipes", gestures).put("windowFrames", frames),
            )
        }
    }

    private fun JSONArray.measure(
        name: String,
        action: () -> Unit,
    ) {
        val start = SystemClock.elapsedRealtimeNanos()
        action()
        put(JSONObject().put("name", name).put("ns", SystemClock.elapsedRealtimeNanos() - start))
    }

    private fun measureActions(
        session: String,
        rows: JSONArray,
    ) {
        val window = compose.activity.window
        repeat(3) { n ->
            rows.measure("drawer") {
                compose.onNodeWithTag("open-navigation").performClick()
                visible("drawer-new-conversation")
            }
            instrumentation.uiAutomation.performGlobalAction(
                android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK,
            )
            compose.waitUntil(10_000) { !compose.onNodeWithTag("drawer-new-conversation").isDisplayed() }
            val imeType = WindowInsets.Type.ime()

            fun hideIme() {
                compose.runOnUiThread { window.insetsController?.hide(imeType) }
                compose.waitUntil(10_000) {
                    compose.runOnUiThread { window.decorView.rootWindowInsets?.isVisible(imeType) == false }
                }
            }
            hideIme()
            rows.measure("ime") {
                compose.onNodeWithTag("chat-input").performClick()
                compose.waitUntil(10_000) {
                    compose.runOnUiThread {
                        window.decorView.rootWindowInsets?.isVisible(imeType) == true
                    }
                }
            }
            hideIme()
            compose.onNodeWithTag("chat-search-toggle").performClick()
            val source = 302 + n * 220
            rows.measure("inputToResult") {
                compose
                    .onNodeWithTag(
                        "chat-search-input",
                    ).performTextReplacement("PERSISTENT_NEEDLE_$source Synthetic")
                visible("chat-message-body-$session-u-$source")
            }
            compose.onNodeWithTag("chat-search-close").performClick()
            val dest = source + 110
            rows.measure("knownHistoryJump") {
                compose.container().chatService.findHistoryMessage("PERSISTENT_NEEDLE_$dest Synthetic", null, null)
                visible("chat-message-body-$session-u-$dest")
            }
            compose.container().chatService.showLatestMessages()
            visible("chat-timeline-end")
        }
    }

    private fun measureScrolling(gestures: JSONArray) {
        val timeline = compose.onNodeWithTag("chat-timeline")
        val bounds = timeline.fetchSemanticsNode().boundsInRoot

        fun position() = timeline.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
        val before = position()
        val x = bounds.center.x.toInt()
        val startY = (bounds.top + bounds.height * .27f).toInt()
        val endY = (bounds.top + bounds.height * .73f).toInt()
        repeat(12) {
            val start = System.nanoTime()
            shell("input swipe $x $startY $x $endY 420")
            SystemClock.sleep(180)
            gestures.put(JSONArray(listOf(start, System.nanoTime())))
        }
        compose.waitForIdle()
        assertTrue("history actually scrolled", position() < before)
        visible("chat-scroll-latest")
    }

    private fun visible(tag: String) =
        compose.waitUntil(30_000) {
            compose.onNodeWithTag(tag, useUnmergedTree = true).isDisplayed()
        }

    private fun shell(command: String) {
        android.os.ParcelFileDescriptor
            .AutoCloseInputStream(
                instrumentation.uiAutomation.executeShellCommand(command),
            ).use {
                it.readBytes()
            }
    }
}
