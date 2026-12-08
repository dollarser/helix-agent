package com.hilex.app.knowledge

import com.hilex.core.model.citation.Citation
import com.hilex.tools.framework.ToolExecutorResult
import com.hilex.tools.framework.ToolSchemaValidation
import com.hilex.tools.framework.ToolSchemaValidator
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class KnowledgeOriginalOfficeToolsTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun selectedSearchBindsEachOfficeMatchToItsFileLocationAndCodePointOffset() {
        for ((format, unit) in listOf("docx" to "block", "pptx" to "slide", "ppt" to "slide")) {
            val body = "lead\n\n𐐷 evidence"
            val revision = knowledgeHash("original-$format")
            val f = KnowledgeReferenceFixture(temporary.newFolder(), body, "SOURCE", "INCOMPLETE", revision)
            f.extraction =
                Json
                    .parseToJsonElement(
                        """[{"format":"$format","fileIndex":1,"offsetUnit":"utf16","textStart":6,
                    "${unit}s":[{"$unit":3,"start":0,"end":11}]}]""",
                    ).jsonArray
            f.originalLocations[KnowledgeOriginalLocation(1, unit, 3)] = "𐐷 evidence beyond preview"
            val search = f.execute("knowledge_search", f.scoped(f.args("""{"query":"evidence"}""")))
            val hit =
                (search as ToolExecutorResult.Completed)
                    .output.jsonObject
                    .getValue("items")
                    .jsonArray
                    .single()
            val args = hit.jsonObject.getValue("originalRead").jsonObject
            assertEquals(2, args.getValue("offset").jsonPrimitive.int)
            assertEquals(revision, args.getValue("contentHash").jsonPrimitive.content)
            val request = f.scoped(JsonObject(args + ("limit" to JsonPrimitive(8))))
            val descriptor = KnowledgeReadTools.descriptor(false)
            assertEquals(ToolSchemaValidation.Valid, ToolSchemaValidator.validate(descriptor.inputSchema, request))
            val read = f.execute("knowledge_read", request) as ToolExecutorResult.Completed
            assertEquals(ToolSchemaValidation.Valid, ToolSchemaValidator.validate(descriptor.outputSchema, read.output))
            val page = read.output.jsonObject
            assertEquals("evidence", page.getValue("text").jsonPrimitive.content)
            val citation = requireNotNull(Citation.parse(page.getValue("citation").jsonPrimitive.content))
            assertEquals(1, citation.fileIndex)
            assertEquals(3, citation.block ?: citation.slide)
            assertEquals(revision, citation.revision)
            assertEquals(2, citation.start)
            assertEquals(10, citation.end)
            val next = JsonObject(request + ("offset" to page.getValue("nextOffset")))
            val tail = f.execute("knowledge_read", next) as ToolExecutorResult.Completed
            assertEquals(
                " beyond ",
                tail.output.jsonObject
                    .getValue("text")
                    .jsonPrimitive.content,
            )
            assertFalse(f.enabled)
        }
    }

    @Test fun malformedMixedAndUnsharedLocationsNeverOpenAnOriginal() {
        val f = KnowledgeReferenceFixture(temporary.root, "Preview", "SOURCE")
        f.enabled = true
        for (selector in listOf(
            "\"block\":1",
            "\"fileIndex\":0",
            "\"fileIndex\":0,\"slide\":0",
            "\"fileIndex\":0,\"block\":1,\"slide\":1",
            "\"fileIndex\":0,\"page\":1,\"block\":1",
        )) {
            val args = f.scoped(f.args("""{"kind":"source","id":"selected",$selector}"""))
            assertTrue(f.execute("knowledge_read", args) is ToolExecutorResult.Failed)
        }
        for ((kind, id) in listOf("source" to "private", "note" to "selected")) {
            val args = f.scoped(f.args("""{"kind":"$kind","id":"$id","fileIndex":0,"slide":1}"""))
            assertTrue(f.execute("knowledge_read", args) is ToolExecutorResult.Failed)
        }
        val stale = f.args("""{"kind":"source","id":"selected","fileIndex":0,"block":1,"offset":1}""")
        assertFailure("KNOWLEDGE_REVISION_REQUIRED", f.execute("knowledge_read", f.scoped(stale)))
        val wrong = JsonObject(stale + ("contentHash" to JsonPrimitive(knowledgeHash("wrong"))))
        assertFailure("KNOWLEDGE_SOURCE_CHANGED", f.execute("knowledge_read", f.scoped(wrong)))
        assertTrue(f.originalReads.isEmpty())
    }

    @Test fun changedRevisionRevokedLibraryOrForbiddenOriginalCannotDeliverText() {
        val f = KnowledgeReferenceFixture(temporary.root, "Preview", "SOURCE")
        val location = KnowledgeOriginalLocation(0, "slide", 1)
        val args = f.args("""{"kind":"source","id":"selected","fileIndex":0,"slide":1}""")
        f.originalLocations[location] = "sk-" + "A".repeat(20)
        assertFailure("KNOWLEDGE_CONTENT_BLOCKED", f.execute("knowledge_read", f.scoped(args)))
        f.originalLocations[location] = "Private slide"
        f.enabled = true
        f.afterOriginalRead = { f.enabled = false }
        assertFailure("KNOWLEDGE_LIBRARY_ACCESS_REVOKED", f.execute("knowledge_read", args))
        f.afterOriginalRead = { f.documents["selected"] = "Changed preview" }
        assertFailure("KNOWLEDGE_SOURCE_CHANGED", f.execute("knowledge_read", f.scoped(args)))
    }

    @Test fun replacingTheSelectedManifestDuringReadNeverReturnsOriginalText() {
        val f = KnowledgeReferenceFixture(temporary.root, "Preview", "SOURCE")
        f.enabled = true // A selected read must never fall back to this grant.
        f.originalLocations[KnowledgeOriginalLocation(0, "block", 1)] = "Original text"
        f.afterOriginalRead = { f.input = f.input.copy(knowledgeReferences = emptyList()) }
        val args = f.scoped(f.args("""{"kind":"source","id":"selected","fileIndex":0,"block":1}"""))
        assertFailure("KNOWLEDGE_REFERENCE_CHANGED", f.execute("knowledge_read", args))
        assertEquals(listOf("selected"), f.originalReads)
    }

    private fun assertFailure(
        code: String,
        result: ToolExecutorResult,
    ) {
        val failure = result as ToolExecutorResult.Failed
        assertTrue(failure.detail, failure.detail.startsWith("$code:"))
    }
}
