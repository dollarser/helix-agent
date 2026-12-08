package com.hilex.app.proot

import com.hilex.core.workspace.FileScopePath
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Reports the actual approval-bound mount and input mapping; never a source-writeback claim. */
internal fun linuxExecutionInfo(
    call: LinuxRunTool.ParsedLinuxCall,
    jobId: String,
): JsonObject {
    var bytes = 0
    val mappings =
        call.inputReferences.mapNotNull { reference ->
            val entry =
                buildJsonObject {
                    put("source", reference)
                    val root = FileScopePath.fromModelReference(requireNotNull(call.workspaceReference))
                    val relative =
                        FileScopePath
                            .fromModelReference(reference)
                            .relativePath
                            .removePrefix(root.relativePath)
                            .trimStart('/')
                    put("guestPath", "/workspace/$relative")
                }
            bytes += entry.toString().toByteArray(Charsets.UTF_8).size
            entry.takeIf { bytes <= 1536 }
        }
    return buildJsonObject {
        put("environment", "local-proot")
        put("mode", "in_place")
        call.workspaceReference?.let { put("workspace", it) }
        put("writesAffectOriginalFiles", true)
        put("jobId", jobId)
        put(
            "cwd",
            "/workspace" +
                call.cwd
                    .takeIf { it.isNotEmpty() }
                    ?.let { "/$it" }
                    .orEmpty(),
        )
        put("automaticSourceWriteback", false)
        put("inputCount", call.inputReferences.size)
        put("inputMapping", JsonArray(mappings))
        put("inputMappingTruncated", mappings.size < call.inputReferences.size)
    }
}
