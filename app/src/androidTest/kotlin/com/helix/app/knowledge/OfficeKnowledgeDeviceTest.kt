package com.helix.app.knowledge

import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import androidx.test.platform.app.InstrumentationRegistry
import com.helix.app.documents.writeDocxFixture
import com.helix.app.documents.writePptxTableFixture
import com.helix.core.model.citation.Citation
import com.helix.core.storage.HelixStorage
import com.helix.core.storage.knowledge.CollectedSource
import com.helix.core.storage.knowledge.KnowledgeStore
import com.helix.tools.framework.ToolExecutorResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

/** Real content URI capture, Office parser, selected tool executor and citation resolver; no model required. */
class OfficeKnowledgeDeviceTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext

    @Test fun binaryPowerPointSearchesNotesAndReadsOnlySelectedSlide() =
        journey(Example("ppt", "slide", "Speaker amber only", "Amber closing 月", "Speaker cobalt only"))

    @Test fun openXmlPowerPointSearchesNotesAndReadsOnlySelectedSlide() =
        journey(Example("pptx", "slide", "Indigo speaker 2", "Indigo slide 2", "Indigo speaker 1"))

    @Test fun wordSearchesTableTextAndReadsOnlySelectedBlock() = journey(Example("docx", "block", "42", "42", "中文文档测试"))

    private data class Example(
        val format: String,
        val selector: String,
        val query: String,
        val body: String,
        val other: String,
    )

    private fun journey(example: Example) =
        runBlocking(Dispatchers.IO) {
            val name = "office-knowledge-${UUID.randomUUID()}"
            val root = context.cacheDir.resolve(name)
            check(root.mkdir())
            val db = "$name.db"
            val storage = HelixStorage.open(context, db, root.resolve("content"))
            val store = KnowledgeStore(KnowledgeFixtureDocuments(), KnowledgeFixtureDocuments())
            val service = KnowledgeService(context, store = store)
            try {
                service.recovery.join()
                val item = capture(service, example.format, root)
                assertTrue(item.extracted.contains(example.query))
                assertEquals(item.id, service.search(example.query).single().id)
                val reference = service.references.select("SOURCE", item.id)
                val selection = OfficeKnowledgeSelection(storage, service, reference)
                val results = selection.search(example.query).output()
                assertEquals("selected_revisions", results.string("scope"))
                val hits = results.getValue("items").jsonArray.map { it.jsonObject }
                assertTrue(hits.isNotEmpty())
                assertTrue(hits.all { it.string("id") == item.id && example.query in it.string("excerpt") })
                val hint = hits.single().getValue("originalRead").jsonObject
                assertEquals("0", hint.string("fileIndex"))
                assertEquals("2", hint.string(example.selector))
                assertEquals(reference.sourceHash, hint.string("contentHash"))
                assertTrue(
                    selection
                        .read(hint)
                        .output()
                        .string("text")
                        .startsWith(example.query),
                )
                val result = selection.read(JsonObject(hint - "offset")).output()
                assertEquals(example.format, result.string("format"))
                assertEquals("2", result.string(example.selector))
                if (example.selector == "block") {
                    assertEquals("1", result.string("table"))
                    assertEquals("1", result.string("row"))
                }
                val text = result.string("text")
                assertTrue(text, example.body in text && example.query in text)
                assertFalse(text, example.other in text)
                val raw = result.string("citation")
                val citation = requireNotNull(Citation.parse(raw))
                assertEquals(item.id, citation.id)
                assertEquals(reference.sourceHash, citation.revision)
                assertEquals("0", Uri.parse(raw).getQueryParameter("file"))
                assertEquals("2", Uri.parse(raw).getQueryParameter(example.selector))
                val excerpt = requireNotNull(service.resolveCitation(citation)).excerpt
                assertEquals(text, excerpt)
                if (example.format == "pptx") assertTrue(excerpt, "Indigo slide 2\t\t80" in excerpt)
                verifyBoundaries(service, store, selection, item, example, citation)
            } finally {
                service.close()
                storage.close()
                context.deleteDatabase(db)
                root.deleteRecursively()
            }
        }

    private suspend fun verifyBoundaries(
        service: KnowledgeService,
        store: KnowledgeStore,
        selection: OfficeKnowledgeSelection,
        item: CollectedSource,
        example: Example,
        citation: Citation,
    ) {
        val unselected = "UNSHARED office fixture"
        service
            .capture(
                Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, unselected),
                "fixture",
            ).join()
        val otherId = requireNotNull(service.openRequests.value)
        assertEquals(unselected, requireNotNull(store.get(otherId)).rawText)
        assertTrue(
            selection
                .search(unselected)
                .output()
                .getValue("items")
                .jsonArray
                .isEmpty(),
        )
        selection.read(example.selector, otherId).assertFailure("KNOWLEDGE_NOT_SHARED")
        // Change bytes without updating the persisted identity. A cached preview cannot substitute for the original.
        val original = knowledgeOriginal(store, item, 0)
        val directory = "originals/${item.id}"
        val changed = store.documents.save(directory, original.name, byteArrayOf(1, 2, 3), original)
        selection.read(example.selector).assertFailure("KNOWLEDGE_SOURCE_CHANGED")
        store.documents.save(directory, original.name, original.bytes, changed)
        store.save(item.copy(extracted = "Different revision"))
        selection.read(example.selector).assertFailure("KNOWLEDGE_SOURCE_CHANGED")
        assertNull(service.resolveCitation(citation))
    }

    private suspend fun capture(
        service: KnowledgeService,
        format: String,
        root: File,
    ): CollectedSource {
        val file = root.resolve("fixture.$format")
        if (format == "docx") {
            writeDocxFixture(file)
        } else if (format == "pptx") {
            writePptxTableFixture(file)
        } else {
            instrumentation.context.assets.open("documents/presentation-smoke.$format").use { input ->
                file.outputStream().use { input.copyTo(it) }
            }
        }
        val mime =
            when (format) {
                "ppt" -> "application/vnd.ms-powerpoint"
                "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
                "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                else -> error("Unknown fixture: $format")
            }
        val resolver = context.contentResolver
        val values =
            ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "${root.name}.$format")
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
        val uri = requireNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values))
        try {
            requireNotNull(resolver.openOutputStream(uri)).use { out -> file.inputStream().use { it.copyTo(out) } }
            assertEquals(
                1,
                resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null),
            )
            service
                .capture(
                    Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri),
                    "fixture",
                ).join()
            assertFalse(service.captureError.value)
            return service.items.value.single().also {
                assertArrayEquals(
                    file.readBytes(),
                    service.originalBytes(it, 0),
                )
            }
        } finally {
            assertEquals(1, resolver.delete(uri, null, null))
        }
    }

    private fun ToolExecutorResult.assertFailure(code: String) {
        check(this is ToolExecutorResult.Failed) { toString() }
        assertTrue(detail, detail.substringBefore(':') == code && sideEffectFree)
    }

    private fun ToolExecutorResult.output(): JsonObject {
        check(this is ToolExecutorResult.Completed) { toString() }
        return output.jsonObject
    }

    private fun JsonObject.string(key: String) = getValue(key).jsonPrimitive.content
}
