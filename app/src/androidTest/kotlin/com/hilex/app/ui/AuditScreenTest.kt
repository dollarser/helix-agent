package com.hilex.app.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.AnnotatedString
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hilex.app.AppContainer
import com.hilex.app.HelixApplication
import com.hilex.app.MainActivity
import com.hilex.app.diagnostics.DiagnosticArchives
import com.hilex.app.diagnostics.DiagnosticFilter
import com.hilex.app.test.approvalIdOf
import com.hilex.app.test.pendingApprovalIdsOn
import com.hilex.app.test.requireSessionApproval
import com.hilex.core.model.DispatchOutcomeCode
import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.ToolDispatchOutcome
import com.hilex.core.model.ToolName
import com.hilex.core.model.ToolOperationClass
import com.hilex.core.model.ToolVersion
import com.hilex.core.model.TurnState
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.Idempotency
import com.hilex.tools.framework.ToolDescriptor
import com.hilex.tools.framework.ToolExecutor
import com.hilex.tools.framework.ToolExecutorResult
import com.hilex.tools.framework.ToolOrigin
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.seconds

/**
 * HXA-036 audit log page (roadmap: 同任务交付审计日志页): real dispatches through the
 * production container (dispatcher + storage-backed sink) land as REDACTED rows; the page
 * lists them newest-first and filters by 会话 / 工具 / 风险 / 日期. The page never shows an
 * argument or output body: the sink stores an allowlisted payload and the record type has
 * no slot for content — asserted here by dispatching a call whose arguments carry a
 * distinctive marker and verifying the marker never reaches the audit page.
 */
@RunWith(AndroidJUnit4::class)
class AuditScreenTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    private lateinit var container: AppContainer
    private val sessionId = "audit-${UUID.randomUUID()}"
    private val turnId = "$sessionId-turn"

    /** A distinctive marker that must NEVER appear on the audit page. */
    private val secretMarker = "hxasecret-7f3a9c-marker"

    @Before
    fun setUp() {
        container = (composeRule.activity.application as HelixApplication).appContainer
        // Deterministic shell (HXA-059 arbitration: this class was the ONLY one without
        // the helper — every instrumentation run installs the app FRESH, so a
        // class-standalone rerun starts with the first-launch notice over the shell and
        // `open-navigation` is absent. The helper dismisses it and closes any stale
        // open session; the session is re-opened below AFTER the reset).
        composeRule.resetDeterministicUiState()
        // Seed the session row BEFORE opening it (the turn is seeded per-test, but the
        // session must exist when it is opened), and open it: since HXA-048 the chat
        // timeline is scoped to the OPEN session, and a different session can be left
        // open by other test classes (the app process survives across test classes within
        // one instrumentation run). Without this, the pending-card rows are filtered out
        // of `screen.value.toolTimeline`.
        // Same-turn denial is intentionally sticky. Each case models a fresh user action.
        val now = System.currentTimeMillis()
        container.storage.sessions.create(sessionId, "audit session", null, null, now)
        container.storage.requireSessionApproval(sessionId)
        container.storage.turns.start(turnId, sessionId, now)
        container.chatService.openSession(sessionId)
        // Register the audit-page test tool (L2) exactly once per process.
        val name = ToolName(AUDIT_TOOL_NAME)
        if (container.toolPipeline.registry.resolveLatest(name) == null) {
            val descriptor =
                ToolDescriptor(
                    name = name,
                    version = ToolVersion(1),
                    description = "audit page test tool",
                    inputSchema =
                        Json
                            .parseToJsonElement(
                                """{"type":"object","properties":{"path":{"type":"string"}},""" +
                                    """"required":["path"],"additionalProperties":false}""",
                            ).let { it as JsonObject },
                    outputSchema =
                        Json.parseToJsonElement("""{"type":"object"}""").let { it as JsonObject },
                    operationClass = ToolOperationClass.LOCAL_MUTATION,
                    timeout = 30.seconds,
                    maxOutputBytes = 4096L,
                    requiredCapabilities = emptySet(),
                    idempotency = Idempotency.NON_IDEMPOTENT,
                    executionTarget = ExecutionTargetType.LOCAL_ANDROID,
                    origin = ToolOrigin.BuiltInOrigin,
                )

            container.toolPipeline.registry.register(
                descriptor,
                object : ToolExecutor {
                    override fun execute(call: ExecutableToolCall): ToolExecutorResult =
                        ToolExecutorResult.Completed(buildJsonObject { put("ok", true) })
                },
            )
        }
    }

    @After
    fun settleAbandonedApprovals() {
        // Backstop: if the seeded dispatch's decision was never reached (an assertion died
        // between the dispatch and the deny), its dispatch stays BLOCKED in the broker,
        // holding an exclusive scheduler slot for the process lifetime — every later
        // dispatch in this process would then wait on admission forever (no approval
        // record: the "no pending approval record" cascade seen in the full developer
        // suite). Cancel any approval still pending on this class's seeded session and
        // wait for its dispatch to settle (CANCELLED) so the slot is free.
        container.storage.pendingApprovalIdsOn(sessionId).forEach { container.toolPipeline.broker.cancel(it) }
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline &&
            container.storage.pendingApprovalIdsOn(sessionId).isNotEmpty()
        ) {
            Thread.sleep(50)
        }
    }

    @Test
    fun auditPageShowsRedactedRowsAndFiltersByTool() {
        // Seed: one denied dispatch of the audit tool with a marker in its arguments.
        val callId = "audit-call-${System.nanoTime()}"
        seedDeniedDispatch(callId)

        composeRule.navigateTo("settings/audit")
        composeRule.onNodeWithTag("log-operations").performClick()

        awaitAuditRows()
        composeRule.onNodeWithTag("log-operation-filters").performClick()
        composeRule.onNodeWithTag("audit-filter-tool").performTextReplacement(AUDIT_TOOL_NAME)
        androidx.test.espresso.Espresso
            .closeSoftKeyboard()
        composeRule.onNodeWithTag("log-filter-done").performClick()
        composeRule.waitUntil(10_000) {
            val rows = auditRows()
            rows.isNotEmpty() && rows.all { nodeText(it).contains(AUDIT_TOOL_NAME) }
        }
        composeRule.onNodeWithTag("audit-history-keyword").performTextReplacement("tool.authorization_decided")
        androidx.test.espresso.Espresso
            .closeSoftKeyboard()
        val authorization = hasText("tool.authorization_decided") and hasText(callId, substring = true)
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodes(authorization).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNode(authorization).performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitUntil(10_000) {
            composeRule
                .onAllNodes(
                    androidx.compose.ui.test
                        .hasText("DENY", substring = true),
                ).fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithText(secretMarker, substring = true).assertDoesNotExist()
        androidx.test.espresso.Espresso
            .pressBack()
        composeRule.onNodeWithTag("audit-history-keyword").performTextReplacement(secretMarker)
        composeRule.waitUntil(10_000) {
            composeRule
                .onAllNodes(
                    androidx.compose.ui.test.hasText(
                        composeRule.activity.getString(com.hilex.app.R.string.log_browser_empty),
                    ),
                ).fetchSemanticsNodes()
                .isNotEmpty()
        }
        assertTrue(auditRows().isEmpty())
        androidx.test.espresso.Espresso
            .closeSoftKeyboard()
        composeRule.onNodeWithTag("log-operation-filters").performClick()
        composeRule.onNodeWithTag("audit-clear-filters").performClick()
        composeRule.onNodeWithTag("log-filter-done").performClick()
        awaitAuditRows()
    }

    @Test
    fun clearingLogsPreservesSessionAndRefreshesFilteredEvents() {
        val callId = "clear-log-${System.nanoTime()}"
        seedDeniedDispatch(callId)
        val turns = container.storage.turns
        val turn = turns.resolve(turnId)
        val now = System.currentTimeMillis()
        turns.updateState(turn, TurnState.INTERRUPTED, turn.stepCount, now, null)
        assertTrue(turns.collectResult(turnId, now))
        assertTrue(turnId !in turns.diagnosticProtectedOwners())
        composeRule.navigateTo("settings/audit")
        composeRule.onNodeWithTag("log-operations").performClick()
        composeRule.onNodeWithTag("audit-history-keyword").performTextReplacement(callId)
        androidx.test.espresso.Espresso
            .closeSoftKeyboard()
        composeRule.waitUntil(10_000) { auditRows().any { nodeText(it).contains(callId) } }
        composeRule.onNodeWithTag("log-more").performClick()
        composeRule.onNodeWithTag("diagnostic-storage-open").performClick()
        val clear = hasTestTag("diagnostic-storage-clear") and isEnabled()
        composeRule.waitUntil(10_000) { composeRule.onAllNodes(clear).fetchSemanticsNodes().isNotEmpty() }
        composeRule.onNode(clear).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        val confirm = hasTestTag("log-clear-confirm") and isEnabled()
        composeRule.waitUntil(10_000) { composeRule.onAllNodes(confirm).fetchSemanticsNodes().isNotEmpty() }
        composeRule.onNode(confirm).performClick()
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodes(hasTestTag("log-clear-result")).fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodes(clear).fetchSemanticsNodes().isNotEmpty()
        }
        val filter = DiagnosticFilter(sessionId = sessionId, toolCallId = callId)
        assertTrue(DiagnosticArchives.query(filter).entries.isEmpty())
        androidx.test.espresso.Espresso
            .pressBack()
        composeRule.waitUntil(10_000) {
            composeRule
                .onAllNodes(
                    androidx.compose.ui.test.hasText(
                        composeRule.activity.getString(com.hilex.app.R.string.log_browser_empty),
                    ),
                ).fetchSemanticsNodes()
                .isNotEmpty()
        }
        assertEquals(
            sessionId,
            container.storage.sessions
                .resolve(sessionId)
                .id,
        )
    }

    private fun awaitAuditRows() = composeRule.waitUntil(10_000) { auditRows().isNotEmpty() }

    private fun auditRows(): List<SemanticsNode> =
        composeRule
            .onAllNodes(SemanticsMatcher("all") { true }, true)
            .fetchSemanticsNodes()
            .filter { node ->
                (
                    if (node.config.contains(SemanticsProperties.TestTag)) {
                        node.config.get(SemanticsProperties.TestTag)
                    } else {
                        null
                    }
                )?.startsWith("log-entry-") == true
            }

    /** A row's own text plus all descendant text (the row's lines are child Text nodes). */
    private fun nodeText(node: SemanticsNode): String =
        node.config
            .getOrElse(SemanticsProperties.ContentDescription) { emptyList<String>() }
            .joinToString("") +
            node.config
                .getOrElse(SemanticsProperties.Text) { emptyList<AnnotatedString>() }
                .joinToString("") { it.text } +
            node.children.joinToString("") { nodeText(it) }

    /**
     * Seeds one denied dispatch of [AUDIT_TOOL_NAME] with the marker argument, through the
     * production per-call pipeline (persist the tool_call row with canonical args,
     * dispatch, settle). The session + turn rows must exist for the tool_calls foreign
     * keys; the dispatch runs on a worker thread (the broker blocks on the user's
     * decision, so this must never run on the test's main instrumentation thread).
     */
    private fun seedDeniedDispatch(callId: String) {
        val args = buildJsonObject { put("path", secretMarker) }
        container.toolPipeline.registry.resolveLatest(ToolName(AUDIT_TOOL_NAME))
            ?: error("audit tool not registered")
        val latch = CountDownLatch(1)
        val outcome = arrayOf<ToolDispatchOutcome?>(null)
        val thread =
            Thread {
                outcome[0] =
                    container.toolExecution.dispatchToolCall(
                        callId,
                        turnId,
                        AUDIT_TOOL_NAME,
                        args.toString(),
                    )
                latch.countDown()
            }
        thread.isDaemon = true
        thread.start()
        // Wait for the pending card, then deny it (the production broker polls at 500 ms).
        container.chatService.denyApproval(container.storage.approvalIdOf(callId))
        assertTrue("the dispatch must finish", latch.await(30, TimeUnit.SECONDS))
        assertEquals(DispatchOutcomeCode.APPROVAL_DENIED, (outcome[0] as? ToolDispatchOutcome.Denied)?.code)
        val observed =
            DiagnosticFilter(sessionId = sessionId, toolCallId = callId, event = "tool.authorization_decided")
        composeRule.waitUntil(10_000) { DiagnosticArchives.query(observed).entries.isNotEmpty() }
    }

    companion object {
        const val AUDIT_TOOL_NAME = "hxatest_auditrow"
    }
}
