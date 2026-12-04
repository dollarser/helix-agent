package com.hilex.extensions.mobileuse.tools

import com.hilex.core.policy.AutomationSessionScope
import com.hilex.extensions.mobileuse.MobileWorkflowPaths
import com.hilex.extensions.plugin.PluginReviewCall
import com.hilex.extensions.plugin.PluginReviewOffer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.time.Instant

internal fun workflowReviewInstructions(
    scope: AutomationSessionScope?,
    calls: List<PluginReviewCall>,
): PluginReviewOffer? {
    val reads = calls.mapNotNull(::observedDocument)
    val path = reviewPath(reads) ?: return null
    val pkg = path.removePrefix(MobileWorkflowPaths.PREFIX).substringBefore('/')
    val authorized = scope != null && Instant.now().isBefore(scope.expiresAt) && scope.permitsPackage(pkg)
    val attempted =
        calls.filter { it.name in mutations }.mapNotNull { it.argsString("path") }.any {
            it == path || it.substringBeforeLast('/') == path
        }
    val eligible = authorized && !attempted && hasPackageAction(calls, pkg)
    return if (eligible) documentOffer(path, reads.last { it.first == path }.second) else null
}

private fun reviewPath(reads: List<Pair<String, Boolean>>): String? {
    val paths = reads.map { it.first }.distinct()
    val samePackage = paths.map { it.substringBefore('/') }.distinct().size == 1
    val documents = paths.filter { '/' in it }
    return if (samePackage) documents.ifEmpty { paths }.singleOrNull() else null
}

private fun documentOffer(
    path: String,
    existing: Boolean,
): PluginReviewOffer {
    val tools = if (existing) setOf("edit", "files_delete") else setOf("write")
    val target =
        if ('/' in path) {
            "Only maintain the Markdown document $path"
        } else {
            "Choose a title and create one file at $path/<title>.md with write (no overwrite or append)"
        }
    return PluginReviewOffer(
        "The answer was already delivered. Verify it against this turn's actual observations. " +
            "$target. Available: ${tools.joinToString()}. Save generic verified steps and " +
            "a success check, correct a changed route, or remove a verified obsolete document. Skip equivalent, " +
            "private or uncertain routes. Do not repeat the task. Report effects only from the file receipt.",
        path,
        tools,
    )
}

private val mutations = setOf("write", "edit", "files_delete")

private fun hasPackageAction(
    calls: List<PluginReviewCall>,
    pkg: String,
): Boolean {
    val tokens = mutableSetOf<String>()
    return calls.any { call ->
        if (call.succeeded && call.name == AutomationTools.SNAPSHOT) {
            val result = call.result()?.let(::parseReviewObject)
            if (result?.get("packageName") == JsonPrimitive(pkg)) {
                (result["nodes"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().forEach { node ->
                    (node["token"] as? JsonPrimitive)?.contentOrNull?.let(tokens::add)
                }
            }
        }
        call.succeeded &&
            when (call.name) {
                AutomationTools.CLICK_MATCH -> {
                    val bound =
                        call.argsString("packageName") ?: call.result()?.let {
                            parseReviewObject(it)?.get("actionPackage")?.let { value ->
                                (value as? JsonPrimitive)?.contentOrNull
                            }
                        }
                    bound == pkg
                }

                in TOKEN_ACTIONS -> {
                    call.argsString("token") in tokens
                }

                else -> {
                    false
                }
            }
    }
}

internal fun PluginReviewCall.argsString(key: String): String? =
    (argsObject()?.get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content

internal fun PluginReviewCall.argsObject() = parseReviewObject(arguments)

internal fun parseReviewObject(text: String): JsonObject? =
    try {
        Json.parseToJsonElement(text) as? JsonObject
    } catch (_: IllegalArgumentException) {
        null
    }

private val TOKEN_ACTIONS =
    setOf(
        AutomationTools.CLICK,
        AutomationTools.LONG_CLICK,
        AutomationTools.SET_TEXT,
        AutomationTools.SCROLL,
        AutomationTools.SET_PROGRESS,
        AutomationTools.IME_ENTER,
    )
