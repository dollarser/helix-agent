package com.hilex.app.reminder

import com.hilex.core.model.CancelSignal
import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.storage.reminder.LocalReminder
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolExecutorResult
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class DeviceReminderToolsTest {
    private val backend = Fake()
    private val access = DeviceReminderTools.Access(backend)

    private fun call(
        name: String,
        args: String = "{}",
        session: String = "a",
        cancelled: Boolean = false,
    ) = access.execute(
        name,
        ExecutableToolCall(
            "call",
            name,
            "1",
            Json.parseToJsonElement(args) as JsonObject,
            ExecutionTargetType.LOCAL_ANDROID,
            Instant.now().plusSeconds(30),
            object : CancelSignal {
                override fun isCancelled() = cancelled
            },
            sessionId = session,
            turnId = "turn",
        ),
    )

    @Test fun listReflectsCurrentTimedRecordsAndNotificationStatus() {
        backend.item = backend.item.copy(scheduling = "NOTIFICATIONS_OFF")
        val result = call(DeviceReminderTools.LIST) as ToolExecutorResult.Completed
        val row =
            result.output.jsonObject
                .getValue("items")
                .jsonArray
                .single()
                .jsonObject
        assertEquals("NOTIFICATIONS_OFF", row.getValue("scheduling").jsonPrimitive.content)
        backend.item = backend.item.copy(localTime = "")
        val updated = call(DeviceReminderTools.LIST) as ToolExecutorResult.Completed
        assertTrue(
            updated.output.jsonObject
                .getValue("items")
                .jsonArray
                .isEmpty(),
        )
        assertTrue(call(DeviceReminderTools.CANCEL, """{"id":"one"}""") is ToolExecutorResult.Failed)
        assertEquals(0, backend.cancellations)
    }

    @Test fun cancelRequiresList() {
        assertTrue(call(DeviceReminderTools.CANCEL, """{"id":"one"}""") is ToolExecutorResult.Failed)
        assertEquals(0, backend.cancellations)
    }

    @Test fun cancelRequiresOnlyId() {
        val input = DeviceReminderTools.descriptor(DeviceReminderTools.CANCEL).inputSchema
        assertEquals(setOf("id"), input.getValue("properties").jsonObject.keys)
        assertEquals(Json.parseToJsonElement("""["id"]"""), input.getValue("required"))
    }

    @Test fun listedIdCanBeCancelled() {
        call(DeviceReminderTools.LIST)
        val result = call(DeviceReminderTools.CANCEL, """{"id":"one"}""") as ToolExecutorResult.Completed
        assertEquals(
            "one",
            result.output.jsonObject
                .getValue("id")
                .jsonPrimitive.content,
        )
        assertEquals(
            "cancelled",
            result.output.jsonObject
                .getValue("status")
                .jsonPrimitive.content,
        )
        assertEquals(1, backend.cancellations)
        assertTrue(call(DeviceReminderTools.CANCEL, """{"id":"one"}""") is ToolExecutorResult.Failed)
    }

    @Test fun listCannotAuthorizeOtherSession() {
        call(DeviceReminderTools.LIST)
        assertTrue(
            call(
                DeviceReminderTools.CANCEL,
                """{"id":"one"}""",
                session = "b",
            ) is ToolExecutorResult.Failed,
        )
        assertEquals(0, backend.cancellations)
    }

    @Test fun editedReminderCanBeCancelledByListedId() {
        call(DeviceReminderTools.LIST)
        backend.item = backend.item.copy(revision = 2)
        assertTrue(call(DeviceReminderTools.CANCEL, """{"id":"one"}""") is ToolExecutorResult.Completed)
        assertEquals(1, backend.cancellations)
    }

    @Test fun cancelledCreateDoesNotSave() {
        assertEquals(
            ToolExecutorResult.Cancelled,
            call(
                DeviceReminderTools.CREATE,
                """{"time":"2030-01-01T09:00:00+08:00","label":"Test"}""",
                cancelled = true,
            ),
        )
        assertEquals(0, backend.saves)
    }

    @Test fun timeMustHaveOffsetAndLabel() {
        assertTrue(
            call(
                DeviceReminderTools.CREATE,
                """{"time":"2030-01-01T09:00:00","label":"Test"}""",
            ) is ToolExecutorResult.Failed,
        )
        assertEquals(0, backend.saves)
    }

    @Test fun createKeepsOffsetAndReportsScheduling() {
        val result =
            call(
                DeviceReminderTools.CREATE,
                """{"time":"2030-01-01T09:00:00+08:00","label":"Test"}""",
            ) as ToolExecutorResult.Completed
        val row =
            result.output.jsonObject
                .getValue("items")
                .jsonArray
                .single()
                .jsonObject
        assertEquals(
            "saved",
            result.output.jsonObject
                .getValue("status")
                .jsonPrimitive.content,
        )
        assertEquals(backend.item.id, row.getValue("id").jsonPrimitive.content)
        assertEquals("APPROXIMATE", row.getValue("scheduling").jsonPrimitive.content)
        assertEquals("+08:00", backend.item.zone)
    }

    @Test fun createIdentityIsBoundToSession() {
        val args = """{"time":"2030-01-01T09:00:00+08:00","label":"Test"}"""
        call(DeviceReminderTools.CREATE, args)
        val first = backend.item.id
        call(DeviceReminderTools.CREATE, args)
        assertEquals(first, backend.item.id)
        call(DeviceReminderTools.CREATE, args, session = "b")
        assertNotEquals(first, backend.item.id)
    }

    @Test fun backendFailureIsNotSuccess() {
        backend.fail = true
        assertTrue(call(DeviceReminderTools.LIST) is ToolExecutorResult.Failed)
    }

    @Test fun rejectsPastTimeBeforeSaving() {
        val result = call(DeviceReminderTools.CREATE, """{"time":"2000-01-01T09:00Z","label":"Past"}""")
        assertTrue(result is ToolExecutorResult.Failed)
        assertEquals(0, backend.saves)
    }

    @Test fun committedChangesSurviveSchedulingAndCleanupFailures() {
        backend.projectionFails = true
        val create =
            call(
                DeviceReminderTools.CREATE,
                """{"time":"2030-01-01T09:00:00+08:00","label":"Test"}""",
            ) as ToolExecutorResult.FailedWithOutput
        val output = create.output.jsonObject
        assertEquals("saved-scheduling-incomplete", output.getValue("status").jsonPrimitive.content)
        val row =
            output
                .getValue("items")
                .jsonArray
                .single()
                .jsonObject
        assertTrue(
            row
                .getValue("id")
                .jsonPrimitive.content
                .isNotBlank(),
        )
        assertEquals("PENDING", row.getValue("scheduling").jsonPrimitive.content)
        call(DeviceReminderTools.LIST)
        val cancel = call(DeviceReminderTools.CANCEL, """{"id":"one"}""") as ToolExecutorResult.FailedWithOutput
        assertEquals(
            "one",
            cancel.output.jsonObject
                .getValue("id")
                .jsonPrimitive.content,
        )
        assertEquals(
            "cancelled-cleanup-incomplete",
            cancel.output.jsonObject
                .getValue("status")
                .jsonPrimitive.content,
        )
    }

    @Test fun descriptorsValidateAndSeparateReadFromMutation() {
        assertEquals("hilex_create_reminder", DeviceReminderTools.CREATE)
        assertEquals("hilex_list_reminders", DeviceReminderTools.LIST)
        assertEquals("hilex_cancel_reminder", DeviceReminderTools.CANCEL)
        listOf(DeviceReminderTools.CREATE, DeviceReminderTools.LIST, DeviceReminderTools.CANCEL).forEach {
            assertEquals(it, DeviceReminderTools.descriptor(it).name.value)
        }
    }

    private class Fake : DeviceReminderTools.Backend {
        var item = LocalReminder("one", "Test", "", "2030-01-01T09:00", "+08:00", "ONCE", false, 1)
        var saves = 0
        var cancellations = 0
        var fail = false
        var projectionFails = false

        override suspend fun list(): List<LocalReminder> {
            check(!fail)
            return listOf(item)
        }

        override suspend fun save(reminder: LocalReminder): LocalReminder {
            saves++
            if (projectionFails) throw ReminderService.ProjectionFailure(reminder, IllegalStateException())
            item = reminder.copy(revision = 1, scheduling = "APPROXIMATE")
            return item
        }

        override suspend fun cancel(id: String): Boolean {
            if (item.id != id || item.state != "ACTIVE") return false
            cancellations++
            item = item.copy(state = "CANCELLED")
            if (projectionFails) throw ReminderService.ProjectionFailure(item, IllegalStateException())
            return true
        }
    }
}
