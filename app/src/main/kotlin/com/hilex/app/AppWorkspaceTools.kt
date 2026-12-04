package com.hilex.app

import com.hilex.app.automation.AutomationModule
import com.hilex.core.workspace.WorkspaceArtifactStore
import com.hilex.tools.files.EditTool
import com.hilex.tools.files.FilesArchiveTool
import com.hilex.tools.files.FilesCopyTool
import com.hilex.tools.files.FilesDeleteTool
import com.hilex.tools.files.FilesExtractTool
import com.hilex.tools.files.FilesMkdirTool
import com.hilex.tools.files.FilesMoveTool
import com.hilex.tools.files.FilesStatTool
import com.hilex.tools.files.GlobTool
import com.hilex.tools.files.GrepTool
import com.hilex.tools.files.ReadTool
import com.hilex.tools.files.WriteTool
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolExecutor
import com.hilex.tools.framework.ToolExecutorResult
import com.hilex.tools.framework.ToolRegistry
import kotlinx.serialization.json.JsonPrimitive

internal object AppWorkspaceTools {
    fun register(
        toolRegistry: ToolRegistry,
        workspaceStore: WorkspaceArtifactStore,
        artifactSink: WorkspaceArtifactStore.ArtifactSink? = null,
    ) {
        // HXA-042: the first non-time_now business tools enter the production tool table. The
        // contractHash gate (ContractHashGateTest / ADR-0011) is the mechanical proof that a
        // security-descriptor change invalidates any approval minted for the old contract.
        // Only the IMPLEMENTATIONS take [artifactSink] — the descriptors (and their contract
        // hash) are unchanged, so minted approvals stay valid.
        toolRegistry.register(ReadTool.descriptor(), routeDocument(ReadTool.executor(workspaceStore)))
        toolRegistry.register(WriteTool.descriptor(), routeDocument(WriteTool.executor(workspaceStore, artifactSink)))
        toolRegistry.register(EditTool.descriptor(), routeDocument(EditTool.executor(workspaceStore, artifactSink)))
        toolRegistry.register(GlobTool.descriptor(), routeDocument(GlobTool.executor(workspaceStore)))
        GrepTool.register(toolRegistry, workspaceStore)
        FilesStatTool.register(toolRegistry, workspaceStore)
        FilesMkdirTool.register(toolRegistry, workspaceStore)
        // HXA-043: explicit conflict policy (copy/move refuse an existing destination without
        // overwrite) and delete-into-trash; restore and purge stay store seams, not model
        // tools.
        FilesCopyTool.register(toolRegistry, workspaceStore)
        FilesMoveTool.register(toolRegistry, workspaceStore)
        toolRegistry.register(FilesDeleteTool.descriptor(), routeDocument(FilesDeleteTool.executor(workspaceStore)))
        // HXA-047: restricted zip/tar create + extract. The format codec and the Zip Slip /
        // expansion / entry-type defenses are shared; the tools only admit scope + region and
        // route containment/quota through the store. Archive writes into work/ only.
        FilesArchiveTool.register(toolRegistry, workspaceStore)
        FilesExtractTool.register(toolRegistry, workspaceStore)
    }

    internal fun isDocument(
        name: String?,
        path: String?,
    ): Boolean =
        name in setOf("glob", "read", "write", "edit", "files_delete") && path?.startsWith("scope:mobile-use:") == true

    private fun routeDocument(ordinary: ToolExecutor): ToolExecutor =
        object : ToolExecutor by ordinary {
            override fun execute(call: ExecutableToolCall): ToolExecutorResult =
                if (isDocument(call.toolName, (call.args["path"] as? JsonPrimitive)?.content)) {
                    AutomationModule.workflowFile(call)
                } else {
                    ordinary.execute(call)
                }
        }
}
