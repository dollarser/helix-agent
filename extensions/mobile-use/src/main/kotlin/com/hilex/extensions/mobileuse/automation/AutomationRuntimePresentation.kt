package com.hilex.extensions.mobileuse.automation

import com.hilex.tools.framework.ExecutableToolCall

/** Optional plugin-owned native presentation. The automation executor owns no overlay UI. */
interface AutomationRuntimePresentation {
    fun bind(call: ExecutableToolCall): Boolean

    fun stopBoundTask(task: com.hilex.extensions.plugin.PluginTaskIdentity)

    /** Prevent the compact controls from opening a focused chat midway through a physical-display read. */
    fun retainCompactForObservation(): AutoCloseable? = AutoCloseable {}

    fun executionAllowed(): Boolean

    fun ownsWindow(windowId: Int): Boolean

    /** Off-main, bounded wait until overlays are absent from rendering/input; null fails closed. */
    fun hideForOperation(call: ExecutableToolCall): AutoCloseable?

    fun hide()

    fun refreshSurface() {}

    fun close()
}

object AutomationRuntimePresentationFactory {
    private val usage =
        ThreadLocal<
            com.hilex.extensions.plugin.NativeResource.Lease<AutomationRuntimePresentation>?,
        >()
    private val current =
        java.util.concurrent.atomic.AtomicReference<
            com.hilex.extensions.plugin.NativeResource<AutomationRuntimePresentation>?,
        >(null)

    fun presentation(): AutomationRuntimePresentation? =
        usage.get()?.value ?: current.get()?.let {
            if (it.state == com.hilex.extensions.plugin.NativeResource.State.ACTIVE) it.value else null
        }

    fun borrow(): com.hilex.extensions.plugin.NativeResource.Lease<AutomationRuntimePresentation>? =
        usage.get()?.retain() ?: current.get()?.borrow()

    internal fun <T> withUsage(
        reference: com.hilex.extensions.plugin.NativeResource.Lease<AutomationRuntimePresentation>,
        block: () -> T,
    ): T {
        val previous = usage.get()
        usage.set(reference)
        return try {
            block()
        } finally {
            if (previous == null) usage.remove() else usage.set(previous)
        }
    }

    @Suppress("TooGenericExceptionCaught") // Preserve the first failure and every cleanup failure, then rethrow.
    fun register(resource: com.hilex.extensions.plugin.NativeResource<AutomationRuntimePresentation>): AutoCloseable {
        check(current.compareAndSet(null, resource)) { "MOBILE_USE_PRESENTATION_ALREADY_REGISTERED" }
        return AutoCloseable {
            current.compareAndSet(resource, null)
            try {
                resource.value.hide()
            } catch (failure: Throwable) {
                try {
                    resource.close()
                } catch (cleanup: Throwable) {
                    if (cleanup !== failure) failure.addSuppressed(cleanup)
                }
                throw failure
            }
            resource.close()
        }
    }
}
