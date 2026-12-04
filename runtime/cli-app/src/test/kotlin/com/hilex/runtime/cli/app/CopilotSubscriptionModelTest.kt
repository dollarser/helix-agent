package com.hilex.runtime.cli.app

import com.hilex.core.model.ModelErrorCode
import com.hilex.core.model.ModelEvent
import com.hilex.core.model.ModelMessage
import com.hilex.core.model.ModelRequest
import com.hilex.core.model.ModelRole
import com.hilex.runtime.cli.client.CliModelCatalog
import com.hilex.runtime.cli.client.CliModelInfo
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CopilotSubscriptionModelTest {
    private val request = ModelRequest("auto", listOf(ModelMessage(ModelRole.USER, "hello")), maxOutputTokens = 8)

    private fun vault() =
        CliSubscriptionCredentialVault(
            object : CliSecretStore {
                val data = mutableMapOf<String, String>()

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
            },
        )

    private fun session(expiry: Long = Long.MAX_VALUE) =
        CliSubscriptionSession("copilot-fixture", "github-fixture", null, expiry)

    @Test fun bodyPreservesOutputBudget() {
        val body = Json.parseToJsonElement(CopilotSubscriptionModel.encodeRequest(request)).jsonObject
        assertEquals(8, body.getValue("max_completion_tokens").jsonPrimitive.int)
        assertFalse(body.containsKey("max_tokens"))
        assertTrue(body.getValue("stream").jsonPrimitive.boolean)
        assertFalse(body.containsKey("tools"))
    }

    @Test fun refreshBeforePostUsesOnlyCopilotAccessToken() {
        val vault = vault().also { it.save(CliSubscriptionProvider.COPILOT, session(1)) }
        var refreshed = false
        val client =
            OkHttpClient
                .Builder()
                .addInterceptor { chain ->
                    assertTrue(refreshed)
                    assertEquals(CopilotSubscriptionModel.URL, chain.request().url.toString())
                    assertEquals("Bearer copilot-fixture", chain.request().header("Authorization"))
                    Response
                        .Builder()
                        .request(chain.request())
                        .code(200)
                        .message("OK")
                        .protocol(Protocol.HTTP_1_1)
                        .body(
                            (
                                "data: {\"choices\":[{\"index\":0,\"delta\":{\"content\":\"HELIX_OK\"},\"fini" +
                                    "sh_reason\":null}]}\n\ndata: {\"choices\":[{\"index\":0,\"delta\":{},\"fini" +
                                    "sh_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n"
                            ).toResponseBody(),
                        ).build()
                }.build()
        CopilotSubscriptionModel(vault, {
            refreshed = true
            vault.save(CliSubscriptionProvider.COPILOT, session())
        }, client).use {
            assertTrue(it.run(request).events.last() is ModelEvent.Completed)
        }
    }

    private fun catalogClient(reply: (okhttp3.Request) -> Pair<Int, String>): OkHttpClient =
        OkHttpClient
            .Builder()
            .addInterceptor { chain ->
                val request = chain.request()
                val (status, body) = reply(request)
                Response
                    .Builder()
                    .request(request)
                    .code(status)
                    .message("fixture")
                    .protocol(Protocol.HTTP_1_1)
                    .body(body.toResponseBody())
                    .build()
            }.build()

    @Test fun catalogRefreshesPrivatelyAndListsCompatibleModels() {
        val vault = vault().also { it.save(CliSubscriptionProvider.COPILOT, session(1)) }
        val limits = """{"max_context_window_tokens":8192}"""
        val flags = """"capabilities":{"type":"chat","limits":$limits},"model_picker_enabled":true"""
        val client =
            catalogClient { request ->
                assertEquals("GET", request.method)
                assertEquals("Helix", request.header("User-Agent"))
                for (header in listOf("Editor-Version", "Editor-Plugin-Version", "Copilot-Integration-Id")) {
                    assertFalse(header in request.headers.names())
                }
                when (request.url.toString()) {
                    CopilotDeviceProtocol.COPILOT_TOKEN_URL -> {
                        assertEquals("Bearer github-fixture", request.header("Authorization"))
                        200 to
                            """{"token":"renewed","expires_at":4000000000,"endpoints":{"api":"https://x.invalid"}}"""
                    }

                    "https://api.githubcopilot.com/models" -> {
                        assertEquals("Bearer renewed", request.header("Authorization"))
                        assertEquals("2026-08-01", request.header("X-GitHub-Api-Version"))
                        200 to """{"data":[
                        {"id":"chat",$flags},
                        {"id":"restricted",$flags,"billing":{"restricted_to":["enterprise"]}},
                        {"id":"disabled",$flags,"policy":{"state":"disabled"}},
                        {"id":"responses",$flags,"supported_endpoints":["/responses"]},
                        {"id":"hidden","capabilities":{"type":"chat"},"model_picker_enabled":false},
                        {"id":"embedding","capabilities":{"type":"embeddings"}}]}"""
                    }

                    else -> {
                        error("Unexpected host or path")
                    }
                }
            }
        CopilotModelCatalog(vault, client).use {
            assertEquals(CliModelCatalog.Listed(listOf(CliModelInfo("chat", false, null, 8192))), it.fetch())
        }
    }

    @Test fun catalogDistinguishesEmptyMalformedAndHttpFailures() {
        val vault = vault().also { it.save(CliSubscriptionProvider.COPILOT, session()) }

        fun result(
            status: Int,
            body: String,
        ) = CopilotModelCatalog(vault, catalogClient { status to body }).use { it.fetch() }
        assertEquals(CliModelCatalog.Listed(emptyList()), result(200, "{\"data\":[]}"))
        val protocolError = CliModelCatalog.Failed(ModelErrorCode.PROTOCOL, false)
        assertEquals(protocolError, result(200, "{}"))
        assertEquals(protocolError, result(200, """{"data":[{"id":"x"}]}"""))
        assertEquals(CliModelCatalog.Failed(ModelErrorCode.HTTP_ERROR, false), result(302, ""))
        assertEquals(CliModelCatalog.Failed(ModelErrorCode.AUTH, false), result(403, ""))
        assertEquals(CliModelCatalog.Failed(ModelErrorCode.RATE_LIMITED, true), result(429, ""))
        assertEquals(CliModelCatalog.Failed(ModelErrorCode.SERVER_ERROR, true), result(503, ""))
    }

    @Test fun catalogRefreshRejectionReturnsFailureWithoutRetry() {
        val vault = vault().also { it.save(CliSubscriptionProvider.COPILOT, session(1)) }
        var requests = 0
        val client =
            catalogClient { request ->
                requests++
                assertEquals(CopilotDeviceProtocol.COPILOT_TOKEN_URL, request.url.toString())
                assertEquals("Helix", request.header("User-Agent"))
                403 to "client rejected"
            }
        CopilotModelCatalog(vault, client).use {
            assertEquals(CliModelCatalog.Failed(ModelErrorCode.AUTH, false), it.fetch())
        }
        assertEquals(1, requests)
    }

    @Test fun catalogRejectsAccountReplacementAndMissingLogin() {
        val vault = vault()
        val client =
            catalogClient {
                vault.save(CliSubscriptionProvider.COPILOT, session())
                200 to """{"data":[]}"""
            }
        val authError = CliModelCatalog.Failed(ModelErrorCode.AUTH, false)
        CopilotModelCatalog(vault, client).use {
            assertEquals(authError, it.fetch())
            vault.save(CliSubscriptionProvider.COPILOT, session())
            assertEquals(authError, it.fetch())
        }
    }

    @Test(expected = java.util.concurrent.CancellationException::class)
    fun cancellationWhileReadingCatalogPropagates() {
        val vault = vault().also { it.save(CliSubscriptionProvider.COPILOT, session()) }
        lateinit var catalog: CopilotModelCatalog
        catalog =
            CopilotModelCatalog(
                vault,
                catalogClient {
                    catalog.close()
                    throw java.io.IOException("cancelled fixture")
                },
            )
        catalog.use { it.fetch() }
    }

    @Test fun missingCredentialDoesNotBorrowAnotherPlatform() {
        val vault = vault().also { it.save(CliSubscriptionProvider.CODEX, session()) }
        CopilotSubscriptionModel(vault, {
            error("must not refresh")
        }, OkHttpClient.Builder().addInterceptor { error("must not send") }.build()).use {
            assertEquals(ModelErrorCode.AUTH, (it.run(request).events.single() as ModelEvent.Error).code)
        }
    }

    @Test fun authQuotaAndTruncatedStreamsNeverSucceedOrReplay() {
        for (status in listOf(401, 403, 429, 200)) {
            var calls = 0
            val client =
                OkHttpClient
                    .Builder()
                    .addInterceptor { chain ->
                        calls++
                        Response
                            .Builder()
                            .request(chain.request())
                            .code(status)
                            .message("response")
                            .protocol(Protocol.HTTP_1_1)
                            .body("private incomplete response".toResponseBody())
                            .build()
                    }.build()
            CopilotSubscriptionModel(
                vault().also { it.save(CliSubscriptionProvider.COPILOT, session()) },
                {},
                client,
            ).use {
                val events = it.run(request).events
                assertTrue(events.last() is ModelEvent.Error)
                assertFalse(events.any { event -> event is ModelEvent.Completed })
            }
            assertEquals(1, calls)
        }
    }
}
