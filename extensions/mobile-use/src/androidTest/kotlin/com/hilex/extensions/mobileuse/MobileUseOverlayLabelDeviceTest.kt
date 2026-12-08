package com.hilex.extensions.mobileuse

import android.app.UiAutomation
import android.content.res.Configuration
import android.graphics.Rect
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.extensions.plugin.PluginTaskApproval
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/** Real native layout/callback assertions; no model, target-app actions or permanent permission. */
class MobileUseOverlayLabelDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val automation = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)

    @Test
    fun localizedControlsFitAtNormalAndLargeFonts() {
        val original =
            shell("cmd appops get ${context.packageName} SYSTEM_ALERT_WINDOW")
                .substringAfter("SYSTEM_ALERT_WINDOW: ", "default")
                .substringBefore(';')
                .trim()
        require(original in setOf("allow", "deny", "ignore", "default"))
        try {
            shell("cmd appops set ${context.packageName} SYSTEM_ALERT_WINDOW allow")
            for (language in listOf("en", "zh-CN")) {
                for (scale in listOf(1f, 2f)) verify(language, scale)
            }
        } finally {
            shell("cmd appops set ${context.packageName} SYSTEM_ALERT_WINDOW $original")
        }
    }

    private fun verify(
        language: String,
        scale: Float,
    ) {
        val configured =
            context.createConfigurationContext(
                Configuration(context.resources.configuration).apply {
                    setLocale(Locale.forLanguageTag(if (language == "en") "zh-CN" else "en"))
                    fontScale = scale
                },
            )
        var stopped = 0
        var returned = 0
        var windows: MobileUseOverlayWindows? = null
        try {
            instrumentation.runOnMainSync {
                windows =
                    MobileUseOverlayWindows(
                        configured,
                        { stopped++ },
                        { returned++ },
                        { _, _ -> },
                        android.os.LocaleList(Locale.forLanguageTag(language)),
                    )
                windows.show(R.string.mobile_overlay_working, false)
            }
            val labels =
                if (language ==
                    "en"
                ) {
                    listOf("Take over", "Working\nView chat", "↓")
                } else {
                    listOf("接管", "正在处理\n查看会话", "↓")
                }
            awaitLayout(labels)
            instrumentation.runOnMainSync {
                verifyBar(language, scale, labels, configured.resources.displayMetrics.density)
                assertEquals(1, stopped)
                assertEquals(1, returned)
            }
            val close = if (language == "en") "Close entry" else "关闭入口"
            var dismissed = 0
            instrumentation.runOnMainSync {
                requireNotNull(windows).show(R.string.mobile_overlay_working, false, dismissResume = { dismissed++ })
            }
            awaitLayout(listOf(close))
            instrumentation.runOnMainSync {
                assertTrue(textView(close).performClick())
                assertEquals(1, dismissed)
                assertEquals(1, stopped)
                assertEquals(1, returned)
            }
            verifyApproval(requireNotNull(windows), language)
            println("OVERLAY_LABELS language=$language fontScale=$scale PASS")
        } finally {
            instrumentation.runOnMainSync { windows?.remove() }
        }
    }

    private fun verifyApproval(
        windows: MobileUseOverlayWindows,
        language: String,
    ) {
        val targets =
            listOf(
                "/" + "project/".repeat(24) + "last.txt",
                "com." + "subpackage.".repeat(20) + "application",
                "https://" + "service.".repeat(20) + "example.test:8443",
            )
        val cards =
            targets.mapIndexed { index, target ->
                PluginTaskApproval(
                    "id-$index",
                    "Action $index",
                    "Operation $index\nExpected impact: Impact $index",
                    "Scope $index\n$target\nOriginal arguments $index\nConfirmation $index",
                    target,
                )
            }
        for (index in cards.indices) {
            val card = cards[index]
            val pending = cards.drop(index)
            instrumentation.runOnMainSync { windows.show(R.string.mobile_overlay_approval, false, pending) }
            val title =
                if (language ==
                    "en"
                ) {
                    "${card.title} (${pending.size} pending)"
                } else {
                    "${card.title}（${pending.size} 项待审批）"
                }
            awaitLayout(listOf(title, card.summary))
            instrumentation.runOnMainSync {
                for (value in listOf(title, card.target, card.summary)) {
                    val view = textView(value)
                    val visible = Rect()
                    assertTrue("$language $value outside initial viewport", view.getLocalVisibleRect(visible))
                    assertEquals("$language $value partially hidden", view.height, visible.height())
                }
                val target = textView(card.target)
                assertTrue(target.layout.getEllipsisCount(0) > 0)
                assertEquals(card.target, target.createAccessibilityNodeInfo().text.toString())
                assertDecisionsVisible(language)
                textView(if (language == "en") "Show details" else "查看详情").performClick()
            }
            awaitLayout(listOf(card.details))
            instrumentation.runOnMainSync {
                assertLineVisible(card.details, textView(card.details).layout.lineCount - 1)
                assertDecisionsVisible(language)
            }
        }
    }

    private fun assertDecisionsVisible(language: String) {
        for (label in if (language == "en") listOf("Approve once", "Reject") else listOf("本次批准", "拒绝")) {
            val button = textView(label)
            val rect = Rect()
            assertTrue(button.getLocalVisibleRect(rect))
            assertEquals(button.height, rect.height())
        }
    }

    private fun textView(text: String) =
        views().filterIsInstance<TextView>().single {
            it.isShown &&
                it.text.toString() == text
        }

    private fun assertLineVisible(
        text: String,
        line: Int,
    ) {
        val view = textView(text)
        val layout = view.layout
        val bounds = Rect(0, layout.getLineTop(line), view.width, layout.getLineBottom(line))
        view.requestRectangleOnScreen(Rect(bounds), true)
        val visible = Rect()
        assertTrue(view.getLocalVisibleRect(visible))
        assertTrue("$text line $line clipped $visible / $bounds", visible.contains(bounds))
    }

    private fun verifyBar(
        language: String,
        scale: Float,
        labels: List<String>,
        density: Float,
    ) {
        val bar = views().filterIsInstance<TextView>().single { it.text == labels.first() }.rootView
        println(
            "COMPACT_BAR language=$language scale=$scale sizeDp=${bar.width / density}x${bar.height / density}",
        )
        if (scale == 1f) {
            // The old control window alone covered at least 80 x (3 x 48) dp, plus a status window.
            assertTrue(
                "$language touch area ${bar.width}x${bar.height}",
                bar.width * bar.height < 80 * 144 * density * density,
            )
            assertTrue("$language normal bar height", bar.height <= 50 * density)
        }
        for (label in labels) {
            val button = views().filterIsInstance<TextView>().single { it.text.toString() == label }
            val lines = button.layout.lineCount
            assertTrue(button.width >= (48 * density).toInt())
            for (line in 0 until lines) assertEquals(0, button.layout.getEllipsisCount(line))
            val availableWidth = button.width - button.compoundPaddingLeft - button.compoundPaddingRight
            assertTrue(
                "$language/$scale/$label clips horizontally",
                (0 until lines).all { button.layout.getLineWidth(it) <= availableWidth + 1f },
            )
            val availableHeight = button.height - button.compoundPaddingTop - button.compoundPaddingBottom
            assertTrue("$language/$scale/$label clips vertically", button.layout.height <= availableHeight)
            assertTrue(button.height >= (48 * density).toInt())
            assertTrue(button.performClick())
        }
    }

    private fun awaitLayout(labels: List<String>) {
        val deadline = SystemClock.elapsedRealtime() + 5000
        var measured = false
        while (!measured && SystemClock.elapsedRealtime() < deadline) {
            instrumentation.runOnMainSync {
                measured =
                    labels.all { label ->
                        views().filterIsInstance<TextView>().any { button ->
                            button.isShown && button.text.toString() == label && button.layout != null &&
                                !button.isLayoutRequested
                        }
                    }
            }
            if (!measured) SystemClock.sleep(20)
        }
        assertTrue("Actual overlay did not finish layout", measured)
    }

    private fun views(): List<View> = WindowInspector.getGlobalWindowViews().flatMap(::descendants)

    private fun descendants(view: View): List<View> =
        listOf(view) +
            if (view is ViewGroup) {
                (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) }
            } else {
                emptyList()
            }

    private fun shell(command: String): String =
        ParcelFileDescriptor
            .AutoCloseInputStream(automation.executeShellCommand(command))
            .bufferedReader()
            .use { it.readText() }
}
