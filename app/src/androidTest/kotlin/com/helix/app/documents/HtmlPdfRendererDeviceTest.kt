package com.helix.app.documents

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Base64
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File

class HtmlPdfRendererDeviceTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun printBreaksRowPaginationAndEmbeddedPixelsSurvivePdfRoundTrip() =
        withOutput { output ->
            val image = redImage()
            val html =
                buildString {
                    append(
                        "<style>@media print { .newpage { break-before: page } th { background-color: #0f0 } }</style>",
                    )
                    append("<h1>季度报告</h1><p>FIRST PAGE</p><img src='data:image/png;base64,$image'>")
                    append("<section class='newpage'><table><thead><tr><th>HEADER</th><th>数量</th></tr></thead><tbody>")
                    for (i in 1..100) append("<tr><td>ROW$i</td><td>中文</td></tr>")
                    append("</tbody></table></section><script>NOT_PRINTABLE</script><p hidden>NOT_PRINTABLE</p>")
                }
            runBlocking { renderHtmlPdf(context, html, output) }
            val fd = ParcelFileDescriptor.open(output, ParcelFileDescriptor.MODE_READ_ONLY)
            PdfRenderer(fd).use { renderer ->
                assertTrue(renderer.pageCount >= 4)
                for (index in 0 until renderer.pageCount) {
                    renderer.openPage(index).use { page ->
                        assertEquals(595, page.width)
                        assertEquals(842, page.height)
                        val pixels = pixels(page)
                        if (index == 0) {
                            assertTrue("Embedded PNG was not painted", Color.RED in pixels)
                            assertFalse("CSS break-before was ignored", Color.GREEN in pixels)
                        } else {
                            assertTrue("Missing repeated table header on page $index", Color.GREEN in pixels)
                        }
                        if (Build.VERSION.SDK_INT >= 35) {
                            val text = page.textContents.joinToString("") { it.text }.filterNot(Char::isWhitespace)
                            assertFalse(text.contains("NOT_PRINTABLE"))
                            if (index == 0) assertTrue(text.contains("季度报告")) else assertTrue(text.contains("HEADER"))
                            if (index == renderer.pageCount - 1) assertTrue("Last row missing", text.contains("ROW100"))
                        }
                    }
                }
            }
        }

    @Test fun cssAlphaLastColorsSurvivePdfRasterization() =
        withOutput { output ->
            val html =
                "<p style='color:#000000ff;font-size:32pt'>VISIBLE</p>" +
                    "<p style='background-color:#f008;color:#ffffff'>Tint</p>"
            runBlocking { renderHtmlPdf(context, html, output) }
            PdfRenderer(ParcelFileDescriptor.open(output, ParcelFileDescriptor.MODE_READ_ONLY)).use { renderer ->
                renderer.openPage(0).use { page ->
                    val colors = pixels(page)
                    assertTrue("Opaque black text disappeared", Color.BLACK in colors)
                    val expected = Color.rgb(255, 119, 119)
                    val onWhite =
                        colors.toSet().map { color ->
                            androidx.core.graphics.ColorUtils
                                .compositeColors(color, Color.WHITE)
                        }
                    assertTrue("Expected half-transparent red, saw ${onWhite.takeLast(16)}", expected in onWhite)
                }
            }
        }

    @Test fun aSingleLongParagraphPreservesEveryLineAcrossPageBreaks() =
        withOutput { output ->
            val tokens = (0..145).map { "TOKEN_${it.toString().padStart(3, '0')}_END" }
            val html = tokens.joinToString("<br>", prefix = "<p>", postfix = "</p>")
            runBlocking { renderHtmlPdf(context, html, output) }
            PdfRenderer(ParcelFileDescriptor.open(output, ParcelFileDescriptor.MODE_READ_ONLY)).use { renderer ->
                assertTrue(renderer.pageCount >= 3)
                val extracted = StringBuilder()
                for (index in 0 until renderer.pageCount) {
                    renderer.openPage(index).use { page ->
                        assertTrue("Page $index is blank", pixels(page).any { it == Color.BLACK })
                        if (Build.VERSION.SDK_INT >= 35) page.textContents.forEach { extracted.append(it.text) }
                    }
                }
                if (Build.VERSION.SDK_INT >= 35) {
                    assertEquals(tokens.joinToString(""), extracted.filterNot(Char::isWhitespace).toString())
                }
            }
        }

    @Test fun unsupportedLoadsBlankDocumentsAndUnprintableRowsFailWithoutReplacingOutput() =
        withOutput { output ->
            output.writeText("caller-owned")
            val rejected =
                listOf(
                    "<img src='https://example.invalid/image.png'>",
                    "<img src='file:///data/local/tmp/report.png'>",
                    "<img src='content://invalid/picture'>",
                    "<img src='data:image/png;base64,b29wcw=='>",
                    "<script>document.write('no')</script><p hidden>ignored</p>",
                    "<p>before</p><svg><path/></svg>",
                    "<table><tr><td colspan='2'>merged</td></tr></table>",
                    "<table><tr><td>${"text<br>".repeat(120)}</td></tr></table>",
                    "<div style='display:grid'><p>requires grid</p></div>",
                )
            for (html in rejected) {
                assertThrows(
                    IllegalArgumentException::class.java,
                ) { runBlocking { renderHtmlPdf(context, html, output) } }
                assertEquals("caller-owned", output.readText())
            }
        }

    @Test fun cancelledCallerCannotPublishAndNextRenderSucceeds() =
        withOutput { output ->
            runBlocking {
                val html = "<table>${"<tr><td>Cancel</td><td>取消</td></tr>".repeat(3900)}</table>"
                var reachedPublication = false
                val render =
                    launch(start = CoroutineStart.UNDISPATCHED) {
                        renderHtmlPdf(context, html, output)
                        reachedPublication = true
                    }
                render.cancelAndJoin()
                assertTrue(render.isCancelled)
                assertFalse(reachedPublication)
                renderHtmlPdf(context, "<p>Recovered</p>", output)
                assertTrue(output.length() > 0L)
            }
        }

    private fun pixels(page: PdfRenderer.Page): IntArray {
        val bitmap = Bitmap.createBitmap(page.width, page.height, Bitmap.Config.ARGB_8888)
        return try {
            bitmap.eraseColor(Color.WHITE)
            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            IntArray(
                page.width * page.height,
            ).also { bitmap.getPixels(it, 0, page.width, 0, 0, page.width, page.height) }
        } finally {
            bitmap.recycle()
        }
    }

    private fun redImage(): String {
        val bitmap = Bitmap.createBitmap(40, 24, Bitmap.Config.ARGB_8888)
        return try {
            bitmap.eraseColor(Color.RED)
            val out = ByteArrayOutputStream()
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
            Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        } finally {
            bitmap.recycle()
        }
    }

    private fun withOutput(test: (File) -> Unit) {
        val output = File.createTempFile("renderer-", ".pdf", context.cacheDir)
        try {
            test(output)
        } finally {
            output.delete()
        }
    }
}
