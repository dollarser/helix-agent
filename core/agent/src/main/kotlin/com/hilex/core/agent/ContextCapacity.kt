package com.hilex.core.agent

import com.hilex.core.model.ModelRequest

/** Shared by task and summary admission; inputs remain estimates, not exact provider tokenization. */
object ContextCapacity {
    /** Shared read-only first stage; neither estimates nor a repair check authorize sending. */
    fun projectRequest(
        request: TurnContextRequest,
        settings: com.hilex.provider.api.ProviderContextSettings,
        inputScale: Double = 1.0,
    ): TurnContextRequest =
        ContextCompiler.projectContent(
            request.copy(maxOutputTokens = minOf(request.maxOutputTokens, settings.window / 4)),
            settings,
            inputScale,
        )

    fun requestFailure(
        projected: TurnContextRequest,
        input: Long,
        window: Long,
    ): String? =
        failure(
            projected.messages.size,
            input,
            projected.maxOutputTokens,
            com.hilex.provider.api.ProviderCapabilities.MAX_CONTEXT_BOUND,
            window,
        )

    internal fun inputTrigger(settings: com.hilex.provider.api.ProviderContextSettings): Long =
        settings.window * settings.triggerPercent / 100

    /** Pressure signal; the first automatic attempt must also pass the compaction feasibility check. */
    fun shouldCompact(
        request: TurnContextRequest,
        settings: com.hilex.provider.api.ProviderContextSettings,
        inputLimit: Long,
        input: Long,
    ): Boolean =
        settings.autoCompact && (
            input >= inputTrigger(settings) || request.messages.size >= ModelRequest.MAX_MESSAGES - 16 ||
                failure(request.messages.size, input, request.maxOutputTokens, inputLimit, settings.window) != null
        )

    fun forSummary(
        request: ModelRequest,
        observedInput: Long,
        observedEstimate: Long,
        window: Long,
    ): String? {
        val estimate = ModelInputEstimate.of(request).total
        val ratio = if (observedEstimate > 0) maxOf(1.0, observedInput.toDouble() / observedEstimate) else 1.0
        return failure(
            request.messages.size,
            (estimate * ratio).toLong(),
            requireNotNull(request.maxOutputTokens),
            com.hilex.provider.api.ProviderCapabilities.MAX_CONTEXT_BOUND,
            window,
        )
    }

    fun failure(
        messages: Int,
        input: Long,
        output: Long,
        inputLimit: Long,
        window: Long,
    ): String? =
        when {
            messages > ModelRequest.MAX_MESSAGES -> "CONTEXT_MESSAGE_LIMIT"
            input > inputLimit -> "INPUT_TOKEN_LIMIT"
            output > window || input > window - output -> "CONTEXT_WINDOW_LIMIT"
            else -> null
        }
}
