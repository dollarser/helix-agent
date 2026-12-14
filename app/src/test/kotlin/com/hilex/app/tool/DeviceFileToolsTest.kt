package com.hilex.app.tool

import com.hilex.core.model.CancelSignal
import com.hilex.core.model.ExecutionTargetType
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolExecutorResult
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class DeviceFileToolsTest {
    private var launches = 0
    private val handoff =
        DeviceFileTools.Handoff { _, _ ->
            launches++
            ToolExecutorResult.Cancelled
        }

    private fun run(
        args: String,
        open: Boolean = false,
        cancel: Boolean = false,
    ): ToolExecutorResult =
        DeviceFileTools.executor(open, handoff).execute(
            ExecutableToolCall(
                "call",
                if (open) DeviceFileTools.OPEN else DeviceFileTools.SHARE,
                "1",
                Json.parseToJsonElement(args) as JsonObject,
                ExecutionTargetType.LOCAL_ANDROID,
                Instant.now().plusSeconds(30),
                object : CancelSignal {
                    override fun isCancelled() = cancel
                },
            ),
        )

    @Test fun rejectsRawPathsAndUrls() {
        listOf("/sdcard/test.txt", "file:///test.txt", "https://example.com/test", "content://other/file").forEach {
            assertTrue(run("""{"paths":["$it"]}""") is ToolExecutorResult.Failed)
        }
        assertEquals(0, launches)
    }

    @Test fun rejectsMixedValidAndInvalidReferences() {
        assertTrue(run("""{"paths":["scope:app:test.txt",1]}""") is ToolExecutorResult.Failed)
        assertEquals(0, launches)
    }

    @Test fun scopedReferenceReachesHandoff() {
        run("""{"paths":["scope:app:test.txt"]}""")
        assertEquals(1, launches)
    }

    @Test fun openRequiresExactlyOneFile() {
        assertTrue(run("""{"paths":["scope:app:a","scope:app:b"]}""", open = true) is ToolExecutorResult.Failed)
        assertEquals(0, launches)
    }

    @Test fun emptyAndOversizedListsRefused() {
        assertTrue(run("""{"paths":[]}""") is ToolExecutorResult.Failed)
        val paths = (1..9).joinToString(",") { "\"scope:app:$it\"" }
        assertTrue(run("""{"paths":[$paths]}""") is ToolExecutorResult.Failed)
        assertEquals(0, launches)
    }

    @Test fun cancellationDoesNotLaunch() {
        assertEquals(ToolExecutorResult.Cancelled, run("""{"paths":["scope:app:a"]}""", cancel = true))
        assertEquals(0, launches)
    }

    @Test fun acceptsTextOrFilesAndRejectsMixedPayloads() {
        for (args in listOf(
            "{}",
            """{"title":"title"}""",
            """{"text":" "}""",
            """{"text":1}""",
            """{"text":"body","paths":["scope:app:a"]}""",
            """{"paths":["scope:app:a"],"title":"title"}""",
            """{"text":"${"x".repeat(10001)}"}""",
            """{"text":"body","title":"${"x".repeat(513)}"}""",
        )) {
            assertTrue(run(args) is ToolExecutorResult.Failed)
        }
        assertEquals(0, launches)
        run("""{"text":"body","title":"subject"}""")
        run("""{"path":"scope:app:a"}""", open = true)
        assertEquals(2, launches)
    }

    @Test fun deviceDescriptorsPublishTheirOwnFields() {
        val open = DeviceFileTools.descriptor(true)
        assertEquals(open.inputSchema["required"], open.modelInputSchema["required"])
        assertEquals(
            setOf("path"),
            open.modelInputSchema
                .getValue("properties")
                .jsonObject.keys,
        )
        val model = DeviceFileTools.descriptor(false).modelInputSchema
        assertEquals(setOf("type", "properties"), model.keys)
        val fields = model.getValue("properties").jsonObject
        assertEquals(setOf("paths", "text", "title"), fields.keys)
        val paths = fields.getValue("paths").jsonObject
        assertEquals(setOf("type", "items"), paths.keys)
        assertEquals(setOf("type"), paths.getValue("items").jsonObject.keys)
        val page =
            DevicePageTool
                .descriptor()
                .modelInputSchema
                .getValue("properties")
                .jsonObject
        assertEquals(setOf("type"), page.getValue("route").jsonObject.keys)
        val status =
            DevicePermissionStatusTool
                .descriptor()
                .modelInputSchema
                .getValue("properties")
                .jsonObject
        assertEquals(setOf("type", "description"), status.getValue("permission").jsonObject.keys)
    }

    @Test fun descriptorsValidate() {
        assertEquals(DeviceFileTools.OPEN, DeviceFileTools.descriptor(true).name.value)
        assertEquals(DeviceFileTools.SHARE, DeviceFileTools.descriptor(false).name.value)
    }
}
