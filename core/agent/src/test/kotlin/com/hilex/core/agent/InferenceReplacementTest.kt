package com.hilex.core.agent

import com.hilex.core.model.ModelErrorCode
import com.hilex.core.model.ModelEvent
import com.hilex.core.model.ModelFailureDiagnostic
import com.hilex.core.model.ModelMessage
import com.hilex.core.model.ModelRole
import com.hilex.core.model.ToolCallId
import com.hilex.core.model.TurnState
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InferenceReplacementTest {
    private val eof =
        ModelEvent.Error(
            ModelErrorCode.PROTOCOL,
            true,
            ModelFailureDiagnostic(ModelFailureDiagnostic.Stage.STREAM, ModelFailureDiagnostic.Reason.MISSING_TERMINAL),
        )
    private val timeout =
        ModelEvent.Error(
            ModelErrorCode.TIMEOUT,
            true,
            ModelFailureDiagnostic(ModelFailureDiagnostic.Stage.STREAM, ModelFailureDiagnostic.Reason.TIMEOUT),
        )
    private val empty = listOf(eof)
    private val partial = listOf(ModelEvent.TextDelta("unfinished"), eof)
    private val answer = listOf(ModelEvent.TextDelta("final"), ModelEvent.Completed("stop"))

    private fun fixture(steps: List<List<ModelEvent>>) =
        HeadlessLoopFixture { steps[it] }.also {
            it.inferenceRecovery = true
            it.retryBackoff = {}
        }

    private suspend fun HeadlessLoopFixture.run() = loop().runToolLoop("s", journal, "p", null, control)

    @Test fun mixedFailuresShareOneLimitAndKeepLastFailure() =
        runBlocking {
            val timedOut = listOf(ModelEvent.TextDelta("other"), timeout)
            val cases =
                listOf(
                    listOf(empty, partial, empty, timedOut, empty, timedOut) to "TIMEOUT",
                    (List(5) { empty } + listOf(partial)) to "PROTOCOL",
                    List(6) { partial } to "PROTOCOL",
                )
            for ((steps, code) in cases) {
                val f = fixture(steps)
                assertEquals(TurnLoopResult.Terminal(ModelStreamTerminal(TurnState.FAILED, code)), f.run())
                assertEquals(6, f.requests.size)
                val last = Json.parseToJsonElement(f.journal.modelFailures.last()).jsonObject
                assertEquals("RETRY_LIMIT_REACHED", last.getValue("recoveryDecision").jsonPrimitive.content)
                assertEquals("6", last.getValue("attempt").jsonPrimitive.content)
                assertTrue(f.dispatched.isEmpty())
            }
        }

    @Test fun fifthRetryCanSucceedAfterAlternatingPartialAndEmptyResponses() =
        runBlocking {
            val f = fixture(listOf(partial, empty, partial, empty, partial, answer))
            assertEquals(TurnLoopResult.Terminal(ModelStreamTerminal(TurnState.COMPLETED, null)), f.run())
            assertEquals(6, f.requests.size)
            assertEquals(
                1,
                f.requests
                    .map { it.messages }
                    .distinct()
                    .size,
            )
            val texts = f.events.filterIsInstance<AgentLoopEvent.TextChanged>().map { it.text }
            assertEquals(listOf("unfinished", "", "unfinished", "", "unfinished", "", "final"), texts)
        }

    @Test fun replacementNeverReplaysSettledWriteAndEachNewStepGetsItsOwnBudget() =
        runBlocking {
            val call =
                listOf(
                    ModelEvent.ToolCallStarted(0, ToolCallId("wire-write"), "write"),
                    ModelEvent.ToolArgumentsDelta(0, "{}"),
                    ModelEvent.ToolCallFinished(0),
                    ModelEvent.Completed("tool_calls"),
                )
            val f = fixture(listOf(partial, call, partial, answer))
            assertEquals(TurnLoopResult.Terminal(ModelStreamTerminal(TurnState.COMPLETED, null)), f.run())
            assertEquals(
                "write",
                f.dispatched
                    .single()
                    .calls
                    .single()
                    .name,
            )
            val history = f.requests.last().messages
            assertEquals("wire-write", history.single { it.role == ModelRole.TOOL }.toolCallId?.value)
            assertEquals(f.requests[2].messages, history)
            assertFalse(history.any { "unfinished" in it.text })
            val previews = f.events.filterIsInstance<AgentLoopEvent.TextChanged>()
            assertEquals(listOf("unfinished", "", "unfinished", "", "final"), previews.map { it.text })
            assertEquals(previews.last().modelCallId, previews[3].modelCallId)
            assertFalse(previews[2].modelCallId == previews[3].modelCallId)
            assertEquals("final", f.journal.currentStream().text)
        }

    @Test fun rejectedHandoffRecordsOnlyOriginalFailureAndItsDecision() =
        runBlocking {
            val f = fixture(listOf(partial))
            val journal =
                object : AgentTurnJournal by f.journal {
                    override suspend fun retryModelStream(nextModelCallId: String): Unit = error("registration refused")
                }
            val failure = runCatching { f.loop().runToolLoop("s", journal, "p", null, f.control) }.exceptionOrNull()
            assertEquals("registration refused", failure?.message)
            assertEquals(1, f.requests.size)
            assertEquals("model-1", journal.snapshot().modelCallId)
            assertEquals("unfinished", journal.currentStream().text)
            assertEquals(listOf("model.attempt_started", "model.attempt_finished"), f.observedEvents)
            val facts = Json.parseToJsonElement(f.journal.modelFailures.single()).jsonObject
            assertEquals("PARTIAL_REPLACEMENT_PLANNED", facts.getValue("recoveryDecision").jsonPrimitive.content)
        }

    @Test fun steeringAcceptedDuringBackoffAppearsOnceInTheSuccessorRequest() =
        runBlocking {
            val f = fixture(listOf(partial, answer))
            val steer = ModelMessage(ModelRole.USER, "change direction")
            var pending = false
            f.retryBackoff = { pending = true }
            val boundary =
                object : AgentInputBoundary {
                    override suspend fun appendBeforeRequest(
                        sessionId: String,
                        turnId: String,
                    ): Boolean {
                        if (!pending) return false
                        pending = false
                        f.journal.history += steer
                        return true
                    }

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
                        f.journal.runtime.terminalize(TurnState.COMPLETED)
                        return ResponseInputBoundary.TERMINAL
                    }
                }
            val result = f.loop().runToolLoop("s", f.journal, "p", null, f.control, inputDelivery = boundary)
            assertEquals(TurnLoopResult.Terminal(ModelStreamTerminal(TurnState.COMPLETED, null)), result)
            assertEquals(2, f.requests.size)
            val first = f.requests.first().messages
            assertFalse(steer in first)
            assertEquals(first + steer, f.requests.last().messages)
            assertTrue(f.dispatched.isEmpty())
        }

    @Test fun cancellationAndReAdmissionFailureAfterHandoffSendNothing() =
        runBlocking {
            for (cancel in listOf(true, false)) {
                val f = fixture(listOf(partial))
                f.retryBackoff = { if (cancel) f.cancelled = true else f.admitGoalRequest = { false } }
                val result = f.run() as TurnLoopResult.Terminal
                assertEquals(if (cancel) TurnState.CANCELLED else TurnState.FAILED, result.outcome.state)
                assertEquals(1, f.requests.size)
                assertEquals(1, f.journal.log.count { it.startsWith("retry:") })
                assertEquals(
                    listOf("model.attempt_started", "model.attempt_finished", "model.retry_scheduled"),
                    f.observedEvents,
                )
                assertEquals("", f.journal.currentStream().text)
                assertTrue(f.dispatched.isEmpty())
            }
        }

    @Test fun incompleteToolCallsReasoningAndUnclassifiedEofCannotReplaceText() =
        runBlocking {
            for (events in listOf(
                listOf(ModelEvent.ToolArgumentsDelta(0, "{}"), eof),
                listOf(ModelEvent.ToolCallStarted(0, ToolCallId("frag"), "write"), eof),
                listOf(ModelEvent.ReasoningDelta("internal"), timeout),
                emptyList(),
            )) {
                val f = fixture(listOf(listOf(ModelEvent.TextDelta("partial")) + events))
                assertEquals(TurnState.FAILED, (f.run() as TurnLoopResult.Terminal).outcome.state)
                assertEquals(1, f.requests.size)
                assertTrue(f.dispatched.isEmpty())
            }
        }
}
