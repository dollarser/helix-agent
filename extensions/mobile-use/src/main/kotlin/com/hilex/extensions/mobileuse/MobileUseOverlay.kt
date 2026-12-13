package com.hilex.extensions.mobileuse

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Choreographer
import com.hilex.core.model.TurnState
import com.hilex.extensions.mobileuse.automation.AutomationPoint
import com.hilex.extensions.mobileuse.automation.AutomationRuntimePresentation
import com.hilex.extensions.mobileuse.tools.AutomationDeviceTools
import com.hilex.extensions.mobileuse.tools.AutomationTools
import com.hilex.extensions.plugin.PluginConversationLaunchResult
import com.hilex.extensions.plugin.PluginConversationReturn
import com.hilex.extensions.plugin.PluginTaskHost
import com.hilex.extensions.plugin.PluginTaskIdentity
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolJsonNumbers
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Plugin-owned surface. The host remains the only owner of task state and cancellation. */
@Suppress("TooManyFunctions") // Presentation lifecycle plus task controls implement one shared surface.
internal class MobileUseOverlay(
    private val service: Context,
    private val host: PluginTaskHost,
    private val surface: () -> Context? = { service },
    private val locales: () -> android.os.LocaleList = { service.resources.configuration.locales },
    private val enabled: () -> Boolean,
) : AutomationRuntimePresentation {
    private val handler = Handler(Looper.getMainLooper())
    private val state = MobileUseOverlayState(restoreDelayMillis = RESTORE_DELAY_MILLIS)
    private var windowContext: Context? = null

    private var windowLocales: android.os.LocaleList? = null

    @Volatile private var windows: MobileUseOverlayWindows? = null
    private var displayed: PluginTaskIdentity? = null
    private var closed = false
    private val tick = Runnable { render() }
    private var backgroundSessionId: String? = null
    private var backgroundEntry: PluginConversationReturn? = null
    private var displayedEntry: PluginConversationReturn? = null

    fun backgroundConversation(
        sessionId: String?,
        open: PluginConversationReturn?,
    ) {
        check(Looper.myLooper() == Looper.getMainLooper())
        backgroundSessionId = sessionId
        backgroundEntry = open
        navigation.reset()
        render()
    }

    fun showApproval(task: PluginTaskIdentity) {
        if (state.bind(task)) handler.post { render() }
    }

    override fun bind(call: ExecutableToolCall): Boolean {
        val conversation = call.sessionId
        val turn = call.turnId
        if (conversation == null || turn == null) return true
        val accepted = state.bind(PluginTaskIdentity(conversation, turn))
        if (accepted) handler.post { render() }
        return accepted
    }

    override fun stopBoundTask(task: PluginTaskIdentity) {
        if (state.takeOver(task)) host.requestStop(task)
        handler.post { render() }
    }

    private val floatingConversationOpen: Boolean get() = host.floatingConversationOpen
    private val focusGate = Any()
    private var compactReads = 0
    private val navigation = OverlayConversationNavigation(android.os.SystemClock::uptimeMillis)

    override fun retainCompactForObservation(): AutoCloseable? =
        synchronized(focusGate) {
            if (floatingConversationOpen) return null
            compactReads++
            AutoCloseable { synchronized(focusGate) { compactReads-- } }
        }

    override fun executionAllowed(): Boolean = state.allowed()

    override fun ownsWindow(windowId: Int): Boolean = windows?.ownsWindow(windowId) == true

    @Suppress("TooGenericExceptionCaught") // Platform window failures must not terminate the tool service.
    private fun render() {
        handler.removeCallbacks(tick)
        // The suppression handler owns clear/commit/detach; a queued UI refresh must not cut it short.
        if (closed || state.suppressing()) return
        val owner =
            state.owner?.takeIf {
                backgroundSessionId == null || (backgroundEntry != null && it.conversationId == backgroundSessionId)
            }
        val snapshot = owner?.let(host::snapshot)
        try {
            val available =
                enabled() && !service.getSystemService(android.app.KeyguardManager::class.java).isDeviceLocked
            val source = if (available) surface() else null
            if (source == null) {
                backgroundEntry = null
                navigation.reset()
                if (floatingConversationOpen) host.dismissFloatingConversation()
            }
            updateWindows(source)
            renderControls(owner, snapshot)
        } catch (error: RuntimeException) {
            // The existing foreground notification remains available if Android refuses this UI.
            Log.w("MobileUseOverlay", "Presentation unavailable: ${error.javaClass.simpleName}")
            detach()
        }
        val hasEntry = backgroundEntry != null || navigation.resume != null
        if (hasEntry || floatingConversationOpen || snapshot?.active == true) {
            handler.postDelayed(tick, 500)
        }
    }

    private fun renderControls(
        owner: PluginTaskIdentity?,
        snapshot: com.hilex.extensions.plugin.PluginTaskSnapshot?,
    ) {
        displayed = null
        displayedEntry = null
        val entry = backgroundEntry ?: navigation.resume
        if (host.conversationVisible || floatingConversationOpen || physicalInputOccupied()) {
            detach()
        } else if (owner != null && state.visible(owner, snapshot)) {
            displayed = owner
            val stopping = !state.allowed() || snapshot?.state == TurnState.CANCELLING
            windows?.show(
                overlayLabel(stopping, snapshot),
                stopping,
                snapshot?.approvals.orEmpty(),
                openFailed = navigation.failed(owner),
            )
        } else if (entry != null && state.canResume()) {
            displayedEntry = entry
            windows?.show(
                R.string.mobile_overlay_view_chat,
                false,
                dismissResume = {
                    backgroundEntry = null
                    navigation.reset()
                    render()
                },
                openFailed = navigation.failed(entry),
            )
        } else {
            detach()
        }
    }

    private fun physicalInputOccupied() =
        com.hilex.extensions.mobileuse.automation.AutomationServiceController.physicalInput
            .isOccupied()

    private fun updateWindows(source: Context?) {
        val language = source?.let { locales() }
        if (source !== windowContext || language != windowLocales) {
            check(detach()) { "Overlay detach failed" }
            windows =
                source?.let {
                    MobileUseOverlayWindows(
                        it,
                        ::takeOver,
                        ::returnToConversation,
                        ::reviewApproval,
                        requireNotNull(language),
                    )
                }
            windowContext = source
            windowLocales = language
        }
    }

    private fun takeOver() {
        val owner = displayed ?: return
        if (state.takeOver(owner)) {
            host.requestStop(owner)
            render()
        }
    }

    private fun returnToConversation() {
        synchronized(focusGate) {
            if (compactReads > 0 || physicalInputOccupied()) return
            val owner = displayed
            val resume = displayedEntry
            if (owner != null && state.canNavigate(owner)) {
                host.openConversation(owner, navigation.begin(owner))
            } else if (resume != null && state.canResume()) {
                resume.open(navigation.begin(resume))
            }
        }
        render()
    }

    private fun reviewApproval(
        approvalId: String,
        approve: Boolean,
    ) {
        val owner = displayed?.takeIf { state.owner == it && state.allowed() } ?: return
        if (state.canReview(owner, host.snapshot(owner), approvalId)) {
            host.reviewApproval(owner, approvalId, approve)
            render()
        }
    }

    override fun hideForOperation(call: ExecutableToolCall): AutoCloseable? {
        check(Looper.myLooper() != Looper.getMainLooper()) { "Physical operations cannot block the UI thread" }
        val ticket = state.suppress()
        val point = call.overlayPressPoint()
        val timeout = if (floatingConversationOpen || point != null) ACTIVITY_REMOVAL_MILLIS else OVERLAY_REMOVAL_MILLIS
        val released = AtomicBoolean()
        val release =
            AutoCloseable {
                if (released.compareAndSet(false, true)) {
                    state.release(ticket)
                    handler.postDelayed({ render() }, RESTORE_DELAY_MILLIS)
                }
            }
        val hidden = CountDownLatch(1)
        val confirmed = AtomicBoolean()
        handler.post {
            if (!released.get() && !call.cancel.isCancelled() && Instant.now().isBefore(call.deadline)) {
                if (point == null) {
                    confirmRemoval(ticket, released, confirmed, hidden)
                } else {
                    if (floatingConversationOpen) host.yieldFloatingConversation()?.let(navigation::yielded)
                    confirmPointClear(point, released, confirmed, hidden)
                }
            } else {
                hidden.countDown()
            }
        }
        return try {
            val removed = awaitConfirmation(call, hidden, timeout) && confirmed.get()
            val active = !call.cancel.isCancelled() && Instant.now().isBefore(call.deadline)
            if (removed && active) {
                release
            } else {
                release.close()
                null
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            release.close()
            null
        }
    }

    private fun awaitConfirmation(
        call: ExecutableToolCall,
        hidden: CountDownLatch,
        timeoutMillis: Long,
    ): Boolean {
        // Captures require a compositor acknowledgement. Their caller's deadline bounds that wait.
        val end =
            if (call.capturesScreenPixels()) {
                Long.MAX_VALUE
            } else {
                android.os.SystemClock.elapsedRealtime() +
                    timeoutMillis
            }
        while (!call.cancel.isCancelled() && Instant.now().isBefore(call.deadline)) {
            val remaining = end - android.os.SystemClock.elapsedRealtime()
            if (remaining <= 0) break
            if (hidden.await(minOf(remaining, CANCEL_CHECK_MILLIS), TimeUnit.MILLISECONDS)) return true
        }
        return false
    }

    // Input does not consume compositor pixels. Do not publish this as a screenshot confirmation.
    private fun confirmPointClear(
        point: AutomationPoint,
        released: AtomicBoolean,
        confirmed: AtomicBoolean,
        hidden: CountDownLatch,
    ) {
        if (released.get()) return
        if (floatingConversationOpen) {
            handler.postDelayed({ confirmPointClear(point, released, confirmed, hidden) }, CANCEL_CHECK_MILLIS)
        } else {
            confirmed.set(detach() || windows?.outsideControls(point) == true)
            hidden.countDown()
        }
    }

    private fun confirmRemoval(
        ticket: Any,
        released: AtomicBoolean,
        confirmed: AtomicBoolean,
        hidden: CountDownLatch,
    ) {
        val panelWasOpen = floatingConversationOpen
        if (panelWasOpen) host.yieldFloatingConversation()?.let(navigation::yielded)
        if (!panelWasOpen && state.reuseHiddenConfirmation() && windows?.registered != true) {
            confirmed.set(true)
            hidden.countDown()
        } else if (!panelWasOpen && windows == null) {
            confirmed.set(state.confirmHidden(ticket))
            hidden.countDown()
        } else {
            val surface = windows
            val finish = {
                if (released.get() || !detach()) {
                    hidden.countDown()
                } else {
                    awaitDetachedFrames(ticket, released, confirmed, hidden)
                }
            }
            if (surface == null) finish() else surface.clearForOperation(finish)
        }
    }

    private fun awaitDetachedFrames(
        ticket: Any,
        released: AtomicBoolean,
        confirmed: AtomicBoolean,
        hidden: CountDownLatch,
    ) {
        if (released.get()) return
        val frames = Choreographer.getInstance()
        frames.postFrameCallback {
            if (floatingConversationOpen) {
                awaitDetachedFrames(ticket, released, confirmed, hidden)
            } else {
                frames.postFrameCallback {
                    val absent = !floatingConversationOpen && windows?.registered != true
                    confirmed.set(absent && state.confirmHidden(ticket))
                    hidden.countDown()
                }
            }
        }
    }

    override fun hide() {
        state.hide()
        handler.post { render() }
    }

    @Suppress("TooGenericExceptionCaught") // WindowManager failures must refuse the operation, not report hidden.
    private fun detach(): Boolean =
        try {
            windows?.remove()
            true
        } catch (error: RuntimeException) {
            Log.w("MobileUseOverlay", "Window removal unavailable: ${error.javaClass.simpleName}")
            false
        }

    override fun refreshSurface() {
        handler.post { render() }
    }

    override fun close() {
        state.close()
        val removed = CountDownLatch(1)
        val error =
            java.util.concurrent.atomic
                .AtomicReference<RuntimeException?>()
        val remove =
            Runnable {
                closed = true
                navigation.reset()
                host.dismissFloatingConversation()
                handler.removeCallbacks(tick)
                if (!detach()) error.set(IllegalStateException("MOBILE_USE_WINDOW_CLEANUP_FAILED"))
                removed.countDown()
            }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            remove.run()
        } else {
            check(handler.post(remove)) { "MOBILE_USE_WINDOW_CLEANUP_REJECTED" }
            try {
                // Unregistration may already be destroying the renderer and removing windows on the main thread.
                check(removed.await(5, TimeUnit.SECONDS)) { "MOBILE_USE_WINDOW_CLEANUP_TIMED_OUT" }
            } catch (interrupted: InterruptedException) {
                Thread.currentThread().interrupt()
                throw IllegalStateException("MOBILE_USE_WINDOW_CLEANUP_INTERRUPTED", interrupted)
            }
        }
        error.get()?.let { throw it }
    }
}

// Removing the two service Views is synchronous. Finishing an Activity also waits for the
// system's task transition, onDestroy, decor detachment and the post-removal frame fence.
private const val OVERLAY_REMOVAL_MILLIS = 500L
private const val ACTIVITY_REMOVAL_MILLIS = 3000L
private const val CANCEL_CHECK_MILLIS = 50L
private const val RESTORE_DELAY_MILLIS = 150L

private fun ExecutableToolCall.capturesScreenPixels(): Boolean =
    toolName == AutomationDeviceTools.CAPTURE_SERIES ||
        (toolName == AutomationDeviceTools.SCREEN && args["view"] == JsonPrimitive("image"))

internal fun ExecutableToolCall.overlayPressPoint(): AutomationPoint? {
    if (toolName !in setOf(AutomationTools.CLICK, AutomationTools.LONG_PRESS)) return null
    val target = args["target"] as? JsonObject
    val point = target?.takeIf { it.keys == setOf("point") }?.get("point") as? JsonObject
    val x = ToolJsonNumbers.intOrNull(point?.get("x"))
    val y = ToolJsonNumbers.intOrNull(point?.get("y"))
    return if (x != null && y != null) AutomationPoint(x.toFloat(), y.toFloat()) else null
}

private fun overlayLabel(
    stopping: Boolean,
    snapshot: com.hilex.extensions.plugin.PluginTaskSnapshot?,
): Int =
    when {
        stopping -> R.string.mobile_overlay_stopping
        snapshot?.awaitingApproval == true -> R.string.mobile_overlay_approval
        snapshot?.awaitingDataDisclosure == true -> R.string.mobile_overlay_image_confirmation
        snapshot?.state in setOf(TurnState.WAITING_MODEL, TurnState.RECEIVING_MODEL) -> R.string.mobile_overlay_thinking
        else -> R.string.mobile_overlay_working
    }

/** A retained return action is consumed by a presented panel, never merely by a click. Main thread only. */
internal class OverlayConversationNavigation(
    private val now: () -> Long,
) {
    var resume: PluginConversationReturn? = null
        private set
    private var attempt: Any? = null
    private var failedEntry: Any? = null
    private var failureUntil = 0L

    fun yielded(action: PluginConversationReturn) {
        reset()
        resume = action
    }

    fun reset() {
        attempt = null
        failedEntry = null
        resume = null
    }

    fun failed(entry: Any?) = entry != null && failedEntry == entry && now() < failureUntil

    fun begin(entry: Any): (PluginConversationLaunchResult) -> Unit {
        val ticket = Any()
        attempt = ticket
        failedEntry = null
        return { result ->
            if (attempt === ticket) {
                attempt = null
                when (result) {
                    PluginConversationLaunchResult.OPENED -> {
                        reset()
                    }

                    PluginConversationLaunchResult.WITHDRAWN -> {
                        Unit
                    }

                    PluginConversationLaunchResult.FAILED -> {
                        failedEntry = entry
                        failureUntil = now() + 3000L
                    }
                }
            }
        }
    }
}
