package com.hilex.app.documents

import com.hilex.core.workspace.FileScopePath
import com.hilex.core.workspace.WorkspaceArtifactStore
import com.hilex.core.workspace.WorkspaceLayout
import com.hilex.core.workspace.WriteDestinationExists
import com.hilex.extensions.documents.DocumentException
import com.hilex.extensions.documents.DocumentLimits
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolExecutor
import com.hilex.tools.framework.ToolExecutorResult
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files

/** A private, verified candidate is published create-only, then registered under the owning turn. */
internal class DocumentArtifactExport(
    private val workspace: WorkspaceArtifactStore,
    private val staging: File,
    private val ownsTurn: (String, String) -> Boolean,
    private val register: (String, WorkspaceArtifactStore.ArtifactRecord) -> String,
    private val destination: (String) -> FileScopePath,
    private val prepare: (ExecutableToolCall, File, String) -> String,
) : ToolExecutor {
    @Suppress("TooGenericExceptionCaught") // Publication and registration are separate effects, never presume rollback.
    override fun execute(call: ExecutableToolCall): ToolExecutorResult {
        var atCommit = false
        var target: FileScopePath? = null
        return try {
            val session = requireNotNull(call.sessionId)
            val turn = requireNotNull(call.turnId)
            require(ownsTurn(session, turn))
            DocumentLimits.checkActive(call)
            val path =
                destination(
                    call.args
                        .getValue("filename")
                        .jsonPrimitive.content,
                )
            target = path
            publish(call, path, session, turn) { atCommit = true }
        } catch (_: WriteDestinationExists) {
            ToolExecutorResult.Failed(
                "Output filename already exists; choose an unused filename.",
                sideEffectFree = true,
            )
        } catch (failure: DocumentException) {
            failureResult(failure.code, atCommit)
        } catch (_: CancellationException) {
            ToolExecutorResult.CancelledWithEffectTruth("Document export cancelled", !atCommit, atCommit)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            ToolExecutorResult.CancelledWithEffectTruth("Document export interrupted", !atCommit, atCommit)
        } catch (_: Exception) {
            if (atCommit) {
                ToolExecutorResult.Failed(
                    "Document not verified; inspect ${target?.toModelReference()} before retrying.",
                    requiresReview = true,
                )
            } else {
                ToolExecutorResult.Failed(
                    "Document not published. Check the source, format, and output filename.",
                    sideEffectFree = true,
                )
            }
        }
    }

    private fun failureResult(
        code: String,
        atCommit: Boolean,
    ): ToolExecutorResult =
        when (code) {
            "TIMED_OUT" -> {
                ToolExecutorResult.TimedOutWithEffectTruth(
                    "Document export timed out",
                    !atCommit,
                    atCommit,
                )
            }

            "CANCELLED" -> {
                ToolExecutorResult.CancelledWithEffectTruth(
                    "Document export cancelled",
                    !atCommit,
                    atCommit,
                )
            }

            else -> {
                ToolExecutorResult.Failed(
                    "Document export failed: $code",
                    sideEffectFree = !atCommit,
                    requiresReview = atCommit,
                )
            }
        }

    private fun publish(
        call: ExecutableToolCall,
        path: FileScopePath,
        session: String,
        turn: String,
        markCommit: () -> Unit,
    ): ToolExecutorResult.Completed {
        val filename = path.relativePath.substringAfterLast('/')
        val file = File.createTempFile("document-", ".tmp", staging)
        return try {
            val mediaType = prepare(call, file, filename)
            require(file.length() in 1..DocumentLimits.SOURCE_BYTES)
            val expectedProbe = if (mediaType == "application/pdf") mediaType else "application/zip"
            require(
                com.hilex.core.workspace.ContentProbe
                    .probe(file.toPath())
                    .mimeType == expectedProbe,
            )
            DocumentLimits.checkActive(call)
            val record =
                workspace
                    .writeArtifactStream(
                        path,
                        WorkspaceLayout.OUTPUT,
                        file.length(),
                        DocumentLimits.SOURCE_BYTES,
                        turnId = turn,
                        beforeAtomicCreate = {
                            DocumentLimits.checkActive(call)
                            markCommit()
                        },
                    ) { output ->
                        file.inputStream().use {
                            copyDocumentBytes(
                                call,
                                it,
                                output,
                                DocumentLimits.SOURCE_BYTES.toInt(),
                            )
                        }
                    }.record
            check(record.sizeBytes == file.length())
            check(record.mediaType == expectedProbe)
            // Registration reopens the published file, verifies its size and digest, and returns the stable row id.
            val id = register(session, record.copy(mediaType = mediaType))
            ToolExecutorResult.Completed(
                buildJsonObject {
                    put("path", path.toModelReference())
                    put("artifactRef", id)
                    put("sha256", record.sha256)
                    put("size", record.sizeBytes)
                    put("mediaType", mediaType)
                },
            )
        } finally {
            Files.deleteIfExists(file.toPath())
        }
    }
}

internal fun copyDocumentBytes(
    call: ExecutableToolCall,
    input: InputStream,
    output: OutputStream,
    max: Int,
) {
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    var total = 0
    while (true) {
        DocumentLimits.checkActive(call)
        val n = input.read(buffer)
        if (n < 0) break
        require(n > 0 && n <= max - total)
        output.write(buffer, 0, n)
        total += n
    }
}
