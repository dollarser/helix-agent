package com.hilex.app.application.tools

import com.hilex.app.mcp.ToolDiscoveryWorkset
import com.hilex.core.agent.ModelInputEstimate
import com.hilex.core.agent.TokenEstimator
import com.hilex.core.model.ModelToolSchema
import com.hilex.core.model.ToolName
import com.hilex.tools.files.ReadTool
import com.hilex.tools.files.WriteTool
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolModelSchemaProjectionTest {
    @Test fun rawEagerCostWithMaximumLengthNameRemainsALowerBoundOfFinalProjection() {
        val descriptor =
            ReadTool.descriptor().copy(name = ToolName("a".repeat(64)))
        val raw =
            ModelInputEstimate.toolBytes(
                descriptor.description,
                descriptor.modelInputSchema.toString(),
            )
        assertEquals(64, descriptor.name.value.length)
        assertTrue(raw <= ToolDiscoveryWorkset.bytes(descriptor))
    }

    @Test fun exposureCostUsesTheExactPathAndPresentationProjectionWithoutChangingContracts() {
        for (descriptor in listOf(ReadTool.descriptor(), WriteTool.descriptor())) {
            val original = descriptor.inputSchema.toString()
            val projected = ToolModelSchemaProjection.project(descriptor)
            assertEquals(
                descriptor.modelInputSchema["properties"],
                Json.parseToJsonElement(projected.inputSchemaJson).jsonObject["properties"],
            )
            assertNull(projected.bindingRef)
            assertEquals(original, descriptor.inputSchema.toString())
            assertEquals(
                descriptor.inputSchema["required"],
                Json.parseToJsonElement(projected.inputSchemaJson).jsonObject["required"],
            )
            val raw = ModelToolSchema(descriptor.name, descriptor.description, original)
            assertTrue(ModelInputEstimate.toolBytes(projected) < ModelInputEstimate.toolBytes(raw))
            assertEquals(ModelInputEstimate.toolBytes(projected), ToolDiscoveryWorkset.bytes(descriptor))
            assertEquals(
                ModelInputEstimate.of(emptyList(), listOf(projected)).tools,
                TokenEstimator.estimateTokens(ToolDiscoveryWorkset.bytes(descriptor)),
            )
        }
    }
}
