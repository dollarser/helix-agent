package com.hilex.extensions.a2a

import com.hilex.core.model.A2aAgentId
import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.NoCancellation
import com.hilex.core.model.NormalizedEndpoint
import com.hilex.core.model.ToolName
import com.hilex.core.model.ToolVersion
import com.hilex.core.policy.DataSensitivity
import com.hilex.core.policy.EgressTarget
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolExecutorResult
import com.hilex.tools.framework.ToolRegistry
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class A2aDynamicToolBridgeTest {
    @Test
    fun dispatchFactsBindA2aEgressContractAndSessionCheckpoint() {
        val agentId = A2aAgentId("research")
        val skill =
            A2aEnabledSkill(
                agentId = agentId,
                skillId = "web/research",
                interfaceSnapshot =
                    A2aInterfaceSnapshot(
                        endpoint = NormalizedEndpoint.parse("https://agent.example/a2a"),
                        binding = A2aBinding.JSON_RPC,
                        protocolVersion = "1.0",
                        tenant = null,
                    ),
                cardHash = "a".repeat(64),
                skillHash = "b".repeat(64),
                inputModes = listOf("text/plain", "application/json"),
                outputModes = listOf("text/plain", "application/json"),
            )
        val bridge = A2aDynamicToolBridge(agentId, listOf(skill)) { _, _ -> error("not executed") }
        val descriptor = bridge.descriptors().single()
        val fields = descriptor.modelInputSchema.getValue("properties").jsonObject
        assertEquals(
            "object",
            fields
                .getValue("data")
                .jsonObject
                .getValue("type")
                .jsonPrimitive.content,
        )
        assertFalse("additionalProperties" in fields.getValue("data").jsonObject)
        assertTrue("maxItems" in descriptor.inputSchema.toString())
        assertFalse("maxItems" in descriptor.modelInputSchema.toString())
        val args = buildJsonObject { put("task", "summarize") }
        val tracker = A2aSessionCheckpointTracker()

        val first = bridge.dispatchFacts(descriptor, args, DataSensitivity.NORMAL, tracker)
        assertEquals(EgressTarget.A2a(agentId), first.egress.target)
        assertEquals("https://agent.example:443", first.sendSummary.origin)
        assertEquals(descriptor.contractHash.hex, first.sendSummary.contractHash)
        assertTrue(first.checkpointRequired)

        val repeated = bridge.dispatchFacts(descriptor, args, DataSensitivity.NORMAL, tracker)
        assertTrue(repeated.originSeenInSession)
        assertFalse(repeated.checkpointRequired)

        val sensitive = bridge.dispatchFacts(descriptor, args, DataSensitivity.SENSITIVE, tracker)
        assertTrue(sensitive.checkpointRequired)
        assertEquals(DataSensitivity.SENSITIVE, sensitive.egress.dataSensitivity)
    }

    @Test
    fun fixedSchemaRegistersAndAmbiguousDeliveryRequiresReview() {
        val agentId = A2aAgentId("research")
        val skill =
            A2aEnabledSkill(
                agentId = agentId,
                skillId = "web/research",
                interfaceSnapshot =
                    A2aInterfaceSnapshot(
                        endpoint = NormalizedEndpoint.parse("https://agent.example/a2a"),
                        binding = A2aBinding.JSON_RPC,
                        protocolVersion = "1.0",
                        tenant = null,
                    ),
                cardHash = "a".repeat(64),
                skillHash = "b".repeat(64),
                inputModes = listOf("text/plain", "application/json"),
                outputModes = listOf("text/plain", "application/json"),
            )
        val bridge =
            A2aDynamicToolBridge(agentId, listOf(skill)) { _, _ ->
                throw A2aNeedsReviewException("delivery unknown")
            }
        val registry = ToolRegistry()

        bridge.register(registry)

        val descriptor = bridge.descriptors().single()
        assertTrue(descriptor.name.value.startsWith("a2a_research_web_research_"))
        assertEquals(descriptor, registry.resolve(descriptor.name, descriptor.version))
        val result =
            registry.executor(ToolName(descriptor.name.value), ToolVersion(1)).execute(
                ExecutableToolCall(
                    toolCallId = "call-1",
                    toolName = descriptor.name.value,
                    toolVersion = "1",
                    args = buildJsonObject { put("task", "summarize") },
                    executionTarget = ExecutionTargetType.LOCAL_ANDROID,
                    deadline = Instant.now().plusSeconds(5),
                    cancel = NoCancellation,
                    sessionId = "session-1",
                    turnId = "turn-1",
                ),
            )
        assertTrue((result as ToolExecutorResult.Failed).requiresReview)
    }
}
