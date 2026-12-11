package com.hilex.extensions.mcp

import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.McpServerId
import com.hilex.core.model.NoCancellation
import com.hilex.core.model.NormalizedEndpoint
import com.hilex.core.policy.DataSensitivity
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolExecutorResult
import com.hilex.tools.framework.ToolOrigin
import com.hilex.tools.framework.ToolRegistry
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class McpDynamicToolBridgeTest {
    @Test fun deliveryFactsReachTheExecutorWithoutClaimingUnknownEffectsAreAbsent() {
        listOf(false, true).forEach { sent ->
            val failure = McpCallException(sent, 2, java.io.IOException("private server detail"))
            val result = executeFailure(failure) as ToolExecutorResult.Failed
            assertFalse(result.sideEffectFree)
            assertEquals(sent, result.requiresReview)
            assertTrue(result.detail.contains("originalCallId=local-call"))
            assertEquals("2", result.auditDetail?.get("connectionAttempts").toString())
            assertFalse(result.detail.contains("private server detail"))
        }
    }

    @Test fun localCursorFailureIsActionableAndConfirmedNotSent() {
        ResourceCursorFailure.entries.forEach { reason ->
            val failure = McpCallException(false, 0, ResourceCursorException(reason))
            val result = executeFailure(failure) as ToolExecutorResult.Failed
            assertTrue(result.sideEffectFree)
            assertFalse(result.requiresReview)
            assertTrue(result.detail.contains("request=NOT_SENT"))
            assertTrue(result.detail.contains(reason.name))
            assertTrue(result.detail.contains("Omit cursor"))
            assertFalse(result.detail.contains("IllegalArgumentException"))
            assertEquals(
                reason.name,
                result.auditDetail
                    ?.get("errorCode")
                    ?.jsonPrimitive
                    ?.content,
            )
        }
        val afterSubmission =
            executeFailure(
                McpCallException(true, 1, ResourceCursorException(ResourceCursorFailure.SOURCE_CHANGED)),
            ) as ToolExecutorResult.Failed
        assertFalse(afterSubmission.sideEffectFree)
        assertTrue(afterSubmission.requiresReview)
    }

    @Test fun correlatedProtocolErrorIsRepliedButUnwitnessedSdkErrorRemainsUnknown() {
        val wire =
            McpCallException(
                true,
                1,
                McpProtocolResponseException("tools/call", -32602, IllegalStateException("private body")),
            )
        val result = executeFailure(wire) as ToolExecutorResult.Failed
        assertTrue(result.detail.contains("request=REPLIED"))
        assertTrue(result.detail.contains("tool input schema"))
        assertFalse(result.detail.contains("cursor"))
        assertFalse(result.detail.contains("private body"))
        assertFalse(result.sideEffectFree)
        assertFalse(result.requiresReview)
        assertEquals(
            -32602,
            result.auditDetail
                ?.get("protocolErrorCode")
                ?.jsonPrimitive
                ?.int,
        )
        val noWitness =
            executeFailure(
                McpCallException(true, 1, IllegalArgumentException("-32602")),
            ) as ToolExecutorResult.Failed
        assertTrue(noWitness.requiresReview)
        assertTrue(noWitness.detail.contains("request=UNKNOWN"))
    }

    @Test fun paginationGuidanceIsScopedToResourceListingMethods() {
        for (method in listOf("resources/list", "resources/templates/list", "resources/read")) {
            val response = McpProtocolResponseException(method, -32602, IllegalStateException())
            val result = executeFailure(McpCallException(true, 1, response)) as ToolExecutorResult.Failed
            assertEquals(method.endsWith("/list"), result.detail.contains("omit cursor"))
            assertTrue(result.detail.contains("-32602"))
        }
    }

    @Test fun localAdmissionFailureCarriesNotSentWithoutChangingUnknownFallback() {
        val failure =
            assertThrows(McpCallException::class.java) {
                requireMcpCallAdmission { error("MCP_SERVER_DISABLED_OR_REPLACED") }
            }
        val rejected = executeFailure(failure) as ToolExecutorResult.Failed
        assertTrue(rejected.detail.contains("request=NOT_SENT"))
        assertEquals("0", rejected.auditDetail?.get("connectionAttempts").toString())
        assertFalse(rejected.requiresReview)
        assertEquals(kotlinx.serialization.json.JsonPrimitive(false), rejected.auditDetail?.get("requestSent"))
        val unknown = executeFailure(IllegalStateException("unclassified runtime failure")) as ToolExecutorResult.Failed
        assertTrue(unknown.detail.contains("request=UNKNOWN"))
        assertTrue(unknown.requiresReview)
    }

    @Test fun localAdmissionCancellationPreservesCancellationAndNotSentFacts() {
        val failure =
            assertThrows(McpCallCancellation::class.java) {
                requireMcpCallAdmission { throw kotlinx.coroutines.CancellationException("CONNECTOR_SESSION_DISABLED") }
            }
        val result = executeFailure(failure) as ToolExecutorResult.CancelledWithEffectTruth
        assertTrue(result.detail.contains("request=NOT_SENT"))
        assertFalse(result.requiresReview)
    }

    @Test fun deadlineBeforeBusinessSubmissionDoesNotClaimAllBootstrapEffectsAreAbsent() {
        listOf(false, true).forEach { sent ->
            val failure = McpCallCancellation(sent, 1, true, kotlinx.coroutines.CancellationException())
            val result = executeFailure(failure) as ToolExecutorResult.TimedOutWithEffectTruth
            assertFalse(result.sideEffectFree)
            assertEquals(sent, result.requiresReview)
        }
    }

    @Test fun receivedServerErrorKeepsTextAndStructuredOutputWithoutUnknownEffects() {
        val registry = ToolRegistry()
        bridge(metadata()) {
            McpToolResult(
                true,
                listOf(McpResultBlock.Text("Correct the query")),
                buildJsonObject { put("code", "bad_query") },
            )
        }.register(registry)
        val descriptor = registry.all().single()
        val result =
            registry.executor(descriptor.name, descriptor.version).execute(
                ExecutableToolCall(
                    "local-call",
                    descriptor.name.value,
                    "1",
                    buildJsonObject {},
                    ExecutionTargetType.LOCAL_ANDROID,
                    Instant.now().plusSeconds(5),
                    NoCancellation,
                ),
            ) as ToolExecutorResult.FailedWithOutput
        val output = result.output.jsonObject
        assertEquals(true, output.getValue("isError").jsonPrimitive.boolean)
        assertTrue(output.getValue("blocks").toString().contains("Correct the query"))
        assertEquals(
            "bad_query",
            output
                .getValue("structuredContent")
                .jsonObject
                .getValue("code")
                .jsonPrimitive.content,
        )
        assertEquals(
            true,
            result.auditDetail
                ?.get("mcpServerResultError")
                ?.jsonPrimitive
                ?.boolean,
        )
    }

    @Test fun cancellationDuringBinaryCaptureRetainsRepliedState() {
        val media = McpResultMedia(publish = { _, _, _ -> throw java.util.concurrent.CancellationException() })
        val registry = ToolRegistry()
        bridge(metadata(), media) {
            McpToolResult(false, listOf(McpResultBlock.Audio("audio/wav", byteArrayOf(1))), null)
        }.register(registry)
        val descriptor = registry.all().single()
        val call =
            ExecutableToolCall(
                "local",
                descriptor.name.value,
                "1",
                buildJsonObject {
                },
                ExecutionTargetType.LOCAL_ANDROID,
                Instant.MAX,
                NoCancellation,
            )
        val stopped =
            registry
                .executor(
                    descriptor.name,
                    descriptor.version,
                ).execute(call) as ToolExecutorResult.CancelledWithEffectTruth
        assertTrue(stopped.detail.contains("request=REPLIED"))
        assertFalse(stopped.sideEffectFree)
        assertTrue(stopped.requiresReview)
    }

    @Test fun locallyRejectedReplyIsNotReportedAsTransportLossOrSafeReplay() {
        val rejected = McpRejectedToolResponse(false, IllegalArgumentException("private text"))
        val result = executeFailure(McpCallException(true, 1, rejected)) as ToolExecutorResult.Failed
        assertTrue(result.requiresReview)
        assertFalse(result.sideEffectFree)
        assertTrue(result.detail.contains("request=REPLIED"))
        assertTrue(result.detail.contains("RESULT_CONTENT_REJECTED"))
        assertFalse(result.detail.contains("private text"))
    }

    private fun executeFailure(failure: Throwable): ToolExecutorResult {
        val registry = ToolRegistry()
        bridge(metadata()) { throw failure }.register(registry)
        val descriptor = registry.all().single()
        return registry.executor(descriptor.name, descriptor.version).execute(
            ExecutableToolCall(
                "local-call",
                descriptor.name.value,
                "1",
                buildJsonObject { put("query", "fixture") },
                ExecutionTargetType.LOCAL_ANDROID,
                Instant.now().plusSeconds(5),
                NoCancellation,
            ),
        )
    }

    @Test fun loadedConfigurationIsBoundToExactEndpointAndAccountReference() {
        val bridge = bridge(metadata())
        val config =
            McpServerConfig(
                McpServerId("fixture"),
                NormalizedEndpoint.parse("https://mcp.example.com/mcp"),
                enabled = true,
            )
        assertTrue(bridge.matchesConfiguration(config))
        assertFalse(bridge.matchesConfiguration(config.copy(enabled = false)))
        assertFalse(
            bridge.matchesConfiguration(
                config.copy(endpoint = NormalizedEndpoint.parse("https://mcp.example.com/another")),
            ),
        )
        assertFalse(
            bridge.matchesConfiguration(
                config.copy(
                    bearerSecretAlias =
                        com.hilex.core.model
                            .SecretAlias("account-b"),
                ),
            ),
        )
    }

    @Test
    fun registersNamespacedToolAndNeverTrustsReadOnlyOrIdempotentHints() {
        val bridge = bridge(metadata(hints = mapOf("readOnlyHint" to true, "idempotentHint" to true)))
        val descriptor = bridge.descriptors().single()
        assertEquals(null, descriptor.modelInputOverride)

        assertEquals(
            com.hilex.tools.framework.RemoteToolNames
                .mcp("fixture", "search")
                .value,
            descriptor.name.value,
        )
        assertEquals(com.hilex.core.model.ToolOperationClass.NETWORK, descriptor.operationClass)
        assertEquals(com.hilex.tools.framework.Idempotency.NON_IDEMPOTENT, descriptor.idempotency)
        val origin = descriptor.origin as ToolOrigin.McpOrigin
        assertEquals("2025-03-26", origin.protocolVersion)
        assertEquals("a".repeat(64), origin.sourceSchemaHash)
        assertEquals(true, origin.serverProvidedHints["readOnlyHint"])
    }

    @Test
    fun schemaChangeReplacesDynamicContractAndInvalidatesItsHash() {
        val registry = ToolRegistry()

        val first = bridge(metadata(schemaHash = "a".repeat(64)))
        first.register(registry)
        val firstContract = registry.all().single().contractHash

        val second = bridge(metadata(schemaHash = "b".repeat(64)))
        second.register(registry)

        assertEquals(1, registry.all().size)
        assertNotEquals(firstContract, registry.all().single().contractHash)
    }

    @Test
    fun maliciousOutOfSubsetServerSchemaIsRejectedBeforeRegistration() {
        val malicious =
            metadata().copy(
                inputSchema =
                    buildJsonObject {
                        put("type", "string")
                        put("format", "password")
                    },
            )

        assertThrows(IllegalArgumentException::class.java) { bridge(malicious) }
    }

    @Test
    fun resultBlocksFlowThroughTheRegisteredImplementationAsBoundedJson() {
        val registry = ToolRegistry()

        val bridge =
            bridge(metadata()) {
                McpToolResult(
                    isError = false,
                    blocks = listOf(McpResultBlock.Text("answer")),
                    structuredContent = buildJsonObject { put("count", 1) },
                )
            }
        bridge.register(registry)
        val descriptor = registry.all().single()

        val result =
            registry.executor(descriptor.name, descriptor.version).execute(
                ExecutableToolCall(
                    toolCallId = "call-1",
                    toolName = descriptor.name.value,
                    toolVersion = descriptor.version.value.toString(),
                    args = buildJsonObject { put("query", "helix") },
                    executionTarget = ExecutionTargetType.LOCAL_ANDROID,
                    deadline = Instant.now().plusSeconds(10),
                    cancel = NoCancellation,
                ),
            )

        assertTrue(result is ToolExecutorResult.Completed)
        val output = (result as ToolExecutorResult.Completed).output as JsonObject
        assertEquals(
            "answer",
            output["blocks"]
                ?.let {
                    it.toString()
                }.orEmpty()
                .substringAfter("text\":\"")
                .substringBefore('"'),
        )
    }

    @Test
    fun sendSummaryContainsOnlyBoundsAndChangesForceCheckpoints() {
        val bridge = bridge(metadata())
        val descriptor = bridge.descriptors().single()
        val tracker = McpSessionCheckpointTracker()
        val args = buildJsonObject { put("secret", "value") }

        val first = bridge.dispatchFacts(descriptor, args, DataSensitivity.NORMAL, tracker)
        val unchanged = bridge.dispatchFacts(descriptor, args, DataSensitivity.NORMAL, tracker)
        val changedCategory = bridge.dispatchFacts(descriptor, args, DataSensitivity.SENSITIVE, tracker)

        assertTrue(first.checkpointRequired)
        assertFalse(unchanged.checkpointRequired)
        assertTrue(changedCategory.checkpointRequired)
        assertEquals("https://mcp.example.com:443", first.sendSummary.origin)
        assertEquals(64, first.sendSummary.argumentHash.length)
        assertFalse(first.sendSummary.toString().contains("value"))
        assertEquals(
            McpServerId("fixture"),
            first.egress.target.let { (it as com.hilex.core.policy.EgressTarget.Mcp).id },
        )
    }

    @Test
    fun hostResourceDescriptorsUseMcpIdentityAndNeverDispatchAsRemoteTools() {
        val registry = ToolRegistry()
        var resourceName: String? = null
        McpDynamicToolBridge(
            config = McpServerConfig.disabled("fixture", "https://mcp.example.com/mcp").copy(enabled = true),
            identity = McpServerIdentity("fixture", "1", "2025-03-26"),
            metadata = emptyList(),
            caller = McpToolCaller { _, _ -> error("resources must not call a remote tool") },
            resourceCaller =
                McpToolCaller { _, name ->
                    resourceName = name
                    McpToolResult(false, emptyList(), buildJsonObject { put("text", "remote text") })
                },
        ).register(registry)
        assertEquals(3, registry.all().size)
        for (resource in registry.all()) {
            val model = resource.modelInputSchema
            assertEquals(resource.inputSchema["additionalProperties"], model["additionalProperties"])
            assertTrue(resource.inputSchema.toString().contains("maxLength"))
            assertFalse(model.toString().contains("maxLength"))
        }
        val descriptor =
            registry.all().single {
                it.name ==
                    com.hilex.tools.framework.RemoteToolNames
                        .mcp("fixture", "read_mcp_resource")
            }
        assertEquals("fixture", (descriptor.origin as ToolOrigin.McpOrigin).serverId)
        val result =
            registry.executor(descriptor.name, descriptor.version).execute(
                ExecutableToolCall(
                    "resource-call",
                    descriptor.name.value,
                    "1",
                    buildJsonObject { put("uri", "memo://one") },
                    ExecutionTargetType.LOCAL_ANDROID,
                    Instant.now().plusSeconds(5),
                    NoCancellation,
                ),
            )
        assertTrue(result is ToolExecutorResult.Completed)
        assertEquals("read_mcp_resource", resourceName)
        registry.replaceMcpServer("fixture", emptyList())
        assertTrue(registry.all().isEmpty())
    }

    @Test
    fun dottedRemoteNameIsPreservedForDispatch() {
        val registry = ToolRegistry()
        val remoteName = "vendor.search.items"
        val arguments = buildJsonObject { put("query", "original query") }
        var dispatched: Pair<String, JsonObject>? = null
        McpDynamicToolBridge(
            config = McpServerConfig.disabled("fixture", "https://mcp.example.com/mcp").copy(enabled = true),
            identity = McpServerIdentity("fixture", "1", "2025-03-26"),
            metadata = listOf(metadata().copy(name = remoteName)),
            caller =
                McpToolCaller { call, name ->
                    dispatched = name to call.args
                    McpToolResult(false, emptyList(), null)
                },
        ).register(registry)
        val descriptor = registry.all().single()
        assertEquals(
            com.hilex.tools.framework.RemoteToolNames
                .mcp("fixture", remoteName),
            descriptor.name,
        )
        registry.executor(descriptor.name, descriptor.version).execute(
            ExecutableToolCall(
                "remote-call",
                descriptor.name.value,
                "1",
                arguments,
                ExecutionTargetType.LOCAL_ANDROID,
                Instant.now().plusSeconds(5),
                NoCancellation,
            ),
        )
        assertEquals(remoteName to arguments, dispatched)
    }

    private fun bridge(
        tool: McpToolMetadata,
        media: McpResultMedia = McpResultMedia(),
        result: (ExecutableToolCall) -> McpToolResult = {
            McpToolResult(false, listOf(McpResultBlock.Text("ok")), null)
        },
    ): McpDynamicToolBridge =
        McpDynamicToolBridge(
            config =
                McpServerConfig(
                    id = McpServerId("fixture"),
                    endpoint = NormalizedEndpoint.parse("https://mcp.example.com/mcp"),
                    enabled = true,
                ),
            identity = McpServerIdentity("fixture", "1", "2025-03-26"),
            metadata = listOf(tool),
            media = media,
            caller = McpToolCaller { call, _ -> result(call) },
        )

    private fun metadata(
        schemaHash: String = "a".repeat(64),
        hints: Map<String, Boolean> = emptyMap(),
    ): McpToolMetadata =
        McpToolMetadata(
            name = "search",
            title = null,
            description = "Search fixture",
            inputSchema =
                buildJsonObject {
                    put("type", "object")
                    put(
                        "properties",
                        buildJsonObject { put("query", buildJsonObject { put("type", "string") }) },
                    )
                },
            outputSchema = null,
            schemaHash = schemaHash,
            serverProvidedHints = hints,
        )
}
