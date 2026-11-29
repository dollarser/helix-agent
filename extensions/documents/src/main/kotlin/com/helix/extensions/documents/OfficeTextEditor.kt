package com.helix.extensions.documents

import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult

/** Plain inline text only. The location is the block or slide ordinal exposed by documents_read. */
object OfficeTextEditor {
    private const val WORD = DocxNamespaces.WORD
    private const val DRAW = DocxNamespaces.DRAWING
    private const val UNSUPPORTED = "UNSUPPORTED_EDIT"
    private const val RANGE = "RANGE_OUT_OF_BOUNDS"

    fun edit(
        input: InputStream,
        output: OutputStream,
        format: String,
        location: Int,
        oldText: String,
        newText: String,
    ) {
        checkDocument(format == "docx" || format == "pptx", "UNSUPPORTED_FORMAT")
        checkDocument(location > 0, RANGE)
        checkDocument(oldText.isNotEmpty() && inline(oldText) && inline(newText), "INVALID_ARGUMENT")
        val archive = OfficeEditPackage(input, format)
        val pack = archive.pack
        val word = format == "docx"
        val part =
            if (word) {
                pack.main
            } else {
                PptxReader.slideParts(pack).getOrNull(location - 1)
                    ?: throw DocumentException(RANGE)
            }
        // All XML bytes have passed the DTD/entity/depth/node guards before DOM construction.
        val doc =
            DocumentBuilderFactory
                .newInstance()
                .apply { isNamespaceAware = true }
                .newDocumentBuilder()
                .parse(pack.parts.getValue(part).inputStream())
        val root = doc.documentElement
        checkDocument(if (word) root.isTag(WORD, "document") else root.isTag(PRESENTATION, "sld"), "MALFORMED_DOCUMENT")
        val paragraphs = if (word) wordTarget(root, location) else slideTarget(root)
        val match = UniqueMatch(oldText)
        for (p in paragraphs) match.scan(p, if (word) WORD else DRAW)
        match.replace(newText, word)
        val updated = ByteArrayOutputStream()
        TransformerFactory.newInstance().newTransformer().transform(DOMSource(doc), StreamResult(updated))
        checkDocument(updated.size() <= DocxXml.MAX_BYTES, "RESOURCE_LIMIT")
        val result = ByteArrayOutputStream()
        ZipOutputStream(result).use { zip ->
            for (name in archive.names) {
                zip.putNextEntry(ZipEntry(name))
                if (name == part) updated.writeTo(zip) else pack.parts[name]?.let(zip::write)
                zip.closeEntry()
                checkDocument(result.size() <= DocumentLimits.SOURCE_BYTES, "RESOURCE_LIMIT")
            }
        }
        checkDocument(result.size() <= DocumentLimits.SOURCE_BYTES, "RESOURCE_LIMIT")
        result.writeTo(output)
    }

    private fun inline(text: String): Boolean =
        text.length <= DocumentLimits.TEXT &&
            text.codePoints().allMatch {
                it in 0x20..0xd7ff || it in 0xe000..0xfffd || it in 0x10000..0x10ffff
            }

    private fun wordTarget(
        root: Element,
        location: Int,
    ): List<Element> {
        val body =
            root.children().singleOrNull { it.isTag(WORD, "body") } ?: throw DocumentException("MALFORMED_DOCUMENT")
        val blocks = mutableListOf<Element>()

        fun visit(
            node: Element,
            tables: Int,
        ) {
            val depth = tables + if (node.isTag(WORD, "tbl")) 1 else 0
            node.children().forEach { visit(it, depth) }
            val isBlock =
                when (depth) {
                    0 -> node.isTag(WORD, "p")
                    1 -> node.isTag(WORD, "tr")
                    else -> false
                }
            if (isBlock) blocks += node
        }
        visit(body, 0)
        val target = blocks.getOrNull(location - 1) ?: throw DocumentException(RANGE)
        if (target.isTag(WORD, "p")) {
            checkDocument(target.parentNode == body, UNSUPPORTED)
            return listOf(target)
        }
        checkDocument(
            target.parentNode.parentNode == body && (target.parentNode as Element).isTag(WORD, "tbl"),
            UNSUPPORTED,
        )
        return target
            .children()
            .filterNot { it.isTag(WORD, "trPr") }
            .flatMap { cell ->
                checkDocument(cell.isTag(WORD, "tc"), UNSUPPORTED)
                cell
                    .children()
                    .filterNot {
                        it.isTag(
                            WORD,
                            "tcPr",
                        )
                    }.onEach { checkDocument(it.isTag(WORD, "p"), UNSUPPORTED) }
            }.toList()
    }

    private fun slideTarget(root: Element): List<Element> {
        val paragraphs = mutableListOf<Element>()

        fun visit(node: Element) {
            checkDocument(node.localName != "AlternateContent", UNSUPPORTED)
            val shapeText = node.isTag(PRESENTATION, "txBody") && node.parentElementIs(PRESENTATION, "sp")
            val cellText = node.isTag(DRAW, "txBody") && node.inTableCell()
            if (shapeText || cellText) {
                node.children().forEach {
                    if (it.isTag(DRAW, "p")) {
                        paragraphs += it
                    } else {
                        checkDocument(it.isTag(DRAW, "bodyPr") || it.isTag(DRAW, "lstStyle"), UNSUPPORTED)
                    }
                }
            } else {
                node.children().forEach(::visit)
            }
        }
        val shapeTrees =
            root
                .children()
                .filter { it.isTag(PRESENTATION, "cSld") }
                .flatMap { slide -> slide.children().filter { it.isTag(PRESENTATION, "spTree") } }
        val tree = shapeTrees.singleOrNull() ?: throw DocumentException("MALFORMED_DOCUMENT")
        visit(tree)
        return paragraphs
    }

    private fun Element.parentElementIs(
        namespace: String,
        tag: String,
    ): Boolean = (parentNode as? Element)?.isTag(namespace, tag) == true

    private fun Element.inTableCell(): Boolean {
        val row = parentNode?.parentNode as? Element ?: return false
        return parentElementIs(DRAW, "tc") && row.isTag(DRAW, "tr") && row.parentElementIs(DRAW, "tbl")
    }

    private class UniqueMatch(
        val old: String,
    ) {
        private var targets: List<Element> = emptyList()
        private var offset = 0
        private var found = false

        fun scan(
            paragraph: Element,
            ns: String,
        ) {
            val text = StringBuilder()
            val spans = mutableListOf<Pair<Int, Element>>()
            paragraph.children().forEach { item ->
                when {
                    item.isTag(ns, "r") -> {
                        appendRun(item, ns, text, spans)
                    }

                    item.isTag(ns, "pPr") || item.isTag(DRAW, "endParaRPr") -> {
                        Unit
                    }

                    item.isTag(DRAW, "br") -> {
                        text.append('\n')
                    }

                    else -> {
                        throw DocumentException(UNSUPPORTED)
                    }
                }
            }
            val at = text.indexOf(old)
            if (at < 0) return
            checkDocument(!found && text.indexOf(old, at + 1) < 0, "AMBIGUOUS_MATCH")
            found = true
            val hits = spans.filter { (start, node) -> start < at + old.length && start + node.textContent.length > at }
            offset = at - hits.first().first
            targets = hits.map { it.second }
        }

        private fun appendRun(
            run: Element,
            ns: String,
            text: StringBuilder,
            spans: MutableList<Pair<Int, Element>>,
        ) {
            for (part in run.children()) {
                when {
                    part.isTag(ns, "t") -> {
                        val plain = part.childNodes.length == 1 && part.firstChild.nodeType == Node.TEXT_NODE
                        checkDocument(plain || !part.hasChildNodes(), UNSUPPORTED)
                        spans += text.length to part
                        text.append(part.textContent)
                    }

                    part.isTag(ns, "rPr") -> {
                        Unit
                    }

                    part.namespaceURI == WORD && part.localName in setOf("br", "cr", "tab") -> {
                        text.append('\n')
                    }

                    else -> {
                        throw DocumentException(UNSUPPORTED)
                    }
                }
            }
        }

        fun replace(
            new: String,
            word: Boolean,
        ) {
            checkDocument(found, "TEXT_NOT_FOUND")
            val first = targets.first()
            if (targets.size > 1) {
                val style = runStyle(first)
                checkDocument(targets.all { same(style, runStyle(it)) }, UNSUPPORTED)
            }
            var remaining = old.length
            targets.forEachIndexed { index, node ->
                val start = if (index == 0) offset else 0
                val length = minOf(remaining, node.textContent.length - start)
                val value = node.textContent.replaceRange(start, start + length, if (index == 0) new else "")
                node.textContent = value
                if (word && (value.startsWith(' ') || value.endsWith(' '))) {
                    node.setAttributeNS("http://www.w3.org/XML/1998/namespace", "xml:space", "preserve")
                }
                remaining -= length
            }
        }

        private fun runStyle(node: Element): Element? {
            val run = node.parentNode as Element
            checkDocument(!run.hasAttributes(), UNSUPPORTED)
            val properties = run.children().filter { it.localName == "rPr" }.toList()
            checkDocument(properties.size <= 1, UNSUPPORTED)
            return properties.singleOrNull()
        }

        private fun same(
            left: Element?,
            right: Element?,
        ): Boolean =
            if (left ==
                null
            ) {
                right == null
            } else {
                left.isEqualNode(right)
            }
    }

    private fun Element.isTag(
        ns: String,
        tag: String,
    ): Boolean = namespaceURI == ns && localName == tag

    private fun Element.children(): Sequence<Element> =
        generateSequence(firstChild) {
            it.nextSibling
        }.filterIsInstance<Element>()
}
