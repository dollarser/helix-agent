package com.hilex.app.knowledge

import com.hilex.app.HelixApplication
import com.hilex.app.provider.BuiltInModel
import com.hilex.core.model.AgentMode
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.model.TurnState
import com.hilex.core.policy.SessionPermissionConfig
import com.hilex.core.storage.knowledge.KnowledgeNote
import com.hilex.feature.conversation.input.ChatSubmission
import com.hilex.feature.conversation.input.ChatSubmissionOutcome
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import java.util.UUID

internal suspend fun verifyLiveNoteRename(
    app: HelixApplication,
    watch: (String) -> () -> Boolean,
) {
    val c = app.awaitAppContainer()
    val chat = c.chatService
    val notes = app.knowledge.noteService
    val access = app.knowledge.agentAccess
    val previous = access.enabled.value
    val session = chat.createSession("Synthetic note title", BuiltInModel.PROVIDER_ID, BuiltInModel.MODEL_ID)
    val id = UUID.randomUUID().toString()
    val body = "Synthetic unchanged note body."
    try {
        c.storage.sessionPermissionConfigs.setForSession(
            session,
            SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
            System.currentTimeMillis(),
        )
        access.setEnabled(true)
        chat.openSession(session)
        withTimeout(10_000) { chat.screen.first { it.openSessionId == session } }
        chat.setMode(AgentMode.CHAT)
        chat.setChatToolsEnabled(true)
        repeat(2) { index ->
            val title = "Synthetic-${UUID.randomUUID()}"
            if (index == 0) {
                val now = System.currentTimeMillis()
                notes.saveNew(KnowledgeNote(id, title, body, now, now), title, body, false)
            } else {
                notes.save(requireNotNull(notes.get(id)), title, body, false)
            }
            val delivered = watch(title)
            verifyTitleTurn(app, session, id, title)
            assertTrue("Fresh title enters the wire only after retrieval", delivered())
        }
    } finally {
        c.storage.turns
            .listBySession(session)
            .forEach { chat.stopTurn(it.id) }
        chat.closeSession()
        access.setEnabled(previous)
        notes.get(id)?.let { notes.management.remove(it) }
        c.storage.deleteSessionPermanently(session)
    }
}

private suspend fun verifyTitleTurn(
    app: HelixApplication,
    session: String,
    id: String,
    title: String,
) {
    val c = app.awaitAppContainer()
    val chat = c.chatService
    val request =
        ChatSubmission(
            session,
            0,
            UUID.randomUUID().toString(),
            "Read the current title directly with knowledge_read, kind note, id $id. " +
                "Use tools_search to discover knowledge_read if needed. " +
                "Return only the exact title from this fresh read.",
        )
    val outcome = chat.sendSubmission(request).await().outcome
    val accepted =
        if (outcome is ChatSubmissionOutcome.PendingConfirmation) {
            chat.confirmSubmission(request).await().outcome
        } else {
            outcome
        } as ChatSubmissionOutcome.Accepted
    val turn = accepted.turnId
    withTimeout(180_000) {
        while (!TurnState
                .valueOf(
                    c.storage.turns
                        .resolve(turn)
                        .state,
                ).isTerminal
        ) {
            delay(100)
        }
    }
    assertEquals(
        "COMPLETED",
        c.storage.turns
            .resolve(turn)
            .state,
    )
    val reads =
        c.storage.toolCalls
            .listByTurn(turn)
            .filter { it.name == "knowledge_read" }
    assertTrue("Expected a fresh knowledge_read", reads.isNotEmpty())
    val call = reads.last()
    assertEquals(id, JSONObject(call.argsJson).getString("id"))
    val result = requireNotNull(c.storage.toolResults.byToolCall(call.id))
    assertTrue(result.verified)
    assertEquals(title, JSONObject(requireNotNull(c.storage.toolResults.readContent(result))).getString("title"))
    val reply =
        c.storage.messages
            .byTurn(turn)
            .last { it.role == "ASSISTANT" && it.kind == "TEXT" }
    assertTrue(
        "Assistant returned current title",
        c.storage.messages
            .readContent(reply)
            ?.trim() == title,
    )
}
