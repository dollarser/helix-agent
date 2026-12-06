package com.hilex.feature.conversation.presentation

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Calls with an existing read-only command result details page. Does not grant execution. */
val COMMAND_TOOL_NAMES: Set<String> = setOf("bash", "skills_run")

fun isBackgroundBash(
    name: String,
    arguments: String,
): Boolean =
    name == "bash" && runCatching { (Json.parseToJsonElement(arguments) as? JsonObject)?.get("run_in_background") }
        .getOrNull() == JsonPrimitive(true)
