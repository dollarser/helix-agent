package com.helix.app.agent

import com.helix.core.agent.ContextCompiler
import com.helix.core.agent.ContextSegments
import com.helix.core.agent.ContextSourceRow
import com.helix.core.agent.ContextSourceSnapshot
import com.helix.core.agent.ContextSummaryFormat
import com.helix.core.agent.TurnContextRequest
import com.helix.core.model.ModelRole
import com.helix.core.model.ReasoningEffort
import com.helix.core.workspace.FileScopePath
import com.helix.provider.api.ProviderContextSettings
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FileHistoryPathsTest {
    private val directory = FileScopePath("ws", "project")
    private val arguments = """{"path":"scope:ws:project/报告.txt","content":"scope:ws:project/do-not-rewrite.txt"}"""

    @Test fun failedResultsAndOrdinaryQuotedTextStayVerbatim() {
        val failed = rows().last().copy(content = rows().last().content?.replace("SUCCEEDED", "POLICY_DENIED"))
        val messages = ChatHistoryBuilder.toModelMessagesStrict(listOf(failed))
        assertTrue(messages.single().text.contains("scope:ws:project/报告.txt"))
        val text = ChatHistoryBuilder.PersistedRow("turn", "USER", "TEXT", arguments)
        assertEquals(arguments, ChatHistoryBuilder.toModelMessagesStrict(listOf(text)).single().text)
    }

    @Test fun replayPreservesStoredArgumentsAndResultPayloads() {
        val directoryListing =
            """{"path":"scope:ws:project","type":"directory","entries":["folder","报告.txt"],"offset":0,"eof":true}"""
        val matches = """{"matches":[{"path":"scope:ws:project/报告.txt"},{"path":"scope:other:报告.txt"}]}"""
        val results =
            listOf(
                "read" to directoryListing,
                "glob" to matches,
                "read" to "truncated scope:ws:project/a",
                "plugin_read" to arguments,
            )
        for ((name, payload) in results) {
            for (raw in listOf(arguments, """{ "path" : "报告.txt" }""")) {
                val messages = ChatHistoryBuilder.toModelMessagesStrict(rows(name, raw, payload))
                val call = messages.first().toolCalls.single()
                val result = messages.last()
                assertEquals(listOf(ModelRole.ASSISTANT, ModelRole.TOOL), messages.map { it.role })
                assertEquals(raw, call.argumentsJson)
                assertEquals(call.id, result.toolCallId)
                assertEquals("[SUCCEEDED] $payload", result.text)
            }
        }
    }

    @Test fun summarySourceAndRetainedMessagesKeepPersistedPaths() {
        val history = rows() + rows().map { it.copy(content = it.content?.replace("call", "next-call")) }
        val source =
            history.mapIndexed { index, row ->
                ContextSourceRow(
                    "m$index",
                    "turn",
                    index.toLong(),
                    row.role,
                    requireNotNull(row.kind),
                    row.content,
                    0,
                    row.kind == ChatHistoryBuilder.KIND_TOOL_CALLS,
                    ChatHistoryBuilder.toModelMessagesStrict(listOf(row)),
                )
            }
        val request =
            TurnContextRequest(
                "test",
                ChatHistoryBuilder.toModelMessagesStrict(history),
                emptyList(),
                512,
                ReasoningEffort.OFF,
                directory = directory,
            )
        val compiler = ContextCompiler(ContextSummaryFormat("Summarize evidence", "Preserve references"))
        val snapshot = ContextSourceSnapshot(source, null, "turn", null, 0)
        val plan =
            requireNotNull(
                compiler.plan(
                    snapshot,
                    request,
                    ProviderContextSettings(manualWindow = 128_000),
                    true,
                ),
            )
        assertTrue(
            plan.request.messages
                .joinToString { it.text }
                .contains("scope:ws:project/报告.txt"),
        )
        assertEquals(request.messages.takeLast(2), plan.retainedRequest.messages)
        assertEquals(request.messages, ContextSegments.remainingRequest(snapshot, emptySet(), request)?.messages)
    }

    private fun rows(
        tool: String = "write",
        raw: String = arguments,
        payload: String = """{"path":"scope:ws:project/报告.txt","bytesWritten":10}""",
    ): List<ChatHistoryBuilder.PersistedRow> =
        listOf(
            ChatHistoryBuilder.PersistedRow(
                "turn",
                "ASSISTANT",
                ChatHistoryBuilder.KIND_TOOL_CALLS,
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("id", "call")
                            put("name", tool)
                            put("arguments", raw)
                        },
                    )
                }.toString(),
            ),
            ChatHistoryBuilder.PersistedRow(
                "turn",
                "TOOL",
                ChatHistoryBuilder.KIND_TOOL_RESULT,
                buildJsonObject {
                    put("id", "call")
                    put("tool", tool)
                    put("status", "SUCCEEDED")
                    put("summary", payload)
                }.toString(),
            ),
        )
}
