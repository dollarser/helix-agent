package com.hilex.provider.api

import com.hilex.core.model.ModelErrorCode
import com.hilex.provider.api.wire.WireBody
import com.hilex.provider.api.wire.WireClient
import com.hilex.provider.api.wire.WireRequest
import com.hilex.provider.api.wire.WireResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ModelPurposeTest {
    @Test fun partialDirectoryHeaderSurvivesSuccessfulDiscoveryAndPages() =
        runBlocking {
            val wire =
                FixtureWire(mapOf("x-model-catalog-partial" to listOf("local_unavailable"))) { url ->
                    if ("after_id=" in url) {
                        """{"data":[],"has_more":false}"""
                    } else {
                        """{"data":[{"id":"cloud"}],"has_more":true,"last_id":"cloud"}"""
                    }
                }
            val result =
                ModelCatalogDiscovery.fetch(wire, "https://api.hilex.me/v1/models", emptyMap())
                    as ModelCatalogResult.Listed
            assertTrue(result.partial)
            assertEquals(listOf("cloud"), result.models)
            assertEquals(2, wire.closed)
            val complete =
                ModelCatalogDiscovery.fetch(
                    FixtureWire { """{"data":[]}""" },
                    "https://api.hilex.me/v1/models",
                    emptyMap(),
                ) as ModelCatalogResult.Listed
            assertFalse(complete.partial)
        }

    private fun parse(fields: String) = ModelPurposes.parse(Json.parseToJsonElement(fields).jsonObject)

    @Test fun architectureModalitiesOverrideOlderDeclarationsAndStrictCatalogNeedsTheField() =
        runBlocking {
            val body = """{"data":[
            {"id":"chat-alias","architecture":{"output_modalities":["text","embeddings"]}},
            {"id":"vector","capabilities":["chat"],"architecture":{"output_modalities":["embeddings"]}},
            {"id":"old-chat","capabilities":["chat"]},
            {"id":"image","architecture":{"output_modalities":["image"]}}
        ]}"""
            val result =
                ModelCatalogDiscovery.fetch(
                    FixtureWire { body },
                    "https://custom.test/v1/models?output_modalities=all",
                    emptyMap(),
                    outputModalitiesOnly = true,
                ) as ModelCatalogResult.Listed
            assertEquals(setOf(ModelPurpose.CHAT, ModelPurpose.EMBEDDING), result.purposes["chat-alias"])
            assertEquals(setOf(ModelPurpose.EMBEDDING), result.purposes["vector"])
            assertEquals(null, result.purposes["old-chat"])
            assertEquals(setOf(ModelPurpose.IMAGE), result.purposes["image"])
            val wire =
                FixtureWire { url ->
                    if ("after_id=" in url) {
                        """{"data":[],"has_more":false}"""
                    } else {
                        """{"data":[],"has_more":true,"last_id":"next"}"""
                    }
                }
            ModelCatalogDiscovery.fetch(wire, "https://custom.test/v1/models?output_modalities=all", emptyMap(), true)
            assertEquals("https://custom.test/v1/models?output_modalities=all&after_id=next", wire.urls.last())
        }

    @Test fun officialKeyDirectoryRequestsAllModalitiesButThirdPartyUrlsStayUntouched() =
        runBlocking {
            val wire = FixtureWire { """{"data":[]}""" }
            for (url in listOf("https://api.hilex.me/v1/models", "https://custom.test/v1/models")) {
                ModelCatalogDiscovery.fetch(wire, url, emptyMap())
            }
            assertEquals(
                listOf("https://api.hilex.me/v1/models?output_modalities=all", "https://custom.test/v1/models"),
                wire.urls,
            )
        }

    @Test fun standardDirectoryAndOpaqueAliasesRemainUnknown() {
        assertEquals(
            emptySet<ModelPurpose>(),
            parse("""{"id":"embedding-looking-name","object":"model","owned_by":"x"}"""),
        )
        assertEquals(
            emptySet<ModelPurpose>(),
            parse("""{"id":"chat-alias","type":"text","capabilities":{"vision":true,"tool_calls":true}}"""),
        )
    }

    @Test fun explicitTasksAndMultipleCapabilitiesBeatNames() {
        assertEquals(setOf(ModelPurpose.EMBEDDING), parse("""{"id":"chat-great","sub_type":"embedding"}"""))
        assertEquals(
            setOf(ModelPurpose.CHAT, ModelPurpose.EMBEDDING),
            parse("""{"capabilities":["chat","embeddings"]}"""),
        )
        assertEquals(setOf(ModelPurpose.OTHER), parse("""{"capabilities":{"chat":false},"task":"chat"}"""))
        assertEquals(setOf(ModelPurpose.RERANK), parse("""{"endpoints":["rerank"]}"""))
        assertEquals(
            setOf(ModelPurpose.IMAGE, ModelPurpose.TRANSCRIPTION),
            parse("""{"tasks":["text-to-image","speech-to-text"]}"""),
        )
        assertEquals(
            setOf(ModelPurpose.CHAT),
            parse("""{"capabilities":{"messages":{"supported":true},"embeddings":false}}"""),
        )
    }

    @Test fun generationMethodsAreTasksNotOptionalChatFeatures() {
        assertEquals(
            setOf(ModelPurpose.CHAT),
            parse("""{"supportedGenerationMethods":["generateContent","countTokens"]}"""),
        )
        assertEquals(
            setOf(ModelPurpose.EMBEDDING),
            parse("""{"supportedGenerationMethods":["embedContent","batchEmbedContents"]}"""),
        )
    }

    @Test fun perModelEndpointPathsDeclareTasksWithoutContactingThoseUrls() {
        assertEquals(
            setOf(ModelPurpose.CHAT, ModelPurpose.EMBEDDING),
            parse("""{"endpoints":["https://inference.example/v1/chat/completions?x=1","/v1/embeddings/"]}"""),
        )
        assertEquals(setOf(ModelPurpose.CHAT), parse("""{"endpoints":["/v1/messages"]}"""))
        assertEquals(setOf(ModelPurpose.AUDIO), parse("""{"endpoints":["/v1/audio/speech"]}"""))
        assertEquals(emptySet<ModelPurpose>(), parse("""{"base_url":"https://example/v1/chat/completions"}"""))
    }

    @Test fun mixedDirectoryRetainsAllIdsWithTheirExactTasks() {
        val result =
            WireModelCatalogParser.parseModelIds(
                """{"data":[{"id":"a","capabilities":["chat"]},{"id":"b","type":"embedding"},{"id":"c"}]}""",
            ) as ModelCatalogResult.Listed
        assertEquals(listOf("a", "b", "c"), result.models)
        assertEquals(mapOf("a" to setOf(ModelPurpose.CHAT), "b" to setOf(ModelPurpose.EMBEDDING)), result.purposes)
        assertTrue(WireModelCatalogParser.parseModelIds("""{"data":[],"has_more":true}""") is ModelCatalogResult.Failed)
        assertTrue(
            WireModelCatalogParser.parseModelIds("""{"data":[],"nextPageToken":"more"}""") is ModelCatalogResult.Failed,
        )
    }

    @Test fun siliconFlowClassifiesThroughDocumentedQueriesOnly() =
        runBlocking {
            val wire =
                FixtureWire { url ->
                    when {
                        "sub_type=chat" in url -> """{"data":[{"id":"alias"}]}"""
                        "sub_type=embedding" in url -> """{"data":[{"id":"vector"}]}"""
                        "sub_type=reranker" in url -> """{"data":[{"id":"rank"}]}"""
                        else -> """{"data":[{"id":"alias"},{"id":"vector"},{"id":"rank"},{"id":"picture"}]}"""
                    }
                }
            val result =
                ModelCatalogDiscovery.fetch(
                    wire,
                    "https://api.siliconflow.cn/v1/models",
                    emptyMap(),
                ) as ModelCatalogResult.Listed
            assertEquals(setOf(ModelPurpose.CHAT), result.purposes["alias"])
            assertEquals(setOf(ModelPurpose.EMBEDDING), result.purposes["vector"])
            assertEquals(setOf(ModelPurpose.RERANK), result.purposes["rank"])
            assertEquals(setOf(ModelPurpose.OTHER), result.purposes["picture"])
            assertEquals(4, wire.urls.size)
            assertEquals(4, wire.closed)
            for (url in listOf("https://custom.test/v1/models", "https://api.siliconflow.cn.custom.test/v1/models")) {
                val other = FixtureWire { """{"data":[{"id":"alias"}]}""" }
                val unknown = ModelCatalogDiscovery.fetch(other, url, emptyMap()) as ModelCatalogResult.Listed
                assertTrue(unknown.purposes.isEmpty())
                assertEquals(listOf(url), other.urls)
            }
        }

    @Test fun partialDiscoveryFailureNeverPublishesAllAsChatAndCancellationPropagates() =
        runBlocking {
            val wire = FixtureWire { url -> if ('?' in url) "broken" else """{"data":[{"id":"alias"}]}""" }
            assertTrue(
                ModelCatalogDiscovery.fetch(
                    wire,
                    "https://api.siliconflow.cn/v1/models",
                    emptyMap(),
                ) is ModelCatalogResult.Failed,
            )
            val changed = FixtureWire { url -> if ('?' in url) """{"data":[{"id":"new"}]}""" else """{"data":[]}""" }
            assertTrue(
                ModelCatalogDiscovery.fetch(
                    changed,
                    "https://api.siliconflow.cn/v1/models",
                    emptyMap(),
                ) is ModelCatalogResult.Failed,
            )
            val cancelled = FixtureWire { throw CancellationException("cancelled") }
            try {
                ModelCatalogDiscovery.fetch(cancelled, "https://custom.test/v1/models", emptyMap())
                fail("Cancellation must not become catalog success")
            } catch (_: CancellationException) {
                // expected
            }
        }

    @Test fun paginationMergesIdsAndCapabilitiesWithoutFollowingUrls() =
        runBlocking {
            val wire =
                FixtureWire { url ->
                    if ("after_id=" in url) {
                        """{
                    "data":[{"id":"same","type":"embedding","max_output_tokens":4096,"context_length":32768},
                        {"id":"tail","task":"chat","context_length":8192}],
                    "has_more":false
                }"""
                    } else {
                        """{
                            "data":[{"id":"same","max_output_tokens":8192,"context_length":65536}],
                            "has_more":true,"last_id":"https://other.test/a?b=1"
                        }"""
                    }
                }
            val result =
                ModelCatalogDiscovery.fetch(
                    wire,
                    "https://custom.test/v1/models",
                    mapOf("Authorization" to "synthetic"),
                ) as ModelCatalogResult.Listed
            assertEquals(listOf("same", "tail"), result.models)
            assertEquals(setOf(ModelPurpose.EMBEDDING), result.purposes["same"])
            assertEquals(mapOf("same" to 4096L), result.outputLimits)
            assertEquals(mapOf("same" to 32768L, "tail" to 8192L), result.contextWindows)
            assertEquals(2, wire.closed)
            val expected = "https://custom.test/v1/models?after_id=https%3A%2F%2Fother.test%2Fa%3Fb%3D1"
            assertEquals(expected, wire.urls.last())
        }

    @Test fun nonBooleanPaginationFlagsRejectTheWholeDirectory() =
        runBlocking {
            val url = "https://custom.test/v1/models"
            for (flag in listOf("{}", "[]", "null", "0", "1", "\"false\"", "\"true\"", "\"yes\"")) {
                val body = """{"data":[],"has_more":$flag,"last_id":"tail"}"""
                val parsed = WireModelCatalogParser.parseModelIds(body) as ModelCatalogResult.Failed
                assertEquals(flag, ModelErrorCode.PROTOCOL, parsed.code)
                for (firstPage in listOf(true, false)) {
                    val wire =
                        FixtureWire { request ->
                            if (firstPage || request != url) {
                                body
                            } else {
                                """{"data":[{"id":"a"}],"has_more":true,"last_id":"a"}"""
                            }
                        }
                    val result = ModelCatalogDiscovery.fetch(wire, url, emptyMap()) as ModelCatalogResult.Failed
                    assertEquals(flag, ModelErrorCode.PROTOCOL, result.code)
                    assertFalse(flag, result.retryable)
                    val expectedUrls = if (firstPage) listOf(url) else listOf(url, "$url?after_id=a")
                    assertEquals(flag, expectedUrls, wire.urls)
                    assertEquals(flag, expectedUrls.size, wire.closed)
                }
            }
        }

    @Test fun incompleteOrLoopingPaginationNeverReturnsPartialSuccess() =
        runBlocking {
            for (body in listOf(
                """{"data":[{"id":"a"}],"has_more":true,"last_id":"repeat"}""",
                """{"data":[{"id":"a"}],"has_more":true}""",
                """{"data":[],"has_more":"yes"}""",
            )) {
                val wire = FixtureWire { body }
                assertTrue(
                    ModelCatalogDiscovery.fetch(wire, "https://custom.test/v1/models", emptyMap())
                        is ModelCatalogResult.Failed,
                )
                assertTrue(wire.urls.size <= 2)
                assertEquals(wire.urls.size, wire.closed)
            }
            val failed =
                FixtureWire { url ->
                    if ('?' in url) "broken" else """{"data":[{"id":"a"}],"has_more":true,"last_id":"a"}"""
                }
            assertTrue(
                ModelCatalogDiscovery.fetch(failed, "https://custom.test/v1/models", emptyMap())
                    is ModelCatalogResult.Failed,
            )
        }

    private class FixtureWire(
        private val headers: Map<String, List<String>> = emptyMap(),
        private val body: (String) -> String,
    ) : WireClient {
        val urls = mutableListOf<String>()
        var closed = 0

        override suspend fun open(request: WireRequest): WireResponse {
            check(request.method == "GET")
            urls += request.url
            val text = body(request.url)
            return WireResponse(
                200,
                headers,
                object : WireBody {
                    override suspend fun bytes() = text.toByteArray()

                    override suspend fun forEachChunk(onChunk: suspend (ByteArray) -> Boolean) {
                        onChunk(bytes())
                    }

                    override fun close() {
                        closed++
                    }
                },
            )
        }
    }
}
