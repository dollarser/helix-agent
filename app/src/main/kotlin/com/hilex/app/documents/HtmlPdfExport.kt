package com.hilex.app.documents

import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.hilex.app.APP_SCOPE_ID
import com.hilex.core.workspace.FileScopePath
import com.hilex.core.workspace.WorkspaceArtifactStore
import com.hilex.core.workspace.WorkspaceLayout
import com.hilex.extensions.documents.DocumentException
import com.hilex.extensions.documents.DocumentLimits
import com.hilex.extensions.documents.HtmlPdfTool
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolExecutor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.nio.ByteBuffer
import java.util.UUID

/** Render into a private disposable file; never hand a user path or open destination to the renderer. */
internal class HtmlPdfExport(
    private val workspace: WorkspaceArtifactStore,
    private val staging: File,
    private val ownsTurn: (String, String) -> Boolean,
    private val register: (String, WorkspaceArtifactStore.ArtifactRecord) -> String,
    private val render: suspend (String, File) -> Unit,
    private val verify: (File) -> Unit = ::verifyPdf,
) : ToolExecutor {
    private val exporter =
        DocumentArtifactExport(workspace, staging, ownsTurn, register, { filename ->
            destination(filename ?: "report-${UUID.randomUUID()}.pdf")
        }) { call, file, _ ->
            renderChecked(call, source(call), file)
            require(file.length() in 1..HtmlPdfTool.PDF_BYTES.toLong())
            verify(file)
            "application/pdf"
        }

    override fun execute(call: ExecutableToolCall) = exporter.execute(call)

    private fun checkHtmlSize(size: Long) {
        if (size > HtmlPdfTool.HTML_BYTES) throw DocumentException("HTML_BYTE_LIMIT")
    }

    private fun source(call: ExecutableToolCall): String {
        val inline = call.args["html"]?.jsonPrimitive?.content
        val path = call.args["path"]?.jsonPrimitive?.content
        if ((inline == null) == (path == null)) throw DocumentException("EXPECTED_EXACTLY_ONE_HTML_SOURCE")
        if (inline != null) {
            require(inline.isNotBlank())
            checkHtmlSize(inline.toByteArray().size.toLong())
            return inline
        }
        val bytes = ByteArrayOutputStream()
        val reference = FileScopePath.fromModelReference(requireNotNull(path))
        val stat = workspace.stat(reference)
        require(stat.isRegularFile)
        checkHtmlSize(stat.sizeBytes)
        workspace.openRead(reference).use {
            copyDocumentBytes(call, it, bytes, HtmlPdfTool.HTML_BYTES)
        }
        return Charsets.UTF_8
            .newDecoder()
            .decode(
                ByteBuffer.wrap(bytes.toByteArray()),
            ).toString()
            .removePrefix("\uFEFF")
            .also { require(it.isNotBlank()) }
    }

    private fun renderChecked(
        call: ExecutableToolCall,
        html: String,
        file: File,
    ) = runBlocking {
        DocumentLimits.checkActive(call)
        val rendering = async(Dispatchers.Default) { render(html, file) }
        while (!rendering.isCompleted) {
            DocumentLimits.checkActive(call)
            delay(25)
        }
        rendering.await()
    }

    companion object {
        val outputDirectory = FileScopePath(APP_SCOPE_ID, WorkspaceLayout.OUTPUT)

        fun destination(filename: String) =
            FileScopePath(APP_SCOPE_ID, "${WorkspaceLayout.OUTPUT}/${HtmlPdfTool.outputLeaf(filename)}")
    }
}

private fun verifyPdf(file: File) {
    ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
        PdfRenderer(descriptor).use { require(it.pageCount > 0) }
    }
}
