package com.hilex.app.application.tools

import com.helix.core.model.ModelToolSchema
import com.helix.extensions.skills.SkillKey
import com.helix.extensions.skills.SkillTools
import com.helix.tools.framework.ToolDescriptor
import com.helix.tools.framework.ToolOrigin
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
    private val pinnedTools = setOf(SkillTools.READ, SkillTools.READ_RESOURCE, SkillTools.SCRIPTS, "skills_run")
    private val identityFields = setOf("source", "ownerId", "name", "snapshotHash")

    fun handles(descriptor: ToolDescriptor?): Boolean =
        descriptor?.origin == ToolOrigin.BuiltInOrigin && descriptor.name.value in pinnedTools

    fun selectors(keys: List<SkillKey>): Map<String, SkillKey> =
        buildMap {
            for ((name, group) in keys.distinct().groupBy { it.name }.toSortedMap()) {
                if (group.size == 1) {
                    put(name, group.single())
                } else {
                    for ((scope, versions) in group.groupBy { "${it.source}:${it.ownerId}:$name" }) {
                        versions.sortedBy { it.snapshotHash }.forEachIndexed { index, key ->
                            put(if (versions.size == 1) scope else "$scope#${index + 1}", key)
                        }
                    }
                }
            }
        }

    fun project(
        schema: ModelToolSchema,
        skills: Map<String, SkillKey>,
    ): ModelToolSchema {
        val original = Json.parseToJsonElement(schema.inputSchemaJson).jsonObject
        val parameters = original.getValue("properties").jsonObject - identityFields
        val required = original.getValue("required").jsonArray.filter { it.jsonPrimitive.content in parameters }
        val properties =
            buildJsonObject {
                put(
                    "skill",
                    buildJsonObject {
                        put("type", "string")
                        if (skills.isNotEmpty()) put("enum", JsonArray(skills.keys.map(::JsonPrimitive)))
                    },
                )
                parameters.forEach { (name, schema) -> put(name, schema) }
            }
        return schema.copy(
            inputSchemaJson =
                JsonObject(
                    original +
                        mapOf(
                            "properties" to properties,
                            "required" to JsonArray(listOf(JsonPrimitive("skill")) + required),
                        ),
                ).toString(),
            skillReadBindings =
                skills.mapValues { (_, key) ->
                    mapOf(
                        "source" to key.source.name,
                        "ownerId" to key.ownerId,
                        "name" to key.name,
                        "snapshotHash" to key.snapshotHash,
                    )
                },
        )
    }

    fun bind(
        schema: ModelToolSchema,
        arguments: String,
    ): String {
        val args = Json.parseToJsonElement(arguments).jsonObject
        val selector = (args["skill"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        val key = schema.skillReadBindings[selector]
        // Keep an invalid selector in the arguments so the dispatcher's exact-key schema rejects the call.
        if (key == null || args.keys.any { it in identityFields }) {
            return JsonObject(args + ("skill" to (args["skill"] ?: JsonPrimitive("")))).toString()
        }
        return JsonObject(args - "skill" + key.mapValues { JsonPrimitive(it.value) }).toString()
    }
}
