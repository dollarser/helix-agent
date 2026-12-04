package com.hilex.feature.conversation.application.recovery

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Bounded original-executor observations; text is untrusted evidence, never authority or a success verdict. */
internal class RecoveryEvidence(
    private val forbidden: (String) -> Boolean,
) {
    private val entries = mutableListOf<JsonObject>()
    private var truncated = false

    fun add(
        source: String,
        id: String,
        status: String,
        text: String?,
        acknowledged: Boolean? = null,
    ) {
        if (entries.size >= MAX_ENTRIES) {
            truncated = true
            return
        }
        val sample =
            text?.let { value ->
                if (forbidden(value)) "[Credential-like evidence withheld]" else prefix(value, MAX_TEXT)
            }
        val candidate =
            buildJsonObject {
                put("source", prefix(source, 32))
                put("originalId", prefix(id, 160))
                put("status", prefix(status, 64))
                put("outputAvailable", text != null)
                put("text", sample)
                put("textTruncated", text != null && sample != text)
                acknowledged?.let { put("originalReceiptAcknowledged", it) }
            }
        val proposed = JsonArray(entries + candidate).toString()
        if (proposed.toByteArray(Charsets.UTF_8).size <= MAX_BYTES) entries += candidate else truncated = true
    }

    fun finish(candidates: List<OriginalInspectionTarget>): OriginalRecoveryEvidence {
        val targets = mutableListOf<OriginalInspectionTarget>()
        var omitted = truncated
        for (candidate in candidates) {
            val encoded = candidate.asJson().toString()
            if (targets.size < MAX_ENTRIES && encoded.toByteArray().size <= MAX_TARGET_BYTES && !forbidden(encoded)) {
                targets += candidate
            } else {
                omitted = true
            }
        }
        return OriginalRecoveryEvidence(JsonArray(entries.toList()), targets.toList(), omitted)
    }

    private fun prefix(
        text: String,
        limit: Int,
    ): String {
        var end = minOf(text.length, limit)
        if (end < text.length && end > 0) {
            if (text[end - 1].isHighSurrogate() && text[end].isLowSurrogate()) end--
        }
        return text.substring(0, end)
    }

    companion object {
        const val MAX_BYTES = 16 * 1024
        private const val MAX_TARGET_BYTES = 2048
        private const val MAX_ENTRIES = 8
        private const val MAX_TEXT = 2048
    }
}
