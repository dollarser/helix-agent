package com.hilex.tools.framework

import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.ToolName
import com.hilex.core.model.ToolOperationClass
import com.hilex.core.model.ToolVersion
import com.hilex.tools.framework.TestFixtures.builtIn
import com.hilex.tools.framework.TestFixtures.json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.seconds

class ToolDescriptorTest {
    /** A descriptor built with an MCP origin (bypassing the source, to test the contract itself). */
    private fun mcpDescriptor(
        name: String,
        operationClass: ToolOperationClass,
        serverId: String = "srv",
    ): ToolDescriptor =
        ToolDescriptor(
            name = ToolName(name),
            version = ToolVersion(1),
            description = "test mcp tool",
            inputSchema = json("""{"type":"object"}"""),
            outputSchema = json("""{"type":"object"}"""),
            operationClass = operationClass,
            timeout = 30.seconds,
            maxOutputBytes = 1024 * 1024,
            requiredCapabilities = emptySet(),
            idempotency = Idempotency.NON_IDEMPOTENT,
            executionTarget = ExecutionTargetType.LOCAL_ANDROID,
            origin = ToolOrigin.McpOrigin(serverId, "2025-03-26", "a".repeat(64)),
        )

    @Test
    fun mobileScreenClassifiesReadViewsAndBindsItsPolicyToTheRegisteredContract() {
        val original =
            builtIn().copy(
                name = ToolName("mobile_screen"),
                origin = ToolOrigin.PluginOrigin("mobile-use", "1", "mobile-use"),
                operationClass = ToolOperationClass.LOCAL_MUTATION,
            )
        val screen = original
        val other = screen.copy(origin = ToolOrigin.BuiltInOrigin)
        assertTrue(other.contractHash != screen.contractHash)
        assertEquals(ToolOperationClass.READ_ONLY, screen.discoveryOperationClass)
        for (args in listOf("{}", """{"view":"tree"}""", """{"view":"summary"}""")) {
            assertEquals(ToolOperationClass.READ_ONLY, screen.operationClassFor(json(args)))
        }
        for (args in listOf("""{"view":"image"}""", """{"view":null}""", """{"view":"other"}""")) {
            assertEquals(ToolOperationClass.LOCAL_MUTATION, screen.operationClassFor(json(args)))
        }
        assertEquals(ToolOperationClass.LOCAL_MUTATION, other.operationClassFor(json("{}")))
    }

    @Test
    fun validDescriptorExposesItsSchemaHash() {
        val d = builtIn()
        assertEquals(64, d.schemaHash.hex.length)
        // identical contracts hash identically; a schema change changes the hash
        val same = builtIn()
        assertEquals(d.schemaHash, same.schemaHash)
        val changed = d.copy(inputSchema = json("""{"type":"object","required":["x"]}"""))
        assertTrue(d.schemaHash != changed.schemaHash)
    }

    @Test
    fun modelInputProjectionLeavesExecutionAndApprovalIdentityIntact() {
        val original = builtIn().copy(inputSchema = json("""{"type":"object","additionalProperties":false}"""))
        val presentation = json("""{"type":"object"}""")
        val projected = original.copy(modelInputOverride = presentation)
        assertEquals(original.inputSchema, original.modelInputSchema)
        assertEquals(presentation, projected.modelInputSchema)
        assertEquals(original.inputSchema, projected.inputSchema)
        assertEquals(original.schemaHash, projected.schemaHash)
        assertEquals(original.contractHash, projected.contractHash)
        assertThrows(IllegalArgumentException::class.java) {
            original.copy(modelInputOverride = json("""{"type":"invalid"}"""))
        }
    }

    @Test
    fun publishedSnapshotDetachesTheModelDeclarationFromProducerState() {
        val fields = mutableMapOf<String, JsonElement>("file" to json("""{"type":"string"}"""))
        val declaration = json("""{"type":"object"}""") + ("properties" to JsonObject(fields))
        val descriptor = builtIn().copy(modelInputOverride = JsonObject(declaration))
        val registry = ToolRegistry()
        registry.register(
            descriptor,
            object : ToolExecutor {
                override fun execute(call: ExecutableToolCall): ToolExecutorResult = error("Unexpected execution")
            },
        )
        fields.clear()
        val published = registry.resolve(descriptor.name, descriptor.version)
        assertEquals(json("""{"file":{"type":"string"}}"""), published.modelInputSchema["properties"])
    }

    @Test
    fun blankOrOverlongDescriptionIsRejected() {
        assertThrows(IllegalArgumentException::class.java) { builtIn().copy(description = "  ") }
        assertThrows(IllegalArgumentException::class.java) {
            builtIn().copy(description = "x".repeat(ToolDescriptor.MAX_DESCRIPTION_LENGTH + 1))
        }
        // the boundary length is accepted
        builtIn().copy(description = "x".repeat(ToolDescriptor.MAX_DESCRIPTION_LENGTH))
    }

    @Test
    fun timeoutMustBePositiveAndWithinTheFrameworkCap() {
        assertThrows(IllegalArgumentException::class.java) { builtIn(timeoutSeconds = 0) }
        assertThrows(IllegalArgumentException::class.java) {
            builtIn().copy(timeout = ToolDescriptor.MAX_TIMEOUT + 1.seconds)
        }
        // the boundary value is accepted
        builtIn().copy(timeout = ToolDescriptor.MAX_TIMEOUT)
        assertThrows(IllegalArgumentException::class.java) { builtIn().copy(timeout = 30.days) }
    }

    @Test
    fun maxOutputBytesMustBePositiveAndWithinTheFrameworkCap() {
        assertThrows(IllegalArgumentException::class.java) { builtIn(maxOutputBytes = 0) }
        assertThrows(IllegalArgumentException::class.java) {
            builtIn().copy(maxOutputBytes = ToolDescriptor.MAX_OUTPUT_BYTES_CAP + 1)
        }
        // the boundary value is accepted
        builtIn().copy(maxOutputBytes = ToolDescriptor.MAX_OUTPUT_BYTES_CAP)
    }

    @Test
    fun originAndNameNamespaceMustAgree() {
        // built-in name with an MCP origin
        assertThrows(IllegalArgumentException::class.java) {
            builtIn(name = "read").copy(origin = ToolOrigin.McpOrigin("srv", "1", "a".repeat(64)))
        }
        // an mcp.* name with a built-in origin
        assertThrows(IllegalArgumentException::class.java) {
            builtIn().copy(name = ToolName("mcp_srv_tool"))
        }
    }

    @Test
    fun mcpToolsCanNeverBeReadOnlyOrMetadataEvenWhenHelixDeclaresIt() {
        assertThrows(IllegalArgumentException::class.java) {
            mcpDescriptor("mcp_srv_tool", ToolOperationClass.READ_ONLY)
        }
        // METADATA is a built-in-only closed set; an MCP tool must not ride it into the
        // read-gated (Plan/Chat) modes either.
        assertThrows(IllegalArgumentException::class.java) {
            mcpDescriptor("mcp_srv_tool", ToolOperationClass.METADATA)
        }
        // a non-review-admitted MCP classification is accepted (effect at least NETWORK)
        val d = mcpDescriptor("mcp_srv_tool", ToolOperationClass.NETWORK)
        assertEquals(ToolOperationClass.NETWORK, d.operationClass)
    }

    @Test
    fun mcpOriginBindsServerFactsAndRejectsBadProtocolVersion() {
        val origin = ToolOrigin.McpOrigin("srv", "2025-03-26", "a".repeat(64), mapOf("readOnlyHint" to true))
        assertEquals("srv", origin.serverId)
        assertEquals("2025-03-26", origin.protocolVersion)
        assertEquals(mapOf("readOnlyHint" to true), origin.serverProvidedHints)
        assertThrows(IllegalArgumentException::class.java) { ToolOrigin.McpOrigin("srv", "", "a".repeat(64)) }
        assertThrows(IllegalArgumentException::class.java) { ToolOrigin.McpOrigin("srv", "1", "not-a-hash") }
    }

    @Test
    fun executionTargetIsPartOfTheContract() {
        assertEquals(ExecutionTargetType.LOCAL_ANDROID, builtIn().executionTarget)
    }

    @Test
    fun outOfSubsetInputSchemaIsRejectedAtConstruction() {
        // "unknown keyword 拒绝注册": the descriptor (and therefore the
        // registration) cannot be built with an out-of-subset schema.
        assertThrows(IllegalArgumentException::class.java) {
            builtIn().copy(inputSchema = json("""{"type":"string","format":"uri"}"""))
        }
        assertThrows(IllegalArgumentException::class.java) {
            builtIn().copy(inputSchema = json("""{"anyOf":[{"type":"string"}]}"""))
        }
        // an out-of-type keyword is also rejected
        assertThrows(IllegalArgumentException::class.java) {
            builtIn().copy(inputSchema = json("""{"type":"object","minLength":1}"""))
        }
    }

    @Test
    fun outOfSubsetOutputSchemaIsRejectedAtConstruction() {
        assertThrows(IllegalArgumentException::class.java) {
            builtIn().copy(outputSchema = json("""{"type":"object","const":1}"""))
        }
        // a catastrophic pattern in the output schema is rejected too
        assertThrows(IllegalArgumentException::class.java) {
            builtIn().copy(outputSchema = json("""{"type":"string","pattern":"(a+)+"}"""))
        }
    }

    @Test
    fun validSubsetSchemasAreAccepted() {
        val d =
            builtIn().copy(
                inputSchema =
                    json(
                        """
                        {"type":"object","required":["path"],
                         "properties":{"path":{"type":"string","minLength":1,"pattern":"^/"}},
                         "additionalProperties":false}
                        """,
                    ),
            )
        assertEquals("read", d.name.value)
    }
}
