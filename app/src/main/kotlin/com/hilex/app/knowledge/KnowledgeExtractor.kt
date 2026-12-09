package com.hilex.app.knowledge

import com.hilex.core.model.CancelSignal
import com.hilex.core.model.TextAttachmentKind
import com.hilex.core.storage.knowledge.CollectedSource
import com.hilex.core.storage.knowledge.KnowledgeStore
import com.hilex.core.storage.knowledge.PostMedia
import com.hilex.core.storage.knowledge.PostMediaKind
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
import java.io.File

internal class KnowledgeExtractor(
    private val store: KnowledgeStore,
    private val fetcher: HttpFetchBridge,
    private val pdf: KnowledgePdfExtraction,
    private val videoDirectory: File,
) {
    @Suppress("TooGenericExceptionCaught") // Failed extraction is durable, never a fabricated success.
    suspend fun extract(original: CollectedSource) {
        val working = store.save(original.copy(state = "EXTRACTING"))
        val sections = mutableListOf<String>()
        val notes = mutableListOf<String>()
        val reports = mutableListOf<kotlinx.serialization.json.JsonObject>()
        val post = PublicXPost.parse(original.sourceUrl)
        if (post == null && original.rawText.isNotBlank()) sections += original.rawText
        try {
            val files = extractFiles(original, sections, notes, reports)
            val link =
                when {
                    post != null -> {
                        extractPost(post, original, sections, notes)
                    }

                    original.sourceUrl.isNotBlank() -> {
                        val title = extractLink(original, sections, notes)
                        ExtractedLink(original.postMedia, title)
                    }

                    else -> {
                        ExtractedLink(original.postMedia, null)
                    }
                }
            val combined = sections.joinToString("\n\n")
            if (combined.length > MAX_KNOWLEDGE_TEXT) notes += "truncated"
            val body =
                if (working.hasEditedBody) working.extracted else knowledgeTextPrefix(combined, MAX_KNOWLEDGE_TEXT)
            store.save(
                working.copy(
                    state = if (notes.isEmpty()) "READY" else "INCOMPLETE",
                    extracted = body,
                    title = link.title?.takeIf { working.automaticLinkTitle } ?: working.title,
                    filesJson = files,
                    postMedia = link.media,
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

    private data class ExtractedLink(
        val media: List<PostMedia>,
        val title: String?,
    )

    private suspend fun extractPost(
        post: PublicXPost,
        original: CollectedSource,
        sections: MutableList<String>,
        notes: MutableList<String>,
    ): ExtractedLink {
        val context = kotlinx.coroutines.currentCoroutineContext()
        val cancel =
            object : CancelSignal {
                override fun isCancelled() = !context.isActive
            }
        val content =
            post.read(
                cancel,
                videoDirectory,
                processVideo = { video ->
                    context.ensureActive()
                    postMediaOrNull {
                        val hash = saveKnowledgePostVideo(store, original.id, video.file)
                        PostMedia(PostMediaKind.VIDEO, hash, video.index)
                    }
                },
                processPhoto = { photo ->
                    context.ensureActive()
                    postMediaOrNull {
                        val hash = saveKnowledgePostImage(store, original.id, photo.bytes)
                        PostMedia(PostMediaKind.IMAGE, hash, photo.index)
                    }
                },
            )
        context.ensureActive()
        if (content != null) {
            sections += post.quotedMarkdown(content.text)
            notes += content.issues.map { it.knowledgeDetail() }
            val media =
                if (content.mediaIncomplete) {
                    mergePostMedia(
                        original.postMedia,
                        content.media,
                    )
                } else {
                    content.media
                }
            return ExtractedLink(media, postTitle(sections.last()))
        }
        val preview = post.preview(cancel)
        context.ensureActive()
        return usePostPreview(original, preview, sections, notes)
    }

    private fun usePostPreview(
        original: CollectedSource,
        preview: PublicXPost.Preview?,
        sections: MutableList<String>,
        notes: MutableList<String>,
    ): ExtractedLink {
        val hasPreviousExtraction = !original.hasEditedBody && original.extracted.isNotBlank()
        val markdown =
            when {
                hasPreviousExtraction && preview?.mayBePartial != false -> {
                    sections.clear()
                    notes += "x-post-refresh-incomplete"
                    original.extracted
                }

                preview == null -> {
                    notes += "x-post-unavailable"
                    null
                }

                else -> {
                    if (preview.mayBePartial) notes += "x-post-unverified"
                    preview.markdown
                }
            }
        if (markdown != null) sections += markdown
        return ExtractedLink(original.postMedia, markdown?.let(::postTitle))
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
    ): String? {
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
            return if (item.automaticLinkTitle) sharedPageTitle(response.body) else null
        } else {
            notes += "link-unavailable"
            return null
        }
    }
}

internal fun mergePostMedia(
    previous: List<PostMedia>,
    saved: List<PostMedia>,
): List<PostMedia> =
    (previous + saved)
        .associateBy { it.index }
        .toSortedMap()
        .values
        .toList()

// A local decode or storage failure omits only that attachment.
@Suppress("TooGenericExceptionCaught")
private inline fun postMediaOrNull(save: () -> PostMedia): PostMedia? =
    try {
        save()
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (_: Exception) {
        null
    }

internal fun PublicXPost.MediaIssue.knowledgeDetail(): String =
    when (this) {
        PublicXPost.MediaIssue.VIDEO_TOO_LARGE -> "x-post-video-too-large"
        PublicXPost.MediaIssue.VIDEO_UNAVAILABLE -> "x-post-video-unavailable"
        PublicXPost.MediaIssue.PHOTO_UNAVAILABLE -> "x-post-photos-incomplete"
        PublicXPost.MediaIssue.MEDIA_INCOMPLETE -> "x-post-media-incomplete"
    }
