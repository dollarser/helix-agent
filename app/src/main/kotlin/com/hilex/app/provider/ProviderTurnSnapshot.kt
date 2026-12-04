package com.hilex.app.provider

import com.hilex.core.model.ProviderAuth
import com.hilex.core.model.ProviderHeaders
import com.hilex.provider.api.ProviderCapabilities
import com.hilex.provider.api.ProviderConfig
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Canonical Turn-bound provider facts shared by admission, steering revalidation and review resume. */
internal object ProviderTurnSnapshot {
    suspend fun capture(
        service: ProviderService,
        providerId: String,
        modelId: String?,
    ): String = encode(service.storedConfig(providerId), modelId)

    fun encode(
        config: ProviderConfig,
        modelId: String?,
    ): String {
        val target = modelId ?: config.model
        require(target.isNotBlank()) { "Select a model before binding a turn" }
        val capabilities =
            runCatching {
                val caps =
                    if (BuiltInModel.owns(config.id)) {
                        BuiltInModel.capabilitiesFor(target)
                    } else {
                        ProviderCapabilities.parse(config.capabilitySnapshot)
                    }
                Json.parseToJsonElement(ProviderCapabilities.toJsonString(caps))
            }.getOrNull()
        return kotlinx.serialization.json
            .buildJsonObject {
                put("displayName", JsonPrimitive(config.displayName))
                put("transportIdentity", JsonPrimitive(config.transport.cacheKey))
                put("bindingHash", JsonPrimitive(bindingHash(config)))
                put("model", JsonPrimitive(target))
                if (BuiltInModel.owns(config.id)) put("providerId", JsonPrimitive(config.id))
                capabilities?.let { put("capabilities", it) }
            }.toString()
    }

    fun requireTarget(
        snapshot: String,
        config: ProviderConfig,
    ) {
        if (!matchesTarget(snapshot, config)) {
            throw com.hilex.core.agent
                .ProviderBindingChangedException()
        }
    }

    private fun matchesTarget(
        snapshot: String,
        config: ProviderConfig,
    ): Boolean {
        val fields =
            try {
                Json.parseToJsonElement(snapshot) as? JsonObject
            } catch (_: IllegalArgumentException) {
                null
            } ?: return false

        fun matches(
            key: String,
            expected: String,
        ) = fields[key] == JsonPrimitive(expected)
        return matches("transportIdentity", config.transport.cacheKey) && matches("model", config.model) &&
            matches("bindingHash", bindingHash(config))
    }

    // Includes the credential reference only. Rotation creates a fresh alias; never read credential bytes.
    private fun bindingHash(config: ProviderConfig): String {
        val auth =
            when (val binding = config.auth) {
                ProviderAuth.ManagedAccount -> "managed"
                ProviderAuth.None -> "none"
                is ProviderAuth.Secret -> "secret:${binding.alias.value}"
            }
        val fields = listOf(config.id, config.provisioning.name, auth, ProviderHeaders.toStorageString(config.headers))
        return analysisHash(JsonArray(fields.map { JsonPrimitive(it) }).toString())
    }
}
