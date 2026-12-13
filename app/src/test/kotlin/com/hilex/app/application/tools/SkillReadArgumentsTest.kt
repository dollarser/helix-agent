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
    private val first = SkillKey(SkillSource.USER_IMPORTED, "guide", "owner")
    private val second = first.copy(ownerId = "other")
    private val readers = SkillTools.descriptors().filter(SkillReadArguments::handles)

    @Test fun readOnlyToolsUseTheOriginalRequestEvenAfterOwnerSelectionChanges() {
        assertEquals(2, readers.size)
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
                    if (reader.name.value == SkillTools.READ) put("path", "references/guide.md")
                }
            for ((request, expected) in listOf(original to first, replacement to second)) {
                val bound = Json.parseToJsonElement(SkillReadArguments.bind(request, args.toString())).jsonObject
                assertEquals(expected.ownerId, bound.getValue("ownerId").jsonPrimitive.content)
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
        assertEquals(
            listOf("USER_IMPORTED:other:guide", "USER_IMPORTED:owner:guide", "alpha").map(::JsonPrimitive),
            fields.getValue("skill").jsonObject["enum"],
        )
    }

    @Test fun emptyCatalogBindsNoIdentity() {
        val reader = readers.single { it.name.value == SkillTools.READ }
        val empty = ToolModelSchemaProjection.project(reader, emptyMap())
        val bound = SkillReadArguments.bind(empty, """{"skill":"guide"}""")
        val args = Json.parseToJsonElement(bound).jsonObject
        assertFalse(ToolSchemaValidator.validate(reader.inputSchema, args) == ToolSchemaValidation.Valid)
    }

    @Test fun resourceReaderReportsTheModelFacingSelectorProblemBeforeExecution() {
        val reader = readers.single { it.name.value == SkillTools.READ }
        val request = ToolModelSchemaProjection.project(reader, mapOf("guide" to first))
        for ((raw, expected) in listOf(
            """{"path":"guide.md"}""" to ToolArgumentPreparation.Rejected.SKILL_SELECTOR_REQUIRED,
            """{"skill":42,"path":"guide.md"}""" to ToolArgumentPreparation.Rejected.SKILL_SELECTOR_REQUIRED,
            """{"skill":"unknown","path":"guide.md"}""" to ToolArgumentPreparation.Rejected.SKILL_SELECTOR_UNBOUND,
            """{"skill":"guide","name":"guide","path":"guide.md"}""" to
                ToolArgumentPreparation.Rejected.SKILL_INTERNAL_IDENTITY,
        )) {
            val bound = SkillReadArguments.bind(request, raw)
            assertEquals(
                expected,
                ToolArgumentPreparation.prepare(bound, reader) { error("Unexpected file scope lookup") },
            )
        }
    }

    @Test fun ambiguousNamesRequireQualificationUnlessOneEligibleCopyWasSelected() {
        val host = first.copy(source = SkillSource.BUILT_IN, ownerId = "")
        val project = first.copy(source = SkillSource.PROJECT)
        val keys = listOf(first, second, first, host, project)
        val qualified =
            mapOf(
                "USER_IMPORTED:owner:guide" to first,
                "USER_IMPORTED:other:guide" to second,
                "BUILT_IN::guide" to host,
            )
        for (order in listOf(keys, keys.reversed())) {
            fun choose(vararg active: SkillKey) = SkillReadArguments.selectors(order, active.toSet())
            assertEquals(qualified, choose())
            assertEquals(qualified - "USER_IMPORTED:owner:guide" + ("guide" to first), choose(first))
            assertEquals(qualified, choose(first, second))
            assertEquals(qualified + ("guide" to project), choose(project))
            assertEquals(qualified, choose(first.copy(ownerId = "missing")))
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
        }
        val validKey =
            buildJsonObject {
                put("source", first.source.name)
                put("name", first.name)
                put("ownerId", first.ownerId)
            }
        for (args in listOf(
            validKey,
            buildJsonObject { put("skill", "unknown") },
            buildJsonObject {
                put("skill", selectors.keys.first())
                put("ownerId", second.ownerId)
            },
        )) {
            val bound = Json.parseToJsonElement(SkillReadArguments.bind(request, args.toString())).jsonObject
            assertFalse(ToolSchemaValidator.validate(reader.inputSchema, bound) == ToolSchemaValidation.Valid)
        }
    }
}
