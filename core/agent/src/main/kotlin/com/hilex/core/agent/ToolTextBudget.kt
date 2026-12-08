package com.hilex.core.agent

import com.hilex.core.model.ModelMessage
import com.hilex.core.model.ToolTextPreview
import com.hilex.provider.api.ProviderCapabilities
import com.hilex.provider.api.ProviderContextSettings
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Reserve all call/result frames, status, diagnostics and media before expanding optional text bodies. */
internal object ToolTextBudget {
    fun project(
        request: TurnContextRequest,
        settings: ProviderContextSettings,
        inputScale: Double,
    ): TurnContextRequest {
        if (request.messages.none { it.toolTextDelivery != null }) return request
        val reader = request.tools.any { it.name.value == "tools_read_result" }
        val messages =
            request.messages
                .map {
                    minimum(
                        it,
                        reader && it.toolTextDelivery?.readReference in request.readableResultRefs,
                    )
                }.toMutableList()
        val base = request.copy(messages = messages)
        val available = minOf(settings.window - request.maxOutputTokens, ProviderCapabilities.MAX_CONTEXT_BOUND)
        val inputBudget = (available / inputScale).toLong()
        // Keep diagnostics before ordinary output, then favor the most recent observations.
        val candidates = messages.indices.reversed().sortedByDescending { messages[it].isToolError }
        do {
            admitBodies(messages, candidates, inputBudget - base.inputTokens())
        } while (RepeatedSnapshots.project(messages))
        return base
    }

    private fun admitBodies(
        messages: MutableList<ModelMessage>,
        candidates: List<Int>,
        remaining: Long,
    ) {
        var spare = remaining
        for (index in candidates) {
            val message = messages[index]
            val preview = message.toolTextPreview
            val delivery =
                message.toolTextDelivery?.takeIf {
                    !it.inlineLimited && preview != null && preview != ToolTextPreview.REPEATED_SNAPSHOT
                } ?: continue
            val extra = TokenEstimator.utf8Bytes(delivery.canonicalText) - TokenEstimator.utf8Bytes(message.text)
            val tokens = TokenEstimator.estimateTokens(extra.coerceAtLeast(0))
            if (tokens <= spare) {
                messages[index] = message.copy(text = delivery.canonicalText, toolTextPreview = null)
                spare -= tokens
            }
        }
    }

    /** Do not mask arbitrary mutations of request history while removing a compiler-derived preview. */
    fun canonicalForComparison(message: ModelMessage): ModelMessage {
        val delivery = message.toolTextDelivery?.takeIf { message.toolTextPreview != null } ?: return message
        val readable = message.toolTextPreview != ToolTextPreview.READER_UNAVAILABLE
        val matches =
            if (message.toolTextPreview == ToolTextPreview.REPEATED_SNAPSHOT) {
                message.text == delivery.observation?.repeatedText
            } else {
                val expected = minimum(message, readable)
                message.text == expected.text && message.toolTextPreview == expected.toolTextPreview
            }
        return if (matches) {
            message.copy(text = delivery.canonicalText, toolTextPreview = null)
        } else {
            message
        }
    }

    private fun minimum(
        message: ModelMessage,
        reader: Boolean,
    ): ModelMessage {
        val delivery = message.toolTextDelivery ?: return message
        val ref = delivery.readReference.takeIf { reader }
        val reason = if (delivery.inlineLimited) "inline limit" else "whole-request budget"
        val action =
            if (ref != null) {
                val args =
                    buildJsonObject {
                        put("resultRef", ref)
                        put("offset", delivery.nextOffset)
                    }
                "Read saved text with tools_read_result $args."
            } else {
                "Cannot read the omitted text: no accessible saved result reader or reference in this request."
            }
        val text = "${delivery.previewText}\nPreview only ($reason). $action"
        return if (!delivery.inlineLimited &&
            TokenEstimator.utf8Bytes(text) >= TokenEstimator.utf8Bytes(delivery.canonicalText)
        ) {
            message.copy(text = delivery.canonicalText, toolTextPreview = null)
        } else {
            val kind =
                when {
                    ref == null -> ToolTextPreview.READER_UNAVAILABLE
                    delivery.inlineLimited -> ToolTextPreview.INLINE_LIMIT
                    else -> ToolTextPreview.REQUEST_BUDGET
                }
            message.copy(text = text, toolTextPreview = kind)
        }
    }
}
