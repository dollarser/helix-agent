package com.hilex.app.test

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry

/** Inspect the foreground window, not the instrumentation process's Compose roots. */
internal object PrivateRepairWindow {
    private const val TITLE = "proot_repair_title"
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val automation get() = instrumentation.uiAutomation

    fun awaitOpen() = await("private maintenance title") { tagged(TITLE) != null }

    fun awaitStatus(text: String) =
        await("maintenance status <$text>") {
            tagged("proot_repair_status")?.let { status ->
                visibleNodes(status).any { it.text?.toString() == text }
            } == true
        }

    fun backToCaller(source: ActivityScenario<*>) {
        awaitOpen()
        systemBack()
        await("maintenance window to close and source Activity to resume") {
            tagged(TITLE) == null && source.state == Lifecycle.State.RESUMED
        }
    }

    fun openLegal(text: String) {
        for (tag in listOf("proot_repair_more", "proot_repair_legal")) {
            await("clickable $tag") {
                tagged(tag)?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
            }
        }
        await("cover window <$text>") {
            val root = automation.rootInActiveWindow ?: return@await false
            root.packageName?.toString() == instrumentation.targetContext.packageName &&
                root.findAccessibilityNodeInfosByText(text).any { it.isVisibleToUser && it.text?.toString() == text } &&
                tagged(TITLE) == null
        }
    }

    fun systemBack() = check(automation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))

    private fun tagged(id: String): AccessibilityNodeInfo? =
        automation.rootInActiveWindow
            ?.takeIf { it.packageName?.toString() == instrumentation.targetContext.packageName }
            ?.let(::visibleNodes)
            ?.firstOrNull { it.viewIdResourceName == id }

    private fun visibleNodes(root: AccessibilityNodeInfo): Sequence<AccessibilityNodeInfo> =
        sequence {
            if (root.isVisibleToUser) yield(root)
            for (i in 0 until root.childCount) root.getChild(i)?.let { yieldAll(visibleNodes(it)) }
        }

    private fun foregroundSummary(): String {
        val root = automation.rootInActiveWindow ?: return "no active window"
        val owner = root.packageName?.toString()
        val nodes =
            if (owner == instrumentation.targetContext.packageName) {
                visibleNodes(root)
                    .mapNotNull { node ->
                        listOfNotNull(node.viewIdResourceName, node.text, node.contentDescription)
                            .joinToString(" / ")
                            .take(120)
                            .takeIf(String::isNotBlank)
                    }.distinct()
                    .take(32)
                    .joinToString("; ")
            } else {
                "outside target package"
            }
        return "foreground=$owner, visible=[$nodes]"
    }

    private fun await(
        description: String,
        predicate: () -> Boolean,
    ) {
        val ui = automation
        val original = ui.serviceInfo
        ui.serviceInfo = ui.serviceInfo.apply { flags = flags or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS }
        try {
            val deadline = SystemClock.elapsedRealtime() + 15_000
            while (!predicate()) {
                check(
                    SystemClock.elapsedRealtime() < deadline,
                ) { "Timed out waiting for $description; ${foregroundSummary()}" }
                SystemClock.sleep(100)
            }
        } finally {
            ui.serviceInfo = original
        }
    }
}
