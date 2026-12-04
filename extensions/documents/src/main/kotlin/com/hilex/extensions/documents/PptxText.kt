package com.hilex.extensions.documents

import org.xml.sax.Attributes
import org.xml.sax.ext.DefaultHandler2

internal const val PRESENTATION = "http://schemas.openxmlformats.org/presentationml/2006/main"

/** Walk only shape text bodies and table cells. Never interpret drawings, actions or linked data. */
internal class PptxText(
    private val notes: Boolean,
    private val limit: Int,
) : DefaultHandler2() {
    private val path = mutableListOf<String>()
    private val buffer = StringBuilder()
    private var notesBody = false
    private var paragraph = false
    private var runText = false
    private var pendingLine = false
    private var firstCell = true
    private var paragraphStart = 0
    private var treeSeen = false
    var clipped = false
        private set

    fun text(): String {
        checkDocument(treeSeen, "MALFORMED_DOCUMENT")
        return buffer.toString().dropLastWhile { it.isHighSurrogate() }
    }

    override fun startElement(
        uri: String,
        localName: String,
        qName: String,
        attributes: Attributes,
    ) {
        val tag =
            when (uri) {
                PRESENTATION -> "p:$localName"
                DocxNamespaces.DRAWING -> "a:$localName"
                else -> "?"
            }
        path += tag
        if (path.size == 3 && path[1] == "p:cSld" && tag == "p:spTree") treeSeen = true
        if (!inShapeTree) return
        startShapeElement(tag, attributes)
    }

    private fun startShapeElement(
        tag: String,
        attributes: Attributes,
    ) {
        when (tag) {
            "p:sp" -> {
                notesBody = false
            }

            "p:ph" -> {
                if (suffix("p:sp", "p:nvSpPr", "p:nvPr", "p:ph")) {
                    notesBody = attributes.getValue("type") == "body"
                }
            }

            "a:tr", "a:tc" -> {
                startTableElement(tag)
            }

            "a:p" -> {
                paragraphStart = buffer.length
                paragraph = isIncludedParagraph()
            }

            "a:t" -> {
                runText = paragraph && (suffix("a:p", "a:r", "a:t") || suffix("a:p", "a:fld", "a:t"))
            }

            "a:br" -> {
                if (paragraph && suffix("a:p", "a:br")) {
                    flushLine()
                    appendChar('\n')
                }
            }
        }
    }

    private val inShapeTree: Boolean get() = path.getOrNull(1) == "p:cSld" && path.getOrNull(2) == "p:spTree"

    private fun startTableElement(tag: String) {
        if (notes) return
        when (tag) {
            "a:tr" -> {
                if (suffix("a:tbl", "a:tr")) {
                    flushLine()
                    firstCell = true
                }
            }

            "a:tc" -> {
                if (suffix("a:tbl", "a:tr", "a:tc")) {
                    pendingLine = false
                    if (!firstCell) appendChar('\t')
                    firstCell = false
                }
            }
        }
    }

    private fun isIncludedParagraph(): Boolean =
        (suffix("p:sp", "p:txBody", "a:p") && (!notes || notesBody)) ||
            (!notes && suffix("a:tbl", "a:tr", "a:tc", "a:txBody", "a:p"))

    override fun characters(
        ch: CharArray,
        start: Int,
        length: Int,
    ) {
        if (!runText || length == 0) return
        flushLine()
        val count = minOf(length, limit - buffer.length)
        buffer.append(ch, start, count)
        if (count < length) clipped = true
    }

    override fun endElement(
        uri: String,
        localName: String,
        qName: String,
    ) {
        when (path.removeAt(path.lastIndex)) {
            "a:t" -> {
                runText = false
            }

            "a:p" -> {
                if (paragraph && buffer.length > paragraphStart) pendingLine = true
                paragraph = false
            }

            "a:tr" -> {
                if (!notes && inShapeTree && suffix("a:tbl")) {
                    pendingLine = true
                }
            }
        }
    }

    private fun flushLine() {
        if (pendingLine) appendChar('\n')
        pendingLine = false
    }

    private fun appendChar(c: Char) {
        if (buffer.length < limit) buffer.append(c) else clipped = true
    }

    private fun suffix(vararg tags: String): Boolean =
        path.size >= tags.size && tags.indices.all { path[path.size - tags.size + it] == tags[it] }
}
