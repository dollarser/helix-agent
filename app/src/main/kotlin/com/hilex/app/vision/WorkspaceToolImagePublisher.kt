package com.hilex.app.vision

import com.hilex.core.model.VisionLimits
import com.hilex.core.workspace.FileScopePath
import com.hilex.core.workspace.WorkspaceArtifactStore
import com.hilex.core.workspace.WorkspaceLayout
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.PublishedToolImage
import com.hilex.tools.framework.ToolImagePublication
import com.hilex.tools.framework.ToolVisualPreparation
import com.hilex.tools.framework.VisualPreparationException
import java.time.Instant
import java.util.UUID

/** All trusted screen/page image producers share the same file-first artifact registration and visual preparation. */
internal class WorkspaceToolImagePublisher(
    private val workspace: WorkspaceArtifactStore,
    private val sink: WorkspaceArtifactStore.ArtifactSink,
    private val scopeId: String,
    private val preparation: ToolVisualPreparation,
    private val registerScreenImage: (ExecutableToolCall, com.hilex.core.model.VisualArtifact, String, String) -> Unit,
    private val ownsTurn: (String, String) -> Boolean,
) : ToolImagePublication {
    @Suppress("SwallowedException") // An existing directory is expected; writeArtifact still rejects files/symlinks.
    private fun ensureOutputDirectory() {
        try {
            workspace.mkdir(FileScopePath(scopeId, WorkspaceLayout.OUTPUT), region = null)
        } catch (_: java.nio.file.FileAlreadyExistsException) {
            // Do not delete or replace an existing user entry to make publication succeed.
        }
    }

    override fun publish(
        call: ExecutableToolCall,
        png: ByteArray,
        acquisitionScopeRef: String?,
    ): PublishedToolImage {
        val session = requireNotNull(call.sessionId) { "SESSION_REQUIRED" }
        val turn = requireNotNull(call.turnId) { "TURN_REQUIRED" }
        require(ownsTurn(session, turn)) { "TURN_SESSION_MISMATCH" }
        require(png.isNotEmpty() && png.size.toLong() <= VisionLimits.MAX_INPUT_BYTES) { "IMAGE_SIZE_INVALID" }
        if (call.cancel.isCancelled() || !Instant.now().isBefore(call.deadline)) {
            throw VisualPreparationException("CANCELLED")
        }
        ensureOutputDirectory()
        val destination = FileScopePath(scopeId, "output/tool-image-${UUID.randomUUID()}.png")
        val written =
            workspace.writeArtifact(
                destination,
                png,
                WorkspaceLayout.OUTPUT,
                sessionId = session,
                sink = sink,
                turnId = call.turnId,
                purpose = if (call.toolName == "documents_view") "INTERNAL_OBSERVATION" else "OUTPUT",
            )
        var note = ""
        val visual =
            try {
                preparation.prepare(call, destination.toModelReference(), written.record.sha256)
            } catch (failure: VisualPreparationException) {
                note = "Image saved; pixels not delivered: ${failure.code}."
                null
            }
        check(visual?.registeredScreenCapture != true) { "Preparation cannot assert screen registration" }
        val screenImage = isNativeScreenImageRequest(call.toolName, call.args)
        val publishedVisual =
            if (screenImage && visual != null && !acquisitionScopeRef.isNullOrBlank()) {
                registerScreenImage(call, visual, acquisitionScopeRef, written.record.sha256)
                visual.copy(registeredScreenCapture = true)
            } else {
                visual
            }
        return PublishedToolImage(
            destination.toModelReference(),
            written.record.sha256,
            written.record.sizeBytes,
            publishedVisual,
            note,
        )
    }
}
