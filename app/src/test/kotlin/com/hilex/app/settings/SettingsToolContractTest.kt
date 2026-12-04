package com.hilex.app.settings

import com.hilex.app.provider.ConnectionTestStatus
import com.hilex.app.provider.ProviderModelSelection
import com.hilex.app.provider.ProviderRowUi
import com.hilex.core.model.CancelSignal
import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.ProviderResidence
import com.hilex.core.model.ToolName
import com.hilex.provider.api.CapabilitySource
import com.hilex.provider.api.ProviderCapabilities
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolExecutorResult
import com.hilex.tools.framework.ToolRegistry
import com.hilex.tools.framework.ToolSchemaValidation
import com.hilex.tools.framework.ToolSchemaValidator
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class SettingsToolContractTest {
    private fun call(
        args: String = "{}",
        cancelled: Boolean = false,
        expired: Boolean = false,
    ) = ExecutableToolCall(
        "call",
        "settings_inspect",
        "1",
        Json.parseToJsonElement(args) as JsonObject,
        ExecutionTargetType.LOCAL_ANDROID,
        if (expired) Instant.EPOCH else Instant.now().plusSeconds(30),
        object : CancelSignal {
            override fun isCancelled() = cancelled
        },
    )

    @Test fun registryHasOnlySeparatedInspectAndApplyEntries() {
        val registry = ToolRegistry()
        HelixSettingsTool.register(registry) { error("Registration must not access the app") }
        assertEquals(setOf("settings_inspect", "settings_apply"), registry.all().map { it.name.value }.toSet())
        assertNull(registry.resolveLatest(ToolName("helix_settings")))
        assertNull(registry.resolveLatest(ToolName("helix_settings_apply")))
    }

    @Test fun obsoleteProposalAndMutationArgsNeverReachApp() {
        val executor = HelixSettingsTool.executor { error("Invalid inspection must not access the app") }
        for (args in listOf("""{"action":"propose"}""", """{"mode":"ACT"}""", """{"page":"models"}""")) {
            assertTrue(executor.execute(call(args)) is ToolExecutorResult.Failed)
            assertTrue(
                ToolSchemaValidator.validate(
                    HelixSettingsTool.descriptor().inputSchema,
                    Json.parseToJsonElement(args),
                ) is ToolSchemaValidation.Invalid,
            )
        }
    }

    @Test fun staleAndCancelledInspectionNeverReachApp() {
        val executor = HelixSettingsTool.executor { error("Stale inspection must not access the app") }
        assertEquals(ToolExecutorResult.Cancelled, executor.execute(call(cancelled = true)))
        assertEquals(ToolExecutorResult.TimedOut, executor.execute(call(expired = true)))
    }

    @Test fun inspectListsSelectableModelsAndBoundsTheWholeResult() {
        val caps = ProviderCapabilities(true, false, false, false, false, false, null, CapabilitySource.CONNECTION_ONLY)
        val models = (1..45).map { "model-$it" }
        val row =
            ProviderRowUi(
                id = "provider",
                displayName = "Provider",
                protocol = null,
                origin = "local",
                residence = ProviderResidence.PUBLIC_CLOUD,
                model = "unselected-default",
                hasKey = false,
                isCleartext = false,
                status = ConnectionTestStatus.Passed(1, caps),
                capabilities = caps,
                backendModels = models,
                modelSelection = ProviderModelSelection(models, configured = true),
            )
        val options = HelixSettingsTool.selectableModels(listOf(row))
        assertEquals(
            models.take(40),
            options.map {
                it.jsonObject
                    .getValue("model")
                    .jsonPrimitive.content
            },
        )
    }

    @Test fun applyAcceptsExplicitProviderAndModelTogetherWithFutureControls() {
        val settings =
            Json.parseToJsonElement("""{"mode":"PLAN","providerId":"configured","model":"model-a","reasoning":"OFF"}""")
        val result = ToolSchemaValidator.validate(HelixSettingsApplyTool.descriptor().inputSchema, settings)
        assertEquals(ToolSchemaValidation.Valid, result)
    }

    @Test fun modelCannotSupplyExecutionAuthorityOrGrantThroughSettings() {
        for (field in listOf("sessionId", "toolCallId", "profile", "permission", "approved")) {
            val arguments = Json.parseToJsonElement("""{"mode":"ACT","$field":"requested"}""")
            assertTrue(
                ToolSchemaValidator.validate(HelixSettingsApplyTool.descriptor().inputSchema, arguments)
                    is ToolSchemaValidation.Invalid,
            )
        }
    }

    @Test fun applyResultRequiresAppliedAndFutureInputBoundary() {
        assertEquals(
            ToolSchemaValidation.Valid,
            ToolSchemaValidator.validate(
                SettingsToolSchemas.applyOutput,
                Json.parseToJsonElement("""{"applied":true,"effectiveFor":"future_inputs"}"""),
            ),
        )
        assertTrue(
            ToolSchemaValidator.validate(
                SettingsToolSchemas.applyOutput,
                Json.parseToJsonElement("""{"applied":true,"effectiveFor":"current_turn"}"""),
            ) is ToolSchemaValidation.Invalid,
        )
    }
}
