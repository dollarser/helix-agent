package com.hilex.extensions.mobileuse.tools

import com.hilex.extensions.mobileuse.MobileWorkflowPaths
import com.hilex.extensions.mobileuse.automation.AndroidPackageName
import com.hilex.extensions.plugin.PluginReviewCall
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal fun observedDocument(call: PluginReviewCall): Pair<String, Boolean>? {
    if (!call.succeeded || call.name !in setOf("glob", "read")) return null
    val path = call.argsString("path")?.takeIf { it.startsWith(MobileWorkflowPaths.PREFIX) }
    return path?.let { scoped -> call.result()?.let(::parseReviewObject)?.let { verifiedDocument(call, scoped, it) } }
}

private fun verifiedDocument(
    call: PluginReviewCall,
    path: String,
    result: JsonObject,
): Pair<String, Boolean>? {
    if (result["path"] != JsonPrimitive(path) || result["offset"] != JsonPrimitive(0)) return null
    return when (call.name) {
        "read" -> {
            when {
                fullRead(result) && canonicalDocument(path) -> path to true
                emptyDirectory(result) && packageDirectory(path) -> path to false
                else -> null
            }
        }

        else -> {
            globTarget(call, path, result)?.let { it to false }
        }
    }
}

private fun packageDirectory(path: String): Boolean =
    AndroidPackageName.isValid(path.removePrefix(MobileWorkflowPaths.PREFIX))

private fun emptyDirectory(result: JsonObject): Boolean =
    result["type"] == JsonPrimitive("directory") && result["entries"] == JsonArray(emptyList()) &&
        result["eof"] == JsonPrimitive(true) && result["nextOffset"] == JsonPrimitive(0)

private fun globTarget(
    call: PluginReviewCall,
    path: String,
    result: JsonObject,
): String? {
    if (!packageDirectory(path) || !completeMiss(call, result)) return null
    return when (val pattern = call.argsString("pattern")) {
        null -> null
        "*.md" -> path
        else -> "$path/$pattern".takeIf(::canonicalDocument)
    }
}

private fun canonicalDocument(file: String): Boolean {
    val pkg = file.removePrefix(MobileWorkflowPaths.PREFIX).substringBefore('/')
    val name = file.substringAfter('/', "")
    return name.endsWith(".md") && MobileWorkflowPaths.document(pkg, name.removeSuffix(".md")) == file
}

private fun fullRead(result: JsonObject): Boolean =
    result["type"] == JsonPrimitive("file") && result["eof"] == JsonPrimitive(true) &&
        (result["text"] as? JsonPrimitive)?.isString == true

private fun completeMiss(
    call: PluginReviewCall,
    result: JsonObject,
): Boolean {
    val complete = result["complete"] == JsonPrimitive(true) && result["truncated"] == JsonPrimitive(false)
    val args = call.argsObject().orEmpty()
    val noFilter = args["exclude"] in setOf(null, JsonArray(emptyList()))
    val firstPage = args["offset"] in setOf(null, JsonPrimitive(0))
    return complete && firstPage && noFilter && result["matches"] == JsonArray(emptyList())
}
