package com.hilex.app.application.tools

import com.hilex.core.model.ModelToolSchema
import com.hilex.extensions.skills.SkillKey
import com.hilex.extensions.skills.SkillSource
import com.hilex.extensions.skills.SkillTools
import com.hilex.tools.framework.ToolDescriptor
import com.hilex.tools.framework.ToolOrigin
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

internal object SkillReadArguments {
    private val boundTools = setOf(SkillTools.READ, SkillTools.SCRIPTS, "skills_run")
    private val identityFields = setOf("source", "ownerId", "name")

    fun handles(descriptor: ToolDescriptor?): Boolean =
        descriptor?.origin == ToolOrigin.BuiltInOrigin && descriptor.name.value in boundTools

    fun selectors(
        keys: List<SkillKey>,
        activated: Set<SkillKey> = emptySet(),
    ): Map<String, SkillKey> =
        buildMap {
            val eligible = keys.distinct().filter { it.source != SkillSource.PROJECT || it in activated }
            for ((name, copies) in eligible.groupBy { it.name }.toSortedMap()) {
                val bare = copies.singleOrNull() ?: copies.filter { it in activated }.singleOrNull()
                for (key in copies.sortedWith(compareBy({ it.source.name }, { it.ownerId }))) {
                    put(if (key == bare) name else key.qualifiedSelector(), key)
                }
            }
        }

    fun project(
        schema: ModelToolSchema,
        skills: Map<String, SkillKey>,
    ): ModelToolSchema {
        val original = Json.parseToJsonElement(schema.inputSchemaJson).jsonObject
        val selectors = if (schema.name.value == SkillTools.READ) skills.keys else emptySet()
        return schema.copy(
            inputSchemaJson = publicSchema(original, selectors).toString(),
            skillReadBindings = bindings(skills),
        )
    }

    fun publicSchema(
        original: JsonObject,
        selectors: Set<String> = emptySet(),
    ): JsonObject {
        val parameters = original.getValue("properties").jsonObject - identityFields
        val required = original.getValue("required").jsonArray.filter { it.jsonPrimitive.content in parameters }
        val properties =
            buildJsonObject {
                put(
                    "skill",
                    buildJsonObject {
                        put("type", "string")
                        put("description", "Use the exact Skill name shown in this request.")
                        if (selectors.isNotEmpty()) {
                            put("enum", JsonArray(selectors.sorted().map(::JsonPrimitive)))
                        }
                    },
                )
                parameters.forEach { (name, schema) -> put(name, schema) }
            }
        return JsonObject(
            original +
                mapOf(
                    "properties" to properties,
                    "required" to JsonArray(listOf(JsonPrimitive("skill")) + required),
                ),
        )
    }

    fun bindings(skills: Map<String, SkillKey>): Map<String, Map<String, String>> =
        skills.mapValues { (_, key) ->
            mapOf(
                "source" to key.source.name,
                "ownerId" to key.ownerId,
                "name" to key.name,
            )
        }

    /** A remaining selector after binding means the arguments were rejected by bind. */
    fun unboundSelectorError(args: JsonObject): ToolArgumentPreparation.Rejected {
        val selector = args["skill"] as? JsonPrimitive
        return when {
            args.keys.any { it in identityFields } -> {
                ToolArgumentPreparation.Rejected.SKILL_INTERNAL_IDENTITY
            }

            selector == null || !selector.isString || selector.content.isBlank() -> {
                ToolArgumentPreparation.Rejected.SKILL_SELECTOR_REQUIRED
            }

            else -> {
                ToolArgumentPreparation.Rejected.SKILL_SELECTOR_UNBOUND
            }
        }
    }

    fun bind(
        schema: ModelToolSchema,
        arguments: String,
    ): String {
        val args = Json.parseToJsonElement(arguments).jsonObject
        val selector = (args["skill"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        val key = schema.skillReadBindings[selector]
        // Preserve an unbound selector for pre-dispatch diagnostics, including identity-only input.
        if (key == null || args.keys.any { it in identityFields }) {
            return JsonObject(args + ("skill" to (args["skill"] ?: JsonPrimitive("")))).toString()
        }
        return JsonObject(args - "skill" + key.mapValues { JsonPrimitive(it.value) }).toString()
    }
}

internal fun SkillKey.qualifiedSelector() = "${source.name}:$ownerId:$name"
