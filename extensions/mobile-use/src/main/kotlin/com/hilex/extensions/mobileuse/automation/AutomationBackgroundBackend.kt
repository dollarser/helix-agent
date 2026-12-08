package com.hilex.extensions.mobileuse.automation

/** An explicit background route never falls back to another backend or the main display. */
internal class AutomationBackgroundBackend(
    private val shell: AutomationPrivilegedBackend?,
    private val route: AutomationBackgroundRoute,
) : AutomationPrivilegedBackend {
    override fun state(): AutomationBackendState =
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            shell?.state() ?: AutomationBackendState.UNAVAILABLE
        } else {
            AutomationBackendState.UNAVAILABLE
        }

    override val deviceOperations get() =
        if (android.os.Build.VERSION.SDK_INT >= 31) AutomationDeviceOperation.entries.toSet() else emptySet()

    @get:androidx.annotation.ChecksSdkIntAtLeast(api = 31)
    override val supportsScopedCapture get() = android.os.Build.VERSION.SDK_INT >= 31

    override fun supportsGlobalAction(action: AutomationGlobalAction) = action == AutomationGlobalAction.BACK

    override fun device(
        request: AutomationDeviceRequest,
        allowed: () -> Boolean,
    ): AutomationDeviceReply {
        preflightRefusal()?.let { return AutomationDeviceReply(it.name, action = AutomationActionResult(it)) }
        return requireNotNull(shell).device(request.copy(background = route), allowed)
    }

    fun preflightRefusal(): AutomationActionStatus? {
        val refusal =
            when {
                android.os.Build.VERSION.SDK_INT < 31 -> AutomationActionStatus.BACKGROUND_ANDROID_UNSUPPORTED
                shell?.state() != AutomationBackendState.READY -> AutomationActionStatus.BACKGROUND_BACKEND_UNAVAILABLE
                else -> null
            }
        if (refusal != null) {
            (route.owner as? com.hilex.extensions.mobileuse.automation.backend.ShizukuExecutionGuard)
                ?.displayRefused(refusal.name)
        }
        return refusal
    }

    override fun click(
        selector: AutomationPrivilegedSelector,
        allowed: (Int, Int, Int) -> Boolean,
        mayFinish: () -> Boolean,
    ) = AutomationActionResult(AutomationActionStatus.ACTION_NOT_DISPATCHED)
}
