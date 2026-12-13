package com.hilex.app

import com.hilex.core.model.AgentMode
import com.hilex.core.model.TurnBudgets
import com.hilex.feature.conversation.application.ChatService
import com.hilex.feature.conversation.input.ChatSubmission
import com.hilex.feature.conversation.input.ChatSubmissionOutcome
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import java.util.UUID

/**
 * Test-only typed chat entry; production code has no text-only send shortcut.
 *
 * Mirrors the production `send()` default (`ChatService`: `ChatSubmission(session.id, 0,
 * idGenerator(), text, staged.map { it.artifactId })`): the submission must carry the live
 * staged attachment ids. `ChatService.admitSubmission` refuses any submission whose
 * `attachmentIds` differ from the staged list with `ATTACHMENTS_CHANGED`, so a helper that
 * left them empty silently rejected every attachment send and no egress disclosure ever
 * appeared.
 */
internal fun ChatService.sendTestMessage(
    sessionId: String,
    text: String,
) {
    sendSubmission(testSubmission(sessionId, text))
}

/** Fresh live fixture sessions expect admission, not a queued or rejected submission. */
internal suspend fun ChatService.submitLiveTestMessage(
    sessionId: String,
    text: String,
): String {
    val outcome = sendSubmission(testSubmission(sessionId, text)).await().outcome
    check(outcome is ChatSubmissionOutcome.Accepted) { "Unexpected live submission: ${outcome::class.simpleName}" }
    return outcome.turnId
}

private fun ChatService.testSubmission(
    sessionId: String,
    text: String,
) = ChatSubmission(sessionId, 0, UUID.randomUUID().toString(), text, screen.value.pendingAttachments.map { it.id })

internal fun ChatService.sendTestMessage(text: String) {
    val sessionId = requireNotNull(screen.value.openSessionId) { "test chat session is not open" }
    sendTestMessage(sessionId, text)
}

/** Wait for this fixture's asynchronous projection/configuration before admitting its input. */
internal suspend fun ChatService.openTestSessionControl(
    sessionId: String,
    mode: AgentMode,
    budgets: TurnBudgets? = null,
) {
    openSession(sessionId)
    var phase = "session"
    try {
        withTimeout(10_000) {
            screen.first { it.openSessionId == sessionId }
            phase = "configuration"
            setMode(mode)
            if (budgets != null) setTurnBudgets(budgets)
            runControl.first { it.mode == mode && (budgets == null || it.budgets == budgets) }
        }
    } catch (timeout: TimeoutCancellationException) {
        println(
            "TEST_SESSION_CONTROL_TIMEOUT phase=$phase sessionMatches=${screen.value.openSessionId == sessionId} " +
                "mode=${runControl.value.mode} expectedMode=$mode budgetsMatch=${runControl.value.budgets == budgets}",
        )
        throw timeout
    }
}
