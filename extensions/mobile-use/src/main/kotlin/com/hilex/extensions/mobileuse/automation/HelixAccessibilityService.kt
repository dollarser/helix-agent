package com.hilex.extensions.mobileuse.automation

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.hilex.extensions.mobileuse.R
import java.time.Instant

/** User-enabled service for bounded snapshots and token-bound actions. */
@Suppress("TooManyFunctions")
class HelixAccessibilityService : AccessibilityService() {
    internal val runtimePresentation: AutomationRuntimePresentation?
        get() = AutomationRuntimePresentationFactory.presentation()

    private fun ensurePresentation(): AutomationRuntimePresentation? = runtimePresentation

    internal fun bindPresentation(call: com.hilex.tools.framework.ExecutableToolCall): Boolean =
        ensurePresentation()?.bind(call) ?: true

    internal val physicalInput = AutomationServiceController.physicalInput

    internal val deviceAccess by lazy { AutomationDeviceAccess(this) }
    private val handler = Handler(Looper.getMainLooper())
    private var expiryStop: Runnable? = null
    private val generationTracker = AccessibilityGenerationTracker()
    private var targetObserver = newTargetObserver()

    private fun newTargetObserver() =
        AccessibilityTargetObserver(
            query = ::observeActiveTarget,
            dispatch = { handler.post(it) },
            observe = { AutomationServiceController.targetObserved(it.packageName) },
            windowChanged = { generationTracker.windowChanged() },
        )

    private val tokenRegistry = NodeTokenRegistry()
    private val snapshotEngine = AutomationSnapshotEngine(tokenRegistry)
    private var semanticLease: AccessibilitySemanticLease? = null
    private var screenReceiverRegistered = false
    private val screenOffReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(
                context: Context?,
                intent: Intent?,
            ) {
                if (intent?.action == Intent.ACTION_SCREEN_OFF) {
                    AutomationServiceController.stop(AutomationStopReason.DEVICE_LOCKED)
                }
            }
        }

    override fun onCreate() {
        super.onCreate()
        val filter = IntentFilter(Intent.ACTION_SCREEN_OFF)
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(screenOffReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(screenOffReceiver, filter)
        }
        screenReceiverRegistered = true
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        targetObserver.close()
        targetObserver = newTargetObserver()
        ensureNotificationChannel()
        ensurePresentation()
        AutomationServiceController.connected(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || runtimePresentation?.ownsWindow(event.windowId) == true) return
        if (deviceLocked()) {
            AutomationServiceController.stop(AutomationStopReason.DEVICE_LOCKED)
            return
        }
        val activeWindow = targetObserver.activeWindow
        val windowMayHaveChanged =
            when (event.eventType) {
                AccessibilityEvent.TYPE_VIEW_CLICKED,
                AccessibilityEvent.TYPE_VIEW_FOCUSED,
                AccessibilityEvent.TYPE_VIEW_SCROLLED,
                AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED,
                AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
                -> false

                else -> true
            }
        if (windowMayHaveChanged) traceSemanticLease("window_event_${event.eventType}")
        generationTracker.eventReceived(event.windowId, activeWindow, windowMayHaveChanged)
        targetObserver.request(windowMayHaveChanged)
    }

    override fun onInterrupt() {
        AutomationServiceController.stop(AutomationStopReason.SERVICE_INTERRUPTED)
    }

    override fun onUnbind(intent: Intent?): Boolean {
        targetObserver.close()
        AutomationServiceController.disconnected(this, AutomationStopReason.SERVICE_DISCONNECTED)
        leaveSessionForeground()
        return false
    }

    override fun onDestroy() {
        targetObserver.close()
        runtimePresentation?.refreshSurface()
        AutomationServiceController.disconnected(this, AutomationStopReason.SERVICE_DISCONNECTED)
        leaveSessionForeground()
        if (screenReceiverRegistered) {
            unregisterReceiver(screenOffReceiver)
            screenReceiverRegistered = false
        }
        super.onDestroy()
    }

    internal fun enterSessionForeground(session: ActiveAutomationSession) {
        ensureNotificationChannel()
        val notification = buildNotification(session)
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        scheduleExpiry(session)
    }

    internal fun scheduleExpiry(session: ActiveAutomationSession) {
        expiryStop?.let(handler::removeCallbacks)
        expiryStop = null
        val delay = automationExpiryDelayMillis(Instant.now(), session.scope.expiresAt) ?: return
        val callback = Runnable { AutomationServiceController.recheckExpiry(this, session.id) }
        expiryStop = callback
        handler.postDelayed(callback, delay)
    }

    internal fun leaveSessionForeground() {
        runtimePresentation?.refreshSurface()
        expiryStop?.let(handler::removeCallbacks)
        expiryStop = null
        stopForeground(STOP_FOREGROUND_REMOVE)
    }

    internal fun captureSnapshot(
        session: ActiveAutomationSession,
        renewScrollRefs: Boolean,
    ): AutomationSnapshotResult {
        val epoch = generationTracker.currentWindowEpoch()
        val previous = semanticLease.takeIf { renewScrollRefs }
        val result = snapshotEngine.capture(currentRoot(), session, generationTracker.current())
        val fresh = result.snapshot
        semanticLease = fresh?.let { AccessibilitySemanticLease(it, epoch, ::traceSemanticLease) }
        if (fresh == null || previous == null || previous.generation == fresh.generation) {
            return result
        }
        val aliases = previous.scrollRefAliases(fresh, epoch, tokenRegistry)
        return result.copy(snapshot = fresh.copy(refAliases = fresh.refAliases + aliases))
    }

    internal fun invalidateSnapshotTokens() {
        semanticLease = null
        tokenRegistry.invalidate()
        deviceAccess.invalidateFrames()
    }

    internal fun currentGeneration(): Long = generationTracker.current()

    /** Lightweight target verification for resume paths; never walks the Accessibility node tree. */
    internal fun currentTargetPackage(): String? {
        val root = currentAccessibilityRoot() ?: return null
        return try {
            root.packageName?.toString()
        } catch (_: RuntimeException) {
            null
        } finally {
            root.recycleSafely()
        }
    }

    internal fun deviceLocked(): Boolean = getSystemService(KeyguardManager::class.java).isDeviceLocked

    @Suppress("ReturnCount")
    internal fun typeText(
        session: ActiveAutomationSession,
        text: String,
        authorized: () -> Boolean,
    ): AutomationActionResult {
        fun result(status: AutomationActionStatus) = AutomationActionResult(status)
        if (Build.VERSION.SDK_INT < 33) return result(AutomationActionStatus.TEXT_INPUT_UNAVAILABLE)
        val ime = inputMethod ?: return result(AutomationActionStatus.TEXT_INPUT_UNAVAILABLE)
        val editor = ime.currentInputEditorInfo ?: return result(AutomationActionStatus.TEXT_INPUT_UNAVAILABLE)
        val connection = ime.currentInputConnection ?: return result(AutomationActionStatus.TEXT_INPUT_UNAVAILABLE)
        val focusedWindow =
            focusedApplicationWindow()
                ?: return result(AutomationActionStatus.TARGET_CHANGED)
        val target = observeActiveTarget() ?: return result(AutomationActionStatus.TARGET_CHANGED)
        if (editor.packageName != target.packageName ||
            focusedWindow != target.windowId
        ) {
            return result(AutomationActionStatus.TARGET_CHANGED)
        }
        editorRefusal(session, target, editor.inputType)?.let { return result(it) }
        if (!authorized()) return result(AutomationActionStatus.ACTION_NOT_DISPATCHED)
        if (!sameInputTarget(ime, editor, target)) return result(AutomationActionStatus.TARGET_CHANGED)
        return try {
            performPlatformAutomationAction {
                connection.commitText(text, 1, null)
                true // The InputConnection API acknowledges dispatch, not the resulting value.
            }
        } finally {
            invalidateSnapshotTokens()
        }
    }

    @androidx.annotation.RequiresApi(33)
    private fun sameInputTarget(
        ime: android.accessibilityservice.InputMethod,
        editor: android.view.inputmethod.EditorInfo,
        target: AccessibilityTarget,
    ): Boolean {
        val sameEditor = ime.currentInputStarted && ime.currentInputEditorInfo === editor
        return sameEditor && focusedApplicationWindow() == target.windowId && observeActiveTarget() == target
    }

    private fun editorRefusal(
        session: ActiveAutomationSession,
        target: AccessibilityTarget,
        inputType: Int,
    ): AutomationActionStatus? {
        if (!session.scope.permitsPackage(target.packageName)) return AutomationActionStatus.TARGET_NOT_ALLOWLISTED
        val deniedPackage =
            !session.scope.allApplications &&
                SensitiveAutomationTargetPolicy.isDeniedPackage(target.packageName, session.allowSystemSettings)
        return if (deniedPackage || sensitiveEditorType(inputType) || sensitiveInputFocus()) {
            AutomationActionStatus.SENSITIVE_UI
        } else {
            null
        }
    }

    @androidx.annotation.RequiresApi(33)
    @Suppress("DEPRECATION")
    private fun focusedApplicationWindow(): Int? {
        val current = windows
        return try {
            current
                .singleOrNull {
                    it.isFocused && it.type == AccessibilityWindowInfo.TYPE_APPLICATION &&
                        it.displayId == android.view.Display.DEFAULT_DISPLAY
                }?.id
        } finally {
            current.forEach { it.recycle() }
        }
    }

    private fun sensitiveInputFocus(): Boolean {
        val node = findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return false
        return try {
            node.isPassword || (Build.VERSION.SDK_INT >= 34 && node.isAccessibilityDataSensitive)
        } finally {
            node.recycleSafely()
        }
    }

    internal fun performNodeAction(
        session: ActiveAutomationSession,
        request: AutomationNodeActionRequest,
        authorized: () -> Boolean,
    ): AutomationActionResult {
        val generation = revalidatedNodeGeneration(session, request.token)
        return AutomationNodeActionExecutor(tokenRegistry, dispatchAllowed = authorized).execute(
            root = currentRoot(),
            session = session,
            generation =
                if (generationTracker.current() ==
                    generation.first
                ) {
                    generation.second
                } else {
                    generationTracker.current()
                },
            request = request,
            stillCurrent = { generationTracker.current() == generation.first },
        )
    }

    @Suppress("ReturnCount") // Refuse each missing original binding before the bounded read.
    private fun revalidatedNodeGeneration(
        session: ActiveAutomationSession,
        token: String,
    ): Pair<Long, Long> {
        val current = generationTracker.current()
        val unchanged = current to current
        val binding = tokenRegistry.lookup(token).binding ?: return unchanged.also { traceSemanticLease("retired") }
        if (binding.generation == current) return unchanged
        val lease = semanticLease ?: return unchanged.also { traceSemanticLease("lease_missing") }
        if (lease.generation != binding.generation || lease.windowEpoch != generationTracker.currentWindowEpoch()) {
            traceSemanticLease("window_epoch")
            return unchanged
        }
        // Separate registry: this read cannot retire or replace the model's observation tokens.
        val fresh = AutomationSnapshotEngine(NodeTokenRegistry()).capture(currentRoot(), session, current).snapshot
        return if (fresh != null && generationTracker.current() == current &&
            lease.matches(fresh, generationTracker.currentWindowEpoch(), token)
        ) {
            current to binding.generation
        } else {
            if (fresh == null) traceSemanticLease("fresh_unavailable")
            if (generationTracker.current() != current) traceSemanticLease("changed_during_read")
            unchanged
        }
    }

    private fun traceSemanticLease(reason: String) {
        if (!android.util.Log.isLoggable("HelixMobileTiming", android.util.Log.DEBUG)) return
        android.util.Log.d("HelixMobileTiming", "semanticLease=$reason")
    }

    @Suppress("ReturnCount") // Distinct authorization/API refusals never reach the platform action.
    internal fun performGlobalAction(
        session: ActiveAutomationSession,
        action: AutomationGlobalAction,
    ): AutomationActionResult {
        val navigation = action in setOf(AutomationGlobalAction.BACK, AutomationGlobalAction.HOME)
        if (!navigation && !session.allowSystemSettings) {
            return AutomationActionResult(AutomationActionStatus.TARGET_NOT_ALLOWLISTED)
        }
        if (Build.VERSION.SDK_INT >= 30 && systemActions.none { it.id == action.platformId }) {
            return AutomationActionResult(AutomationActionStatus.ACTION_NOT_SUPPORTED)
        }
        if (Build.VERSION.SDK_INT < 30 && action.platformId > 8) {
            return AutomationActionResult(AutomationActionStatus.ACTION_NOT_SUPPORTED)
        }
        val platformAction = action.platformId
        return try {
            performPlatformAutomationAction { performGlobalAction(platformAction) }
        } finally {
            invalidateSnapshotTokens()
        }
    }

    internal fun availableSystemActions(): Set<Int> =
        if (Build.VERSION.SDK_INT >= 30) systemActions.map { it.id }.toSet() else (1..8).toSet()

    private fun currentRoot(): SnapshotNode? = currentAccessibilityRoot()?.let(::AndroidSnapshotNode)

    /**
     * Prefer an explicit active/focused window root. Android documents that AccessibilityNodeInfo
     * snapshots can become outdated while a window mutates, and API 33+ can prefetch descendants
     * as one bounded read. Refresh once before traversal, then fall back to the active-window API.
     */
    @Suppress("DEPRECATION", "SwallowedException")
    private fun currentAccessibilityRoot(): AccessibilityNodeInfo? {
        val windows =
            try {
                windows
            } catch (_: RuntimeException) {
                emptyList()
            }
        try {
            val candidates = windows.filterNot { runtimePresentation?.ownsWindow(it.id) == true }
            val target =
                candidates.firstOrNull(AccessibilityWindowInfo::isFocused)
                    ?: candidates.firstOrNull(AccessibilityWindowInfo::isActive)
            freshWindowRoot(target)?.let { return it }
        } finally {
            windows.forEach { it.recycle() }
        }
        return freshActiveWindowRoot()
    }

    @Suppress("DEPRECATION", "SwallowedException")
    private fun freshWindowRoot(window: AccessibilityWindowInfo?): AccessibilityNodeInfo? {
        if (window == null) return null
        val root =
            try {
                if (Build.VERSION.SDK_INT >= 33) {
                    window.getRoot(rootPrefetchFlags)
                } else {
                    window.root
                }
            } catch (_: RuntimeException) {
                null
            }
        return refreshed(root)
    }

    @Suppress("DEPRECATION", "SwallowedException")
    private fun freshActiveWindowRoot(): AccessibilityNodeInfo? {
        val root =
            try {
                if (Build.VERSION.SDK_INT >= 33) {
                    getRootInActiveWindow(rootPrefetchFlags)
                } else {
                    rootInActiveWindow
                }
            } catch (_: RuntimeException) {
                null
            }
        return refreshed(root)
    }

    @Suppress("SwallowedException")
    private fun refreshed(root: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (root == null || runtimePresentation?.ownsWindow(root.windowId) == true) {
            root?.recycleSafely()
            return null
        }
        return try {
            root.takeIf { it.refresh() }
        } catch (_: RuntimeException) {
            null
        }.also { refreshed ->
            if (refreshed == null) root.recycleSafely()
        }
    }

    private fun observeActiveTarget(): AccessibilityTarget? {
        val root = currentAccessibilityRoot() ?: return null
        return try {
            root.packageName?.toString()?.let { AccessibilityTarget(it, root.windowId) }
        } catch (_: RuntimeException) {
            // A recycled or disappearing window is not evidence of a stable target change.
            null
        } finally {
            root.recycleSafely()
        }
    }

    private fun buildNotification(session: ActiveAutomationSession): Notification {
        val stopIntent =
            Intent(this, AutomationStopReceiver::class.java)
                .setAction(ACTION_STOP)
                .setData(android.net.Uri.parse("helix-mobile-use:stop/${session.id}"))
                .putExtra(AutomationStopReceiver.EXTRA_CONVERSATION, session.conversationId)
                .putExtra(AutomationStopReceiver.EXTRA_SCOPE, session.scope.toScopeRef())
                .putExtra(AutomationStopReceiver.EXTRA_RUNTIME, session.id)
        val stopPendingIntent =
            PendingIntent.getBroadcast(
                this,
                STOP_REQUEST_CODE,
                stopIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        return Notification
            .Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setContentTitle(getString(R.string.automation_notification_title))
            .setContentText(
                getString(
                    R.string.automation_notification_text,
                    if (session.scope.allApplications) {
                        getString(R.string.automation_all_applications)
                    } else {
                        session.scope.allowedPackages
                            .sorted()
                            .joinToString(", ")
                    },
                ),
            ).setOngoing(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .addAction(
                Notification.Action
                    .Builder(
                        null,
                        getString(R.string.automation_notification_stop),
                        stopPendingIntent,
                    ).build(),
            ).build()
    }

    private fun ensureNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                getString(R.string.automation_notification_channel),
                NotificationManager.IMPORTANCE_LOW,
            ),
        )
    }

    @Suppress("DEPRECATION", "SwallowedException")
    private fun AccessibilityNodeInfo.recycleSafely() {
        try {
            recycle()
        } catch (_: RuntimeException) {
            // Best-effort cleanup only; API 33+ recycle is already a no-op.
        }
    }

    private val rootPrefetchFlags: Int =
        if (Build.VERSION.SDK_INT >= 33) {
            AccessibilityNodeInfo.FLAG_PREFETCH_DESCENDANTS_DEPTH_FIRST or
                AccessibilityNodeInfo.FLAG_PREFETCH_UNINTERRUPTIBLE
        } else {
            0
        }

    companion object {
        const val CHANNEL_ID = "accessibility_automation"
        const val NOTIFICATION_ID = 4900
        const val ACTION_STOP = "com.hilex.extensions.mobileuse.automation.STOP_SESSION"
        private const val STOP_REQUEST_CODE = 4901
    }
}
