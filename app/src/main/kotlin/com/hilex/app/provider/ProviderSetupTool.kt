package com.hilex.app.provider

import com.hilex.app.tool.DevicePageTool
import com.hilex.core.model.NormalizedEndpoint
import com.hilex.core.model.ProviderProtocol
import com.hilex.core.model.ToolName
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolDiscoveryHints
import com.hilex.tools.framework.ToolExecutor
import com.hilex.tools.framework.ToolExecutorResult
import com.hilex.tools.framework.ToolRegistry
import com.hilex.tools.framework.withModelInputShape
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant
import java.util.UUID

internal sealed interface ProviderSetup {
    data class Custom(
        val protocol: ProviderProtocol?,
        val name: String?,
        val endpoint: String?,
        val model: String?,
    ) : ProviderSetup

    data class Subscription(
        val providerId: String,
    ) : ProviderSetup
}

internal object ProviderSetupTool {
    const val NAME = "provider_setup"
    private val customKeys = setOf("kind", "protocol", "name", "endpoint", "model")
    private val credential =
        Regex(
            "(?i)(?<![a-z0-9])(?:sk-[a-z0-9_-]{8,}|gh[pousr]_[a-z0-9]+|github_pat_|" +
                "AIza[a-z0-9_-]{20,}|eyJ[a-z0-9_-]+\\.|bearer\\s+\\S+)",
        )

    private fun text(max: Int) =
        buildJsonObject {
            put("type", "string")
            put("maxLength", max)
        }

    private fun choices(values: List<String>) =
        buildJsonObject {
            put("type", "string")
            put("enum", JsonArray(values.map(::JsonPrimitive)))
            put("description", "Allowed values: ${values.joinToString()}.")
        }

    fun descriptor(subscriptionIds: List<String> = SubscriptionProviderModule.providerIds) =
        DevicePageTool
            .descriptor()
            .copy(
                name = ToolName(NAME),
                description =
                    "Open the native custom provider editor or a supported subscription login entry. " +
                        "Use only public configuration. Never request or pass keys, tokens, passwords, " +
                        "credential-bearing URLs or headers. The user enters credentials privately and chooses Save " +
                        "or Login. navigation-requested does not prove save, login or connection.",
                inputSchema =
                    buildJsonObject {
                        put("type", "object")
                        put(
                            "properties",
                            buildJsonObject {
                                val kinds =
                                    if (subscriptionIds.isEmpty()) {
                                        listOf(
                                            "custom",
                                        )
                                    } else {
                                        listOf("custom", "subscription")
                                    }
                                put("kind", choices(kinds))
                                put("protocol", choices(ProviderProtocol.entries.map { it.name }))
                                put("name", text(128))
                                put("endpoint", text(4096))
                                put("model", text(256))
                                if (subscriptionIds.isNotEmpty()) put("subscription", choices(subscriptionIds))
                            },
                        )
                        put("required", JsonArray(listOf(JsonPrimitive("kind"))))
                        put("additionalProperties", false)
                    },
                outputSchema =
                    buildJsonObject {
                        put("type", "object")
                        put("properties", buildJsonObject { put("status", choices(listOf("navigation-requested"))) })
                        put("required", JsonArray(listOf(JsonPrimitive("status"))))
                        put("additionalProperties", false)
                    },
                discovery =
                    ToolDiscoveryHints(
                        category = "settings",
                        keywords =
                            setOf("provider", "subscription login") +
                                subscriptionIds.map { it.removePrefix("subscription-") },
                    ),
            ).withModelInputShape(fieldDescriptions = true)

    fun parse(
        args: JsonObject,
        subscriptionIds: List<String>,
    ): ProviderSetup? {
        val fields =
            args.mapValues { (_, value) ->
                (value as? JsonPrimitive)?.takeIf { it.isString }?.content
                    ?: return null
            }
        return when (fields["kind"]) {
            "subscription" -> {
                fields["subscription"]
                    ?.takeIf {
                        fields.size == 2 && it in subscriptionIds
                    }?.let(ProviderSetup::Subscription)
            }

            "custom" -> {
                parseCustom(fields)
            }

            else -> {
                null
            }
        }
    }

    @Suppress("ReturnCount") // Reject malformed or credential-bearing input without echoing values.
    private fun parseCustom(fields: Map<String, String>): ProviderSetup.Custom? {
        if (!customKeys.containsAll(fields.keys) || fields.values.any(credential::containsMatchIn)) return null
        val protocol =
            fields["protocol"]?.let { raw ->
                ProviderProtocol.entries.find { it.name == raw } ?: return null
            }
        val name = fields["name"]?.takeIf { it.length <= 128 && it.isNotBlank() && it.none(Char::isISOControl) }
        val model = fields["model"]?.takeIf { validModel(it) }
        val endpoint =
            fields["endpoint"]?.takeIf { raw ->
                raw.length <= 4096 &&
                    try {
                        NormalizedEndpoint.parse(raw)
                        true
                    } catch (_: IllegalArgumentException) {
                        false
                    }
            }
        if (name != fields["name"] || model != fields["model"] || endpoint != fields["endpoint"]) return null
        return ProviderSetup.Custom(protocol, name, endpoint, model)
    }

    private fun validModel(model: String): Boolean =
        try {
            ProviderSelectedModels.validate(listOf(model))
            true
        } catch (_: IllegalArgumentException) {
            false
        }

    fun executor(subscriptionIds: List<String>) =
        object : ToolExecutor {
            @Suppress("ReturnCount") // Only the final branch publishes; cancellation, expiry and busy are distinct.
            override fun execute(call: ExecutableToolCall): ToolExecutorResult {
                if (call.cancel.isCancelled()) return ToolExecutorResult.Cancelled
                val setup =
                    parse(call.args, subscriptionIds)
                        ?: return ToolExecutorResult.Failed(
                            "Invalid or unavailable provider setup. Use only public configuration.",
                        )
                val id = UUID.randomUUID().toString()
                val request = DevicePageTool.Request(id, "models?setupId=$id", setup)
                if (!Instant.now().isBefore(call.deadline)) {
                    return ToolExecutorResult.TimedOut
                }
                if (call.cancel.isCancelled()) return ToolExecutorResult.Cancelled
                if (!DevicePageTool.pending.compareAndSet(null, request)) {
                    return ToolExecutorResult.Failed("Another navigation is pending.")
                }
                return ToolExecutorResult.Completed(buildJsonObject { put("status", "navigation-requested") })
            }
        }

    fun register(registry: ToolRegistry) {
        registry.register(descriptor(), executor(SubscriptionProviderModule.providerIds))
    }
}
