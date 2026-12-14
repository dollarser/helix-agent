package com.hilex.feature.conversation.presentation

import com.hilex.core.policy.DiagnosticRedaction
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** A disposable display projection. Original arguments, results and model context are never rewritten. */
data class ToolPayloadPresentation(
    val text: String,
    val incomplete: Boolean = false,
)

fun presentToolPayload(
    toolName: String,
    raw: String,
    label: (String) -> String = { it },
): ToolPayloadPresentation {
    val redacted = DiagnosticRedaction.redact(raw)
    val parsed =
        try {
            Json.parseToJsonElement(redacted)
        } catch (_: IllegalArgumentException) {
            null
        }
    if (parsed == null) {
        // The persisted bounded JSON summary is not a complete document. Never show its raw prefix.
        val clippedJson = redacted.trimStart().firstOrNull() in setOf('{', '[') && redacted.endsWith("…")
        return ToolPayloadPresentation(if (clippedJson) "" else redacted, clippedJson)
    }
    return ToolPayloadPresentation(renderPayload(withoutMetadata(toolName, parsed, emptyList()), label))
}

private fun withoutMetadata(
    name: String,
    value: JsonElement,
    path: List<String>,
): JsonElement =
    when (value) {
        is JsonObject -> {
            val hidden = metadataFields(name, path)
            val fields =
                value.filterKeys { it !in hidden }.mapValues { (key, child) ->
                    withoutMetadata(name, child, path + key)
                }
            if (name == "code_linux_job_read_log" && path.isEmpty() && "nextCursor" in value) {
                JsonObject(fields + ("hasMore" to JsonPrimitive(true)))
            } else {
                JsonObject(fields)
            }
        }

        is JsonArray -> {
            JsonArray(value.map { withoutMetadata(name, it, path + "*") })
        }

        else -> {
            value
        } // Text, instructions, code, errors and file contents remain opaque strings.
    }

private fun metadataFields(
    name: String,
    path: List<String>,
): Set<String> =
    when (name) {
        in SKILL_TOOLS -> skillMetadata(name, path)
        in UI_TOOLS -> uiMetadata(path)
        else -> recordMetadata(name, path)
    }

private fun skillMetadata(
    name: String,
    path: List<String>,
): Set<String> =
    when {
        path.isEmpty() -> setOf("ownerId", "sessionId")
        name == "skills_list" && path == listOf("entries", "*") -> setOf("ownerId")
        else -> emptySet()
    }

private fun uiMetadata(path: List<String>): Set<String> =
    when {
        path.isEmpty() || path == listOf("observation") -> UI_IDENTITY
        path in NODE_PATHS || path in NODE_CONTEXT_PATHS -> NODE_IDENTITY
        path.lastOrNull() == "longClick" && path.dropLast(1) in NODE_PATHS -> setOf("token")
        else -> emptySet()
    }

private fun renderPayload(
    value: JsonElement,
    label: (String) -> String,
): String =
    when (value) {
        is JsonObject -> {
            value.entries
                .mapNotNull { (key, child) ->
                    val text = renderPayload(child, label)
                    when {
                        text.isNotEmpty() -> "${label(key)}: ${if ('\n' in text) "\n" else ""}$text"
                        child is JsonPrimitive && child.isString -> "${label(key)}: \"\""
                        else -> null
                    }
                }.joinToString("\n")
        }

        is JsonArray -> {
            if (value.isEmpty()) label("empty") else value.joinToString("\n\n") { "• ${renderPayload(it, label)}" }
        }

        JsonNull -> {
            label("none")
        }

        is JsonPrimitive -> {
            renderPrimitive(value, label)
        }
    }

private fun renderPrimitive(
    value: JsonPrimitive,
    label: (String) -> String,
): String =
    if (value.isString) {
        value.content
    } else {
        when (value.content) {
            "true" -> label("yes")
            "false" -> label("no")
            else -> value.content
        }
    }

private val SKILL_TOOLS =
    setOf(
        "skills_list",
        "skills_read",
        "skills_scripts",
        "skills_enable",
        "skills_disable",
        "skills_remove",
        "skills_run",
    )
internal val UI_TOOLS =
    setOf(
        "mobile_apps",
        "mobile_launch",
        "mobile_screen",
        "mobile_capture_series",
        "mobile_find",
        "mobile_click",
        "mobile_long_press",
        "mobile_set_text",
        "mobile_scroll",
        "mobile_type",
        "mobile_wait",
        "mobile_gesture",
        "mobile_swipe",
        "mobile_set_value",
        "mobile_ime_action",
        "mobile_system",
    )
private val UI_IDENTITY =
    setOf(
        "token",
        "frame",
        "windowId",
        "displayId",
        "generation",
        "observedAtMillis",
        "suggestedClickToken",
        "sha256",
    )
private val NODE_IDENTITY = setOf("token", "parentToken", "clickTargetToken", "viewId", "className", "depth")
private val NODE_PATHS = setOf(listOf("nodes", "*"), listOf("observation", "nodes", "*"))

private val NODE_CONTEXT_PATHS = NODE_PATHS.map { it + listOf("ancestorContexts", "*") }.toSet()
