package com.hilex.app.provider

import com.helix.core.model.Clock
import com.helix.core.model.ModelErrorCode
import com.helix.core.model.ModelRequest
import com.helix.provider.api.ModelCatalogDiscovery
import com.helix.provider.api.ModelCatalogResult
import com.helix.provider.api.ModelProvider
import com.helix.provider.api.ProviderCheckResult
import com.helix.provider.api.ProviderDescriptor
import com.helix.provider.api.wire.OkHttpWireClient
import com.hilex.app.internal.InMemoryLineStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant

class BuiltInModelDiscoveryTest {
    private val backing = InMemoryLineStore()
    private val store = BuiltInModelCatalogStore(backing) { "fixture-account" }
    private var millis = 1_000L
    private var calls = 0
    private var result: suspend () -> ModelCatalogResult = {
        ModelCatalogResult.Listed(listOf("new-model", BuiltInModel.MODEL_ID))
    }
    private val source =
        object : ModelProvider {
            override val descriptor =
                ProviderDescriptor("fixture", "Fixture", BuiltInModel.connection, BuiltInModel.MODEL_ID)

            override suspend fun listModels(): ModelCatalogResult {
                calls++
                return result()
            }

            override suspend fun validateConfiguration(): ProviderCheckResult = error("No health probe")

            override fun stream(request: ModelRequest): Nothing = error("Directory must never generate")
        }

    private fun discovery() =
        BuiltInModelDiscovery(
            store,
            object : Clock {
                override fun now() = Instant.ofEpochMilli(millis)
            },
            { source },
            {},
        )

    @Test fun clockRollbackDoesNotEraseSuccessfulEvidenceOrBlockManualRefresh() =
        runBlocking {
            val discovery = discovery()
            discovery.refresh(false)
            val previous = discovery.current()
            millis = 500
            result = { ModelCatalogResult.Failed(ModelErrorCode.TRANSPORT, "offline", true) }
            discovery.refresh(true)
            assertEquals(2, calls)
            assertEquals(previous.successfulAt, discovery().current().successfulAt)
            assertEquals(previous.completeModels, discovery().current().completeModels)
            assertEquals(ModelErrorCode.TRANSPORT, discovery.current().failure)
        }

    @Test fun retirementPersistsThroughFailureAndPartialAbsenceUntilPositiveEvidence() =
        runBlocking {
            val discovery = discovery()
            result = { ModelCatalogResult.Listed(listOf("a")) }
            discovery.refresh(false)
            val successfulAt = millis
            millis += BuiltInModelCatalog.SUCCESS_TTL
            result = { ModelCatalogResult.Failed(ModelErrorCode.TRANSPORT, "offline", true) }
            discovery.refresh(false)
            assertEquals(successfulAt, discovery().current().successfulAt)
            assertEquals(millis, discovery.current().checkedAt)
            assertEquals(true, discovery().current().modelMissing("b"))
            millis += BuiltInModelCatalog.FAILURE_TTL
            result = { ModelCatalogResult.Listed(listOf("c"), partial = true) }
            discovery.refresh(false)
            assertEquals(false, discovery.current().modelMissing("a"))
            assertEquals(false, discovery.current().modelMissing("c"))
            assertEquals(true, discovery.current().modelMissing("b"))
            millis += BuiltInModelCatalog.FAILURE_TTL
            result = { ModelCatalogResult.Listed(listOf("b"), partial = true) }
            discovery.refresh(false)
            assertEquals(false, discovery().current().modelMissing("b"))
        }

    @Test fun windowsShareDirectoryCacheAndMissingMetadataRetriesAfterOneMinute() =
        runBlocking {
            val discovery = discovery()
            result = { ModelCatalogResult.Listed(listOf("a", "b"), contextWindows = mapOf("a" to 8192L)) }
            discovery.refresh(false)
            assertEquals(8192L, discovery.contextWindow("a"))
            assertEquals(null, discovery.contextWindow("b"))
            assertEquals(1, calls)
            assertEquals(8192L, discovery().current().contextWindows["a"])
            millis += BuiltInModelCatalog.FAILURE_TTL - 1
            assertEquals(null, discovery.contextWindow("b"))
            assertEquals(1, calls)
            millis++
            result = { ModelCatalogResult.Listed(listOf("a", "b"), contextWindows = mapOf("b" to 32768L)) }
            assertEquals(32768L, discovery.contextWindow("b"))
            assertEquals(2, calls)
            assertEquals(null, discovery.contextWindow("a"))
            assertEquals(2, calls)
        }

    @Test fun partialFirstDirectoryCannotRetireAndManualRefreshIsRateLimited() =
        runBlocking {
            val discovery = discovery()
            result = { ModelCatalogResult.Listed(listOf("a"), partial = true) }
            discovery.refresh(true)
            assertEquals(false, discovery.current().modelMissing("unseen"))
            millis += 2999
            discovery.refresh(true)
            assertEquals(1, calls)
            millis++
            discovery.refresh(true)
            assertEquals(2, calls)
        }

    @Test fun partialRefreshPreservesBoundModelTaskButCompleteRemovalRetiresIt() =
        runBlocking {
            val chat = setOf(com.helix.provider.api.ModelPurpose.CHAT)
            result = { ModelCatalogResult.Listed(listOf("a", "b"), mapOf("a" to chat, "b" to chat)) }
            val discovery = discovery()
            discovery.refresh(true)
            millis += 4000
            result = { ModelCatalogResult.Listed(listOf("a"), mapOf("a" to chat), partial = true) }
            discovery.refresh(true)
            val partial = discovery().current()
            assertEquals(listOf("a"), partial.models)
            assertEquals(chat, partial.purposes["b"])
            assertEquals(null, builtInBindingIssue(true, partial, "b"))
            val exported = partial.discoveryResult() as ModelCatalogResult.Listed
            assertEquals(true, exported.partial)
            assertEquals(setOf("a"), exported.purposes.keys)
            millis += 4000
            result = { ModelCatalogResult.Listed(listOf("a"), mapOf("a" to chat)) }
            discovery.refresh(true)
            assertEquals(null, discovery.current().purposes["b"])
            assertEquals(
                com.helix.feature.conversation.presentation.ProviderBindingIssue.MODEL_UNAVAILABLE,
                builtInBindingIssue(true, discovery.current(), "b"),
            )
        }

    @Test fun partialDirectorySurvivesRestartAndRefreshesWithoutGrantingMissingModels() =
        runBlocking {
            result = { ModelCatalogResult.Listed(listOf("cloud"), partial = true) }
            val discovery = discovery()
            discovery.refresh(true)
            assertEquals(true, discovery().current().partial)
            assertEquals(listOf("cloud"), discovery.current().models)
            millis += BuiltInModelCatalog.FAILURE_TTL
            result = { ModelCatalogResult.Listed(listOf("cloud", "local")) }
            discovery.refresh(false)
            assertEquals(false, discovery().current().partial)
            assertEquals(listOf("cloud", "local"), discovery.current().models)
            val other = BuiltInModelCatalogStore(backing) { "other-account" }
            assertEquals(emptyList<String>(), other.read().models)
            assertEquals(false, other.read().partial)
        }

    @Test fun successfulRefreshReplacesOldTaskEvidenceIncludingUnknown() =
        runBlocking {
            val discovery = discovery()
            result =
                {
                    ModelCatalogResult.Listed(
                        listOf("alias"),
                        mapOf("alias" to setOf(com.helix.provider.api.ModelPurpose.EMBEDDING)),
                    )
                }
            discovery.refresh(true)
            millis += 4000
            result = { ModelCatalogResult.Listed(listOf("alias")) }
            discovery.refresh(true)
            assertEquals(null, discovery.current().purposes["alias"])
            millis += 4000
            result =
                {
                    ModelCatalogResult.Listed(
                        listOf("alias"),
                        mapOf("alias" to setOf(com.helix.provider.api.ModelPurpose.CHAT)),
                    )
                }
            discovery.refresh(true)
            assertEquals(setOf(com.helix.provider.api.ModelPurpose.CHAT), discovery.current().purposes["alias"])
        }

    @Test fun signedOutNeverFetchesOrReadsRetiredDirectory() =
        runBlocking {
            val signedOut = BuiltInModelCatalogStore(backing)
            signedOut.save(BuiltInModelCatalog(100, listOf("retired-model")))
            val discovery =
                BuiltInModelDiscovery(
                    signedOut,
                    object : Clock {
                        override fun now() = Instant.ofEpochMilli(millis)
                    },
                    { error("Signed-out discovery must not create a provider") },
                    {},
                )
            discovery.refresh(true)
            assertEquals(emptyList<String>(), discovery.current().models)
        }

    @Test fun directoryRefreshIsDynamicCachedAcrossRestartAndNeverInfers() =
        runBlocking {
            val discovery = discovery()
            discovery.refresh(false)
            assertEquals(listOf("new-model", BuiltInModel.MODEL_ID), discovery.current().models)
            repeat(3) { discovery.refresh(false) }
            discovery().refresh(false)
            assertEquals(1, calls)
            millis += BuiltInModelCatalog.SUCCESS_TTL
            result = { ModelCatalogResult.Listed(listOf("replacement")) }
            discovery.refresh(false)
            assertEquals(listOf("replacement"), discovery.current().models)
            assertEquals(2, calls)
        }

    @Test fun failureWithoutHistoryIsEmptyAndTransientFailureRetainsLastDirectory() =
        runBlocking {
            val discovery = discovery()
            result = { ModelCatalogResult.Failed(ModelErrorCode.AUTH, "not authorized", false) }
            discovery.refresh(false)
            assertEquals(emptyList<String>(), discovery.current().models)
            millis += BuiltInModelCatalog.FAILURE_TTL
            result = { ModelCatalogResult.Listed(listOf("model-a")) }
            discovery.refresh(false)
            millis += 3_000
            result = { ModelCatalogResult.Failed(ModelErrorCode.SERVER_ERROR, "unavailable", false) }
            discovery.refresh(true)
            assertEquals(listOf("model-a"), discovery().current().models)
            assertEquals(ModelErrorCode.SERVER_ERROR, store.read().failure)
            discovery.refresh(false)
            assertEquals(3, calls)
        }

    @Test fun malformedPaginationRetainsLastSuccessfulDirectoryAcrossRestart() =
        runBlocking {
            MockWebServer().use { server ->
                server.start()
                val wire = OkHttpWireClient(followRedirects = false)
                result = { ModelCatalogDiscovery.fetch(wire, server.url("/v1/models").toString(), emptyMap()) }
                val discovery = discovery()
                val initialBody = """{"data":[{"id":"A"},{"id":"B","context_length":8192}]}"""
                server.enqueue(MockResponse.Builder().body(initialBody).build())
                discovery.refresh(false)
                val previous = store.read()
                assertEquals(listOf("A", "B"), previous.models)
                millis += BuiltInModelCatalog.SUCCESS_TTL
                server.enqueue(MockResponse.Builder().body("""{"data":[{"id":"A"}],"has_more":{}}""").build())
                discovery.refresh(false)
                val retained = previous.copy(checkedAt = millis, failure = ModelErrorCode.PROTOCOL)
                assertEquals(retained, discovery().current())
            }
        }

    @Test fun successfulEmptyDirectoryRemovesStaleModelsAndSurvivesRestart() =
        runBlocking {
            val discovery = discovery()
            discovery.refresh(false)
            millis += BuiltInModelCatalog.SUCCESS_TTL
            result = { ModelCatalogResult.Listed(emptyList()) }
            discovery.refresh(false)
            assertEquals(emptyList<String>(), discovery().current().models)
            assertEquals(null, discovery.current().failure)
            discovery().refresh(false)
            assertEquals(2, calls)
        }

    @Test fun concurrentRefreshesCoalesceAndCancellationDoesNotPublishPartialState() =
        runBlocking {
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            result = {
                entered.complete(Unit)
                release.await()
                ModelCatalogResult.Listed(listOf("model-a"))
            }
            val discovery = discovery()
            val first = launch { discovery.refresh(true) }
            entered.await()
            val second = launch { discovery.refresh(true) }
            release.complete(Unit)
            first.join()
            second.join()
            assertEquals(1, calls)
            val before = store.read()
            millis += 3_000
            val waiting = CompletableDeferred<Unit>()
            result = {
                waiting.complete(Unit)
                CompletableDeferred<ModelCatalogResult>().await()
            }
            val cancelled = launch { discovery.refresh(true) }
            waiting.await()
            cancelled.cancelAndJoin()
            assertEquals(before, store.read())
        }
}

class BuiltInAccountCatalogIdentityTest {
    @org.junit.Test
    fun accountChangeAndLatePublicationCannotReusePreviousDirectory() {
        var identity = "first-account-session"
        val store =
            BuiltInModelCatalogStore(
                com.hilex.app.internal
                    .InMemoryLineStore(),
            ) { identity }
        val first = store.identity()
        store.save(BuiltInModelCatalog(100, listOf("first-account-model")))
        org.junit.Assert.assertEquals(listOf("first-account-model"), store.read().models)
        identity = "signed-out"
        org.junit.Assert.assertTrue(store.read().models.isEmpty())
        org.junit.Assert.assertFalse(store.accountAvailable())
        identity = "second-account-session"
        org.junit.Assert.assertTrue(store.read().models.isEmpty())
        store.save(BuiltInModelCatalog(200, listOf("late-first-account-model")), first)
        org.junit.Assert.assertTrue(store.read().models.isEmpty())
    }
}
