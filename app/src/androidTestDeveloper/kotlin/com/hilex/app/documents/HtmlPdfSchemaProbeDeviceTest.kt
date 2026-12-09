package com.hilex.app.documents

import android.os.Bundle
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.HelixApplication
import com.hilex.app.application.tools.ToolModelSchemaProjection
import com.hilex.app.provider.BuiltInModel
import com.hilex.core.model.ModelEvent
import com.hilex.core.model.ModelMessage
import com.hilex.core.model.ModelRequest
import com.hilex.core.model.ModelRole
import com.hilex.core.model.ModelToolSchema
import com.hilex.extensions.documents.HtmlPdfTool
import com.hilex.tools.framework.ToolSchemaValidation
import com.hilex.tools.framework.ToolSchemaValidator
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assume.assumeTrue
import org.junit.Test

class HtmlPdfSchemaProbeDeviceTest {
    @Test
    fun lunaCompletesHtmlPdfToolCall(): Unit =
        runBlocking {
            val mode = InstrumentationRegistry.getArguments().getString("htmlPdfSchemaProbe")
            assumeTrue(mode != null)
            require(mode == "current")
            val runner = InstrumentationRegistry.getInstrumentation()
            val app = runner.targetContext.applicationContext as HelixApplication
            require(app.packageName == "com.hilex.agent.pro")
            app.account.restore()
            check(app.account.signedIn.value)
            val service = app.awaitAppContainer().providerService
            val config = service.storedConfig(BuiltInModel.PROVIDER_ID)
            require(config.model == "gpt-6-luna")
            val provider = service.modelProviderFor(BuiltInModel.PROVIDER_ID, config.model)
            val tool = ToolModelSchemaProjection.project(HtmlPdfTool.descriptor())
            val request = probeRequest(config.model, tool)
            var callIndex: Int? = null
            val arguments = StringBuilder()
            var finished = false
            var completed = false
            withTimeout(90_000) {
                provider.stream(request).collect { event ->
                    when (event) {
                        is ModelEvent.Error -> {
                            error("failure=${event.code} http=${event.diagnostic?.httpStatus}")
                        }

                        is ModelEvent.ToolCallStarted -> {
                            if (event.name == tool.name.value) callIndex = event.index
                        }

                        is ModelEvent.ToolArgumentsDelta -> {
                            if (event.index == callIndex) {
                                arguments.append(event.jsonFragment)
                            }
                        }

                        is ModelEvent.ToolCallFinished -> {
                            if (event.index == callIndex) finished = true
                        }

                        is ModelEvent.Completed -> {
                            completed = true
                        }

                        else -> {
                            Unit
                        }
                    }
                }
            }
            check(finished && completed) { "toolFinished=$finished completed=$completed" }
            val args = Json.parseToJsonElement(arguments.toString()).jsonObject
            check(
                ToolSchemaValidator.validate(HtmlPdfTool.descriptor().inputSchema, args) == ToolSchemaValidation.Valid,
            )
            check(args.keys == setOf("html") && args.getValue("html").jsonPrimitive.content == "<p>Test</p>")
            runner.sendStatus(
                0,
                Bundle().apply {
                    putString("schema_probe", "variant=current toolFinished=true completed=true timely=true")
                },
            )
        }

    private fun probeRequest(
        model: String,
        tool: ModelToolSchema,
    ) = ModelRequest(
        model,
        listOf(
            ModelMessage(
                ModelRole.USER,
                "Call documents_html_to_pdf with html <p>Test</p> and omit filename.",
            ),
        ),
        listOf(tool),
    )
}
