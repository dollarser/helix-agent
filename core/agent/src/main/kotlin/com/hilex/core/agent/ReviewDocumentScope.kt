package com.hilex.core.agent

import kotlinx.serialization.json.Json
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

internal fun matchesReviewArguments(
    tool: String,
    arguments: String,
    required: String?,
): Boolean = reviewMutationPath(tool, arguments, required) != null

/** The returned concrete file is the only identity that can be used for correction or recovery. */
fun reviewMutationPath(
    tool: String,
    arguments: String,
    required: String?,
): String? {
    val args =
        try {
            Json.parseToJsonElement(arguments) as? JsonObject
        } catch (_: IllegalArgumentException) {
            null
        }
    val path = (args?.get("path") as? JsonPrimitive)?.takeIf { it.isString }?.content
    if (required == null || path == null || !isReviewDocument(path)) return null
    val exact = path == required
    val allowed =
        when (tool) {
            "write" -> {
                (exact || path.substringBeforeLast('/') == required) &&
                    listOf("overwrite", "append").all { it !in args.orEmpty() || args?.get(it) == JsonPrimitive(false) }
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
