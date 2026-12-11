package com.hilex.core.agent

import com.hilex.core.model.ModelErrorCode
import com.hilex.core.model.ModelEvent
import com.hilex.core.model.ModelFailureDiagnostic
import com.hilex.core.model.ToolCallId
import com.hilex.core.model.TurnState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelRequestRecoveryTest {
    private fun step(index: Int) =
        listOf(
            ModelEvent.ToolCallStarted(0, ToolCallId("step-$index"), "read"),
            ModelEvent.ToolArgumentsDelta(0, "{\"index\":$index}"),
            ModelEvent.ToolCallFinished(0),
            ModelEvent.Completed("tool_calls"),
        )

    @Test fun retriesOnlyThirteenthRequestAndSixthAttemptCanSucceed() =
        runBlocking {
            val fixture =
                HeadlessLoopFixture { index ->
                    when {
                        index < 12 -> step(index)
                        index < 17 -> listOf(ModelEvent.Error(ModelErrorCode.TRANSPORT, true))
                        else -> listOf(ModelEvent.TextDelta("recovered"), ModelEvent.Completed("stop"))
                    }
                }.also { it.inferenceRecovery = true }
            val result = fixture.loop().runToolLoop("s", fixture.journal, "p", null, fixture.control)
            assertEquals(TurnLoopResult.Terminal(ModelStreamTerminal(TurnState.COMPLETED, null)), result)
            assertEquals(18, fixture.requests.size)
            assertEquals(12, fixture.dispatched.sumOf { it.calls.size })
            assertEquals(5, fixture.observedEvents.count { it == "model.retry_scheduled" })
            assertEquals(
                1,
                fixture.requests
                    .drop(12)
                    .map { it.messages }
                    .distinct()
                    .size,
            )
        }

    @Test fun fiveFailedRetriesEndWithoutRepeatingTwelveEarlierCalls() =
        runBlocking {
            val fixture =
                HeadlessLoopFixture { index ->
                    if (index < 12) step(index) else listOf(ModelEvent.Error(ModelErrorCode.TIMEOUT, true))
                }.also { it.inferenceRecovery = true }
            val result = fixture.loop().runToolLoop("s", fixture.journal, "p", null, fixture.control)
            assertEquals(TurnLoopResult.Terminal(ModelStreamTerminal(TurnState.FAILED, "TIMEOUT")), result)
            assertEquals(18, fixture.requests.size)
            assertEquals(12, fixture.dispatched.sumOf { it.calls.size })
            assertEquals(5, fixture.observedEvents.count { it == "model.retry_scheduled" })
        }

    @Test fun subscriptionRetriesLocalAccountPreflightOnly() =
        runBlocking {
            for (stage in listOf(ModelFailureDiagnostic.Stage.CONFIGURATION, ModelFailureDiagnostic.Stage.HTTP)) {
                val fixture =
                    HeadlessLoopFixture { index ->
                        if (index == 0) {
                            val diagnostic =
                                ModelFailureDiagnostic(
                                    stage,
                                    ModelFailureDiagnostic.Reason.ACCOUNT_STATE_UNAVAILABLE,
                                    adapterRetryable = true,
                                )
                            listOf(ModelEvent.Error(ModelErrorCode.TRANSPORT, true, diagnostic))
                        } else {
                            listOf(ModelEvent.TextDelta("recovered"), ModelEvent.Completed("stop"))
                        }
                    }
                val result = fixture.loop().runToolLoop("s", fixture.journal, "p", null, fixture.control)
                val preflight = stage == ModelFailureDiagnostic.Stage.CONFIGURATION
                val terminal =
                    if (preflight) {
                        ModelStreamTerminal(
                            TurnState.COMPLETED,
                            null,
                        )
                    } else {
                        ModelStreamTerminal(TurnState.FAILED, "TRANSPORT")
                    }
                assertEquals(TurnLoopResult.Terminal(terminal), result)
                assertEquals(if (preflight) 2 else 1, fixture.requests.size)
                assertTrue(fixture.dispatched.isEmpty())
            }
        }

    @Test fun authenticationErrorDoesNotRetry() =
        runBlocking {
            val fixture =
                HeadlessLoopFixture { listOf(ModelEvent.Error(ModelErrorCode.AUTH, false)) }
                    .also { it.inferenceRecovery = true }
            fixture.loop().runToolLoop("s", fixture.journal, "p", null, fixture.control)
            assertEquals(1, fixture.requests.size)
            assertTrue(fixture.dispatched.isEmpty())
        }

    @Test fun compactionDoesNotAddASecondNetworkRetryLayer() =
        runBlocking {
            val fixture =
                HeadlessLoopFixture { listOf(ModelEvent.Error(ModelErrorCode.SERVER_ERROR, true)) }
                    .also { it.inferenceRecovery = true }
            fixture.retryBackoff = { error("Summary requests must not enter ordinary inference backoff") }
            fixture.source =
                object : ContextCompactionSource {
                    override suspend fun inputFloor(model: String) = 0L

                    override suspend fun plan(
                        request: TurnContextRequest,
                        settings: com.hilex.provider.api.ProviderContextSettings,
                        force: Boolean,
                        inputScale: Double,
                    ): ContextCompactionPlan? =
                        ContextCompactionPlan(
                            1,
                            SummaryOutputBudget(128, 128).modelRequest(
                                request.model,
                                "Synthetic history",
                                ContextSummaryFormat("Summarize.", "Preserve facts."),
                            ),
                            request,
                            originalInputTokens = 10000,
                        )
                }
            val result = fixture.loop().runToolLoop("s", fixture.journal, "p", null, fixture.control)
            assertEquals(TurnLoopResult.Terminal(ModelStreamTerminal(TurnState.FAILED, "SERVER_ERROR")), result)
            assertEquals(3, fixture.requests.size)
            assertEquals(2, fixture.observedEvents.count { it == "model.retry_scheduled" })
            assertTrue(fixture.dispatched.isEmpty())
        }
}
