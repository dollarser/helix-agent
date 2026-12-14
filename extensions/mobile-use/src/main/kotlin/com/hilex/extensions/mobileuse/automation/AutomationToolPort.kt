package com.hilex.extensions.mobileuse.automation

import com.hilex.tools.framework.ExecutableToolCall

interface AutomationToolPort : AutomationPrivilegedClickPort {
    fun usesBackgroundDisplay(): Boolean = false

    fun accessibilityOnly(): AutomationToolPort = this

    fun forCall(call: ExecutableToolCall): AutomationToolPort = this

    fun snapshot(): AutomationSnapshotResult

    fun nodeAction(request: AutomationNodeActionRequest): AutomationActionResult

    fun typeText(text: String): AutomationActionResult =
        AutomationActionResult(AutomationActionStatus.TEXT_INPUT_UNAVAILABLE)

    fun globalAction(action: AutomationGlobalAction): AutomationActionResult
}

interface AutomationPrivilegedClickPort {
    fun preferredClickBackend(): AutomationClickBackend = AutomationClickBackend.ACCESSIBILITY

    fun rootClick(selector: AutomationPrivilegedSelector): AutomationActionResult =
        AutomationActionResult(AutomationActionStatus.ROOT_UNAVAILABLE)

    fun shizukuClick(selector: AutomationPrivilegedSelector): AutomationActionResult =
        AutomationActionResult(AutomationActionStatus.SHIZUKU_UNAVAILABLE)

    fun adbClick(selector: AutomationPrivilegedSelector): AutomationActionResult =
        AutomationActionResult(AutomationActionStatus.ACTION_NOT_DISPATCHED)
}

@Suppress("TooManyFunctions") // One original-call adapter implements the closed automation port.
class PermissionCenterAutomationToolPort(
    private val center: AutomationPermissionCenter,
    private val originalCall: ExecutableToolCall? = null,
    private val forceAccessibility: Boolean = false,
) : AutomationToolPort {
    override fun usesBackgroundDisplay(): Boolean = center.backgroundSelected()

    override fun accessibilityOnly(): AutomationToolPort =
        PermissionCenterAutomationToolPort(center, originalCall, true)

    override fun preferredClickBackend(): AutomationClickBackend = center.preferredClickBackend()

    override fun rootClick(selector: AutomationPrivilegedSelector): AutomationActionResult =
        originalCall?.let { center.rootClick(it, selector) }
            ?: AutomationActionResult(AutomationActionStatus.NO_ACTIVE_SESSION)

    override fun shizukuClick(selector: AutomationPrivilegedSelector): AutomationActionResult =
        originalCall?.let { center.shizukuClick(it, selector) }
            ?: AutomationActionResult(AutomationActionStatus.NO_ACTIVE_SESSION)

    override fun adbClick(selector: AutomationPrivilegedSelector): AutomationActionResult =
        originalCall?.let { center.adbClick(it, selector) }
            ?: AutomationActionResult(AutomationActionStatus.NO_ACTIVE_SESSION)

    override fun forCall(call: ExecutableToolCall): AutomationToolPort =
        PermissionCenterAutomationToolPort(center, call, forceAccessibility)

    private fun <T> bound(block: () -> T): T? = originalCall?.let { center.withConversation(it, block) }

    override fun snapshot() =
        (
            if (forceAccessibility && !center.backgroundSelected()) {
                originalCall?.let { call -> bound { center.snapshotForCall(call) } }
            } else {
                originalCall?.let(center::semanticSnapshot)
            }
        )
            ?: AutomationSnapshotResult(AutomationSnapshotStatus.NO_ACTIVE_SESSION)

    override fun nodeAction(request: AutomationNodeActionRequest) =
        originalCall?.let { center.semanticAction(it, request) }
            ?: AutomationActionResult(AutomationActionStatus.NO_ACTIVE_SESSION)

    override fun typeText(text: String): AutomationActionResult {
        val call = originalCall ?: return AutomationActionResult(AutomationActionStatus.NO_ACTIVE_SESSION)
        return if (center.backgroundSelected()) {
            AutomationActionResult(AutomationActionStatus.TEXT_INPUT_UNAVAILABLE)
        } else {
            bound {
                AutomationServiceController.typeText(text) { session ->
                    center.accessibilityActionCurrent(call, session)
                }
            } ?: AutomationActionResult(AutomationActionStatus.NO_ACTIVE_SESSION)
        }
    }

    override fun globalAction(action: AutomationGlobalAction) =
        originalCall?.let { center.globalAction(it, action) }
            ?: AutomationActionResult(AutomationActionStatus.NO_ACTIVE_SESSION)
}
