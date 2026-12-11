package com.hilex.tools.files

import com.hilex.core.workspace.FileScopePath
import com.hilex.tools.framework.ToolJsonNumbers
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Path syntax accepted from the model before the app binds the request for dispatch. */
const val FILE_PATH_HELP =
    "Use paths relative to the current session working directory, explicit scope references " +
        "(scope:<id>:<relativePath>), or a pasted Android absolute path verbatim on accessible shared storage " +
        "or in the current local workspace."

internal fun filesMetaToolsParsePath(args: JsonObject): FileScopePath? {
    val ref = args["path"]?.jsonPrimitive?.content ?: return null
    return runCatching { FileScopePath.fromModelReference(ref) }.getOrNull()
}

internal fun JsonObject.requestedWindow(
    key: String,
    default: Int,
    maximum: Int,
): Int? = if (key in this) ToolJsonNumbers.positiveWindowOrNull(this[key], maximum) else default

internal fun filesMetaToolsStr(
    maxLength: Int,
    description: String?,
): JsonObject =
    buildJsonObject {
        put("type", JsonPrimitive("string"))
        put("maxLength", JsonPrimitive(maxLength))
        description?.let { put("description", JsonPrimitive(it)) }
    }

internal fun filesMetaToolsIntObject(
    min: Int,
    max: Int?,
    default: Int,
    description: String,
): JsonObject =
    buildJsonObject {
        put("type", JsonPrimitive("integer"))
        put("minimum", JsonPrimitive(min))
        max?.let { put("maximum", JsonPrimitive(it)) }
        put("default", JsonPrimitive(default))
        put("description", JsonPrimitive(description))
    }

internal fun filesMetaToolsBool(): JsonObject = buildJsonObject { put("type", JsonPrimitive("boolean")) }

internal fun filesMetaToolsInt(): JsonObject = buildJsonObject { put("type", JsonPrimitive("integer")) }

internal fun filesMetaToolsStringArray(maxItems: Int): JsonObject =
    buildJsonObject {
        put("type", JsonPrimitive("array"))
        put("items", JsonObject(mapOf("type" to JsonPrimitive("string"))))
        put("maxItems", JsonPrimitive(maxItems))
    }
