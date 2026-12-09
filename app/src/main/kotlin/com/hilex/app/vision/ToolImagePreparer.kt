package com.hilex.app.vision

import com.hilex.core.model.Clock
import com.hilex.core.model.VisionLimits
import com.hilex.core.model.VisualArtifact
import com.hilex.core.storage.HelixStorage
import com.hilex.core.storage.content.FileContentStore
import com.hilex.core.workspace.AtomicFileWriter
import com.hilex.core.workspace.ContentProbe
import com.hilex.core.workspace.FileScopePath
import com.hilex.core.workspace.WorkspaceArtifactStore
import com.hilex.core.workspace.WorkspaceLayout
import com.hilex.feature.files.ImageNormalizer
import com.hilex.feature.files.NormalizationOutcome
import com.hilex.tools.framework.CanonicalArgs
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolVisualPreparation
import com.hilex.tools.framework.VisualPreparationException
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/** Local derivative snapshots share the existing Artifact store and message-attachment lifecycle. */
class ToolImagePreparer(
    private val storage: HelixStorage,
    private val workspace: WorkspaceArtifactStore,
    private val sink: WorkspaceArtifactStore.ArtifactSink,
    private val artifactScope: String,
    private val temporaryRoot: File,
    private val clock: Clock,
    private val visionAvailable: (String, String) -> Boolean,
    private val screenshotByteTarget: (String, String) -> Int? = { _, _ -> null },
    private val inheritScreenImage: (ExecutableToolCall, String, String, VisualArtifact) -> Unit = { _, _, _, _ -> },
) : ToolVisualPreparation {
    private val decodeSlot = Semaphore(1, true)

    override fun prepare(
        call: ExecutableToolCall,
        reference: String,
        expectedSha256: String?,
    ): VisualArtifact = prepare(call, reference, expectedSha256, requireVision = true)

    /** Capture a tool result independently of the next request's model and disclosure decision. */
    fun prepareForResult(
        call: ExecutableToolCall,
        reference: String,
        expectedSha256: String?,
    ): VisualArtifact = prepare(call, reference, expectedSha256, requireVision = false)

    private fun prepare(
        call: ExecutableToolCall,
        reference: String,
        expectedSha256: String?,
        requireVision: Boolean,
    ): VisualArtifact {
        val session = call.sessionId ?: failPreparation("SESSION_REQUIRED")
        val turn = call.turnId ?: failPreparation("TURN_REQUIRED")
        ensure(storage.turns.resolve(turn).sessionId == session, "SESSION_MISMATCH")
        ensure(!requireVision || visionAvailable(session, turn), "VISION_UNAVAILABLE")
        val path = FileScopePath.fromModelReference(reference)
        var acquired = false
        var directory: File? = null
        try {
            while (!acquired) {
                checkActive(call)
                acquired = decodeSlot.tryAcquire(100, TimeUnit.MILLISECONDS)
            }
            check(temporaryRoot.isDirectory || temporaryRoot.mkdirs()) { "Image staging unavailable" }
            directory = Files.createTempDirectory(temporaryRoot.toPath(), "image-").toFile()
            return normalizeAndPublish(call, path, expectedSha256, directory, stagedResult = !requireVision)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            failPreparation("CANCELLED")
        } catch (_: IOException) {
            failPreparation("UNREADABLE_OR_STORAGE_UNAVAILABLE")
        } catch (_: SecurityException) {
            failPreparation("SCOPE_UNAVAILABLE")
        } catch (_: IllegalStateException) {
            failPreparation("IMAGE_PUBLICATION_FAILED")
        } finally {
            try {
                directory?.deleteRecursively()
            } finally {
                if (acquired) decodeSlot.release()
            }
        }
    }

    private fun normalizeAndPublish(
        call: ExecutableToolCall,
        path: FileScopePath,
        expectedSha256: String?,
        directory: File,
        stagedResult: Boolean,
    ): VisualArtifact {
        val raw = File(directory, "source")
        copyBounded(call, path, raw)
        val hash = AtomicFileWriter.sha256Hex(raw.toPath())
        ensure(expectedSha256 == null || expectedSha256 == hash, "SOURCE_CHANGED")
        val type = ContentProbe.probe(raw.toPath()).mimeType
        ensure(type in VisionLimits.NORMALIZED_MEDIA_TYPES, "UNSUPPORTED_IMAGE")
        checkActive(call)
        val budget =
            if (call.toolName == "ui_screenshot") {
                screenshotByteTarget(requireNotNull(call.sessionId), requireNotNull(call.turnId))
            } else {
                null
            }
        val normalized =
            when (val result = ImageNormalizer.normalize(raw.toPath(), type, directory.toPath(), budget)) {
                is NormalizationOutcome.Ok -> result.image
                is NormalizationOutcome.Failed -> throw VisualPreparationException(result.code.name)
            }
        checkActive(call)
        ensure(Files.size(normalized.file) in 1..VisionLimits.MAX_NORMALIZED_RAW_BYTES.toLong(), "NORMALIZED_TOO_LARGE")
        ensure(VisionLimits.normalizedEdgeFits(normalized.width, normalized.height), "DIMENSIONS_EXCEEDED")
        val session = requireNotNull(call.sessionId)
        val destination = FileScopePath(artifactScope, "output/vision-${UUID.randomUUID()}.image")
        val written =
            workspace.writeArtifact(
                destination,
                Files.readAllBytes(normalized.file),
                WorkspaceLayout.OUTPUT,
                sessionId = session,
                sink = if (stagedResult) null else sink,
                createOnly = true,
                turnId = call.turnId,
                purpose = if (stagedResult || call.toolName == "documents_view") "INTERNAL_OBSERVATION" else "OUTPUT",
            )
        if (stagedResult) registerDerivative(session, destination, written.record)
        val artifact = requireNotNull(storage.artifacts.findBySessionAndPath(session, destination.toModelReference()))
        check(written.record.sha256 == normalized.sha256 && artifact.sha256 == normalized.sha256)
        val image =
            VisualArtifact(
                artifact.id,
                artifact.sha256,
                artifact.mediaType,
                artifact.size,
                normalized.width,
                normalized.height,
            )
        checkActive(call)
        if (call.toolName == "view_image" && call.args["path"] == JsonPrimitive(path.toModelReference())) {
            val argsHash =
                FileContentStore.sha256Hex(
                    CanonicalArgs.canonicalize(call.args).toByteArray(Charsets.UTF_8),
                )
            storage.approvals.recordImageSnapshot(call.toolCallId, argsHash, hash, image.artifactId, image.sha256)
        }
        inheritScreenImage(call, hash, type, image)
        return image
    }

    private fun registerDerivative(
        session: String,
        destination: FileScopePath,
        record: WorkspaceArtifactStore.ArtifactRecord,
    ) {
        var registered = false
        try {
            sink.register(session, record)
            registered = true
        } finally {
            // This create-only, generated derivative is staging, not the user's original or their raw result.
            if (!registered &&
                storage.artifacts.findBySessionAndPath(session, destination.toModelReference()) == null
            ) {
                workspace.deletePermanentlyForPrivacy(destination)
            }
        }
    }

    private fun copyBounded(
        call: ExecutableToolCall,
        path: FileScopePath,
        target: File,
    ) {
        workspace.openRead(path).use { input ->
            target.outputStream().use { output -> transfer(call, input, output) }
        }
    }

    private fun transfer(
        call: ExecutableToolCall,
        input: java.io.InputStream,
        output: java.io.OutputStream,
    ) {
        val buffer = ByteArray(8192)
        var total = 0L
        while (true) {
            checkActive(call)
            val count = input.read(buffer)
            if (count < 0) break
            ensure(count > 0, "NO_READ_PROGRESS")
            total += count
            ensure(total <= VisionLimits.MAX_INPUT_BYTES, "INPUT_TOO_LARGE")
            output.write(buffer, 0, count)
        }
        ensure(total > 0, "EMPTY_IMAGE")
    }

    private fun failPreparation(code: String): Nothing = throw VisualPreparationException(code)

    private fun ensure(
        condition: Boolean,
        code: String,
    ) {
        if (!condition) failPreparation(code)
    }

    private fun checkActive(call: ExecutableToolCall) {
        if (call.cancel.isCancelled() ||
            Thread.currentThread().isInterrupted
        ) {
            throw VisualPreparationException("CANCELLED")
        }
        if (!clock.now().isBefore(call.deadline)) throw VisualPreparationException("PREPARATION_DEADLINE")
    }
}
