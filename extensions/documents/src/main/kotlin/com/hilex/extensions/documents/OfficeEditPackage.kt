package com.hilex.extensions.documents

import org.xml.sax.Attributes
import org.xml.sax.ext.DefaultHandler2
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.URI
import java.util.zip.CRC32

/** A write must not silently repair a truncated ZIP or drop members only present in its central directory. */
internal class OfficeEditPackage(
    input: InputStream,
    format: String,
) {
    val pack: DocxPackage
    val names: List<String>

    init {
        val bytes = boundedBytes(input)
        pack =
            try {
                if (format ==
                    "docx"
                ) {
                    DocxPackageReader.read(bytes.inputStream())
                } else {
                    DocxPackageReader.read(bytes.inputStream(), PptxReader.MAIN)
                }
            } catch (failure: DocumentException) {
                throw failure
            } catch (_: java.io.IOException) {
                // The only stream here is our immutable memory copy. Original stream errors propagate above.
                throw DocumentException(MALFORMED)
            } catch (_: IllegalArgumentException) {
                // ZipInputStream rejects malformed UTF-8 names with IllegalArgumentException on some runtimes.
                throw DocumentException(MALFORMED)
            }
        names = directory(bytes)
        validateParts()
    }

    private fun directory(bytes: ByteArray): List<String> {
        // Non-ZIP64, single-volume packages. Walk both indices; never interpret part names as host paths.
        val end =
            (bytes.size - 22 downTo maxOf(0, bytes.size - 65557)).firstOrNull {
                bytes.uint(it) == 0x06054b50L && it + 22 + bytes.short(it + 20) == bytes.size
            } ?: throw DocumentException(MALFORMED)
        val count = bytes.short(end + 10)
        checkDocument(bytes.uint(end + 4) == 0L && bytes.short(end + 8) == count && count in 1..2048, MALFORMED)
        val begin = bytes.uint(end + 16)
        checkDocument(begin + bytes.uint(end + 12) == end.toLong(), MALFORMED)
        var pos = begin.toInt()
        val entries = sortedMapOf<Int, Pair<String, Int>>()
        val unique = hashSetOf<String>()
        repeat(count) {
            checkDocument(pos + 46 <= end && bytes.uint(pos) == 0x02014b50L, MALFORMED)
            val n = bytes.short(pos + 28)
            val next = pos + 46 + n + bytes.short(pos + 30) + bytes.short(pos + 32)
            checkDocument(n in 1..1024 && next <= end && bytes.short(pos + 34) == 0, MALFORMED)
            val record = localRecord(bytes, pos, begin, n)
            checkDocument(unique.add(record.name.lowercase()), MALFORMED)
            checkDocument(entries.put(record.offset, record.name to record.end) == null, MALFORMED)
            pos = next
        }
        var expected = 0
        for ((offset, entry) in entries) {
            checkDocument(offset == expected, MALFORMED)
            expected = entry.second
        }
        checkDocument(pos == end && expected.toLong() == begin, MALFORMED)
        return entries.values.map { it.first }
    }

    private data class Record(
        val name: String,
        val offset: Int,
        val end: Int,
    )

    private fun localRecord(
        bytes: ByteArray,
        pos: Int,
        begin: Long,
        n: Int,
    ): Record {
        val name = String(bytes, pos + 46, n, Charsets.UTF_8)
        checkDocument(name.none { it.isISOControl() || it in "?#" } && DocxPackageReader.safeEscapes(name), MALFORMED)
        val data = pack.parts[name] ?: if (name.endsWith('/')) byteArrayOf() else throw DocumentException(MALFORMED)
        val crc = CRC32().apply { update(data) }.value
        checkDocument(bytes.uint(pos + 16) == crc && bytes.uint(pos + 24) == data.size.toLong(), MALFORMED)
        val local = bytes.uint(pos + 42)
        checkDocument(local + 30 <= begin, MALFORMED)
        val off = local.toInt()
        val start = off + 30 + n + bytes.short(off + 28)
        checkDocument(bytes.uint(off) == 0x04034b50L && bytes.short(off + 26) == n && start <= begin, MALFORMED)
        checkDocument(
            String(bytes, off + 30, n, Charsets.UTF_8) == name && bytes.uint(off + 6) == bytes.uint(pos + 8),
            MALFORMED,
        )
        var end = start + bytes.uint(pos + 20)
        val metadata =
            if (bytes.short(off + 6) and 8 != 0) {
                checkDocument(end + 12 <= begin, MALFORMED)
                if (bytes.uint(end.toInt()) == 0x08074b50L) end += 4
                end += 12
                (end - 12).toInt()
            } else {
                off + 14
            }
        checkDocument(end <= begin, MALFORMED)
        for (field in listOf(0, 4, 8)) {
            checkDocument(bytes.uint(metadata + field) == bytes.uint(pos + 16 + field), MALFORMED)
        }
        return Record(name, off, end.toInt())
    }

    private fun validateParts() {
        for ((name, bytes) in pack.parts) {
            val path = name.lowercase()
            checkDocument(blocked.none { it in path }, UNSUPPORTED)
            when {
                path.endsWith(".xml") || path.endsWith(".rels") -> DocxXml.parse(bytes, null, MetadataGuard(name, pack))
                path.substringAfterLast('.') in media || path.matches(printerSettings) -> Unit
                else -> throw DocumentException(UNSUPPORTED)
            }
        }
    }

    private class MetadataGuard(
        val name: String,
        val pack: DocxPackage,
    ) : DefaultHandler2() {
        private var nodes = 0
        private val fields = CachedFieldGuard()

        private fun isWebHyperlink(
            type: String,
            target: String,
        ): Boolean {
            val hyperlink = type == "${DocxNamespaces.RELATIONSHIP}/hyperlink".lowercase()
            val uri =
                try {
                    URI(target)
                } catch (_: java.net.URISyntaxException) {
                    return false
                }
            val web = uri.scheme?.lowercase() in setOf("http", "https")
            return hyperlink && web && uri.host != null && uri.userInfo == null
        }

        private fun relationship(attributes: Attributes) {
            val type = attributes.getValue("Type").orEmpty().lowercase()
            val target = attributes.getValue("Target") ?: throw DocumentException(MALFORMED)
            checkDocument(blocked.none { it in type }, UNSUPPORTED)
            when (attributes.getValue("TargetMode")) {
                "External" -> {
                    checkDocument(isWebHyperlink(type, target), UNSUPPORTED)
                }

                null, "Internal" -> {
                    val owner =
                        if (name ==
                            "_rels/.rels"
                        ) {
                            "root.xml"
                        } else {
                            name.replace("/_rels/", "/").removePrefix("_rels/").removeSuffix(".rels")
                        }
                    checkDocument(DocxPackageReader.partTarget(owner, target) in pack.parts, MALFORMED)
                }

                else -> {
                    throw DocumentException(MALFORMED)
                }
            }
        }

        private fun budget(count: Int = 1) {
            nodes += count
            checkDocument(nodes <= 100_000, "RESOURCE_LIMIT")
        }

        override fun comment(
            ch: CharArray,
            start: Int,
            length: Int,
        ) = budget()

        override fun startCDATA() = budget()

        override fun startPrefixMapping(
            prefix: String,
            uri: String,
        ) = budget()

        override fun processingInstruction(
            target: String,
            data: String?,
        ) = throw DocumentException(UNSUPPORTED)

        override fun characters(
            ch: CharArray,
            start: Int,
            length: Int,
        ) = fields.characters(ch, start, length)

        override fun endElement(
            uri: String,
            localName: String,
            qName: String,
        ) {
            if (uri == DocxNamespaces.WORD) fields.end(localName)
        }

        override fun startElement(
            uri: String,
            localName: String,
            qName: String,
            attributes: Attributes,
        ) {
            budget(1 + attributes.length)
            when (uri) {
                DocxNamespaces.PACKAGE -> {
                    if (localName == "Relationship") {
                        relationship(attributes)
                    }
                }

                DocxNamespaces.TYPES -> {
                    val type = attributes.getValue("ContentType").orEmpty().lowercase()
                    checkDocument(blocked.none { it in type }, UNSUPPORTED)
                }

                DocxNamespaces.WORD -> {
                    checkDocument(localName !in unsafeWord, UNSUPPORTED)
                    fields.start(localName, attributes)
                }

                DocxNamespaces.DRAWING -> {
                    checkDocument(attributes.getValue("action") == null, UNSUPPORTED)
                }
            }
        }
    }

    private companion object {
        const val MALFORMED = "MALFORMED_DOCUMENT"
        const val UNSUPPORTED = "UNSUPPORTED_EDIT"
        val blocked =
            listOf(
                "vbaproject",
                "macroenabled",
                "activex",
                "oleobject",
                "embeddings/",
                "digital-signature",
                "_xmlsignatures",
                "afchunk",
                "attachedtemplate",
            )
        val unsafeWord = setOf("object", "altChunk", "documentProtection", "writeProtection", "trackRevisions")
        val media = setOf("png", "jpeg", "jpg", "gif", "bmp", "tiff", "emf", "wmf")
        val printerSettings = Regex("(word|ppt)/printersettings/printersettings[0-9]+\\.bin")

        fun boundedBytes(input: InputStream): ByteArray {
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) return output.toByteArray()
                checkDocument(n > 0 && output.size() + n <= DocumentLimits.SOURCE_BYTES, "RESOURCE_LIMIT")
                output.write(buffer, 0, n)
            }
        }

        fun ByteArray.short(pos: Int): Int = (this[pos].toInt() and 255) or ((this[pos + 1].toInt() and 255) shl 8)

        fun ByteArray.uint(pos: Int): Long = short(pos).toLong() or (short(pos + 2).toLong() shl 16)
    }
}
