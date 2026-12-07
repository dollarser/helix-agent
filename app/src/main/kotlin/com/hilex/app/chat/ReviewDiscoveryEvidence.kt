package com.hilex.app.chat

import com.hilex.app.agent.WorkflowReviewTarget
import com.hilex.app.infrastructure.chat.parseEvidenceObject
import com.hilex.app.infrastructure.chat.string
import com.hilex.core.agent.isReviewDocument
import com.hilex.core.storage.entity.ToolCallEntity
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

@Suppress("ReturnCount")
internal fun discoveryTarget(
    target: WorkflowReviewTarget,
    call: ToolCallEntity,
    body: JsonObject,
    exposed: Set<String>,
): WorkflowReviewTarget? {
    val args = parseEvidenceObject(call.argsJson) ?: return null
    val path = args.string("path") ?: return null
    if (body.string("path") != path || body["offset"] != JsonPrimitive(0)) return null
    return when {
        call.name == "glob" -> {
            exactMissTarget("$path/${args.string("pattern")}", body, exposed)
        }

        body["eof"] != JsonPrimitive(true) -> {
            null
        }

        target.tools == setOf("read") && path == target.path -> {
            directoryTarget(path, body, exposed)
        }

        body.string("type") == "file" && body.string("text") != null && path in target.listedDocuments -> {
            WorkflowReviewTarget.create(path, setOf("edit", "files_delete").intersect(exposed))
        }

        else -> {
            null
        }
    }
}

private fun exactMissTarget(
    path: String,
    body: JsonObject,
    exposed: Set<String>,
): WorkflowReviewTarget? {
    val complete = body["complete"] == JsonPrimitive(true) && body["truncated"] == JsonPrimitive(false)
    val miss = complete && body["matches"] == JsonArray(emptyList())
    return if (miss) WorkflowReviewTarget.create(path, setOf("write").intersect(exposed)) else null
}

@Suppress("ReturnCount")
private fun directoryTarget(
    path: String,
    body: JsonObject,
    exposed: Set<String>,
): WorkflowReviewTarget? {
    val entries = body["entries"] as? JsonArray ?: return null
    if (body.string("type") != "directory" || body["nextOffset"] != JsonPrimitive(entries.size)) return null
    if (entries.isEmpty()) return WorkflowReviewTarget.create(path, setOf("write").intersect(exposed))
    val documents = mutableSetOf<String>()
    for (entry in entries) {
        val name = (entry as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
        if (name in setOf("", ".", "..") || '/' in name) return null
        val document = "$path/$name"
        if (isReviewDocument(document)) documents += document
    }
    val tools = if (documents.isEmpty()) setOf("glob") else setOf("read", "glob")
    return WorkflowReviewTarget.create(path, tools.intersect(exposed), documents)
}
