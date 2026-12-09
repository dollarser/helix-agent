package com.hilex.tools.framework

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

/** Derive an author's model declaration from the execution fields. Extra keywords are selected
 * by property path (e.g. `pattern.durationMillis.maximum`), including `[]` for array elements.
 */
fun ToolDescriptor.withModelInputShape(
    vararg keywords: String,
    fieldDescriptions: Boolean = false,
): ToolDescriptor {
    val selected = keywords.toSet()

    fun project(
        node: JsonObject,
        path: String,
    ): JsonObject =
        buildJsonObject {
            for ((key, value) in node) {
                when (key) {
                    "type" -> {
                        put(key, value)
                    }

                    "properties" -> {
                        put(
                            key,
                            JsonObject(
                                value.jsonObject.mapValues { (field, child) ->
                                    project(child.jsonObject, "$path$field.")
                                },
                            ),
                        )
                    }

                    "items" -> {
                        put(key, project(value.jsonObject, "${path.removeSuffix(".")}[]."))
                    }

                    "required" -> {
                        if (value.jsonArray.isNotEmpty()) put(key, value)
                    }

                    else -> {
                        if ("$path$key" in selected || (fieldDescriptions && key == "description")) put(key, value)
                    }
                }
            }
        }

    return copy(modelInputOverride = project(inputSchema, ""))
}
