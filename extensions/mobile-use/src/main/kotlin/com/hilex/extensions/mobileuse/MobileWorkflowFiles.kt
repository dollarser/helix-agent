package com.hilex.extensions.mobileuse

import com.hilex.core.policy.AutomationSessionScope
import com.hilex.core.workspace.FileScopePath
import com.hilex.core.workspace.PublicationCheckedRoot
import com.hilex.core.workspace.WorkspaceArtifactStore
import com.hilex.extensions.mobileuse.automation.AndroidPackageName
import com.hilex.tools.files.EditTool
import com.hilex.tools.files.FilesDeleteTool
import com.hilex.tools.files.GlobTool
import com.hilex.tools.files.ReadTool
import com.hilex.tools.files.WriteTool
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolExecutorResult
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.time.Instant

/** Built-in file bindings remain published independently of the plugin's registration lifecycle. */
class MobileWorkflowAccess(
    private val ready: () -> Boolean,
    private val conversationScope: (String) -> AutomationSessionScope?,
) {
    fun scope(session: String): AutomationSessionScope? = if (ready()) conversationScope(session) else null
}

/** The built-in executors receive a private store only for this bound, authorized call. */
class MobileWorkflowFiles(
    noBackup: File,
    private val grant: (String) -> AutomationSessionScope?,
) {
    private val root = MobileUseWorkflowStore.open(noBackup).directory.toPath()
    private val trash = noBackup.resolve("mobile-use/document-metadata").toPath()

    fun execute(call: ExecutableToolCall): ToolExecutorResult {
        val target = workflowTarget(call) ?: return denied()
        return synchronized(MobileUseWorkflowStore.lock(target.pkg)) {
            try {
                val access = { authorized(call, target.pkg) }
                ensureAccess(access())
                val resolver = DocumentRoot(target, root, access)
                resolver.prepare()
                val store =
                    WorkspaceArtifactStore(
                        resolver,
                        metadataRoot = { trash.resolve(target.pkg) },
                        externalScope = { true },
                    )
                val result = executor(call.toolName, store).execute(call)
                if (call.toolName in readTools) ensureAccess(access())
                result
            } catch (refusal: DocumentRefused) {
                ToolExecutorResult.Failed(requireNotNull(refusal.message), sideEffectFree = true)
            }
        }
    }

    private fun authorized(
        call: ExecutableToolCall,
        pkg: String,
    ): Boolean {
        val live = call.sessionId?.let(grant) ?: return false
        val now = Instant.now()
        val active = !call.cancel.isCancelled() && now < call.deadline && now < live.expiresAt
        return active && live.toScopeRef() == call.authorizationScopeRef && live.permitsPackage(pkg)
    }

    private fun executor(
        name: String,
        store: WorkspaceArtifactStore,
    ) = when (name) {
        "read" -> ReadTool.executor(store)
        "glob" -> GlobTool.executor(store)
        "write" -> WriteTool.executor(store)
        "edit" -> EditTool.executor(store)
        "files_delete" -> FilesDeleteTool.executor(store)
        else -> throw DocumentRefused()
    }

    private fun denied() = ToolExecutorResult.Failed("WORKFLOW_TARGET_NOT_AUTHORIZED", sideEffectFree = true)
}

private val readTools = setOf("read", "glob")
private val mutationTools = setOf("write", "edit", "files_delete")

private data class WorkflowTarget(
    val pkg: String,
    val path: FileScopePath,
)

private fun workflowTarget(call: ExecutableToolCall): WorkflowTarget? {
    val reference = (call.args["path"] as? JsonPrimitive)?.content ?: return null
    return runCatching { FileScopePath.fromModelReference(reference) }.getOrNull()?.let { path ->
        val parts = path.relativePath.split('/')
        val pkg = parts.first()
        val matches =
            when (parts.size) {
                1 -> {
                    call.toolName in readTools && reference == "${MobileWorkflowPaths.PREFIX}$pkg"
                }

                2 -> {
                    (call.toolName == "read" || call.toolName in mutationTools) &&
                        MobileWorkflowPaths.document(pkg, path.name.removeSuffix(".md")) == reference
                }

                else -> {
                    false
                }
            }
        WorkflowTarget(pkg, path).takeIf { matches && path.scopeId == "mobile-use" && AndroidPackageName.isValid(pkg) }
    }
}

private class DocumentRoot(
    private val document: WorkflowTarget,
    private val root: Path,
    private val authorized: () -> Boolean,
) : PublicationCheckedRoot {
    private val parent = root.resolve(document.pkg)

    fun prepare() {
        ensureAccess(listOf(root.parent, root, parent).none(Files::isSymbolicLink))
        Files.createDirectories(parent)
    }

    override fun resolveRoot(scopeId: String): Path {
        ensureAccess(scopeId == "mobile-use" && authorized())
        return root
    }

    override fun validatePublication(
        path: FileScopePath,
        bytes: ByteArray,
    ) {
        ensureAccess(path == document.path && authorized())
        if (bytes.size > 4 * MobileWorkflowFormat.MAX_MARKDOWN ||
            !MobileWorkflowFormat.validBody(bytes.toString(Charsets.UTF_8))
        ) {
            throw DocumentRefused("WORKFLOW_INVALID_CONTENT")
        }
        if (Files.notExists(parent.resolve(path.name), NOFOLLOW_LINKS) &&
            Files.newDirectoryStream(parent, "*.md").use { it.count() >= 32 }
        ) {
            throw DocumentRefused("WORKFLOW_PACKAGE_FULL")
        }
    }
}

private class DocumentRefused(
    message: String = "WORKFLOW_TARGET_NOT_AUTHORIZED",
) : RuntimeException(message)

private fun ensureAccess(allowed: Boolean) {
    if (!allowed) throw DocumentRefused()
}
