package com.hilex.app.proot

import com.hilex.tools.framework.ToolSchemaValidation
import com.hilex.tools.framework.ToolSchemaValidator
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ProotLogToolTest {
    private val text = "日志😀".repeat(2000)

    @Test fun unicodePagesRestoreTheSnapshotAndCanBeRetried() {
        val restored = StringBuilder()
        var cursor: String? = null
        do {
            val page = ProotLogTool.page("t/c", "saved", "stdout", text, cursor)
            assertEquals(setOf("offset", "content", "totalCharacters"), page.keys - "nextCursor")
            assertEquals(page, ProotLogTool.page("t/c", "saved", "stdout", text, cursor))
            restored.append(page.getValue("content").jsonPrimitive.content)
            cursor = page["nextCursor"]?.jsonPrimitive?.content
        } while (cursor != null)
        assertEquals(text, restored.toString())
        for (singlePage in listOf("", "😀".repeat(2048))) {
            assertFalse("nextCursor" in ProotLogTool.page("t/c", "saved", "stdout", singlePage, null))
        }
    }

    @Test fun cursorRejectsDifferentCallSourceStreamVersionOrPosition() {
        val cursor =
            ProotLogTool
                .page("t/c", "live", "stderr", text, null)
                .getValue("nextCursor")
                .jsonPrimitive.content

        fun rejects(
            reference: String = "t/c",
            source: String = "live",
            stream: String = "stderr",
            snapshot: String = text,
            token: String = cursor,
        ) = assertThrows(IllegalArgumentException::class.java) {
            ProotLogTool.page(reference, source, stream, snapshot, token)
        }
        rejects(reference = "t/other")
        rejects(source = "saved")
        rejects(stream = "stdout")
        rejects(snapshot = text + "more")
        rejects(snapshot = text.dropLast(1))
        rejects(token = "4096." + cursor.substringAfter('.'))
        rejects(token = "2048")
    }

    @Test fun schemaRequiresIssuedCursorForContinuation() {
        val schema = ProotLogTool.descriptor().inputSchema
        val first =
            mapOf(
                "logRef" to "t/c",
                "source" to "saved",
                "stream" to "stdout",
            ).mapValues { JsonPrimitive(it.value) }
        val cursor = ProotLogTool.page("t/c", "saved", "stdout", text, null).getValue("nextCursor")
        assertEquals(ToolSchemaValidation.Valid, ToolSchemaValidator.validate(schema, JsonObject(first)))
        assertEquals(
            ToolSchemaValidation.Valid,
            ToolSchemaValidator.validate(
                schema,
                JsonObject(first + ("cursor" to cursor)),
            ),
        )
        for (invalid in listOf(
            "cursor" to JsonPrimitive(""),
            "offset" to JsonPrimitive(2048),
            "contentHash" to JsonPrimitive("0".repeat(64)),
        )) {
            assertTrue(
                ToolSchemaValidator.validate(schema, JsonObject(first + invalid)) is ToolSchemaValidation.Invalid,
            )
        }
    }
}
