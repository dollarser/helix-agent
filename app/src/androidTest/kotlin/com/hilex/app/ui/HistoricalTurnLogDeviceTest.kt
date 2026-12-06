package com.hilex.app.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.test.espresso.Espresso
import com.hilex.app.MainActivity
import com.hilex.app.R
import com.hilex.app.diagnostics.DiagnosticArchives
import com.hilex.app.diagnostics.DiagnosticFilter
import com.hilex.app.diagnostics.runObservationSink
import com.hilex.core.model.RunLogScope
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.model.TurnState
import com.hilex.core.policy.SessionPermissionConfig
import com.hilex.core.storage.HelixStorage
import com.hilex.core.storage.repository.ToolCallOrigin
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Rule
import org.junit.Test
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Production conversation, Room and log dialog; all persisted calls are synthetic, never executed. */
class HistoricalTurnLogDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun historicalMessageOpensOnlyItsOwnModelToolAndObservedDurations() {
        compose.resetDeterministicUiState()
        val container = compose.container()
        val storage = container.storage
        val session = "turn-log-${UUID.randomUUID()}"
        val older = Sample("$session-first", "fixture/archive-alpha", "read")
        val newer = Sample("$session-second", "fixture/archive-beta", "time_now")
        storage.sessions.create(session, "Historical log fixture", null, null, 1)
        try {
            storage.withTransaction {
                storage.sessionPermissionConfigs.setForSession(
                    session,
                    SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
                    1,
                )
                seed(storage, session, older)
                seed(storage, session, newer)
            }
            seedToolEvents(session, older)
            container.chatService.openSession(session)
            compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) {
                container.chatService.screen.value.messages
                    .any { it.id == newer.answer }
            }
            openFromMessage(older)
            checkCalls(older, newer)
            val model = storage.modelCalls.resolve(older.modelId)
            assertRowText(
                older.modelTag,
                duration(
                    R.string.turn_log_elapsed,
                    requireNotNull(model.settledAt) - model.createdAt,
                ),
            )
            assertMeasuredEvent(older, "tool.dispatch_started", duration(R.string.turn_log_queue, 11))
            assertMeasuredEvent(older, "tool.authorization_decided", duration(R.string.turn_log_approval, 137))
            assertMeasuredEvent(older, "tool.execution_finished", duration(R.string.turn_log_execution, 289))
            assertToolDurationsAbsent(older.toolTag)

            Espresso.pressBack()
            compose.onNodeWithTag("turn-log-list").assertDoesNotExist()
            openFromMessage(newer)
            checkCalls(newer, older)
            assertToolDurationsAbsent(newer.toolTag)
            Espresso.pressBack()
            openFromSettings(older)
            checkCalls(older, newer)
            assertMeasuredEvent(older, "tool.authorization_decided", duration(R.string.turn_log_approval, 137))
        } finally {
            container.chatService.closeSession()
            DiagnosticArchives.clear(DiagnosticFilter(sessionId = session))
            storage.deleteSessionPermanently(session)
        }
    }

    @Test fun settingsSessionBrowserSeparatesSessionsAndOpensEachSummarizedTurn() {
        compose.resetDeterministicUiState()
        val storage = compose.container().storage
        val key = UUID.randomUUID().toString()
        val first = "$key-a"
        val second = "$key-b"
        val firstTitle = "Archive alpha $key"
        val secondTitle = "Archive beta $key"
        val older = Sample("$first-1", "fixture/older", "read")
        val newer = Sample("$first-2", "fixture/newer", "time_now")
        val separate = Sample("$second-1", "fixture/separate", "write")
        storage.withTransaction {
            for ((id, title) in listOf(first to firstTitle, second to secondTitle)) {
                storage.sessions.create(id, title, null, null, System.currentTimeMillis())
                storage.sessionPermissionConfigs.setForSession(
                    id,
                    SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
                    1,
                )
            }
            seed(storage, first, older)
            seed(storage, first, newer)
            seed(storage, second, separate)
            storage.sessions.archive(first, System.currentTimeMillis())
        }
        try {
            compose.navigateTo(SETTINGS_AUDIT_ROUTE)
            whileArchiveReadIsBlocked {
                compose.onNodeWithTag("log-browse-sessions").assertIsDisplayed().performClick()
                compose.onNodeWithTag("session-log-query").assertDoesNotExist()
                compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) {
                    compose.onAllNodesWithTag("session-log-pick-$first").fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithTag("session-log-pick-$first").assertIsDisplayed().performClick()
            }
            openSummarizedTurn(first, older)
            openSummarizedTurn(first, newer)
            assertDialogListOmits(separate.sessionTurnTag)

            Espresso.pressBack()
            pickSession(secondTitle, second, first)
            openSummarizedTurn(second, separate)
            assertDialogListOmits(older.sessionTurnTag)
            assertDialogListOmits(newer.sessionTurnTag)
        } finally {
            storage.deleteSessionPermanently(first)
            storage.deleteSessionPermanently(second)
        }
    }

    private fun whileArchiveReadIsBlocked(action: () -> Unit) =
        runBlocking {
            val locked = CompletableDeferred<Unit>()
            val release = CountDownLatch(1)
            launch(Dispatchers.IO) {
                DiagnosticArchives.export(DiagnosticFilter(through = 0), checkpoint = {
                    locked.complete(Unit)
                    check(release.await(2 * ASYNC_UI_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS))
                }) {}
            }
            try {
                withTimeout(ASYNC_UI_TIMEOUT_MILLIS) { locked.await() }
                action()
            } finally {
                release.countDown()
            }
        }

    @Test fun deletedSessionIsSelectableByItsRetainedIdWithoutTitleOrMessageExcerpt() {
        compose.resetDeterministicUiState()
        val container = compose.container()
        val storage = container.storage
        val key = UUID.randomUUID().toString()
        val session = "deleted-$key"
        val title = "Private session title $key"
        val sample = Sample("$session-turn", "fixture/deleted", "read")
        storage.sessions.create(session, title, null, null, 1)
        try {
            storage.withTransaction {
                storage.sessionPermissionConfigs.setForSession(
                    session,
                    SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
                    1,
                )
                seed(storage, session, sample)
            }
            seedToolEvents(session, sample)
            compose.navigateTo(SETTINGS_AUDIT_ROUTE)
            compose.onNodeWithTag("log-browse-sessions").performClick()
            compose.onNodeWithTag("session-log-search").performClick()
            compose.onNodeWithTag("session-log-query").performTextReplacement(title)
            Espresso.closeSoftKeyboard()
            compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) {
                compose.onAllNodesWithTag("session-log-pick-$session").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("session-log-pick-$session").performClick()
            awaitSessionDetail(session)
            compose.onNode(hasText(title) and hasAnyAncestor(isDialog())).assertIsDisplayed()
            dialogList.performScrollToNode(hasText(sample.question, substring = true))
            val close = hasText(compose.activity.getString(com.hilex.feature.conversation.R.string.files_close))
            compose.onNode(close and hasAnyAncestor(isDialog())).performClick()
            compose.onNodeWithTag("session-log-query").assertIsDisplayed()
            compose.onNode(close and hasAnyAncestor(isDialog())).performClick()

            container.privacyDeletionService.deleteSession(session)
            org.junit.Assert.assertNull(storage.sessions.find(session))
            org.junit.Assert.assertNull(storage.turns.find(sample.id))
            assertDeletedSessionArchive(session, title, sample)
        } finally {
            DiagnosticArchives.clear(DiagnosticFilter(sessionId = session))
            if (storage.sessions.find(session) != null) storage.deleteSessionPermanently(session)
        }
    }

    private fun assertDeletedSessionArchive(
        session: String,
        title: String,
        sample: Sample,
    ) {
        compose.onNodeWithTag("log-browse-sessions").performClick()
        val row = hasTestTag("session-log-pick-$session")
        compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) { compose.onAllNodes(row).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("session-log-query").assertDoesNotExist()
        compose.onNode(row and hasText(compose.activity.getString(R.string.session_log_missing))).assertIsDisplayed()
        compose.onNode(row and hasText(session)).assertDoesNotExist()
        compose.onNode(hasText(title, substring = true), useUnmergedTree = true).assertDoesNotExist()
        compose.onNode(row).performClick()
        val missing = hasText(compose.activity.getString(R.string.session_log_missing)) and hasAnyAncestor(isDialog())
        compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) { compose.onAllNodes(missing).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasText(title, substring = true), useUnmergedTree = true).assertDoesNotExist()
        compose.onNode(hasText(sample.question, substring = true), useUnmergedTree = true).assertDoesNotExist()
        assertMeasuredEvent(sample, "tool.authorization_decided", duration(R.string.turn_log_approval, 137))
        assertDialogListOmits(sample.sessionTurnTag)
        val retained = DiagnosticArchives.query(DiagnosticFilter(sessionId = session, toolCallId = sample.toolId))
        org.junit.Assert.assertEquals(3, retained.entries.size)
        for (entry in retained.entries) {
            val detail = requireNotNull(DiagnosticArchives.detail(entry.id))
            org.junit.Assert.assertFalse(detail.contains(title))
            org.junit.Assert.assertFalse(detail.contains(sample.question))
        }
    }

    @Test fun currentConversationOpensItsSessionLogDirectly() {
        compose.resetDeterministicUiState()
        val container = compose.container()
        val storage = container.storage
        val session = "current-log-${UUID.randomUUID()}"
        val turn = Sample("$session-turn", "fixture/current", "read")
        storage.withTransaction {
            storage.sessions.create(session, "Current log fixture", null, null, 1)
            storage.sessionPermissionConfigs.setForSession(
                session,
                SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
                1,
            )
            seed(storage, session, turn)
        }
        try {
            container.chatService.openSession(session)
            compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) {
                container.chatService.screen.value.messages.any {
                    it.id ==
                        turn.answer
                }
            }
            compose.onNodeWithTag("chat-conversation-details").performClick()
            compose.onNodeWithTag("chat-session-log-open").performScrollTo().performClick()
            openSummarizedTurn(session, turn)
            Espresso.pressBack()
            compose.onNodeWithTag("chat-timeline").assertIsDisplayed()
            compose.onNodeWithTag("session-log-query").assertDoesNotExist()
        } finally {
            container.chatService.closeSession()
            storage.deleteSessionPermanently(session)
        }
    }

    private fun pickSession(
        title: String,
        id: String,
        excluded: String,
    ) {
        compose.onNodeWithTag("session-log-search").performClick()
        compose.onNodeWithTag("session-log-query").assertIsDisplayed().performTextReplacement(title)
        Espresso.closeSoftKeyboard()
        val tag = "session-log-pick-$id"
        compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) {
            compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() &&
                compose.onAllNodesWithTag("session-log-pick-$excluded").fetchSemanticsNodes().isEmpty()
        }
        compose.onNodeWithTag(tag).assertIsDisplayed().performClick()
    }

    private val dialogList get() = compose.onNode(hasScrollToIndexAction() and hasAnyAncestor(isDialog()))

    private fun awaitSessionDetail(session: String) {
        val identity = hasTestTag("session-title-$session") and hasAnyAncestor(isDialog())
        compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) {
            compose.onAllNodes(identity).fetchSemanticsNodes().isNotEmpty() &&
                compose.onAllNodesWithTag("session-log-query").fetchSemanticsNodes().isEmpty()
        }
    }

    private fun openSummarizedTurn(
        session: String,
        sample: Sample,
    ) {
        awaitSessionDetail(session)
        val row = hasTestTag(sample.sessionTurnTag)
        val summary = hasText(sample.question, substring = true) and hasAnyAncestor(row)
        dialogList.performScrollToNode(row)
        compose.onNode(summary, useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithTag(sample.sessionTurnTag).performClick()
        awaitTurnLog(sample)
        assertRowText(sample.modelTag, sample.model)
        assertRowText(sample.toolTag, compose.activity.getString(R.string.turn_log_tool, sample.tool))
        Espresso.pressBack()
        awaitSessionDetail(session)
    }

    private fun assertDialogListOmits(tag: String) {
        val failure =
            org.junit.Assert.assertThrows(AssertionError::class.java) {
                dialogList.performScrollToNode(hasTestTag(tag))
            }
        val message = failure.message.orEmpty()
        check(
            message.contains("No node found that matches") && message.contains(tag),
        ) { "Unexpected scroll failure: $failure" }
    }

    private fun assertToolDurationsAbsent(toolTag: String) {
        // Room call rows must not borrow producer timings, even when archive events exist.
        compose.onNodeWithTag("turn-log-list").performScrollToNode(hasTestTag(toolTag))
        listOf(
            R.string.turn_log_queue,
            R.string.turn_log_policy,
            R.string.turn_log_approval,
            R.string.turn_log_execution,
            R.string.turn_log_total,
        ).forEach { label ->
            val prefix = compose.activity.getString(label, "MARK").substringBefore("MARK")
            check(prefix.isNotBlank())
            val rowText = hasText(prefix, substring = true) and hasAnyAncestor(hasTestTag(toolTag))
            compose.onNode(rowText, useUnmergedTree = true).assertDoesNotExist()
        }
    }

    private fun openFromSettings(sample: Sample) {
        compose.navigateTo(SETTINGS_AUDIT_ROUTE)
        compose.onNodeWithTag("log-search-query").performTextReplacement(sample.id)
        Espresso.closeSoftKeyboard()
        compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) {
            compose.onAllNodesWithTag("log-open-matching-turn").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("log-open-matching-turn").assertIsDisplayed().performClick()
        awaitTurnLog(sample)
    }

    private fun openFromMessage(sample: Sample) {
        val toggle = "chat-message-toggle-${sample.answer}"
        val entry = "chat-turn-log-${sample.answer}"
        val timeline = compose.onNodeWithTag("chat-timeline")
        timeline.performScrollToNode(hasTestTag(toggle))
        compose.onNodeWithTag(toggle).assertIsDisplayed().performClick()
        timeline.performScrollToNode(hasTestTag(entry))
        compose.onNodeWithTag(entry).assertIsDisplayed().performClick()
        awaitTurnLog(sample)
    }

    private fun awaitTurnLog(sample: Sample) {
        compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) {
            compose.onAllNodesWithTag(sample.modelTag).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun assertMeasuredEvent(
        sample: Sample,
        event: String,
        measured: String,
    ) {
        dialogList.performScrollToNode(hasText(compose.activity.getString(R.string.log_producer_events)))
        compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) {
            compose
                .onAllNodes(
                    hasTestTag("log-entry-0") and hasAnyAncestor(isDialog()),
                ).fetchSemanticsNodes()
                .isNotEmpty()
        }
        val tool = compose.activity.getString(R.string.event_tool_call_id, sample.toolId)
        val row = hasText(event) and hasText(tool) and hasText(measured) and hasAnyAncestor(isDialog())
        dialogList.performScrollToNode(row)
        compose.onNode(row).assertIsDisplayed()
    }

    private fun seedToolEvents(
        session: String,
        sample: Sample,
    ) {
        val scope = RunLogScope(session, sample.id, sample.modelId, sample.toolId, toolName = sample.tool)
        for ((event, field, millis) in listOf(
            Triple("tool.dispatch_started", "queueMs", 11),
            Triple("tool.authorization_decided", "approvalWaitMs", 137),
            Triple("tool.execution_finished", "durationMs", 289),
        )) {
            runObservationSink.record(scope, event, buildJsonObject { put(field, millis) }, false)
        }
        compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) {
            DiagnosticArchives.query(DiagnosticFilter(sessionId = session, toolCallId = sample.toolId)).entries.size ==
                3
        }
    }

    private fun checkCalls(
        selected: Sample,
        other: Sample,
    ) {
        assertRowText(selected.modelTag, selected.model)
        assertRowText(selected.toolTag, compose.activity.getString(R.string.turn_log_tool, selected.tool))
        assertDialogListOmits(other.modelTag)
        assertDialogListOmits(other.toolTag)
    }

    private fun assertRowText(
        tag: String,
        text: String,
    ) {
        val match = hasText(text) and hasAnyAncestor(hasTestTag(tag))
        compose.onNodeWithTag("turn-log-list").performScrollToNode(match)
        compose.onNode(match, useUnmergedTree = true).assertIsDisplayed()
    }

    private fun duration(
        label: Int,
        millis: Long,
    ) = compose.activity.getString(label, compose.activity.getString(R.string.turn_log_millis, millis))

    private data class Sample(
        val id: String,
        val model: String,
        val tool: String,
    ) {
        val question = "Question about $tool"
        val sessionTurnTag = "session-log-turn-$id"
        val answer = "$id-answer"
        val modelId = "$id-model"
        val toolId = "$id-tool"
        val modelTag = "turn-log-model-$modelId"
        val toolTag = "turn-log-tool-$toolId"
    }

    private fun seed(
        storage: HelixStorage,
        session: String,
        sample: Sample,
    ) {
        val now = System.currentTimeMillis()
        var turn = storage.turns.start(sample.id, session, now)
        for (state in listOf(TurnState.BUILDING_CONTEXT, TurnState.WAITING_MODEL, TurnState.RECEIVING_MODEL)) {
            turn = storage.turns.updateState(turn, state, 0, null, null)
        }
        storage.messages.append(
            "${sample.id}-user",
            session,
            sample.id,
            "USER",
            "TEXT",
            sample.question,
        )
        val call = storage.modelCalls.append(sample.modelId, sample.id, """{"model":"${sample.model}"}""", "RUNNING")
        storage.modelCalls.update(call, "COMPLETED", null, null)
        // Same provider callId in both turns; a log must use the durable tool row identity.
        storage.toolCalls.append(
            sample.toolId,
            sample.id,
            "provider-call",
            sample.tool,
            "1",
            "{}",
            "COMPLETED",
            origin = ToolCallOrigin(call.id, 0),
        )
        storage.messages.append(sample.answer, session, sample.id, "ASSISTANT", "TEXT", "Answer about ${sample.tool}")
        storage.turns.updateState(turn, TurnState.COMPLETED, 1, now + 462, null)
    }
}
