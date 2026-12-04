package com.hilex.feature.conversation.presentation

import com.hilex.core.model.ToolCallState
import com.hilex.core.policy.DiagnosticRedaction
import com.hilex.feature.conversation.presentation.ApprovalCardState
import com.hilex.feature.conversation.presentation.ChatScreenState
import com.hilex.feature.conversation.presentation.LedgerItemUi
import com.hilex.feature.conversation.presentation.ToolTimelinePosition
import com.hilex.feature.conversation.presentation.ToolTimelineRow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import com.hilex.feature.conversation.R as ConversationR

/** Atomic updates scoped to tool rows; does not own session admission or network jobs. */
@Suppress("LongParameterList")
internal class ChatToolTimeline(
    private val screenState: MutableStateFlow<ChatScreenState>,
    private val strings: (Int, Array<out Any>) -> String,
) {
    private fun str(
        resId: Int,
        vararg args: Any,
    ): String = strings(resId, args)

    fun hasCall(
        turnId: String,
        callId: String,
    ): Boolean = screenState.value.toolTimeline.any { it.turnId == turnId && it.callId == callId }

    /**
     * The open session's Progress card (HX2-07): the model's latest ledger right after a
     * successful `todo_write` settles. Scoped to the OPEN session — a settle for another
     * session must not rewrite the screen the user is looking at (the next refresh rebuilds
     * it from storage).
     */
    fun publishLedger(
        sessionId: String,
        items: List<LedgerItemUi>,
    ) {
        screenState.update { screen ->
            if (screen.openSessionId != sessionId) return@update screen
            screen.copy(taskLedger = items)
        }
    }

    /**
     * Publishes (or replaces) the timeline row for one call. [card] = null PRESERVES the
     * row's current card: a settle (success / denial / failure) must not wipe the approval
     * card — a user-denied card stays visible in its terminal DENIED state, an approved
     * one in SUCCEEDED (the card is the record of the authorization decision).
     */
    fun publishToolRow(
        sessionId: String,
        turnId: String,
        callId: String,
        toolName: String,
        requestSummary: String,
        stateLabel: String,
        resultSummary: String?,
        card: ApprovalCardUi?,
        durationMs: Long? = null,
        modelIntent: String? = null,
        position: ToolTimelinePosition? = null,
        state: ToolCallState? = null,
        failureReason: MobileToolFailureReason? = null,
    ) {
        // Atomic update: this row mutation races other timeline writers (the card sink
        // runs on a scheduler pool thread; settle/cancel run on the IO scope). A
        // read-modify-write on the whole screen state would let a concurrent write lose
        // this update — and the card is published exactly ONCE, so a lost publish is a
        // turn the user can never approve.
        screenState.update { screen ->
            if (screen.openSessionId != sessionId) return@update screen
            val existing = screen.toolTimeline.firstOrNull { it.turnId == turnId && it.callId == callId }
            val preserved = card ?: existing?.card
            val effectiveDuration = durationMs ?: existing?.durationMs
            val effectiveIntent = modelIntent ?: existing?.modelIntent
            screen.copy(
                toolTimeline =
                    screen.toolTimeline
                        .filterNot { it.turnId == turnId && it.callId == callId }
                        .plus(
                            ToolTimelineRow(
                                turnId = turnId,
                                callId = callId,
                                toolName = toolName,
                                modelIntent = effectiveIntent,
                                requestSummary = DiagnosticRedaction.redact(requestSummary),
                                stateLabel = stateLabel,
                                resultSummary = resultSummary?.let(DiagnosticRedaction::redact),
                                card = preserved,
                                failureReason = failureReason,
                                durationMs = effectiveDuration,
                                position = position ?: existing?.position,
                                state = state ?: existing?.state ?: ToolCallState.PENDING,
                                startedAtElapsedMs =
                                    existing?.startedAtElapsedMs ?: if (state == ToolCallState.RUNNING) {
                                        System.nanoTime() / 1_000_000
                                    } else {
                                        null
                                    },
                            ),
                        ),
            )
        }
    }

    fun attachCardToRow(
        turnId: String,
        callId: String,
        card: ApprovalCardUi,
    ) {
        screenState.update { screen ->
            screen.copy(
                toolTimeline =
                    screen.toolTimeline.map { row ->
                        if (row.turnId == turnId && row.callId == callId) {
                            row.copy(
                                card = card,
                                stateLabel = str(ConversationR.string.tool_state_awaiting_approval),
                                state = ToolCallState.AWAITING_APPROVAL,
                            )
                        } else {
                            row
                        }
                    },
            )
        }
    }

    fun updateCard(
        approvalId: String,
        transform: (
            ApprovalCardUi,
        ) -> ApprovalCardUi,
    ) {
        screenState.update { screen ->
            screen.copy(
                toolTimeline =
                    screen.toolTimeline.map { row ->
                        val card = row.card ?: return@map row
                        if (card.approvalId != approvalId) return@map row
                        row.copy(card = transform(card))
                    },
            )
        }
    }

    fun setCardStateForCall(
        turnId: String,
        callId: String,
        state: ApprovalCardState,
        terminalDetail: String?,
        keepDenied: Boolean = false,
    ) {
        screenState.update { screen ->
            screen.copy(
                toolTimeline =
                    screen.toolTimeline.map { row ->
                        val card = row.card ?: return@map row
                        // Scoped to THIS call's row: timeline rows keep their terminal
                        // cards (a denied card stays visible), so an unscoped update would
                        // relabel older calls' cards with this call's outcome.
                        if (row.turnId != turnId || row.callId != callId) return@map row
                        // A user-denied card stays DENIED — a later framework rejection of
                        // the same call must not relabel the user's own decision.
                        if (keepDenied && card.state == ApprovalCardState.DENIED) return@map row
                        row.copy(card = card.copy(state = state, terminalDetail = terminalDetail))
                    },
            )
        }
    }
}
