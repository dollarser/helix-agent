package com.hilex.app.eval

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.json.JSONArray
import org.json.JSONObject

/** Read-only view for delivery assertions. Wire capture and transport retain the original body. */
internal fun observedMessages(body: JsonObject): JsonArray {
    val input = body["input"] as? JsonArray ?: return body["messages"] as? JsonArray ?: JsonArray(emptyList())
    val messages = mutableListOf<JsonElement>()
    val calls = mutableListOf<JsonElement>()

    fun flushCalls() {
        if (calls.isEmpty()) return
        messages +=
            buildJsonObject {
                put("role", "assistant")
                put("tool_calls", JsonArray(calls.toList()))
            }
        calls.clear()
    }
    for (value in input) {
        val item = value.jsonObject
        val type = item["type"]?.jsonPrimitive?.content
        if (type != "function_call") flushCalls()
        when (type) {
            "message" -> {
                messages +=
                    buildJsonObject {
                        put("role", item.getValue("role"))
                        put("content", observedContent(item.getValue("content")))
                    }
            }

            "function_call" -> {
                calls +=
                    buildJsonObject {
                        put("id", item.getValue("call_id"))
                        put(
                            "function",
                            buildJsonObject {
                                put("name", item.getValue("name"))
                                put("arguments", item.getValue("arguments"))
                            },
                        )
                    }
            }

            "function_call_output" -> {
                messages +=
                    buildJsonObject {
                        put("role", "tool")
                        put("tool_call_id", item.getValue("call_id"))
                        put("content", observedContent(item.getValue("output")))
                    }
            }
        }
    }
    flushCalls()
    return JsonArray(messages)
}

private fun observedContent(content: JsonElement): JsonElement {
    val only = (content as? JsonArray)?.singleOrNull() as? JsonObject
    if (only?.get("type")?.jsonPrimitive?.content in setOf("input_text", "output_text")) {
        return requireNotNull(only).getValue("text")
    }
    return content
}

internal fun observedMessages(body: JSONObject): JSONArray =
    body.optJSONArray("messages")
        ?: JSONArray(observedMessages(Json.parseToJsonElement(body.toString()).jsonObject).toString())
