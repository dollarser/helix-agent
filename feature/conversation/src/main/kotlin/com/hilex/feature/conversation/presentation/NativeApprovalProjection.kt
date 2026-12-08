package com.hilex.feature.conversation.presentation

import com.hilex.feature.conversation.presentation.ApprovalCardUi

/** Live display cache only. Durable call state and broker records still authorize every decision. */
internal class NativeApprovalProjection {
    private data class Entry(
        val turnId: String,
        val callId: String,
        val card: ApprovalCardUi,
        val sequence: Long,
    )

    private val sequence =
        java.util.concurrent.atomic
            .AtomicLong()
    private val entries = java.util.concurrent.ConcurrentHashMap<String, Entry>()

    fun register(
        turnId: String,
        callId: String,
        card: ApprovalCardUi,
    ) {
        entries.putIfAbsent(card.approvalId, Entry(turnId, callId, card, sequence.getAndIncrement()))
    }

    fun forCall(
        turnId: String,
        callId: String,
    ): ApprovalCardUi? = entries.values.firstOrNull { it.turnId == turnId && it.callId == callId }?.card

    fun forTurn(turnId: String): List<ApprovalCardUi> =
        entries.values
            .filter {
                it.turnId == turnId
            }.sortedBy { it.sequence }
            .map { it.card }

    fun remove(approvalId: String) {
        entries.remove(approvalId)
    }

    fun finishTurn(turnId: String) {
        entries.entries.removeIf { it.value.turnId == turnId }
    }

    fun finishCall(
        turnId: String,
        callId: String,
    ) {
        entries.entries.removeIf { it.value.turnId == turnId && it.value.callId == callId }
    }
}
