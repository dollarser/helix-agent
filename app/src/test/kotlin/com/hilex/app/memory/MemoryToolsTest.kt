package com.hilex.app.memory

import com.hilex.core.agent.ModeDecision
import com.hilex.core.agent.ModePolicy
import com.hilex.core.agent.ToolModeProfile
import com.hilex.core.model.AgentMode
import com.hilex.core.model.CancelSignal
import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.NoCancellation
import com.hilex.core.model.ToolName
import com.hilex.core.model.ToolVersion
import com.hilex.core.workspace.memory.MarkdownMemoryStore
import com.hilex.core.workspace.memory.MemoryScope
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolExecutorResult
import com.hilex.tools.framework.ToolRegistry
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.Instant

class MemoryToolsTest {
    @Test fun creationSentinelIsRejectedForEditingAndDeletion() {
        service()
        for (name in listOf("memory_edit", "memory_delete")) {
            val args =
                if (name == "memory_edit") {
                    """{"scope":"global","path":"user.md","expectedHash":"new","old":"a","replacement":"b"}"""
                } else {
                    """{"scope":"global","path":"user.md","expectedHash":"new"}"""
                }
            assertTrue(
                com.hilex.tools.framework.ToolSchemaValidator.validate(
                    registry.resolve(ToolName(name), ToolVersion(1)).inputSchema,
                    Json.parseToJsonElement(args),
                ) is com.hilex.tools.framework.ToolSchemaValidation.Invalid,
            )
        }
    }

    @Test fun realMemoryResultsSatisfyOperationSpecificSchemas() {
        service()
        val write =
            execute(
                "memory_write",
                """{"scope":"global","path":"user.md",
            "type":"user","source":"Synthetic test","body":"Synthetic preference","expectedHash":"new"}""",
            )
                as ToolExecutorResult.Completed
        assertEquals(
            com.hilex.tools.framework.ToolSchemaValidation.Valid,
            com.hilex.tools.framework.ToolSchemaValidator.validate(
                MemoryToolSchemas.output("memory_write"),
                write.output,
            ),
        )
        val read =
            execute("memory_read", """{"scope":"global","path":"user.md"}""")
                as ToolExecutorResult.Completed
        assertEquals(
            com.hilex.tools.framework.ToolSchemaValidation.Valid,
            com.hilex.tools.framework.ToolSchemaValidator
                .validate(MemoryToolSchemas.output("memory_read"), read.output),
        )
        val list = execute("memory_list", """{"scope":"global"}""") as ToolExecutorResult.Completed
        assertEquals(
            com.hilex.tools.framework.ToolSchemaValidation.Valid,
            com.hilex.tools.framework.ToolSchemaValidator
                .validate(MemoryToolSchemas.output("memory_list"), list.output),
        )
    }

    @get:Rule val temporary = TemporaryFolder()
    private val registry = ToolRegistry()

    private val flags = mutableMapOf("enabled" to true, "auto-global" to true)

    private fun service(): MemoryService {
        val service =
            MemoryService(MarkdownMemoryStore(temporary.root.toPath()), { flags[it] ?: false }, { k, v ->
                flags[k] =
                    v
            })
        MemoryTools.register(registry, service)
        return service
    }

    @Test fun planAllowsDiscoveryButNeverDurableMemoryMutations() {
        service()
        (MemoryTools.reads + MemoryTools.writes).forEach { name ->
            val descriptor = registry.resolve(ToolName(name), ToolVersion(1))
            val decision =
                ModePolicy.evaluate(
                    AgentMode.PLAN,
                    ToolModeProfile(descriptor.operationClass),
                )
            assertEquals(name in MemoryTools.reads, decision is ModeDecision.Allowed)
        }
    }

    @Test fun explicitRememberPersistsMarkdownAndLaterReadDiscoversIt() {
        val service = service()
        assertTrue(
            execute(
                "memory_write",
                """{"scope":"global",
"path":"user.md",
"type":"user",
"source":"user explicit remember",
"body":"Prefer concise Chinese answers",
"expectedHash":"new"}""",
            ) is ToolExecutorResult.Completed,
        )
        val result =
            execute(
                "memory_search",
                """{"scope":"global","query":"Chinese"}""",
            ) as ToolExecutorResult.Completed
        assertTrue(result.output.toString().contains("user.md"))
        assertTrue(execute("memory_read", """{"scope":"global","path":"user.md"}""") is ToolExecutorResult.Completed)
        assertEquals(1, service.list(MemoryScope.Global).size)
    }

    @Test fun disabledSettingAndCancellationPreventWritesAndUnknownProjectCannotFallBackGlobal() {
        val service = service()
        val args = """{"scope":"global",
"path":"user.md",
"type":"user",
"source":"user",
"body":"concise",
"expectedHash":"new"}"""
        assertEquals(
            ToolExecutorResult.Cancelled,
            execute(
                "memory_write",
                args,
                object : CancelSignal {
                    override fun isCancelled() = true
                },
            ),
        )
        flags["auto-global"] = false
        assertTrue(execute("memory_write", args) is ToolExecutorResult.Failed)
        assertTrue(execute("memory_list", """{"scope":"project"}""") is ToolExecutorResult.Failed)
        assertTrue(service.list(MemoryScope.Global).isEmpty())
    }

    private fun execute(
        name: String,
        args: String,
        cancel: CancelSignal = NoCancellation,
    ): ToolExecutorResult =
        requireNotNull(registry.executor(ToolName(name), ToolVersion(1))).execute(
            ExecutableToolCall(
                "call",
                name,
                "1",
                Json.parseToJsonElement(args).jsonObject,
                ExecutionTargetType.LOCAL_ANDROID,
                Instant.now().plusSeconds(30),
                cancel,
                "session",
                "turn",
            ),
        )
}
