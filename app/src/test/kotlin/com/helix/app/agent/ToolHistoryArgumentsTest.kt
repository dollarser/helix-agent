package com.helix.app.agent

import com.helix.app.chat.ChatToolMessageEncoder
import com.helix.core.agent.BufferedModelToolCall
import com.helix.core.agent.LocalToolCallBatch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ToolHistoryArgumentsTest {
    @Test fun rejectionIsHistoryOnlyAndMixedCallsKeepOriginalIdsAndOrder() {
        val raw = listOf("{", "[]", "null", "42", "", "{\"value\":1.200e+7}")
        val calls = raw.mapIndexed { i, args -> BufferedModelToolCall("wire-$i", "time_now", args) }
        var local = 0
        val batch = LocalToolCallBatch(calls) { "local-${local++}" }
        val persisted = ChatToolMessageEncoder { _, _ -> error("no result strings") }.assistantToolStepJson(batch)
        val stored = Json.parseToJsonElement(persisted).jsonArray.map { it.jsonObject }
        assertEquals(raw.map { it.ifBlank { "{}" } }, stored.map { it.getValue("arguments").jsonPrimitive.content })
        val replay = replay(persisted)
        assertEquals(calls.map { it.callId }, replay.map { it.id.value })
        val marker = """{"__helix_rejected_arguments":"INVALID_JSON_OBJECT"}"""
        assertEquals(List(4) { marker } + listOf("{}", raw.last()), replay.map { it.argumentsJson })
        assertEquals(raw, batch.calls.map { it.arguments })
    }

    @Test fun unmarkedCorruptionAndInconsistentRejectionMarkersStillFailClosed() {
        val rows =
            listOf(
                """{"arguments":"[]"}""",
                """{"arguments":"{}","argumentRejection":"INVALID_JSON_OBJECT"}""",
                """{"arguments":"[]","argumentRejection":"JSON_LIMIT"}""",
            )
        rows.forEach { fields ->
            val content = """[{"name":"time_now","id":"wire",${fields.drop(1)}]"""
            assertThrows(IllegalArgumentException::class.java) { replay(content) }
        }
    }

    private fun replay(content: String) =
        ChatHistoryBuilder
            .toModelMessagesStrict(
                listOf(ChatHistoryBuilder.PersistedRow("turn", "ASSISTANT", "TOOL_CALLS", content)),
            ).single()
            .toolCalls
}
