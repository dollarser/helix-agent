package com.hilex.app.application.tools

import com.hilex.extensions.skills.SkillKey
import com.hilex.extensions.skills.SkillSource
import com.hilex.extensions.skills.SkillTools
import com.hilex.tools.framework.ToolSchemaValidation
import com.hilex.tools.framework.ToolSchemaValidator
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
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

    @Test fun duplicateNamesHaveDistinctSelectorsAndForgedKeysFailDispatchValidation() {
        val keys = listOf(first, second, first.copy(ownerId = "other"))
        val selectors = SkillReadArguments.selectors(keys)
        assertEquals(keys.toSet(), selectors.values.toSet())
        assertFalse("guide" in selectors)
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
            buildJsonObject { put("skill", "guide") },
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
