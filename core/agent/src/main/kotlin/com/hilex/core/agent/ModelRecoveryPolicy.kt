package com.hilex.core.agent

import com.hilex.core.model.ModelFailureDiagnostic

/** Recovery budget applies to one inference step across all its ModelCall identities. */
object ModelRecoveryPolicy {
    const val MAX_RETRIES = 5

    /** The account check ran locally before a managed generation or external tool could start. */
    fun beforeAccountDispatch(stream: ModelStreamState): Boolean =
        stream.failureDiagnostic?.let {
            it.stage == ModelFailureDiagnostic.Stage.CONFIGURATION &&
                it.reason == ModelFailureDiagnostic.Reason.ACCOUNT_STATE_UNAVAILABLE
        } == true

    enum class Reason {
        RETRY_PLANNED,
        PROVIDER_RETRY_DISABLED,
        REQUEST_EXCLUDED,
        NOT_RETRYABLE,
        TERMINAL_STREAM,
        TOOL_FRAGMENTS,
        PARTIAL_OUTPUT_INELIGIBLE,
        PARTIAL_REPLACEMENT_PLANNED,
        RETRY_LIMIT_REACHED,
    }

    private fun partialTextInterrupted(stream: ModelStreamState): Boolean {
        val evidence = stream.failureDiagnostic
        if (evidence?.stage != ModelFailureDiagnostic.Stage.STREAM || stream.hasReasoning ||
            stream.text.isEmpty()
        ) {
            return false
        }
        return when (evidence.reason) {
            ModelFailureDiagnostic.Reason.MISSING_TERMINAL -> stream.terminal(false).errorCode == "PROTOCOL"
            ModelFailureDiagnostic.Reason.TIMEOUT -> stream.terminal(false).errorCode == "TIMEOUT"
            else -> false
        }
    }

    internal fun streamBarrier(stream: ModelStreamState): Reason? =
        when {
            stream.hasToolCallFragments -> Reason.TOOL_FRAGMENTS
            stream.completed || stream.terminal(false).errorCode == ModelStreamState.REFUSAL -> Reason.TERMINAL_STREAM
            !stream.retryableError -> Reason.NOT_RETRYABLE
            stream.receiving && !partialTextInterrupted(stream) -> Reason.PARTIAL_OUTPUT_INELIGIBLE
            else -> null
        }

    class Decision internal constructor(
        val reason: Reason,
        val retries: Int,
        val providerAllowsRetry: Boolean,
        val pureInference: Boolean,
        val delayMillis: Long? = null,
    )

    fun decide(
        providerAllowsRetry: Boolean,
        retries: Int,
        stream: ModelStreamState,
        requestEligible: Boolean = true,
        jitter: Double = kotlin.random.Random.nextDouble(),
    ): Decision {
        require(jitter in 0.0..1.0 && retries >= 0)
        val barrier = streamBarrier(stream)
        val reason =
            when {
                !providerAllowsRetry -> Reason.PROVIDER_RETRY_DISABLED
                !requestEligible -> Reason.REQUEST_EXCLUDED
                barrier != null -> barrier
                retries >= MAX_RETRIES -> Reason.RETRY_LIMIT_REACHED
                stream.receiving -> Reason.PARTIAL_REPLACEMENT_PLANNED
                else -> Reason.RETRY_PLANNED
            }
        val delay =
            if (reason == Reason.RETRY_PLANNED || reason == Reason.PARTIAL_REPLACEMENT_PLANNED) {
                val backoff = ((1_000L shl retries) * (0.8 + jitter * 0.4)).toLong()
                maxOf(backoff, stream.failureDiagnostic?.retryAfterMillis ?: 0)
            } else {
                null
            }
        return Decision(
            reason,
            retries,
            providerAllowsRetry,
            pureInference =
                providerAllowsRetry && requestEligible && !stream.hasToolCallFragments &&
                    !beforeAccountDispatch(
                        stream,
                    ),
            delayMillis = delay,
        )
    }

    fun retryDelayMillis(
        directInference: Boolean,
        retries: Int,
        stream: ModelStreamState,
        jitter: Double = kotlin.random.Random.nextDouble(),
    ): Long? = decide(directInference, retries, stream, jitter = jitter).delayMillis
}
