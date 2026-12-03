package com.hilex.app.documents

import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

internal fun writePptxTableFixture(file: File) {
    val cells =
        listOf("Indigo slide 2", "", "80").joinToString("") {
            "<a:tc><a:txBody><a:bodyPr/><a:p><a:r><a:t>$it</a:t></a:r></a:p></a:txBody></a:tc>"
        }
    val table =
        """<p:graphicFrame><p:nvGraphicFramePr><p:cNvPr id="3" name="Table"/><p:cNvGraphicFramePr/>
        |<p:nvPr/></p:nvGraphicFramePr><p:xfrm><a:off x="0" y="0"/><a:ext cx="3000" cy="1000"/></p:xfrm>
        |<a:graphic><a:graphicData uri="http://schemas.openxmlformats.org/drawingml/2006/table"><a:tbl>
        |<a:tblGrid>${"<a:gridCol w=\"1000\"/>".repeat(3)}</a:tblGrid><a:tr h="1000">$cells</a:tr>
        |</a:tbl></a:graphicData></a:graphic></p:graphicFrame>
        """.trimMargin()
    val asset =
        InstrumentationRegistry
            .getInstrumentation()
            .context.assets
            .open("documents/presentation-smoke.pptx")
    ZipInputStream(asset).use { input ->
        ZipOutputStream(file.outputStream()).use { output ->
            copyDeckWithTable(input, output, table)
        }
    }
}

private fun copyDeckWithTable(
    input: ZipInputStream,
    output: ZipOutputStream,
    table: String,
) {
    while (true) {
        val entry = input.nextEntry ?: break
        output.putNextEntry(ZipEntry(entry.name))
        if (entry.name == "ppt/slides/slide2.xml") {
            val xml = input.readBytes().decodeToString().replace("</p:spTree>", "$table</p:spTree>")
            output.write(xml.encodeToByteArray())
        } else {
            input.copyTo(output)
        }
        output.closeEntry()
    }
}
