package com.hilex.app.agent

import com.hilex.core.storage.HelixStorage
import com.hilex.core.storage.entity.transportIdentity
import com.hilex.feature.conversation.presentation.ChatContextBreakdown
import com.hilex.feature.conversation.presentation.ChatContextUsage
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

internal object ChatContextProjection {
    /** Missing/corrupt telemetry is unknown, never zero; send-path validation remains separate. */
    fun read(
        storage: HelixStorage,
        sessionId: String?,
        providerService: com.hilex.app.provider.ProviderService,
    ): ChatContextUsage {
        val session = sessionId?.let { storage.sessions.resolve(it) }
        val turns = session?.let { storage.turns.listBySession(it.id) }.orEmpty()
        val empty = turns.isEmpty() && (session == null || storage.messages.recentBySession(session.id, 1).isEmpty())
        val initial = if (empty) ChatContextUsage.emptyConversation() else ChatContextUsage()
        val providerId = session?.providerId ?: return initial
        val config = storage.providerConfigs.resolve(providerId)
        val model = session.modelId ?: config.model
        val stored =
            providerService.contextSettingsStore
                .read(
                    providerId,
                    config.transportIdentity,
                    model,
                )
        val settings = stored.withDetectedWindow(providerService.metadataFor(providerId, model)?.contextWindow)
        val checkpoint = ContextHistory.checkpoint(storage, session.id)
        val samples =
            turns
                .asReversed()
                .asSequence()
                // A completed model request is authoritative even while its Turn is running tools.
                .flatMap {
                    storage.modelCalls
                        .listByTurn(it.id)
                        .asReversed()
                        .asSequence()
                }.map { call ->
                    InputSample(
                        call.providerSnapshot,
                        call.usage,
                        call.state == "COMPLETED",
                        call.summaryRequest,
                        checkpoint?.takeIf { it.sourceCallId == call.id }?.estimatedInputTokens,
                        budgetRequest = call.budgetRequest,
                        retainedGrowth = { retainedGrowth(storage, session.id, call.requestManifest) },
                    )
                }
        return (if (empty) initial else select(samples, config.transportIdentity, model)).copy(
            windowTokens = settings.window,
            estimatedWindow = settings.windowSource == "fallback",
            windowSource = settings.windowSource,
        )
    }

    internal data class InputSample(
        val snapshot: String,
        val usage: String?,
        val completed: Boolean,
        val summary: Boolean,
        val committedEstimate: Long? = null,
        val budgetRequest: String? = null,
        val retainedGrowth: () -> Long? = { null },
    )

    internal fun select(
        samples: Sequence<InputSample>,
        endpoint: String,
        model: String,
    ): ChatContextUsage =
        samples.filter { it.completed }.firstNotNullOfOrNull { sample ->
            when {
                // Stop at another target rather than reuse its measurement.
                !matchesTarget(sample.snapshot, endpoint, model) -> {
                    ChatContextUsage()
                }

                sample.committedEstimate != null -> {
                    ChatContextUsage(
                        sample.committedEstimate,
                        estimatedAfterCompaction = true,
                    )
                }

                sample.summary -> {
                    null
                }

                else -> {
                    val usage = parseObject(sample.usage) ?: return@firstNotNullOfOrNull null
                    usage.count("inputTokens")?.let { input ->
                        val budget = parseObject(sample.budgetRequest)
                        ChatContextUsage(
                            input,
                            projectedTokens =
                                sample.retainedGrowth()?.takeIf { it >= 0 }?.let { delta ->
                                    if (delta > Long.MAX_VALUE - input) Long.MAX_VALUE else input + delta
                                },
                            breakdown = budget?.breakdown(),
                            cachedInputTokens = usage.count("cachedInputTokens")?.takeIf { it <= input },
                        )
                    }
                }
            }
        } ?: ChatContextUsage()

    /** Bounded telemetry only; malformed/legacy manifests retain the measured prompt floor. */
    private fun retainedGrowth(
        storage: HelixStorage,
        sessionId: String,
        manifest: String?,
    ): Long? =
        runCatching {
            val json = manifest?.let(Json::parseToJsonElement)?.jsonObject ?: return@runCatching null
            if (json["tr"]?.jsonPrimitive?.content == "true") return@runCatching null
            val refs = json["m"] as? kotlinx.serialization.json.JsonArray ?: return@runCatching null
            val lastId =
                (refs.lastOrNull() as? kotlinx.serialization.json.JsonArray)
                    ?.firstOrNull()
                    ?.jsonPrimitive
                    ?.content ?: return@runCatching null
            val snapshot = ContextHistory.loadAfter(storage, sessionId, lastId) ?: return@runCatching null
            val rows = ContextHistoryMapping.rows(storage, snapshot.rows) { snapshot.contents.getValue(it.id) }
            val messages =
                rows.flatMap { row ->
                    require(row.mappingFailure == null)
                    row.messages
                }
            com.hilex.core.agent.ModelInputEstimate
                .of(messages, emptyList())
                .total
        }.getOrNull()

    internal fun inputFor(
        snapshotJson: String,
        usageJson: String?,
        endpoint: String,
        model: String,
    ): Long? = if (matchesTarget(snapshotJson, endpoint, model)) parseObject(usageJson)?.count("inputTokens") else null

    private fun matchesTarget(
        snapshotJson: String,
        endpoint: String,
        model: String,
    ): Boolean {
        val snapshot = parseObject(snapshotJson) ?: return false
        return snapshot.text("transportIdentity") == endpoint && snapshot.text("model") == model
    }

    private fun parseObject(raw: String?): JsonObject? =
        raw?.let { runCatching { Json.parseToJsonElement(it) as? JsonObject }.getOrNull() }

    private fun JsonObject.count(key: String): Long? =
        (this[key] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull?.takeIf { it >= 0 }

    private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonObject.breakdown(): ChatContextBreakdown? {
        val instructions = count("instructions")
        val history = count("history")
        val tools = count("tools")
        val images = count("images")
        return when {
            instructions == null || history == null -> null
            tools == null || images == null -> null
            else -> ChatContextBreakdown(instructions, history, tools, images)
        }
    }
}
