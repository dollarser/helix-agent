package com.hilex.core.agent

import com.hilex.core.model.AssistantToolCall
import com.hilex.core.model.ModelMessage
import com.hilex.core.model.ModelRole
import com.hilex.core.model.ModelToolSchema
import com.hilex.core.model.ReasoningEffort
import com.hilex.core.model.SnapshotObservation
import com.hilex.core.model.ToolCallId
import com.hilex.core.model.ToolName
import com.hilex.core.model.ToolTextDelivery
import com.hilex.core.model.ToolTextPreview
import com.hilex.provider.api.ProviderContextSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolTextBudgetTest {
    private val reader = ModelToolSchema(ToolName("tools_read_result"), "Read saved text", "{\"type\":\"object\"}")
    private val calls = List(10) { AssistantToolCall(ToolCallId("id$it"), ToolName("run"), "{}") }
    private val messages =
        listOf(
            ModelMessage(ModelRole.USER, "run the batch"),
            ModelMessage(ModelRole.ASSISTANT, "", toolCalls = calls),
        ) +
            calls.map { call ->
                val full = "[SUCCEEDED] " + "x".repeat(8000)
                val data = ToolTextDelivery(full, "[SUCCEEDED] ABC", "turn/${call.id.value}", 3, false)
                ModelMessage(ModelRole.TOOL, full, toolCallId = call.id, toolName = call.name, toolTextDelivery = data)
            }
    private val request =
        TurnContextRequest(
            "fixture",
            messages,
            listOf(reader),
            256,
            ReasoningEffort.OFF,
            readableResultRefs = messages.mapNotNull { it.toolTextDelivery?.readReference }.toSet(),
        )

    @Test fun tenSubThresholdBodiesExceedOneWindowButRetainEveryPairAndReadmitWhenItGrows() {
        val settings = ProviderContextSettings(manualWindow = 8192)
        assertEquals(
            "CONTEXT_WINDOW_LIMIT",
            ContextCapacity.requestFailure(request, request.inputTokens(), settings.window),
        )
        val result = ContextCapacity.projectRequest(request, settings)
        assertNull(ContextCapacity.requestFailure(result, result.inputTokens(), settings.window))
        assertEquals(messages.map { it.toolCallId }, result.messages.map { it.toolCallId })
        assertEquals(calls, result.messages[1].toolCalls)
        assertTrue(result.messages.any { it.toolTextPreview == ToolTextPreview.REQUEST_BUDGET })
        assertTrue(result.messages.any { it.role == ModelRole.TOOL && it.toolTextPreview == null })
        assertTrue(messages.zip(result.messages).all { (a, b) -> ContextSegments.sameHistoryMessage(a, b) })
        val preview = result.messages.first { it.toolTextPreview != null }
        assertFalse(
            ContextSegments.sameHistoryMessage(
                preview.copy(text = "unexpected"),
                messages.first {
                    it.toolCallId ==
                        preview.toolCallId
                },
            ),
        )
        assertEquals(result, ContextCapacity.projectRequest(result, settings))
        assertEquals(
            messages,
            ContextCapacity.projectRequest(result, ProviderContextSettings(manualWindow = 65_536)).messages,
        )
    }

    @Test fun repeatedSnapshotsKeepLatestHandlesAndCanBeReprojectedWithoutTheirSuccessor() {
        val name = ToolName("mobile_screen")
        val history =
            listOf("A", "A", "A", "B", "A").flatMapIndexed { i, state ->
                val call = calls[i].copy(name = name)
                val full = "$state " + "node$i".repeat(100)
                val observation = SnapshotObservation(state, i.toLong(), "Repeated at $i")
                val data = ToolTextDelivery(full, "preview", "turn/$i", 1, false, observation)
                listOf(
                    ModelMessage(ModelRole.ASSISTANT, "", toolCalls = listOf(call)),
                    ModelMessage(ModelRole.TOOL, full, toolCallId = call.id, toolName = name, toolTextDelivery = data),
                )
            }
        val settings = ProviderContextSettings(manualWindow = 65536)
        val projected = ContextCapacity.projectRequest(request.copy(messages = history), settings)
        assertEquals(listOf(1, 3), projected.messages.indices.filter { projected.messages[it].toolTextPreview != null })
        assertEquals(history[5], projected.messages[5])
        assertTrue(projected.messages.zip(history).all { (a, b) -> ContextSegments.sameHistoryMessage(a, b) })
        assertFalse(ContextSegments.sameHistoryMessage(projected.messages[1].copy(text = "changed"), history[1]))
        assertEquals(projected, ContextCapacity.projectRequest(projected, settings))
        val prefix = projected.copy(messages = projected.messages.take(2))
        assertEquals(history.take(2), ContextCapacity.projectRequest(prefix, settings).messages)
    }

    @Test fun reclaimedSnapshotBudgetRestoresUniqueResult() {
        val name = ToolName("mobile_screen")
        val batch = calls.take(3).mapIndexed { i, call -> if (i == 0) call else call.copy(name = name) }
        val rows =
            batch.mapIndexed { i, call ->
                val full = "result$i".repeat(950)
                val observed = if (i == 0) null else SnapshotObservation("same", i.toLong(), "Repeated $i")
                val data = ToolTextDelivery(full, "preview", "turn/$i", 0, false, observed)
                ModelMessage(ModelRole.TOOL, full, toolCallId = call.id, toolName = call.name, toolTextDelivery = data)
            }
        val input = request.copy(messages = listOf(messages.first(), messages[1].copy(toolCalls = batch)) + rows)
        val settings = ProviderContextSettings(manualWindow = 4096)
        assertTrue(input.inputTokens() + input.maxOutputTokens > settings.window)
        val result = ContextCapacity.projectRequest(input, settings)
        assertEquals(rows[0], result.messages[2])
        assertEquals(ToolTextPreview.REPEATED_SNAPSHOT, result.messages[3].toolTextPreview)
        assertEquals(rows[2], result.messages[4])
        assertNull(ContextCapacity.requestFailure(result, result.inputTokens(), settings.window))
        assertEquals(result, ContextCapacity.projectRequest(result, settings))
    }

    @Test fun currentReaderAndCurrentReferenceAreBothRequiredForAnySuggestedAction() {
        val small = ProviderContextSettings(manualWindow = 1024)
        for (unreadable in listOf(request.copy(tools = emptyList()), request.copy(readableResultRefs = emptySet()))) {
            val projected = ContextCapacity.projectRequest(unreadable, small)
            val previews = projected.messages.filter { it.role == ModelRole.TOOL }
            assertTrue(previews.all { it.toolTextPreview == ToolTextPreview.READER_UNAVAILABLE })
            assertTrue(previews.all { "Cannot read" in it.text && "tools_read_result" !in it.text })
        }
        val tooLarge = request.copy(messages = listOf(ModelMessage(ModelRole.USER, "x".repeat(20_000))) + messages)
        val projected = ContextCapacity.projectRequest(tooLarge, small)
        assertEquals(
            "CONTEXT_WINDOW_LIMIT",
            ContextCapacity.requestFailure(projected, projected.inputTokens(), small.window),
        )
    }
}
