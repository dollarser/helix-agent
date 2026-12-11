package com.hilex.core.agent

import com.hilex.core.model.ModelEvent
import com.hilex.core.model.ModelRole
import com.hilex.core.model.RunLogScope
import com.hilex.core.model.ToolCallId
import com.hilex.core.model.TurnState
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentLoopHeadlessTest {
    private fun workflowWrite(path: String): String {
        val name = path.substringAfterLast('/').removeSuffix(".md")
        return """{"path":"$path","content":"---\nname: $name\ndescription: Open list\n---\nOpen the list."}"""
    }

    @Test fun reviewMutationsMatchOnlyTheExactOfferedDocument() {
        val path = "scope:mobile-use:com.example/open-note.md"
        val create = workflowWrite(path)
        assertTrue(matchesReviewArguments("write", create, path))
        assertTrue(matchesReviewArguments("files_delete", """{"path":"$path"}""", path))
        for (key in listOf("com.example", "open-note")) {
            assertFalse(matchesReviewArguments("write", create.replace(key, "other"), path))
        }
        for (flag in listOf("overwrite", "append")) {
            assertFalse(matchesReviewArguments("write", """{"path":"$path","$flag":true}""", path))
        }
        assertFalse(matchesReviewArguments("bash", create, path))
        assertFalse(matchesReviewArguments("write", "{}", path))
        assertFalse(matchesReviewArguments("write", "not-json", path))
        assertFalse(matchesReviewArguments("write", create, null))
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
                assertEquals(
                    AgentLoopEvent.TextChanged("turn", fixture.journal.snapshot().modelCallId, answer),
                    fixture.events.last(),
                )
            }
        }

    private fun reviewEvents(
        index: Int,
        mode: String,
        path: String,
    ): List<ModelEvent> =
        when (index) {
            0 -> {
                calls(false)
            }

            1 -> {
                listOf(ModelEvent.TextDelta("original answer"), ModelEvent.Completed("stop"))
            }

            2 -> {
                if (mode == "transport") {
                    listOf(ModelEvent.Error(com.hilex.core.model.ModelErrorCode.TRANSPORT, false))
                } else if (mode in setOf("create", "wrongPath")) {
                    val target = if (mode == "create") path else "scope:mobile-use:com.other/open.md"
                    listOf(
                        ModelEvent.ToolCallStarted(0, ToolCallId("file-wire"), "write"),
                        ModelEvent.ToolArgumentsDelta(0, workflowWrite(target)),
                        ModelEvent.ToolCallFinished(0),
                        ModelEvent.Completed("tool_calls"),
                    )
                } else if (mode == "invalid") {
                    calls(
                        false,
                    )
                } else {
                    listOf(ModelEvent.TextDelta("no reusable route"), ModelEvent.Completed("stop"))
                }
            }

            else -> {
                check(index == 3 && mode == "create")
                listOf(ModelEvent.TextDelta("document created"), ModelEvent.Completed("stop"))
            }
        }

    @Test fun packageCreationAllowsOnlyOneDirectMarkdownChild() {
        val dir = "scope:mobile-use:org.example.app"

        fun args(path: String) = workflowWrite(path)
        assertEquals("$dir/open.md", reviewMutationPath("write", args("$dir/open.md"), dir))
        for (path in listOf(
            dir,
            "$dir/.md",
            "$dir/foo.txt",
            "$dir/nested/note.md",
            "$dir/../other.md",
            "${dir}2/a.md",
        )) {
            assertFalse(matchesReviewArguments("write", args(path), dir))
        }
        for (tool in listOf("edit", "files_delete")) assertFalse(matchesReviewArguments(tool, args("$dir/a.md"), dir))
        for (flag in listOf("append", "overwrite")) {
            assertFalse(matchesReviewArguments("write", """{"path":"$dir/a.md","$flag":true}""", dir))
        }
    }

    @Test fun discoveryReadsOnlyThePackageThenOneListedDocumentOrAnExactNewTitle() {
        val dir = "scope:mobile-use:org.example.app"
        val listed = setOf("$dir/existing.md")

        fun read(path: String) = """{"path":"$path"}"""

        fun glob(pattern: String) = """{"path":"$dir","pattern":"$pattern"}"""
        assertTrue(matchesReviewArguments("read", read(dir), dir))
        assertFalse(matchesReviewArguments("read", read(listed.single()), dir))
        assertTrue(matchesReviewArguments("read", read(listed.single()), dir, listed))
        assertTrue(matchesReviewArguments("glob", glob("new.md"), dir, listed))
        assertFalse(matchesReviewArguments("read", read("$dir/other.md"), dir, listed))
        for (pattern in listOf("*.md", "../new.md", "existing.md", "a?.md", "**/new.md")) {
            assertFalse(matchesReviewArguments("glob", glob(pattern), dir, listed))
        }
    }

    @Test fun finalReviewOpensOnlyOnceAndRejectsExtraCallsBeforeDispatch() =
        runBlocking {
            val path = "scope:mobile-use:com.example/open.md"
            for (mode in listOf("decline", "invalid", "transport", "create", "wrongPath")) {
                val fixture = HeadlessLoopFixture { index -> reviewEvents(index, mode, path) }
                var retained: String? = null
                val boundary =
                    object : AgentInputBoundary {
                        override suspend fun openResponseReview(
                            exposed: List<com.hilex.core.model.ModelToolSchema>,
                        ): Boolean {
                            check(retained == null)
                            retained = fixture.journal.currentStream().text
                            fixture.journal.runtime.closeSummary("review")
                            fixture.responseReview = true
                            fixture.reviewDocumentPath = path.substringBeforeLast('/')
                            val write =
                                fixture.tools.single().copy(
                                    name =
                                        com.hilex.core.model
                                            .ToolName("write"),
                                )
                            fixture.tools = listOf(write)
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
                assertEquals(if (mode == "create") 4 else 3, fixture.requests.size)
                assertEquals(if (mode == "create") 2 else 1, fixture.dispatched.size)
                val terminal =
                    if (mode == "transport") {
                        ModelStreamTerminal(TurnState.COMPLETED, null, "TRANSPORT")
                    } else if (mode in setOf("invalid", "wrongPath")) {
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
                    listOf(ModelEvent.Error(com.hilex.core.model.ModelErrorCode.TRANSPORT, true))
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
                    listOf(ModelEvent.Error(com.hilex.core.model.ModelErrorCode.TRANSPORT, true))
                }.also { it.inferenceRecovery = true }
            val result = fixture.loop().runToolLoop("s", fixture.journal, "p", null, fixture.control)
            assertEquals(TurnLoopResult.Terminal(ModelStreamTerminal(TurnState.FAILED, "TRANSPORT")), result)
            assertEquals(6, fixture.requests.size)
            assertEquals(5, fixture.observedEvents.count { it == "model.retry_scheduled" })
            val failures = fixture.journal.modelFailures.map { Json.parseToJsonElement(it).jsonObject }
            assertEquals(
                List(5) { JsonPrimitive("RETRY_PLANNED") },
                failures.dropLast(1).map { it["recoveryDecision"] },
            )
            assertEquals(JsonPrimitive("RETRY_LIMIT_REACHED"), failures.last()["recoveryDecision"])
            assertEquals(JsonPrimitive(true), failures.last()["pureInference"])
            assertEquals(JsonPrimitive(fixture.requests.size), failures.last()["attempt"])
            assertTrue(fixture.dispatched.isEmpty())
        }

    @Test fun transientEmptyInferenceRecoversWithoutExecutingAnyTool() =
        runBlocking {
            val fixture =
                HeadlessLoopFixture { index ->
                    if (index == 0) {
                        listOf(ModelEvent.Error(com.hilex.core.model.ModelErrorCode.TRANSPORT, true))
                    } else {
                        listOf(ModelEvent.TextDelta("recovered"), ModelEvent.Completed("stop"))
                    }
                }.also { it.inferenceRecovery = true }
            val result = fixture.loop().runToolLoop("s", fixture.journal, "p", null, fixture.control)
            assertEquals(TurnLoopResult.Terminal(ModelStreamTerminal(TurnState.COMPLETED, null)), result)
            assertEquals(2, fixture.requests.size)
            assertTrue(fixture.dispatched.isEmpty())
            assertEquals(1, fixture.observedEvents.count { it == "model.retry_scheduled" })
        }

    @Test fun attemptEventsLinkActualRetriesWithoutCopyingAnswerTextOrDependingOnTheSink() =
        runBlocking {
            val fixture =
                HeadlessLoopFixture { index ->
                    if (index == 0) {
                        listOf(ModelEvent.Error(com.hilex.core.model.ModelErrorCode.TRANSPORT, true))
                    } else {
                        listOf(
                            ModelEvent.TextDelta("private answer"),
                            ModelEvent.Usage(5, 2),
                            ModelEvent.Completed("stop"),
                        )
                    }
                }
            fixture.inferenceRecovery = true
            val seen =
                mutableListOf<Triple<RunLogScope, String, kotlinx.serialization.json.JsonObject>>()
            fixture.observations =
                com.hilex.core.model.RunObservationSink { scope, event, fields, _ ->
                    seen += Triple(scope, event, fields)
                    error("diagnostic storage unavailable")
                }
            val result = fixture.loop().runToolLoop("s", fixture.journal, "p", null, fixture.control)
            assertEquals(TurnLoopResult.Terminal(ModelStreamTerminal(TurnState.COMPLETED, null)), result)
            assertEquals(
                listOf(
                    "model.attempt_started",
                    "model.attempt_finished",
                    "model.retry_scheduled",
                    "model.attempt_started",
                    "model.attempt_finished",
                ),
                seen.map { it.second },
            )
            assertEquals(listOf(1, 1, 1, 2, 2), seen.map { it.first.attempt })
            assertEquals(2, seen.map { it.first.modelCallId }.distinct().size)
            assertEquals(seen.last().first.modelCallId, seen[2].third["nextModelCallId"]?.toString()?.trim('"'))
            assertEquals("5", seen.last().third["inputTokens"].toString())
            assertTrue(seen.none { "private answer" in it.third.toString() })
        }

    @Test fun aPartialToolCallIsNotReplayedAfterTransportFailure() =
        runBlocking {
            val fixture =
                HeadlessLoopFixture {
                    listOf(
                        ModelEvent.ToolCallStarted(0, ToolCallId("partial"), "read"),
                        ModelEvent.Error(com.hilex.core.model.ModelErrorCode.TRANSPORT, true),
                    )
                }.also { it.inferenceRecovery = true }
            fixture.loop().runToolLoop("s", fixture.journal, "p", null, fixture.control)
            assertEquals(1, fixture.requests.size)
            assertTrue(fixture.dispatched.isEmpty())
        }

    @Test fun refreshesOnToolStartAndAfterSettlementBeforeTheNextResponse() =
        runBlocking {
            lateinit var fixture: HeadlessLoopFixture
            var eventsAtToolStart = 0
            fixture =
                HeadlessLoopFixture { index ->
                    if (index == 0) {
                        calls(false)
                    } else {
                        assertEquals(listOf(AgentLoopEvent.Refresh), fixture.events.drop(eventsAtToolStart))
                        listOf(ModelEvent.TextDelta("done"), ModelEvent.Completed("stop"))
                    }
                }
            var observed = false
            fixture.beforeTools = {
                assertEquals(1, fixture.requests.size)
                assertTrue(fixture.journal.snapshot().modelCallClosed)
                assertEquals(AgentLoopEvent.Refresh, fixture.events.last())
                assertTrue("assistant-committed" in fixture.journal.log)
                eventsAtToolStart = fixture.events.size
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
                assertEquals(
                    AgentLoopEvent.TextChanged("turn", fixture.journal.snapshot().modelCallId, "14"),
                    fixture.events.last(),
                )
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

    @Test fun noProgressAcceptsCompletedTextAndKeepsFinalStreamFailures() =
        runBlocking {
            val answer = "I found two matches."
            val text = ModelEvent.TextDelta(answer)
            val stop = ModelEvent.Completed("stop")
            val noProgress = ModelStreamTerminal(TurnState.FAILED, "TOOL_LOOP_NO_PROGRESS")
            val cases =
                listOf(
                    listOf(text, stop) to ModelStreamTerminal(TurnState.COMPLETED, null),
                    listOf(ModelEvent.TextDelta(" "), stop) to noProgress,
                    listOf(text) to ModelStreamTerminal(TurnState.FAILED, "PROTOCOL"),
                    (listOf(text) + calls(false)) to noProgress,
                    listOf(text, ModelEvent.Completed("length")) to
                        ModelStreamTerminal(TurnState.FAILED, "OUTPUT_TOKEN_LIMIT"),
                    listOf(text, ModelEvent.Error(com.hilex.core.model.ModelErrorCode.TRANSPORT, false)) to
                        ModelStreamTerminal(TurnState.FAILED, "TRANSPORT"),
                )
            for ((finalEvents, expected) in cases) {
                val fixture = HeadlessLoopFixture { if (it == 0) calls(false) else finalEvents }
                fixture.stopProgress = true
                val result = fixture.loop().runToolLoop("s", fixture.journal, "p", null, fixture.control)
                assertEquals(TurnLoopResult.Terminal(expected), result)
                assertEquals(2, fixture.requests.size)
                assertTrue(
                    fixture.requests
                        .last()
                        .tools
                        .isEmpty(),
                )
                assertEquals(1, fixture.dispatched.size)
                if (expected.state == TurnState.COMPLETED) assertEquals(answer, fixture.journal.currentStream().text)
            }
        }

    @Test fun noProgressFinalResponseHonorsGoalBudgetAndCancellation() =
        runBlocking {
            val budget = HeadlessLoopFixture { calls(false) }
            budget.stopProgress = true
            budget.admitGoalRequest = { it.tools.isNotEmpty() }
            assertEquals(
                TurnLoopResult.Terminal(ModelStreamTerminal(TurnState.FAILED, "GOAL_BUDGET_LIMIT")),
                budget.loop().runToolLoop("s", budget.journal, "p", null, budget.control),
            )
            assertEquals(1, budget.requests.size)
            assertEquals(1, budget.dispatched.size)

            val cancelled =
                HeadlessLoopFixture {
                    if (it == 0) calls(false) else listOf(ModelEvent.TextDelta("done"), ModelEvent.Completed("stop"))
                }
            cancelled.stopProgress = true
            val loop =
                cancelled.loop { _, _, _, request ->
                    if (request.tools.isEmpty()) cancelled.cancelAfterEvent = 0
                }
            assertEquals(
                TurnLoopResult.Terminal(ModelStreamTerminal(TurnState.CANCELLED, null)),
                loop.runToolLoop("s", cancelled.journal, "p", null, cancelled.control),
            )
            assertEquals(2, cancelled.requests.size)
            assertEquals(1, cancelled.dispatched.size)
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

    @Test fun eofAfterClosedToolCallsNeverReachesDispatcher() =
        runBlocking {
            val fixture = HeadlessLoopFixture { calls(false).dropLast(1) }
            assertEquals(
                TurnLoopResult.Terminal(ModelStreamTerminal(TurnState.FAILED, "PROTOCOL")),
                fixture.loop().runToolLoop("s", fixture.journal, "p", null, fixture.control),
            )
            assertTrue(fixture.dispatched.isEmpty())
        }

    @Test fun truncatedArgumentsOrLengthStopNeverReachDispatcher() =
        runBlocking {
            val partial =
                listOf(
                    ModelEvent.ToolCallStarted(0, ToolCallId("partial"), "read"),
                    ModelEvent.ToolArgumentsDelta(0, "{"),
                )
            for (prefix in listOf(calls(false).dropLast(1), partial)) {
                val fixture = HeadlessLoopFixture { prefix + ModelEvent.Completed("length") }
                assertEquals(
                    TurnLoopResult.Terminal(ModelStreamTerminal(TurnState.FAILED, "OUTPUT_TOKEN_LIMIT")),
                    fixture.loop().runToolLoop("s", fixture.journal, "p", null, fixture.control),
                )
                assertTrue(fixture.dispatched.isEmpty())
            }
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
                        settings: com.hilex.provider.api.ProviderContextSettings,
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
                            settings: com.hilex.provider.api.ProviderContextSettings,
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
