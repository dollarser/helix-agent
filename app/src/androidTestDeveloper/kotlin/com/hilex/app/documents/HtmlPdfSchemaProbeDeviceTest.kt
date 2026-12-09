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
import com.hilex.extensions.documents.HtmlPdfTool
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
            val request =
                ModelRequest(
                    config.model,
                    listOf(
                        ModelMessage(
                            ModelRole.USER,
                            "Call documents_html_to_pdf with html <p>Test</p> and filename test.pdf.",
                        ),
                    ),
                    listOf(tool),
                )
            var callIndex: Int? = null
            var finished = false
            var completed = false
            withTimeout(90_000) {
                provider.stream(request).collect { event ->
                    when (event) {
                        is ModelEvent.Error -> error("failure=${event.code} http=${event.diagnostic?.httpStatus}")
                        is ModelEvent.ToolCallStarted -> if (event.name == tool.name.value) callIndex = event.index
                        is ModelEvent.ToolCallFinished -> if (event.index == callIndex) finished = true
                        is ModelEvent.Completed -> completed = true
                        else -> Unit
                    }
                }
            }
            check(finished && completed) { "toolFinished=$finished completed=$completed" }
            runner.sendStatus(
                0,
                Bundle().apply {
                    putString("schema_probe", "variant=current toolFinished=true completed=true timely=true")
                },
            )
        }
}
