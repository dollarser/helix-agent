package com.hilex.app.runtimebridge

import com.helix.tools.framework.ExecutableToolCall
import com.helix.tools.framework.HostToolBridgeProvider
import com.helix.tools.framework.ToolExecutor
import com.helix.tools.framework.ToolExecutorResult

/** The original call passed Dispatcher. The host supplies delegation only for its current grant. */
internal class ScriptToolBridgeExecutor(
    private val delegate: ToolExecutor,
    private val provider: HostToolBridgeProvider,
) : ToolExecutor {
    override val supportsCooperativeCancellation get() = delegate.supportsCooperativeCancellation

    override fun execute(call: ExecutableToolCall): ToolExecutorResult {
        val lease = provider.open(call) ?: return delegate.execute(call.copy(hostToolBridge = null))
        return try {
            val guarded =
                call.copy(
                    hostToolBridge = lease,
                    cancel =
                        object : com.helix.core.model.CancelSignal {
                            override fun isCancelled() = call.cancel.isCancelled() || lease.reviewRequired
                        },
                )
            reviewUnresolvedScript(delegate.execute(guarded), lease.unresolvedCallIds)
        } finally {
            lease.close()
        }
    }
}
