package com.hilex.core.agent

import com.hilex.core.agent.ModelStreamState
import com.hilex.core.model.ModelErrorCode
import com.hilex.core.model.ModelEvent
import com.hilex.core.model.ToolCallId
import com.hilex.core.model.TurnState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelStreamStateTest {
    @Test fun cacheMetadataCoexistsWithClientObservation() {
        val state = ModelStreamState()
        state.apply(ModelEvent.Usage(100, 3, 80, 10))
        state.recordClientObservation(ModelClientObservation(10, 1, 2, false))
        val usage =
            kotlinx.serialization.json.Json.parseToJsonElement(
                state.usageJson!!,
            ) as kotlinx.serialization.json.JsonObject
        assertEquals("80", usage.getValue("cachedInputTokens").toString())
        assertEquals("10", usage.getValue("cacheCreationInputTokens").toString())
        assertTrue("clientObservation" in usage)
    }

    @Test fun cacheUsageIsDurableDiagnosticMetadataAndDoesNotIncreaseBudgets() {
        val state = ModelStreamState()
        state.apply(ModelEvent.Usage(100, 3, 80, 10))
        assertEquals(100L, state.inputTokens)
        assertEquals(3L, state.outputTokens)
        assertEquals(
            """{"inputTokens":100,"outputTokens":3,"cachedInputTokens":80,"cacheCreationInputTokens":10}""",
            state.usageJson,
        )
        state.apply(ModelEvent.Usage(null, null, 0, null))
        assertEquals("""{"cachedInputTokens":0}""", state.usageJson)
        assertNull(state.inputTokens)
        state.apply(ModelEvent.Usage(null, null))
        assertNull(state.usageJson)
    }

    @Test fun finishDiagnosticsDistinguishPromisesFromActualToolCallsWithoutInventingContinuation() {
        val promise = ModelStreamState()
        promise.apply(ModelEvent.TextDelta("Next I'll inspect the installation."))
        promise.apply(ModelEvent.Completed("stop"))
        assertEquals("stop", promise.finishReason)
        assertTrue(promise.finishedToolCalls.isEmpty())
        assertEquals(TurnState.COMPLETED, promise.terminal(false).state)

        val action = ModelStreamState()
        action.apply(ModelEvent.ToolCallStarted(0, ToolCallId("call_1"), "mobile_apps"))
        action.apply(ModelEvent.ToolArgumentsDelta(0, "{}"))
        action.apply(ModelEvent.ToolCallFinished(0))
        action.apply(ModelEvent.Completed("tool_calls"))
        assertEquals("tool_calls", action.finishReason)
        assertEquals(1, action.finishedToolCalls.size)
        assertEquals(TurnState.CANCELLED, action.terminal(true).state)
        val diagnostic =
            RequestBudgetDiagnostics.result(
                null,
                action,
                TurnBudgetTracker(
                    com.hilex.core.model
                        .TurnBudgets(maxOutputTokens = 100),
                ),
            )
        assertTrue(diagnostic.contains("\"finishReason\":\"tool_calls\""))
        assertTrue(diagnostic.contains("\"toolCalls\":1"))
        assertFalse(diagnostic.contains("mobile_apps"))
    }

    @Test fun finishDiagnosticsNeverPersistArbitraryProviderText() {
        val state = ModelStreamState()
        state.apply(ModelEvent.Completed("vendor-private-value"))
        assertEquals("other", state.finishReason)
        val absent = ModelStreamState()
        absent.apply(ModelEvent.Completed())
        assertNull(absent.finishReason)
    }

    @Test fun unknownUsageIncludesPartialToolArguments() {
        val state = ModelStreamState()
        state.apply(ModelEvent.TextDelta("text"))
        state.apply(ModelEvent.ToolCallStarted(0, ToolCallId("call"), "write"))
        state.apply(ModelEvent.ToolArgumentsDelta(0, "partial arguments"))
        assertEquals(21L, state.outputSizeBytes)
        assertTrue(state.finishedToolCalls.isEmpty())
    }

    @Test fun providerRetryabilityRemainsDistinctFromTheErrorCategory() {
        listOf(true, false).forEach { retryable ->
            val state = ModelStreamState()
            state.apply(ModelEvent.Error(ModelErrorCode.SERVER_ERROR, retryable))
            assertEquals("SERVER_ERROR", state.terminal(false).errorCode)
            assertEquals(retryable, state.retryableError)
        }
    }

    @Test fun reasoningStartsProgressWithoutLeakingIntoTheAnswer() {
        val state = ModelStreamState()
        val update = state.apply(ModelEvent.ReasoningDelta("private reasoning"))
        assertTrue(update.receivingStarted)
        assertFalse(update.textChanged)
        assertEquals("", state.text)
        assertFalse(state.apply(ModelEvent.TextDelta("answer")).receivingStarted)
        assertEquals("answer", state.text)
    }

    @Test
    fun outputTokenLimitNeverCompletesAnEmptyOrPartialAnswer() {
        listOf("", "partial answer").forEach { partial ->
            val state = ModelStreamState()
            if (partial.isNotEmpty()) state.apply(ModelEvent.TextDelta(partial))
            state.apply(ModelEvent.Completed("length"))
            assertEquals(TurnState.FAILED, state.terminal(cancelled = false).state)
            assertEquals("OUTPUT_TOKEN_LIMIT", state.terminal(cancelled = false).errorCode)
            assertEquals(partial, state.text)
        }
    }

    @Test
    fun outputTokenLimitCannotAuthorizeAnOtherwiseClosedToolCall() {
        val state = ModelStreamState()
        state.apply(ModelEvent.ToolCallStarted(0, ToolCallId("truncated"), "write"))
        state.apply(ModelEvent.ToolArgumentsDelta(0, "{}"))
        state.apply(ModelEvent.ToolCallFinished(0))
        state.apply(ModelEvent.Completed("length"))
        assertEquals(TurnState.FAILED, state.terminal(cancelled = false).state)
        assertEquals(TurnState.CANCELLED, state.terminal(cancelled = true).state)
    }

    @Test
    fun textDeltasExposeOneReceivingTransitionAndAccumulatedText() {
        val state = ModelStreamState()

        val first = state.apply(ModelEvent.TextDelta("你"))
        val second = state.apply(ModelEvent.TextDelta("好"))

        assertTrue(first.textChanged)
        assertTrue(first.receivingStarted)
        assertTrue(second.textChanged)
        assertFalse(second.receivingStarted)
        assertEquals("你好", state.text)
        assertEquals("PROTOCOL", state.terminal(false).errorCode)
        state.apply(ModelEvent.Completed("stop"))
        assertEquals(TurnState.COMPLETED, state.terminal(cancelled = false).state)
    }

    @Test
    fun nullableUsageNeverInventsZero() {
        val state = ModelStreamState()

        state.apply(ModelEvent.Usage(null, null))
        assertNull(state.usageJson)
        state.apply(ModelEvent.Usage(12, null))
        assertEquals("{\"inputTokens\":12}", state.usageJson)
        state.apply(ModelEvent.Usage(null, 7))
        assertEquals("{\"outputTokens\":7}", state.usageJson)
    }

    @Test
    fun finishedToolCallsUseProviderIndexOrderAndKeepRawArgumentFragments() {
        val state = ModelStreamState()
        state.apply(ModelEvent.ToolCallStarted(1, ToolCallId("call-b"), "b"))
        state.apply(ModelEvent.ToolArgumentsDelta(1, "{\"b\":"))
        state.apply(ModelEvent.ToolArgumentsDelta(1, "2}"))
        state.apply(ModelEvent.ToolCallStarted(0, ToolCallId("call-a"), "a"))
        state.apply(ModelEvent.ToolArgumentsDelta(0, "{}"))
        state.apply(ModelEvent.ToolCallFinished(1))
        state.apply(ModelEvent.ToolCallFinished(0))

        assertEquals(listOf("call-a", "call-b"), state.finishedToolCalls.map { it.callId })
        assertEquals("{\"b\":2}", state.finishedToolCalls.last().arguments)
        assertEquals("PROTOCOL", state.terminal(false).errorCode)
        state.apply(ModelEvent.Completed("tool_calls"))
        assertEquals(TurnState.COMPLETED, state.terminal(cancelled = false).state)
    }

    @Test
    fun orphanArgumentAndFinishEventsFailClosed() {
        val state = ModelStreamState()

        state.apply(ModelEvent.ToolArgumentsDelta(3, "{}"))
        state.apply(ModelEvent.ToolCallFinished(3))

        assertTrue(state.finishedToolCalls.isEmpty())
        assertEquals(TurnState.FAILED, state.terminal(cancelled = false).state)
        assertEquals("TOOL_STREAM_INVALID", state.terminal(cancelled = false).errorCode)
    }

    @Test
    fun totalToolArgumentsOverflowFailsClosedBeforeDispatch() {
        val state = ModelStreamState(maxToolArgumentsChars = 4)
        state.apply(ModelEvent.ToolCallStarted(0, ToolCallId("call-1"), "time_now"))
        state.apply(ModelEvent.ToolArgumentsDelta(0, "1234"))
        state.apply(ModelEvent.ToolArgumentsDelta(0, "5"))
        state.apply(ModelEvent.ToolCallFinished(0))

        val terminal = state.terminal(cancelled = false)
        assertEquals(TurnState.FAILED, terminal.state)
        assertEquals("TOOL_ARGS_OVERFLOW", terminal.errorCode)
    }

    @Test
    fun unfinishedSiblingFailsWholeStreamBeforeAnyToolCanRun() {
        val state = ModelStreamState()
        state.apply(ModelEvent.ToolCallStarted(0, ToolCallId("call-1"), "a"))
        state.apply(ModelEvent.ToolCallFinished(0))
        state.apply(ModelEvent.ToolCallStarted(1, ToolCallId("call-2"), "b"))

        val terminal = state.terminal(cancelled = false)
        assertEquals(TurnState.FAILED, terminal.state)
        assertEquals("TOOL_STREAM_TRUNCATED", terminal.errorCode)
        assertTrue(state.finishedToolCalls.size == 1)
    }

    @Test
    fun refusalTakesPrecedenceOverProviderError() {
        val state = ModelStreamState()
        state.apply(ModelEvent.Error(ModelErrorCode.AUTH, retryable = false))
        state.apply(ModelEvent.Refusal())

        val terminal = state.terminal(cancelled = false)
        assertEquals(TurnState.FAILED, terminal.state)
        assertEquals(ModelStreamState.REFUSAL, terminal.errorCode)
    }

    @Test
    fun providerErrorKeepsStableCodeAndSafeMappedLabel() {
        val state = ModelStreamState()
        state.apply(ModelEvent.Error(ModelErrorCode.RATE_LIMITED, retryable = true))

        val terminal = state.terminal(cancelled = false)
        assertEquals(TurnState.FAILED, terminal.state)
        assertEquals("RATE_LIMITED", terminal.errorCode)
    }

    @Test
    fun cancellationHasHighestTerminalPrecedence() {
        val state = ModelStreamState()
        state.apply(ModelEvent.Refusal())

        val terminal = state.terminal(cancelled = true)
        assertEquals(TurnState.CANCELLED, terminal.state)
        assertNull(terminal.errorCode)
    }

    @Test
    fun nonPositiveArgumentBudgetIsRejected() {
        assertThrows(IllegalArgumentException::class.java) { ModelStreamState(maxToolArgumentsChars = 0) }
    }

    @Test
    fun duplicateIndexAndCallIdFailClosed() {
        val duplicateIndex = ModelStreamState()
        duplicateIndex.apply(ModelEvent.ToolCallStarted(0, ToolCallId("call-1"), "a"))
        duplicateIndex.apply(ModelEvent.ToolCallStarted(0, ToolCallId("call-2"), "b"))
        assertEquals("TOOL_STREAM_INVALID", duplicateIndex.terminal(false).errorCode)

        val duplicateId = ModelStreamState()
        duplicateId.apply(ModelEvent.ToolCallStarted(0, ToolCallId("call-1"), "a"))
        duplicateId.apply(ModelEvent.ToolCallStarted(1, ToolCallId("call-1"), "b"))
        assertEquals("TOOL_STREAM_INVALID", duplicateId.terminal(false).errorCode)
    }

    @Test
    fun textAndAggregateToolBudgetsFailClosed() {
        val text = ModelStreamState(maxTextChars = 2)
        text.apply(ModelEvent.TextDelta("ab"))
        text.apply(ModelEvent.TextDelta("c"))
        assertEquals("MODEL_TEXT_OVERFLOW", text.terminal(false).errorCode)
        assertEquals("ab", text.text)

        val aggregate =
            ModelStreamState(
                maxToolArgumentsChars = 4,
                maxAggregateToolArgumentsChars = 5,
            )
        aggregate.apply(ModelEvent.ToolCallStarted(0, ToolCallId("call-1"), "a"))
        aggregate.apply(ModelEvent.ToolArgumentsDelta(0, "123"))
        aggregate.apply(ModelEvent.ToolCallStarted(1, ToolCallId("call-2"), "b"))
        aggregate.apply(ModelEvent.ToolArgumentsDelta(1, "456"))
        assertEquals("TOOL_ARGS_OVERFLOW", aggregate.terminal(false).errorCode)
    }

    @Test
    fun tooManyToolCallsFailClosed() {
        val state = ModelStreamState(maxToolCalls = 1)
        state.apply(ModelEvent.ToolCallStarted(0, ToolCallId("call-1"), "a"))
        state.apply(ModelEvent.ToolCallStarted(1, ToolCallId("call-2"), "b"))
        assertEquals("TOOL_CALL_COUNT_OVERFLOW", state.terminal(false).errorCode)
    }
}
