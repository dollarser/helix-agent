package com.hilex.app.chat

import android.content.Context
import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hilex.app.HelixApplication
import com.hilex.app.agent.ChatHistoryBuilder
import com.hilex.app.composition.ConversationComposition
import com.hilex.app.infrastructure.agent.RoomGoalRoundAllowance
import com.hilex.app.infrastructure.chat.AttachmentStagingSupport
import com.hilex.app.internal.InMemoryLineStore
import com.hilex.app.language.AppLanguage
import com.hilex.app.language.AppLanguageStore
import com.hilex.app.profile.SafetyProfileStore
import com.hilex.app.provider.ArtifactVisionImageSource
import com.hilex.app.provider.ProviderFactory
import com.hilex.app.provider.ProviderService
import com.hilex.app.provider.ProviderTestStatusStore
import com.hilex.app.sendTestMessage
import com.hilex.app.test.ForegroundDeviceTestHost
import com.hilex.app.test.registeredFixtureToolName
import com.hilex.app.vision.BoundImageAccess
import com.hilex.app.vision.ToolVisionConsent
import com.hilex.core.model.AgentMode
import com.hilex.core.model.ModelRole
import com.hilex.core.model.ProviderProtocol
import com.hilex.core.model.SafetyProfile
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.model.SystemClock
import com.hilex.core.model.TurnState
import com.hilex.core.model.VisionLimits
import com.hilex.core.policy.SessionPermissionConfig
import com.hilex.core.storage.HelixStorage
import com.hilex.core.storage.content.FileContentStore
import com.hilex.core.storage.entity.transportIdentity
import com.hilex.core.storage.repository.ProviderConfigSpec
import com.hilex.core.workspace.FileScopePath
import com.hilex.core.workspace.ScopeRootResolver
import com.hilex.core.workspace.WorkspaceArtifactStore
import com.hilex.feature.conversation.application.ChatService
import com.hilex.feature.conversation.application.attachment.AttachmentContext
import com.hilex.feature.conversation.input.ChatSubmission
import com.hilex.feature.conversation.input.ChatSubmissionOutcome
import com.hilex.feature.conversation.presentation.ChatImageRef
import com.hilex.feature.files.AttachmentImporter
import com.hilex.feature.files.SafImportPipeline
import com.hilex.feature.files.SafSourceMetadata
import com.hilex.feature.files.SafSourceOpener
import com.hilex.provider.api.CapabilitySource
import com.hilex.provider.api.CredentialLookup
import com.hilex.provider.api.ModelProvider
import com.hilex.provider.api.ProviderCapabilities
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolExecutor
import com.hilex.tools.framework.ToolExecutorResult
import com.hilex.tools.framework.ToolRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Base64
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import com.hilex.feature.conversation.R as ConversationR

/**
 * HXA-056: the fixture-based attachment E2E (roadmap §9A: "固定 fixture 完成纯文本与图片附件
 * 消息的发送、流式回复、Tool Loop、历史恢复和诊断脱敏回归"). The model is a SCRIPTED OpenAI
 * Chat Completions SSE wire ([ScriptedSseWire]): the REAL production adapter parses it, so
 * every test drives the full production path — ChatService → ProviderService → protocol
 * adapter → wire — with a deterministic offline model. The real vision endpoint smoke is a
 * separate environment-documented step and never substitutes these fixtures.
 *
 * The image path runs the REAL [ArtifactVisionImageSource] (session-bound app-private
 * artifacts + the containment workspace): a staged image is normalized on-device and only
 * the normalized artifact's verified bytes may reach the recorded request.
 */
@RunWith(AndroidJUnit4::class)
class AttachmentE2eDeviceTest : ForegroundDeviceTestHost() {
    companion object {
        private const val SESSION_ID = "session-e2e"
        private const val PROVIDER_ID = "prov-e2e"
        private const val SCOPE_ID = "app"
        private const val URI_KEY = "content://fake/share/1"
        private const val AWAIT_TIMEOUT_MILLIS = 30_000L
        private const val POLL_MILLIS = 25L
        private const val SETTLE_MILLIS = 300L

        /** The stable unsupported-type refusal (HXA-049/056 closed boundary). */
        const val UNSUPPORTED_TEXT = "不是受支持的类型"
    }

    /** The fake SAF uri -> the local file it serves (the uri is never a real path). */
    private val sourceFiles = HashMap<String, File>()
    private var disableProviderReplay = false
    private val copyExecutions = AtomicInteger()
    private val fixturePipelines = HashMap<HelixStorage, com.hilex.app.tool.ToolPipeline>()

    @Test
    fun goalContinueUsesTheRealModelBoundaryAndPersistsLifetimeUsage() {
        val fixture = newFixture(vision = false)
        try {
            await(fixture, "session opens") { fixture.service.screen.value.openSessionId == SESSION_ID }
            val goalId = fixtureGoal(fixture, maxGoalRounds = 1)
            fixture.wire.script(sseResponse(textAnswerStream("first")), sseResponse(textAnswerStream("second")))
            fixture.service.continueGoal(goalId, "First check")
            // One human wake plus one automatic round; cumulative usage is accounting,
            // while the automatic round allowance bounds this scripted journey.
            await(fixture, "continuous Goal exhausts its automatic round allowance") {
                fixture.wire.callCount == 2 && turnIsTerminal(fixture) &&
                    fixture.storage.goals
                        .resolve(goalId)
                        .state == "BLOCKED"
            }
            assertEquals(
                2,
                fixture.storage.goals
                    .resolve(goalId)
                    .modelCalls,
            )
            assertEquals(
                28L,
                fixture.storage.goals
                    .resolve(goalId)
                    .totalTokens,
            )
            assertEquals(
                2,
                fixture.storage.goalRuns
                    .listByGoal(goalId)
                    .size,
            )
            fixture.storage.goalRuns.listByGoal(goalId).forEach { run ->
                assertEquals(1, run.modelCalls)
                assertEquals(14L, run.tokens)
                assertNotNull(run.endedAt)
            }
            assertEquals(1, RoomGoalRoundAllowance(fixture.storage).used(goalId))
            assertEquals(
                "BLOCKED(round-limit)",
                fixture.storage.goals
                    .resolve(goalId)
                    .finishReason,
            )
            fixture.service.continueGoal(goalId, "No remaining automatic rounds")
            await(
                fixture,
                "round-exhausted Goal refuses Continue",
            ) { fixture.service.screen.value.blockedReason != null }
            assertEquals(2, fixture.wire.callCount)
        } finally {
            settleAndClose(fixture)
        }
    }

    @Test
    fun stoppedGoalStreamRetainsItsPreTransportReservation() {
        val fixture = newFixture(vision = false)
        try {
            await(fixture, "session opens") { fixture.service.screen.value.openSessionId == SESSION_ID }
            val goalId = fixtureGoal(fixture)
            fixture.wire.script(
                stalledResponse(
                    "data: {\"choices\":[{\"index\":0,\"delta\":{\"content\":\"partial\"}," +
                        "\"finish_reason\":null}]}\n\n",
                ),
            )
            fixture.service.continueGoal(goalId, "Check slowly")
            await(fixture, "Goal stream reaches transport") { fixture.wire.callCount == 1 }
            val run =
                fixture.storage.goalRuns
                    .listByGoal(goalId)
                    .single()
            val held =
                fixture.storage.goalUsageReservations
                    .pendingForRun(run.id)
                    .single { it.kind == "MODEL" }
            assertTrue(held.reservedTokens > 0)
            fixture.service.stop()
            await(fixture, "cancelled Goal settles") { turnIsTerminal(fixture) }
            assertEquals(
                "INTERRUPTED",
                fixture.storage.goalUsageReservations
                    .byId(held.id)
                    ?.state,
            )
            assertEquals(
                held.reservedTokens,
                fixture.storage.goals
                    .resolve(goalId)
                    .totalTokens,
            )
            assertEquals(
                1,
                fixture.storage.goals
                    .resolve(goalId)
                    .modelCalls,
            )
            assertEquals(1, fixture.wire.callCount)
        } finally {
            settleAndClose(fixture)
        }
    }

    @Test
    fun goalAttachmentConfirmationKeepsItsGoalBinding() {
        val fixture = newFixture(vision = false)
        try {
            await(fixture, "session opens") { fixture.service.screen.value.openSessionId == SESSION_ID }
            val goalId = fixtureGoal(fixture, maxGoalRounds = 1)
            stageTextAttachment(fixture, "Synthetic Goal input")
            fixture.wire.script(
                sseResponse(textAnswerStream("checked")),
                sseResponse(textAnswerStream("checked again")),
            )
            fixture.service.continueGoal(goalId, "Check attachment")
            await(fixture, "Goal attachment disclosure") { fixture.service.screen.value.pendingDisclosure != null }
            assertTrue(
                fixture.storage.goalRuns
                    .listByGoal(goalId)
                    .isEmpty(),
            )
            assertEquals(0, fixture.wire.callCount)
            fixture.service.confirmSend()
            await(fixture, "confirmed Goal settles both bounded rounds") {
                turnIsTerminal(fixture) && fixture.storage.goals
                    .resolve(goalId)
                    .state == "BLOCKED"
            }
            val turns = fixture.storage.turns.listBySession(SESSION_ID)
            assertEquals(2, turns.size)
            val turn = turns.minBy { it.startedAt }
            val binding = requireNotNull(fixture.storage.goalTurnBindings.byTurn(turn.id))
            assertEquals(
                goalId,
                fixture.storage.goalRuns
                    .resolve(binding.runId)
                    .goalId,
            )
            assertEquals(
                2,
                fixture.storage.goals
                    .resolve(goalId)
                    .modelCalls,
            )
            turns.forEach {
                val linked = requireNotNull(fixture.storage.goalTurnBindings.byTurn(it.id))
                assertEquals(
                    goalId,
                    fixture.storage.goalRuns
                        .resolve(linked.runId)
                        .goalId,
                )
            }
            assertEquals(2, fixture.wire.callCount)
        } finally {
            settleAndClose(fixture)
        }
    }

    @Test
    fun newDraftRetiresOnlyTheDepartedConfirmationAndAcceptsFreshInput() {
        val fixture = newFixture(vision = false)
        try {
            stageTextAttachment(fixture, "local only")
            sendToDisclosure(fixture)
            val service = fixture.service
            val old = requireNotNull(service.screen.value.disclosureSubmission)
            runBlocking {
                assertNull(service.newGlobalDraft(SESSION_ID) { false })
                assertEquals(old, service.screen.value.disclosureSubmission)
                val draft = requireNotNull(service.newGlobalDraft(SESSION_ID))
                await(fixture, "new composer opens") { service.screen.value.openSessionId == draft }
                assertNull(service.screen.value.pendingDisclosure)
                val stale = service.confirmSubmission(old).await()
                assertEquals(ChatSubmissionOutcome.Rejected("CONFIRMATION_CHANGED"), stale.outcome)
                fixture.wire.script(sseResponse(textAnswerStream("fresh reply")))
                val fresh = ChatSubmission(draft, 0, UUID.randomUUID().toString(), old.text)
                val receipt = service.sendSubmission(fresh).await()
                val outcome = receipt.outcome
                assertTrue(
                    "$outcome",
                    outcome is ChatSubmissionOutcome.Accepted || outcome is ChatSubmissionOutcome.Enqueued,
                )
                await(fixture, "fresh request completes") {
                    fixture.storage.turns
                        .listBySession(draft)
                        .singleOrNull()
                        ?.state == TurnState.COMPLETED.name
                }
                service.sendSubmission(fresh).await()
                assertEquals(
                    1,
                    fixture.storage.turns
                        .listBySession(draft)
                        .size,
                )
                assertTrue(
                    fixture.storage.turns
                        .listBySession(SESSION_ID)
                        .isEmpty(),
                )
                assertEquals(1, fixture.wire.callCount)
            }
        } finally {
            settleAndClose(fixture)
        }
    }

    @Test
    fun cancellingGoalDisclosureDoesNotBindTheNextOrdinarySend() {
        val fixture = newFixture(vision = false)
        try {
            await(fixture, "session opens") { fixture.service.screen.value.openSessionId == SESSION_ID }
            val goalId = fixtureGoal(fixture)
            stageTextAttachment(fixture, "Synthetic Goal input")
            fixture.service.continueGoal(goalId, "Check attachment")
            await(fixture, "Goal disclosure appears") { fixture.service.screen.value.pendingDisclosure != null }
            fixture.service.cancelPendingSend()
            fixture.wire.script(sseResponse(textAnswerStream("ordinary")))
            fixture.service.sendTestMessage("Ordinary message")
            await(fixture, "ordinary disclosure appears") { fixture.service.screen.value.pendingDisclosure != null }
            fixture.service.confirmSend()
            await(fixture, "ordinary turn completes") { turnIsTerminal(fixture) }
            val turn =
                fixture.storage.turns
                    .listBySession(SESSION_ID)
                    .single()
            assertNull(fixture.storage.goalTurnBindings.byTurn(turn.id))
            assertTrue(
                fixture.storage.goalRuns
                    .listByGoal(goalId)
                    .isEmpty(),
            )
            assertEquals(
                0,
                fixture.storage.goals
                    .resolve(goalId)
                    .modelCalls,
            )
        } finally {
            settleAndClose(fixture)
        }
    }

    private fun fixtureGoal(
        fixture: Fixture,
        maxGoalRounds: Int = 256,
    ): String =
        kotlinx.coroutines.runBlocking {
            fixture.service.createGoal(
                "Check synthetic output",
                listOf("Verified output"),
                com.hilex.core.model
                    .GoalBudgets(maxGoalRounds = maxGoalRounds),
            )
        }

    @Test
    fun legacyGoalModelCallCountDoesNotPreventAuthorizedToolsOrUsageSettlement() {
        val fixture = newFixture(vision = false)
        try {
            await(fixture, "session opens") { fixture.service.screen.value.openSessionId == SESSION_ID }
            val goalId =
                kotlinx.coroutines.runBlocking {
                    fixture.service.createGoal(
                        "One call",
                        listOf("Checked"),
                        com.hilex.core.model
                            .GoalBudgets(maxGoalRounds = 1),
                    )
                }
            fixture.wire.scriptToolCall("executed", "time_now", "{}")
            fixture.wire.script(
                sseResponse(textAnswerStream("checked")),
                sseResponse(textAnswerStream("continued")),
            )
            fixture.service.continueGoal(goalId, "Check time")
            await(fixture, "Goal reaches its automatic round boundary") {
                turnIsTerminal(fixture) && fixture.storage.goals
                    .resolve(goalId)
                    .state == "BLOCKED"
            }
            val turns = fixture.storage.turns.listBySession(SESSION_ID)
            assertEquals(2, turns.size)
            turns.forEach { assertEquals(TurnState.COMPLETED.name, it.state) }
            val call = turns.flatMap { fixture.storage.toolCalls.listByTurn(it.id) }.single()
            assertEquals("COMPLETED", call.state)
            assertNotNull(fixture.storage.toolResults.byToolCall(call.id))
            assertGoalRoundAccounting(fixture, goalId, modelCalls = 3, toolCalls = 1)
            assertEquals(
                1,
                fixture.storage.goals
                    .resolve(goalId)
                    .budgets.maxGoalRounds,
            )
            assertEquals(3, fixture.wire.callCount)
        } finally {
            settleAndClose(fixture)
        }
    }

    @Test
    fun unavailableGoalReportsABlockWithoutCreatingATurnOrCallingTheModel() {
        val fixture = newFixture(vision = false)
        try {
            await(fixture, "session opens") { fixture.service.screen.value.openSessionId == SESSION_ID }
            fixture.service.continueGoal("missing-goal", "Continue")
            await(fixture, "missing Goal is visible") { fixture.service.screen.value.blockedReason != null }
            assertTrue(
                fixture.storage.turns
                    .listBySession(SESSION_ID)
                    .isEmpty(),
            )
            assertEquals(0, fixture.wire.callCount)
            assertNull(fixture.storage.goalControls.find("missing-goal"))
        } finally {
            settleAndClose(fixture)
        }
    }

    @Test
    fun legacyGoalToolCountDoesNotDropBatchSlotsAndEveryResultSettles() {
        val fixture = newFixture(vision = false)
        try {
            await(fixture, "session opens") { fixture.service.screen.value.openSessionId == SESSION_ID }
            val goalId =
                kotlinx.coroutines.runBlocking {
                    fixture.service.createGoal(
                        "Bound tools",
                        listOf("Checked"),
                        com.hilex.core.model
                            .GoalBudgets(maxGoalRounds = 1),
                    )
                }
            fixture.wire.scriptForRequest { body ->
                sseResponse(twoTimeCallStream(registeredFixtureToolName(body, "time_now")))
            }
            fixture.wire.script(
                sseResponse(textAnswerStream("checked twice")),
                sseResponse(textAnswerStream("continued")),
            )
            fixture.service.continueGoal(goalId, "Check twice")
            await(fixture, "both batch slots settle before the automatic round boundary") {
                turnIsTerminal(fixture) && fixture.storage.goals
                    .resolve(goalId)
                    .state == "BLOCKED"
            }
            val turns = fixture.storage.turns.listBySession(SESSION_ID)
            assertEquals(2, turns.size)
            turns.forEach { assertEquals(TurnState.COMPLETED.name, it.state) }
            val turn =
                turns.single {
                    fixture.storage.toolCalls
                        .listByTurn(it.id)
                        .size == 2
                }
            val calls =
                fixture.storage.toolCalls
                    .listByTurn(turn.id)
                    .associateBy { it.callId }
            assertEquals(2, calls.size)
            val aliases = persistedToolAliases(fixture)
            assertEquals("COMPLETED", calls.getValue(aliases.getValue("one")).state)
            assertEquals("COMPLETED", calls.getValue(aliases.getValue("two")).state)
            calls.values.forEach { assertNotNull(fixture.storage.toolResults.byToolCall(it.id)) }
            assertGoalRoundAccounting(fixture, goalId, modelCalls = 3, toolCalls = 2)
            assertEquals(
                1,
                fixture.storage.goals
                    .resolve(goalId)
                    .budgets.maxGoalRounds,
            )
            assertEquals(3, fixture.wire.callCount)
            assertNull(turn.errorCode)
        } finally {
            settleAndClose(fixture)
        }
    }

    @Test
    fun legacyGoalWakeDurationDoesNotStopTransportButUserStopSettlesUsage() {
        val fixture = newFixture(vision = false)
        try {
            await(fixture, "session opens") { fixture.service.screen.value.openSessionId == SESSION_ID }
            val goalId =
                kotlinx.coroutines.runBlocking {
                    fixture.service.createGoal(
                        "Bound duration",
                        listOf("Checked"),
                        com.hilex.core.model
                            .GoalBudgets(maxGoalRounds = 256),
                    )
                }
            fixture.wire.script(
                stalledResponse("data: {\"choices\":[{\"index\":0,\"delta\":{\"content\":\"waiting\"}}]}\n\n"),
            )
            fixture.service.continueGoal(goalId, "Wait for a result")
            await(fixture, "Goal enters its stalled model flow") {
                fixture.wire.callCount == 1 && fixture.service.screen.value.isSending
            }
            android.os.SystemClock.sleep(2_300)
            assertEquals(
                TurnState.RECEIVING_MODEL.name,
                fixture.storage.turns
                    .listBySession(SESSION_ID)
                    .single()
                    .state,
            )
            assertEquals(
                "RUNNING",
                fixture.storage.goals
                    .resolve(goalId)
                    .state,
            )
            fixture.service.stop()
            await(fixture, "explicit stop settles the model and reservations") { turnIsTerminal(fixture) }
            val turn =
                fixture.storage.turns
                    .listBySession(SESSION_ID)
                    .single()
            val goal = fixture.storage.goals.resolve(goalId)
            assertEquals(TurnState.CANCELLED.name, turn.state)
            assertNull(turn.errorCode)
            assertEquals("PAUSED", goal.state)
            assertTrue(goal.runTimeMillis >= 2_000)
            assertEquals(1, goal.modelCalls)
            assertEquals(1, fixture.wire.callCount)
            assertStoppedGoalRun(fixture, goalId)
        } finally {
            settleAndClose(fixture)
        }
    }

    private fun twoTimeCallStream(wireName: String): String {
        val nameJson = org.json.JSONObject.quote(wireName)
        val extra =
            "{\"id\":\"two\",\"index\":1,\"type\":\"function\"," +
                "\"function\":{\"name\":$nameJson,\"arguments\":\"{}\"}},"
        return toolCallStream("one", nameJson, "{}").replace(
            "\"tool_calls\":[",
            "\"tool_calls\":[" + extra,
        )
    }

    private fun assertGoalRoundAccounting(
        fixture: Fixture,
        goalId: String,
        modelCalls: Int,
        toolCalls: Int,
    ) {
        val goal = fixture.storage.goals.resolve(goalId)
        assertEquals(modelCalls, goal.modelCalls)
        assertEquals(toolCalls, goal.toolCalls)
        assertEquals(1, RoomGoalRoundAllowance(fixture.storage).used(goalId))
        assertEquals("BLOCKED(round-limit)", goal.finishReason)
        fixture.storage.goalRuns
            .listByGoal(goalId)
            .forEach { assertNotNull(it.endedAt) }
    }

    private fun assertStoppedGoalRun(
        fixture: Fixture,
        goalId: String,
    ) {
        val run =
            fixture.storage.goalRuns
                .listByGoal(goalId)
                .single()
        assertEquals("USER_PAUSED", run.outcome)
        assertNotNull(run.endedAt)
        assertTrue(
            fixture.storage.goalUsageReservations
                .pendingForRun(run.id)
                .isEmpty(),
        )
    }

    @Test
    fun requestOutputAllowanceIsIndependentOfCumulativeLegacyTokens() {
        val fixture = newFixture(vision = false)
        try {
            await(fixture, "session opens") { fixture.service.screen.value.openSessionId == SESSION_ID }
            fixture.service.setMode(com.hilex.core.model.AgentMode.CHAT)
            fixture.service.setChatToolsEnabled(false)
            fixture.service.setTurnBudgets(
                com.hilex.core.model
                    .TurnBudgets(maxOutputTokens = 20_000),
            )
            fixture.wire.script(sseResponse(textAnswerStream("done")))
            awaitBudget(
                fixture,
                com.hilex.core.model
                    .TurnBudgets(maxOutputTokens = 20_000),
            )
            fixture.service.sendTestMessage("1234")
            await(fixture, "bounded request completes") { turnIsTerminal(fixture) }
            assertEquals(1, fixture.wire.callCount)
            val body = org.json.JSONObject(fixture.wire.lastRequestBody)
            val messages = body.getJSONArray("messages")
            val inputBytes =
                (0 until messages.length()).sumOf {
                    messages
                        .getJSONObject(it)
                        .getString("content")
                        .toByteArray()
                        .size
                        .toLong()
                }
            val estimatedInput =
                com.hilex.core.agent.TokenEstimator
                    .estimateTokens(inputBytes) +
                    // ModelInputEstimate adds the conservative 16-token envelope per message.
                    messages.length() * 16L
            assertTrue("system sections must count toward input", estimatedInput > 1)
            assertEquals(20_000L, body.getLong("max_tokens"))
            assertEquals(
                TurnState.COMPLETED.name,
                fixture.storage.turns
                    .listBySession(SESSION_ID)
                    .single()
                    .state,
            )
        } finally {
            settleAndClose(fixture)
        }
    }

    @Test
    fun outputLimitStopsOverlongResponseWithoutPretendingNoWireCall() {
        val fixture = newFixture(vision = false)
        try {
            await(fixture, "session opens") { fixture.service.screen.value.openSessionId == SESSION_ID }
            fixture.service.setMode(com.hilex.core.model.AgentMode.CHAT)
            fixture.service.setChatToolsEnabled(false)
            fixture.service.setTurnBudgets(
                com.hilex.core.model
                    .TurnBudgets(maxOutputTokens = 1),
            )
            awaitBudget(
                fixture,
                com.hilex.core.model
                    .TurnBudgets(maxOutputTokens = 1),
            )
            fixture.wire.script(sseResponse(textAnswerStream("done")))
            fixture.service.sendTestMessage("1234")
            await(fixture, "per-request output failure terminalizes") { turnIsTerminal(fixture) }
            assertEquals(1, fixture.wire.callCount)
            assertEquals(1L, org.json.JSONObject(fixture.wire.lastRequestBody).getLong("max_tokens"))
            assertEquals(
                TurnState.FAILED.name,
                fixture.storage.turns
                    .listBySession(SESSION_ID)
                    .single()
                    .state,
            )
            assertEquals(
                "OUTPUT_TOKEN_LIMIT",
                fixture.storage.turns
                    .listBySession(SESSION_ID)
                    .single()
                    .errorCode,
            )
        } finally {
            settleAndClose(fixture)
        }
    }

    @Test
    fun textAttachmentSendsStreamsRepliesAndHistoryCarriesTheBlock() {
        val fixture = newFixture(vision = false)
        try {
            stageTextAttachment(fixture, "e2e text body one\n")
            fixture.wire.script(sseResponse(textAnswerStream("收到附件，共 2 行。")))

            sendToDisclosure(fixture)
            fixture.service.confirmSend()
            await(fixture, "the text turn completes") { turnIsTerminal(fixture) }

            assertEquals(1, fixture.wire.callCount)
            val body1 = fixture.wire.lastRequestBody
            val userMessage = fixture.userMessage()
            val binding =
                fixture.storage.messageAttachments
                    .listByMessage(userMessage.id)
                    .single()
            val rawSha = FileContentStore.sha256Hex("e2e text body one\n".toByteArray(Charsets.UTF_8))
            assertEquals(rawSha, binding.boundSha256)
            // Golden request: the labelled, hash-bound, UNTRUSTED attachment block rides the
            // user message; the reply is the streamed text.
            assertTrue("request must carry the attachment label, was: $body1", body1.contains("【附件 1/1"))
            assertTrue("request must carry the bound hash", body1.contains(rawSha.take(16)))
            assertTrue("request must carry the UNTRUSTED marker", body1.contains(AttachmentContext.UNTRUSTED_MARKER))
            assertFalse("ordinary attachment bytes are not injected", body1.contains("e2e text body one"))
            val restoreErrors =
                runBlocking {
                    fixture.service.restoreDraftAttachments(SESSION_ID, listOf(binding.artifactId))
                }
            assertTrue(restoreErrors.isEmpty())
            fixture.service.removePendingAttachment(binding.artifactId)
            await(fixture, "bound input removed from composer") {
                fixture.service.screen.value.pendingAttachments
                    .isEmpty()
            }
            assertEquals(
                binding.boundSha256,
                fixture.storage.artifacts
                    .resolve(binding.artifactId)
                    .sha256,
            )

            assertEquals("收到附件，共 2 行。", fixture.assistantMessage())

            // History recovery through the REAL request path: a second (plain) send must
            // rebuild the previous user message WITH its attachment block from persisted
            // rows. A plain send (no staging) launches directly — the disclosure is an
            // ATTACHMENT egress gate, not a per-message one.
            fixture.wire.script(sseResponse(textAnswerStream("第二条回复。")))
            fixture.service.sendTestMessage("继续")
            await(fixture, "the second turn completes") { fixture.wire.callCount == 2 && turnIsTerminal(fixture) }
            assertTrue(
                "the history request must re-carry the attachment block",
                fixture.wire.lastRequestBody.contains("【附件 1/1"),
            )
        } finally {
            settleAndClose(fixture)
        }
    }

    @Test
    fun documentAttachmentsAreExtractedStagedAndSentNotRefused() {
        // P0-B document batch (doc PX-05): a real PDF / DOCX / HTML is an extracted-document text
        // attachment — it stages (NOT refused as a closed-unsupported type), sends on per-send
        // confirmation, and the wire carries the EXTRACTED text inside a labelled, hash-bound
        // UNTRUSTED attachment block. This is the positive mirror of
        // unsupportedTypesAreStablyRefusedWithoutSideEffects: the container family that is now
        // supported must ride the wire, never the closed refusal.
        val cases =
            listOf(
                Triple("doc.pdf", pdfDocumentBytes("PDF extraction marker"), "PDF extraction marker"),
                Triple("doc.docx", docxDocumentBytes("DOCX extraction marker"), "DOCX extraction marker"),
                Triple(
                    "page.html",
                    "<html><body><p>HTML extraction marker</p></body></html>".toByteArray(),
                    "HTML extraction marker",
                ),
            )
        for ((name, bytes, marker) in cases) {
            val fixture = newFixture(vision = false)
            try {
                stageRawAttachment(fixture, name, bytes)

                fixture.wire.script(sseResponse(textAnswerStream("收到文档。")))
                sendToDisclosure(fixture)
                fixture.service.confirmSend()
                await(fixture, "$name turn completes") { turnIsTerminal(fixture) }

                assertEquals(1, fixture.wire.callCount)
                val body = fixture.wire.lastRequestBody
                assertFalse("source references must not be double wrapped", body.contains("scope:app:scope:app:"))
                val source =
                    fixture.storage.artifacts
                        .listBySession(
                            requireNotNull(fixture.service.screen.value.openSessionId),
                        ).first()
                assertTrue(
                    "the actual persisted source reference reaches the model",
                    body.contains(source.relativePath),
                )
                assertTrue("$name: the wire must carry the attachment label", body.contains("【附件 1/1"))
                assertTrue(
                    "$name: the attachment block must be UNTRUSTED",
                    body.contains(AttachmentContext.UNTRUSTED_MARKER),
                )
                assertTrue(
                    "$name: the wire must not carry extracted text, was: $body",
                    !body.contains(marker),
                )
            } finally {
                settleAndClose(fixture)
            }
        }
    }

    @Test
    fun localImagePreviewChecksBindingHashSessionAndRemovalWithoutSending() {
        val fixture = newFixture(vision = true)
        try {
            stageImageAttachment(fixture)
            val pending =
                fixture.service.screen.value.pendingAttachments
                    .single()
            assertTrue(pending.isImage)
            val reference = ChatImageRef(SESSION_ID, null, pending.id)
            val before = runBlocking { fixture.service.previewImage(reference) }
            assertTrue(before != null)
            assertEquals(0, fixture.wire.callCount)
            fixture.wire.script(sseResponse(textAnswerStream("收到图片。")))
            sendToDisclosure(fixture)
            fixture.service.confirmSend()
            await(fixture, "image completes") { turnIsTerminal(fixture) }
            await(fixture, "history exposes bound image") {
                fixture.service.screen.value.messages
                    .any { it.images.isNotEmpty() }
            }
            val history =
                fixture.service.screen.value.messages
                    .first { it.images.isNotEmpty() }
                    .images
                    .single()
            val after = runBlocking { fixture.service.previewImage(history.reference) }
            org.junit.Assert.assertArrayEquals(before, after)
            org.junit.Assert.assertNull(runBlocking { fixture.service.previewImage(reference) })
            org.junit.Assert.assertNull(
                runBlocking {
                    fixture.service.previewImage(history.reference.copy(sessionId = "other"))
                },
            )
            org.junit.Assert.assertNull(
                runBlocking {
                    fixture.service.previewImage(history.reference.copy(attachmentId = "unbound"))
                },
            )
            val artifact = fixture.storage.artifacts.resolve(history.reference.attachmentId)
            val file =
                fixture.workspaceRoot.resolve(
                    FileScopePath.fromModelReference(artifact.relativePath).relativePath,
                )
            file.appendText("tampered")
            org.junit.Assert.assertNull(runBlocking { fixture.service.previewImage(history.reference) })
            assertEquals(1, fixture.wire.callCount)
        } finally {
            settleAndClose(fixture)
        }
    }

    @Test
    fun draftImageIsPinnedAndRemovalRetiresBothSnapshotsRecoverably() {
        val fixture = newFixture(vision = true)
        try {
            await(fixture, "session opens") { fixture.service.screen.value.openSessionId == SESSION_ID }
            val draftId = requireNotNull(fixture.service.newUnassignedDraft())
            stageImageAttachment(fixture)
            val pending =
                fixture.service.screen.value.pendingAttachments
                    .single()
            assertTrue(pending.isImage)
            val reference = ChatImageRef(draftId, null, pending.id)
            assertTrue(runBlocking { fixture.service.previewImage(reference) } != null)
            assertEquals(0, fixture.wire.callCount)
            assertEquals(
                2,
                fixture.storage.sessions
                    .list()
                    .size,
            )
            val snapshots = fixture.storage.artifacts.listBySession(draftId)
            assertEquals(2, snapshots.size)
            fixture.service.removePendingAttachment(pending.id)
            await(fixture, "draft image removed") {
                fixture.service.screen.value.pendingAttachments
                    .isEmpty()
            }
            org.junit.Assert.assertNull(runBlocking { fixture.service.previewImage(reference) })
            assertTrue(
                fixture.storage.artifacts
                    .listBySession(draftId)
                    .isEmpty(),
            )
            val trash = File(fixture.workspaceRoot, ".helix/trash").listFiles().orEmpty()
            assertEquals("both original and normalized bytes remain recoverable", 2, trash.size)
            val store = WorkspaceArtifactStore(ScopeRootResolver { fixture.workspaceRoot.toPath() })
            trash.forEach { store.restoreFromTrash(FileScopePath("app", ".helix/trash/${it.name}")) }
            snapshots.forEach { artifact ->
                val file =
                    File(fixture.workspaceRoot, FileScopePath.fromModelReference(artifact.relativePath).relativePath)
                assertEquals(
                    artifact.sha256,
                    com.hilex.core.workspace.AtomicFileWriter
                        .sha256Hex(file.toPath()),
                )
            }
        } finally {
            settleAndClose(fixture)
        }
    }

    @Test
    fun imageAttachmentCarriesTheNormalizedPayloadAndHistoryReResolves() {
        val fixture = newFixture(vision = true)
        try {
            stageImageAttachment(fixture)
            fixture.wire.script(sseResponse(textAnswerStream("收到图片。")))

            sendToDisclosure(fixture)
            fixture.service.confirmSend()
            await(fixture, "the image turn completes") { turnIsTerminal(fixture) }

            // Golden request: the data URL is the NORMALIZED artifact's verified bytes
            // (PNG in, PNG out — the re-encode keeps the type for PNG).
            val artifacts = fixture.storage.artifacts.listBySession(SESSION_ID)
            assertEquals("raw + normalized artifacts", 2, artifacts.size)
            val normalized = artifacts.single { it.relativePath.contains("normalized.") }
            val normalizedBytes =
                fixture.workspaceRoot
                    .toPath()
                    .resolve(FileScopePath.fromModelReference(normalized.relativePath).relativePath)
                    .toFile()
                    .readBytes()
            val expectedDataUrl =
                "data:${normalized.mediaType};base64," + Base64.getEncoder().encodeToString(normalizedBytes)
            val body1 = fixture.wire.lastRequestBody
            assertTrue(
                "the request must carry the normalized data URL (registered type ${normalized.mediaType})",
                body1.contains(expectedDataUrl),
            )
            // The egress binding is the NORMALIZED artifact (the bytes that leave).
            val userMessage = fixture.userMessage()
            val binding =
                fixture.storage.messageAttachments
                    .listByMessage(userMessage.id)
                    .single()
            assertEquals(normalized.id, binding.artifactId)
            assertEquals(FileContentStore.sha256Hex(normalizedBytes), binding.boundSha256)
            assertEquals("收到图片。", fixture.assistantMessage())

            // History: the second (plain) request RE-RESOLVES the image binding through
            // the production image source (bindSession + registry + containment + magic +
            // budget) — the data URL travels again without re-staging.
            fixture.wire.script(sseResponse(textAnswerStream("第二条。")))
            fixture.service.sendTestMessage("再看一遍")
            await(fixture, "the second image turn completes") { fixture.wire.callCount == 2 && turnIsTerminal(fixture) }
            assertTrue(
                "the history request must re-carry the image data URL",
                fixture.wire.lastRequestBody.contains(expectedDataUrl),
            )
        } finally {
            settleAndClose(fixture)
        }
    }

    @Test
    fun imageDraftRestoreReusesTheVerifiedNormalizedArtifactAcrossRepeatedRecovery() {
        val fixture = newFixture(vision = true)
        try {
            stageImageAttachment(fixture)
            val rawId =
                fixture.service.screen.value.pendingAttachments
                    .single()
                    .id
            val before = fixture.storage.artifacts.listBySession(SESSION_ID)
            val normalized = before.single { it.relativePath.contains("normalized.") }
            val normalizedId = normalized.id
            val normalizedFile =
                fixture.workspaceRoot
                    .toPath()
                    .resolve(FileScopePath.fromModelReference(normalized.relativePath).relativePath)
                    .toFile()
            val normalizedHash = FileContentStore.sha256Hex(normalizedFile)

            assertTrue(
                "the first image draft recovery must succeed",
                kotlinx.coroutines.runBlocking {
                    fixture.service.restoreDraftAttachments(SESSION_ID, listOf(rawId)).isEmpty()
                },
            )
            assertTrue(
                "recovery must be idempotent",
                kotlinx.coroutines.runBlocking {
                    fixture.service.restoreDraftAttachments(SESSION_ID, listOf(rawId)).isEmpty()
                },
            )

            val after = fixture.storage.artifacts.listBySession(SESSION_ID)
            assertEquals(
                "recovery must not register another normalized row",
                before.map { it.id },
                after.map { it.id },
            )
            assertEquals(normalizedId, after.single { it.relativePath.contains("normalized.") }.id)
            assertEquals(normalizedHash, FileContentStore.sha256Hex(normalizedFile))
            assertEquals(
                rawId,
                fixture.service.screen.value.pendingAttachments
                    .single()
                    .id,
            )
        } finally {
            settleAndClose(fixture)
        }
    }

    @Test
    fun tamperedNormalizedArtifactFailsClosedWithoutOverwritingItsSnapshot() {
        val fixture = newFixture(vision = true)
        try {
            stageImageAttachment(fixture)
            val rawId =
                fixture.service.screen.value.pendingAttachments
                    .single()
                    .id
            val normalized =
                fixture.storage.artifacts.listBySession(SESSION_ID).single {
                    it.relativePath.contains("normalized.")
                }
            val normalizedFile =
                fixture.workspaceRoot
                    .toPath()
                    .resolve(FileScopePath.fromModelReference(normalized.relativePath).relativePath)
                    .toFile()
            normalizedFile.appendBytes(byteArrayOf(0, 1, 2))

            assertTrue(
                "raw draft recovery remains local even when normalized bytes are tampered",
                kotlinx.coroutines.runBlocking {
                    fixture.service.restoreDraftAttachments(SESSION_ID, listOf(rawId)).isEmpty()
                },
            )
            fixture.service.sendTestMessage("不要发送被篡改的图片")
            await(fixture, "tampered normalized image is blocked") {
                fixture.service.screen.value.blockedReason != null
            }
            assertEquals("tampered image must not reach the wire", 0, fixture.wire.callCount)
            assertEquals(
                "the normalized artifact row must be preserved",
                normalized.id,
                fixture.storage.artifacts
                    .listBySession(SESSION_ID)
                    .single {
                        it.relativePath.contains("normalized.")
                    }.id,
            )
        } finally {
            settleAndClose(fixture)
        }
    }

    @Test
    fun imageDraftRestoreRejectsARequestForAnotherSession() {
        val fixture = newFixture(vision = true)
        try {
            stageImageAttachment(fixture)
            val rawId =
                fixture.service.screen.value.pendingAttachments
                    .single()
                    .id
            val result =
                kotlinx.coroutines.runBlocking {
                    fixture.service.restoreDraftAttachments("another-session", listOf(rawId))
                }
            assertEquals(listOf(rawId), result)
            assertEquals(
                "cross-session recovery must not replace live staging",
                rawId,
                fixture.service.screen.value.pendingAttachments
                    .single()
                    .id,
            )
            assertEquals(
                2,
                fixture.storage.artifacts
                    .listBySession(SESSION_ID)
                    .size,
            )
        } finally {
            settleAndClose(fixture)
        }
    }

    @Test
    fun imageSendIsBlockedWhenVisionIsNotConfirmed() {
        val fixture = newFixture(vision = false)
        try {
            stageImageAttachment(fixture)
            fixture.service.sendTestMessage("看看这张图")
            await(fixture, "the vision gate blocks before any disclosure") {
                fixture.service.screen.value.blockedReason != null
            }
            val blocked = fixture.service.screen.value.blockedReason
            assertTrue("actionable vision text, was: $blocked", blocked != null && blocked.contains("视觉能力"))
            assertNull(
                "no disclosure may be shown for a blocked image send",
                fixture.service.screen.value.pendingDisclosure,
            )
            assertEquals(
                "no turn may start",
                0,
                fixture.storage.turns
                    .listBySession(SESSION_ID)
                    .size,
            )
            assertEquals("nothing may reach the wire", 0, fixture.wire.callCount)
        } finally {
            settleAndClose(fixture)
        }
    }

    @Test
    fun capabilitySnapshotChangeRevokesVisionUntilReprobed() {
        val fixture = newFixture(vision = true)
        try {
            stageImageAttachment(fixture)
            fixture.wire.script(sseResponse(textAnswerStream("收到。")))
            sendToDisclosure(fixture)
            fixture.service.confirmSend()
            await(fixture, "the first image turn completes") { turnIsTerminal(fixture) }
            assertEquals(1, fixture.wire.callCount)

            // A re-run connection test FAILED the vision probe: the stored snapshot is
            // replaced (vision lost) — the same staged image must now be blocked.
            val revoked =
                ProviderCapabilities(
                    streaming = true,
                    toolCalls = false,
                    parallelToolCalls = false,
                    vision = false,
                    reasoning = false,
                    jsonSchemaOutput = false,
                    maxContextTokens = null,
                    source = CapabilitySource.PROBED,
                )
            fixture.storage.providerConfigs.overwrite(
                ProviderConfigSpec(
                    id = PROVIDER_ID,
                    displayName = "E2E Provider",
                    protocol = ProviderProtocol.OPENAI_CHAT_COMPLETIONS,
                    endpoint = "https://one.invalid/v1",
                    model = "model-e2e",
                    headersJson = "{}",
                    secretAlias = ProviderFactory.NO_KEY_ALIAS,
                    capabilitySnapshot = ProviderCapabilities.toJsonString(revoked),
                ),
            )

            assertTextFollowUpOmitsHistoricalPixels(fixture)

            // The same image re-enters through a fresh import (the staging was consumed by
            // the first send) — the vision gate then blocks the attachment egress.
            stageImageAttachment(fixture)
            fixture.service.sendTestMessage("再发一次")
            await(fixture, "the revoked vision blocks the second send") {
                fixture.service.screen.value.blockedReason != null
            }
            val blocked = fixture.service.screen.value.blockedReason
            assertTrue(
                "the block must name the vision gate, was: $blocked",
                blocked != null && blocked.contains("视觉能力"),
            )
            assertEquals(
                "the fresh image must not start a turn on the target without vision",
                2,
                fixture.storage.turns
                    .listBySession(SESSION_ID)
                    .size,
            )
            assertEquals("the fresh image must not reach the wire", 2, fixture.wire.callCount)
        } finally {
            settleAndClose(fixture)
        }
    }

    private fun assertTextFollowUpOmitsHistoricalPixels(fixture: Fixture) {
        fixture.wire.script(sseResponse(textAnswerStream("可以继续。")))
        fixture.service.sendTestMessage("继续文字对话")
        await(fixture, "the text turn completes on the target without vision") {
            fixture.wire.callCount == 2 && turnIsTerminal(fixture)
        }
        val body = fixture.wire.lastRequestBody
        assertTrue(body.contains("Trailing user image attachments omitted from this request: 1"))
        assertFalse(body.contains("图片输入随文发送"))
        assertFalse(body.contains("data:image/"))
        assertEquals("可以继续。", fixture.assistantMessage())
    }

    @Test
    fun imageRetryIsBlockedWhenTheNormalizedArtifactIsTampered() {
        val fixture = newFixture(vision = true)
        try {
            stageImageAttachment(fixture)
            fixture.wire.script(
                httpErrorResponse(400),
                sseResponse(textAnswerStream("不会到达。")),
            )
            sendToDisclosure(fixture)
            fixture.service.confirmSend()
            await(fixture, "the first turn fails at the wire") {
                fixture.service.screen.value.retryTargetTurnId != null && !fixture.service.screen.value.isSending
            }

            // Tamper the NORMALIZED artifact (the bound bytes): the retry must re-verify and
            // block fail-closed — no new turn, no wire call.
            val normalized =
                fixture.storage
                    .artifacts
                    .listBySession(SESSION_ID)
                    .single { it.relativePath.contains("normalized.") }
            fixture.workspaceRoot
                .toPath()
                .resolve(FileScopePath.fromModelReference(normalized.relativePath).relativePath)
                .toFile()
                .appendBytes(byteArrayOf(0, 1, 2))

            val turnsBefore =
                fixture.storage.turns
                    .listBySession(SESSION_ID)
                    .size
            val callsBefore = fixture.wire.callCount
            fixture.service.retry()
            await(fixture, "the tampered image retry is blocked") { fixture.service.screen.value.blockedReason != null }
            assertEquals(
                "no new turn may start",
                turnsBefore,
                fixture.storage.turns
                    .listBySession(SESSION_ID)
                    .size,
            )
            assertEquals("nothing may reach the wire", callsBefore, fixture.wire.callCount)
        } finally {
            settleAndClose(fixture)
        }
    }

    @Test
    fun toolBackfillKeepsContentBeyondTheTimelinePreview() {
        val fixture = newFixture(vision = false)
        val tail = "VERIFIED_PAYLOAD_TAIL"
        try {
            authorizeFixtureAttachmentRead(fixture)
            stageTextAttachment(fixture, "synthetic prefix ".repeat(600) + tail)
            val path =
                fixture.storage.artifacts
                    .listBySession(SESSION_ID)
                    .single()
                    .relativePath
            fixture.wire.scriptToolCall("call-long-result", "read", """{"path":"$path"}""")
            fixture.wire.script(sseResponse(textAnswerStream("Fixture read completed.")))
            sendToDisclosure(fixture)
            fixture.service.confirmSend()
            await(fixture, "full tool payload is backfilled") {
                fixture.wire.callCount == 2 && turnIsTerminal(fixture)
            }
            assertFalse(
                fixture.wire.requests
                    .first()
                    .body
                    .contains("synthetic prefix"),
            )
            assertTrue(
                "model must receive the tail beyond the attachment preview",
                fixture.wire.lastRequestBody.contains(tail),
            )
            val toolMessage =
                fixture.storage.messages
                    .listBySession(SESSION_ID)
                    .single { it.kind == ChatHistoryBuilder.KIND_TOOL_RESULT }
            assertTrue(
                "full payload must survive history reload",
                fixture.storage.messages
                    .readContent(toolMessage)!!
                    .contains(tail),
            )
        } finally {
            settleAndClose(fixture)
        }
    }

    @Test
    fun projectSwitchKeepsAttachmentIdentityAndUnreadableToolPathReportsFailure() {
        val fixture = newFixture(vision = false)
        try {
            authorizeFixtureAttachmentRead(fixture)
            stageTextAttachment(fixture, "PRIVATE_NOT_IN_REQUEST")
            val artifact =
                fixture.storage.artifacts
                    .listBySession(SESSION_ID)
                    .single()
            val projectSession = "project-owner-${UUID.randomUUID()}"
            fixture.storage.sessions.create(projectSession, "Project", PROVIDER_ID, "model-e2e", 1)
            val directoryReference = fixture.storage.workspaces.defaultDirectory(projectSession, 1)
            val directory = FileScopePath.fromModelReference(directoryReference)
            val projectId = "project-${UUID.randomUUID()}"
            fixture.storage.projects.create(
                com.hilex.core.storage.entity.ProjectEntity(
                    projectId,
                    "Attachment project",
                    "",
                    "",
                    directory.scopeId,
                    "",
                    1,
                    1,
                    1,
                ),
            )
            assertTrue(runBlocking { fixture.service.selectConversationProject(SESSION_ID, projectId) })
            assertTrue(runBlocking { fixture.service.selectConversationProject(SESSION_ID, null) })
            assertEquals(artifact, fixture.storage.artifacts.resolve(artifact.id))
            val missing = artifact.relativePath + ".missing"
            fixture.wire.scriptToolCall("missing-source", "read", """{"path":"$missing"}""")
            fixture.wire.script(sseResponse(textAnswerStream("The requested file could not be read.")))
            sendToDisclosure(fixture)
            fixture.service.confirmSend()
            await(fixture, "read failure reaches the model") { fixture.wire.callCount == 2 && turnIsTerminal(fixture) }
            assertFalse(
                fixture.wire.requests
                    .first()
                    .body
                    .contains("PRIVATE_NOT_IN_REQUEST"),
            )
            assertTrue(
                "Missing file must reach the model as a read error",
                fixture.wire.lastRequestBody.contains("not found"),
            )
            val relativePath = FileScopePath.fromModelReference(artifact.relativePath).relativePath
            assertTrue(File(fixture.workspaceRoot, relativePath).isFile)
        } finally {
            settleAndClose(fixture)
        }
    }

    @Test
    fun removingPendingAttachmentPreservesAnotherSessionsSharedSnapshot() {
        val fixture = newFixture(vision = false)
        try {
            stageTextAttachment(fixture, "shared snapshot bytes")
            val source =
                fixture.storage.artifacts
                    .listBySession(SESSION_ID)
                    .single()
            val fork = "attachment-fork-${UUID.randomUUID()}"
            fixture.storage.sessions.create(fork, "Fork", PROVIDER_ID, "model-e2e", 1)
            val copied = fixture.storage.artifacts.copyReference(source.id, "shared-${UUID.randomUUID()}", fork)
            fixture.service.removePendingAttachment(source.id)
            await(fixture, "only unbound owner is released") {
                fixture.storage.artifacts
                    .listBySession(SESSION_ID)
                    .isEmpty()
            }
            assertEquals(copied, fixture.storage.artifacts.resolve(copied.id))
            val path = FileScopePath.fromModelReference(copied.relativePath)
            assertEquals("shared snapshot bytes", File(fixture.workspaceRoot, path.relativePath).readText())
        } finally {
            settleAndClose(fixture)
        }
    }

    @Test
    @Suppress("LongMethod") // One imported source follows the real copy/read/conflict and project reuse flow.
    fun explicitProjectCopyIsReadableAndConflictDoesNotReplaceEitherFile() {
        val fixture = newFixture(vision = false)
        try {
            authorizeFixtureAttachmentRead(fixture)
            val config = requireNotNull(fixture.storage.sessionPermissionConfigs.forSession(SESSION_ID))
            fixture.storage.sessionPermissionConfigs.setForSession(
                SESSION_ID,
                config.copy(
                    rules =
                        config.rules +
                            (
                                com.hilex.core.model.OperationEffect.FILE_MUTATION_WORKSPACE to
                                    com.hilex.core.model.OperationRule.ALLOW
                            ),
                ),
                System.currentTimeMillis(),
            )
            fixture.service.setMode(com.hilex.core.model.AgentMode.ACT)
            await(fixture, "user execution mode persists") {
                fixture.service.runControl.value.mode == com.hilex.core.model.AgentMode.ACT
            }
            stageTextAttachment(fixture, "PROJECT_REUSABLE_ATTACHMENT")
            val source =
                fixture.storage.artifacts
                    .listBySession(SESSION_ID)
                    .single()
            val directory = FileScopePath.fromModelReference(fixture.storage.workspaces.defaultDirectory(SESSION_ID, 1))
            val project =
                com.hilex.core.storage.entity.ProjectEntity(
                    "project-${UUID.randomUUID()}",
                    "Reuse",
                    "",
                    "",
                    directory.scopeId,
                    "",
                    1,
                    1,
                    1,
                )
            fixture.storage.projects.create(project)
            assertTrue(runBlocking { fixture.service.selectConversationProject(SESSION_ID, project.id) })
            val destination = FileScopePath(directory.scopeId, "shared-attachment.txt")
            val args = """{"source":"${source.relativePath}","destination":"${destination.toModelReference()}"}"""
            fixture.wire.scriptToolCall("project-copy", "files_copy", args)
            fixture.wire.scriptToolCall("project-read", "read", """{"path":"shared-attachment.txt"}""")
            fixture.wire.scriptToolCall("project-conflict", "files_copy", args)
            fixture.wire.script(sseResponse(textAnswerStream("Copied explicitly; source preserved.")))
            fixture.service.sendTestMessage("将附件复制为当前项目的 shared-attachment.txt，读取后验证重复复制不会覆盖。")
            await(fixture, "copy disclosure") { fixture.service.screen.value.pendingDisclosure != null }
            fixture.service.confirmSend()
            await(fixture, "project tool chain settles") { fixture.wire.callCount == 4 && turnIsTerminal(fixture) }
            assertTrue(fixture.wire.lastRequestBody.contains("PROJECT_REUSABLE_ATTACHMENT"))
            assertTrue(fixture.wire.lastRequestBody.contains("destination already exists"))
            val copied =
                fixture.storage.workspaces
                    .managedDirectory(
                        directory.scopeId,
                    ).resolve(destination.relativePath)
            assertEquals("PROJECT_REUSABLE_ATTACHMENT", copied.toFile().readText())
            val sourcePath = FileScopePath.fromModelReference(source.relativePath)
            assertEquals(
                source.sha256,
                FileContentStore.sha256Hex(File(fixture.workspaceRoot, sourcePath.relativePath)),
            )
            val other = "project-reader-${UUID.randomUUID()}"
            fixture.storage.sessions.create(other, "Other project conversation", PROVIDER_ID, "model-e2e", 1)
            fixture.service.openSession(other)
            await(fixture, "second project conversation opens") { fixture.service.screen.value.openSessionId == other }
            assertTrue(runBlocking { fixture.service.selectConversationProject(other, project.id) })
            assertEquals(
                fixture.storage.sessions
                    .resolve(SESSION_ID)
                    .directoryRef,
                fixture.storage.sessions
                    .resolve(other)
                    .directoryRef,
            )
            copied.toFile().writeText("EDITABLE_PROJECT_COPY")
            assertEquals("PROJECT_REUSABLE_ATTACHMENT", File(fixture.workspaceRoot, sourcePath.relativePath).readText())
            com.hilex.app.test
                .discoverFixtureTool(requireNotNull(fixturePipelines[fixture.storage]), other, "read")
            fixture.wire.scriptToolCall("reuse-project-file", "read", """{"path":"shared-attachment.txt"}""")
            fixture.wire.script(sseResponse(textAnswerStream("Read the editable project copy.")))
            fixture.service.sendTestMessage("读取当前项目中的 shared-attachment.txt")
            await(fixture, "other conversation reads the project copy") {
                fixture.wire.callCount == 6 &&
                    fixture.storage.turns
                        .listBySession(other)
                        .any { it.state == TurnState.COMPLETED.name }
            }
            assertTrue(fixture.wire.lastRequestBody.contains("EDITABLE_PROJECT_COPY"))
        } finally {
            settleAndClose(fixture)
        }
    }

    /** Synthetic user configuration, never model-granted permission or a production default change. */
    private fun authorizeFixtureAttachmentRead(fixture: Fixture) {
        val previous = requireNotNull(fixture.storage.sessionPermissionConfigs.forSession(SESSION_ID))
        val externalRead = com.hilex.core.model.OperationEffect.FILE_READ_EXTERNAL
        val allow = com.hilex.core.model.OperationRule.ALLOW
        fixture.storage.sessionPermissionConfigs.setForSession(
            SESSION_ID,
            previous.copy(
                mode = com.hilex.core.model.SessionPermissionMode.CUSTOM,
                rules = previous.rules + (externalRead to allow),
            ),
            System.currentTimeMillis(),
        )
    }

    private fun persistedToolAliases(fixture: Fixture): Map<String, String> {
        val row =
            fixture.storage.messages
                .listBySession(SESSION_ID)
                .single { it.kind == ChatHistoryBuilder.KIND_TOOL_CALLS }
        val calls =
            kotlinx.serialization.json.Json.parseToJsonElement(
                requireNotNull(fixture.storage.messages.readContent(row)),
            ) as kotlinx.serialization.json.JsonArray
        return calls.associate {
            val call = it as kotlinx.serialization.json.JsonObject
            val wire = call.getValue("id") as kotlinx.serialization.json.JsonPrimitive
            val local = call.getValue("localId") as kotlinx.serialization.json.JsonPrimitive
            wire.content to local.content
        }
    }

    @Test
    fun repeatedWireIdAcrossSuccessfulRoundsKeepsIndependentLocalResults() {
        verifyRepeatedWireId("COMPLETED")
    }

    @Test
    fun repeatedWireIdAcrossRejectedRoundsKeepsIndependentLocalResults() {
        // A declared tool with invalid schema reaches dispatch without executing or causing effects.
        verifyRepeatedWireId("DENIED", expectedResultStatus = "DENIED", argsJson = """{"unexpected":true}""")
    }

    @Test
    fun unknownWireToolFailsBeforeCreatingAnyLocalToolCall() {
        val fixture = newFixture(vision = false)
        try {
            stageTextAttachment(fixture, "synthetic unknown tool fixture")
            fixture.wire.script(sseResponse(toolCallStream("unknown", "\"fixture_unregistered\"", "{}")))
            sendToDisclosure(fixture)
            fixture.service.confirmSend()
            await(fixture, "unknown tool terminalizes at the protocol boundary") { turnIsTerminal(fixture) }
            val turn =
                fixture.storage.turns
                    .listBySession(SESSION_ID)
                    .single()
            assertEquals(TurnState.FAILED.name, turn.state)
            assertEquals("PROTOCOL", turn.errorCode)
            assertEquals(1, fixture.wire.callCount)
            assertTrue(
                fixture.storage.toolCalls
                    .listByTurn(turn.id)
                    .isEmpty(),
            )
        } finally {
            settleAndClose(fixture)
        }
    }

    @Test
    fun lengthStopAfterCompleteArgumentsFailsBeforeLocalToolDispatch() {
        val fixture = newFixture(vision = false)
        try {
            stageTextAttachment(fixture, "synthetic output limit fixture")
            fixture.wire.scriptForRequest { body ->
                val name = org.json.JSONObject.quote(registeredFixtureToolName(body, "time_now"))
                val stream = toolCallStream("truncated", name, "{}")
                sseResponse(stream.replace("\"finish_reason\":\"tool_calls\"", "\"finish_reason\":\"length\""))
            }
            sendToDisclosure(fixture)
            fixture.service.confirmSend()
            await(fixture, "output limit settles the turn") { turnIsTerminal(fixture) }
            val turn =
                fixture.storage.turns
                    .listBySession(SESSION_ID)
                    .single()
            assertEquals(TurnState.FAILED.name, turn.state)
            assertEquals("PROTOCOL", turn.errorCode)
            val facts =
                requireNotNull(
                    fixture.storage.modelCalls
                        .listByTurn(turn.id)
                        .single()
                        .failureFacts,
                )
            assertEquals("INCOMPLETE_TOOL_OUTPUT_LIMIT", org.json.JSONObject(facts).getString("reason"))
            assertEquals(1, fixture.wire.callCount)
            assertTrue(
                fixture.storage.toolCalls
                    .listByTurn(turn.id)
                    .isEmpty(),
            )
        } finally {
            settleAndClose(fixture)
        }
    }

    @Test
    fun selectedSessionModelIsUsedForInitialAndBackfillRequests() {
        verifyRepeatedWireId("COMPLETED", sessionModel = "session-selected-model")
    }

    @Test
    fun sessionWithoutModelPreservesAttachmentUntilExplicitSelectionAndSend() {
        val fixture = newFixture(vision = false, sessionModel = null)
        try {
            stageTextAttachment(fixture, "keep attachment until explicit selection")
            val attachments =
                fixture.service.screen.value.pendingAttachments
                    .map { it.id }
            val request =
                ChatSubmission(SESSION_ID, 0, UUID.randomUUID().toString(), "Send after selection", attachments)
            val rejected =
                runBlocking {
                    fixture.service
                        .sendSubmission(request)
                        .await()
                        .outcome
                }
            assertEquals(ChatSubmissionOutcome.Rejected("NO_MODEL_SELECTED"), rejected)
            verifyUnselectedInputPreserved(fixture, attachments)

            fixture.service.selectSessionModel(PROVIDER_ID, "model-e2e")
            await(fixture, "explicit model selection is persisted") {
                fixture.storage.sessions
                    .resolve(SESSION_ID)
                    .modelId == "model-e2e"
            }
            assertEquals(0, fixture.wire.callCount)
            fixture.wire.scriptToolCall("explicit-model-tool", "time_now", "{}")
            fixture.wire.script(
                sseResponse(textAnswerStream("Explicit selection completed.")),
            )
            val admitted =
                runBlocking {
                    fixture.service
                        .sendSubmission(request)
                        .await()
                        .outcome
                }
            assertTrue(admitted is ChatSubmissionOutcome.PendingConfirmation)
            runBlocking { fixture.service.confirmSubmission(request).await() }
            await(fixture, "explicit send and backfill complete") {
                fixture.wire.callCount == 2 &&
                    turnIsTerminal(fixture)
            }
            fixture.wire.requests.forEach { assertEquals("model-e2e", org.json.JSONObject(it.body).getString("model")) }
            assertEquals(
                TurnState.COMPLETED.name,
                fixture.storage.turns
                    .listBySession(SESSION_ID)
                    .single()
                    .state,
            )
            assertEquals("Explicit selection completed.", fixture.assistantMessage())
        } finally {
            settleAndClose(fixture)
        }
    }

    private fun verifyUnselectedInputPreserved(
        fixture: Fixture,
        attachments: List<String>,
    ) {
        assertEquals(
            attachments,
            fixture.service.screen.value.pendingAttachments
                .map { it.id },
        )
        assertNull(fixture.service.screen.value.pendingDisclosure)
        assertTrue(
            fixture.storage.turns
                .listBySession(SESSION_ID)
                .isEmpty(),
        )
        assertTrue(
            fixture.storage.messages
                .listBySession(SESSION_ID)
                .isEmpty(),
        )
        assertEquals(0, fixture.wire.callCount)
    }

    private fun verifyRepeatedWireId(
        expectedState: String,
        expectedResultStatus: String = "SUCCEEDED",
        argsJson: String = "{}",
        sessionModel: String? = "model-e2e",
    ) {
        val fixture = newFixture(vision = false, sessionModel = sessionModel)
        try {
            stageTextAttachment(fixture, "synthetic repeated tool id fixture")
            repeat(2) { fixture.wire.scriptToolCall("same-wire-id", "time_now", argsJson) }
            fixture.wire.script(sseResponse(textAnswerStream("Repeated calls handled.")))
            sendToDisclosure(fixture)
            fixture.service.confirmSend()
            await(fixture, "two repeated-ID rounds complete") {
                fixture.wire.callCount == 3 && turnIsTerminal(fixture)
            }
            fixture.wire.requests.forEach {
                assertEquals(sessionModel ?: "model-e2e", org.json.JSONObject(it.body).getString("model"))
            }
            val turn =
                fixture.storage.turns
                    .listBySession(SESSION_ID)
                    .single()
            assertEquals(TurnState.COMPLETED.name, turn.state)
            val calls = fixture.storage.toolCalls.listByTurn(turn.id)
            assertEquals(2, calls.size)
            assertEquals(2, calls.map { it.id }.toSet().size)
            calls.forEach { call ->
                assertTrue(call.callId != "same-wire-id")
                val result = fixture.storage.toolResults.byToolCall(call.callId)
                assertEquals("tool=${call.name}, result=$result, turn=${turn.errorCode}", expectedState, call.state)
                assertNotNull(result)
                assertEquals(expectedResultStatus, result?.status)
                if (expectedState == "DENIED") {
                    assertTrue(requireNotNull(result).summary.contains("registered schema"))
                    assertTrue(result.summary.contains("unexpected"))
                }
            }
            verifyLiveToolLabels(fixture, calls.map { it.callId }.toSet(), expectedState)
            verifyRepeatedToolBackfill(
                fixture.wire.lastRequestBody,
                calls.map { "${turn.id}/${it.callId}" }.toSet(),
                if (expectedState == "DENIED") "INVALID_ARGUMENTS" else "SUCCEEDED",
            )
        } finally {
            settleAndClose(fixture)
        }
    }

    private fun verifyRepeatedToolBackfill(
        requestBody: String,
        expectedCallRefs: Set<String>,
        outcomeCode: String,
    ) {
        val array = org.json.JSONObject(requestBody).getJSONArray("messages")
        val messages = (0 until array.length()).map(array::getJSONObject)
        val results = messages.filter { it.getString("role") == "tool" }
        assertEquals(2, results.size)
        results.forEach {
            assertEquals("same-wire-id", it.getString("tool_call_id"))
            assertTrue(it.getString("content").startsWith("[$outcomeCode] "))
        }
        val calls =
            messages.filter { it.optJSONArray("tool_calls") != null }.flatMap { message ->
                val toolCalls = message.getJSONArray("tool_calls")
                (0 until toolCalls.length()).map(toolCalls::getJSONObject)
            }
        assertEquals(2, calls.size)
        calls.forEach { call ->
            assertEquals("same-wire-id", call.getString("id"))
            assertFalse(call.has("localId"))
            assertEquals(
                registeredFixtureToolName(requestBody, "time_now"),
                call.getJSONObject("function").getString("name"),
            )
        }
        // Local references are intentional result-delivery facts, not protocol pairing identities.
        val deliveredRefs =
            results
                .map { result ->
                    org.json
                        .JSONObject(
                            result.getString("content").substringAfter("\nDelivery facts: "),
                        ).getString("callRef")
                }.toSet()
        assertEquals(expectedCallRefs, deliveredRefs)
    }

    private fun verifyLiveToolLabels(
        fixture: Fixture,
        callIds: Set<String>,
        expectedState: String,
    ) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val zh = AppLanguageStore.wrapForLocale(context, AppLanguageStore.localeListFor(AppLanguage.ZH_CN))
        val label =
            zh.getString(
                when (expectedState) {
                    "COMPLETED" -> ConversationR.string.tool_state_completed
                    "DENIED" -> com.hilex.app.R.string.approval_code_invalid_arguments
                    else -> error("Unexpected repeated-call fixture state $expectedState")
                },
            )
        await(fixture, "tool timeline contains the exact settled local calls") {
            fixture.service.screen.value.toolTimeline
                .map { it.callId }
                .toSet() == callIds
        }
        fixture.service.screen.value.toolTimeline.forEach { row ->
            assertEquals("Live label must agree with durable $expectedState for ${row.callId}", label, row.stateLabel)
            assertNull("Settled tool must not retain an approval card", row.card)
        }
    }

    @Test
    fun toolLoopWithTextAttachmentRunsTheToolThenAnswers() {
        val fixture = newFixture(vision = false)
        try {
            stageTextAttachment(fixture, "e2e tool body\n")
            fixture.wire.scriptToolCall("call-e2e", "time_now", "{}")
            fixture.wire.script(
                sseResponse(textAnswerStream("现在的时间已查到。")),
            )

            sendToDisclosure(fixture)
            fixture.service.confirmSend()
            await(fixture, "the tool loop completes both model calls") {
                fixture.wire.callCount == 2 && turnIsTerminal(fixture)
            }

            val turn =
                fixture.storage.turns
                    .listBySession(SESSION_ID)
                    .single()
            assertEquals(TurnState.COMPLETED.name, turn.state)
            // The tool actually ran (durable timeline row) and the FINAL answer persisted.
            val call =
                fixture.storage.toolCalls
                    .listByTurn(turn.id)
                    .single()
            assertEquals("time_now", call.name)
            assertEquals("COMPLETED", call.state)
            val result = requireNotNull(fixture.storage.toolResults.byToolCall(call.callId))
            assertEquals("SUCCEEDED", result.status)
            assertTrue(result.verified)
            val payload = requireNotNull(fixture.storage.toolResults.readContent(result))
            val time = Json.parseToJsonElement(payload).jsonObject
            val utcIso = time.getValue("utcIso").jsonPrimitive.content
            assertTrue(utcIso.isNotBlank())
            assertEquals("现在的时间已查到。", fixture.assistantMessage())

            val body = fixture.wire.lastRequestBody
            val messages =
                Json
                    .parseToJsonElement(body)
                    .jsonObject
                    .getValue("messages")
                    .jsonArray
                    .map { it.jsonObject }
            val user = messages.first { it.getValue("role").jsonPrimitive.content == "user" }
            val binding =
                fixture.storage.messageAttachments
                    .listByMessage(fixture.userMessage().id)
                    .single()
            val hash = FileContentStore.sha256Hex("e2e tool body\n".toByteArray(Charsets.UTF_8))
            assertEquals(hash, binding.boundSha256)
            val attachment = user.getValue("content").jsonPrimitive.content
            assertTrue(attachment.contains("【附件 1/1"))
            assertTrue(attachment.contains(hash.take(16)))
            assertTrue(attachment.contains(AttachmentContext.UNTRUSTED_MARKER))
            verifyToolBackfill(messages, registeredFixtureToolName(body, call.name), payload)
        } finally {
            settleAndClose(fixture)
        }
    }

    @Test
    fun incompleteReplyWithoutReplayIsExcludedFromNextRequestAndSummary() {
        disableProviderReplay = true
        val fixture = newFixture(vision = false)
        val partial = "UNFINISHED_DISPLAY_ONLY"
        val prompt = "Original question for history projection"
        val service = fixture.service
        try {
            fixture.storage.sessionPermissionConfigs.setForSession(
                SESSION_ID,
                SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
                System.currentTimeMillis(),
            )
            service.setMode(AgentMode.ACT)
            await(fixture, "Act mode is active") { service.runControl.value.mode == AgentMode.ACT }
            fixture.wire.scriptToolCall("original-clock", "time_now", "{}")
            fixture.wire.script(interruptedTextResponse(partial, readTimeout = false) {})
            service.sendTestMessage(prompt + " context".repeat(1500))
            await(fixture, "original turn fails") { turnIsTerminal(fixture) }
            verifyFailedReplyWasNotReplayed(fixture)
            service.closeSession()
            await(fixture, "session closes") { service.screen.value.openSessionId == null }
            service.openSession(SESSION_ID)
            await(fixture, "partial reply is visible after reopen") {
                service.screen.value.messages
                    .any { it.content == partial }
            }
            fixture.wire.script(sseResponse(textAnswerStream("A complete answer")))
            service.sendTestMessage("New question")
            await(fixture, "new question completes") {
                service.screen.value.messages
                    .any { it.content == "A complete answer" } &&
                    !service.screen.value.isSending
            }
            assertEquals(3, fixture.wire.callCount)
            verifyHistoryAfterFailedReply(fixture, prompt, partial)
            fixture.wire.script(sseResponse(textAnswerStream("Conversation summary")))
            service.compactContext()
            await(fixture, "summary receives source history") { fixture.wire.callCount == 4 && turnIsTerminal(fixture) }
            assertTrue(fixture.wire.lastRequestBody.contains("HISTORY DATA:"))
            assertTrue(fixture.wire.lastRequestBody.contains(prompt))
            assertFalse(fixture.wire.lastRequestBody.contains(partial))
        } finally {
            settleAndClose(fixture)
        }
    }

    private fun verifyFailedReplyWasNotReplayed(fixture: Fixture) {
        val turn =
            fixture.storage.turns
                .listBySession(SESSION_ID)
                .single()
        assertEquals(TurnState.FAILED.name, turn.state)
        val models =
            fixture.storage.modelCalls
                .listByTurn(turn.id)
                .sortedBy { it.ordinal }
        assertEquals(listOf("COMPLETED", "FAILED"), models.map { it.state })
        val model = models.last()
        val facts = org.json.JSONObject(requireNotNull(model.failureFacts))
        assertEquals("PROTOCOL", facts.getString("code"))
        assertFalse(facts.getBoolean("providerAllowsRetry"))
        assertTrue(facts.getBoolean("hasText"))
        assertEquals(2, fixture.wire.callCount)
    }

    private fun verifyHistoryAfterFailedReply(
        fixture: Fixture,
        prompt: String,
        partial: String,
    ) {
        val messages =
            Json
                .parseToJsonElement(
                    fixture.wire.lastRequestBody,
                ).jsonObject
                .getValue("messages")
                .jsonArray
        val receipt = messages.map { it.jsonObject }.single { it["role"]?.jsonPrimitive?.content == "tool" }
        assertEquals("original-clock", receipt.getValue("tool_call_id").jsonPrimitive.content)
        assertTrue(
            receipt
                .getValue("content")
                .jsonPrimitive.content
                .startsWith("[SUCCEEDED]"),
        )
        assertTrue(fixture.wire.lastRequestBody.contains(prompt))
        assertFalse(fixture.wire.lastRequestBody.contains(partial))
    }

    @Test
    fun missingTerminalAfterCopyReplacesPartialReplyInSameTurn() = interruptedReplyAfterCopy(readTimeout = false)

    @Test
    fun readTimeoutAfterCopyReplacesPartialReplyInSameTurn() = interruptedReplyAfterCopy(readTimeout = true)

    @Suppress("LongMethod") // Observe one live preview, its replacement, and the reloaded conversation.
    private fun interruptedReplyAfterCopy(readTimeout: Boolean) {
        val fixture = newFixture(vision = false)
        val interrupt = CompletableDeferred<Unit>()
        val preview = "UNFINISHED_PREVIEW_ONLY"
        val answer = "The copy is complete."
        try {
            val storage = fixture.storage
            val service = fixture.service
            storage.sessionPermissionConfigs.setForSession(
                SESSION_ID,
                SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
                System.currentTimeMillis(),
            )
            service.setMode(AgentMode.ACT)
            await(fixture, "Act mode is active") { service.runControl.value.mode == AgentMode.ACT }
            val directory = FileScopePath.fromModelReference(storage.workspaces.defaultDirectory(SESSION_ID, 1))
            val root = storage.workspaces.managedDirectory(directory.scopeId).toFile()
            val contents = UUID.randomUUID().toString()
            File(root, "source.txt").writeText(contents)
            val source = FileScopePath(directory.scopeId, "source.txt").toModelReference()
            val destination = FileScopePath(directory.scopeId, "copy.txt").toModelReference()
            val args = """{"source":"$source","destination":"$destination"}"""
            fixture.wire.scriptToolCall("copy-call", "files_copy", args)
            fixture.wire.script(
                interruptedTextResponse(preview, readTimeout) { interrupt.await() },
                sseResponse(textAnswerStream(answer)),
            )
            service.sendTestMessage("Copy source.txt to copy.txt and confirm.")
            await(fixture, "partial reply is visible before the stream breaks") {
                service.screen.value.activeTurn
                    ?.streamingText == preview
            }
            interrupt.complete(Unit)
            await(fixture, "original turn settles") { turnIsTerminal(fixture) }
            val turn = storage.turns.listBySession(SESSION_ID).single()
            assertEquals(TurnState.COMPLETED.name, turn.state)
            assertEquals(3, fixture.wire.callCount)
            val models = storage.modelCalls.listByTurn(turn.id).sortedBy { it.ordinal }
            assertEquals(listOf("COMPLETED", "FAILED", "COMPLETED"), models.map { it.state })
            val facts = org.json.JSONObject(requireNotNull(models[1].failureFacts))
            assertEquals(if (readTimeout) "TIMEOUT" else "PROTOCOL", facts.getString("code"))
            assertEquals(if (readTimeout) "TIMEOUT" else "MISSING_TERMINAL", facts.getString("reason"))
            assertTrue(facts.getBoolean("hasText"))
            assertEquals(contents, File(root, "copy.txt").readText())
            val call = storage.toolCalls.listByTurn(turn.id).single()
            assertEquals("files_copy", call.name)
            assertEquals("COMPLETED", call.state)
            assertEquals(1, copyExecutions.get())
            val result = requireNotNull(storage.toolResults.byToolCall(call.id))
            assertEquals("SUCCEEDED", result.status)
            assertTrue(result.verified)
            val saved = Json.parseToJsonElement(requireNotNull(storage.toolResults.readContent(result))).jsonObject
            assertEquals(
                FileContentStore.sha256Hex(contents.toByteArray()),
                saved.getValue("sha256").jsonPrimitive.content,
            )
            val payload = JsonObject(saved - "usageBytesAfter").toString()
            val wireName = registeredFixtureToolName(fixture.wire.allBodies.first(), call.name)
            fixture.wire.allBodies.drop(1).forEach { body ->
                assertFalse(body.contains(preview))
                val messages =
                    Json
                        .parseToJsonElement(
                            body,
                        ).jsonObject
                        .getValue("messages")
                        .jsonArray
                        .map { it.jsonObject }
                verifyToolBackfill(messages, wireName, payload, "copy-call")
            }
            val replies =
                storage.messages.listBySession(SESSION_ID).filter {
                    it.role == ModelRole.ASSISTANT.name && it.kind == ChatHistoryBuilder.KIND_TEXT
                }
            assertEquals(listOf(answer), replies.map { storage.messages.readContent(it) })
            service.closeSession()
            await(fixture, "session closes") { service.screen.value.openSessionId == null }
            service.openSession(SESSION_ID)
            await(fixture, "final reply is restored") {
                service.screen.value.messages
                    .any { it.content == answer }
            }
            assertTrue(
                service.screen.value.messages
                    .none { it.content.contains(preview) },
            )
            fixture.wire.script(sseResponse(textAnswerStream("History checked.")))
            service.sendTestMessage("What was the outcome?")
            await(fixture, "next turn consumes restored history") {
                fixture.wire.callCount == 4 &&
                    turnIsTerminal(fixture)
            }
            val history =
                Json
                    .parseToJsonElement(
                        fixture.wire.lastRequestBody,
                    ).jsonObject
                    .getValue("messages")
                    .jsonArray
            assertFalse(history.toString().contains(preview))
            val priorReplies =
                history
                    .map {
                        it.jsonObject
                    }.filter { it["role"]?.jsonPrimitive?.content == "assistant" }
            assertEquals(1, priorReplies.count { it["content"]?.jsonPrimitive?.content == answer })
            assertEquals(1, copyExecutions.get())
        } finally {
            interrupt.complete(Unit)
            settleAndClose(fixture)
        }
    }

    @Test
    fun timeBackfillRejectsMissingMismatchedAndIncorrectResults() {
        val assistant =
            Json
                .parseToJsonElement(
                    """{"role":"assistant","tool_calls":[{"id":"call-e2e","function":{"name":"time_now"}}]}""",
                ).jsonObject
        val stored = """{"utcIso":"2026-12-01T00:00:00Z"}"""

        fun messages(
            id: String,
            time: String,
        ) = listOf(
            assistant,
            kotlinx.serialization.json.buildJsonObject {
                put("role", kotlinx.serialization.json.JsonPrimitive("tool"))
                put("tool_call_id", kotlinx.serialization.json.JsonPrimitive(id))
                put("content", kotlinx.serialization.json.JsonPrimitive("[SUCCEEDED] $time"))
            },
        )
        verifyToolBackfill(messages("call-e2e", stored), "time_now", stored)
        org.junit.Assert.assertThrows(NoSuchElementException::class.java) {
            verifyToolBackfill(listOf(assistant), "time_now", stored)
        }
        org.junit.Assert.assertThrows(AssertionError::class.java) {
            verifyToolBackfill(messages("another-call", stored), "time_now", stored)
        }
        org.junit.Assert.assertThrows(AssertionError::class.java) {
            verifyToolBackfill(messages("call-e2e", "{}"), "time_now", stored)
        }
    }

    private fun verifyToolBackfill(
        messages: List<kotlinx.serialization.json.JsonObject>,
        wireName: String,
        payload: String,
        expectedCallId: String = "call-e2e",
    ) {
        val assistant =
            messages.single {
                it
                    .getValue(
                        "role",
                    ).jsonPrimitive.content == "assistant" && "tool_calls" in it
            }
        val call =
            assistant
                .getValue("tool_calls")
                .jsonArray
                .single()
                .jsonObject
        val id = call.getValue("id").jsonPrimitive.content
        assertEquals(expectedCallId, id)
        assertEquals(
            wireName,
            call
                .getValue("function")
                .jsonObject
                .getValue("name")
                .jsonPrimitive.content,
        )
        val result = messages.single { it.getValue("role").jsonPrimitive.content == "tool" }
        assertTrue(messages.indexOf(assistant) < messages.indexOf(result))
        assertEquals(id, result.getValue("tool_call_id").jsonPrimitive.content)
        val summary =
            result
                .getValue("content")
                .jsonPrimitive.content
                .substringBefore("\nDelivery facts: ")
        assertTrue(summary.startsWith("[SUCCEEDED] "))
        assertEquals(Json.parseToJsonElement(payload), Json.parseToJsonElement(summary.removePrefix("[SUCCEEDED] ")))
    }

    @Test
    fun cancelMidStreamTerminalizesAndTheResendSucceeds() {
        val fixture = newFixture(vision = false)
        try {
            stageTextAttachment(fixture, "e2e cancel body\n")
            val partialDelta =
                "data: {\"id\":\"chatcmpl-e2e\",\"choices\":[{\"index\":0,\"delta\":{\"content\":\"半\"}," +
                    "\"finish_reason\":null}]}\n\n"
            fixture.wire.script(
                stalledResponse(partialDelta),
                sseResponse(textAnswerStream("重试成功。")),
            )

            sendToDisclosure(fixture)
            fixture.service.confirmSend()
            await(fixture, "the turn is streaming from the stalled wire") {
                val t =
                    fixture.storage.turns
                        .listBySession(SESSION_ID)
                        .lastOrNull()
                t != null &&
                    !TurnState.valueOf(t.state).isTerminal &&
                    fixture.wire.callCount == 1 &&
                    fixture.service.screen.value.activeTurn
                        ?.streamingText == "半"
            }

            fixture.service.stop()
            await(fixture, "the cancelled turn terminalizes") { turnIsTerminal(fixture) }
            assertEquals(
                TurnState.CANCELLED.name,
                fixture.storage.turns
                    .listBySession(SESSION_ID)
                    .first()
                    .state,
            )

            // A user-initiated stop is NOT a retryable failure (the retry button targets the
            // newest FAILED turn): the user re-sends. The durable file is re-imported
            // (fresh staging) and the second scripted stream answers.
            stageTextAttachment(fixture, "e2e cancel body\n")
            val turnsBefore =
                fixture.storage.turns
                    .listBySession(SESSION_ID)
                    .size
            fixture.service.sendTestMessage("重新发送")
            await(fixture, "the resend disclosure is shown") {
                fixture.service.screen.value.pendingDisclosure != null
            }
            fixture.service.confirmSend()
            await(fixture, "the resent turn completes") {
                val turns = fixture.storage.turns.listBySession(SESSION_ID)
                turns.size == turnsBefore + 1 &&
                    TurnState.valueOf(turns.last().state) == TurnState.COMPLETED
            }
            assertEquals("重试成功。", fixture.assistantMessage())
        } finally {
            settleAndClose(fixture)
        }
    }

    @Test
    fun processRecyclingKeepsThePersistedAttachmentAndDropsTheStaging() {
        val fixture = newFixture(vision = true)
        try {
            stageImageAttachment(fixture)
            val artifactsBefore = fixture.storage.artifacts.listBySession(SESSION_ID)
            assertEquals("raw + normalized registered", 2, artifactsBefore.size)
            val normalizedBefore = artifactsBefore.single { it.relativePath.contains("normalized.") }
            val normalizedFile =
                fixture.workspaceRoot
                    .toPath()
                    .resolve(FileScopePath.fromModelReference(normalizedBefore.relativePath).relativePath)
                    .toFile()
            assertTrue("the normalized file exists pre-death", normalizedFile.exists())

            // Simulated process death: the service scope dies (in-memory staging is gone)
            // and the storage connection closes — a killed process leaves committed state.
            stopFixtureScope(fixture.serviceScope)
            fixture.storage.close()

            // A fresh process over the SAME database file.
            val storage2 =
                HelixStorage.open(
                    ApplicationProvider.getApplicationContext<Context>(),
                    fixture.dbName,
                    fixture.dataDir,
                )
            try {
                assertPersistedStateSurvived(fixture, storage2)
                assertFreshServiceStagingIsEmpty(fixture, storage2)
            } finally {
                storage2.close()
            }
        } finally {
            try {
                Thread.sleep(SETTLE_MILLIS)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
    }

    @Test
    fun oversizedImageIsBlockedAtStagingWithNoArtifact() {
        val fixture = newFixture(vision = true)
        try {
            val context = ApplicationProvider.getApplicationContext<Context>()
            // PNG magic + padding above the 10 MiB import cap.
            val source = File(context.cacheDir, "oversized-${UUID.randomUUID()}.png")
            val magic = pngMagic()
            source.outputStream().use { out ->
                out.write(magic)
                val padding = ByteArray(64 * 1024)
                var remaining = (VisionLimits.MAX_INPUT_BYTES + 1 - magic.size).toInt()
                while (remaining > 0) {
                    val n = minOf(padding.size, remaining)
                    out.write(padding, 0, n)
                    remaining -= n
                }
            }
            sourceFiles[URI_KEY] = source
            fixture.service.stageAttachment(URI_KEY)
            await(fixture, "the oversized image is blocked") { fixture.service.screen.value.blockedReason != null }
            val blocked = fixture.service.screen.value.blockedReason
            assertTrue("the 10 MiB cap text, was: $blocked", blocked != null && blocked.contains("10 MiB"))
            assertEquals(
                "no artifact may register",
                0,
                fixture.storage.artifacts
                    .listBySession(SESSION_ID)
                    .size,
            )
            assertTrue(
                fixture.service.screen.value.pendingAttachments
                    .isEmpty(),
            )
        } finally {
            settleAndClose(fixture)
        }
    }

    @Test
    fun forgedImageHeaderFailsClosedAtNormalization() {
        val fixture = newFixture(vision = true)
        try {
            val context = ApplicationProvider.getApplicationContext<Context>()
            // A ~20 B file whose JPEG SOF claims 30000x30000 (the HXA-055 Phase 1 bomb):
            // the header is visible to the bounds probe but the bytes are tiny — the
            // normalization must fail closed (never trust the header for memory math).
            val source = File(context.cacheDir, "bomb-${UUID.randomUUID()}.jpg")
            source.writeBytes(makeForgedSofJpeg(30_000))
            sourceFiles[URI_KEY] = source
            fixture.service.stageAttachment(URI_KEY)
            await(fixture, "the forged-header image surfaces a block or a marked entry") {
                val s = fixture.service.screen.value
                s.blockedReason != null || s.pendingAttachments.isNotEmpty()
            }
            // In EVERY branch: no normalized artifact exists and nothing reaches the wire;
            // if the entry is marked (not blocked), a send is blocked fail-closed too.
            val normalized =
                fixture.storage
                    .artifacts
                    .listBySession(SESSION_ID)
                    .filter { it.relativePath.contains("normalized.") }
            assertEquals("no normalized artifact may exist for a forged header", 0, normalized.size)
            if (fixture.service.screen.value.pendingAttachments
                    .isNotEmpty()
            ) {
                fixture.wire.script(sseResponse(textAnswerStream("不可达。")))
                fixture.service.sendTestMessage("发送这张图")
                await(
                    fixture,
                    "the forged-header send is blocked",
                ) { fixture.service.screen.value.blockedReason != null }
            }
            assertEquals("nothing may reach the wire", 0, fixture.wire.callCount)
        } finally {
            settleAndClose(fixture)
        }
    }

    @Test
    fun unsupportedTypesAreStablyRefusedWithoutSideEffects() {
        // The closed unsupported boundary (HXA-056): legacy DOC-binary / audio / UTF-16 text are
        // REFUSED at the closed classifier — no OCR, no media decode, no Provider upload, no base64
        // in any context, no derived artifacts. PDF / DOCX are NO LONGER refused: the P0-B
        // document batch is an extracted-document text attachment (see
        // DocumentAttachmentExtractionDeviceTest for the positive path).
        val cases =
            listOf(
                "binary.doc" to ole2Bytes(),
                "clip.wav" to wavBytes(),
                "utf16.txt" to "utf-16 body".toByteArray(java.nio.charset.StandardCharsets.UTF_16LE),
            )
        for ((name, bytes) in cases) {
            val fixture = newFixture(vision = false)
            try {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val source = File(context.cacheDir, "refused-${UUID.randomUUID()}-${name.substringAfterLast('.')}")
                source.writeBytes(bytes)
                sourceFiles[URI_KEY] = source
                fixture.service.stageAttachment(URI_KEY)
                await(fixture, "$name is refused") { fixture.service.screen.value.blockedReason != null }
                val blocked = fixture.service.screen.value.blockedReason
                assertTrue(
                    "$name must carry the stable unsupported refusal, was: $blocked",
                    blocked != null && blocked.contains(UNSUPPORTED_TEXT),
                )
                assertEquals(
                    "$name must not register an artifact",
                    0,
                    fixture.storage.artifacts
                        .listBySession(SESSION_ID)
                        .size,
                )
                assertTrue(
                    "$name must not stage",
                    fixture.service.screen.value.pendingAttachments
                        .isEmpty(),
                )
                assertEquals("$name must not reach the Provider wire", 0, fixture.wire.callCount)
                val attachmentRoot = File(fixture.workspaceRoot, "input/attachments")
                assertTrue(
                    "$name must leave no imported payload or orphan attachment-id directory",
                    !attachmentRoot.exists() || attachmentRoot.listFiles().orEmpty().isEmpty(),
                )
            } finally {
                settleAndClose(fixture)
            }
        }
    }

    @Test
    fun duplicateSendPersistsTwoIndependentTurns() {
        val fixture = newFixture(vision = false)
        try {
            stageTextAttachment(fixture, "e2e duplicate body\n")
            fixture.wire.script(
                sseResponse(textAnswerStream("第一条。")),
                sseResponse(textAnswerStream("第二条。")),
            )

            sendToDisclosure(fixture)
            fixture.service.confirmSend()
            await(fixture, "the first turn completes") { turnIsTerminal(fixture) }
            // The send consumed the staging; the duplicate send re-imports the SAME durable
            // file through a fresh picker import (the picker path is the only staging entry).
            stageTextAttachment(fixture, "e2e duplicate body\n")
            fixture.service.sendTestMessage("重复发送")
            await(fixture, "the second disclosure") { fixture.service.screen.value.pendingDisclosure != null }
            fixture.service.confirmSend()
            await(fixture, "the second turn completes") {
                fixture.storage.turns
                    .listBySession(SESSION_ID)
                    .size == 2 &&
                    fixture.storage
                        .turns
                        .listBySession(SESSION_ID)
                        .all { it.state == TurnState.COMPLETED.name }
            }
            assertEquals(2, fixture.wire.callCount)
            val replies =
                fixture.storage
                    .messages
                    .listBySession(SESSION_ID)
                    .filter { it.role == ModelRole.ASSISTANT.name }
                    .map { fixture.storage.messages.readContent(it) }
            assertEquals(listOf("第一条。", "第二条。"), replies)
        } finally {
            settleAndClose(fixture)
        }
    }

    @Test
    fun noPathUriOrBase64LeaksIntoPersistedOrUserVisibleState() {
        val fixture = newFixture(vision = true)
        try {
            val source = stageImageAttachment(fixture)
            val realPath = source.absolutePath

            fixture.wire.script(sseResponse(textAnswerStream("收到。")))
            sendToDisclosure(fixture)
            fixture.service.confirmSend()
            await(fixture, "the turn completes") { turnIsTerminal(fixture) }

            // Scan every model-visible message body and every user-visible screen string
            // for the raw real path, the content URI and a base64 payload slice.
            val normalized =
                fixture.storage
                    .artifacts
                    .listBySession(SESSION_ID)
                    .single { it.relativePath.contains("normalized.") }
            val normalizedBytes =
                fixture.workspaceRoot
                    .toPath()
                    .resolve(FileScopePath.fromModelReference(normalized.relativePath).relativePath)
                    .toFile()
                    .readBytes()
            val b64Slice = Base64.getEncoder().encodeToString(normalizedBytes).substring(0, 24)

            val persisted =
                fixture.storage
                    .messages
                    .listBySession(SESSION_ID)
                    .mapNotNull { fixture.storage.messages.readContent(it) }
                    .joinToString("\n")
            val userVisible =
                buildString {
                    val s = fixture.service.screen.value
                    s.blockedReason?.let { append(it).append('\n') }
                    s.pendingDisclosure?.let { append(it).append('\n') }
                    s.messages.forEach { append(it.content).append('\n') }
                }
            for ((text, label) in listOf(persisted to "persisted messages", userVisible to "user-visible state")) {
                assertTrue("$label must not leak the real path", !text.contains(realPath))
                assertTrue("$label must not leak the content URI", !text.contains(URI_KEY))
                assertTrue("$label must not leak the base64 payload", !text.contains(b64Slice))
            }
        } finally {
            settleAndClose(fixture)
        }
    }

    /** The durable half of the process-death contract: session + artifacts + files survive. */
    private fun assertPersistedStateSurvived(
        fixture: Fixture,
        storage: HelixStorage,
    ) {
        assertEquals("the session survived", 1, storage.sessions.list().size)
        val artifacts2 = storage.artifacts.listBySession(SESSION_ID)
        assertEquals("the raw + normalized artifacts are durable", 2, artifacts2.size)
        val norm2 = artifacts2.single { it.relativePath.contains("normalized.") }
        val file2 =
            fixture.workspaceRoot
                .toPath()
                .resolve(FileScopePath.fromModelReference(norm2.relativePath).relativePath)
                .toFile()
        assertTrue("the normalized file survived", file2.exists())
        assertEquals("the file still matches its snapshot", norm2.size, file2.length())
        // Nothing was sent before the death: no messages, no turns, no bindings.
        assertEquals(0, storage.messages.listBySession(SESSION_ID).size)
        assertEquals(0, storage.turns.listBySession(SESSION_ID).size)
    }

    /** The volatile half: staging is process-local — nothing is pre-staged after a restart. */
    private fun assertFreshServiceStagingIsEmpty(
        fixture: Fixture,
        storage: HelixStorage,
    ) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val service2 =
                buildService(
                    fixture.wire,
                    fixture.workspaceRoot,
                    fixture.suffix,
                    fixture.visionFlag,
                    storage,
                    scope,
                )
            service2.openSession(SESSION_ID)
            val deadline = System.currentTimeMillis() + AWAIT_TIMEOUT_MILLIS
            while (System.currentTimeMillis() < deadline && service2.screen.value.openSessionId != SESSION_ID) {
                Thread.sleep(POLL_MILLIS)
            }
            assertEquals(SESSION_ID, service2.screen.value.openSessionId)
            assertTrue(
                "staging is process-local: nothing is pre-staged after a restart",
                service2.screen.value.pendingAttachments
                    .isEmpty(),
            )
        } finally {
            stopFixtureScope(scope)
        }
    }

    private fun stopFixtureScope(scope: CoroutineScope) =
        runBlocking {
            requireNotNull(scope.coroutineContext[Job]).cancelAndJoin()
        }

    private fun awaitBudget(
        fixture: Fixture,
        budgets: com.hilex.core.model.TurnBudgets,
    ) {
        await(fixture, "session run control is durable") {
            fixture.storage.sessionRunControls.forSession(SESSION_ID)?.let {
                it.mode == com.hilex.core.model.AgentMode.CHAT && !it.chatToolsEnabled && it.budgets == budgets
            } == true
        }
    }

    // --- fixtures ------------------------------------------------------------

    private data class Fixture(
        val storage: HelixStorage,
        val service: ChatService,
        val wire: ScriptedSseWire,
        val workspaceRoot: File,
        val dbName: String,
        val dataDir: File,
        val serviceScope: CoroutineScope,
        val suffix: String,
        val visionFlag: Boolean,
    )

    private fun newFixture(
        vision: Boolean,
        sessionModel: String? = "model-e2e",
    ): Fixture {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val suffix = UUID.randomUUID().toString()
        val dataDir = File(context.filesDir, "attach-e2e-$suffix").apply { mkdirs() }
        val dbName = "attach-e2e-$suffix.db"
        val storage = HelixStorage.open(context, dbName, dataDir)
        val wire = ScriptedSseWire()
        val workspaceRoot = File(context.filesDir, "attach-e2e-ws-$suffix").apply { mkdirs() }
        // The handler turns a would-be silent coroutine death (a SupervisorJob child throwing
        // outside the guarded paths) into a visible logcat line instead of a 30 s await timeout.
        val serviceScope =
            CoroutineScope(
                SupervisorJob() +
                    Dispatchers.IO +
                    CoroutineExceptionHandler { _, e ->
                        android.util.Log.e("E2E-STAGE-EXC", "fixture scope exception", e)
                    },
            )
        val service = buildService(wire, workspaceRoot, suffix, vision, storage, serviceScope, sessionModel)
        // One provider-bound session, opened — staging requires an open session (ADR-0014 §4:
        // attachments are always session-scoped).
        storage.sessions.create(SESSION_ID, "e2e session", PROVIDER_ID, sessionModel, System.currentTimeMillis())
        service.openSession(SESSION_ID)
        return Fixture(storage, service, wire, workspaceRoot, dbName, dataDir, serviceScope, suffix, vision).also {
            await(it, "fixture session opens") { service.screen.value.openSessionId == SESSION_ID }
        }
    }

    /** Builds the production-shaped ChatService over [storage] (fresh in-memory state). */
    private fun buildService(
        wire: ScriptedSseWire,
        workspaceRoot: File,
        suffix: String,
        vision: Boolean,
        storage: HelixStorage,
        serviceScope: CoroutineScope,
        sessionModel: String? = storage.sessions.find(SESSION_ID)?.modelId,
    ): ChatService {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val app = context.applicationContext as HelixApplication
        val zh =
            AppLanguageStore.wrapForLocale(
                context.applicationContext,
                AppLanguageStore.localeListFor(AppLanguage.ZH_CN),
            )
        val lineStore = InMemoryLineStore()
        val statusStore = ProviderTestStatusStore(lineStore)
        val workspaceStore = WorkspaceArtifactStore(ScopeRootResolver { _ -> workspaceRoot.toPath() })
        lateinit var providerService: ProviderService
        val consent = ToolVisionConsent(storage.interactionReceipts, SystemClock())
        val imageSource =
            ArtifactVisionImageSource(storage.artifacts, workspaceStore) { image, destination ->
                BoundImageAccess(storage, consent) { provider, model ->
                    runBlocking { providerService.capabilitiesFor(provider, model)?.vision == true }
                }.verify(image, destination)
            }
        providerService =
            ProviderService(
                storage = storage,
                factory = fixtureProviderFactory(wire, imageSource),
                testStatus = statusStore,
                idGenerator = { "prov-$suffix" },
            )
        seedProvider(storage, statusStore, vision)
        val selected = sessionModel ?: "model-e2e"
        // Publish the same persisted candidate through the real service so the selection UI sees it.
        runBlocking { providerService.saveSelectedModels(PROVIDER_ID, listOf(selected)) }
        if (selected != "model-e2e") {
            // Synthetic exact-model evidence belongs only to this isolated fixture, not the default model.
            val provider = storage.providerConfigs.resolve(PROVIDER_ID)
            statusStore.modelEvidence.verify(
                PROVIDER_ID,
                provider.transportIdentity,
                selected,
                com.hilex.app.provider.ProviderModelVerification(
                    System.currentTimeMillis(),
                    ProviderCapabilities.parse(provider.capabilitySnapshot),
                ),
            )
        }
        return ConversationComposition(
            storage = storage,
            providerService = providerService,
            profileStore = FixedStandardProfileStore,
            toolPipeline = fixtureToolPipeline(app, storage, workspaceRoot),
            idGenerator = { "id-${UUID.randomUUID()}" },
            scope = serviceScope,
            attachmentStaging = stagingFor(workspaceRoot),
            strings = { resId, args -> zh.getString(resId, *args) },
        ).also { it.start() }.chatService
    }

    private fun fixtureProviderFactory(
        wire: ScriptedSseWire,
        imageSource: ArtifactVisionImageSource,
    ): ProviderFactory {
        val credentials = CredentialLookup { ProviderFactory.NO_KEY_PLACEHOLDER }
        val direct = ProviderFactory(credentials, wire.wireClient, { imageSource })
        if (!disableProviderReplay) return direct
        return ProviderFactory(credentials, wire.wireClient, { imageSource }) { config ->
            val adapter = direct.create(config)
            object : ModelProvider by adapter {
                override val allowsInferenceRetry = false
            }
        }
    }

    /** Keep authorization, approval foreign keys and audit in the same fixture database. */
    private fun fixtureToolPipeline(
        app: HelixApplication,
        storage: HelixStorage,
        attachmentRoot: File,
    ): com.hilex.app.tool.ToolPipeline {
        val shared = app.appContainer.toolPipeline
        val registry = fixtureImplementations(shared, storage, attachmentRoot)
        val clock =
            com.hilex.core.model
                .SystemClock()
        val broker =
            com.hilex.app.approval.StorageApprovalBroker(
                approvals = storage.approvals,
                clock = clock,
                idGenerator = { UUID.randomUUID().toString() },
                cardSink = { _, _ -> error("Read-only attachment fixture unexpectedly requested approval") },
            )
        val audit =
            com.hilex.app.approval
                .StorageAuditSink(storage)
        val workspace: (String) -> String? = { sessionId ->
            storage.sessions
                .list()
                .firstOrNull { it.id == sessionId }
                ?.let { it.directoryRef ?: "app" }
        }
        val permissions =
            com.hilex.app.approval.SessionPermissionService(
                storage.sessionPermissionConfigs,
                storage.toolAvailability,
                workspace,
            )
        val dispatcher =
            com.hilex.tools.framework.ToolDispatcher(
                clock = clock,
                registry = registry,
                capabilityCenter = app.appContainer.capabilityCenter,
                policyEngine =
                    com.hilex.core.policy
                        .PolicyEngine(clock),
                approvals = broker,
                audit = audit,
                sessionPermissions = permissions,
                toolAvailability = permissions,
                effectClassifier =
                    com.hilex.app.tool
                        .SessionToolEffectClassifier(workspace),
            )
        return com.hilex.app.tool
            .ToolPipeline(
                registry,
                dispatcher,
                broker,
                audit,
                com.hilex.tools.framework
                    .ToolScheduler(clock, dispatcher, registry),
            ).also { pipeline ->
                discoverAttachmentTools(storage, pipeline)
            }
    }

    private fun discoverAttachmentTools(
        storage: HelixStorage,
        pipeline: com.hilex.app.tool.ToolPipeline,
    ) {
        fixturePipelines[storage] = pipeline
        listOf("time_now", "read", "files_copy").forEach { name ->
            com.hilex.app.test
                .discoverFixtureTool(pipeline, SESSION_ID, name)
        }
    }

    /** File execution and authorization must resolve the same fixture-owned Workspace registry. */
    private fun fixtureImplementations(
        shared: com.hilex.app.tool.ToolPipeline,
        storage: HelixStorage,
        attachmentRoot: File,
    ): com.hilex.tools.framework.ToolRegistry {
        val registry =
            com.hilex.tools.framework
                .ToolRegistry()
        val store =
            WorkspaceArtifactStore(
                ScopeRootResolver { scope ->
                    if (scope == "app") attachmentRoot.toPath() else storage.workspaces.managedDirectory(scope)
                },
            )
        shared.registry.all().forEach { descriptor ->
            val executor =
                when (descriptor.name.value) {
                    "read" -> {
                        com.hilex.tools.files.ReadTool
                            .executor(store)
                    }

                    "files_copy" -> {
                        val copy =
                            com.hilex.tools.files.FilesCopyTool
                                .executor(store)
                        object : ToolExecutor by copy {
                            override fun execute(call: ExecutableToolCall): ToolExecutorResult {
                                copyExecutions.incrementAndGet()
                                return copy.execute(call)
                            }
                        }
                    }

                    else -> {
                        requireNotNull(shared.registry.executor(descriptor.name, descriptor.version))
                    }
                }
            registry.register(descriptor, executor)
        }
        return registry
    }

    /**
     * The keyless provider row + a PASSED connection test (the vision flag per fixture).
     * The probed snapshot lands in the DB `capability_snapshot` column (the vision gate
     * reads it) and the pass record in the test-status store; the row save is skipped when
     * the provider already exists (the fresh-process fixture reuses the durable row).
     */
    private fun seedProvider(
        storage: HelixStorage,
        statusStore: ProviderTestStatusStore,
        vision: Boolean,
    ) {
        val caps =
            ProviderCapabilities(
                streaming = true,
                toolCalls = true,
                parallelToolCalls = false,
                vision = vision,
                reasoning = false,
                jsonSchemaOutput = false,
                maxContextTokens = null,
                source = CapabilitySource.PROBED,
            )
        if (storage.providerConfigs.list().none { it.id == PROVIDER_ID }) {
            storage.providerConfigs.save(
                ProviderConfigSpec(
                    id = PROVIDER_ID,
                    displayName = "E2E Provider",
                    protocol = ProviderProtocol.OPENAI_CHAT_COMPLETIONS,
                    endpoint = "https://one.invalid/v1",
                    model = "model-e2e",
                    headersJson = "{}",
                    secretAlias = ProviderFactory.NO_KEY_ALIAS,
                    capabilitySnapshot = ProviderCapabilities.toJsonString(caps),
                ),
            )
        }
        statusStore.recordPassed(PROVIDER_ID, System.currentTimeMillis(), caps)
    }

    /** The fake-SAF import pipeline + workspace staging rooted at [workspaceRoot] (no real path). */
    private fun stagingFor(workspaceRoot: File): AttachmentStagingSupport =
        AttachmentStagingSupport(
            importer =
                AttachmentImporter(
                    SafImportPipeline(
                        scopeRoots = ScopeRootResolver { _ -> workspaceRoot.toPath() },
                        opener = SafSourceOpener { uri -> requireNotNull(sourceFiles[uri]).inputStream() },
                    ),
                ),
            workspaceScopeId = SCOPE_ID,
            sourceMetadata = { uri ->
                val file = requireNotNull(sourceFiles[uri])
                val mime =
                    when {
                        file.name.endsWith(".png") -> "image/png"
                        file.name.endsWith(".jpg") -> "image/jpeg"
                        else -> "application/octet-stream"
                    }
                SafSourceMetadata(file.length(), mime, file.name)
            },
            resolveWorkspacePath = { scopePath -> workspaceRoot.toPath().resolve(scopePath.relativePath) },
            openPreviewSource = { uri -> requireNotNull(sourceFiles[uri]).inputStream() },
        )

    /** The service only observes the profile flow; the tests pin STANDARD. */
    private object FixedStandardProfileStore : SafetyProfileStore {
        override val profile: SafetyProfile = SafetyProfile.STANDARD
        override val flow: StateFlow<SafetyProfile> = MutableStateFlow(SafetyProfile.STANDARD)
    }

    private fun stageTextAttachment(
        fixture: Fixture,
        body: String,
    ) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val source = File(context.cacheDir, "src-${UUID.randomUUID()}.txt")
        source.writeText(body)
        sourceFiles[URI_KEY] = source
        fixture.service.stageAttachment(URI_KEY)
        await(fixture, "the text attachment stages") { fixture.service.screen.value.pendingAttachments.size == 1 }
    }

    /** Stages one raw-byte attachment under [name] and awaits one pending attachment (no block). */
    private fun stageRawAttachment(
        fixture: Fixture,
        name: String,
        bytes: ByteArray,
    ) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val source = File(context.cacheDir, "raw-${UUID.randomUUID()}-$name")
        source.writeBytes(bytes)
        sourceFiles[URI_KEY] = source
        fixture.service.stageAttachment(URI_KEY)
        await(fixture, "$name stages as an extracted document (not refused)") {
            val s = fixture.service.screen.value
            s.pendingAttachments.size == 1 && s.blockedReason == null
        }
    }

    /** Stages one real PNG (64x64) and returns the source file (for the leak scan). */
    private fun stageImageAttachment(fixture: Fixture): File {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val bmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(0xFFFF3333.toInt())
        val source = File(context.cacheDir, "img-${UUID.randomUUID()}.png")
        source.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()
        sourceFiles[URI_KEY] = source
        fixture.service.stageAttachment(URI_KEY)
        await(fixture, "the image attachment stages (normalized)") {
            val s = fixture.service.screen.value
            s.pendingAttachments.size == 1 && s.blockedReason == null
        }
        return source
    }

    private fun sendToDisclosure(fixture: Fixture) {
        fixture.service.sendTestMessage("处理这个附件")
        await(fixture, "the egress disclosure is shown") { fixture.service.screen.value.pendingDisclosure != null }
    }

    private fun turnIsTerminal(fixture: Fixture): Boolean =
        fixture.storage.turns
            .listBySession(SESSION_ID)
            .isNotEmpty() &&
            fixture.storage
                .turns
                .listBySession(SESSION_ID)
                .all { TurnState.valueOf(it.state).isTerminal }

    private fun Fixture.userMessage() =
        storage.messages.listBySession(SESSION_ID).single { it.role == ModelRole.USER.name }

    private fun Fixture.assistantMessage(): String =
        storage
            .messages
            .listBySession(SESSION_ID)
            .filter { it.role == ModelRole.ASSISTANT.name }
            .maxByOrNull { it.sequence }
            ?.let { storage.messages.readContent(it) }
            ?: error("no assistant message persisted")

    private fun await(
        fixture: Fixture,
        what: String,
        condition: () -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + AWAIT_TIMEOUT_MILLIS
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(POLL_MILLIS)
        }
        val s = fixture.service.screen.value
        error(
            "timed out waiting for: $what (blockedReason=${s.blockedReason}, " +
                "pendingDisclosure=${s.pendingDisclosure != null}, " +
                "pendingAttachments=${s.pendingAttachments.size}, " +
                "isSending=${s.isSending}, wireCalls=${fixture.wire.callCount}, " +
                "turns=${fixture.storage.turns.listBySession(SESSION_ID)}, " +
                "toolResults=${fixture.storage.turns.listBySession(SESSION_ID).flatMap { turn ->
                    fixture.storage.toolCalls.listByTurn(turn.id).map { call ->
                        "${call.name}:${call.state}:${fixture.storage.toolResults.byToolCall(call.callId)}"
                    }
                }}, " +
                "messages=${fixture.storage.messages.listBySession(
                    SESSION_ID,
                ).map { fixture.storage.messages.readContent(it) }})",
        )
    }

    private fun settleAndClose(fixture: Fixture) {
        try {
            Thread.sleep(SETTLE_MILLIS)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        try {
            stopFixtureScope(fixture.serviceScope)
            fixture.storage.close()
        } catch (_: Exception) {
            // settle is best-effort cleanup; the assertions already ran (test-fixture tolerance)
        }
    }

    // --- byte fixtures (closed-magic builders, no external assets) -----------

    /** The PNG signature + IHDR header start (the importer reads only the magic). */
    private fun pngMagic(): ByteArray =
        byteArrayOf(
            0x89.toByte(),
            0x50.toByte(),
            0x4E.toByte(),
            0x47.toByte(),
            0x0D.toByte(),
            0x0A.toByte(),
            0x1A.toByte(),
            0x0A.toByte(),
            0x00,
            0x00,
            0x00,
            0x0D.toByte(),
            0x49.toByte(),
            0x48.toByte(),
            0x44.toByte(),
            0x52.toByte(),
        )

    /** OLE2 compound document magic (DOC/PPT family) + padding. */
    private fun ole2Bytes(): ByteArray {
        val b = ByteArray(64)
        b[0] = 0xD0.toByte()
        b[1] = 0xCF.toByte()
        b[2] = 0x11.toByte()
        b[3] = 0xE0.toByte()
        b[4] = 0xA1.toByte()
        b[5] = 0xB1.toByte()
        b[6] = 0x1A.toByte()
        b[7] = 0xE1.toByte()
        return b
    }

    /** RIFF....WAVE header + padding (PCM audio magic). */
    private fun wavBytes(): ByteArray {
        val b = ByteArray(64)
        "RIFF".forEachIndexed { i, c -> b[i] = c.code.toByte() }
        "WAVE".forEachIndexed { i, c -> b[8 + i] = c.code.toByte() }
        return b
    }

    /**
     * The HXA-055 Phase 1 bomb: a ~20 B file whose JPEG SOF claims [claimed]x[claimed].
     * The bounds probe trusts the header (documented platform fact); the normalization's
     * envelope math must fail closed before any decode at that size is attempted.
     */
    private fun makeForgedSofJpeg(claimed: Int): ByteArray =
        byteArrayOf(
            0xFF.toByte(),
            0xD8.toByte(), // SOI
            0xFF.toByte(),
            0xC0.toByte(), // SOF0
            0x11.toByte(),
            0x00, // length field (17)
            8, // precision
            ((claimed shr 8) and 0xFF).toByte(),
            (claimed and 0xFF).toByte(), // height
            ((claimed shr 8) and 0xFF).toByte(),
            (claimed and 0xFF).toByte(), // width
            1, // components
            1,
            0x11,
            0, // component 1
            0xFF.toByte(),
            0xD9.toByte(), // EOI
        )

    /** A minimal, REAL PDF (hand-written) whose text-showing operator carries [text]. */
    private fun pdfDocumentBytes(text: String): ByteArray =
        (
            "%PDF-1.4\n" +
                "1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n" +
                "2 0 obj\n<< /Type /Pages /Kids [3 0 R] >>\nendobj\n" +
                "3 0 obj\n<< /Type /Page /Parent 2 0 R /Contents 4 0 R >>\nendobj\n" +
                "4 0 obj\n<< /Length ${text.length} >>\nstream\n" +
                "BT /F1 12 Tf ($text) Tj ET\n" +
                "endstream\nendobj\n" +
                "trailer\n<< /Root 1 0 R >>\n%%EOF\n"
        ).toByteArray(Charsets.ISO_8859_1)

    /** A minimal, REAL DOCX (a zip with `word/document.xml`) carrying [text]. */
    private fun docxDocumentBytes(text: String): ByteArray =
        ByteArrayOutputStream().use { out ->
            ZipOutputStream(out).use { zip ->
                zip.putNextEntry(ZipEntry("word/document.xml"))
                zip.write(
                    "<w:document><w:body><w:p><w:r><w:t>$text</w:t></w:r></w:p></w:body></w:document>"
                        .toByteArray(),
                )
                zip.closeEntry()
            }
            out.toByteArray()
        }
}
