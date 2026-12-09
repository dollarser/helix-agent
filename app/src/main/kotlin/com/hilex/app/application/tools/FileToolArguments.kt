package com.hilex.app.application.tools

import com.hilex.core.model.ModelToolSchema
import com.hilex.core.workspace.FileScopePath
import com.hilex.extensions.documents.HtmlPdfTool
import com.hilex.tools.framework.ToolDescriptor
import com.hilex.tools.framework.ToolOrigin
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Relative paths are bound before canonical hashing, approval and dispatch. */
internal object FileToolArguments {
    private val fileTools =
        setOf(
            "read",
            "view_image",
            "write",
            "edit",
            "files_stat",
            "glob",
            "grep",
            "files_mkdir",
            "files_copy",
            "files_move",
            "files_delete",
            "files_archive",
            "files_extract",
        )
    private val names =
        fileTools +
            setOf(
                "bash",
                "skills_run",
                "skills_preview",
                "skills_install",
            )
    private val pathKeys = setOf("path", "source", "destination", "workspace")

    fun handles(descriptor: ToolDescriptor?): Boolean =
        descriptor != null && (
            (descriptor.origin == ToolOrigin.BuiltInOrigin && descriptor.name.value in names) ||
                (
                    com.hilex.extensions.documents.DocumentTools
                        .owns(descriptor) &&
                        descriptor.name.value in
                        setOf(
                            "documents_inspect",
                            HtmlPdfTool.NAME,
                            com.hilex.extensions.documents.OfficeTextTool.NAME,
                        )
                )
        )

    fun directory(
        scopeId: String,
        reference: String?,
    ): FileScopePath = reference?.let(FileScopePath::fromModelReference) ?: FileScopePath(scopeId, "")

    /** Resolve before assistant history, hashes and approval; a later directory switch cannot retarget it. */
    @Suppress("TooGenericExceptionCaught", "SwallowedException") // Preserve invalid input for fail-closed dispatch.
    fun bindRequest(
        arguments: String,
        directory: FileScopePath,
        toolName: String? = null,
        absolutePaths: AbsoluteFileToolPath? = null,
    ): String {
        val parsed =
            runCatching {
                com.hilex.core.model.JsonInputLimits
                    .requireSafeNesting(arguments)
                kotlinx.serialization.json.Json
                    .parseToJsonElement(arguments.ifBlank { "{}" })
            }.getOrNull()
                .let { it as? JsonObject }
                ?.takeIf {
                    com.hilex.tools.framework.ToolJsonBudget
                        .violation(it, checkNumbers = false) == null
                }
                ?: return arguments
        // Invalid paths stay invalid and are rejected by the ordinary dispatch validation path.
        return try {
            normalize(parsed, directory, toolName, absolutePaths).toString()
        } catch (cancelled: java.util.concurrent.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            arguments // Dispatch has no reverse mapper: rejected input cannot bind to a later directory.
        }
    }

    fun normalize(
        args: JsonObject,
        directory: FileScopePath,
        toolName: String? = null,
        absolutePaths: AbsoluteFileToolPath? = null,
    ): JsonObject {
        val keys = if (toolName == "skills_run") setOf("workspace") else pathKeys
        val bound =
            if (toolName in setOf("bash", "skills_run")) {
                JsonObject(mapOf("workspace" to JsonPrimitive(directory.toModelReference())) + args)
            } else {
                args
            }

        fun path(value: kotlinx.serialization.json.JsonElement): kotlinx.serialization.json.JsonElement {
            val raw = (value as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return value
            val resolved =
                if (raw.startsWith("scope:")) {
                    FileScopePath.fromModelReference(raw)
                } else if (toolName in fileTools && raw.startsWith('/')) {
                    requireNotNull(absolutePaths).bind(raw, directory)
                } else {
                    require(toolName !in fileTools || !(raw.startsWith("content://") || raw.startsWith("file://")))
                    // Validate BEFORE joining, so ../ never climbs out of the selected directory.
                    val relative = FileScopePath(directory.scopeId, raw).relativePath
                    val joined = listOf(directory.relativePath, relative).filter { it.isNotEmpty() }.joinToString("/")
                    FileScopePath(directory.scopeId, joined)
                }
            return JsonPrimitive(resolved.toModelReference())
        }
        return JsonObject(
            bound.mapValues { (key, value) ->
                when {
                    key in keys -> path(value)
                    key in setOf("sources", "files") && value is JsonArray -> JsonArray(value.map(::path))
                    else -> value
                }
            },
        )
    }

    fun modelSchema(descriptor: ToolDescriptor): ModelToolSchema {
        if (!handles(descriptor)) {
            return ModelToolSchema(descriptor.name, descriptor.description, descriptor.inputSchema.toString())
        }
        val schema = if (descriptor.name.value == HtmlPdfTool.NAME) HtmlPdfTool.modelInputSchema() else descriptor.inputSchema
        val pathHelp =
            if (descriptor.name.value == "skills_run") {
                "Use the current session working directory or an explicit scope reference for workspace."
            } else if (descriptor.name.value in fileTools) {
                com.hilex.tools.files.FILE_PATH_HELP
            } else {
                "Use paths relative to the current session working directory or explicit scope references."
            }
        val versionHelp =
            when (descriptor.name.value) {
                "edit" -> "For replaceAll=true, read the target first. Helix checks the observed version."
                "write" -> "For overwrite=true or append=true, read the target first. Helix checks its version."
                else -> null
            }
        val description =
            listOfNotNull((schema["description"] as? JsonPrimitive)?.content, pathHelp, versionHelp)
                .joinToString(" ")
        return ModelToolSchema(
            descriptor.name,
            descriptor.description,
            JsonObject(schema + ("description" to JsonPrimitive(description))).toString(),
        )
    }
}
