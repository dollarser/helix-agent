package com.helix.tools.files

import com.helix.core.workspace.FileScopePath
import com.helix.core.workspace.ListResult
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

private const val DIRECTORY_PAGE_BYTES = 16 * 1024

internal fun directoryOutput(
    path: FileScopePath,
    offset: Long,
    page: ListResult,
): JsonObject {
    val entries = mutableListOf<JsonPrimitive>()

    fun result(
        next: Long,
        eof: Boolean,
    ) = buildJsonObject {
        put("type", JsonPrimitive("directory"))
        put("path", JsonPrimitive(path.toModelReference()))
        put("offset", JsonPrimitive(offset))
        put("nextOffset", JsonPrimitive(next))
        put("eof", JsonPrimitive(eof))
        put("entries", JsonArray(entries))
    }
    // Reserve the complete envelope (including escaped path and widest possible cursor).
    var bytes = result(offset + page.entries.size, false).toString().toByteArray().size
    for (name in page.entries) {
        val value = JsonPrimitive(name)
        val cost = value.toString().toByteArray().size + if (entries.isEmpty()) 0 else 1
        if (cost > DIRECTORY_PAGE_BYTES - bytes) break
        bytes += cost
        entries += value
    }
    if (entries.isEmpty() && page.entries.isNotEmpty()) throw java.io.IOException("Directory name exceeds page budget")
    return result(offset + entries.size, !page.truncated && entries.size == page.entries.size)
}
