package com.helix.extensions.documents

import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class OfficeTextEditorTest {
    private val slide = "ppt/slides/slide2.xml"
    private val word = "word/document.xml"
    private val deck = checkNotNull(javaClass.getResourceAsStream("/PptxStationChecks.pptx")).use { it.readBytes() }

    private fun parts(bytes: ByteArray): Map<String, ByteArray> =
        buildMap {
            ZipInputStream(bytes.inputStream()).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    put(entry.name, zip.readBytes())
                }
            }
        }

    private fun zip(parts: Map<String, ByteArray>): ByteArray =
        ByteArrayOutputStream()
            .also { output ->
                ZipOutputStream(output).use { zip ->
                    for ((name, bytes) in parts) {
                        zip.putNextEntry(ZipEntry(name))
                        zip.write(bytes)
                        zip.closeEntry()
                    }
                }
            }.toByteArray()

    private fun p(text: String) = "<w:p><w:r><w:rPr><w:b/></w:rPr><w:t>$text</w:t></w:r></w:p>"

    private fun doc(
        body: String,
        extras: Map<String, ByteArray> = emptyMap(),
    ): ByteArray {
        val type = "application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"
        val types =
            """<Types xmlns="${DocxNamespaces.TYPES}">""" +
                """<Override PartName="/$word" ContentType="$type"/></Types>"""
        val root =
            """<Relationships xmlns="${DocxNamespaces.PACKAGE}"><Relationship Id="r1" """ +
                """Type="${DocxNamespaces.RELATIONSHIP}/officeDocument" Target="$word"/>""" +
                """</Relationships>"""
        return zip(
            mapOf(
                "[Content_Types].xml" to types.toByteArray(),
                "_rels/.rels" to root.toByteArray(),
                word to
                    (
                        """<w:document xmlns:w="${DocxNamespaces.WORD}"><w:body>$body</w:body>""" +
                            """</w:document>"""
                    ).toByteArray(),
                "word/media/" to byteArrayOf(),
                "word/media/image1.png" to byteArrayOf(0, 1, -1),
            ) + extras,
        )
    }

    private fun edit(
        input: ByteArray,
        format: String,
        n: Int,
        old: String,
        new: String,
    ): ByteArray =
        ByteArrayOutputStream()
            .also {
                OfficeTextEditor.edit(
                    input.inputStream(),
                    it,
                    format,
                    n,
                    old,
                    new,
                )
            }.toByteArray()

    private fun rejects(
        input: ByteArray,
        code: String,
        old: String = "X",
        new: String = "Y",
        n: Int = 1,
        format: String = "docx",
    ) {
        val output = ByteArrayOutputStream()
        val error =
            assertThrows(
                DocumentException::class.java,
            ) { OfficeTextEditor.edit(input.inputStream(), output, format, n, old, new) }
        assertEquals(code, error.code)
        assertEquals(0, output.size())
    }

    private fun preserved(
        before: ByteArray,
        after: ByteArray,
        modified: String,
    ) {
        val from = parts(before)
        val to = parts(after)
        assertEquals(from.keys, to.keys)
        from.filterKeys { it != modified }.forEach { (key, bytes) -> assertArrayEquals(key, bytes, to[key]) }
    }

    @Test fun wordReadBlockMapsToRowAndPreservesFormatWhitespaceAndUnrelatedMembers() {
        val table = "<w:tbl><w:tr><w:tc>${p("left")}${p("extra")}</w:tc><w:tc>${p("X")}</w:tc></w:tr></w:tbl>"
        val input = doc(p("X") + table + p("after"))
        val output = edit(input, "docx", 2, "X", " <&中> ")
        preserved(input, output, word)
        val blocks =
            DocxReader
                .read(output.inputStream(), "read")
                .metadata
                .getValue("blocks")
                .jsonArray
        assertEquals(
            listOf("X", "left\nextra\n <&中> \n", "after"),
            blocks.map {
                it.jsonObject
                    .getValue("text")
                    .jsonPrimitive.content
            },
        )
        val xml = parts(output).getValue(word).decodeToString()
        assertTrue(xml.contains("xml:space=\"preserve\""))
        assertEquals(5, Regex("<w:b[ /]").findAll(xml).count())
    }

    @Test fun slideUsesPresentationOrderAndDoesNotTouchNotesOrOtherSlides() {
        val output = edit(deck, "pptx", 1, "departure", "arrival")
        preserved(deck, output, slide)
        val json = PptxReader.read(output.inputStream(), "read").metadata.toString()
        assertTrue(json.contains("Before arrival") && json.contains("Carry a spare map."))
        rejects(deck, "TEXT_NOT_FOUND", "Carry a spare map.", format = "pptx")
        rejects(deck, "UNSUPPORTED_EDIT", "Before departure", format = "pptx")
        rejects(deck, "RANGE_OUT_OF_BOUNDS", n = 3, format = "pptx")
    }

    @Test fun tableCellEditRequiresUniqueSlideTextAndPreservesNeighborCells() {
        val tableSlide = "ppt/slides/slide1.xml"
        val source = parts(deck).toMutableMap()
        source[tableSlide] =
            source
                .getValue(tableSlide)
                .decodeToString()
                .replace("Readings", "Ready")
                .encodeToByteArray()
        val duplicate = zip(source)
        rejects(duplicate, "AMBIGUOUS_MATCH", "Ready", n = 2, format = "pptx")
        rejects(deck, "TEXT_NOT_FOUND", "StationStatus", n = 2, format = "pptx")
        val output = edit(duplicate, "pptx", 2, "北站", "南站")
        preserved(duplicate, output, tableSlide)
        val slides =
            PptxReader
                .read(output.inputStream(), "read")
                .metadata
                .getValue("slides")
                .jsonArray
        assertEquals(
            "Ready\nStation\tStatus\n南站\tReady",
            slides[1]
                .jsonObject
                .getValue("text")
                .jsonPrimitive.content,
        )
    }

    @Test fun rejectsOverlapsDuplicatesAcrossCellsAndShapesAndCrossRunOrCellReplacements() {
        rejects(doc(p("XXX")), "AMBIGUOUS_MATCH", "XX")
        val row = doc("<w:tbl><w:tr><w:tc>${p("X")}</w:tc><w:tc>${p("X")}</w:tc></w:tr></w:tbl>")
        rejects(row, "AMBIGUOUS_MATCH")
        rejects(row, "TEXT_NOT_FOUND", "XX")
        rejects(
            doc("<w:p><w:r><w:t>A</w:t></w:r><w:r><w:rPr><w:i/></w:rPr><w:t>B</w:t></w:r></w:p>"),
            "UNSUPPORTED_EDIT",
            "AB",
        )
        val source = parts(deck).toMutableMap()
        source[slide] =
            source
                .getValue(slide)
                .decodeToString()
                .replace("Record observations.", "Field guide")
                .toByteArray()
        rejects(zip(source), "AMBIGUOUS_MATCH", "Field guide", format = "pptx")
    }

    @Test fun rejectsActivePartsExternalRelationshipsEntitiesAndIncompleteArchives() {
        rejects(doc(p("X"), mapOf("custom.xml" to "<!DOCTYPE x><x/>".toByteArray())), "MALFORMED_DOCUMENT")
        rejects(doc(p("X"), mapOf("word/vbaProject.bin" to byteArrayOf(1))), "UNSUPPORTED_EDIT")
        rejects(doc(p("X"), mapOf("_xmlsignatures/sig1.xml" to "<sig/>".toByteArray())), "UNSUPPORTED_EDIT")
        val external =
            """<Relationships xmlns="${DocxNamespaces.PACKAGE}"><Relationship Id="r1" """ +
                """Type="${DocxNamespaces.RELATIONSHIP}/image" """ +
                """Target="https://example.invalid/x" TargetMode="External"/></Relationships>"""
        rejects(doc(p("X"), mapOf("word/_rels/header1.xml.rels" to external.toByteArray())), "UNSUPPORTED_EDIT")
        rejects(doc(p("X") + "<w:fldSimple/>"), "UNSUPPORTED_EDIT")
        val valid = doc(p("X"))
        rejects(valid.copyOf(valid.size - 5), "MALFORMED_DOCUMENT")
        rejects(doc(p("X"), mapOf("../escape.xml" to "<x/>".toByteArray())), "MALFORMED_DOCUMENT")
    }

    @Test fun editsEqualStyleRunsAndPreservesFooterFieldsAndSafeHyperlinks() {
        val body = p("X").replace("X</w:t>", "X</w:t></w:r><w:r><w:rPr><w:b/></w:rPr><w:t>Y</w:t>")
        val footer =
            """<w:ftr xmlns:w="${DocxNamespaces.WORD}"><w:p><w:r>""" +
                """<w:fldChar w:fldCharType="begin"/></w:r><w:r><w:instrText> PA</w:instrText>""" +
                """</w:r><w:r><w:instrText>GE </w:instrText></w:r><w:r>""" +
                """<w:fldChar w:fldCharType="separate"/></w:r><w:r><w:t>1</w:t></w:r><w:r>""" +
                """<w:fldChar w:fldCharType="end"/></w:r></w:p></w:ftr>"""
        val rels =
            """<Relationships xmlns="${DocxNamespaces.PACKAGE}"><Relationship Id="link" """ +
                """Type="${DocxNamespaces.RELATIONSHIP}/hyperlink" """ +
                """Target="https://example.invalid/info" TargetMode="External"/><Relationship """ +
                """Id="image" Type="${DocxNamespaces.RELATIONSHIP}/image" """ +
                """Target="media/图%201.png"/></Relationships>"""
        val input =
            doc(
                body,
                mapOf(
                    "word/footer.xml" to footer.toByteArray(),
                    "word/_rels/document.xml.rels" to rels.toByteArray(),
                    "word/media/图%201.png" to byteArrayOf(42),
                ),
            )
        val output = edit(input, "docx", 1, "XY", "done")
        preserved(input, output, word)
        assertTrue(parts(output).getValue(word).decodeToString().contains(">done</w:t>"))
        rejects(
            doc(body, mapOf("word/footer.xml" to footer.replace("GE </", "STE </").toByteArray())),
            "UNSUPPORTED_EDIT",
        )
    }

    @Test fun rejectsConflictingZipDirectoryMetadataAndExcessiveDomNodes() {
        val input = doc(p("X"))
        val directory = input.toString(Charsets.ISO_8859_1).indexOf("PK\u0001\u0002")
        check(directory > 0)
        input[directory + 16] = (input[directory + 16].toInt() xor 1).toByte()
        rejects(input, "MALFORMED_DOCUMENT")
        rejects(doc("<!--x-->".repeat(100_001) + p("X")), "RESOURCE_LIMIT")
        rejects(
            doc(
                p("X"),
                mapOf("word/settings.xml" to """<w:trackRevisions xmlns:w="${DocxNamespaces.WORD}"/>""".toByteArray()),
            ),
            "UNSUPPORTED_EDIT",
        )
    }

    @Test fun validatesInlineTextAndBoundsAndAllowsExactDeletion() {
        val input = doc(p("X"))
        rejects(input, "INVALID_ARGUMENT", old = "")
        rejects(input, "INVALID_ARGUMENT", new = "a\nb")
        rejects(input, "INVALID_ARGUMENT", new = "\udc00")
        rejects(input, "INVALID_ARGUMENT", new = "x".repeat(DocumentLimits.TEXT + 1))
        rejects(input, "RANGE_OUT_OF_BOUNDS", n = 0)
        rejects(input, "RANGE_OUT_OF_BOUNDS", n = 2)
        rejects(input, "UNSUPPORTED_FORMAT", format = "ppt")
        rejects(doc(p("X"), mapOf("large.xml" to ByteArray(DocxXml.MAX_BYTES + 1))), "RESOURCE_LIMIT")
        val output = edit(input, "docx", 1, "X", "")
        assertEquals(
            "",
            DocxReader
                .read(
                    output.inputStream(),
                    "read",
                ).metadata
                .getValue("blocks")
                .jsonArray
                .single()
                .jsonObject
                .getValue("text")
                .jsonPrimitive.content,
        )
    }
}
