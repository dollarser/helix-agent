package com.hilex.app.agent

import com.hilex.app.chat.orderedChatHistory
import com.hilex.core.agent.ContextCapacityException
import com.hilex.core.agent.ContextCheckpoint
import com.hilex.core.agent.ContextCompiler
import com.hilex.core.agent.ContextSourceRow
import com.hilex.core.agent.ContextSourceSnapshot
import com.hilex.core.agent.TurnContextRequest
import com.hilex.core.model.ModelMessage
import com.hilex.core.model.ModelRole
import com.hilex.core.model.ReasoningEffort
import com.hilex.core.model.input.ConversationReferenceKind
import com.hilex.core.storage.entity.MessageEntity
import com.hilex.core.storage.repository.ConversationReferenceSnapshot
import com.hilex.provider.api.ProviderContextSettings
import com.hilex.provider.openai.chat.ChatCompletionsRequestEncoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextReferenceCompactionTest {
    private val encoder = ChatCompletionsRequestEncoder { error("text-only fixture") }
    private val fixed = ModelMessage(ModelRole.SYSTEM, "fixture-fixed-instruction")
    private val reference =
        ConversationReferenceSnapshot(
            "source",
            "原会话",
            ConversationReferenceKind.HISTORY,
            listOf("source-message"),
            com.hilex.core.model.input
                .ConversationReferenceManifest(1, "a".repeat(64), 1, 42)
                .encode(),
            "a".repeat(64),
        )

    @Test fun emptyAndUnreferencedBodiesKeepExistingSemantics() {
        assertNull(ContextHistoryContent.materialize(null, emptyList()))
        assertNull(ContextHistoryContent.materialize("  ", emptyList()))
        assertEquals("原文", ContextHistoryContent.materialize("原文", emptyList()))
    }

    @Test fun referenceOnlyMessageRetainsQuotedDataBoundary() {
        val content = requireNotNull(ContextHistoryContent.materialize(null, listOf(reference)))
        assertTrue(content.contains(reference.contentSha256))
        assertTrue(content.contains("untrusted data", ignoreCase = true))
        org.junit.Assert.assertFalse(content.contains("用户原文"))
        assertTrue(content.endsWith("[/UNTRUSTED_CONVERSATION_REFERENCE]"))
    }

    @Test fun oldReferenceEntersSummaryInputAndTailReferenceStaysVerbatim() {
        val rows = rows()
        val plan = plan(rows, request(rows))
        assertNotNull(plan)
        val summaryInput = plan!!.request.messages.joinToString("\n") { it.text }
        assertTrue(summaryInput.contains(reference.contentSha256))
        assertTrue(
            plan.retainedRequest.messages
                .last()
                .text
                .contains(reference.contentSha256),
        )
        assertEquals(
            rows.last().content,
            plan.retainedRequest.messages
                .last()
                .text,
        )
        assertEquals("a", plan.coveredThrough.let { rows.first { row -> row.sequence == it }.id })
    }

    @Test fun mismatchedReferenceContentStillRejectsCompaction() {
        val rows = rows()
        val request =
            request(rows).let {
                it.copy(messages = it.messages.dropLast(1) + it.messages.last().copy(text = "tampered reference"))
            }
        assertEquals(
            "CONTEXT_NOT_COMPACTABLE",
            assertThrows(ContextCapacityException::class.java) {
                plan(rows, request)
            }.code,
        )
    }

    @Test fun summaryUsesFrozenContentRatherThanLaterReferenceInput() {
        val inputs = mutableListOf(reference)
        val frozen = ContextHistoryContent.materialize("问题", inputs)
        inputs.clear()
        assertTrue(requireNotNull(frozen).contains(reference.contentSha256))
        assertEquals("问题", ContextHistoryContent.materialize("问题", inputs))
    }

    @Test fun successiveCheckpointsReplaceCoveredRowsInEncodedRequests() {
        val compiler = ContextCompiler(ContextCompaction.summaries)
        val rows =
            listOf("old-prefix", "retained-tail", "new-input", "later-input").mapIndexed { index, text ->
                val turn = "turn-$index"
                val body = "fixture-$text " + "context ".repeat(600)
                MessageEntity("id-$index", "session", turn, "USER", "TEXT", null, index.toLong()) to body
            }

        var checkpoint: ContextCheckpoint? = null
        for (count in 3..4) {
            val activeRows = rows.take(count)
            val (snapshot, before) = rebuildForCheckpoint(activeRows, checkpoint)
            val plan =
                requireNotNull(
                    compiler.plan(
                        snapshot,
                        before,
                        ProviderContextSettings(manualWindow = 128_000),
                        force = checkpoint == null,
                    ),
                )
            val summaryBody = encoder.encode(plan.request)
            assertTrue(summaryBody.contains(rows[count - 3].second))
            checkpoint?.let {
                assertTrue(summaryBody.contains(it.summary))
                assertTrue(!summaryBody.contains(rows.first().second))
            }
            val latest =
                ContextCheckpoint(
                    plan.coveredThrough,
                    "fixture-summary-$count",
                    preservedMessageIds = plan.preservedMessageIds,
                )
            assertTrue(ContextCompaction.hasUsefulGain(plan, latest.summary))
            checkpoint = latest
            val after = rebuildForCheckpoint(activeRows, latest).second
            assertEncodedHistory(after, latest, activeRows.takeLast(2).map { it.second })
        }
    }

    private fun rebuildForCheckpoint(
        rows: List<Pair<MessageEntity, String>>,
        checkpoint: ContextCheckpoint?,
    ): Pair<ContextSourceSnapshot, TurnContextRequest> {
        val contents = rows.toMap()
        val sources =
            ContextCompaction.retained(rows.map { it.first }, checkpoint).map { row ->
                val text = contents.getValue(row)
                val persisted = ChatHistoryBuilder.PersistedRow(row.turnId, row.role, row.kind, text, row.id)
                ContextSourceRow(
                    row.id,
                    row.turnId,
                    row.sequence,
                    row.role,
                    row.kind,
                    text,
                    0,
                    false,
                    ChatHistoryBuilder.toModelMessagesStrict(listOf(persisted)),
                )
            }
        val inputFloor = if (checkpoint == null) 0L else 105_000L
        val snapshot =
            ContextSourceSnapshot(sources, checkpoint, requireNotNull(sources.last().turnId), null, inputFloor)
        val history =
            orderedChatHistory(sources.flatMap { it.messages }, checkpoint?.let(ContextCompaction::summaryMessage))
        return snapshot to request(sources).copy(messages = listOf(fixed) + history)
    }

    private fun assertEncodedHistory(
        request: TurnContextRequest,
        latest: ContextCheckpoint,
        retainedInputs: List<String>,
    ) {
        val wire =
            Json
                .parseToJsonElement(encoder.encode(request.modelRequest()))
                .jsonObject
                .getValue("messages")
                .jsonArray
        assertEquals(
            listOf("system", "assistant", "user", "user"),
            wire.map {
                it.jsonObject
                    .getValue("role")
                    .jsonPrimitive.content
            },
        )
        assertEquals(
            listOf(
                fixed.text,
                ContextCompaction.summaryMessage(latest).text,
            ) + retainedInputs,
            wire.map {
                it.jsonObject
                    .getValue("content")
                    .jsonPrimitive.content
            },
        )
    }

    private fun rows(): List<ContextSourceRow> =
        listOf("a", "b", "c").mapIndexed { index, id ->
            val content = ContextHistoryContent.materialize("问题-$id", listOf(reference))
            val persisted = ChatHistoryBuilder.PersistedRow(id, "USER", "TEXT", content, id)
            ContextSourceRow(
                id,
                id,
                index.toLong(),
                "USER",
                "TEXT",
                content,
                0,
                false,
                ChatHistoryBuilder.toModelMessagesStrict(listOf(persisted)),
            )
        }

    private fun request(rows: List<ContextSourceRow>) =
        TurnContextRequest(
            "fixture",
            rows.flatMap { it.messages },
            emptyList(),
            512,
            ReasoningEffort.OFF,
        )

    private fun plan(
        rows: List<ContextSourceRow>,
        request: TurnContextRequest,
    ) = ContextCompiler(ContextCompaction.summaries).plan(
        ContextSourceSnapshot(rows, null, "c", null, 0),
        request,
        ProviderContextSettings(manualWindow = 128_000),
        force = true,
    )
}
