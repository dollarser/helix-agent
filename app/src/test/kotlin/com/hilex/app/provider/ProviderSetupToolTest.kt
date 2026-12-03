package com.hilex.app.provider

import com.helix.core.model.CancelSignal
import com.helix.core.model.ExecutionTargetType
import com.helix.core.model.ProviderProtocol
import com.helix.tools.framework.ExecutableToolCall
import com.helix.tools.framework.ToolExecutorResult
import com.helix.tools.framework.ToolSchemaValidation
import com.helix.tools.framework.ToolSchemaValidator
import com.hilex.app.tool.DevicePageTool
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class ProviderSetupToolTest {
    private val available = listOf("subscription-codex", "subscription-claude")

    @After fun clearNavigation() {
        DevicePageTool.pending.value = null
    }

    @Test fun publicConfigurationStaysOutOfRouteAndResult() {
        val result =
            execute(
                """{"kind":"custom","protocol":"OPENAI_RESPONSES","name":"task-api (QA)",""" +
                    """"endpoint":"https://lab.test/%76%31","model":"org/task-model@latest"}""",
            )
        assertEquals(
            Json.parseToJsonElement("""{"status":"navigation-requested"}"""),
            (result as ToolExecutorResult.Completed).output,
        )
        val request = requireNotNull(DevicePageTool.pending.value)
        assertEquals("models?setupId=${java.util.UUID.fromString(request.id)}", request.route)
        assertEquals(
            ProviderSetup.Custom(
                ProviderProtocol.OPENAI_RESPONSES,
                "task-api (QA)",
                "https://lab.test/%76%31",
                "org/task-model@latest",
            ),
            request.providerSetup,
        )
    }

    @Test fun rejectsCredentialsInvalidUrlsAndMixedModesWithoutQueuing() {
        listOf(
            """{"kind":"custom","apiKey":"fixture"}""",
            """{"kind":"custom","headers":{}}""",
            """{"kind":"custom","endpoint":"https://user:pass@example.test"}""",
            """{"kind":"custom","endpoint":"https://example.test/v1?token=fixture"}""",
            """{"kind":"custom","endpoint":"https://example.test/v1#fragment"}""",
            """{"kind":"custom","model":"sk-dummyfixture"}""",
            """{"kind":"custom","protocol":null}""",
            """{"kind":"subscription","subscription":"subscription-claude","model":"model"}""",
            """{"kind":"subscription","subscription":"unknown"}""",
            """{"kind":"subscription","loginToken":"fixture"}""",
        ).forEach { assertTrue(execute(it) is ToolExecutorResult.Failed) }
        assertNull(DevicePageTool.pending.value)
    }

    @Test fun cancellationDeadlineAndOccupiedNavigationNeverPublish() {
        val minimal = """{"kind":"custom"}"""
        assertEquals(ToolExecutorResult.Cancelled, execute(minimal, cancelled = true))
        assertEquals(ToolExecutorResult.TimedOut, execute(minimal, deadline = Instant.EPOCH))
        assertNull(DevicePageTool.pending.value)
        val existing = DevicePageTool.Request("other", "settings")
        DevicePageTool.pending.value = existing
        assertTrue(execute(minimal) is ToolExecutorResult.Failed)
        assertEquals(existing, DevicePageTool.pending.value)
    }

    @Test fun subscriptionEntryIsExactAndChannelBound() {
        val args = """{"kind":"subscription","subscription":"subscription-claude"}"""
        assertTrue(execute(args) is ToolExecutorResult.Completed)
        assertEquals(ProviderSetup.Subscription("subscription-claude"), DevicePageTool.pending.value?.providerSetup)
        val input = Json.parseToJsonElement(args).jsonObject
        assertNull(ProviderSetupTool.parse(input, emptyList()))
        assertTrue(
            ToolSchemaValidator.validate(
                ProviderSetupTool.descriptor(emptyList()).inputSchema,
                input,
            ) is ToolSchemaValidation.Invalid,
        )
        assertEquals(
            ToolSchemaValidation.Valid,
            ToolSchemaValidator.validate(ProviderSetupTool.descriptor(available).inputSchema, input),
        )
    }

    private fun execute(
        args: String,
        cancelled: Boolean = false,
        deadline: Instant = Instant.now().plusSeconds(30),
    ) = ProviderSetupTool.executor(available).execute(
        ExecutableToolCall(
            "call",
            ProviderSetupTool.NAME,
            "1",
            Json.parseToJsonElement(args).jsonObject,
            ExecutionTargetType.LOCAL_ANDROID,
            deadline,
            object : CancelSignal {
                override fun isCancelled() = cancelled
            },
        ),
    )
}
