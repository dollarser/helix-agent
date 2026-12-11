package com.hilex.app.documents

import com.hilex.app.APP_SCOPE_ID
import com.hilex.core.model.Hex
import com.hilex.core.workspace.ContentProbe
import com.hilex.core.workspace.FileScopePath
import com.hilex.core.workspace.PreconditionHashMismatch
import com.hilex.core.workspace.WorkspaceArtifactStore
import com.hilex.core.workspace.WorkspaceLayout
import com.hilex.extensions.documents.DocumentException
import com.hilex.extensions.documents.DocumentLimits
import com.hilex.extensions.documents.OfficeTextTool
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolExecutor
import com.hilex.tools.framework.ToolExecutorResult
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.nio.file.Files
import java.security.DigestOutputStream
import java.security.MessageDigest

internal class OfficeTextExport(
    private val workspace: WorkspaceArtifactStore,
    private val staging: File,
    private val ownsTurn: (String, String) -> Boolean,
    register: (String, WorkspaceArtifactStore.ArtifactRecord) -> String,
    private val edit: (ExecutableToolCall, File, File, String) -> Unit,
    private val resolveSource: (FileScopePath) -> FileScopePath = { it },
) : ToolExecutor {
    private val exporter =
        DocumentArtifactExport(workspace, staging, ownsTurn, register, { destination(requireNotNull(it)) }, ::prepare)

    override fun execute(call: ExecutableToolCall): ToolExecutorResult {
        val path =
            (call.args["path"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.let {
                runCatching { FileScopePath.fromModelReference(it) }.getOrNull()
            } ?: return ToolExecutorResult.Failed("Invalid Office source path", sideEffectFree = true)
        val filename = call.args["filename"]?.jsonPrimitive?.content
        return if (editsOriginal(path, filename)) editInPlace(call, path) else exporter.execute(call)
    }

    @Suppress("TooGenericExceptionCaught") // A provider can fail after opening or partially writing the original.
    private fun editInPlace(call: ExecutableToolCall, path: FileScopePath): ToolExecutorResult {
        var started = false
        return try {
            replaceOriginal(call, path) { started = true }
        } catch (_: PreconditionHashMismatch) {
            ToolExecutorResult.Failed("SOURCE_CHANGED_INSPECT_AGAIN", sideEffectFree = true)
        } catch (failure: DocumentException) {
            when (failure.code) {
                "CANCELLED" -> ToolExecutorResult.CancelledWithEffectTruth("Office edit cancelled", !started, started)
                "TIMED_OUT" -> ToolExecutorResult.TimedOutWithEffectTruth("Office edit timed out", !started, started)
                else -> ToolExecutorResult.Failed(failure.code, !started, started)
            }
        } catch (_: CancellationException) {
            ToolExecutorResult.CancelledWithEffectTruth("Office edit cancelled", !started, started)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            ToolExecutorResult.CancelledWithEffectTruth("Office edit interrupted", !started, started)
        } catch (_: Exception) {
            val message =
                if (started) {
                    "Office edit unverified; inspect the original before retrying."
                } else {
                    "Office edit refused before write. Check source access and format."
                }
            ToolExecutorResult.Failed(message, !started, started)
        }
    }

    private fun replaceOriginal(
        call: ExecutableToolCall,
        path: FileScopePath,
        markCommit: () -> Unit,
    ): ToolExecutorResult.Completed {
        DocumentLimits.checkActive(call)
        require(ownsTurn(requireNotNull(call.sessionId), requireNotNull(call.turnId)))
        requireNotNull(WorkspaceLayout.regionOf(path.relativePath))
        val source = resolveSource(path)
        // The app import area contains copies, not the original documents. A user workspace
        // (managed or external) may independently have an ordinary directory named input/.
        require(
            source.scopeId != APP_SCOPE_ID || WorkspaceLayout.regionOf(source.relativePath) != WorkspaceLayout.INPUT,
        )
        val region = workspace.requireWritableOriginal(source)
        val candidate = File.createTempFile("office-edit-", ".tmp", staging)
        return try {
            val mediaType = prepareCandidate(call, source, candidate)
            require(candidate.length() in 1..DocumentLimits.SOURCE_BYTES)
            require(ContentProbe.probe(candidate.toPath()).mimeType == "application/zip")
            val bytes = candidate.readBytes()
            require(resolveSource(path) == source)
            DocumentLimits.checkActive(call)
            val outcome =
                workspace.writeArtifact(
                    source,
                    bytes,
                    region,
                    expectedPreviousSha256 =
                        call.args
                            .getValue("sourceSha256")
                            .jsonPrimitive.content,
                    beforeReplace = {
                        DocumentLimits.checkActive(call)
                        markCommit()
                    },
                )
            DocumentLimits.checkActive(call)
            ToolExecutorResult.Completed(
                buildJsonObject {
                    put("path", path.toModelReference())
                    put("mediaType", mediaType)
                    put("sha256", outcome.record.sha256)
                    put("size", bytes.size)
                },
            )
        } finally {
            Files.deleteIfExists(candidate.toPath())
        }
    }

    private fun prepare(
        call: ExecutableToolCall,
        output: File,
        filename: String,
    ): String {
        val path =
            FileScopePath.fromModelReference(
                call.args
                    .getValue("path")
                    .jsonPrimitive.content,
            )
        val format = path.relativePath.substringAfterLast('.').lowercase()
        require(format == filename.substringAfterLast('.') && path != destination(filename))
        return prepareCandidate(call, path, output)
    }

    private fun prepareCandidate(
        call: ExecutableToolCall,
        path: FileScopePath,
        output: File,
    ): String {
        val format = path.relativePath.substringAfterLast('.').lowercase()
        require(format == "docx" || format == "pptx")
        val stat = workspace.stat(path)
        // Providers may not report a length. The streaming cap applies to the actual bytes regardless.
        require(stat.isRegularFile && stat.sizeBytes <= DocumentLimits.SOURCE_BYTES)
        val source = File.createTempFile("office-source-", ".tmp", staging)
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            workspace.openRead(path).use { input ->
                DigestOutputStream(source.outputStream(), digest).use { outputStream ->
                    copyDocumentBytes(call, input, outputStream, DocumentLimits.SOURCE_BYTES.toInt())
                }
            }
            DocumentLimits.checkActive(call)
            val expected =
                call.args
                    .getValue("sourceSha256")
                    .jsonPrimitive.content
            if (Hex.encode(digest.digest()) != expected) {
                throw DocumentException("SOURCE_CHANGED_INSPECT_AGAIN")
            }
            edit(call, source, output, format)
        } finally {
            Files.deleteIfExists(source.toPath())
        }
        return when (format) {
            "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
            "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
            else -> error("Unsupported output format")
        }
    }

    companion object {
        fun editsOriginal(
            source: FileScopePath,
            filename: String?,
        ): Boolean = filename == null || filename == source.name

        fun destination(filename: String) =
            FileScopePath(APP_SCOPE_ID, "${WorkspaceLayout.OUTPUT}/${OfficeTextTool.outputLeaf(filename)}")
    }
}
