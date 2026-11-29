package com.helix.app.documents

import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.graphics.text.LineBreaker
import android.text.StaticLayout
import android.text.TextPaint
import android.util.Base64
import androidx.core.graphics.withTranslation

private const val WIDTH = 595
private const val HEIGHT = 842
private const val MARGIN = 36
private const val BODY = WIDTH - 2 * MARGIN
private const val BOTTOM = HEIGHT - MARGIN
private const val PAD = 4

internal class HtmlPdfRendererPages(
    private val pdf: PdfDocument,
    private val check: () -> Unit,
) {
    private var current: PdfDocument.Page? = null
    private var y = MARGIN
    private var decodedPixels = 0L
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 12f }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    private fun canvas(): Canvas {
        if (current == null) {
            check()
            require(pdf.pages.size < 256) { "PDF exceeds 256-page report limit" }
            current = pdf.startPage(PdfDocument.PageInfo.Builder(WIDTH, HEIGHT, pdf.pages.size + 1).create())
        }
        return requireNotNull(current).canvas
    }

    fun finishPage() {
        current?.let(pdf::finishPage)
        current = null
        y = MARGIN
    }

    private fun layout(
        text: CharSequence,
        width: Int,
        style: ReportStyle,
    ): StaticLayout =
        StaticLayout.Builder
            .obtain(text, 0, text.length, textPaint, width)
            .setIncludePad(false)
            .setBreakStrategy(LineBreaker.BREAK_STRATEGY_SIMPLE)
            .setAlignment(style.alignment)
            .setUseLineSpacingFromFallbacks(true)
            .build()
            .also { layout ->
                require((0 until layout.lineCount).all { layout.getLineMax(it) <= width + 0.5f }) {
                    "Report text cannot fit within the available width"
                }
            }

    fun paragraph(
        text: CharSequence,
        style: ReportStyle,
    ) {
        val layout = layout(text, BODY, style)
        var first = 0
        while (first < layout.lineCount) {
            check()
            val top = layout.getLineTop(first)
            if (layout.getLineBottom(first) - top > BOTTOM - y) finishPage()
            var end = first
            while (end < layout.lineCount && layout.getLineBottom(end) - top <= BOTTOM - y) end++
            require(end > first) { "Report line is taller than a page" }
            // Clip-only pagination can leave invisible, duplicate selectable text in a PDF.
            val fragment = if (first == 0 && end == layout.lineCount) layout else fragment(layout, style, first, end)
            require(fragment.height <= BOTTOM - y) { "Report fragment cannot fit without clipping" }
            val canvas = canvas()
            style.background?.let { fill(canvas, MARGIN, y, MARGIN + BODY, y + fragment.height, it) }
            canvas.withTranslation(MARGIN.toFloat(), y.toFloat()) { fragment.draw(this) }
            y += fragment.height
            first = end
            if (first < layout.lineCount) finishPage()
        }
        y += 5
    }

    private fun fragment(
        full: StaticLayout,
        style: ReportStyle,
        first: Int,
        end: Int,
    ): StaticLayout {
        val text = full.text
        val start = full.getLineStart(first)
        var limit = full.getLineEnd(end - 1)
        if (limit > start && text[limit - 1] == '\n') limit--
        return layout(text.subSequence(start, limit), BODY, style)
    }

    internal class Row(
        val layouts: List<Pair<StaticLayout, ReportStyle>>,
        val columns: Int,
    ) {
        val height = layouts.maxOf { it.first.height } + 2 * PAD
    }

    fun measureRow(
        cells: List<Pair<CharSequence, ReportStyle>>,
        columns: Int,
    ): Row {
        val width = BODY / columns - 2 * PAD
        val layouts = cells.map { (text, style) -> layout(text, width, style) to style }
        return Row(layouts, columns)
    }

    fun row(
        row: Row,
        header: Row?,
    ) {
        check()
        require(row.height + (header?.height ?: 0) <= BOTTOM - MARGIN) { "Table row and header cannot fit on a page" }
        if (y + row.height > BOTTOM) {
            finishPage()
            if (header != null) drawRow(header)
        }
        drawRow(row)
    }

    private fun drawRow(row: Row) {
        val canvas = canvas()
        for (i in 0 until row.columns) {
            val x = MARGIN + BODY * i / row.columns
            val right = MARGIN + BODY * (i + 1) / row.columns
            row.layouts.getOrNull(i)?.let { (layout, style) ->
                style.background?.let { fill(canvas, x, y, right, y + row.height, it) }
                canvas.withTranslation((x + PAD).toFloat(), (y + PAD).toFloat()) { layout.draw(this) }
            }
            paint.color = Color.GRAY
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 0.5f
            canvas.drawRect(x.toFloat(), y.toFloat(), right.toFloat(), (y + row.height).toFloat(), paint)
        }
        y += row.height
    }

    private fun fill(
        canvas: Canvas,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        color: Int,
    ) {
        paint.style = Paint.Style.FILL
        paint.color = color
        canvas.drawRect(left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat(), paint)
    }

    fun image(src: String) {
        val mime =
            when (src.substringBefore(',').lowercase()) {
                "data:image/png;base64" -> "image/png"
                "data:image/jpeg;base64" -> "image/jpeg"
                else -> throw IllegalArgumentException("Report images require embedded base64 PNG or JPEG")
            }
        val bytes = Base64.decode(src.substringAfter(','), Base64.DEFAULT)
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, size)
        require(size.outMimeType == mime && size.outWidth > 0 && size.outHeight > 0) { "Invalid embedded report image" }
        val pixels = size.outWidth.toLong() * size.outHeight
        decodedPixels += pixels
        require(pixels <= 4_000_000 && decodedPixels <= 8_000_000) { "Report image pixel limit exceeded" }
        check()
        val bitmap = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size)) { "Undecodable report image" }
        try {
            val scale = minOf(0.75f, BODY.toFloat() / bitmap.width, (BOTTOM - MARGIN).toFloat() / bitmap.height)
            val height = (bitmap.height * scale).toInt().coerceAtLeast(1)
            if (y + height > BOTTOM) finishPage()
            val rect =
                RectF(
                    MARGIN.toFloat(),
                    y.toFloat(),
                    MARGIN + (bitmap.width * scale).coerceAtLeast(1f),
                    (
                        y +
                            height
                    ).toFloat(),
                )
            paint.style = Paint.Style.FILL
            paint.color = Color.WHITE
            canvas().drawBitmap(bitmap, null, rect, paint)
            y += height + 5
        } finally {
            bitmap.recycle()
        }
    }
}
