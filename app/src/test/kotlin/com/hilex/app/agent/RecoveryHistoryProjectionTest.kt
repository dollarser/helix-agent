package com.hilex.app.agent

import com.hilex.core.agent.RecoveryInspectionIdentity
import com.hilex.core.storage.entity.MessageEntity
import com.hilex.core.storage.entity.TurnEntity
import org.junit.Assert.assertEquals
import org.junit.Test

class RecoveryHistoryProjectionTest {
    private val old = TurnEntity("old", "session", "INTERRUPTED", 1, 0, 1, null)
    private val inspection =
        old.copy(
            id = "inspection",
            recoveryFromTurnId = old.id,
            clientRequestId = RecoveryInspectionIdentity.requestId(old.id),
        )

    @Test
    fun partialBatchKeepsSettledCallsResultsAndAssistantText() {
        val history =
            fixture(
                row("1", old, "ASSISTANT", "TOOL_CALLS") to
                    """[
                {"id":"x","name":"read","arguments":"{}","assistantText":"checking"},
                {"id":"y","name":"read","arguments":"{}"}
                ]""",
                row("2", old, "TOOL", "TOOL_RESULT") to
                    """{"id":"y","tool":"read","status":"FAILED","summary":"missing"}""",
                row("3", old, "ASSISTANT", "TOOL_CALLS") to """[{"id":"y","name":"read","arguments":"{}"}]""",
                row("4", old, "ASSISTANT", "TOOL_CALLS") to
                    """[{"id":"z","name":"read","arguments":"{}","assistantText":"still checking"}]""",
            )
        val kept = project(history, "fresh")
        val messages =
            ChatHistoryBuilder.toModelMessagesStrict(
                kept.rows.map {
                    ChatHistoryBuilder.PersistedRow(it.turnId, it.role, it.kind, kept.contents[it.id], it.id)
                },
            )
        assertEquals(listOf("1", "2", "4"), kept.rows.map { it.id })
        assertEquals(listOf("y"), messages.first().toolCalls.map { it.id.value })
        assertEquals("y", messages[1].toolCallId?.value)
        assertEquals(listOf("checking", "[FAILED] missing", "still checking"), messages.map { it.text })
    }

    @Test
    fun inspectionPromptOnlyAppearsDuringItsOwnTurnForBothStoredForms() {
        for (kind in listOf("TEXT", RecoveryInspectionIdentity.PROMPT_KIND)) {
            val history =
                fixture(
                    row("1", old, "USER", "TEXT") to "same text",
                    row("2", inspection, "USER", kind) to "same text",
                    row("3", inspection, "USER", "TEXT") to "same text",
                    row("4", inspection, "ASSISTANT", "TEXT") to "answer",
                )
            assertEquals(listOf("1", "2", "3", "4"), project(history, inspection.id).rows.map { it.id })
            assertEquals(listOf("1", "3", "4"), project(history, "fresh").rows.map { it.id })
            val compacted = history.copy(rows = history.rows.drop(2))
            assertEquals(listOf("3", "4"), project(compacted, null).rows.map { it.id })
        }
    }

    private val successor = old.copy(id = "successor", state = "FAILED", recoveryFromTurnId = old.id)
    private val retry = old.copy(id = "retry", state = "RUNNING")

    private fun successorHistory() =
        fixture(
            row("1", old, "USER", "TEXT") to "original intent",
            row("2", old, "ASSISTANT", "TEXT") to "working",
            row("3", old, "ASSISTANT", "TOOL_CALLS") to
                """[{"id":"click","name":"click","arguments":"{\"x\":17,\"y\":31}"}]""",
            row("4", old, "TOOL", "TOOL_RESULT") to
                """{"id":"click","tool":"click","status":"SUCCEEDED","summary":"clicked"}""",
            row("5", successor, "USER", "TEXT") to "use the latest screen",
        )

    @Test
    fun successorHistoryDropsPredecessorExecutionProtocolButKeepsUserIntent() {
        val projected = project(successorHistory(), successor.id, predecessorId = old.id)
        assertEquals(listOf("1", "5"), projected.rows.map { it.id })
    }

    @Test
    fun retryOfFailedSuccessorKeepsLatestUserAndSuppressesPredecessorThroughBackfill() {
        val history = successorHistory()
        val currentCall = row("6", retry, "ASSISTANT", "TOOL_CALLS")
        val currentResult = row("7", retry, "TOOL", "TOOL_RESULT")
        val backfill =
            history.copy(
                rows = history.rows + listOf(currentCall, currentResult),
                contents =
                    history.contents +
                        mapOf(
                            "6" to """[{"id":"observe","name":"observe","arguments":"{}"}]""",
                            "7" to """{"id":"observe","tool":"observe","status":"SUCCEEDED","summary":"fresh"}""",
                        ),
            )
        for ((snapshot, continuation) in listOf(history to null, backfill to retry.id)) {
            val projected = project(snapshot, retry.id, retrySource = successor)
            val expected = if (continuation == null) listOf("1", "5") else listOf("1", "5", "6", "7")
            assertEquals(expected, projected.rows.map { it.id })
            val rows = ChatHistoryBuilder.rowsForTurn(projected.persistedRows(), successor.id, continuation)
            assertEquals(expected, rows.map { it.messageId })
            val messages = ChatHistoryBuilder.toModelMessagesStrict(rows)
            assertEquals("use the latest screen", messages[1].text)
        }
    }

    @Test
    fun ordinaryContinuationAndRetryPreserveSettledCallsAndArguments() {
        val history = successorHistory()
        val inputs = listOf(null, successor.copy(recoveryFromTurnId = null), successor.copy(state = "COMPLETED"))
        for (source in inputs) {
            val rows = project(history, retry.id, retrySource = source).persistedRows()
            assertEquals(history.persistedRows(), ChatHistoryBuilder.rowsForTurn(rows, source?.id, retry.id))
        }
    }

    @Test
    fun retryUsesOnlyDirectSameSessionRecoveryFactsWhileParentIsApplicable() {
        for (state in listOf("INTERRUPTED", "NEEDS_REVIEW")) {
            val id =
                RecoveryContextPolicy.historyPredecessorId(null, successor) {
                    assertEquals(old.id, it)
                    old.copy(state = state, recoveryFromTurnId = "earlier")
                }
            assertEquals(old.id, id)
        }
        for (parent in listOf(null, old.copy(state = "COMPLETED"), old.copy(sessionId = "other"))) {
            assertEquals(null, RecoveryContextPolicy.historyPredecessorId(null, successor) { parent })
        }
    }

    private fun ContextHistory.Snapshot.persistedRows() =
        rows.map {
            ChatHistoryBuilder.PersistedRow(it.turnId, it.role, it.kind, contents.getValue(it.id), it.id)
        }

    private fun project(
        history: ContextHistory.Snapshot,
        current: String?,
        predecessorId: String? = old.id.takeIf { current == inspection.id },
        retrySource: TurnEntity? = null,
    ) = RecoveryContextPolicy.projectHistory(
        history,
        current,
        RecoveryContextPolicy.historyPredecessorId(predecessorId, retrySource) { old.takeIf { turn -> turn.id == it } },
        retrySource?.id,
        history.rows
            .filter { it.turnId == inspection.id && it.id == "2" }
            .map { it.id }
            .toSet(),
    ) { old.state }

    private fun fixture(vararg entries: Pair<MessageEntity, String>) =
        ContextHistory.Snapshot(
            entries.map { it.first },
            null,
            entries.associate { it.first.id to it.second },
        )

    private fun row(
        id: String,
        turn: TurnEntity,
        role: String,
        kind: String,
    ) = MessageEntity(id, turn.sessionId, turn.id, role, kind, null, id.toLong())
}
