package com.helix.app.knowledge

import android.content.Context
import android.os.Build
import com.helix.app.documents.AndroidDocumentParser
import com.helix.app.documents.DocumentParseWork
import com.helix.core.model.TextAttachmentKind
import com.helix.extensions.documents.DocumentException
import com.helix.feature.files.DocumentTextExtractor
import com.helix.feature.files.ExtractedText
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.nio.file.Files
import java.time.Instant

/** User-imported bytes only; shares the existing isolated native parser, without issuing a tool call. */
internal class KnowledgePdfExtraction(
    private val context: Context,
) {
    private val parser = AndroidDocumentParser(context) { _, _ -> error("Import never resolves model paths") }

    data class Result(
        val text: String,
        val coverage: JsonObject,
        val incomplete: Boolean,
    )

    fun readPage(
        bytes: ByteArray,
        page: Int,
        work: DocumentParseWork,
        offset: Int,
        limit: Int,
    ): JsonObject {
        val file = Files.createTempFile(context.cacheDir.toPath(), "knowledge-page-", ".pdf").toFile()
        try {
            file.writeBytes(bytes)
            return parser.importedPdfPage(file, page, false, work, offset, limit)
        } finally {
            file.delete()
        }
    }

    fun readOffice(
        bytes: ByteArray,
        format: String,
        location: Int,
        work: DocumentParseWork,
        offset: Int,
        limit: Int,
    ): JsonObject {
        require(format in knowledgeOfficeTypes.values && location > 0 && offset >= 0 && limit in 1..4096)
        work.checkActive()
        return withOriginalFile(bytes) { file ->
            val raw = parser.importedOffice(file, format, location, work)
            KnowledgeOfficePage(format, raw, location).read(offset, limit).also { work.checkActive() }
        }
    }

    suspend fun extractOffice(
        bytes: ByteArray,
        format: String,
        budget: Int,
    ): Result {
        require(format in knowledgeOfficeTypes.values && budget in 0..MAX_KNOWLEDGE_TEXT)
        val collector = OfficeImportText(format, budget)
        if (bytes.isEmpty()) return collector.result(null, "MALFORMED_DOCUMENT")
        val coroutine = currentCoroutineContext()
        val work = DocumentParseWork(Instant.now().plusSeconds(20)) { coroutine[Job]?.isActive == false }
        var total: Int? = null
        return try {
            withOriginalFile(bytes) { file ->
                val inspection = parser.importedOffice(file, format, 1, work, inspect = true)
                val count = inspection.getValue(if (format == "docx") "blockCount" else "slideCount").jsonPrimitive.int
                require(count >= 0)
                total = count
                while (collector.count < count && collector.hasCapacity) {
                    coroutine.ensureActive()
                    val start = collector.count + 1
                    val page = KnowledgeOfficePage(format, parser.importedOffice(file, format, start, work), start)
                    check(page.total == count)
                    collector.append(page)
                }
                collector.result(count, null)
            }
        } catch (failure: DocumentException) {
            coroutine.ensureActive()
            collector.result(total, failure.code)
        }
    }

    private inline fun <T> withOriginalFile(
        bytes: ByteArray,
        read: (java.io.File) -> T,
    ): T {
        val file = Files.createTempFile(context.cacheDir.toPath(), "knowledge-original-", null).toFile()
        return try {
            file.writeBytes(bytes)
            read(file)
        } finally {
            file.delete()
        }
    }

    suspend fun extract(
        bytes: ByteArray,
        budget: Int = MAX_KNOWLEDGE_TEXT,
    ): Result {
        if (Build.VERSION.SDK_INT < 35 &&
            (
                Build.VERSION.SDK_INT < 31 || android.os.ext.SdkExtensions
                    .getExtensionVersion(Build.VERSION_CODES.S) < 13
            )
        ) {
            return limited(bytes, budget)
        }
        val job = currentCoroutineContext()[Job]
        val work = DocumentParseWork(Instant.now().plusSeconds(20)) { job?.isActive == false }
        val file = Files.createTempFile(context.cacheDir.toPath(), "knowledge-pdf-", ".pdf").toFile()
        try {
            file.writeBytes(bytes)
            val inspection = parser.importedPdfPage(file, 1, true, work)
            val total = inspection.getValue("pageCount").jsonPrimitive.int
            val collector = PdfImportText(budget)
            var page = 1
            var failure: String? = null
            while (page <= total && collector.hasCapacity && failure == null) {
                currentCoroutineContext().ensureActive()
                val result =
                    try {
                        parser.importedPdfPage(file, page, false, work)
                    } catch (error: DocumentException) {
                        currentCoroutineContext().ensureActive()
                        failure = error.code
                        null
                    }
                result?.let { collector.append(page, it) }
                page++
            }
            return collector.result(total, failure)
        } finally {
            file.delete()
        }
    }

    private fun limited(
        bytes: ByteArray,
        budget: Int,
    ): Result {
        val extracted = DocumentTextExtractor.extract(TextAttachmentKind.PDF, bytes)
        val text =
            when (extracted) {
                is ExtractedText.Success -> extracted.text
                is ExtractedText.Truncated -> extracted.text
                ExtractedText.Unreadable -> ""
            }
        return Result(
            knowledgeTextPrefix(text, budget),
            buildJsonObject {
                put("reason", "platform_text_unavailable")
                put("processedPages", 0)
                put("textOnly", true)
                put("truncated", true)
            },
            true,
        )
    }
}
