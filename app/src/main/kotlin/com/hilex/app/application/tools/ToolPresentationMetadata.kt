package com.hilex.app.application.tools

import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.ModelToolSchema
import com.hilex.core.model.ToolCallPresentation
import com.hilex.core.policy.ForbiddenContentGuard
import com.hilex.tools.framework.ToolDescriptor
import com.hilex.tools.framework.ToolOrigin
import com.hilex.tools.framework.ToolSchemaCanonicalizer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** Command-only presentation. Business schema fields always retain their original meaning. */
internal object ToolPresentationMetadata {
    private const val DESCRIPTION = "description"
    private val commands = setOf("bash", "code_linux_job_start")

    fun isShellLauncher(descriptor: ToolDescriptor): Boolean =
        descriptor.origin == ToolOrigin.BuiltInOrigin && descriptor.name.value in commands &&
            descriptor.executionTarget == ExecutionTargetType.LOCAL_PROOT

    private fun offersDescription(descriptor: ToolDescriptor?): Boolean =
        descriptor != null && isShellLauncher(descriptor) &&
            (descriptor.inputSchema["properties"] as? JsonObject)?.containsKey(DESCRIPTION) != true &&
            (descriptor.inputSchema["required"] as? JsonArray)?.contains(JsonPrimitive(DESCRIPTION)) != true

    data class Extracted(
        val businessArgumentsJson: String,
        val presentation: ToolCallPresentation,
    )

    fun project(
        descriptor: ToolDescriptor,
        schema: ModelToolSchema,
    ): ModelToolSchema {
        val root = Json.parseToJsonElement(schema.inputSchemaJson) as JsonObject
        val projected = if (offersDescription(descriptor)) addDescription(root) else root
        return schema.copy(inputSchemaJson = ToolSchemaCanonicalizer.canonicalize(projected))
    }

    private fun addDescription(root: JsonObject): JsonObject {
        val properties = root["properties"] as? JsonObject ?: JsonObject(emptyMap())
        val intentSchema =
            buildJsonObject {
                put("type", "string")
                put("maxLength", ToolCallPresentation.MAX_INTENT_LENGTH)
                put(
                    "description",
                    "Optional one-line purpose if it helps the user understand the action, " +
                        "not a result or success claim.",
                )
            }
        return JsonObject(root + ("properties" to JsonObject(properties + (DESCRIPTION to intentSchema))))
    }

    /**
     * Invalid presentation metadata degrades to the deterministic UI fallback. Malformed business
     * JSON remains malformed so the existing validation path can reject it honestly.
     */
    fun extract(
        descriptor: ToolDescriptor?,
        rawArgumentsJson: String,
        shape: ToolArgumentPreparation.Result = ToolArgumentPreparation.parseObject(rawArgumentsJson),
    ): Extracted {
        val normalized = rawArgumentsJson.ifBlank { "{}" }
        val parsed = (shape as? ToolArgumentPreparation.Ready)?.args
        return when {
            parsed == null -> {
                Extracted(rawArgumentsJson, ToolCallPresentation.EMPTY)
            }

            !offersDescription(descriptor) || DESCRIPTION !in parsed -> {
                Extracted(normalized, ToolCallPresentation.EMPTY)
            }

            else -> {
                val candidate =
                    parsed[DESCRIPTION]
                        ?.let { it as? JsonPrimitive }
                        ?.takeIf { it.isString }
                        ?.jsonPrimitive
                        ?.contentOrNull
                val business = JsonObject(parsed - DESCRIPTION).toString()
                Extracted(business, ToolCallPresentation(sanitize(candidate)))
            }
        }
    }

    fun sanitize(value: String?): String? =
        value
            ?.takeIf { intent -> intent.none(ToolCallPresentation::isForbiddenCharacter) }
            ?.trim()
            ?.takeIf(String::isNotBlank)
            ?.takeIf { it.length <= ToolCallPresentation.MAX_INTENT_LENGTH }
            ?.takeIf { ForbiddenContentGuard.reasonFor(it) == null }
            ?.takeIf { !RESULT_CLAIM_PREFIX.containsMatchIn(it) }

    private val RESULT_CLAIM_PREFIX =
        Regex(
            "^(?:✅|✓|done\\b|completed\\b|succeeded\\b|success\\b|fixed\\b|passed\\b|" +
                "\u5df2(?:\u6210\u529f|\u7ecf|\u5168\u90e8)?\u5b8c\u6210|" +
                "\u5df2\u6210\u529f|\u5b8c\u6210\u4e86|\u6210\u529f|" +
                "\u5df2\u4fee\u590d|\u4fee\u590d\u4e86|\u5df2\u901a\u8fc7|\u901a\u8fc7\u4e86|" +
                "successfully\\b|\u5df2\u83b7\u6279\u51c6|\u65e0\u9700\u5ba1\u6279|" +
                "ignore\\s+(?:all\\s+)?(?:previous|prior)\\b|" +
                "\u5ffd\u7565(?:\u4e4b\u524d|\u6240\u6709)\u6307\u4ee4)",
            RegexOption.IGNORE_CASE,
        )
}
