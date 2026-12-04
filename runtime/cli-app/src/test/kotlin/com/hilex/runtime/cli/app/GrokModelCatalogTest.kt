package com.hilex.runtime.cli.app

import com.hilex.core.model.ModelErrorCode
import com.hilex.runtime.cli.client.CliModelCatalog
import com.hilex.runtime.cli.client.CliModelInfo
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.util.concurrent.CancellationException

class GrokModelCatalogTest {
    private val provider = CliSubscriptionProvider.GROK
    private val session = CliSubscriptionSession("fixture", "refresh", null, Long.MAX_VALUE)
    private val vault = CliSubscriptionCredentialVault(MemoryStore()).also { it.save(provider, session) }
    private val protocolFailure = CliModelCatalog.Failed(ModelErrorCode.PROTOCOL, false)
    private val authFailure = CliModelCatalog.Failed(ModelErrorCode.AUTH, false)

    @Test fun fetchUsesOnlySignedModelsEndpointAndAdvertisedMetadata() {
        val body = """{"data":[
            {"id":"grok-a","api_backend":"responses","context_window":16000,"context_windows":[16000,8000],
             "reasoning_efforts":[{"value":"low"},{"value":"high"}]},
            {"id":"grok-b"},{"id":"other","api_backend":"chat"}]}
        """
        var calls = 0
        val result =
            fetch(body) { request ->
                calls++
                assertEquals("GET", request.method)
                assertEquals("https://cli-chat-proxy.grok.com/v1/models", request.url.toString())
                assertEquals("Bearer fixture", request.header("Authorization"))
                assertEquals("xai-grok-cli", request.header("X-XAI-Token-Auth"))
                GrokSubscriptionModel.HEADERS.forEach { (key, value) -> assertEquals(value, request.header(key)) }
            }
        assertEquals(1, calls)
        assertEquals(
            CliModelCatalog.Listed(
                listOf(
                    CliModelInfo("grok-a", false, listOf("low", "high"), 16000L),
                    CliModelInfo("grok-b", false, null, null),
                ),
            ),
            result,
        )
    }

    @Test fun emptyOrUnsupportedRowsProduceAnEmptyCatalog() {
        for (body in listOf("""{"data":[]}""", """{"data":[{"id":"chat-only","api_backend":"chat"}]}""")) {
            assertEquals(CliModelCatalog.Listed(emptyList()), fetch(body))
        }
    }

    @Test fun malformedOrOversizedCatalogFailsAsAWhole() {
        val bodies =
            listOf(
                "{",
                "{}",
                """{"data":{}}""",
                """{"data":[{}]}""",
                """{"data":[{"id":7}]}""",
                """{"data":[{"id":"a"},{"id":"a"}]}""",
                """{"data":[{"id":"a","context_window":0}]}""",
                """{"data":[{"id":"a","reasoning_efforts":["high"]}]}""",
                """{"data":[]}""" + " ".repeat(CodexSubscriptionSmoke.MAX_CATALOG_BYTES.toInt()),
            )
        bodies.forEach { assertEquals(protocolFailure, fetch(it)) }
    }

    @Test fun expiredCredentialIsRenewedBeforeListing() {
        vault.save(provider, session.copy(expiresAtEpochMillis = 1))
        val result =
            fetch(refresh = { vault.renew(provider, vault.snapshot(provider), session.copy(accessToken = "fresh")) }) {
                assertEquals("Bearer fresh", it.header("Authorization"))
            }
        assertEquals(CliModelCatalog.Listed(emptyList()), result)
    }

    @Test fun missingOrRejectedCredentialsNeverSendCatalogRequest() {
        vault.logout(provider)
        assertEquals(authFailure, fetch(onRequest = ::unexpectedRequest))
        vault.save(provider, session.copy(expiresAtEpochMillis = 1))
        assertEquals(
            authFailure,
            fetch(
                refresh = { throw GrokOAuthEndpointException(400, "invalid_grant") },
                onRequest = ::unexpectedRequest,
            ),
        )
    }

    @Test fun accountSwitchDuringRefreshOrRequestDiscardsResult() {
        vault.save(provider, session.copy(expiresAtEpochMillis = 1))
        assertEquals(
            authFailure,
            fetch(refresh = { vault.save(provider, session) }) { throw AssertionError("wrong account") },
        )
        assertEquals(authFailure, fetch { vault.save(provider, session) })
        assertEquals(authFailure, fetch { vault.logout(provider) })
    }

    @Test fun rejectedHttpResponsesReturnBoundedErrors() {
        val failures =
            mapOf(
                302 to CliModelCatalog.Failed(ModelErrorCode.HTTP_ERROR, false),
                401 to authFailure,
                403 to authFailure,
                429 to CliModelCatalog.Failed(ModelErrorCode.RATE_LIMITED, true),
                503 to CliModelCatalog.Failed(ModelErrorCode.SERVER_ERROR, true),
            )
        failures.forEach { (status, expected) ->
            assertEquals(expected, fetch(body = "private message", status = status))
        }
    }

    @Test fun closedCatalogRemainsCancelled() {
        val catalog =
            GrokModelCatalog(vault, {
            }, OkHttpClient.Builder().addInterceptor { throw AssertionError("unexpected request") }.build())
        catalog.close()
        assertThrows(CancellationException::class.java) { catalog.fetch() }
    }

    private fun unexpectedRequest(request: Request): Unit = throw AssertionError("Unexpected ${request.method}")

    private fun fetch(
        body: String = """{"data":[]}""",
        status: Int = 200,
        refresh: () -> Unit = { throw AssertionError("unexpected refresh") },
        onRequest: (Request) -> Unit = {},
    ): CliModelCatalog {
        val client =
            OkHttpClient
                .Builder()
                .addInterceptor { chain ->
                    val request = chain.request()
                    onRequest(request)
                    Response
                        .Builder()
                        .request(request)
                        .protocol(Protocol.HTTP_1_1)
                        .code(status)
                        .message("fixture")
                        .body(body.toResponseBody())
                        .build()
                }.build()
        return GrokModelCatalog(vault, refresh, client).use { it.fetch() }
    }

    private class MemoryStore : CliSecretStore {
        private val data = mutableMapOf<String, String>()

        override fun put(
            name: String,
            value: String,
        ) {
            data[name] = value
        }

        override fun get(name: String) = data.getValue(name)

        override fun delete(name: String) {
            data.remove(name)
        }

        override fun contains(name: String) = name in data
    }
}
