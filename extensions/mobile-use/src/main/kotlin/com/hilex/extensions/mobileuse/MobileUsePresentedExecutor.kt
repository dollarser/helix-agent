package com.hilex.extensions.mobileuse

import com.hilex.core.model.CancelSignal
import com.hilex.extensions.mobileuse.automation.AutomationRuntimePresentation
import com.hilex.extensions.mobileuse.automation.AutomationRuntimePresentationFactory
import com.hilex.extensions.mobileuse.automation.AutomationServiceController
import com.hilex.extensions.mobileuse.automation.WaitCancelSource
import com.hilex.extensions.plugin.NativeResource
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolExecutor
import com.hilex.tools.framework.ToolExecutorResult
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Presentation follows authorized calls on every backend, never grants scope or owns execution facts. */
internal class MobileUsePresentedExecutor(
    private val delegate: ToolExecutor,
    private val borrowPresentation: () -> NativeResource.Lease<AutomationRuntimePresentation>?,
    private val retainOverlay: (ExecutableToolCall) -> Boolean = { false },
    private val backgroundDisplay: () -> Boolean = { false },
    private val admissionError: (ExecutableToolCall) -> String?,
) : ToolExecutor {
    override val deadlineEffects get() = delegate.deadlineEffects

    override fun execute(call: ExecutableToolCall): ToolExecutorResult =
        AutomationServiceController.withPhysicalOperation {
            preExecutionOutcome(call)?.let { return@withPhysicalOperation it }
            val reference =
                borrowPresentation()
                    ?: return@withPhysicalOperation refused("MOBILE_USE_PRESENTATION_UNAVAILABLE")
            reference.use { executePresented(call, it) }
        }

    @Suppress("ReturnCount") // Binding refusal and missing suppression are distinct pre-execution failures.
    private fun executePresented(
        call: ExecutableToolCall,
        reference: NativeResource.Lease<AutomationRuntimePresentation>,
    ): ToolExecutorResult {
        val presentation = reference.value
        if (!presentation.bind(call)) {
            return refused("MOBILE_USE_TASK_UNAVAILABLE: Open the conversation to check whether the task stopped.")
        }
        val guarded =
            call.copy(
                cancel =
                    PresentationCancelSignal {
                        when {
                            call.cancel.isCancelled() -> WaitCancelSource.CANCEL_SIGNAL
                            !reference.accepting -> WaitCancelSource.PRESENTATION_LEASE_RETIRED
                            !presentation.executionAllowed() -> WaitCancelSource.PRESENTATION_EXECUTION_NOT_ALLOWED
                            else -> null
                        }
                    },
            )
        if (backgroundDisplay()) return executeBound(guarded, reference)
        if (retainOverlay(guarded)) {
            presentation.retainCompactForObservation()?.use { return executeBound(guarded, reference) }
        }
        val hidden =
            presentation.hideForOperation(guarded)
                ?: return preExecutionOutcome(guarded) ?: refused(
                    "OVERLAY_HIDE_NOT_CONFIRMED: Helix could not confirm overlay removal. " +
                        "No action was dispatched. Retry only after observable recovery; " +
                        "do not repeat unchanged requests or bypass overlay hiding.",
                )
        return hidden.use { executeBound(guarded, reference) }
    }

    private fun executeBound(
        call: ExecutableToolCall,
        reference: NativeResource.Lease<AutomationRuntimePresentation>,
    ): ToolExecutorResult =
        preExecutionOutcome(call)
            ?: AutomationRuntimePresentationFactory.withUsage(reference) { delegate.execute(call) }

    private fun preExecutionOutcome(call: ExecutableToolCall): ToolExecutorResult? =
        AutomationTermination.beforeDispatch(call, deadlineEffects) ?: admissionError(call)?.let(::refused)

    private fun refused(detail: String) = ToolExecutorResult.Failed(detail, sideEffectFree = true)
}

/** Only known semantic reads may retain controls. Unknown views and image captures must hide them. */
internal fun retainsMobileUseOverlay(
    toolName: String,
    args: JsonObject,
): Boolean =
    if (toolName == "mobile_screen") {
        args["view"] in setOf(null, JsonPrimitive("tree"), JsonPrimitive("summary"))
    } else {
        toolName in setOf("mobile_find", "mobile_wait", "mobile_apps")
    }

private fun interface PresentationCancelSignal : CancelSignal {
    fun observedSource(): WaitCancelSource?

    override fun isCancelled() = observedSource() != null
}

internal fun CancelSignal.observedWaitSource(): WaitCancelSource? =
    if (this is PresentationCancelSignal) observedSource() else WaitCancelSource.CANCEL_SIGNAL.takeIf { isCancelled() }
