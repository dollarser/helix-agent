package com.hilex.app.eval

import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.HelixApplication
import com.hilex.app.application.tools.ToolModelSchemaProjection
import com.hilex.app.provider.BuiltInModel
import com.hilex.core.model.ModelEvent
import com.hilex.core.model.ModelMessage
import com.hilex.core.model.ModelRequest
import com.hilex.core.model.ModelRole
import com.hilex.core.model.ReasoningEffort
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Isolates provider admission with a single schema. No generated call is dispatched. */
class ReminderSchemaAdmissionDeviceTest {
    @Test fun idOnlySchemaAdmittedByBuiltInProvider() =
        runBlocking<Unit>(Dispatchers.IO) {
            assumeTrue(InstrumentationRegistry.getArguments().getString("helixSchemaAdmission") == "true")
            val app = ApplicationProvider.getApplicationContext<HelixApplication>()
            app.runtimeRecoveryReady.await()
            val c = app.appContainer
            val descriptor =
                c.toolPipeline.registry
                    .snapshot()
                    .single {
                        it.descriptor.name.value ==
                            "device_cancel_reminder"
                    }.descriptor
            val schema = ToolModelSchemaProjection.project(descriptor)
            val properties =
                Json
                    .parseToJsonElement(
                        schema.inputSchemaJson,
                    ).jsonObject
                    .getValue("properties")
                    .jsonObject
            assertEquals(setOf("id"), properties.keys)
            val provider = c.providerService.modelProviderFor(BuiltInModel.PROVIDER_ID, BuiltInModel.MODEL_ID)
            val request =
                ModelRequest(
                    BuiltInModel.MODEL_ID,
                    listOf(ModelMessage(ModelRole.USER, "Reply with ONLY the word READY. Do not call any tool.")),
                    tools = listOf(schema),
                    maxOutputTokens = 128,
                    reasoning = ReasoningEffort.OFF,
                )
            val events = withTimeout(90_000) { provider.stream(request).toList() }
            val reply = events.filterIsInstance<ModelEvent.TextDelta>().joinToString("") { it.text }.trim()
            assertTrue(events.none { it is ModelEvent.Error || it is ModelEvent.ToolCallStarted })
            assertTrue(events.any { it is ModelEvent.Completed })
            assertEquals("READY", reply)
        }
}
