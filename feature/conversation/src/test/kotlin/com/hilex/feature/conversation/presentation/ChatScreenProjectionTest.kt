package com.hilex.feature.conversation.presentation

import com.hilex.core.agent.TurnInterruptionNotice
import com.hilex.core.model.TurnState
import com.hilex.feature.conversation.R
import com.hilex.feature.conversation.application.ConversationHistoryRequest
import com.hilex.feature.conversation.application.ConversationHistorySnapshot
import com.hilex.feature.conversation.application.ConversationMessageSnapshot
import com.hilex.feature.conversation.application.ConversationMessageVisibility
import com.hilex.feature.conversation.application.ConversationNoticeSnapshot
import com.hilex.feature.conversation.application.ConversationScreenRequest
import com.hilex.feature.conversation.application.ConversationScreenSnapshot
import com.hilex.feature.conversation.application.ConversationSessionSnapshot
import com.hilex.feature.conversation.application.ConversationTimelineTurn
import com.hilex.feature.conversation.application.ConversationToolSnapshot
import com.hilex.feature.conversation.application.ConversationTurnSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class ChatScreenProjectionTest {
    private val projection =
        ChatScreenProjection({ it?.name ?: "UNKNOWN" }, { "Cancelled before execution" }, { it.name })

    @Test fun streamFromAnotherTurnCannotBeAttachedToTheLatestPersistedTurn() {
        val before = screen().copy(activeTurn = TurnUi("old", TurnState.RECEIVING_MODEL, "old stream", null, false))
        val read = screenSnapshot(before, ConversationTurnSnapshot("new", "WAITING_MODEL"))
        val projected = projection.applyScreen(read, before, 1)
        assertEquals("new", projected.activeTurn?.id)
        assertEquals(null, projected.activeTurn?.streamingText)
    }

    @Test fun anotherLiveTurnPublishedDuringReadInvalidatesTheEntireSnapshot() {
        val before = screen().copy(activeTurn = TurnUi("old", TurnState.RECEIVING_MODEL, "old stream", null, false))
        val read = screenSnapshot(before, ConversationTurnSnapshot("old", "RECEIVING_MODEL"))
        val current = before.copy(activeTurn = TurnUi("new", TurnState.WAITING_MODEL, null, null, false))
        assertSame(current, projection.applyScreen(read, current, 1))
    }

    @Test fun liveTerminalPublicationCannotBeRolledBackByEarlierPersistedState() {
        val before = screen().copy(activeTurn = TurnUi("turn", TurnState.RECEIVING_MODEL, "old stream", null, false))
        val read = screenSnapshot(before, ConversationTurnSnapshot("turn", "RECEIVING_MODEL"))
        val current = before.copy(activeTurn = TurnUi("turn", TurnState.FAILED, null, "failure", true))
        val projected = projection.applyScreen(read, current, 1)
        assertEquals(current.activeTurn, projected.activeTurn)
    }

    @Test fun currentStreamIsRetainedOnlyForTheSameSessionAndTurn() {
        val before = screen().copy(activeTurn = TurnUi("turn", TurnState.RECEIVING_MODEL, "old", null, false))
        val read = screenSnapshot(before, ConversationTurnSnapshot("turn", "RECEIVING_MODEL"))
        val current = before.copy(activeTurn = before.activeTurn?.copy(streamingText = "new"))
        assertEquals("new", projection.applyScreen(read, current, 1).activeTurn?.streamingText)
    }

    @Test fun toolRoundPrefaceDoesNotRemainAsASeparateStreamingReply() {
        val stream = TurnUi("turn", TurnState.RECEIVING_MODEL, "正在写入测试文件。", null, false, modelStep = 1)
        val before = screen().copy(activeTurn = stream)
        for ((state, step) in listOf("RUNNING_TOOL" to 1, "RECORDING_TOOL_RESULT" to 1, "RECEIVING_MODEL" to 2)) {
            val read = screenSnapshot(before, ConversationTurnSnapshot("turn", state, modelStep = step))
            assertEquals(null, projection.applyScreen(read, before, 1).activeTurn?.streamingText)
        }
        val read = screenSnapshot(before, ConversationTurnSnapshot("turn", "RECEIVING_MODEL", modelStep = 1))
        assertEquals(stream.streamingText, projection.applyScreen(read, before, 1).activeTurn?.streamingText)
    }

    @Test fun missingSessionIsExplicitAndClearsPersistedMetadata() {
        val before = screen()
        val request = ConversationScreenRequest.capture("s", before, 1)
        val missing = ConversationScreenSnapshot(request, ConversationHistorySnapshot(request.history, null), null)
        assertEquals(true, missing.sessionMissing)
        val projected = projection.applyScreen(missing, before, 1)
        assertEquals(null, projected.openSessionId)
        assertEquals("", projected.sessionTitle)
        assertEquals(null, projected.activeTurn)
    }

    @Test fun subscriptionOverlayRequiresTheSameOriginalTurnAndModelCall() {
        val before = screen().copy(subscriptionRecoveries = listOf(SubscriptionRecoveryUi("turn", "old", busy = true)))
        val read =
            screenSnapshot(before, null).copy(
                subscriptionRecoveries =
                    listOf(
                        com.hilex.feature.conversation.application.recovery
                            .SubscriptionRecoveryFact("turn", "new", true),
                    ),
            )
        val projected = projection.applyScreen(read, before, 1)
        assertEquals(false, projected.subscriptionRecoveries.single().busy)
        assertEquals(true, projected.subscriptionRecoveries.single().localResultAvailable)
    }

    @Test fun olderToolOnlyTurnPrecedesNewerChatWhenItsTextIsOutsideThePage() {
        val before = screen()
        val latest = ConversationTurnSnapshot("turn", "COMPLETED")
        val old = ConversationTurnSnapshot("older", "INTERRUPTED")
        val read = screenSnapshot(before, latest)
        val timeout =
            ConversationToolSnapshot(
                "older",
                "timeout",
                "mobile_screen",
                null,
                "{}",
                "NEEDS_REVIEW",
                "INTERRUPTED",
                "timeout",
                null,
                false,
            )
        val page = read.copy(history = read.history.copy(tools = listOf(timeout)), turns = listOf(old, latest))
        val projected = projection.applyScreen(page, before, 1)
        assertEquals(listOf("older", "turn"), conversationEntries(projected).map { it.key })
        assertEquals(listOf("timeout"), conversationEntries(projected).first().tools.map { it.callId })
    }

    @Test fun lateHistoryReadCannotReplaceANewerPage() {
        val before = screen()
        val read = snapshot(before)
        val newer = before.copy(historyLimit = 200)
        assertSame(newer, projection.applyHistory(read, newer, 1))
    }

    @Test fun lateHistoryReadCannotReplaceANewerThroughCursorOrFocus() {
        val before = screen()
        val read = snapshot(before)
        val earlier = before.copy(historyThrough = 15, historyFocusRevision = 1, focusedHistoryMessage = "earlier")
        assertSame(earlier, projection.applyHistory(read, earlier, 1))
        val refocused = before.copy(historyFocusRevision = 2, focusedHistoryMessage = "newer-focus")
        assertSame(refocused, projection.applyHistory(read, refocused, 1))
    }

    @Test fun navigationGenerationRejectsReturnToAnIdenticalSessionAndWindow() {
        val before = screen()
        val read = snapshot(before)
        assertSame(before, projection.applyHistory(read, before, 3))
    }

    @Test fun anotherSessionCannotConsumeTheRead() {
        val before = screen()
        val read = snapshot(before)
        val another = before.copy(openSessionId = "another")
        assertSame(another, projection.applyHistory(read, another, 1))
    }

    @Test fun currentTransientFailureAndStreamingAreNotOverwrittenByOlderRead() {
        val before = screen()
        val read = snapshot(before)
        val latest =
            before.copy(
                blockedReason = "Attachment changed",
                blockedReasonEpoch = 9,
                activeTurn = TurnUi("live", TurnState.RECEIVING_MODEL, "new streaming text", null, false),
                recoveryBusy = setOf("live:QUERY_RESULT"),
            )
        val merged = projection.applyHistory(read, latest, 1)
        assertEquals(listOf("message"), merged.messages.map { it.id })
        assertEquals(latest.blockedReason, merged.blockedReason)
        assertEquals(latest.blockedReasonEpoch, merged.blockedReasonEpoch)
        assertEquals(latest.activeTurn, merged.activeTurn)
        assertEquals(latest.recoveryBusy, merged.recoveryBusy)
    }

    @Test fun newlyPublishedTurnControlIsNotDroppedByAnOlderOwnershipSnapshot() {
        val before = screen()
        val read = snapshot(before)
        val latest =
            before.copy(
                toolTimeline = listOf(ToolTimelineRow("live", "call", "read", "{}", "pending", null, null)),
            )
        assertSame(latest, projection.applyHistory(read, latest, 1))
    }

    @Test fun waitReasonSurvivesReopeningTheConversation() {
        val tool =
            ConversationToolSnapshot(
                "turn",
                "wait",
                "mobile_wait",
                null,
                "{}",
                "FAILED",
                "CANCELLED",
                "AUTOMATION_WAIT_CANCELLED",
                null,
                false,
            )
        val read = snapshot(screen()).copy(tools = listOf(tool))
        val row = projection.toolTimelineFor(read, emptyList()).single()
        assertEquals(com.hilex.feature.conversation.R.string.tool_reason_wait_cancelled, row.failureReason?.label)
    }

    @Test fun reopenedMobileTimeoutCardsUseConfirmedPhasesAndKeepReviewConservative() {
        fun reason(
            tool: String,
            state: String,
            summary: String,
        ): Int? {
            val call = ConversationToolSnapshot("turn", "call", tool, null, "{}", state, "FAILED", summary, null, false)
            val read = snapshot(screen()).copy(tools = listOf(call))
            return projection
                .toolTimelineFor(read, emptyList())
                .single()
                .failureReason
                ?.label
        }
        val readOnly = "MOBILE_USE_TIMEOUT_READ_ONLY: backend diagnostics"
        val beforeDispatch = "MOBILE_USE_TIMEOUT_BEFORE_DISPATCH"
        val uncertain = "MOBILE_USE_TIMEOUT_UNCERTAIN"
        assertEquals(R.string.tool_timeout_read_only, reason("mobile_find", "FAILED", readOnly))
        assertEquals(R.string.tool_timeout_before_dispatch, reason("mobile_ime_action", "FAILED", beforeDispatch))
        assertEquals(R.string.tool_timeout_uncertain, reason("mobile_click", "NEEDS_REVIEW", uncertain))
        assertEquals(R.string.tool_timeout_uncertain, reason("mobile_find", "NEEDS_REVIEW", readOnly))
        assertEquals(R.string.tool_timeout_image_unpublished, reason("mobile_capture_series", "FAILED", beforeDispatch))
        assertEquals(R.string.tool_timeout_image_uncertain, reason("mobile_capture_series", "NEEDS_REVIEW", uncertain))
        assertEquals(
            R.string.tool_timeout_image_uncertain,
            reason("mobile_capture_series", "NEEDS_REVIEW", beforeDispatch),
        )
        assertEquals(null, reason("bash", "FAILED", beforeDispatch))
        assertEquals(null, reason("mobile_wait", "COMPLETED", readOnly))
        assertEquals(null, reason("mobile_wait", "FAILED", "MOBILE_USE_TIMEOUT_READ_ONLY_OTHER"))
    }

    @Test fun expandedWindowMerges201CallsWithRepeatedWireIdsByTurn() {
        val tools =
            (0..200).map { i ->
                ConversationToolSnapshot("t$i", "wire", "read", null, "{}", "COMPLETED", "COMPLETED", "$i", null, false)
            }
        val turns = tools.map { ConversationTimelineTurn(it.turnId, it.turnState) }
        val read = snapshot(screen()).copy(tools = tools, liveTurns = turns)
        val persisted = projection.toolTimelineFor(read, emptyList())
        val live = persisted.last().copy(durationMs = 42)
        val rows = projection.toolTimelineFor(read, listOf(live, live))
        assertEquals(persisted.dropLast(1) + live, rows)
        val firstPage = read.copy(tools = tools.takeLast(100))
        assertEquals(rows.takeLast(100), projection.toolTimelineFor(firstPage, rows))
    }

    @Test fun closingHistoryRetainsTheLiveApprovalOverlay() {
        val before =
            screen().copy(
                toolTimeline = listOf(ToolTimelineRow("live", "call", "read", "{}", "pending", null, null)),
            )
        val read = ConversationHistorySnapshot(ConversationHistoryRequest.capture(null, before, 1), null)
        val merged = projection.applyHistory(read, before, 1)
        assertEquals(null, merged.openSessionId)
        assertEquals(before.toolTimeline, merged.toolTimeline)
    }

    @Test fun replylessRecoveryBelongsToOriginalTurnBeforeLaterReplies() {
        val before = screen()
        val history = snapshot(before)
        val user = history.messages.single()
        val later = user.copy(presentation = user.presentation.copy(id = "later", turnId = "next", role = "ASSISTANT"))
        val notice = ConversationNoticeSnapshot(null, "INTERRUPTED", false, true, false)
        val read = history.copy(messages = listOf(user, later), notices = mapOf("turn" to notice))
        val state =
            projection.historyFor(read, before).copy(
                turns =
                    listOf(
                        TurnUi("turn", TurnState.INTERRUPTED, null, null, false),
                        TurnUi("next", TurnState.COMPLETED, null, null, false),
                    ),
            )
        val rows = conversationTimelineProjection(state).rows
        assertEquals(listOf("message", "turn-notice-turn", "later"), rows.map { it.key })
        assertEquals(
            TurnInterruptionNotice.UNKNOWN_EFFECTS,
            rows.filterIsInstance<ConversationRow.Notice>().single().notice,
        )
        assertEquals(true, state.messages.all { it.interruptionNotice == null })
        val reply = user.copy(presentation = user.presentation.copy(id = "reply", role = "ASSISTANT"))
        val withReply = projection.historyFor(read.copy(messages = listOf(user, reply, later)), state)
        assertEquals(emptySet<String>(), withReply.replylessNotices.keys)
        assertEquals(listOf("reply"), withReply.messages.filter { it.interruptionNotice != null }.map { it.id })
        assertEquals(
            emptySet<String>(),
            projection.historyFor(read.copy(notices = emptyMap()), state).replylessNotices.keys,
        )
    }

    @Test fun compactionCheckpointsStayAtTheirCommitPositionsAcrossHistoryWindows() {
        val fresh = screen()
        val history = snapshot(fresh)
        val user = history.messages.single()

        fun checkpoint(
            id: String,
            sequence: Long,
        ) = user.copy(
            presentation = user.presentation.copy(id = id, sequence = sequence, role = "ASSISTANT"),
            visibility = ConversationMessageVisibility.COMPACTION_CHECKPOINT,
            content = "Private summary that must never be shown",
        )
        val first = checkpoint("checkpoint-1", 1)
        val second = checkpoint("checkpoint-2", 2)
        val answer = user.copy(presentation = user.presentation.copy(id = "answer", sequence = 3, role = "ASSISTANT"))
        val full = history.copy(messages = listOf(user, first, second, answer))

        fun rows(state: ChatScreenState) =
            conversationHistoryRows(state).filterIsInstance<ConversationRow.Content>().map {
                it.key
            }
        val reopened = projection.historyFor(full, fresh)
        assertEquals(listOf("message", "checkpoint-1", "checkpoint-2", "answer"), rows(reopened))
        assertEquals(listOf("message", "answer"), reopened.messages.map { it.id })
        assertEquals(rows(reopened), rows(projection.historyFor(full, reopened)))
        val live = reopened.copy(activeTurn = TurnUi("turn", TurnState.WAITING_MODEL, null, null, false))
        assertEquals(rows(reopened), rows(live))
        val older = projection.historyFor(full.copy(messages = listOf(user, first)), reopened)
        assertEquals(listOf("message", "checkpoint-1"), rows(older))
        val latest = projection.historyFor(full.copy(messages = listOf(second, answer)), older)
        assertEquals(listOf("checkpoint-2", "answer"), rows(latest))
        assertEquals(rows(reopened), rows(projection.historyFor(full, latest)))
        val only = projection.historyFor(full.copy(messages = listOf(first)), latest)
        assertEquals(listOf("checkpoint-1"), conversationTimelineProjection(only).rows.map { it.key })
    }

    @Test fun hiddenProtocolNeverBecomesConversationText() {
        val before = screen()
        val visible = snapshot(before)
        val protocol =
            visible.messages.single().copy(
                presentation =
                    MessagePresentationFact(
                        "protocol",
                        "turn",
                        1,
                        "ASSISTANT",
                        PresentationMessageKind.TOOL_CALLS,
                        false,
                    ),
                visibility = ConversationMessageVisibility.HIDDEN,
                content = "tool wire protocol",
            )
        val projected = projection.messagesFor(visible.copy(messages = visible.messages + protocol))
        assertEquals(listOf("message"), projected.map { it.id })
    }

    @Test fun corruptTurnStateFailsClosedAndTerminalTextDoesNotLeak() {
        val projected = projection.turnUiFor(ConversationTurnSnapshot("turn", "CORRUPT"), "old stream")
        assertEquals(TurnState.FAILED, projected.state)
        assertEquals(null, projected.streamingText)
        assertEquals(true, projected.retryable)
    }

    private fun snapshot(current: ChatScreenState) =
        ConversationHistorySnapshot(
            request = ConversationHistoryRequest.capture("s", current, 1),
            sessionId = "s",
            messages =
                listOf(
                    ConversationMessageSnapshot(
                        MessagePresentationFact("message", "turn", 0, "USER", PresentationMessageKind.TEXT, false),
                        ConversationMessageVisibility.CONVERSATION,
                        "Hello",
                    ),
                ),
        )

    private fun screenSnapshot(
        current: ChatScreenState,
        turn: ConversationTurnSnapshot?,
    ): ConversationScreenSnapshot {
        val request = ConversationScreenRequest.capture("s", current, 1)
        return ConversationScreenSnapshot(
            request,
            snapshot(current),
            ConversationSessionSnapshot(
                "s",
                "Session",
                null,
                null,
                false,
                false,
                null,
                null,
                SessionModelSelectionSnapshot(null, null, com.hilex.core.model.ReasoningEffort.OFF),
                ChatContextUsage(),
                emptyList(),
                false,
                false,
            ),
            turn,
            listOfNotNull(turn),
        )
    }

    private fun screen() =
        ChatScreenState(
            sessions = emptyList(),
            openSessionId = "s",
            selectedModel = null,
            messages = emptyList(),
            toolTimeline = emptyList(),
            activeTurn = null,
            pendingDisclosure = null,
            blockedReason = null,
            retryTargetTurnId = null,
        )
}
