package com.hilex.app.application.tools

import com.hilex.core.model.JsonInputLimits
import com.hilex.core.workspace.FileScopePath
import com.hilex.tools.files.ViewImageTool
import com.hilex.tools.framework.ToolDescriptor
import com.hilex.tools.framework.ToolJsonBudget
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Pre-dispatch diagnostics; schema validation and authorization still belong to Dispatcher. */
internal object ToolArgumentPreparation {
    sealed interface Result

    data class Ready(
        val args: JsonObject,
    ) : Result

    enum class Rejected(
        val detail: String,
    ) : Result {
        INVALID_JSON_OBJECT("Tool arguments must be a valid JSON object."),
        JSON_LIMIT("Tool arguments exceed the nesting or node limits. Reduce their structure or split the request."),
        SKILL_SELECTOR_REQUIRED("Provide a non-empty string in 'skill' using a selector from the current request."),
        SKILL_SELECTOR_UNBOUND(
            "This Skill selector has no binding in the current request. Check the available Skill names.",
        ),
        SKILL_INTERNAL_IDENTITY("Use 'skill' to select the Skill. Omit source, ownerId and name."),
        UNAVAILABLE_SEARCH_ENGINE(
            "The saved browser search engine is unavailable. Select an engine in browser settings.",
        ),
        GUEST_TMP_IMAGE_PATH(
            "view_image cannot read the Linux job's /tmp. In the job that produces the image, " +
                "save it under /workspace, then call view_image with its workspace-relative path.",
        ),
        INVALID_FILE_PATH(
            "Tool path arguments are invalid. Use paths relative to the current working directory or " +
                "scope:<id>:<relativePath>. Native file tools also accept pasted Android absolute paths. " +
                "For a shared-storage path, check Android storage permission and " +
                "volume availability. For SAF, use the selected document reference.",
        ),
    }

    /** Same object-shape decision for the pre-dispatch gate and the persisted replay marker. */
    @Suppress("ReturnCount")
    fun parseObject(raw: String): Result {
        // Some providers omit fragments for no-argument calls. Required fields are checked later.
        val normalized = raw.ifBlank { "{}" }
        try {
            JsonInputLimits.requireSafeNesting(normalized)
        } catch (_: IllegalArgumentException) {
            return Rejected.JSON_LIMIT
        }
        val parsed =
            try {
                Json.parseToJsonElement(normalized)
            } catch (_: IllegalArgumentException) {
                return Rejected.INVALID_JSON_OBJECT
            }
        if (ToolJsonBudget.violation(parsed, checkNumbers = false) != null) return Rejected.JSON_LIMIT
        if (parsed !is JsonObject) return Rejected.INVALID_JSON_OBJECT
        try {
            com.hilex.core.model.AssistantToolCall
                .requireReplayableArguments(normalized)
        } catch (_: IllegalArgumentException) {
            return Rejected.INVALID_JSON_OBJECT
        }
        return Ready(parsed)
    }

    fun prepare(
        raw: String,
        descriptor: ToolDescriptor?,
        defaultNativeJavascript: () -> Boolean = { false },
        directory: () -> FileScopePath,
    ): Result {
        val shape = parseObject(raw)
        if (shape !is Ready) return shape
        val javascript =
            descriptor?.name?.value == "code_javascript_run" &&
                descriptor.origin == com.hilex.tools.framework.ToolOrigin.BuiltInOrigin
        return when {
            SkillReadArguments.handles(descriptor) && "skill" in shape.args -> {
                SkillReadArguments.unboundSelectorError(shape.args)
            }

            // Freeze the process identity before persistence, effect classification and approval.
            javascript && "access" !in shape.args -> {
                val access = if (defaultNativeJavascript()) "native" else "isolated"
                Ready(JsonObject(shape.args + ("access" to kotlinx.serialization.json.JsonPrimitive(access))))
            }

            FileToolArguments.handles(descriptor) -> {
                normalizePaths(shape.args, descriptor?.name?.value, directory)
            }

            else -> {
                shape
            }
        }
    }

    private fun normalizePaths(
        parsed: JsonObject,
        tool: String?,
        directory: () -> FileScopePath,
    ): Result {
        // A broken trusted directory lookup is an infrastructure failure, not malformed model input.
        val boundDirectory = directory()
        return try {
            Ready(FileToolArguments.normalize(parsed, boundDirectory, tool))
        } catch (_: IllegalArgumentException) {
            // Never expose raw values/exception text or repair a path to make a rejected call execute.
            val path = (parsed["path"] as? JsonPrimitive)?.content
            if (tool == ViewImageTool.NAME && (path == "/tmp" || path?.startsWith("/tmp/") == true)) {
                Rejected.GUEST_TMP_IMAGE_PATH
            } else {
                Rejected.INVALID_FILE_PATH
            }
        }
    }
}
