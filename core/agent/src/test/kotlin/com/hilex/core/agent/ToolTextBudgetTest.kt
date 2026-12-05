package com.hilex.core.agent

import com.hilex.core.model.AssistantToolCall
import com.hilex.core.model.ModelMessage
import com.hilex.core.model.ModelRole
import com.hilex.core.model.ModelToolSchema
import com.hilex.core.model.ReasoningEffort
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
