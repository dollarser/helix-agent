package com.hilex.runtime.cli.app

import com.hilex.core.model.ModelEvent
import com.hilex.core.model.ModelMessage
import com.hilex.core.model.ModelRequest
import com.hilex.core.model.ModelRole
import com.hilex.core.model.ModelToolSchema
import com.hilex.core.model.ToolName
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Base64

class AntigravityProtocolTest {
    private val client = AntigravityClientConfig("fixture-client", "fixture-parameter")

    @Test fun missingClientCannotStartAuthorization() {
        for (config in listOf(AntigravityClientConfig("", ""), AntigravityClientConfig("id", ""))) {
            assertThrows(AntigravityClientNotConfigured::class.java) {
                AntigravityOAuthProtocol.attempt(51121, client = config)
            }
        }
        assertFalse(client.toString().contains("fixture-parameter"))
    }

    @Test fun loginUsesDistinctStatePkceAndLoopbackRedirect() {
        val attempt = AntigravityOAuthProtocol.attempt(51121, client = client)
        val url = attempt.authorizeUrl.toHttpUrl()
        assertEquals("accounts.google.com", url.host)
        assertEquals("fixture-client", url.queryParameter("client_id"))
        assertEquals("http://127.0.0.1:51121/oauth-callback", url.queryParameter("redirect_uri"))
        assertEquals("S256", url.queryParameter("code_challenge_method"))
        val expected =
            Base64.getUrlEncoder().withoutPadding().encodeToString(
                MessageDigest.getInstance("SHA-256").digest(attempt.verifier.toByteArray(Charsets.US_ASCII)),
            )
        assertEquals(expected, url.queryParameter("code_challenge"))
        assertNotEquals(attempt.state, AntigravityOAuthProtocol.attempt(51121, client = client).state)
    }

    @Test fun callbackRejectsMissingWrongOrDuplicateStateAndCode() {
        assertEquals(
            CodexCallbackResult.Code("value"),
            AntigravityOAuthProtocol.callback("/oauth-callback?state=expected&code=value", "expected"),
        )
        listOf(
            "/oauth-callback?state=wrong&code=value",
            "/other?state=expected&code=value",
            "/oauth-callback?state=expected&state=expected&code=value",
        ).forEach {
            assertEquals(CodexCallbackResult.Ignored, AntigravityOAuthProtocol.callback(it, "expected"))
        }
        assertTrue(
            AntigravityOAuthProtocol.callback(
                "/oauth-callback?state=expected&code=a&code=b",
                "expected",
            ) is CodexCallbackResult.Rejected,
        )
    }

    @Test fun refreshPreservesProjectAndRequiresAnExpiry() {
        val old = CliSubscriptionSession("old", "refresh", null, 1000, "project")
        val next = AntigravityOAuthProtocol.session(json("""{"access_token":"new","expires_in":60}"""), 100, old)
        assertEquals("project", next.accountId)
        assertEquals("refresh", next.refreshToken)
        assertEquals(60100L, next.expiresAtEpochMillis)
        assertThrows(IllegalArgumentException::class.java) {
            AntigravityOAuthProtocol.session(json("""{"access_token":"new"}"""), 100, old)
        }
    }

    @Test fun projectDiscoveryDoesNotGuessOrEnrollAnIneligibleAccount() {
        assertEquals("p", AntigravityOAuthProtocol.project(json("""{"cloudaicompanionProject":"p"}""")))
        assertEquals("p", AntigravityOAuthProtocol.project(json("""{"cloudaicompanionProject":{"id":"p"}}""")))
        assertThrows(AntigravityOnboardingRequired::class.java) { AntigravityOAuthProtocol.project(json("{}")) }
    }

    @Test fun catalogUnknownCapabilitiesAndLimitsStayUnknown() {
        val result =
            AntigravitySubscriptionModel.decodeCatalog(
                json("""{"models":{"a":{},"b":{"inputTokenLimit":8192}}}"""),
            )
        assertNull(result.models.first().contextWindow)
        assertNull(result.models.first().vision)
        assertEquals(8192L, result.models.last().contextWindow)
    }

    @Test fun catalogOrdersSelectableModelsAndReadsDeclaredContext() {
        val catalog =
            AntigravitySubscriptionModel.decodeCatalog(
                json(
                    """{"models":{"unranked":{},"disabled":{"disabled":true},"tab_x":{},"chat_x":{},
                        "variant-high":{"maxTokens":50000,"maxOutputTokens":4096,"supportsImages":false}},
                        "agentModelSorts":[{"groups":[{"modelIds":
                        ["missing","disabled","variant-high","variant-high"]}]}]}""",
                ),
            )
        assertEquals(listOf("variant-high", "unranked"), catalog.models.map { it.id })
        assertEquals(50000L, catalog.models.first().contextWindow)
        assertEquals(false, catalog.models.first().vision)
        assertNull(catalog.models.first().reasoningEfforts)
    }

    @Test fun emptyAndUnavailableCatalogsAreDistinctFromMalformedCatalogs() {
        for (payload in listOf("""{"models":{}}""", """{"models":{"a":{"disabled":true}}}""")) {
            assertTrue(AntigravitySubscriptionModel.decodeCatalog(json(payload)).models.isEmpty())
        }
        for (payload in listOf("{}", """{"models":[]}""", """{"models":{"a":null}}""")) {
            assertThrows(
                IllegalArgumentException::class.java,
            ) { AntigravitySubscriptionModel.decodeCatalog(json(payload)) }
        }
    }

    @Test fun unknownFinishOrTruncationNeverPublishesToolCalls() {
        val parts = """[{"functionCall":{"name":"unexpected","args":{}}}]"""
        listOf("MAX_TOKENS", "UNKNOWN").forEach { reason ->
            val result = AntigravityResponse.decode(response(parts, reason), emptyMap())
            assertFalse(result.events.any { it is ModelEvent.ToolCallStarted })
            val terminal = result.events.last()
            assertTrue(terminal is ModelEvent.Error || terminal is ModelEvent.Completed)
        }
    }

    @Test fun modelSelectsSchemaFieldAndPreservesNestedBusinessKeys() {
        val schema =
            """{"type":"object","required":["rows"],"properties":{"rows":{"type":"array","items":{"type":"object",
                "properties":{"pattern":{"type":"string"},"additionalProperties":{"type":"boolean"}},
                "required":["pattern"],"additionalProperties":false}}}}"""
        val legacy =
            """{"type":"object","required":["rows"],"properties":{"rows":{"type":"array","items":{"type":"object",
                "properties":{"pattern":{"type":"string"},"additionalProperties":{"type":"boolean"}},
                "required":["pattern"]}}}}"""
        val tool = ModelToolSchema(ToolName("sample"), "sample", schema)
        for ((model, field, expected) in listOf(
            Triple("gemini-pro", "parametersJsonSchema", schema),
            Triple("claude-sonnet", "parameters", legacy),
            Triple("gpt-oss-120b", "parameters", legacy),
        )) {
            val request = ModelRequest(model, listOf(ModelMessage(ModelRole.USER, "sample")), tools = listOf(tool))
            val body =
                AntigravityRequest(
                    request,
                    emptyList(),
                ) { null }.encode("fixture").getValue("request").jsonObject
            val group =
                body
                    .getValue("tools")
                    .jsonArray
                    .single()
                    .jsonObject
            val declaration =
                group
                    .getValue("functionDeclarations")
                    .jsonArray
                    .single()
                    .jsonObject
            assertEquals(model, setOf("name", "description", field), declaration.keys)
            assertEquals(model, json(expected), declaration[field])
        }
    }

    @Test fun unofferedToolNamesAndMalformedArgumentsAreRejected() {
        listOf(
            """[{"functionCall":{"name":"unknown","args":{}}}]""",
            """[{"functionCall":{"name":"allowed","args":[]}}]""",
        ).forEach { parts ->
            val decoded = AntigravityResponse.decode(response(parts), mapOf("allowed" to "files_read"))
            assertTrue(decoded.events.last() is ModelEvent.Error)
            assertFalse(decoded.events.any { it is ModelEvent.ToolCallStarted })
        }
    }

    @Test fun signedPartsSurviveReopenButCannotCrossAccountsOrModels() {
        val root = Files.createTempDirectory("antigravity-replay").toFile()
        try {
            val wireName = AntigravityRequest.wireName("files_read")
            val parts = """[{"thoughtSignature":"opaque","functionCall":{"name":"$wireName","args":{}}}]"""
            val decoded = AntigravityResponse.decode(response(parts), mapOf(wireName to "files_read"))
            val message = requireNotNull(decoded.assistant)
            val original = requireNotNull(decoded.originalParts)
            AntigravityReplayStore(root).save("model-a", "login-a", message, original)
            val reopened = AntigravityReplayStore(root)
            assertEquals(original, reopened.read("model-a", "login-a", message))
            assertThrows(IllegalArgumentException::class.java) { reopened.read("model-b", "login-a", message) }
            assertThrows(IllegalArgumentException::class.java) { reopened.read("model-a", "login-b", message) }
            assertFalse(original.toString().contains("skip_thought_signature_validator"))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun presentationStrippingDoesNotBreakReplayButIdentityChangesAreRejected() {
        val root = Files.createTempDirectory("antigravity-presentation").toFile()
        try {
            val name = AntigravityRequest.wireName("bash")
            val parts =
                """[{"thoughtSignature":"opaque","functionCall":{"name":"$name","args":
                    {"script":"pwd","description":"Check location"}}}]"""
            val decoded = AntigravityResponse.decode(response(parts), mapOf(name to "bash"))
            val original = requireNotNull(decoded.assistant)
            AntigravityReplayStore(root).save("model", "account", original, requireNotNull(decoded.originalParts))
            val stripped =
                original.copy(
                    toolCalls =
                        original.toolCalls.map {
                            it.copy(argumentsJson = """{"script":"pwd"}""")
                        },
                )
            val reopened = AntigravityReplayStore(root)
            val replayed = requireNotNull(reopened.read("model", "account", stripped))
            assertFalse(replayed.toString().contains("Check location"))
            assertEquals(
                "opaque",
                replayed
                    .single()
                    .jsonObject
                    .getValue("thoughtSignature")
                    .jsonPrimitive.content,
            )
            val changed =
                stripped.copy(
                    toolCalls =
                        stripped.toolCalls.map {
                            it.copy(
                                name =
                                    com.hilex.core.model
                                        .ToolName("read"),
                            )
                        },
                )
            assertThrows(IllegalArgumentException::class.java) { reopened.read("model", "account", changed) }
            assertThrows(IllegalArgumentException::class.java) { reopened.read("model", "other", stripped) }
            assertThrows(IllegalArgumentException::class.java) { reopened.read("other", "account", stripped) }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun replayPreservesRemoteBusinessFields() {
        val root = Files.createTempDirectory("antigravity-remote").toFile()
        try {
            val name = AntigravityRequest.wireName("mcp_fixture_read")
            val args = """{"description":3,"__helix_intent":"business"}"""
            val parts = """[{"thoughtSignature":"opaque","functionCall":{"name":"$name","args":$args}}]"""
            val decoded = AntigravityResponse.decode(response(parts), mapOf(name to "mcp_fixture_read"))
            val original = requireNotNull(decoded.assistant)
            val store = AntigravityReplayStore(root)
            store.save("model", "account", original, requireNotNull(decoded.originalParts))
            val replay = requireNotNull(store.read("model", "account", original))
            assertEquals(
                Json.parseToJsonElement(args),
                replay
                    .single()
                    .jsonObject
                    .getValue("functionCall")
                    .jsonObject["args"],
            )
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun replayUsesHarnessBoundWorkspaceArgumentsAfterReopen() {
        val root = Files.createTempDirectory("antigravity-bound-path").toFile()
        try {
            val name = AntigravityRequest.wireName("read")
            val parts = """[{"thoughtSignature":"opaque","functionCall":{"name":"$name","args":{"path":"."}}}]"""
            val decoded = AntigravityResponse.decode(response(parts), mapOf(name to "read"))
            val original = requireNotNull(decoded.assistant)
            AntigravityReplayStore(root).save("model", "account", original, requireNotNull(decoded.originalParts))
            val canonical =
                original.copy(
                    toolCalls =
                        original.toolCalls.map {
                            it.copy(argumentsJson = """{"path":"scope:workspace:notes"}""")
                        },
                )
            val replay = requireNotNull(AntigravityReplayStore(root).read("model", "account", canonical))
            val function =
                replay
                    .single()
                    .jsonObject
                    .getValue("functionCall")
                    .jsonObject
            assertEquals(Json.parseToJsonElement(canonical.toolCalls.single().argumentsJson), function["args"])
            assertEquals(
                "opaque",
                replay
                    .single()
                    .jsonObject
                    .getValue("thoughtSignature")
                    .jsonPrimitive.content,
            )
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun oldConversationReplaySurvivesMoreThan128NewRecordsAndReopen() {
        val root = Files.createTempDirectory("antigravity-retention").toFile()
        try {
            val name = AntigravityRequest.wireName("read")
            val parts = """[{"thoughtSignature":"opaque","functionCall":{"name":"$name","args":{"path":"."}}}]"""
            val decoded = AntigravityResponse.decode(response(parts), mapOf(name to "read"))
            val original = requireNotNull(decoded.assistant)
            val store = AntigravityReplayStore(root)
            val messages =
                (0..128).map { index ->
                    original.copy(
                        toolCalls =
                            original.toolCalls.map {
                                it.copy(
                                    id =
                                        com.hilex.core.model
                                            .ToolCallId("agy_retention_$index"),
                                )
                            },
                    )
                }
            messages.forEach { store.save("model", "account", it, requireNotNull(decoded.originalParts)) }
            val reopened = AntigravityReplayStore(root)
            messages.forEach { assertNotEquals(null, reopened.read("model", "account", it)) }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun toolResultsUseAnObjectEnvelopeAndPreserveExactName() {
        val call =
            com.hilex.core.model.AssistantToolCall(
                com.hilex.core.model
                    .ToolCallId("call-1"),
                com.hilex.core.model
                    .ToolName("files_read"),
                "{}",
            )
        val request =
            ModelRequest(
                "model",
                listOf(
                    ModelMessage(ModelRole.USER, "Read"),
                    ModelMessage(ModelRole.ASSISTANT, "", toolCalls = listOf(call)),
                    ModelMessage(ModelRole.TOOL, "[1,2]", toolCallId = call.id, toolName = call.name),
                ),
            )
        val encoded = AntigravityRequest(request, emptyList()) { null }.encode("project")
        val part =
            encoded
                .getValue("request")
                .jsonObject
                .getValue("contents")
                .jsonArray
                .last()
                .jsonObject
                .getValue("parts")
                .jsonArray
                .single()
                .jsonObject
                .getValue("functionResponse")
                .jsonObject
        assertEquals("files_read", part.getValue("name").jsonPrimitive.content)
        assertEquals(
            "[1,2]",
            part
                .getValue("response")
                .jsonObject
                .getValue("output")
                .toString(),
        )
    }

    private fun response(
        parts: String,
        finish: String = "STOP",
    ): JsonObject =
        json(
            """{"response":{"candidates":[{"content":{"parts":$parts},"finishReason":"$finish"}]}}""",
        )

    private fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject
}
