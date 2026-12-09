package com.hilex.app.application.tools

import com.hilex.app.proot.DetachedJobTools
import com.hilex.app.proot.LinuxRunTool
import com.hilex.app.proot.ProotLogTool
import com.hilex.runtime.quickjs.tool.CodeJavascriptRunTool
import com.hilex.tools.framework.TimeNowTool
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Test

class RuntimeModelInputTest {
    @Test fun requestSchemasPreserveInputsAndDescriptionsForAllRuntimeTools() {
        val descriptors =
            listOf(
                LinuxRunTool.descriptor(),
                CodeJavascriptRunTool.descriptor(),
                DetachedJobTools.control(false),
                DetachedJobTools.control(true),
                DetachedJobTools.collect(),
                ProotLogTool.descriptor(),
                DetachedJobTools.await(),
                TimeNowTool.descriptor(),
            )
        for (descriptor in descriptors) {
            val model = ToolModelSchemaProjection.project(descriptor)
            val schema = Json.parseToJsonElement(model.inputSchemaJson).jsonObject
            val execution = descriptor.inputSchema
            assertEquals(model.name.value, execution.keys - "additionalProperties", schema.keys)
            assertEquals(execution["required"], schema["required"])
            val fields = schema["properties"]?.jsonObject.orEmpty()
            val originals = execution["properties"]?.jsonObject.orEmpty()
            val presentation = if (model.name.value == "bash") setOf("description") else emptySet()
            assertEquals(originals.keys + presentation, fields.keys)
            for ((name, original) in originals) {
                val field = fields.getValue(name).jsonObject
                val expected =
                    original.jsonObject
                        .filterKeys {
                            it in
                                setOf(
                                    "type",
                                    "description",
                                    "items",
                                )
                        }.toMutableMap()
                original.jsonObject["items"]?.let {
                    expected["items"] =
                        JsonObject(it.jsonObject.filterKeys { key -> key == "type" })
                }
                assertEquals("${model.name.value}.$name", expected, field)
            }
            for (name in presentation) assertEquals(setOf("type", "description"), fields.getValue(name).jsonObject.keys)
        }
    }
}
