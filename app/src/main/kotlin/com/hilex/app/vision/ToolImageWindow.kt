package com.hilex.app.vision

import com.hilex.core.model.ModelMessage
import com.hilex.core.model.ModelRole
import com.hilex.core.model.VisionLimits

/** Selection never loads old images. The global byte budget includes user reference images. */
internal object ToolImageWindow {
    private const val RECENT_RESULTS = 2

    fun select(
        currentTurnId: String?,
        candidateTurns: List<String?>,
        latestBatchSize: Int = 0,
    ): Set<Int> =
        if (currentTurnId == null) {
            emptySet()
        } else {
            val current = candidateTurns.indices.filter { candidateTurns[it] == currentTurnId }
            val batchStart = candidateTurns.size - latestBatchSize
            (current.takeLast(RECENT_RESULTS) + current.filter { it >= batchStart }).toSet()
        }

    /** Match the complete trailing result batch to its assistant call list in conversation order. */
    fun latestBatchSize(messages: List<ModelMessage>): Int {
        val assistantIndex = messages.indexOfLast { it.role != ModelRole.TOOL }
        val calls = messages.getOrNull(assistantIndex)?.toolCalls.orEmpty()
        val results = messages.size - assistantIndex - 1
        if (calls.size != results) return 0
        val matched = calls.indices.all { calls[it].id == messages[assistantIndex + 1 + it].toolCallId }
        return if (matched) results else 0
    }

    fun base64Bytes(rawBytes: Long): Long {
        require(rawBytes in 0..VisionLimits.MAX_NORMALIZED_RAW_BYTES.toLong()) { "Invalid image byte count" }
        return ((rawBytes + 2) / 3) * 4
    }

    fun remaining(referenceBytes: List<Long>): Long {
        val used = referenceBytes.fold(0L) { sum, bytes -> Math.addExact(sum, base64Bytes(bytes)) }
        return (VisionLimits.MAX_TOTAL_BASE64_PER_REQUEST_BYTES - used).also {
            require(it >= 0) { "Reference images exceed request budget" }
        }
    }
}
