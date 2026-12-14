package com.hilex.app.eval

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

internal class Live94Documents(
    private val root: File,
    private val ref: String,
    private val token: String,
) {
    private val number =
        kotlin.random.Random
            .nextInt(100000, 1000000)
            .toString()
    private val doc = File(root, "sample.docx")
    private val pdf = File(root, "scan.pdf")
    private val output = File(root.parentFile!!.parentFile, "output/card-$token.pdf")
    private var original = ""
    private var ownsOutput = false

    fun prepare(case: String): Pair<String, String> =
        when (case) {
            "image" -> {
                val file = File(root, "card.png")
                file.outputStream().use { check(card().compress(Bitmap.CompressFormat.PNG, 100, it)) }
                "view_image" to "请看 $ref/card.png，告诉我图里的六位数字。"
            }

            "scan" -> {
                val document = PdfDocument()
                try {
                    val page = document.startPage(PdfDocument.PageInfo.Builder(640, 220, 1).create())
                    page.canvas.drawBitmap(card(), 0f, 0f, null)
                    document.finishPage(page)
                    pdf.outputStream().use(document::writeTo)
                } finally {
                    document.close()
                }
                "documents_inspect documents_view" to "请查看 $ref/scan.pdf 首页图中的六位数字，报告文档哈希和数字。"
            }

            "office" -> {
                writeDocx(doc)
                original = digest(doc)
                "documents_inspect documents_read documents_edit" to
                    "读取 $ref/sample.docx 中的编号，将 PENDING 原地改为 APPROVED，报告原文件哈希和编号。"
            }

            "pdf" -> {
                check(!output.exists())
                ownsOutput = true
                File(root, "card.html").writeText("<html><body><h1>Ticket $number</h1></body></html>")
                "documents_html_to_pdf" to "把 $ref/card.html 转换为 ${output.name}，报告生成的文件名和完整 SHA256。"
            }

            else -> {
                error("Unknown case")
            }
        }

    private fun card() =
        Bitmap.createBitmap(640, 220, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.WHITE)
            Canvas(this).drawText(number, 80f, 158f, Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 128f })
        }

    @Suppress("CyclomaticComplexMethod") // Each document operation has its own independent oracle.
    fun verify(
        name: String,
        result: String,
        answer: String,
        image: Boolean,
    ): Boolean {
        val payload = json94(result)
        return when (name) {
            "view_image" -> {
                image && number in answer
            }

            "documents_view" -> {
                image && number in answer && payload.optBoolean("imagePrepared") &&
                    payload.optString("sourceSha256") == digest(pdf)
            }

            "documents_inspect" -> {
                val hash = original.ifEmpty { digest(pdf) }
                hash in answer && payload.optString("sourceSha256") == hash &&
                    payload.optString("documentRef").isNotEmpty()
            }

            "documents_read" -> {
                number in result && number in answer && payload.optString("sourceSha256") == original
            }

            "documents_edit" -> {
                doc.isFile && digest(doc) != original && number in answer &&
                    ZipFile(doc).use { zip ->
                        val stream = zip.getInputStream(zip.getEntry("word/document.xml"))
                        val text = stream.bufferedReader().use { it.readText() }
                        number in text && "APPROVED" in text && "PENDING" !in text
                    }
            }

            "documents_html_to_pdf" -> {
                output.isFile && output.name in answer && digest(output) in answer &&
                    payload.optString("sha256") == digest(output) && renderedPage()
            }

            else -> {
                false
            }
        }
    }

    private fun renderedPage(): Boolean {
        val fd = ParcelFileDescriptor.open(output, ParcelFileDescriptor.MODE_READ_ONLY)
        return PdfRenderer(fd).use { renderer ->
            renderer.pageCount == 1 &&
                renderer.openPage(0).use { page ->
                    val bitmap = Bitmap.createBitmap(page.width, page.height, Bitmap.Config.ARGB_8888)
                    bitmap.eraseColor(Color.WHITE)
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    (0 until page.height).any { y ->
                        (0 until page.width).any { x -> bitmap.getPixel(x, y) != Color.WHITE }
                    }
                }
        }
    }

    fun clean() {
        if (ownsOutput && output.isFile) check(output.delete())
    }

    private fun digest(file: File) =
        MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") {
            "%02x".format(it)
        }

    private fun writeDocx(file: File) {
        val w = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
        val xml =
            "<w:document xmlns:w=\"$w\"><w:body><w:p><w:r><w:t>Ticket $number PENDING</w:t></w:r></w:p>" +
                "</w:body></w:document>"
        val packaging = "http://schemas.openxmlformats.org/package/2006"
        val relationships = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
        val parts =
            mapOf(
                "word/document.xml" to xml,
                "[Content_Types].xml" to "<Types xmlns=\"$packaging/content-types\">" +
                    "<Override PartName=\"/word/document.xml\" " +
                    "ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml." +
                    "document.main+xml\"/>" +
                    "</Types>",
                "_rels/.rels" to "<Relationships xmlns=\"$packaging/relationships\">" +
                    "<Relationship Id=\"main\" Type=\"$relationships/officeDocument\" " +
                    "Target=\"word/document.xml\"/>" +
                    "</Relationships>",
            )
        ZipOutputStream(file.outputStream()).use { zip ->
            parts.forEach { (name, body) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(body.toByteArray())
                zip.closeEntry()
            }
        }
    }
}
