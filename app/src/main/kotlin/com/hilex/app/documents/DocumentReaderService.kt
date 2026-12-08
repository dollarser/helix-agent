package com.hilex.app.documents

import android.app.Service
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.Process
import com.hilex.extensions.documents.DocumentException
import com.hilex.extensions.documents.DocumentLimits
import com.hilex.extensions.documents.DocxReader
import com.hilex.extensions.documents.PptReader
import com.hilex.extensions.documents.PptxReader
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.float
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.FilterOutputStream
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

/** No AppContainer, workspace paths, credentials or network; one native request per isolated instance. */
@Suppress("TooManyFunctions") // Service lifecycle plus small, separate PDF/DOCX and image-job handlers.
class DocumentReaderService : Service() {
    private val used = AtomicBoolean(false)

    private fun checkHost() = check(Binder.getCallingUid() == applicationInfo.uid)

    private val binder =
        object : IDocumentReader.Stub() {
            override fun read(
                source: ParcelFileDescriptor,
                image: ParcelFileDescriptor,
                request: Bundle,
            ): Bundle {
                checkHost()
                check(used.compareAndSet(false, true)) { "PDF instance already used" }
                return source.use { parse(it, image, request) }
            }

            override fun shutdown() {
                checkHost()
                Process.killProcess(Process.myPid())
            }
        }

    override fun onBind(intent: Intent): IBinder? {
        if (!Process.isIsolated()) return null
        // Own-instance lifetime backstop if the host dies or its cancellation path disappears.
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            Process.killProcess(Process.myPid())
        }, 30_000L)
        return binder
    }

    override fun onDestroy() {
        super.onDestroy()
        if (Process.isIsolated()) Process.killProcess(Process.myPid())
    }

    private fun parse(
        source: ParcelFileDescriptor,
        image: ParcelFileDescriptor,
        request: Bundle,
    ): Bundle =
        image.use {
            try {
                parseFormat(source, image, request)
            } catch (
                failure: DocumentException,
            ) {
                error(failure.code)
            } catch (
                _: SecurityException,
            ) {
                error("ENCRYPTED_OR_UNSUPPORTED_SECURITY")
            } catch (
                _: IllegalArgumentException,
            ) {
                error("MALFORMED_DOCUMENT")
            } catch (_: IOException) {
                error("MALFORMED_DOCUMENT_OR_RESOURCE_LIMIT")
            }
        }

    private fun parseFormat(
        source: ParcelFileDescriptor,
        image: ParcelFileDescriptor,
        request: Bundle,
    ): Bundle =
        run {
            val operation = request.getString("operation")
            if (operation == "edit_text") return@run editOffice(source, image, request)
            require(operation in setOf("inspect", "read", "view"))
            when (request.getString("format")) {
                "pdf" -> {
                    parsePdf(source, image, request, operation!!)
                }

                "docx", "ppt", "pptx" -> {
                    parseOffice(source, image, request, operation!!)
                }

                else -> {
                    error("UNSUPPORTED_FORMAT")
                }
            }
        }

    private fun editOffice(
        source: ParcelFileDescriptor,
        destination: ParcelFileDescriptor,
        request: Bundle,
    ): Bundle {
        val format = requireNotNull(request.getString("format"))
        require(format == "docx" || format == "pptx")
        ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.dup(source.fileDescriptor)).use { input ->
            val outputFd = ParcelFileDescriptor.dup(destination.fileDescriptor)
            ParcelFileDescriptor.AutoCloseOutputStream(outputFd).use { output ->
                com.hilex.extensions.documents.OfficeTextEditor.edit(
                    input,
                    output,
                    format,
                    request.getInt("location"),
                    requireNotNull(request.getString("oldText")),
                    requireNotNull(request.getString("newText")),
                )
            }
        }
        return Bundle().apply { putBoolean("edited", true) }
    }

    private fun parsePdf(
        source: ParcelFileDescriptor,
        image: ParcelFileDescriptor,
        request: Bundle,
        operation: String,
    ): Bundle {
        if (operation == "read" && Build.VERSION.SDK_INT in 31..34 &&
            android.os.ext.SdkExtensions
                .getExtensionVersion(Build.VERSION_CODES.S) >= 13
        ) {
            return readExtendedPdf(source, request)
        }
        return PdfRenderer(source).use { renderer -> readPage(renderer, image, request, operation) }
    }

    private fun parseOffice(
        source: ParcelFileDescriptor,
        image: ParcelFileDescriptor,
        request: Bundle,
        operation: String,
    ): Bundle {
        val result =
            ParcelFileDescriptor
                .AutoCloseInputStream(
                    ParcelFileDescriptor.dup(source.fileDescriptor),
                ).use { input ->
                    when (request.getString("format")) {
                        "docx" -> {
                            DocxReader.read(
                                input,
                                operation,
                                request.getInt("startBlock", 1),
                                request.getString("imageId"),
                            )
                        }

                        "ppt" -> {
                            PptReader.read(input, operation, request.getInt("startSlide", 1))
                        }

                        "pptx" -> {
                            PptxReader.read(input, operation, request.getInt("startSlide", 1))
                        }

                        else -> {
                            throw DocumentException("UNSUPPORTED_FORMAT")
                        }
                    }
                }
        result.image?.let { renderEmbedded(it, image) }
        return Bundle().apply {
            putString("metadata", result.metadata.toString())
            putBoolean(
                "image",
                result.image != null,
            )
        }
    }

    @androidx.annotation.RequiresExtension(extension = Build.VERSION_CODES.S, version = 13)
    private fun readExtendedPdf(
        source: ParcelFileDescriptor,
        request: Bundle,
    ): Bundle =
        android.graphics.pdf.PdfRendererPreV(source).use { renderer ->
            val number = request.getInt("page", 1)
            if (number !in 1..renderer.pageCount) return error("RANGE_OUT_OF_BOUNDS")
            val text =
                renderer.openPage(number - 1).use { page ->
                    pdfTextSlice(
                        page.textContents.asSequence().map { it.text },
                        request.getInt("textOffset", 0),
                        request.getInt("textLimit", DocumentLimits.TEXT),
                    )
                }
            Bundle().apply {
                putString("metadata", pageMetadata(renderer.pageCount, number, request, "read", text).toString())
                putBoolean("image", false)
            }
        }

    private fun readPage(
        renderer: PdfRenderer,
        image: ParcelFileDescriptor,
        request: Bundle,
        operation: String,
    ): Bundle {
        val number = request.getInt("page", 1)
        if (number !in 1..renderer.pageCount) return error("RANGE_OUT_OF_BOUNDS")
        var text = PdfTextSlice("", 0, 0, 0)
        if (operation != "inspect") {
            renderer.openPage(number - 1).use { page ->
                if (operation ==
                    "read"
                ) {
                    text =
                        extractText(
                            page,
                            request.getInt("textOffset", 0),
                            request.getInt("textLimit", DocumentLimits.TEXT),
                        )
                }
                if (operation == "view") renderPage(page, image, request.getFloatArray("region"))
            }
        }
        val metadata = pageMetadata(renderer.pageCount, number, request, operation, text)
        return Bundle().apply {
            putString("metadata", metadata.toString())
            putBoolean("image", operation == "view")
        }
    }

    private fun pageMetadata(
        pageCount: Int,
        number: Int,
        request: Bundle,
        operation: String,
        text: PdfTextSlice,
    ) = buildJsonObject {
        put(
            "status",
            when {
                operation == "inspect" -> "INSPECTED"
                operation == "read" && text.text.isBlank() -> "CONTENT_UNAVAILABLE"
                else -> "CONTENT_READ"
            },
        )
        put("pageCount", pageCount)
        put("textExtractionSupported", supportsTextExtraction())
        put("truncated", text.truncated)
        put("partial", operation != "inspect")
        put(
            "coverage",
            if (operation ==
                "inspect"
            ) {
                "page count only; no document prose returned"
            } else {
                "page:$number" +
                    if (request.containsKey("region")) " region" else ""
            },
        )
        putJsonArray("warnings") {
            add(
                (
                    "Text can omit diagrams/layout; scanned pages and devices without platform text extraction " +
                        "require view with model vision."
                ),
            )
        }
        if (operation != "inspect") {
            put("page", number)
            put("text", text.text)
            put("offset", text.offset)
            put("endOffset", text.end)
            put("totalCharacters", text.total)
            if (text.truncated) put("nextOffset", text.end)
            request.getFloatArray("region")?.let { values ->
                putJsonArray("region") { values.forEach { add(it) } }
            }
            if (number < pageCount) put("nextPage", number + 1)
            put("eof", number == pageCount && !text.truncated)
        }
    }

    private fun supportsTextExtraction(): Boolean =
        Build.VERSION.SDK_INT >= 35 ||
            (
                Build.VERSION.SDK_INT >= 31 &&
                    android.os.ext.SdkExtensions
                        .getExtensionVersion(Build.VERSION_CODES.S) >= 13
            )

    private fun renderEmbedded(
        bytes: ByteArray,
        output: ParcelFileDescriptor,
    ) {
        val options =
            android.graphics.BitmapFactory
                .Options()
                .apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        require(
            options.outWidth > 0 && options.outHeight > 0 &&
                options.outWidth.toLong() * options.outHeight <= 16_777_216L,
        )
        var sample = 1
        while (options.outWidth.toLong() * options.outHeight / sample / sample > 524_288L ||
            maxOf(options.outWidth, options.outHeight) / sample > 1600
        ) {
            sample *= 2
        }
        options.inJustDecodeBounds = false
        options.inSampleSize = sample
        val bitmap =
            android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                ?: throw IOException("Image decode failed")
        try {
            writeBitmap(bitmap, output)
        } finally {
            bitmap.recycle()
        }
    }

    private fun extractText(
        page: PdfRenderer.Page,
        offset: Int,
        limit: Int,
    ): PdfTextSlice {
        if (Build.VERSION.SDK_INT < 35) return PdfTextSlice("", 0, 0, 0)
        return pdfTextSlice(page.textContents.asSequence().map { it.text }, offset, limit)
    }

    private fun renderPage(
        page: PdfRenderer.Page,
        output: ParcelFileDescriptor,
        region: FloatArray?,
    ) {
        val area = region ?: floatArrayOf(0f, 0f, 1f, 1f)
        require(area.size == 4 && area.all { it.isFinite() && it in 0f..1f } && area[0] < area[2] && area[1] < area[3])
        val width = page.width * (area[2] - area[0]).toDouble()
        val height = page.height * (area[3] - area[1]).toDouble()
        require(width >= 1 && height >= 1)
        require(page.width in 1..100_000 && page.height in 1..100_000)
        val scale =
            minOf(
                1600.0 / maxOf(width, height),
                sqrt(524_288.0 / (width * height)),
            )
        val bitmap =
            androidx.core.graphics.createBitmap(
                maxOf(1, (width * scale).toInt()),
                maxOf(1, (height * scale).toInt()),
                Bitmap.Config.ARGB_8888,
            )
        try {
            bitmap.eraseColor(Color.WHITE)
            val matrix =
                android.graphics.Matrix().apply {
                    setScale(scale.toFloat(), scale.toFloat())
                    postTranslate((-area[0] * page.width * scale).toFloat(), (-area[1] * page.height * scale).toFloat())
                }
            page.render(bitmap, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            writeBitmap(bitmap, output)
        } finally {
            bitmap.recycle()
        }
    }

    private fun writeBitmap(
        bitmap: Bitmap,
        output: ParcelFileDescriptor,
    ) {
        ParcelFileDescriptor.AutoCloseOutputStream(ParcelFileDescriptor.dup(output.fileDescriptor)).use { raw ->
            val bounded =
                object : FilterOutputStream(raw) {
                    private var count = 0

                    override fun write(value: Int) {
                        limit(1)
                        out.write(value)
                    }

                    override fun write(
                        buffer: ByteArray,
                        offset: Int,
                        length: Int,
                    ) {
                        limit(length)
                        out.write(buffer, offset, length)
                    }

                    private fun limit(length: Int) {
                        count += length
                        if (count > DocumentLimits.IMAGE_BYTES) throw IOException("PNG limit")
                    }
                }
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, bounded)) { "PDF image encoding failed" }
        }
    }

    private fun error(code: String) = Bundle().apply { putString("error", code) }
}
