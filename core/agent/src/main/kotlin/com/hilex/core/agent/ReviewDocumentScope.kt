package com.hilex.core.agent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

private val directory = Regex("scope:mobile-use:[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z][A-Za-z0-9_]*){0,50}")

fun isReviewPackageDirectory(path: String): Boolean = directory.matches(path)

fun isReviewDocument(path: String): Boolean {
    val parent = path.substringBeforeLast('/', "")
    val name = path.substringAfterLast('/')
    val title = name.removeSuffix(".md")
    val safeTitle =
        title.isNotBlank() && !title.startsWith('.') && title.none { it.isISOControl() || it in "/\\:*?\"<>|[]{}" }
    return isReviewPackageDirectory(parent) && name.endsWith(".md") && safeTitle
}

private fun reviewArguments(arguments: String): JsonObject? =
    try {
        Json.parseToJsonElement(arguments) as? JsonObject
    } catch (_: IllegalArgumentException) {
        null
    }

fun matchesReviewArguments(
    tool: String,
    arguments: String,
    required: String?,
    listedDocuments: Set<String> = emptySet(),
): Boolean {
    if (tool !in setOf("read", "glob")) return reviewMutationPath(tool, arguments, required) != null
    val args = reviewArguments(arguments)
    val path = (args?.get("path") as? JsonPrimitive)?.takeIf { it.isString }?.content
    val firstPage = args?.get("offset") in setOf(null, JsonPrimitive(0))
    val scoped = required != null && isReviewPackageDirectory(required)
    return scoped && path != null && firstPage &&
        when (tool) {
            "read" -> if (listedDocuments.isEmpty()) path == required else path in listedDocuments
            else -> path == required && exactDiscoveryGlob(args, required, listedDocuments)
        }
}

private fun exactDiscoveryGlob(
    args: JsonObject,
    directory: String,
    listedDocuments: Set<String>,
): Boolean {
    val pattern = (args["pattern"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return false
    val candidate = "$directory/$pattern"
    return isReviewDocument(candidate) && candidate !in listedDocuments &&
        args["exclude"] in setOf(null, JsonArray(emptyList()))
}

/** The returned concrete file is the only identity that can be used for correction or recovery. */
fun reviewMutationPath(
    tool: String,
    arguments: String,
    required: String?,
): String? {
    val args = reviewArguments(arguments)
    val path = (args?.get("path") as? JsonPrimitive)?.takeIf { it.isString }?.content
    if (required == null || path == null || !isReviewDocument(path)) return null
    val exact = path == required
    val allowed =
        when (tool) {
            "write" -> {
                (exact || path.substringBeforeLast('/') == required) &&
                    listOf("overwrite", "append").all { it !in args || args[it] == JsonPrimitive(false) }
            }

            "edit", "files_delete" -> {
                exact
            }

            else -> {
                false
            }
        }
    return path.takeIf { allowed }
}
