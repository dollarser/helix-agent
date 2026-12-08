package com.hilex.app.knowledge

import com.hilex.core.model.CancelSignal
import com.hilex.core.model.TextAttachmentKind
import com.hilex.core.storage.knowledge.CollectedSource
import com.hilex.core.storage.knowledge.KnowledgeStore
import com.hilex.feature.files.DocumentTextExtractor
import com.hilex.feature.files.ExtractedText
import com.hilex.tools.android.HttpFetchBridge
import com.hilex.tools.android.HttpFetchRequest
import com.hilex.tools.android.HttpFetchStatus
import com.hilex.tools.android.PublicXPost
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import org.json.JSONArray

internal class KnowledgeExtractor(
    private val store: KnowledgeStore,
    private val fetcher: HttpFetchBridge,
    private val pdf: KnowledgePdfExtraction,
) {
    @Suppress("TooGenericExceptionCaught") // Failed extraction is durable, never a fabricated success.
    suspend fun extract(original: CollectedSource) {
        val working = store.save(original.copy(state = "EXTRACTING", extraction = "", extracted = ""))
        val sections = mutableListOf<String>()
        val notes = mutableListOf<String>()
        val reports = mutableListOf<kotlinx.serialization.json.JsonObject>()
        val post = PublicXPost.parse(original.sourceUrl)
        if (post == null && original.rawText.isNotBlank()) sections += original.rawText
        try {
            val files = extractFiles(original, sections, notes, reports)
            if (post != null) {
                extractPost(post, sections, notes)
            } else if (original.sourceUrl.isNotBlank()) {
                extractLink(original, sections, notes)
            }
            val combined = sections.joinToString("\n\n")
            if (combined.length > MAX_KNOWLEDGE_TEXT) notes += "truncated"
            store.save(
                working.copy(
                    state = if (notes.isEmpty()) "READY" else "INCOMPLETE",
                    extracted = knowledgeTextPrefix(combined, MAX_KNOWLEDGE_TEXT),
                    filesJson = files,
                    detail = notes.distinct().joinToString(","),
                    extraction =
                        kotlinx.serialization.json
                            .JsonArray(reports)
                            .toString(),
                ),
            )
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (failure: com.hilex.extensions.documents.DocumentException) {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            store.save(working.copy(state = "FAILED", detail = "pdf-${failure.code}"))
        } catch (_: Exception) {
            store.save(working.copy(state = "FAILED", detail = "extraction-failed"))
        }
    }

    private suspend fun extractPost(
        post: PublicXPost,
        sections: MutableList<String>,
        notes: MutableList<String>,
    ) {
        val context = kotlinx.coroutines.currentCoroutineContext()
        val markdown =
            post.markdown(
                object : CancelSignal {
                    override fun isCancelled() = !context.isActive
                },
            )
        context.ensureActive()
        if (markdown == null) {
            notes += "x-post-unavailable"
        } else {
            sections += markdown
            if (post.embedMayBePartial) notes += "x-post-unverified"
        }
    }

    private suspend fun extractFiles(
        item: CollectedSource,
        sections: MutableList<String>,
        notes: MutableList<String>,
        reports: MutableList<kotlinx.serialization.json.JsonObject>,
    ): String {
        val files = JSONArray(item.filesJson)
        for (index in 0 until files.length()) {
            val mime = files.getJSONObject(index).getString("mime")
            val original = knowledgeOriginal(store, item, index)
            val bytes = original.bytes
            files.getJSONObject(index).put("sha256", original.hash).put("size", bytes.size)
            val office = knowledgeOfficeFormat(mime, files.getJSONObject(index).optString("name"))
            if (mime == "application/pdf" || office != null) {
                reports += extractStructured(index, office, bytes, sections, notes)
                continue
            }
            appendResult(extractSimple(mime, bytes), sections, notes)
        }
        return files.toString()
    }

    private suspend fun extractStructured(
        index: Int,
        office: String?,
        bytes: ByteArray,
        sections: MutableList<String>,
        notes: MutableList<String>,
    ): kotlinx.serialization.json.JsonObject {
        val previousEnd = sections.sumOf { it.length } + (sections.size - 1).coerceAtLeast(0) * 2
        val prefix = minOf(MAX_KNOWLEDGE_TEXT, previousEnd + if (sections.isEmpty()) 0 else 2)
        val budget = MAX_KNOWLEDGE_TEXT - prefix
        val result = office?.let { pdf.extractOffice(bytes, it, budget) } ?: pdf.extract(bytes, budget)
        if (result.text.isNotEmpty()) sections += result.text
        if (result.incomplete) notes += if (office == null) "pdf-text-only" else "office-text-only"
        if (result.text.isBlank()) notes += "no-readable-text"
        val start = if (result.text.isEmpty()) minOf(previousEnd, MAX_KNOWLEDGE_TEXT) else prefix
        return kotlinx.serialization.json.JsonObject(
            result.coverage +
                mapOf(
                    "fileIndex" to kotlinx.serialization.json.JsonPrimitive(index),
                    "textStart" to kotlinx.serialization.json.JsonPrimitive(start),
                ),
        )
    }

    private fun extractSimple(
        mime: String,
        bytes: ByteArray,
    ): ExtractedText =
        when {
            mime == "text/html" -> DocumentTextExtractor.extract(TextAttachmentKind.HTML, bytes)
            mime.startsWith("text/") -> boundedText(bytes.toString(Charsets.UTF_8))
            else -> ExtractedText.Unreadable
        }

    private fun boundedText(text: String): ExtractedText =
        if (text.length > MAX_KNOWLEDGE_TEXT) {
            ExtractedText.Truncated(knowledgeTextPrefix(text, MAX_KNOWLEDGE_TEXT))
        } else {
            ExtractedText.Success(text)
        }

    private fun appendResult(
        result: ExtractedText,
        sections: MutableList<String>,
        notes: MutableList<String>,
    ) {
        when (result) {
            is ExtractedText.Success -> {
                if (result.text.isNotBlank()) sections += result.text else notes += "no-readable-text"
            }

            is ExtractedText.Truncated -> {
                sections += result.text
                notes += "truncated"
            }

            ExtractedText.Unreadable -> {
                notes += "original-only"
            }
        }
    }

    private fun extractLink(
        item: CollectedSource,
        sections: MutableList<String>,
        notes: MutableList<String>,
    ) {
        val response =
            fetcher.fetch(
                HttpFetchRequest(
                    item.sourceUrl,
                    "GET",
                    1024 * 1024,
                    System.currentTimeMillis() + 20_000,
                ),
            )
        if (response.status == HttpFetchStatus.FETCHED && response.httpStatus in 200..299 &&
            response.contentType.contains("html")
        ) {
            store.documents.save(
                "originals/${item.id}",
                "public-page.html",
                response.body.toByteArray(),
                mimeType = "text/html",
            )
            val result = DocumentTextExtractor.extract(TextAttachmentKind.HTML, response.body.toByteArray())
            appendResult(result, sections, notes)
            notes += "public-page-unverified"
            if (response.truncated || response.body.length < 200) notes += "limited-page"
        } else {
            notes += "link-unavailable"
        }
    }
}
