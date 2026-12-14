package com.hilex.extensions.mobileuse.automation

import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Point
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display
import com.hilex.tools.framework.ExecutableToolCall

/** Physical device adapter owned by the existing AccessibilityService, not a second runtime. */
internal class AutomationDeviceAccess(
    private val service: HelixAccessibilityService,
) {
    private val frames = AutomationFrameRegistry()
    private val gestures = AutomationGestureDispatch(service)
    private val captures = AutomationScreenshotCapture(service)

    internal fun ownsFrame(token: String) = frames.owns(token)

    internal fun invalidateFrames() = frames.invalidate()

    fun observe(session: ActiveAutomationSession): AutomationDeviceObservation {
        val current = target()
        val permitted = current?.let { permits(session, it) } == true
        if (permitted) AutomationServiceController.targetVerified(session.id, current.packageName)
        val actions = service.availableSystemActions()
        return AutomationDeviceObservation(
            status =
                when {
                    current == null -> "TARGET_UNAVAILABLE"
                    !permitted -> "TARGET_NOT_ALLOWLISTED"
                    else -> "READY"
                },
            frame = current?.takeIf { permitted }?.let { frames.issue(session.id, it) },
            systemActions =
                AutomationGlobalAction.entries
                    .filter {
                        it.platformId in actions && (
                            session.allowSystemSettings ||
                                it in setOf(AutomationGlobalAction.BACK, AutomationGlobalAction.HOME)
                        )
                    }.toSet(),
            backgroundDisplay = false,
            systemScopeAllowed = session.allowSystemSettings,
            allApplications = session.scope.allApplications,
            semanticSupported = true,
            backendReady = true,
            screenshotSupported = session.accessibilityScreenshotError(Build.VERSION.SDK_INT) == null,
            gestureSupported = true,
        )
    }

    @Suppress("DEPRECATION")
    fun apps(session: ActiveAutomationSession): List<AutomationApp> =
        service.packageManager
            .queryIntentActivities(
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),
                0,
            ).mapNotNull { entry ->
                val packageName = entry.activityInfo?.packageName ?: return@mapNotNull null
                if (!session.scope.permitsPackage(packageName)) return@mapNotNull null
                AutomationApp(packageName, entry.loadLabel(service.packageManager).toString().take(256))
            }.distinctBy { it.packageName }
            .sortedBy { it.label }

    @Suppress("ReturnCount") // Validate the explicit target before Android receives a launch intent.
    fun launch(
        session: ActiveAutomationSession,
        packageName: String,
        call: ExecutableToolCall,
    ): AutomationActionResult {
        if (!AndroidPackageName.isValid(packageName)) return action(AutomationActionStatus.INVALID_ARGUMENT)
        if (!session.scope.permitsPackage(packageName)) return action(AutomationActionStatus.TARGET_NOT_ALLOWLISTED)
        val intent =
            service.packageManager.getLaunchIntentForPackage(packageName)
                ?: return action(AutomationActionStatus.ACTION_NOT_SUPPORTED)
        if (call.cancel.isCancelled() ||
            !java.time.Instant
                .now()
                .isBefore(call.deadline)
        ) {
            return action(AutomationActionStatus.ACTION_NOT_DISPATCHED)
        }
        return AutomationServiceController.withDeviceLease(session.id, mutation = true) { _, current ->
            if (!current.scope.permitsPackage(packageName) || call.cancel.isCancelled() ||
                !java.time.Instant
                    .now()
                    .isBefore(call.deadline)
            ) {
                action(AutomationActionStatus.ACTION_NOT_DISPATCHED)
            } else {
                frames.invalidate()
                service.invalidateSnapshotTokens()
                performPlatformAutomationAction {
                    service.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    true
                }
            }
        } ?: action(AutomationActionStatus.NO_ACTIVE_SESSION)
    }

    @Suppress("ReturnCount") // A missing or stale frame cannot be dispatched.
    fun gesture(
        session: ActiveAutomationSession,
        token: String,
        strokes: List<AutomationStroke>,
        call: ExecutableToolCall,
    ): AutomationActionResult {
        val current = target() ?: return action(AutomationActionStatus.UNSUPPORTED_UI)
        val frame = frames.resolve(token, session.id, current) ?: return action(AutomationActionStatus.STALE_TOKEN)
        if (!permits(session, current)) return action(AutomationActionStatus.TARGET_NOT_ALLOWLISTED)
        validate(strokes, current, session)
        return gestures.execute(current.displayId, session, strokes, call) { active ->
            val permitted = permits(active, current) && permittedWindows(active, current, strokes)
            if (permitted && target() == current && frames.consume(frame)) {
                service.invalidateSnapshotTokens()
                null
            } else {
                AutomationActionStatus.ACTION_NOT_DISPATCHED
            }
        }
    }

    @Suppress("DEPRECATION")
    fun press(
        session: ActiveAutomationSession,
        stroke: AutomationStroke,
        call: ExecutableToolCall,
        authorized: () -> Boolean,
    ): Pair<AutomationActionResult, String?> {
        val display =
            service.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
                ?: return action(AutomationActionStatus.TARGET_CHANGED) to null
        val strokes = listOf(stroke)
        var packageName: String? = null
        val result =
            gestures.execute(display.displayId, session, strokes, call) { active ->
                if (!authorized()) return@execute AutomationActionStatus.NO_ACTIVE_SESSION
                if (!display.isValid) return@execute AutomationActionStatus.TARGET_CHANGED
                val size = Point().also(display::getRealSize)
                val point = stroke.points.single()
                if (point !in AutomationNodeBounds(0, 0, size.x, size.y)) {
                    return@execute AutomationActionStatus.INVALID_ARGUMENT
                }
                val restricted = !active.scope.allApplications || active.scope.deniedPackages.isNotEmpty()
                val regions = service.windowRegions(display.displayId)
                if (restricted) {
                    val window = target()?.takeIf { it.displayId == display.displayId }
                    if (window == null || !permits(active, window) || point !in window.bounds) {
                        return@execute AutomationActionStatus.TARGET_NOT_ALLOWLISTED
                    }
                    if (!gestureWindowsPermitted(active.scope, window, strokes, regions)) {
                        return@execute AutomationActionStatus.GESTURE_OCCLUDED
                    }
                }
                val covering = regions.filter { point in it.bounds }
                val topLayer = covering.maxOfOrNull { it.layer }
                packageName =
                    covering.singleOrNull { it.layer == topLayer }?.packageName?.takeIf(active.scope::permitsPackage)
                service.invalidateSnapshotTokens()
                null
            }
        return result to packageName
    }

    @Suppress("ReturnCount") // Frame and target admission precede capture.
    fun screenshot(
        session: ActiveAutomationSession,
        token: String,
        call: ExecutableToolCall,
    ): AutomationScreenshot {
        val current = target() ?: return AutomationScreenshot("TARGET_UNAVAILABLE")
        val frame = frames.resolve(token, session.id, current) ?: return AutomationScreenshot("STALE_TOKEN")
        if (!permits(session, current)) return AutomationScreenshot("TARGET_NOT_ALLOWLISTED")
        val capture = captures.capture(frame, session, call, ::target)
        if (capture.png == null) return capture
        val next = frames.replaceCaptured(frame) ?: return AutomationScreenshot("STALE_TOKEN")
        return capture.copy(frame = next.token)
    }

    @Suppress("DEPRECATION", "ReturnCount", "SwallowedException")
    private fun target(): AutomationDisplayTarget? {
        val root =
            try {
                service.rootInActiveWindow
            } catch (_: RuntimeException) {
                null
            } ?: return null
        var window: android.view.accessibility.AccessibilityWindowInfo? = null
        return try {
            val packageName = root.packageName?.toString() ?: return null
            window = root.window
            val displayId =
                if (Build.VERSION.SDK_INT >= 30) {
                    window?.displayId ?: Display.DEFAULT_DISPLAY
                } else {
                    Display.DEFAULT_DISPLAY
                }
            val display = service.getSystemService(DisplayManager::class.java).getDisplay(displayId) ?: return null
            val size = Point()
            display.getRealSize(size)
            val bounds = Rect()
            if (window != null) window.getBoundsInScreen(bounds) else root.getBoundsInScreen(bounds)
            val validDisplay = size.x > 0 && size.y > 0
            if (root.windowId < 0 || bounds.isEmpty || !validDisplay) return null
            AutomationDisplayTarget(
                packageName,
                root.windowId,
                displayId,
                size.x,
                size.y,
                display.rotation,
                AutomationNodeBounds(bounds.left, bounds.top, bounds.right, bounds.bottom),
            )
        } catch (_: RuntimeException) {
            null
        } finally {
            window?.recycle()
            root.recycle()
        }
    }

    internal fun permittedWindows(
        session: ActiveAutomationSession,
        target: AutomationDisplayTarget,
        strokes: List<AutomationStroke>,
    ): Boolean =
        (session.scope.allApplications && session.scope.deniedPackages.isEmpty()) ||
            gestureWindowsPermitted(session.scope, target, strokes, service.windowRegions(target.displayId))
}

private fun permits(
    session: ActiveAutomationSession,
    target: AutomationDisplayTarget,
): Boolean =
    session.scope.permitsPackage(target.packageName) &&
        (
            session.scope.allApplications ||
                !SensitiveAutomationTargetPolicy.isDeniedPackage(target.packageName, session.allowSystemSettings)
        )

private fun validate(
    strokes: List<AutomationStroke>,
    target: AutomationDisplayTarget,
    session: ActiveAutomationSession,
) = validateAutomationGesture(
    strokes,
    target,
    session.scope.allApplications && session.scope.deniedPackages.isEmpty(),
    GestureDescription.getMaxStrokeCount(),
    GestureDescription.getMaxGestureDuration(),
)

@Suppress("DEPRECATION", "SwallowedException")
private fun HelixAccessibilityService.windowRegions(displayId: Int): List<AutomationWindowRegion> =
    try {
        val windows =
            if (Build.VERSION.SDK_INT >= 30) {
                windowsOnAllDisplays[displayId].orEmpty()
            } else {
                this.windows
            }
        try {
            windows.map { window ->
                val bounds = Rect()
                window.getBoundsInScreen(bounds)
                val root = window.root
                val packageName =
                    try {
                        root?.packageName?.toString()
                    } finally {
                        root?.recycle()
                    }
                AutomationWindowRegion(
                    window.id,
                    window.layer,
                    packageName,
                    AutomationNodeBounds(bounds.left, bounds.top, bounds.right, bounds.bottom),
                )
            }
        } finally {
            windows.forEach { it.recycle() }
        }
    } catch (_: RuntimeException) {
        emptyList()
    }

private operator fun AutomationNodeBounds.contains(point: AutomationPoint) =
    point.x >= left && point.x < right && point.y >= top && point.y < bottom

private fun action(status: AutomationActionStatus) = AutomationActionResult(status)

class PermissionCenterDevicePort(
    private val center: AutomationPermissionCenter,
    private val originalCall: ExecutableToolCall? = null,
) : AutomationDevicePort {
    override fun forCall(call: ExecutableToolCall): AutomationDevicePort = PermissionCenterDevicePort(center, call)

    private fun lease() = originalCall?.let { center.deviceLease(it) }

    override fun ownsFrame(token: String): Boolean =
        center.privilegedDevice.owns(token) || lease()?.first?.deviceAccess?.ownsFrame(token) == true

    override fun observe(): AutomationDeviceObservation {
        val call = originalCall
        val backend = center.deviceBackend(call = call)
        if (call != null && backend != null) return center.privilegedDevice.observe(call, backend)
        center.privilegedDevice.invalidate()
        return lease()?.let { (service, session) ->
            val observed = service.deviceAccess.observe(session)
            observed
                .copy(
                    shizukuState = center.shizukuState(),
                    rootState = center.rootState(),
                    clickMatchBackend = center.preferredClickBackend(),
                ).takeIf { lease()?.second?.id == session.id }
        } ?: AutomationDeviceObservation("NO_ACTIVE_SESSION")
    }

    override fun apps(packageName: String?): AutomationAppListing =
        originalCall?.let { center.apps(it, packageName) } ?: AutomationAppListing("NO_ACTIVE_SESSION")

    override fun launch(
        packageName: String,
        call: ExecutableToolCall,
    ): AutomationActionResult = center.launch(call, packageName)

    override fun press(
        stroke: AutomationStroke,
        call: ExecutableToolCall,
    ): Pair<AutomationActionResult, String?> {
        val grant = center.liveDeviceGrant(call) ?: return action(AutomationActionStatus.NO_ACTIVE_SESSION) to null
        val backend = center.deviceBackend(AutomationDeviceOperation.GESTURE, call)
        return when {
            grant.backgroundDisplay != center.backgroundSelected() -> {
                action(AutomationActionStatus.TARGET_CHANGED) to
                    null
            }

            backend != null -> {
                center.privilegedDevice.press(call, backend, stroke)
            }

            grant.backgroundDisplay -> {
                action(AutomationActionStatus.TARGET_CHANGED) to null
            }

            else -> {
                lease()?.let { (service, session) ->
                    service.deviceAccess.press(session, stroke, call) { center.liveDeviceGrant(call) == grant }
                } ?: (action(AutomationActionStatus.NO_ACTIVE_SESSION) to null)
            }
        }
    }

    override fun gesture(
        frame: String,
        strokes: List<AutomationStroke>,
        call: ExecutableToolCall,
    ): AutomationActionResult {
        if (center.privilegedDevice.owns(frame)) {
            val reply = center.privilegedDevice.execute(call, frame, AutomationDeviceOperation.GESTURE, strokes)
            return reply.action ?: AutomationActionResult(AutomationActionStatus.ACTION_NOT_DISPATCHED)
        }
        return if (center.backgroundSelected()) {
            AutomationActionResult(AutomationActionStatus.STALE_TOKEN)
        } else {
            lease()?.let { (service, session) -> service.deviceAccess.gesture(session, frame, strokes, call) }
                ?: AutomationActionResult(AutomationActionStatus.NO_ACTIVE_SESSION)
        }
    }

    override fun screenshot(
        frame: String,
        call: ExecutableToolCall,
    ): AutomationScreenshot {
        if (center.privilegedDevice.owns(frame)) {
            val reply = center.privilegedDevice.execute(call, frame, AutomationDeviceOperation.SCREENSHOT)
            return reply.screenshot ?: AutomationScreenshot(reply.status)
        }
        return if (center.backgroundSelected()) {
            AutomationScreenshot("FRAME_STALE")
        } else {
            lease()?.let { (service, session) -> service.deviceAccess.screenshot(session, frame, call) }
                ?: AutomationScreenshot("NO_ACTIVE_SESSION")
        }
    }
}
