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

    private fun project(
        history: ContextHistory.Snapshot,
        current: String?,
    ) = RecoveryContextPolicy.projectHistory(
        history,
        current,
        setOfNotNull(old.id.takeIf { current == inspection.id }),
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
