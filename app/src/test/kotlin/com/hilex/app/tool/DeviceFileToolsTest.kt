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
        DeviceFileTools.Handoff { _, _, _ ->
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
                DeviceFileTools.SHARE,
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

    @Test fun copiedDeviceDescriptorsPublishTheirOwnFields() {
        val handoffs = listOf(DeviceFileTools.descriptor(true), DeviceFileTools.descriptor(false))
        for (tool in handoffs) {
            val model = tool.modelInputSchema
            assertEquals(setOf("type", "properties", "required"), model.keys)
            val fields = model.getValue("properties").jsonObject
            assertEquals(setOf("paths"), fields.keys)
            val paths = fields.getValue("paths").jsonObject
            assertEquals(setOf("type", "items"), paths.keys)
            assertEquals(setOf("type"), paths.getValue("items").jsonObject.keys)
            assertEquals(tool.inputSchema["required"], model["required"])
        }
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
