package com.hilex.app.knowledge

import com.hilex.core.model.CancelSignal
import com.hilex.core.model.ExecutionTargetType
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolExecutorResult
import com.hilex.tools.framework.ToolSchemaValidation
import com.hilex.tools.framework.ToolSchemaValidator
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class KnowledgeReadToolsTest {
    private var allowed = true
    private var cancelled = false
    private var reads = 0
    private var revokeDuringRead = false
    private var document: JsonObject? = null
    private val backend =
        object : KnowledgeReadTools.Backend {
            override fun allowed() = allowed

            override fun checkCaller(call: ExecutableToolCall) = Unit

            override fun references(
                call: ExecutableToolCall,
                inputId: String,
                hash: String,
            ): List<com.hilex.core.model.input.KnowledgeReference> = error("No references in this fixture")

            override suspend fun search(query: String): JsonObject {
                reads++
                if (revokeDuringRead) allowed = false
                return Json.parseToJsonElement("""{"items":[]}""") as JsonObject
            }

            override suspend fun read(
                kind: String,
                id: String,
            ): JsonObject? {
                search(id)
                return document
            }
        }

    private fun run(
        args: String,
        search: Boolean = true,
    ): ToolExecutorResult {
        val call =
            ExecutableToolCall(
                "call",
                "knowledge_search",
                "1",
                Json.parseToJsonElement(args) as JsonObject,
                ExecutionTargetType.LOCAL_ANDROID,
                Instant.now().plusSeconds(30),
                object : CancelSignal {
                    override fun isCancelled() = cancelled
                },
            )
        return KnowledgeReadTools.executor(search, backend).execute(call)
    }

    @Test fun allParametersExplainSelectionOrPaginationAndResultsMatchOutputContract() {
        for (search in listOf(true, false)) {
            val descriptor = KnowledgeReadTools.descriptor(search)
            for ((name, property) in descriptor.inputSchema.getValue("properties").jsonObject) {
                assertTrue(
                    name,
                    property.jsonObject["description"]
                        ?.jsonPrimitive
                        ?.content
                        ?.isNotBlank() == true,
                )
            }
        }
        val search = run("""{"query":"budget"}""") as ToolExecutorResult.Completed
        assertEquals(
            ToolSchemaValidation.Valid,
            ToolSchemaValidator.validate(KnowledgeReadTools.descriptor(true).outputSchema, search.output),
        )
        document =
            Json
                .parseToJsonElement(
                    """{"title":"Test","text":"abc","contentHash":"${knowledgeHash("abc")}"}""",
                ).jsonObject
        val read = run("""{"kind":"note","id":"test","limit":1}""", false) as ToolExecutorResult.Completed
        val schema = KnowledgeReadTools.descriptor(false).outputSchema
        assertEquals(ToolSchemaValidation.Valid, ToolSchemaValidator.validate(schema, read.output))
        assertTrue(
            ToolSchemaValidator.validate(schema, JsonObject(read.output.jsonObject - "contentHash"))
                is ToolSchemaValidation.Invalid,
        )
    }

    @Test fun disabledAccessDoesNotReadAnything() {
        allowed = false
        val result = run("""{"query":"budget"}""") as ToolExecutorResult.Failed
        assertTrue(result.detail.contains("access is disabled"))
        assertEquals(0, reads)
    }

    @Test fun missingPageRevisionHasHashRecoveryNotReselectionOrDataEcho() {
        val hash = knowledgeHash("private body")
        document =
            Json.parseToJsonElement("""{"title":"Example","text":"private body","contentHash":"$hash"}""").jsonObject
        val result = run("""{"kind":"note","id":"test","offset":1}""", false) as ToolExecutorResult.Failed
        assertTrue(result.detail.startsWith("KNOWLEDGE_REVISION_REQUIRED:"))
        assertTrue(result.detail.contains("contentHash"))
        assertTrue("private body" !in result.detail)
    }

    @Test fun cancelledAccessDoesNotReadAnything() {
        cancelled = true
        assertEquals(ToolExecutorResult.Cancelled, run("""{"query":"budget"}"""))
        assertEquals(0, reads)
    }

    @Test fun revocationDuringReadDoesNotDeliverData() {
        revokeDuringRead = true
        assertTrue(run("""{"query":"budget"}""") is ToolExecutorResult.Failed)
        assertEquals(1, reads)
    }

    @Test fun queryIsBoundedAndUnknownArgumentsRefused() {
        listOf(
            """{"query":" "}""",
            """{"query":"budget","all":true}""",
            """{"query":"${"x".repeat(201)}"}""",
        ).forEach {
            assertTrue(run(it) is ToolExecutorResult.Failed)
        }
        assertEquals(0, reads)
    }

    @Test fun arbitraryPathsAreNotLibraryReferences() {
        listOf("../note", "file:///note", "/data/note").forEach {
            assertTrue(run("""{"kind":"note","id":"$it"}""", false) is ToolExecutorResult.Failed)
        }
        assertEquals(0, reads)
    }

    @Test fun deletedItemReportsFailureRatherThanEmptySuccess() {
        assertTrue(run("""{"kind":"source","id":"removed"}""", false) is ToolExecutorResult.Failed)
        assertEquals(1, reads)
    }

    @Test fun validSearchReturnsBackendResultAndSchemasRejectExtraInput() {
        assertTrue(run("""{"query":"budget"}""") is ToolExecutorResult.Completed)
        val schema = KnowledgeReadTools.descriptor(true).inputSchema
        assertTrue(
            ToolSchemaValidator.validate(schema, Json.parseToJsonElement("""{"query":"x","all":true}""")) !=
                ToolSchemaValidation.Valid,
        )
    }

    @Test fun integerPaginationUsesExactNumbersAndDefaultsOnlyWhenAbsent() {
        document =
            Json.parseToJsonElement(
                """{"title":"Test","text":"abc","contentHash":"${knowledgeHash("abc")}"}""",
            ) as JsonObject
        val schema = KnowledgeReadTools.descriptor(false).inputSchema
        for (numbers in listOf("\"offset\":0.0,\"limit\":1e0", "\"offset\":0e2,\"limit\":1.000")) {
            val args = """{"kind":"note","id":"test",$numbers}"""
            assertEquals(
                ToolSchemaValidation.Valid,
                ToolSchemaValidator.validate(schema, Json.parseToJsonElement(args)),
            )
            val result = run(args, false) as ToolExecutorResult.Completed
            assertEquals(
                "\"a\"",
                result.output.jsonObject
                    .getValue("text")
                    .toString(),
            )
        }
        val default = run("""{"kind":"note","id":"test"}""", false) as ToolExecutorResult.Completed
        assertEquals(
            "\"abc\"",
            default.output.jsonObject
                .getValue("text")
                .toString(),
        )
        val text = "x".repeat(4097)
        document =
            Json
                .parseToJsonElement(
                    """{"title":"Test","text":"$text","contentHash":"${knowledgeHash(text)}"}""",
                ).jsonObject
        val oversized = run("""{"kind":"note","id":"test","limit":2147483648}""", false) as ToolExecutorResult.Completed
        assertEquals(
            text.take(4096),
            oversized.output.jsonObject
                .getValue("text")
                .jsonPrimitive.content,
        )
        for (number in listOf("null", "\"1\"", "1.00000000000000001", "1e-400")) {
            val args = """{"kind":"note","id":"test","limit":$number}"""
            assertTrue(
                "Must reject supplied $number instead of defaulting",
                run(args, false) is ToolExecutorResult.Failed,
            )
        }
    }

    @Test fun readToolsAreAvailableInReviewModesAndChatRequiresItsToolSwitch() {
        val descriptors = listOf(KnowledgeReadTools.descriptor(true), KnowledgeReadTools.descriptor(false))
        for (mode in listOf(com.hilex.core.model.AgentMode.PLAN, com.hilex.core.model.AgentMode.ACT)) {
            val visible =
                com.hilex.core.agent.ModePolicy.filterTools(mode, descriptors, false) {
                    com.hilex.core.agent
                        .ToolModeProfile(it.operationClass)
                }
            assertEquals(descriptors, visible)
        }
        assertTrue(
            com.hilex.core.agent.ModePolicy
                .filterTools(
                    com.hilex.core.model.AgentMode.CHAT,
                    descriptors,
                    false,
                ) {
                    com.hilex.core.agent
                        .ToolModeProfile(it.operationClass)
                }.isEmpty(),
        )
        assertEquals(
            descriptors,
            com.hilex.core.agent.ModePolicy.filterTools(
                com.hilex.core.model.AgentMode.CHAT,
                descriptors,
                true,
            ) {
                com.hilex.core.agent
                    .ToolModeProfile(it.operationClass)
            },
        )
    }
}
