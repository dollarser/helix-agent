package com.hilex.app.provider

import com.hilex.core.agent.HeadlessLoopFixture
import com.hilex.core.agent.ModelStreamTerminal
import com.hilex.core.agent.TurnLoopResult
import com.hilex.core.model.ModelErrorCode
import com.hilex.core.model.ModelEvent
import com.hilex.core.model.ModelMessage
import com.hilex.core.model.ModelRequest
import com.hilex.core.model.ModelRole
import com.hilex.core.model.NormalizedEndpoint
import com.hilex.core.model.ProviderProtocol
import com.hilex.core.model.ReasoningEffort
import com.hilex.core.model.ToolCallId
import com.hilex.core.model.ToolName
import com.hilex.core.model.TurnState
import com.hilex.provider.api.ModelCatalogResult
import com.hilex.provider.api.ModelProvider
import com.hilex.provider.api.ProviderCheckResult
import com.hilex.provider.api.ProviderDescriptor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BoundModelProviderTest {
    @Test fun modelRejectionIsObservedWithoutRetryOrChangingTheFailure() =
        runBlocking {
            val failure = ModelEvent.Error(ModelErrorCode.HTTP_ERROR, false)
            var requests = 0
            val delegate =
                object : ModelProvider by Fixture() {
                    override fun stream(request: ModelRequest) = flowOf(failure).also { requests++ }
                }
            val observed = mutableListOf<ModelEvent.Error>()
            val bound = BoundModelProvider(delegate, "b", onFailure = { observed += it }) { null }
            val actual = bound.stream(ModelRequest("b", listOf(ModelMessage(ModelRole.USER, "task")))).toList()
            assertEquals(listOf(failure), actual)
            assertEquals(listOf(failure), observed)
            assertEquals(1, requests)
        }

    @Test fun boundApplicationProviderPreservesInferenceRecoveryCapabilityWithoutEnablingManagedAdapters() {
        val bound = BoundModelProvider(Fixture(recovery = true), "b") { null }
        assertTrue(bound.allowsInferenceRetry)
        val failed =
            com.hilex.core.agent.ModelStreamState().apply {
                apply(ModelEvent.Error(ModelErrorCode.TRANSPORT, true))
            }
        assertEquals(
            1000L,
            com.hilex.core.agent.ModelRecoveryPolicy.retryDelayMillis(
                bound.allowsInferenceRetry,
                0,
                failed,
                jitter = 0.5,
            ),
        )
        assertTrue(!BoundModelProvider(Fixture(), "b") { null }.allowsInferenceRetry)
        val builtIn =
            BuiltInModelProvider(bound, responses = bound, catalog = { bound.listModels() }, window = { null })
        assertTrue(builtIn.allowsInferenceRetry)
    }

    @Test fun ordinaryBackfillCompactionAndContinuationKeepTheExactTarget() =
        runBlocking {
            val delegate = Fixture()
            val bound = BoundModelProvider(delegate, "b") { null }
            val initial =
                ModelRequest(
                    model = "b",
                    messages = listOf(ModelMessage(ModelRole.USER, "task")),
                    reasoning = ReasoningEffort.HIGH,
                )
            val result =
                ModelMessage(
                    role = ModelRole.TOOL,
                    text = "verified result",
                    toolCallId = ToolCallId("call-1"),
                    toolName = ToolName("read"),
                )
            val requests =
                listOf(
                    initial,
                    initial.copy(messages = initial.messages + result),
                    initial.copy(
                        messages = listOf(ModelMessage(ModelRole.USER, "Summarize known results")),
                        reasoning = ReasoningEffort.OFF,
                    ),
                    initial.copy(messages = listOf(ModelMessage(ModelRole.USER, "Continue from saved results"))),
                )
            requests.forEach { assertTrue(bound.stream(it).toList().last() is ModelEvent.Completed) }
            assertEquals(requests, delegate.requests)
            assertTrue(delegate.requests.all { it.model == "b" })
        }

    @Test fun hostAccountBindingReachesTheTransport() =
        runBlocking {
            val account = BoundSubscriptionAccount("fixture")
            val delegate =
                object : ModelProvider by Fixture() {
                    override fun stream(request: ModelRequest) =
                        flow {
                            val transportAccount = currentCoroutineContext()[BoundSubscriptionAccount]
                            assertEquals(account, transportAccount)
                            emit(ModelEvent.Completed("stop"))
                        }
                }
            val bound = BoundModelProvider(delegate, "b", subscriptionAccount = account) { null }
            val request = ModelRequest("b", listOf(ModelMessage(ModelRole.USER, "task")))
            assertEquals(listOf(ModelEvent.Completed("stop")), bound.stream(request).toList())
        }

    @Test fun authorityChangedDuringRetryBackoffBlocksTheBoundTransport() =
        runBlocking {
            for (accountChanged in listOf(false, true)) {
                var authorized = true
                val fixture =
                    HeadlessLoopFixture {
                        listOf(ModelEvent.Error(ModelErrorCode.TRANSPORT, true))
                    }
                fixture.inferenceRecovery = true
                fixture.bindProvider = { delegate ->
                    BoundModelProvider(delegate, delegate.descriptor.model, configurationCurrent = {
                        authorized ||
                            accountChanged
                    }) {
                        if (!authorized && accountChanged) ModelEvent.Error(ModelErrorCode.AUTH, false) else null
                    }
                }
                fixture.retryBackoff = { authorized = false }
                val result = fixture.loop().runToolLoop("s", fixture.journal, "p", null, fixture.control)
                val code = if (accountChanged) "AUTH" else "PROTOCOL"
                assertEquals(
                    TurnLoopResult.Terminal(
                        ModelStreamTerminal(TurnState.FAILED, code),
                    ),
                    result,
                )
                assertEquals(1, fixture.requests.size)
                assertEquals(1, fixture.observedEvents.count { it == "model.retry_scheduled" })
                assertTrue(fixture.dispatched.isEmpty())
            }
        }

    @Test fun changedAccountStopsLaterCallsWithoutReplayingTheFirst() =
        runBlocking {
            val delegate = Fixture()
            var current = true
            val bound =
                BoundModelProvider(
                    delegate,
                    "b",
                ) { if (current) null else ModelEvent.Error(ModelErrorCode.AUTH, false) }
            val request = ModelRequest("b", listOf(ModelMessage(ModelRole.USER, "task")))
            bound.stream(request).toList()
            current = false
            assertEquals(ModelErrorCode.AUTH, (bound.stream(request).toList().single() as ModelEvent.Error).code)
            assertEquals(1, delegate.requests.size)
        }

    @Test fun lateNonChatDirectoryEvidenceBlocksFurtherCallsWithoutAnAuthFailure() =
        runBlocking {
            val delegate = Fixture()
            var chatAllowed = true
            val bound = BoundModelProvider(delegate, "b", conversationAllowed = { chatAllowed }) { null }
            val request = ModelRequest("b", listOf(ModelMessage(ModelRole.USER, "task")))
            bound.stream(request).toList()
            chatAllowed = false
            assertEquals(ModelErrorCode.PROTOCOL, (bound.stream(request).toList().single() as ModelEvent.Error).code)
            assertEquals(1, delegate.requests.size)
        }

    @Test fun mismatchedModelCannotReachTransport() =
        runBlocking {
            val delegate = Fixture()
            val bound = BoundModelProvider(delegate, "b") { null }
            val result = bound.stream(ModelRequest("a", listOf(ModelMessage(ModelRole.USER, "task")))).toList()
            assertEquals(ModelErrorCode.PROTOCOL, (result.single() as ModelEvent.Error).code)
            assertTrue(delegate.requests.isEmpty())
        }

    @Test fun cancellationIsNotConvertedToSuccess() =
        runBlocking {
            val delegate = Fixture()
            val bound = BoundModelProvider(delegate, "b") { throw CancellationException("fixture") }
            val result =
                runCatching {
                    bound.stream(ModelRequest("b", listOf(ModelMessage(ModelRole.USER, "task")))).toList()
                }
            assertTrue(result.exceptionOrNull() is CancellationException)
            assertTrue(delegate.requests.isEmpty())
        }

    private class Fixture(
        private val recovery: Boolean = false,
    ) : ModelProvider {
        override val allowsInferenceRetry get() = recovery
        val requests = mutableListOf<ModelRequest>()
        override val descriptor =
            ProviderDescriptor(
                "p",
                "Fixture",
                ProviderProtocol.OPENAI_CHAT_COMPLETIONS,
                "b",
                NormalizedEndpoint.parse("https://example.test/v1"),
            )

        override suspend fun listModels() = ModelCatalogResult.Listed(listOf("a", "b"))

        override suspend fun validateConfiguration() = ProviderCheckResult.Ok

        override fun stream(request: ModelRequest) =
            flowOf(ModelEvent.TextDelta("ok"), ModelEvent.Completed("stop"))
                .also { requests += request }
    }
}
