package com.hilex.app.chat

import android.database.sqlite.SQLiteDatabase
import android.os.Bundle
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.agent.ChatHistoryBuilder
import com.hilex.core.agent.ContextCapacity
import com.hilex.core.agent.ModelInputEstimate
import com.hilex.core.agent.TurnContextRequest
import com.hilex.core.model.ModelMessage
import com.hilex.core.model.ModelRole
import com.hilex.core.model.ReasoningEffort
import com.hilex.core.model.ToolTextPreview
import com.hilex.core.storage.content.ContentRef
import com.hilex.core.storage.content.FileContentStore
import com.hilex.provider.api.ProviderContextSettings
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class RepeatedSnapshotReplayDeviceTest {
    @Test
    fun repeatedThenChangedObservation() {
        val rows =
            listOf("first", "second", "third").mapIndexed { index, id ->
                val node = JSONObject().put("token", id).put("text", "a".repeat(300) + if (index == 2) "b" else "")
                val page =
                    JSONObject()
                        .put("status", "SUCCESS")
                        .put("truncated", false)
                        .put("returnedNodeCount", 1)
                        .put("capturedNodeCount", 1)
                        .put("nodes", JSONArray().put(node))
                        .put("backend", "accessibility")
                        .put("packageName", "example.fixture")
                        .put("windowId", 7)
                        .put("generation", 1)
                        .put("observedAtMillis", index + 1)
                val result =
                    JSONObject()
                        .put("id", id)
                        .put("tool", "mobile_screen")
                        .put("status", "SUCCEEDED")
                        .put("summary", page.toString())
                        .put("inlineLimited", false)
                        .put("callRef", "turn/$id")
                        .put("executorPayloadTruncated", false)
                ChatHistoryBuilder.PersistedRow("turn", "TOOL", "TOOL_RESULT", result.toString(), id)
            }
        verifyProjection(ChatHistoryBuilder.toModelMessagesStrict(rows), setOf(0))
    }

    @Test
    fun selectedLocalRequest() {
        val args = InstrumentationRegistry.getArguments()
        val selector = args.getString("snapshotInputTokens")
        assumeTrue(selector != null)
        val inputTokens = requireNotNull(selector).toLong()
        val expectedHistory = requireNotNull(args.getString("snapshotHistoryTokens")).toLong()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = FileContentStore(File(context.filesDir, "helix-content"))
        val db =
            SQLiteDatabase.openDatabase(
                context.getDatabasePath("helix.db").path,
                null,
                SQLiteDatabase.OPEN_READONLY,
            )
        db.use {
            val manifest =
                db
                    .rawQuery(
                        "SELECT requestManifest FROM model_calls WHERE state='COMPLETED' AND " +
                            "json_extract(usage,'$.inputTokens')=CAST(? AS INTEGER) AND " +
                            "json_extract(budgetRequest,'$.history')=CAST(? AS INTEGER)",
                        arrayOf(inputTokens.toString(), expectedHistory.toString()),
                    ).use { cursor ->
                        check(cursor.count == 1 && cursor.moveToFirst()) { "Expected one matching completed request" }
                        JSONObject(cursor.getString(0))
                    }
            check(!manifest.optBoolean("tr"))
            val snapshotCount = inlineSnapshotCount(manifest)
            val before = readHistory(db, store, manifest.getJSONArray("m"))
            val indices = before.indices.filter { before[it].toolName?.value == "mobile_screen" }
            assertEquals(requireNotNull(args.getString("snapshotCount")).toInt(), indices.size)
            assertEquals(indices.size, snapshotCount)
            assertEquals(expectedHistory, history(before))
            val ordinals = requireNotNull(args.getString("snapshotRepeatedOrdinals"))
            val affected =
                if (ordinals ==
                    "none"
                ) {
                    emptySet()
                } else {
                    ordinals.split(',').map { indices[it.toInt() - 1] }.toSet()
                }
            val after = verifyProjection(before, affected)

            fun bodyBytes(rows: List<ModelMessage>) = affected.sumOf { rows[it].text.toByteArray().size }
            val metrics =
                "historyBytes=${bytes(before)}->${bytes(after)} historyTokens=${history(before)}->${history(after)} " +
                    "changedBodyBytes=${bodyBytes(before)}->${bodyBytes(after)}"
            InstrumentationRegistry.getInstrumentation().sendStatus(
                0,
                Bundle().apply { putString("snapshotMetrics", metrics) },
            )
        }
    }

    private fun inlineSnapshotCount(manifest: JSONObject): Int {
        val deliveries = manifest.getJSONArray("delivery")
        val written =
            (0 until deliveries.length()).map(deliveries::getJSONObject).last {
                it.getString("stage") ==
                    "BODY_WRITTEN"
            }
        val results = written.getJSONArray("results")
        val snapshots =
            (0 until results.length()).map(results::getJSONObject).filter {
                it.getString("tool") ==
                    "mobile_screen"
            }
        check(snapshots.all { it.getString("text") == "INLINE" && it.getInt("images") == 0 && !it.has("omitted") })
        return snapshots.size
    }

    private fun readHistory(
        db: SQLiteDatabase,
        store: FileContentStore,
        refs: JSONArray,
    ): List<ModelMessage> {
        val rows =
            (0 until refs.length()).map { index ->
                val id = refs.getJSONArray(index).getString(0)
                val sql = "SELECT turnId,role,kind,contentRef FROM messages WHERE id=?"
                db.rawQuery(sql, arrayOf(id)).use { cursor ->
                    check(cursor.moveToFirst())
                    val content = store.read(ContentRef.parse(cursor.getString(3)))
                    ChatHistoryBuilder.PersistedRow(
                        cursor.getString(0),
                        cursor.getString(1),
                        cursor.getString(2),
                        content,
                        id,
                    )
                }
            }
        return ChatHistoryBuilder.toModelMessagesStrict(rows)
    }

    private fun verifyProjection(
        before: List<ModelMessage>,
        changed: Set<Int>,
    ): List<ModelMessage> {
        val request = TurnContextRequest("offline", before, emptyList(), 16_384, ReasoningEffort.OFF)
        val after = ContextCapacity.projectRequest(request, ProviderContextSettings()).messages
        assertEquals(before.size, after.size)
        assertEquals(
            changed,
            after.indices.filter { after[it].toolTextPreview == ToolTextPreview.REPEATED_SNAPSHOT }.toSet(),
        )
        for (index in before.indices) {
            val original = before[index]
            val projected = after[index]
            if (index in changed) {
                assertTrue(projected.text.length < original.text.length)
                assertTrue(projected.copy(text = original.text, toolTextPreview = original.toolTextPreview) == original)
            } else {
                assertTrue("Unexpected change at index $index", original == projected)
            }
        }
        return after
    }

    private fun bytes(messages: List<ModelMessage>): Long =
        messages.filter { it.role != ModelRole.SYSTEM }.sumOf { message ->
            message.modelText
                .toByteArray()
                .size
                .toLong() + message.toolCalls.sumOf { it.argumentsJson.toByteArray().size }
        }

    private fun history(messages: List<ModelMessage>): Long = ModelInputEstimate.of(messages, emptyList()).history
}
