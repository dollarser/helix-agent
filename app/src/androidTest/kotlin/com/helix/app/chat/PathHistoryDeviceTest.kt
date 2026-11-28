package com.helix.app.chat

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.helix.app.agent.ChatHistoryBuilder
import com.helix.app.agent.ContextHistory
import com.helix.app.agent.ContextHistoryMapping
import com.helix.core.agent.ContextCompiler
import com.helix.core.agent.ContextSegments
import com.helix.core.agent.ContextSourceSnapshot
import com.helix.core.agent.ContextSummaryFormat
import com.helix.core.agent.TurnContextRequest
import com.helix.core.model.ReasoningEffort
import com.helix.core.storage.HelixStorage
import com.helix.core.workspace.FileScopePath
import com.helix.provider.api.ProviderContextSettings
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

class PathHistoryDeviceTest {
    @Test fun reopenedRoomHistoryPreservesIdentityAcrossDirectoryChangesAndCompaction() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "path-history-${UUID.randomUUID()}.db"
        val directory = File(context.filesDir, name)
        var storage = HelixStorage.open(context, name, directory)
        try {
            storage.sessions.create("s", "Path history fixture", null, null, 1000)
            storage.sessions.create("other", "Other workspace", null, null, 1000)
            val one = requireNotNull(storage.workspaces.binding("s")).workspaceId
            val two = requireNotNull(storage.workspaces.binding("other")).workspaceId
            val initial = FileScopePath(one, "project")
            val original = FileScopePath(one, "project/报告.txt").toModelReference()
            storage.sessions.updateDetails("s", "Path history fixture", initial.toModelReference())
            repeat(2) { index ->
                val path = if (index == 0) "报告.txt" else original
                val args = """{ "path" : "$path" }"""
                val calls =
                    "[" +
                        buildJsonObject {
                            put("id", "call-$index")
                            put("name", "read")
                            put("arguments", args)
                        }.toString() + "]"
                val result =
                    buildJsonObject {
                        put("id", "call-$index")
                        put("tool", "read")
                        put("status", "SUCCEEDED")
                        put("summary", """{"path":"$original","content":"RESULT-$index"}""")
                    }.toString()
                storage.messages.append("call-$index", "s", null, "ASSISTANT", "TOOL_CALLS", calls)
                storage.messages.append("result-$index", "s", null, "TOOL", "TOOL_RESULT", result)
            }
            val before = storage.messages.listBySession("s").map { storage.messages.readContent(it) }
            storage.close()
            storage = HelixStorage.open(context, name, directory)
            for (cwd in listOf(initial, FileScopePath(one, "other"), FileScopePath(two, "project"))) {
                storage.sessions.updateDetails("s", "Path history fixture", cwd.toModelReference())
                val binding = requireNotNull(storage.workspaces.binding("s"))
                val boundDirectory = FileScopePath(binding.workspaceId, binding.relativePath)
                assertEquals(cwd, boundDirectory)
                verifyReplay(storage, boundDirectory, original)
            }
            assertEquals(before, storage.messages.listBySession("s").map { storage.messages.readContent(it) })
        } finally {
            storage.close()
            context.deleteDatabase(name)
            directory.deleteRecursively()
        }
    }

    private fun verifyReplay(
        storage: HelixStorage,
        cwd: FileScopePath,
        original: String,
    ) {
        val history = ContextHistory.load(storage, "s")
        val source = ContextHistoryMapping.rows(storage, history.rows) { history.contents[it.id] }
        val messages =
            ChatHistoryBuilder.toModelMessagesStrict(
                history.rows.map {
                    ChatHistoryBuilder.PersistedRow(it.turnId, it.role, it.kind, history.contents[it.id], it.id)
                },
            )
        assertEquals(source.flatMap { it.messages }, messages)
        assertEquals(4, messages.size)
        for (index in 0..1) {
            val call = messages[index * 2].toolCalls.single()
            val result = messages[index * 2 + 1]
            val path = if (index == 0) "报告.txt" else original
            assertEquals("call-$index", call.id.value)
            assertEquals("""{ "path" : "$path" }""", call.argumentsJson)
            assertEquals(call.id, result.toolCallId)
            assertEquals("""[SUCCEEDED] {"path":"$original","content":"RESULT-$index"}""", result.text)
        }
        val request = TurnContextRequest("test", messages, emptyList(), 512, ReasoningEffort.OFF, directory = cwd)
        val snapshot = ContextSourceSnapshot(source, null, "next", null, 0)
        assertEquals(messages, ContextSegments.remainingRequest(snapshot, emptySet(), request)?.messages)
        val plan =
            requireNotNull(
                ContextCompiler(ContextSummaryFormat("Summarize", "Preserve sources")).plan(
                    snapshot,
                    request,
                    ProviderContextSettings(manualWindow = 128000),
                    true,
                ),
            )
        val summaryInput = plan.request.messages.joinToString { it.text }
        assertTrue(summaryInput.contains(original))
        assertTrue(summaryInput.contains("RESULT-0"))
        assertEquals(messages.takeLast(2), plan.retainedRequest.messages)
        assertEquals(cwd, plan.retainedRequest.directory)
    }
}
