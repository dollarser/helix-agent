package com.hilex.app.terminal

import com.hilex.tools.framework.ExecutionOwnership

/** Pre-submit failures can release their own reservation; a started or uncertain IPC cannot. */
internal class TerminalStartTransaction(
    private val ownership: ExecutionOwnership,
    private val binding: ExecutionOwnership.Store,
) {
    fun <T> launch(
        callId: String,
        owner: ExecutionOwnership.Owner,
        submit: (() -> Unit) -> T,
        refused: (T) -> Boolean,
        refusalDetail: (T) -> String = { "Manual terminal was not started; check Runtime readiness" },
    ): T {
        val permit = checkNotNull(ownership.acquire(callId)) { "Execution capacity exhausted" }
        try {
            return reserved(callId, owner, submit, refused, refusalDetail)
        } finally {
            permit.close()
        }
    }

    @Suppress("TooGenericExceptionCaught") // Cleanup failure must be attached to the original failure.
    private fun rollbackUnsubmitted(
        callId: String,
        owner: ExecutionOwnership.Owner,
        failure: Throwable,
    ) {
        try {
            // CAS may persist then throw: inspect exact identity before safe pre-submit cleanup.
            if (ownership.isRetained(owner)) {
                check(ownership.releaseUnsubmittedForCall(callId, owner))
            }
            if (binding.read() == owner) check(binding.compareAndSet(owner, null))
        } catch (cleanup: Throwable) {
            failure.addSuppressed(cleanup)
        }
    }

    // Preserve failures and cleanup causes; never report a failed start as success.
    @Suppress("TooGenericExceptionCaught")
    private fun <T> reserved(
        callId: String,
        owner: ExecutionOwnership.Owner,
        submit: (() -> Unit) -> T,
        refused: (T) -> Boolean,
        refusalDetail: (T) -> String,
    ): T {
        var submitted = false
        try {
            // A damaged shared registry cannot accept a new owner; do not leave a phantom window for it.
            check(ownership.retainForCall(callId, owner)) { "Terminal identity registration refused" }
            check(binding.compareAndSet(null, owner)) { "Terminal binding changed" }
            val result = submit { submitted = true }
            check(submitted) { "Terminal submission boundary was not recorded" }
            if (refused(result)) {
                submitted = false // A definitive refusal, not a timeout or missing reply.
                error(refusalDetail(result))
            }
            return result
        } catch (failure: Throwable) {
            if (!submitted) rollbackUnsubmitted(callId, owner, failure)
            throw failure
        }
    }
}
