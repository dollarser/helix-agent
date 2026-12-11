package com.hilex.app.eval

import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.HelixApplication
import com.hilex.app.provider.BuiltInModel

/** Host-selected port on the dedicated emulator host, never a model-selected endpoint. */
internal fun evaluationProviderPort(): Int {
    val value = InstrumentationRegistry.getArguments().getString("helix.eval.providerPort")
    val port = requireNotNull(value) { "The protocol adapter suite requires an explicit host port" }.toInt()
    require(port in 1024..65535)
    return port
}

/** Resolve the installed account binding once before the fixed cases run. */
internal suspend fun fixedBuiltInProvider(
    app: HelixApplication,
    model: String,
): String {
    val providerId = builtInEvaluationProvider()
    check(model == BuiltInModel.MODEL_ID) { "The requested model differs from the catalog-verified model" }
    val observed =
        app
            .awaitAppContainer()
            .storage.providerConfigs
            .resolve(providerId)
    check(observed.model == model) { "The installed model binding changed after discovery" }
    return providerId
}

// The built-in adapter selects its wire protocol per request. Suite receipts only observe the binding.
internal const val FIXED_BUILT_IN_PROTOCOL = "UNAVAILABLE"

internal fun List<String>.selectedEvaluationRows(): List<String> {
    val selected = evaluationCaseId() ?: return this
    return listOf(single { it.substringBefore('\t') == selected })
}

internal fun evaluationCaseId(): String? =
    InstrumentationRegistry.getArguments().getString("helix.eval.caseId")?.also {
        require(it.matches(Regex("[a-z]+-[0-9]{3}"))) { "invalid evaluation case id" }
    }
