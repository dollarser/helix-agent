package com.hilex.app.eval

import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.HelixApplication
import com.hilex.app.application.tools.ToolModelSchemaProjection
import com.hilex.app.provider.BuiltInModel
import com.hilex.core.model.AssistantToolCall
import com.hilex.core.model.ModelEvent
import com.hilex.core.model.ModelMessage
import com.hilex.core.model.ModelRequest
import com.hilex.core.model.ModelRole
import com.hilex.core.model.ToolCallId
import com.hilex.core.model.ToolName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Real configured model, synthetic observations. Model-produced calls are recorded, never executed. */
class MobileUseToolPlanningDeviceTest {
    @Suppress("LongMethod", "CyclomaticComplexMethod")
    @Test
    fun configuredModelPlansMobileTools() =
        runBlocking<Unit>(Dispatchers.IO) {
            val enabled = InstrumentationRegistry.getArguments().getString("helixMobileToolPlanning")
            assumeTrue("Explicit real-model planning opt-in required", enabled != null)
            require(enabled == "true")
            val app = ApplicationProvider.getApplicationContext<HelixApplication>()
            app.runtimeRecoveryReady.await()
            val c = app.appContainer
            c.providerService.builtInModels.refresh(force = false)
            val descriptors =
                c.toolPipeline.registry
                    .snapshot()
                    .map { it.descriptor }
                    .filter { it.name.value.startsWith("mobile_") }
            val schemas = descriptors.map { ToolModelSchemaProjection.project(it) }
            val apps = schemas.single { it.name.value == "mobile_apps" }
            val properties =
                Json
                    .parseToJsonElement(apps.inputSchemaJson)
                    .jsonObject
                    .getValue("properties")
                    .jsonObject
            assertTrue("query" in properties)
            val provider = c.providerService.modelProviderFor(BuiltInModel.PROVIDER_ID, BuiltInModel.MODEL_ID)
            val guidance =
                app.assets
                    .open("plugins/mobile-use/required.md")
                    .bufferedReader()
                    .use { it.readText() }
            val records = mutableListOf<JsonObject>()
            val failures = mutableListOf<String>()
            val ref = "n12"
            val cases =
                listOf(
                    "scroll" to "请直接滚动标签栏，以查看右侧更多标签。最新观察：" +
                        "ref=$ref, className=android.widget.HorizontalScrollView, scrollable=true, " +
                        "scrollDirections=[forward,right]。没有截图。选择下一步工具。",
                    "app-query" to "核实X浏览器安装状态。包名未知。",
                    "background-completion" to "请确认测试浏览器（com.example.testbrowser）是否已安装。",
                    "main-completion" to "请确认测试浏览器（com.example.testbrowser）是否已安装。",
                )
            for ((name, prompt) in cases) {
                val events =
                    provider
                        .stream(
                            ModelRequest(
                                BuiltInModel.MODEL_ID,
                                planningHistory(guidance, prompt, name),
                                tools = schemas,
                            ),
                        ).toList()
                val names = events.filterIsInstance<ModelEvent.ToolCallStarted>().associate { it.index to it.name }
                val args =
                    events
                        .filterIsInstance<ModelEvent.ToolArgumentsDelta>()
                        .groupBy { it.index }
                        .mapValues { (_, parts) ->
                            Json.parseToJsonElement(parts.joinToString("") { it.jsonFragment }).jsonObject
                        }
                val calls =
                    names.map { (index, tool) ->
                        buildJsonObject {
                            put("name", JsonPrimitive(tool))
                            put("args", args[index] ?: JsonObject(emptyMap()))
                        }
                    }
                val errors = events.filterIsInstance<ModelEvent.Error>().map { it.code.name }
                records +=
                    buildJsonObject {
                        put("case", JsonPrimitive(name))
                        put("calls", JsonArray(calls))
                        put("errors", JsonArray(errors.map(::JsonPrimitive)))
                    }
                if (errors.isNotEmpty() || events.none { it is ModelEvent.Completed }) failures += "$name:model"
                val first = names.entries.firstOrNull()
                val firstArgs = first?.key?.let(args::get)
                val containerRef = (firstArgs?.get("container") as? JsonObject)?.get("ref")?.jsonPrimitive?.content
                val direction = firstArgs?.get("direction")?.jsonPrimitive?.content
                val valid =
                    when (name) {
                        "scroll" -> {
                            first?.value == "mobile_scroll" && containerRef == ref &&
                                direction in setOf("forward", "right")
                        }

                        "app-query" -> {
                            val query = firstArgs?.get("query")?.jsonPrimitive?.content
                            first?.value == "mobile_apps" && query?.contains("浏览器") == true &&
                                firstArgs?.containsKey("package") != true
                        }

                        else -> {
                            names.isEmpty() &&
                                events.filterIsInstance<ModelEvent.TextDelta>().any { it.text.isNotBlank() }
                        }
                    }
                if (!valid) failures += name
            }
            val directory = java.io.File(app.filesDir, "validation/mobile-tool-planning").apply { mkdirs() }
            directory.resolve("result.json").writeText(
                buildJsonObject {
                    put("model", JsonPrimitive(BuiltInModel.MODEL_ID))
                    put("cases", JsonArray(records))
                    put("failures", JsonArray(failures.map(::JsonPrimitive)))
                    put("executedToolCalls", JsonPrimitive(0))
                }.toString(),
            )
            assertEquals(cases.size, records.size)
            assertFalse("Model planning failures: $failures; inspect scoped result.json", failures.isNotEmpty())
        }

    private fun planningHistory(
        guidance: String,
        prompt: String,
        case: String,
    ): List<ModelMessage> =
        buildList {
            add(ModelMessage(ModelRole.SYSTEM, guidance))
            add(ModelMessage(ModelRole.USER, prompt))
            if (case.endsWith("-completion")) {
                val display = case.substringBefore('-')
                val pkg = "com.example.testbrowser"
                val device =
                    AssistantToolCall(ToolCallId("device"), ToolName("mobile_screen"), """{"view":"summary"}""")
                val apps = AssistantToolCall(ToolCallId("installed"), ToolName("mobile_apps"), """{"package":"$pkg"}""")
                add(ModelMessage(ModelRole.ASSISTANT, "", toolCalls = listOf(device)))
                val route =
                    """{"view":"summary","status":"READY","executionDisplay":"$display",""" +
                        """"capabilities":{"tree":true,"image":true,"gesture":true}}"""
                add(ModelMessage(ModelRole.TOOL, route, toolCallId = device.id, toolName = device.name))
                add(ModelMessage(ModelRole.ASSISTANT, "", toolCalls = listOf(apps)))
                val result = """{"status":"installed","package":"$pkg","truncated":false,"apps":[]}"""
                add(ModelMessage(ModelRole.TOOL, result, toolCallId = apps.id, toolName = apps.name))
            }
        }
}
