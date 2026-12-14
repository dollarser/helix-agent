package com.hilex.extensions.mobileuse.automation.backend

import android.content.ComponentName
import android.content.pm.PackageManager
import android.os.SystemClock
import com.hilex.extensions.mobileuse.automation.AutomationActionStatus
import com.hilex.extensions.mobileuse.automation.AutomationDeviceRequest
import com.hilex.extensions.mobileuse.automation.ExternalNavigation
import com.hilex.extensions.mobileuse.automation.ExternalNavigationReceipt

internal fun observedLaunchDisplay(
    before: Set<VisualTask>,
    current: Set<VisualTask>,
    matchesHandler: (VisualTask) -> Boolean,
): Int? =
    (current - before)
        .filter(matchesHandler)
        .map { it.displayId }
        .distinct()
        .singleOrNull()

internal class PrivilegedDeviceLaunch(
    private val screen: ShizukuHierarchy,
    private val packageManager: PackageManager,
    private val allowed: () -> Boolean,
) {
    fun launch(
        request: AutomationDeviceRequest,
        received: (ExternalNavigationReceipt) -> Unit,
    ): String {
        val external = request.navigation ?: return launchPackageWithReceipt(request, received)
        val (status, receipt) = openExternal(request, external)
        receipt?.let(received)
        return status.name
    }

    private fun openExternal(
        request: AutomationDeviceRequest,
        external: ExternalNavigation,
    ): Pair<AutomationActionStatus, ExternalNavigationReceipt?> {
        val display = screen.displayId
        check(request.background != null && display > 0)
        if (!request.background.allowMoveFromMain && screen.visibleOnMain(external.handler.packageName)) {
            return AutomationActionStatus.MAIN_DISPLAY_IN_USE to null
        }
        val before = displayTasks(display)
        val stillAllowed = { allowed() && screen.backgroundValid() }
        val result =
            if (screen.backgroundValid()) {
                PrivilegedNavigationExecution(stillAllowed, packageManager, display).open(external)
            } else {
                AutomationActionStatus.BACKGROUND_DISPLAY_STALE
            }
        val receipt =
            if (result == AutomationActionStatus.SUCCEEDED) {
                val observed = observePlacement(display, external.handler, before, stillAllowed)
                ExternalNavigationReceipt(display, observed.takeIf { stillAllowed() })
            } else {
                null
            }
        return result to receipt
    }

    private fun observePlacement(
        display: Int,
        handler: ComponentName,
        before: Set<VisualTask>?,
        stillAllowed: () -> Boolean,
    ): Int? {
        if (before == null) return null
        val until = SystemClock.uptimeMillis() + 1200
        var observed: Int? = null
        while (observed == null && stillAllowed() && SystemClock.uptimeMillis() < until) {
            val current = displayTasks(display) ?: break
            observed = observedLaunchDisplay(before, current) { it.component == handler }
            if (observed == null) SystemClock.sleep(80)
        }
        return observed
    }

    @Suppress("TooGenericExceptionCaught") // An unavailable readback leaves placement unknown.
    private fun displayTasks(display: Int): Set<VisualTask>? =
        try {
            (visibleDisplayTasks(display) + visibleDisplayTasks(0)).toSet()
        } catch (_: Exception) {
            null
        }

    private fun launchPackageWithReceipt(
        request: AutomationDeviceRequest,
        received: (ExternalNavigationReceipt) -> Unit,
    ): String {
        if (request.background == null) return launchPackage(request)
        val display = screen.displayId
        val handler = packageManager.getLaunchIntentForPackage(requireNotNull(request.launchPackage))?.component
        val before = handler?.let { displayTasks(display) }
        val status = launchPackage(request)
        if (status == AutomationActionStatus.SUCCEEDED.name) {
            val stillAllowed = { allowed() && screen.backgroundValid() }
            val observed = handler?.let { observePlacement(display, it, before, stillAllowed) }
            received(ExternalNavigationReceipt(display, observed.takeIf { stillAllowed() }))
        }
        return status
    }

    private fun launchPackage(request: AutomationDeviceRequest): String {
        val name = requireNotNull(request.launchPackage)
        return screen.retainedLaunch(name, request.background?.allowMoveFromMain == true, allowed)
            ?: if (request.background?.allowMoveFromMain == false && screen.visibleOnMain(name)) {
                "MAIN_DISPLAY_IN_USE"
            } else {
                PrivilegedNavigationExecution(allowed, packageManager, screen.displayId).launch(name).name
            }
    }
}
