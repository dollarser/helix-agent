package com.helix.core.agent

import com.helix.core.model.ModelEvent
import com.helix.core.model.ModelRole
import com.helix.core.model.ToolCallId
import com.helix.core.model.TurnState
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentLoopHeadlessTest {
    @Test fun reviewArgumentsConstrainOnlyTheOfferedCreate() {
        val fixed = """{"expectedRevision":"new","packageName":"com.example","goal":"open-note"}"""
        val scope =
            kotlinx.serialization.json.Json
                .parseToJsonElement(fixed) as kotlinx.serialization.json.JsonObject
        assertTrue(matchesReviewArguments(fixed, scope))
        for (key in listOf("new", "com.example", "open-note")) {
            assertFalse(matchesReviewArguments(fixed.replace(key, "other"), scope))
        }
        assertFalse(matchesReviewArguments("{}", scope))
        assertFalse(matchesReviewArguments("not-json", scope))
    }

    @Test fun terminalAnswerRetainsModelTextWithoutAddingWrappersOrExtractingASubstring() =
        runBlocking {
            for (answer in listOf("False", "7.25 L", "**Result:**\n\nA normal explanation remains intact.")) {
                val fixture =
                    HeadlessLoopFixture {
                        answer.chunked(3).map { ModelEvent.TextDelta(it) } + ModelEvent.Completed("stop")
                    }
                val result = fixture.loop().runToolLoop("s", fixture.journal, "p", null, fixture.control)
                assertEquals(TurnLoopResult.Terminal(ModelStreamTerminal(TurnState.COMPLETED, null)), result)
                assertEquals(answer, fixture.journal.currentStream().text)
                assertEquals(AgentLoopEvent.TextChanged("turn", answer), fixture.events.last())
            }
        }

    @Test fun finalReviewOpensOnlyOnceAndRejectsExtraCallsBeforeDispatch() =
        runBlocking {
            for (mode in listOf("decline", "invalid", "transport")) {
                val fixture =
                    HeadlessLoopFixture { index ->
                        when (index) {
                            0 -> {
                                calls(false)
                            }

                            1 -> {
                                listOf(ModelEvent.TextDelta("original answer"), ModelEvent.Completed("stop"))
                            }

                            2 -> {
                                if (mode == "transport") {
                                    listOf(ModelEvent.Error(com.helix.core.model.ModelErrorCode.TRANSPORT, false))
                                } else if (mode == "invalid") {
                                    calls(
                                        false,
                                    )
                                } else {
                                    listOf(ModelEvent.TextDelta("no reusable route"), ModelEvent.Completed("stop"))
                                }
                            }

                            else -> {
                                error("Unexpected model request")
                            }
                        }
                    }
                var retained: String? = null
                val boundary =
                    object : AgentInputBoundary {
                        override suspend fun openResponseReview(
                            exposed: List<com.helix.core.model.ModelToolSchema>,
                        ): Boolean {
                            check(retained == null)
                            retained = fixture.journal.currentStream().text
                            fixture.journal.runtime.closeSummary("review")
                            fixture.responseReview = true
                            return true
                        }

                        override suspend fun appendBeforeRequest(
                            sessionId: String,
                            turnId: String,
                        ) = false

                        override suspend fun requestStarting(
                            sessionId: String,
                            turnId: String,
                            modelCallId: String,
                            messageIds: Set<String>,
                        ) = Unit

                        override suspend fun finishResponse(
                            sessionId: String,
                            turnId: String,
                        ): ResponseInputBoundary {
                            fixture.journal.runtime.terminalize(TurnState.COMPLETED)
                            return ResponseInputBoundary.TERMINAL
                        }
                    }
                val result =
                    fixture.loop().runToolLoop(
                        "s",
                        fixture.journal,
                        "p",
                        null,
                        fixture.control,
                        inputDelivery = boundary,
                    )
                assertEquals("original answer", retained)
                assertEquals(3, fixture.requests.size)
                assertEquals(1, fixture.dispatched.size)
                val terminal =
                    if (mode == "transport") {
                        ModelStreamTerminal(TurnState.COMPLETED, null, "TRANSPORT")
                    } else if (mode == "invalid") {
                        ModelStreamTerminal(
                            TurnState.COMPLETED,
                            null,
                            "RESPONSE_REVIEW_TOOL_INVALID",
                        )
                    } else {
                        ModelStreamTerminal(TurnState.COMPLETED, null)
                    }
                assertEquals(TurnLoopResult.Terminal(terminal), result)
            }
        }

    @Test fun retrySelectionSurvivesToolBackfillAndBackfillEntry() =
        runBlocking {
            val fixture =
                HeadlessLoopFixture { index ->
                    if (index == 0) calls(false) else listOf(ModelEvent.TextDelta("done"), ModelEvent.Completed("stop"))
                }
            fixture.loop().runToolLoop("s", fixture.journal, "p", "failed-turn", fixture.control)
            assertEquals(listOf("failed-turn"), fixture.backfillRetryIds)
            val resumed = HeadlessLoopFixture { listOf(ModelEvent.TextDelta("done"), ModelEvent.Completed("stop")) }
            resumed.loop().runToolLoop(
                "s",
                resumed.journal,
                "p",
                "failed-turn",
                resumed.control,
                AgentLoop.Entry.BACKFILL,
            )
            assertEquals(listOf("failed-turn"), resumed.backfillRetryIds)
        }

    @Test fun cancellationDuringBackoffDoesNotStartAnotherModelRequest() =
        runBlocking {
            val fixture =
                HeadlessLoopFixture {
                    listOf(ModelEvent.Error(com.helix.core.model.ModelErrorCode.TRANSPORT, true))
                }.also { it.inferenceRecovery = true }
            val job = async { fixture.loop().runToolLoop("s", fixture.journal, "p", null, fixture.control) }
            withTimeout(2000) {
                while (fixture.journal.log.none { it.startsWith("retry:") }) yield()
            }
            job.cancelAndJoin()
            assertEquals(1, fixture.requests.size)
            assertTrue(fixture.dispatched.isEmpty())
        }

    @Test fun repeatedEmptyFailuresStopAfterFiveRetries() =
        runBlocking {
            val fixture =
                HeadlessLoopFixture {
                    listOf(ModelEvent.Error(com.helix.core.model.ModelErrorCode.TRANSPORT, true))
                }.also { it.inferenceRecovery = true }
            val result = fixture.loop().runToolLoop("s", fixture.journal, "p", null, fixture.control)
            assertEquals(TurnLoopResult.Terminal(ModelStreamTerminal(TurnState.FAILED, "TRANSPORT")), result)
            assertEquals(6, fixture.requests.size)
            assertEquals(5, fixture.journal.log.count { it == "diagnostic:model.automatic_retry" })
            assertTrue(fixture.dispatched.isEmpty())
        }

    @Test fun transientEmptyInferenceRecoversWithoutExecutingAnyTool() =
        runBlocking {
            val fixture =
                HeadlessLoopFixture { index ->
                    if (index == 0) {
                        listOf(ModelEvent.Error(com.helix.core.model.ModelErrorCode.TRANSPORT, true))
                    } else {
                        listOf(ModelEvent.TextDelta("recovered"), ModelEvent.Completed("stop"))
                    }
                }.also { it.inferenceRecovery = true }
            val result = fixture.loop().runToolLoop("s", fixture.journal, "p", null, fixture.control)
            assertEquals(TurnLoopResult.Terminal(ModelStreamTerminal(TurnState.COMPLETED, null)), result)
            assertEquals(2, fixture.requests.size)
            assertTrue(fixture.dispatched.isEmpty())
            assertEquals(1, fixture.journal.log.count { it == "diagnostic:model.automatic_retry" })
        }

    @Test fun aPartialToolCallIsNotReplayedAfterTransportFailure() =
        runBlocking {
            val fixture =
                HeadlessLoopFixture {
                    listOf(
                        ModelEvent.ToolCallStarted(0, ToolCallId("partial"), "read"),
                        ModelEvent.Error(com.helix.core.model.ModelErrorCode.TRANSPORT, true),
                    )
                }.also { it.inferenceRecovery = true }
            fixture.loop().runToolLoop("s", fixture.journal, "p", null, fixture.control)
            assertEquals(1, fixture.requests.size)
            assertTrue(fixture.dispatched.isEmpty())
        }

    @Test fun confirmedRequestIsPublishedBeforeToolsExecute() =
        runBlocking {
            val fixture =
                HeadlessLoopFixture { index ->
                    if (index == 0) calls(false) else listOf(ModelEvent.TextDelta("done"), ModelEvent.Completed("stop"))
                }
            var observed = false
            fixture.beforeTools = {
                assertEquals(1, fixture.requests.size)
                assertTrue(fixture.journal.snapshot().modelCallClosed)
                assertEquals(AgentLoopEvent.Refresh, fixture.events.last())
                assertTrue("assistant-committed" in fixture.journal.log)
                observed = true
            }
            fixture.loop().runToolLoop("s", fixture.journal, "p", null, fixture.control)
            assertTrue(observed)
        }

    @Test fun oneProductionLoopCompletesWithWholeAndFragmentedProviderStreams() =
        runBlocking {
            listOf(false, true).forEach { fragmented ->
                val fixture =
                    HeadlessLoopFixture { index ->
                        if (index ==
                            0
                        ) {
                            calls(fragmented)
                        } else {
                            listOf(ModelEvent.TextDelta("14"), ModelEvent.Usage(30, 2), ModelEvent.Completed("stop"))
                        }
                    }
                val result = fixture.loop().runToolLoop("s", fixture.journal, "p", null, fixture.control)
                assertEquals(TurnLoopResult.Terminal(ModelStreamTerminal(TurnState.COMPLETED, null)), result)
                assertEquals(2, fixture.requests.size)
                assertEquals(2, fixture.modelCallCount)
                assertEquals(54L, fixture.tokenCount)
                assertEquals(
                    listOf("wire-a", "wire-b"),
                    fixture.requests
                        .last()
                        .messages
                        .filter {
                            it.role == ModelRole.TOOL
                        }.map { it.toolCallId?.value },
                )
                assertTrue(
                    fixture.dispatched
                        .single()
                        .calls
                        .all { it.callId.startsWith("local-") },
                )
                assertEquals(AgentLoopEvent.TextChanged("turn", "14"), fixture.events.last())
                assertTrue(fixture.journal.log.indexOf("results-committed") < fixture.journal.log.indexOf("wire:1"))
            }
        }

    @Test fun stopBeforeFirstRequestDoesNotSpendOrExecute() =
        runBlocking {
            val fixture = HeadlessLoopFixture { error("must not call model") }.also { it.cancelled = true }
            assertEquals(
                TurnLoopResult.Terminal(ModelStreamTerminal(TurnState.CANCELLED, null)),
                fixture.loop().runToolLoop("s", fixture.journal, "p", null, fixture.control),
            )
            assertTrue(fixture.requests.isEmpty())
            assertTrue(fixture.dispatched.isEmpty())
            assertEquals(0, fixture.modelCallCount)
        }

    @Test fun stopDuringModelStreamNeverExecutesAnAlreadyDecodedToolCall() =
        runBlocking {
            val fixture = HeadlessLoopFixture { calls(false) }.also { it.cancelAfterEvent = 0 }
            assertEquals(
                TurnLoopResult.Terminal(ModelStreamTerminal(TurnState.CANCELLED, null)),
                fixture.loop().runToolLoop("s", fixture.journal, "p", null, fixture.control),
            )
            assertEquals(1, fixture.requests.size)
            assertTrue(fixture.dispatched.isEmpty())
        }

    @Test fun unknownOutcomeParksOriginalIdentityWithoutAnotherModelCall() =
        runBlocking {
            val fixture = HeadlessLoopFixture { calls(false) }.also { it.unknown = true }
            val result = fixture.loop().runToolLoop("s", fixture.journal, "p", null, fixture.control)
            assertEquals(
                TurnLoopResult.ParkedForReview(
                    fixture.dispatched
                        .single()
                        .calls
                        .map { it.callId },
                ),
                result,
            )
            assertEquals(1, fixture.requests.size)
            assertFalse("results-committed" in fixture.journal.log)
        }

    @Test fun reversedToolReceiptsCannotBeBackfilledAsCorrectHistory() {
        val fixture = HeadlessLoopFixture { calls(false) }.also { it.reverseResults = true }
        val failure =
            assertThrows(IllegalStateException::class.java) {
                runBlocking { fixture.loop().runToolLoop("s", fixture.journal, "p", null, fixture.control) }
            }
        assertEquals("TOOL_BATCH_RESULT_IDENTITY_MISMATCH", failure.message)
        assertEquals(1, fixture.requests.size)
        assertFalse("results-committed" in fixture.journal.log)
    }

    @Test fun failingManifestStorageNeverStartsTheWireRequest() {
        val fixture = HeadlessLoopFixture { error("must not send") }.also { it.journal.failManifest = true }
        assertThrows(IllegalStateException::class.java) {
            runBlocking { fixture.loop().runToolLoop("s", fixture.journal, "p", null, fixture.control) }
        }
        assertTrue(fixture.requests.isEmpty())
        assertTrue(fixture.dispatched.isEmpty())
    }

    @Test fun noProgressFinalResponseCannotStartMoreTools() =
        runBlocking {
            val fixture = HeadlessLoopFixture { calls(false) }.also { it.stopProgress = true }
            assertEquals(
                TurnLoopResult.Terminal(ModelStreamTerminal(TurnState.FAILED, "TOOL_LOOP_NO_PROGRESS")),
                fixture.loop().runToolLoop("s", fixture.journal, "p", null, fixture.control),
            )
            assertEquals(2, fixture.requests.size)
            assertTrue(
                fixture.requests
                    .last()
                    .tools
                    .isEmpty(),
            )
            assertEquals(1, fixture.dispatched.size)
        }

    @Test fun bindingDriftStopsBeforeAnyModelOrToolSubmission() =
        runBlocking {
            val fixture = HeadlessLoopFixture { error("must not reach model") }
            fixture.restored = LoopUsageSnapshot("fixture", 0, 0, 0, "admitted")
            fixture.verifyProviderSnapshot = {
                assertEquals("admitted", it)
                throw ProviderBindingChangedException()
            }
            val result = fixture.loop().runToolLoop("s", fixture.journal, "p", null, fixture.control)
            assertEquals(TurnLoopResult.Terminal(ModelStreamTerminal(TurnState.FAILED, "PROTOCOL")), result)
            assertTrue(fixture.requests.isEmpty())
            assertTrue(fixture.dispatched.isEmpty())
        }

    @Test fun resumedLedgerDoesNotResetModelCallBudget() =
        runBlocking {
            val fixture = HeadlessLoopFixture { listOf(ModelEvent.TextDelta("done"), ModelEvent.Completed("stop")) }
            fixture.restored = LoopUsageSnapshot("fixture", 100_000, 42, 0)
            assertEquals(
                TurnLoopResult.Terminal(ModelStreamTerminal(TurnState.COMPLETED, null)),
                fixture.loop().runToolLoop("s", fixture.journal, "p", null, fixture.control),
            )
            assertEquals(1, fixture.requests.size)
        }

    @Test fun truncatedArgumentsOrLengthStopNeverReachDispatcher() =
        runBlocking {
            val fixture = HeadlessLoopFixture { calls(false).dropLast(1) + ModelEvent.Completed("length") }
            assertEquals(
                TurnLoopResult.Terminal(ModelStreamTerminal(TurnState.FAILED, "OUTPUT_TOKEN_LIMIT")),
                fixture.loop().runToolLoop("s", fixture.journal, "p", null, fixture.control),
            )
            assertTrue(fixture.dispatched.isEmpty())
        }

    @Test fun summaryWireAndRecordedPromptUseTheSameVerbatimSystemContent() =
        runBlocking {
            var planned = false
            val fixture =
                HeadlessLoopFixture {
                    listOf(ModelEvent.TextDelta("Condensed facts."), ModelEvent.Completed("stop"))
                }
            fixture.source =
                object : ContextCompactionSource {
                    override suspend fun inputFloor(model: String) = 0L

                    override suspend fun plan(
                        request: TurnContextRequest,
                        settings: com.helix.provider.api.ProviderContextSettings,
                        force: Boolean,
                        inputScale: Double,
                    ): ContextCompactionPlan? {
                        if (planned) return null
                        planned = true
                        return ContextCompactionPlan(
                            1,
                            SummaryOutputBudget(128, 128).modelRequest(
                                request.model,
                                "Historical fixture",
                                ContextSummaryFormat("Summarize.", "Preserve facts."),
                            ),
                            request,
                            originalInputTokens = 10000,
                        )
                    }
                }
            fixture.loop().runToolLoop("s", fixture.journal, "p", null, fixture.control)
            val recorded = fixture.journal.promptSnapshots.first()
            assertTrue(recorded.second)
            assertEquals(
                fixture.requests
                    .first()
                    .messages
                    .filter { it.role == ModelRole.SYSTEM },
                requireNotNull(recorded.first).modelMessages(),
            )
            assertTrue(requireNotNull(recorded.first).content.endsWith("HISTORY DATA:\n"))
        }

    @Test fun automaticNoGainSettlesUsageAndReadmitsOriginalThroughGoalBudget() =
        runBlocking {
            for (allowOrdinary in listOf(false, true)) {
                val fixture =
                    HeadlessLoopFixture { index ->
                        val text = if (index == 0) "expanded notes ".repeat(240) else "done"
                        listOf(ModelEvent.TextDelta(text), ModelEvent.Usage(90, 10), ModelEvent.Completed("stop"))
                    }
                val original = fixture.journal.history.toList()
                fixture.source =
                    object : ContextCompactionSource {
                        override suspend fun inputFloor(model: String) = 0L

                        override suspend fun plan(
                            request: TurnContextRequest,
                            settings: com.helix.provider.api.ProviderContextSettings,
                            force: Boolean,
                            inputScale: Double,
                        ): ContextCompactionPlan {
                            check(fixture.requests.isEmpty())
                            val format = ContextSummaryFormat("Summarize.", "Preserve facts.")
                            return ContextCompactionPlan(
                                1,
                                SummaryOutputBudget(128, 128).modelRequest(request.model, "history", format),
                                request,
                                originalInputTokens = 512,
                            )
                        }
                    }
                fixture.admitGoalRequest = { it.messages != original || allowOrdinary }
                val result = fixture.loop().runToolLoop("s", fixture.journal, "p", null, fixture.control)
                val terminal =
                    if (allowOrdinary) {
                        ModelStreamTerminal(TurnState.COMPLETED, null)
                    } else {
                        ModelStreamTerminal(TurnState.FAILED, "GOAL_BUDGET_LIMIT")
                    }
                assertEquals(TurnLoopResult.Terminal(terminal), result)
                assertEquals(if (allowOrdinary) 2 else 1, fixture.requests.size)
                if (allowOrdinary) assertEquals(original, fixture.requests.last().messages)
                assertEquals(fixture.requests.size * 100L, fixture.tokenCount)
                assertEquals(0, fixture.journal.compactions)
                assertTrue(fixture.dispatched.isEmpty())
            }
        }

    private fun calls(fragmented: Boolean): List<ModelEvent> =
        buildList {
            listOf("wire-a", "wire-b").forEachIndexed { index, id ->
                add(ModelEvent.ToolCallStarted(index, ToolCallId(id), "read"))
                if (fragmented) {
                    add(ModelEvent.ToolArgumentsDelta(index, "{"))
                    add(ModelEvent.ToolArgumentsDelta(index, "}"))
                } else {
                    add(ModelEvent.ToolArgumentsDelta(index, "{}"))
                }
                add(ModelEvent.ToolCallFinished(index))
            }
            add(ModelEvent.Usage(20, 2))
            add(ModelEvent.Completed("tool_calls"))
        }
}
