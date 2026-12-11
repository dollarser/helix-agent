package com.hilex.tools.files

import com.hilex.core.workspace.CopyMoveOutcome
import com.hilex.core.workspace.FileScopePath
import com.hilex.core.workspace.WorkspaceArtifactStore
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolExecutor
import com.hilex.tools.framework.ToolExecutorResult
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

internal fun copyMoveExecutor(
    toolName: String,
    transfer: (CopyMoveRequest) -> ToolExecutorResult,
): ToolExecutor =
    object : ToolExecutor {
        @Suppress("ReturnCount")
        override fun execute(call: ExecutableToolCall): ToolExecutorResult {
            if (call.cancel.isCancelled()) return ToolExecutorResult.Cancelled
            val source = filesMutateToolsRefArg(call.args, "source")
            val destination = filesMutateToolsRefArg(call.args, "destination")
            if (source == null || destination == null) {
                return ToolExecutorResult.Failed("invalid '$toolName' arguments")
            }
            if (filesMutateToolsUserRegionOf(source) == null) {
                return ToolExecutorResult.Failed(
                    "source must be a user file or directory, outside .helix/: ${source.toModelReference()}",
                )
            }
            val region =
                filesMutateToolsUserRegionOf(destination)
                    ?: return ToolExecutorResult.Failed(
                        "destination must be a user file or directory, " +
                            "outside .helix/: ${destination.toModelReference()}",
                    )
            val overwrite = filesMutateToolsBoolArg(call.args, "overwrite")
            return transfer(CopyMoveRequest(source, destination, region, overwrite))
        }
    }

internal class CopyMoveRequest(
    val source: FileScopePath,
    val destination: FileScopePath,
    private val region: String,
    private val overwrite: Boolean,
) {
    fun execute(
        store: WorkspaceArtifactStore,
        transfer: (FileScopePath, FileScopePath, String, Boolean, Boolean) -> CopyMoveOutcome,
    ): ToolExecutorResult {
        if (store.stat(destination).isDirectory) {
            return ToolExecutorResult.Failed(
                "destination is a directory, not a file: ${destination.toModelReference()}",
            )
        }
        val outcome = transfer(source, destination, region, overwrite, true)
        return fileMutationResult(
            buildJsonObject {
                put("source", JsonPrimitive(source.toModelReference()))
                put("destination", JsonPrimitive(destination.toModelReference()))
                put("sizeBytes", JsonPrimitive(outcome.sizeBytes))
                put("sha256", JsonPrimitive(requireNotNull(outcome.sha256)))
                put("overwritten", JsonPrimitive(outcome.overwritten))
                put("usageBytesAfter", JsonPrimitive(outcome.usageBytesAfter))
            },
        )
    }
}
