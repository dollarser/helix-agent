package com.hilex.app.ui

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.UiAutomation
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.SystemClock
import android.provider.Settings
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import com.hilex.tools.deviceaccess.DeviceAccess

/** Operates the normal Settings UI on the dedicated API 36 AVD, including its consent dialog. */
internal class AccessibilityGrantSettingsDriver(
    private val app: Context,
    private val automation: UiAutomation,
    private val component: ComponentName,
) {
    private val settings =
        requireNotNull(
            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).resolveActivity(app.packageManager),
        ).packageName
    private val label: String

    init {
        check(
            component ==
                ComponentName(
                    "com.hilex.agent.pro.asrvalidation",
                    "com.hilex.extensions.mobileuse.automation.HelixAccessibilityService",
                ),
        )
        val services =
            requireNotNull(
                app.getSystemService(AccessibilityManager::class.java),
            ).installedAccessibilityServiceList

        fun identity(service: AccessibilityServiceInfo) =
            service.resolveInfo.serviceInfo.run {
                ComponentName(packageName, name)
            }

        fun title(service: AccessibilityServiceInfo) = service.resolveInfo.loadLabel(app.packageManager).toString()
        label = title(services.single { identity(it) == component })
        check(label.isNotBlank() && services.filter { title(it) == label }.map(::identity) == listOf(component)) {
            "Validation service label is ambiguous on this AVD: $label"
        }
        automation.serviceInfo =
            requireNotNull(automation.serviceInfo).apply {
                flags =
                    flags or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
            }
    }

    fun changeFromSettings(enable: Boolean) {
        check(DeviceAccess.accessibilityEnabled(app, component) != enable)
        await("system accessibility settings") { settingsRoot() != null }
        automation.waitForIdle(350L, 5_000L)
        openServiceRow()
        val switch =
            awaitNode("main service switch") { root ->
                // The shortcut switch is a different preference. Match the service main switch only.
                val nodes = descendants(root)
                if (nodes.none { it.text?.toString()?.contains(label) == true }) return@awaitNode null
                val bars =
                    nodes.filter {
                        it.viewIdResourceName?.substringAfterLast('/') in
                            setOf("settingslib_main_switch_bar", "switch_bar", "main_switch_bar")
                    }
                bars.flatMap(::descendants).distinct().singleOrNull {
                    it.isCheckable && it.isEnabled &&
                        it.isChecked != enable
                }
            }
        tap(switch)
        val choices = if (enable) setOf("Allow", "允许") else setOf("Stop", "Turn off", "停止", "停用", "关闭")
        var confirmed = false
        await("system consent for $label") {
            val root = settingsRoot() ?: return@await false
            val nodes = descendants(root)
            if (!confirmed && nodes.any { it.text?.toString()?.contains(label) == true }) {
                val button =
                    nodes.singleOrNull { node ->
                        node.isEnabled && node.isClickable &&
                            choices.any { it.equals(node.text?.toString(), ignoreCase = true) }
                    }
                if (button != null) {
                    tap(button)
                    confirmed = true
                }
            }
            // Some builds turn the service off directly. Grant always requires visible confirmation.
            (!enable || confirmed) && DeviceAccess.accessibilityEnabled(app, component) == enable
        }
    }

    fun returnToApp() {
        fun topActivity(): String? {
            val output =
                android.os.ParcelFileDescriptor
                    .AutoCloseInputStream(
                        automation.executeShellCommand("dumpsys activity activities"),
                    ).bufferedReader()
                    .use { it.readText() }
            return Regex("topResumedActivity=ActivityRecord[^\\n]*? u0 ([^ ]+)").find(output)?.groupValues?.get(1)
        }
        repeat(4) {
            val before = topActivity() ?: error("No top-resumed activity")
            if (before.startsWith("${app.packageName}/")) {
                await("origin window") { automation.rootInActiveWindow?.packageName == app.packageName }
                return
            }
            check(before.startsWith("$settings/")) { "Unexpected resumed activity: $before" }
            // Wait for Android to dismiss the consent dialog; advance exactly one Settings page per key.
            automation.waitForIdle(500L, 5_000L)
            android.os.ParcelFileDescriptor
                .AutoCloseInputStream(
                    automation.executeShellCommand("input keyevent KEYCODE_BACK"),
                ).use { it.readBytes() }
            await("leave $before") { topActivity()?.let { next -> next != before } == true }
        }
        error("Did not return to the original task: ${topActivity()}")
    }

    private fun openServiceRow() {
        var openedCategory = false
        val categories = setOf("Downloaded apps", "Installed apps", "已下载的应用", "已安装的应用")
        repeat(8) {
            val root =
                awaitNode("accessible Settings list for $label") { candidate ->
                    candidate.takeIf {
                        descendants(it).any { node ->
                            node.text?.toString() == label || node.text?.toString() in categories || node.isScrollable
                        }
                    }
                }
            val nodes = descendants(root)
            val rows = nodes.filter { it.text?.toString() == label }
            check(rows.size <= 1) { "Multiple Settings rows named $label" }
            rows.singleOrNull()?.let {
                tap(it)
                return
            }
            val category = nodes.singleOrNull { it.text?.toString() in categories && clickableRow(it) }
            if (!openedCategory && category != null) {
                tap(category)
                openedCategory = true
                automation.waitForIdle(350L, 5_000L)
                return@repeat
            }
            val list = nodes.singleOrNull { it.isScrollable } ?: error("No scrollable Settings service list for $label")
            check(
                list.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD),
            ) { "No Settings service row for $component" }
            automation.waitForIdle(350L, 5_000L)
        }
        error("Service row missing: $component")
    }

    private fun clickableRow(node: AccessibilityNodeInfo): Boolean =
        generateSequence(node) { it.parent }.take(3).any { it.isEnabled && it.isClickable }

    private fun descendants(root: AccessibilityNodeInfo): List<AccessibilityNodeInfo> =
        buildList {
            fun visit(node: AccessibilityNodeInfo) {
                if (!node.isVisibleToUser) return
                add(node)
                for (index in 0 until node.childCount) node.getChild(index)?.let(::visit)
            }
            visit(root)
        }

    private fun settingsRoot() = automation.rootInActiveWindow?.takeIf { it.packageName == settings }

    private fun awaitNode(
        description: String,
        match: (AccessibilityNodeInfo) -> AccessibilityNodeInfo?,
    ): AccessibilityNodeInfo {
        var result: AccessibilityNodeInfo? = null
        await(description) {
            result = settingsRoot()?.let(match)
            result != null
        }
        return requireNotNull(result)
    }

    private fun await(
        description: String,
        condition: () -> Boolean,
    ) {
        val deadline = SystemClock.elapsedRealtime() + 15_000
        do {
            if (condition()) return
            SystemClock.sleep(150)
        } while (SystemClock.elapsedRealtime() < deadline)
        error("Timed out waiting for $description")
    }

    private fun tap(node: AccessibilityNodeInfo) {
        check(
            settingsRoot() != null && node.refresh() && node.isVisibleToUser && node.isEnabled &&
                node.packageName == settings,
        )
        val bounds = Rect().also(node::getBoundsInScreen)
        check(!bounds.isEmpty)
        val start = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event =
                MotionEvent.obtain(
                    start,
                    SystemClock.uptimeMillis(),
                    action,
                    bounds.exactCenterX(),
                    bounds.exactCenterY(),
                    0,
                )
            try {
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                check(automation.injectInputEvent(event, true))
            } finally {
                event.recycle()
            }
        }
    }
}
