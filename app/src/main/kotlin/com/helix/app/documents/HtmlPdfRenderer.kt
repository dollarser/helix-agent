package com.helix.app.documents

import android.content.Context
import android.graphics.pdf.PdfDocument
import android.text.SpannableStringBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import java.io.File
import java.io.OutputStream

/**
 * Headless report export, not a browser print engine. Flows text and simple equal-column
 * tables onto A4, with system font fallback and embedded PNG/JPEG images. The CSS subset
 * includes text styling, alignment, solid backgrounds and explicit page breaks. No browser,
 * URI resolver, stylesheet fetcher, JavaScript or print service participates. The caller
 * owns [output] (a staging file, possibly partial on failure) and publication.
 */
@Suppress("UNUSED_PARAMETER") // Public app adapter signature; layout uses physical PDF points, not display metrics.
suspend fun renderHtmlPdf(context: Context, html: String, output: File) =
    withContext(Dispatchers.Default) {
        val execution = currentCoroutineContext()
        execution.ensureActive()
        require(html.length <= 2 * 1024 * 1024 && html.count { it == '<' } <= 32_000) { "HTML exceeds report limits" }
        val document = Jsoup.parse(html)
        val styles = ReportStyles(document.select("style"))
        require(document.select("link[rel~=stylesheet]").isEmpty()) { "External report stylesheets are not supported" }
        val pdf = PdfDocument()
        try {
            val pages = HtmlPdfRendererPages(pdf, execution::ensureActive)
            try {
                ReportFlow(pages, styles, execution::ensureActive).render(document.body())
            } finally {
                pages.finishPage()
            }
            require(pdf.pages.isNotEmpty()) { "HTML has no printable report content" }
            execution.ensureActive()
            output.outputStream().use { destination ->
                val stream = ReportOutput(destination, execution::ensureActive)
                pdf.writeTo(stream)
                stream.checkResult()
            }
            execution.ensureActive()
        } finally {
            pdf.close()
        }
    }

private class ReportOutput(
    private val destination: OutputStream,
    private val check: () -> Unit,
) : OutputStream() {
    private var total = 0L
    private var failure: java.io.IOException? = null

    // Some native PDF writers consume stream exceptions. Preserve the underlying failure.
    private inline fun writeChecked(
        length: Int,
        action: () -> Unit,
    ) {
        check()
        checkStreamFailure()
        try {
            if (total + length > 32L * 1024 * 1024) throw java.io.IOException("PDF exceeds report output limit")
            action()
            total += length
        } catch (e: java.io.IOException) {
            failure = e
            throw e
        }
    }

    private fun checkStreamFailure() {
        failure?.let { throw it }
    }

    fun checkResult() {
        checkStreamFailure()
        require(total > 0) { "PDF writer produced no output" }
    }

    override fun write(b: Int) = writeChecked(1) { destination.write(b) }

    override fun write(
        b: ByteArray,
        off: Int,
        len: Int,
    ) = writeChecked(len) { destination.write(b, off, len) }
}

private val inert = setOf("script", "style", "link", "meta", "base", "template", "head")
private val nonReportGraphics =
    setOf("iframe", "object", "embed", "svg", "canvas", "video", "audio", "math", "input", "select", "textarea")
private val whitespace = Regex("[\\t\\n\\r\\u000c ]+")

private class ReportFlow(
    private val pages: HtmlPdfRendererPages,
    private val styles: ReportStyles,
    private val check: () -> Unit,
) {
    private var text = SpannableStringBuilder()
    private var block = ReportStyle()
    private var inCell = false

    fun render(body: Element) {
        visit(body, ReportStyle(), 0)
        flush()
    }

    private fun flush() {
        if (inCell) {
            if (text.isNotEmpty() && text.last() != '\n') text.append('\n')
        } else {
            if (text.isNotBlank()) pages.paragraph(text, block)
            text = SpannableStringBuilder()
        }
    }

    private fun visit(
        node: Node,
        parent: ReportStyle,
        depth: Int,
    ) {
        check()
        require(depth <= 96) { "HTML nesting exceeds report limit" }
        when (node) {
            is TextNode -> {
                append(node.wholeText, parent)
            }

            is Element -> {
                if (node.normalName() in inert || node.hasAttr("hidden")) return
                val style = styles.resolve(node, parent)
                if (!style.hidden) element(node, style, depth)
            }
        }
    }

    private fun append(
        raw: String,
        style: ReportStyle,
    ) {
        val value =
            if (style.pre) {
                raw
            } else {
                whitespace.replace(raw, " ").let {
                    if (it.startsWith(' ') && (text.isEmpty() || text.last().isWhitespace())) it.drop(1) else it
                }
            }
        val start = text.length
        text.append(value)
        if (value.isNotEmpty()) style.mark(text, start)
        require(text.length <= 64_000) { "Report text block exceeds layout limit" }
    }

    private fun element(
        node: Element,
        style: ReportStyle,
        depth: Int,
    ) {
        when (val tag = node.normalName()) {
            "br" -> {
                text.append('\n')
            }

            "img" -> {
                require(!inCell) { "Images inside report table cells are not supported" }
                flush()
                pages.image(node.attr("src"))
            }

            "table" -> {
                require(!inCell) { "Nested report tables are not supported" }
                flush()
                if (style.before) pages.finishPage()
                table(node, style, depth)
                if (style.after) pages.finishPage()
            }

            in nonReportGraphics -> {
                throw IllegalArgumentException("Unsupported report element: $tag")
            }

            else -> {
                flowChildren(node, style, depth)
            }
        }
    }

    private fun flowChildren(
        node: Element,
        style: ReportStyle,
        depth: Int,
    ) {
        val boundary = node.tag().isBlock
        val previous = block
        if (boundary) {
            flush()
            block = style
            if (!inCell && style.before) pages.finishPage()
        }
        if (node.normalName() == "li") {
            val prefix = if (node.parent()?.normalName() == "ol") "${node.elementSiblingIndex() + 1}. " else "• "
            append(prefix, style)
        }
        node.childNodes().forEach { visit(it, style, depth + 1) }
        if (boundary) {
            flush()
            if (!inCell && style.after) pages.finishPage()
            block = previous
        }
    }

    private fun table(
        table: Element,
        style: ReportStyle,
        depth: Int,
    ) {
        val rows =
            table.children().flatMap { child ->
                when (child.normalName()) {
                    "caption" -> {
                        visit(child, style, depth + 1)
                        emptyList()
                    }

                    "tr" -> {
                        listOf(child to style)
                    }

                    "thead", "tbody", "tfoot" -> {
                        visibleGroupRows(child, styles.resolve(child, style))
                    }

                    else -> {
                        emptyList()
                    }
                }
            }
        val columns = rows.maxOfOrNull { (row, _) -> row.childrenSize() } ?: return
        require(columns in 1..12) { "Report tables require 1–12 columns" }
        var header: HtmlPdfRendererPages.Row? = null
        for ((row, group) in rows) {
            check()
            val measured = printableRow(row, styles.resolve(row, group), depth, columns) ?: continue
            pages.row(measured, header)
            if (header == null && row.parent()?.normalName() == "thead" &&
                row.elementSiblingIndex() == 0
            ) {
                header = measured
            }
        }
    }

    private fun printableRow(
        row: Element,
        style: ReportStyle,
        depth: Int,
        columns: Int,
    ): HtmlPdfRendererPages.Row? {
        if (style.hidden || row.hasAttr("hidden")) return null
        val cells = row.children().map { cell(it, style, depth + 3) }
        return if (cells.any { it.first.isNotBlank() }) pages.measureRow(cells, columns) else null
    }

    private fun visibleGroupRows(
        group: Element,
        style: ReportStyle,
    ): List<Pair<Element, ReportStyle>> =
        if (style.hidden || group.hasAttr("hidden")) {
            emptyList()
        } else {
            group.children().mapNotNull {
                if (it.normalName() == "tr") it to style else null
            }
        }

    private fun cell(
        cell: Element,
        parent: ReportStyle,
        depth: Int,
    ): Pair<CharSequence, ReportStyle> {
        require(listOf("colspan", "rowspan").all { !cell.hasAttr(it) || cell.attr(it) == "1" }) {
            "Merged report table cells are not supported"
        }
        val style = styles.resolve(cell, parent)
        inCell = true
        if (!style.hidden && !cell.hasAttr("hidden")) cell.childNodes().forEach { visit(it, style, depth + 1) }
        inCell = false
        val value = text
        text = SpannableStringBuilder()
        return value to style
    }
}
