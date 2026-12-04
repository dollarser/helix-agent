package com.hilex.app.proot

import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.runtime.proot.app.ProotRepairActivity
import com.hilex.runtime.proot.app.ProotRuntimeInstaller
import com.hilex.runtime.proot.app.ProotRuntimeRemoval
import com.hilex.runtime.proot.client.ProotRuntimeSupervisor
import com.hilex.runtime.proot.core.RootFsInstaller
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.file.Files
import com.hilex.runtime.proot.app.R as RuntimeR

@RunWith(AndroidJUnit4::class)
class ProotRepairLayoutDeviceTest : com.hilex.app.test.ForegroundDeviceTestHost() {
    @Test fun deletingRequiresConfirmationAndCancellationKeepsInstallation() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        ensureInstalledRuntime(context)
        val supervisor = ProotRuntimeSupervisor(context)
        val original = supervisor.installation().manifest
        val marker = createExternalMarker(context)

        fun text(id: Int) = context.getString(id)

        context.startActivity(Intent(context, ProotRepairActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        try {
            val more = text(com.hilex.runtime.proot.app.R.string.proot_environment_more)
            val remove = text(com.hilex.runtime.proot.app.R.string.proot_repair_remove)
            openPreparedMaintenance(context)
            click(remove)
            waitForText(text(RuntimeR.string.proot_remove_confirm_body))
            click(text(android.R.string.cancel))
            org.junit.Assert.assertEquals(original, supervisor.installation().manifest)
            click(more)
            click(remove)
            click(text(RuntimeR.string.proot_environment_confirm))
            val receipt =
                context.getString(
                    RuntimeR.string.proot_maintenance_previous_result,
                    text(RuntimeR.string.proot_remove_success),
                )
            waitForText(text(RuntimeR.string.proot_install_state_none))
            click(more)
            click(text(RuntimeR.string.proot_repair_details))
            waitForText(receipt, scroll = true)
            org.junit.Assert.assertEquals("HXA305_KEEP", marker.readText())
            assertTrue(!supervisor.installationReady())
            instrumentation.uiAutomation.performGlobalAction(
                android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK,
            )
            instrumentation.uiAutomation.waitForIdle(500, 5_000)
            context.startActivity(
                Intent(context, ProotRepairActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            waitForText(text(RuntimeR.string.proot_install_state_none))
            click(more)
            click(text(RuntimeR.string.proot_repair_details))
            waitForText(receipt, scroll = true)
        } finally {
            marker.parentFile!!.deleteRecursively()
            instrumentation.uiAutomation.performGlobalAction(
                android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK,
            )
            instrumentation.uiAutomation.waitForIdle(500, 5_000)
        }
    }

    private fun openPreparedMaintenance(context: Context) {
        waitForText(context.getString(RuntimeR.string.proot_runtime_installed))
        val nodes = visibleNodes()
        assertTrue(nodes.none { it.viewIdResourceName == "proot_repair_primary" })
        val check = context.getString(RuntimeR.string.proot_environment_check)
        assertTrue(nodes.none { it.matches(check) })
        click(context.getString(RuntimeR.string.proot_environment_more))
        waitForText(check)
        val reset = context.getString(RuntimeR.string.proot_environment_reset)
        assertTrue(visibleNodes().none { it.matches(reset) })
    }

    private fun click(label: String) {
        val match = waitForText(label)
        assertTrue(
            generateSequence(match) {
                it.parent
            }.first { it.isClickable }.performAction(AccessibilityNodeInfo.ACTION_CLICK),
        )
    }

    @Test fun recoveryClickKeepsOriginalInstallAndUserFilesForBothCandidateSources() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = ProotRuntimeInstaller.runtimeRoot(context)
        val saved = Files.createTempDirectory(context.filesDir.toPath(), "repair-fixture-")
        val original = saved.resolve("original")
        if (root.exists()) Files.move(root.toPath(), original)
        try {
            ensureInstalledRuntime(context)
            val id = requireNotNull(RootFsInstaller.currentActive(root)).installId
            val marker = File(root, "$id/rootfs/recovery-user-file").apply { writeText("keep my file") }
            val active = File(root, "state/active.json").toPath()
            Files.delete(active)
            recoverFromPage(context, id, RuntimeR.string.proot_recover_single_candidate)
            org.junit.Assert.assertEquals("keep my file", marker.readText())

            // A second installation directory makes guessing unsafe; only the recorded rollback may be activated.
            val other = Files.createDirectory(root.toPath().resolve("inst_111111111111"))
            val displaced = other.resolve("keep.txt").toFile().apply { writeText("other installation") }
            Files.move(active, File(root, "state/rollback.json").toPath())
            recoverFromPage(context, id, RuntimeR.string.proot_recover_rollback_candidate)
            org.junit.Assert.assertEquals("keep my file", marker.readText())
            org.junit.Assert.assertEquals("other installation", displaced.readText())
        } finally {
            check(ProotRuntimeRemoval.remove(root).removed)
            if (Files.exists(original)) Files.move(original, root.toPath())
            Files.delete(saved)
        }
    }

    private fun recoverFromPage(
        context: Context,
        id: String,
        description: Int,
    ) {
        val root = ProotRuntimeInstaller.runtimeRoot(context)
        val ui = InstrumentationRegistry.getInstrumentation().uiAutomation
        context.startActivity(Intent(context, ProotRepairActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        try {
            waitForText(context.getString(RuntimeR.string.proot_environment_recovery_available))
            waitForText(context.getString(description, id))
            org.junit.Assert.assertNull(RootFsInstaller.currentActive(root))
            click(context.getString(RuntimeR.string.proot_recover_action))
            waitForText(context.getString(RuntimeR.string.proot_runtime_installed), 120_000)
            org.junit.Assert.assertEquals(id, requireNotNull(RootFsInstaller.currentActive(root)).installId)
        } finally {
            ui.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
            ui.waitForIdle(500, 5_000)
        }
    }

    @Test fun unrecoverableRecordOffersSeparateResetAndRemovalConfirmations() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        ensureInstalledRuntime(context)
        val root =
            com.hilex.runtime.proot.app.ProotRuntimeInstaller
                .runtimeRoot(context)
        val active = java.io.File(root, "state/active.json")
        val saved =
            java.nio.file.Files
                .createTempFile(context.cacheDir.toPath(), "reset-case-", ".json")
        java.nio.file.Files
            .move(active.toPath(), saved, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        val ui = instrumentation.uiAutomation

        fun click(id: Int) = this.click(context.getString(id))
        try {
            check(active.mkdir())
            context.startActivity(
                Intent(context, ProotRepairActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            waitForText(context.getString(RuntimeR.string.proot_environment_reset_required))
            click(RuntimeR.string.proot_environment_reset)
            waitForText(context.getString(RuntimeR.string.proot_reset_confirm_body))
            click(android.R.string.cancel)
            click(RuntimeR.string.proot_environment_more)
            click(RuntimeR.string.proot_repair_remove)
            waitForText(context.getString(RuntimeR.string.proot_remove_confirm_body))
            click(android.R.string.cancel)
            assertTrue(active.isDirectory)
        } finally {
            ui.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
            ui.waitForIdle(500, 5_000)
            java.nio.file.Files
                .deleteIfExists(active.toPath())
            java.nio.file.Files
                .move(saved, active.toPath())
        }
    }

    private fun createExternalMarker(context: android.content.Context): java.io.File {
        val external =
            java.nio.file.Files
                .createTempDirectory(context.cacheDir.toPath(), "environment-delete-")
                .toFile()
        val marker = java.io.File(external, "keep.txt").apply { writeText("HXA305_KEEP") }
        java.nio.file.Files.createSymbolicLink(
            java.io
                .File(
                    com.hilex.runtime.proot.app.ProotRuntimeInstaller
                        .runtimeRoot(context),
                    "external-link",
                ).toPath(),
            external.toPath(),
        )
        return marker
    }

    @Test fun legalPageKeepsTitleAndCloseInsideSystemBars() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val title = context.getString(com.hilex.runtime.proot.app.R.string.proot_legal_title)
        val done = context.getString(com.hilex.runtime.proot.app.R.string.proot_legal_done)
        context.startActivity(
            Intent(context, com.hilex.runtime.proot.app.ProotLegalActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        try {
            waitForText(title)
            waitForText(done)
            instrumentation.uiAutomation.waitForIdle(500, 5_000)
            val root = requireNotNull(instrumentation.uiAutomation.rootInActiveWindow)
            val titleBounds = Rect().also(waitForText(title)::getBoundsInScreen)
            val close = waitForText(done)
            val closeBounds = Rect().also(close::getBoundsInScreen)
            val window = Rect().also(root::getBoundsInScreen)
            assertTrue(titleBounds.top >= 40 * context.resources.displayMetrics.density)
            assertTrue(close.isVisibleToUser && closeBounds.bottom < window.bottom)
            assertTrue(closeBounds.top > titleBounds.bottom)
            val screenshot = instrumentation.uiAutomation.takeScreenshot()
            java.io.File(context.cacheDir, "proot-legal-layout.png").outputStream().use {
                check(screenshot.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
            }
            screenshot.recycle()
            assertTrue(close.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK))
        } finally {
            instrumentation.uiAutomation.waitForIdle(500, 5_000)
        }
    }

    private fun visibleNodes(): List<AccessibilityNodeInfo> {
        val root = InstrumentationRegistry.getInstrumentation().uiAutomation.rootInActiveWindow ?: return emptyList()
        return buildList {
            fun visit(node: AccessibilityNodeInfo) {
                if (node.isVisibleToUser) add(node)
                for (index in 0 until node.childCount) node.getChild(index)?.let(::visit)
            }
            visit(root)
        }
    }

    private fun AccessibilityNodeInfo.matches(label: String): Boolean =
        text?.toString() == label || contentDescription?.toString() == label

    private fun waitForText(
        text: String,
        timeoutMs: Long = 10_000,
        scroll: Boolean = false,
    ): AccessibilityNodeInfo {
        val deadline = android.os.SystemClock.uptimeMillis() + timeoutMs
        var nodes: List<AccessibilityNodeInfo>
        var nextScroll = android.os.SystemClock.uptimeMillis() + 500
        do {
            nodes = visibleNodes()
            nodes.firstOrNull { it.matches(text) }?.let { return it }
            val now = android.os.SystemClock.uptimeMillis()
            if (scroll && now >= nextScroll) {
                nodes.firstOrNull { it.isScrollable }?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                nextScroll = now + 500
            }
            Thread.sleep(100)
        } while (android.os.SystemClock.uptimeMillis() < deadline)
        val labels =
            nodes
                .flatMap { listOfNotNull(it.text, it.contentDescription) }
                .map { it.toString().take(160) }
                .filter { it.isNotBlank() }
                .distinct()
                .take(30)
        error("Expected visible exact label '$text'; foreground=${nodes.firstOrNull()?.packageName}; visible=$labels")
    }

    @Test fun hostLocaleReachesMaintenanceAndItsLegalPage() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        ensureInstalledRuntime(context)
        for (tags in listOf("zh-CN", "en")) verifyHostLocale(context, tags)
    }

    private fun verifyHostLocale(
        context: Context,
        tags: String,
    ) {
        val config =
            android.content.res.Configuration(context.resources.configuration).apply {
                setLocales(android.os.LocaleList.forLanguageTags(tags))
            }
        val localized = context.createConfigurationContext(config)
        val ui = InstrumentationRegistry.getInstrumentation().uiAutomation
        context.startActivity(
            Intent(context, ProotRepairActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                putExtra(com.hilex.runtime.proot.ipc.ProotRuntimeProtocol.EXTRA_UI_LANGUAGE_TAGS, tags)
            },
        )
        try {
            waitForText(localized.getString(RuntimeR.string.proot_repair_title))
            val more = localized.getString(RuntimeR.string.proot_environment_more)
            waitForText(localized.getString(RuntimeR.string.proot_runtime_installed))
            click(more)
            waitForText(localized.getString(RuntimeR.string.proot_environment_check))
            val remove = localized.getString(RuntimeR.string.proot_repair_remove)
            click(remove)
            waitForText(remove)
            waitForText(localized.getString(RuntimeR.string.proot_remove_confirm_body))
            waitForText(localized.getString(RuntimeR.string.proot_environment_confirm))
            click(localized.getString(android.R.string.cancel))
            waitForText(localized.getString(RuntimeR.string.proot_runtime_installed))
            click(more)
            val legal = localized.getString(RuntimeR.string.proot_legal_title)
            waitForText(legal)
            click(legal)
            try {
                waitForText(localized.getString(RuntimeR.string.proot_legal_done))
            } finally {
                ui.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
            }
            waitForText(localized.getString(RuntimeR.string.proot_repair_title))
        } finally {
            ui.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
            ui.waitForIdle(500, 5_000)
        }
    }

    @Test fun repairContentStaysBelowStatusBar() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val title = context.getString(com.hilex.runtime.proot.app.R.string.proot_repair_title)
        context.startActivity(Intent(context, ProotRepairActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        try {
            val bounds = Rect().also(waitForText(title)::getBoundsInScreen)
            val density = context.resources.displayMetrics.density
            assertTrue("Title clears the status bar and content padding", bounds.top >= 40 * density)
            // Accessibility may publish the title before the private Activity's opening frame settles.
            instrumentation.uiAutomation.waitForIdle(500, 5_000)
            Thread.sleep(1_000) // Allow the platform window fade to finish before visual evidence.
            waitForText(title)
            val screenshot = instrumentation.uiAutomation.takeScreenshot()
            java.io.File(context.cacheDir, "proot-repair-layout.png").outputStream().use {
                check(screenshot.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
            }
            screenshot.recycle()
        } finally {
            instrumentation.uiAutomation.performGlobalAction(
                android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK,
            )
            instrumentation.uiAutomation.waitForIdle(500, 5_000)
        }
    }
}
