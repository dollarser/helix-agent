package com.hilex.tools.files

import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.ToolName
import com.hilex.core.model.ToolOperationClass
import com.hilex.core.model.ToolVersion
import com.hilex.core.workspace.ScopeNotAvailable
import com.hilex.core.workspace.SymlinkEscapesRoot
import com.hilex.core.workspace.SymlinkInPath
import com.hilex.core.workspace.WorkspaceArtifactStore
import com.hilex.core.workspace.WorkspaceQuota
import com.hilex.tools.framework.Idempotency
import com.hilex.tools.framework.ToolDescriptor
import com.hilex.tools.framework.ToolDiscoveryHints
import com.hilex.tools.framework.ToolExecutor
import com.hilex.tools.framework.ToolExecutorResult
import com.hilex.tools.framework.ToolOrigin
import com.hilex.tools.framework.ToolRegistry
import com.hilex.tools.framework.withModelInputShape
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import kotlin.time.Duration.Companion.seconds

object FilesMoveTool {
    const val NAME: String = "files_move"

    const val VERSION: Int = 1

    fun descriptor(): ToolDescriptor =
        ToolDescriptor(
            name = ToolName(NAME),
            version = ToolVersion(VERSION),
            description =
                "Move a file to another location (same or another scope). An existing " +
                    "destination is refused unless overwrite is set; a directory destination is always refused.",
            inputSchema = filesMutateToolsCopyMoveInputSchema(),
            outputSchema = filesMutateToolsCopyMoveOutputSchema(),
            operationClass = ToolOperationClass.LOCAL_MUTATION,
            timeout = 30.seconds,
            maxOutputBytes = 4096,
            requiredCapabilities = emptySet(),
            idempotency = Idempotency.NON_IDEMPOTENT,
            executionTarget = ExecutionTargetType.LOCAL_ANDROID,
            origin = ToolOrigin.BuiltInOrigin,
            discovery = ToolDiscoveryHints(category = "files"),
        ).withModelInputShape(fieldDescriptions = true)

    @Suppress("SwallowedException")
    fun executor(store: WorkspaceArtifactStore): ToolExecutor =
        copyMoveExecutor(NAME) { request ->
            try {
                request.execute(store, store::moveFile)
            } catch (e: FileAlreadyExistsException) {
                ToolExecutorResult.Failed("destination already exists; pass overwrite=true to replace it")
            } catch (e: FileNotFoundException) {
                ToolExecutorResult.Failed("source not found: ${request.source.toModelReference()}")
            } catch (e: WorkspaceQuota.QuotaExceeded) {
                ToolExecutorResult.Failed("workspace quota exceeded; the move was not performed")
            } catch (e: SymlinkInPath) {
                ToolExecutorResult.Failed("path rejected: ${e.message}")
            } catch (e: SymlinkEscapesRoot) {
                ToolExecutorResult.Failed("path rejected: ${e.message}")
            } catch (e: ScopeNotAvailable) {
                ToolExecutorResult.Failed("scope not available: ${e.message}")
            } catch (e: com.hilex.core.workspace.WorkspaceMutationUncertain) {
                ToolExecutorResult.Failed(
                    "Move outcome requires review; inspect ${request.source.toModelReference()} and " +
                        request.destination.toModelReference(),
                    requiresReview = true,
                )
            } catch (e: IOException) {
                ToolExecutorResult.Failed("workspace I/O failure; the move was not performed")
            }
        }

    fun register(
        registry: ToolRegistry,
        store: WorkspaceArtifactStore,
    ) {
        val d = descriptor()

        registry.register(d, executor(store))
    }
}
