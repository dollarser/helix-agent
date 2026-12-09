package com.hilex.app.application.tools

import com.hilex.extensions.skills.SkillKey
import com.hilex.extensions.skills.SkillSource
import com.hilex.extensions.skills.SkillTools
import com.hilex.tools.framework.ToolSchemaValidation
import com.hilex.tools.framework.ToolSchemaValidator
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class SkillReadArgumentsTest {
    private val first = SkillKey(SkillSource.USER_IMPORTED, "guide", "a".repeat(64), "owner")
    private val second = first.copy(snapshotHash = "b".repeat(64))
    private val readers = SkillTools.descriptors().filter(SkillReadArguments::handles)

    @Test fun allThreeReadOnlyToolsUseTheOriginalRequestEvenAfterReplacement() {
        assertEquals(3, readers.size)
        for (reader in readers) {
            val original = ToolModelSchemaProjection.project(reader, SkillReadArguments.selectors(listOf(first)))
            val replacement = ToolModelSchemaProjection.project(reader, SkillReadArguments.selectors(listOf(second)))
            assertFalse(original.inputSchemaJson.contains("snapshotHash"))
            val fields =
                Json
                    .parseToJsonElement(original.inputSchemaJson)
                    .jsonObject
                    .getValue("properties")
                    .jsonObject
            val names =
                fields
                    .getValue("skill")
                    .jsonObject["enum"]
                    ?.jsonArray
                    ?.map { it.jsonPrimitive.content }
            assertEquals(if (reader.name.value == SkillTools.READ) listOf("guide") else null, names)
            val args =
                buildJsonObject {
                    put("skill", "guide")
                    if (reader.name.value == SkillTools.READ_RESOURCE) put("path", "references/guide.md")
                }
            for ((request, expected) in listOf(original to first, replacement to second)) {
                val bound = Json.parseToJsonElement(SkillReadArguments.bind(request, args.toString())).jsonObject
                assertEquals(expected.snapshotHash, bound.getValue("snapshotHash").jsonPrimitive.content)
                assertEquals(ToolSchemaValidation.Valid, ToolSchemaValidator.validate(reader.inputSchema, bound))
            }
        }
    }

    @Test fun paginatedListCarriesTheBodyReadersExactRequestBindingsWithoutChangingArguments() {
        val list = SkillTools.descriptors().single { it.name.value == SkillTools.LIST }
        val read = readers.single { it.name.value == SkillTools.READ }
        val keys = listOf(second, first, first.copy(name = "alpha"))
        val selectors = SkillReadArguments.selectors(keys)
        val body = ToolModelSchemaProjection.project(read, selectors)
        val page = ToolModelSchemaProjection.project(list, selectors)
        assertEquals(body.skillReadBindings, page.skillReadBindings)
        assertEquals(ToolModelSchemaProjection.project(list).inputSchemaJson, page.inputSchemaJson)
        val fields =
            Json
                .parseToJsonElement(body.inputSchemaJson)
                .jsonObject
                .getValue("properties")
                .jsonObject
        assertEquals(listOf("alpha", "guide").map(::JsonPrimitive), fields.getValue("skill").jsonObject["enum"])
    }

    @Test fun emptyCatalogBindsNoIdentity() {
        val reader = readers.single { it.name.value == SkillTools.READ }
        val empty = ToolModelSchemaProjection.project(reader, emptyMap())
        val bound = SkillReadArguments.bind(empty, """{"skill":"guide"}""")
        val args = Json.parseToJsonElement(bound).jsonObject
        assertFalse(ToolSchemaValidator.validate(reader.inputSchema, args) == ToolSchemaValidation.Valid)
    }

    @Test fun eligibleNamesPreferAcceptedCopyThenIndependentPluginAndHostWithStableTies() {
        val independent = second.copy(ownerId = "")
        val native = first.copy(source = SkillSource.BUILT_IN, ownerId = "a-plugin")
        val host = native.copy(ownerId = "")
        val project = host.copy(source = SkillSource.PROJECT, name = "project")
        val keys = listOf(first, second, independent, native, host, project)
        for (order in listOf(keys, keys.reversed())) {
            fun choose(
                eligible: List<SkillKey>,
                vararg active: SkillKey,
            ) = SkillReadArguments.selectors(eligible, active.toSet())
            assertEquals(mapOf("guide" to independent), choose(order))
            assertEquals(mapOf("guide" to native), choose(order - independent))
            assertEquals(mapOf("guide" to first), choose(order - independent - native))
            assertEquals(mapOf("guide" to host), choose(order, host))
            assertEquals(mapOf("guide" to host), choose(order, independent, host))
            assertEquals(mapOf("guide" to independent), choose(order - host, host))
        }
    }

    @Test fun forgedKeysAndUnknownNamesFailDispatchValidation() {
        val selectors = SkillReadArguments.selectors(listOf(first, second))
        val reader = readers.single { it.name.value == SkillTools.READ }
        val request = ToolModelSchemaProjection.project(reader, selectors)
        for ((selector, key) in selectors) {
            val args = buildJsonObject { put("skill", selector) }
            val bound = Json.parseToJsonElement(SkillReadArguments.bind(request, args.toString())).jsonObject
            assertEquals(key.ownerId, bound.getValue("ownerId").jsonPrimitive.content)
            assertEquals(key.snapshotHash, bound.getValue("snapshotHash").jsonPrimitive.content)
        }
        val validKey =
            buildJsonObject {
                put("source", first.source.name)
                put("name", first.name)
                put("snapshotHash", first.snapshotHash)
                put("ownerId", first.ownerId)
            }
        for (args in listOf(
            validKey,
            buildJsonObject { put("skill", "unknown") },
            buildJsonObject {
                put("skill", selectors.keys.first())
                put("snapshotHash", first.snapshotHash)
            },
        )) {
            val bound = Json.parseToJsonElement(SkillReadArguments.bind(request, args.toString())).jsonObject
            assertFalse(ToolSchemaValidator.validate(reader.inputSchema, bound) == ToolSchemaValidation.Valid)
        }
    }
}
