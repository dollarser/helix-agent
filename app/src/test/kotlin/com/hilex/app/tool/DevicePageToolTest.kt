package com.hilex.app.tool

import com.hilex.core.model.CancelSignal
import com.hilex.core.model.ExecutionTargetType
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolExecutorResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean

class DevicePageToolTest {
    private fun run(
        route: String,
        session: String? = null,
        cancelled: AtomicBoolean = AtomicBoolean(),
        deadline: Instant = Instant.now().plusSeconds(5),
    ) = DevicePageTool.executor().execute(
        ExecutableToolCall(
            "call",
            DevicePageTool.NAME,
            "1",
            buildJsonObject { put("route", JsonPrimitive(route)) },
            ExecutionTargetType.LOCAL_ANDROID,
            deadline,
            object : CancelSignal {
                override fun isCancelled() = cancelled.get()
            },
            sessionId = session,
        ),
    )

    private suspend fun pending() = withTimeout(3000) { DevicePageTool.pending.filterNotNull().first() }

    @Test fun closedRouteIsTheOnlyModelArgument() {
        val descriptor = DevicePageTool.descriptor()
        assertEquals("hilex_open_page", descriptor.name.value)
        assertEquals(
            setOf("route"),
            descriptor.modelInputSchema
                .getValue("properties")
                .jsonObject.keys,
        )
        assertEquals(com.hilex.app.ui.SETTINGS_PERMISSIONS_ROUTE, DevicePageTool.routes["permissions"])
        assertEquals(com.hilex.app.ui.SETTINGS_SYSTEM_PERMISSIONS_ROUTE, DevicePageTool.routes["systemPermissions"])
        assertEquals(com.hilex.app.ui.CONVERSATION_SETTINGS_ROUTE, DevicePageTool.routes["session"])
        assertTrue(run("settings/deleteAccount") is ToolExecutorResult.Failed)
        assertTrue(run("session") is ToolExecutorResult.Failed)
        assertEquals(ToolExecutorResult.Cancelled, run("models", cancelled = AtomicBoolean(true)))
        assertEquals(ToolExecutorResult.TimedOut, run("models", deadline = Instant.EPOCH))
        assertNull(DevicePageTool.pending.value)
    }

    @Test fun waitsForCallingSessionAndProtectsPendingRequest() =
        runBlocking {
            val result = async(Dispatchers.IO) { run("session", "original") }
            val request = pending()
            assertTrue(request.claim())
            assertFalse(request.claim())
            assertFalse(request.observe(request.route, "other"))
            assertFalse(request.observe("settings", "original"))
            assertFalse(result.isCompleted)
            assertTrue(run("models") is ToolExecutorResult.Failed)
            request.finish(request.observe(request.route, "original"))
            val output = (result.await() as ToolExecutorResult.Completed).output.jsonObject
            assertEquals(JsonPrimitive("opened"), output["status"])
            assertEquals(JsonPrimitive(request.route), output["lastRoute"])
            assertNull(DevicePageTool.pending.value)
        }

    @Test fun interruptedRequestCannotCompleteIdenticalRetry() =
        runBlocking {
            val cancel = AtomicBoolean()
            val first = async(Dispatchers.IO) { run("models", cancelled = cancel) }
            val previous = pending()
            previous.observe("settings", null)
            cancel.set(true)
            assertTrue(first.await() is ToolExecutorResult.CancelledWithEffectTruth)
            val next = async(Dispatchers.IO) { run("models") }
            val request = pending()
            previous.finish(true)
            assertFalse(next.isCompleted)
            request.observe("sessions", null)
            request.finish()
            val output = (next.await() as ToolExecutorResult.FailedWithOutput).output.jsonObject
            assertEquals(JsonPrimitive("navigation-requested"), output["status"])
            assertEquals(JsonPrimitive("sessions"), output["lastRoute"])
        }

    @Test fun noHostExpiresWithoutLeavingWorkForALaterHost() {
        val result = run("models", deadline = Instant.now().plusMillis(500)) as ToolExecutorResult.FailedWithOutput
        assertEquals(JsonPrimitive("unknown"), result.output.jsonObject["lastRoute"])
        assertNull(DevicePageTool.pending.value)
    }
}
