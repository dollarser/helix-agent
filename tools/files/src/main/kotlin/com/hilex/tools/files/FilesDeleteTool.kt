package com.hilex.tools.files

import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.ToolName
import com.hilex.core.model.ToolOperationClass
import com.hilex.core.model.ToolVersion
import com.hilex.core.workspace.FileScopePath
import com.hilex.core.workspace.ScopeNotAvailable
import com.hilex.core.workspace.SymlinkEscapesRoot
import com.hilex.core.workspace.SymlinkInPath
import com.hilex.core.workspace.WorkspaceArtifactStore
import com.hilex.core.workspace.WorkspaceLayout
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.Idempotency
import com.hilex.tools.framework.ToolDescriptor
import com.hilex.tools.framework.ToolDiscoveryHints
import com.hilex.tools.framework.ToolExecutor
import com.hilex.tools.framework.ToolExecutorResult
import com.hilex.tools.framework.ToolOrigin
import com.hilex.tools.framework.ToolRegistry
import com.hilex.tools.framework.withModelInputShape
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import java.io.FileNotFoundException
import java.io.IOException
import kotlin.time.Duration.Companion.seconds

object FilesDeleteTool {
    const val NAME: String = "files_delete"

    const val VERSION: Int = 1

    fun descriptor(): ToolDescriptor =
        ToolDescriptor(
            name = ToolName(NAME),
            version = ToolVersion(VERSION),
            description =
                "Move one regular file to trash and return its trashRef. Directories are refused. " +
                    "Restoring or permanently removing the entry is a separate action.",
            inputSchema = inputSchema(),
            outputSchema = outputSchema(),
            operationClass = ToolOperationClass.LOCAL_MUTATION,
            timeout = 30.seconds,
            maxOutputBytes = 4096,
            requiredCapabilities = emptySet(),
            idempotency = Idempotency.IDEMPOTENT,
            executionTarget = ExecutionTargetType.LOCAL_ANDROID,
            origin = ToolOrigin.BuiltInOrigin,
            discovery = ToolDiscoveryHints(category = "files"),
        ).withModelInputShape(fieldDescriptions = true)

    private fun inputSchema(): JsonObject =
        buildJsonObject {
            put("type", JsonPrimitive("object"))
            put(
                "properties",
                buildJsonObject {
                    put(
                        "path",
                        filesMutateToolsStrSchema(
                            512,
                            "Path to delete. $FILE_PATH_HELP",
                        ),
                    )
                },
            )
            put("required", JsonArray(listOf(JsonPrimitive("path"))))
            put("additionalProperties", JsonPrimitive(false))
        }

    private fun outputSchema(): JsonObject =
        buildJsonObject {
            put("type", JsonPrimitive("object"))
            put(
                "properties",
                buildJsonObject {
                    put("path", filesMutateToolsStrSchema(512, null))
                    put("trashRef", filesMutateToolsStrSchema(512, null))
                    put("sizeBytes", filesMutateToolsIntSchema())
                    put("usageBytesAfter", filesMutateToolsIntSchema())
                },
            )
            put(
                "required",
                JsonArray(
                    listOf(
                        JsonPrimitive("path"),
                        JsonPrimitive("trashRef"),
                        JsonPrimitive("sizeBytes"),
                        JsonPrimitive("usageBytesAfter"),
                    ),
                ),
            )
            put("additionalProperties", JsonPrimitive(false))
        }

    fun executor(store: WorkspaceArtifactStore): ToolExecutor =
        object : ToolExecutor {
            override fun execute(call: ExecutableToolCall): ToolExecutorResult {
                if (call.cancel.isCancelled()) return ToolExecutorResult.Cancelled
                return runDelete(store, call)
            }

            @Suppress("ReturnCount", "SwallowedException") // distinct refusals; sanitized failure messages
            private fun runDelete(
                store: WorkspaceArtifactStore,
                call: ExecutableToolCall,
            ): ToolExecutorResult {
                val path = filesMutateToolsRefArg(call.args, "path")
                if (path == null) return ToolExecutorResult.Failed("invalid 'files_delete' arguments")
                val region = filesMutateToolsUserRegionOf(path)
                if (region == null) {
                    return ToolExecutorResult.Failed(
                        "path must be a user file, outside .helix/: ${path.toModelReference()}",
                    )
                }
                return try {
                    val st = store.stat(path)
                    if (!st.exists) return ToolExecutorResult.Failed("file not found: ${path.toModelReference()}")
                    if (!st.isRegularFile) {
                        return ToolExecutorResult.Failed("path is not a file: ${path.toModelReference()}")
                    }
                    val entry = store.moveToTrash(path)
                    val trashRef = FileScopePath(path.scopeId, WorkspaceLayout.TRASH + "/" + entry.trashName)
                    val usage =
                        try {
                            store.usageBytes(path.scopeId)
                        } catch (_: IOException) {
                            return missingUsage(trashRef)
                        } catch (_: ScopeNotAvailable) {
                            return missingUsage(trashRef)
                        }
                    fileMutationResult(
                        buildJsonObject {
                            put("path", JsonPrimitive(path.toModelReference()))
                            put("trashRef", JsonPrimitive(trashRef.toModelReference()))
                            put("sizeBytes", JsonPrimitive(entry.sizeBytes))
                            put("usageBytesAfter", JsonPrimitive(usage))
                        },
                    )
                } catch (e: FileNotFoundException) {
                    ToolExecutorResult.Failed("file not found: ${path.toModelReference()}")
                } catch (e: SymlinkInPath) {
                    ToolExecutorResult.Failed("path rejected: ${e.message}")
                } catch (e: SymlinkEscapesRoot) {
                    ToolExecutorResult.Failed("path rejected: ${e.message}")
                } catch (e: ScopeNotAvailable) {
                    ToolExecutorResult.Failed("scope not available: ${e.message}")
                } catch (e: com.hilex.core.workspace.WorkspaceMutationUncertain) {
                    ToolExecutorResult.Failed(
                        "Deletion requires review; a verified private backup is retained",
                        requiresReview = true,
                    )
                } catch (e: IOException) {
                    ToolExecutorResult.Failed("workspace I/O failure; the file was not moved to trash")
                }
            }
        }

    private fun missingUsage(trashRef: FileScopePath) =
        ToolExecutorResult.Failed(
            "File moved to trash (${trashRef.toModelReference()}). Usage unavailable. Check the entry before retrying.",
            requiresReview = true,
        )

    fun register(
        registry: ToolRegistry,
        store: WorkspaceArtifactStore,
    ) {
        val d = descriptor()

        registry.register(d, executor(store))
    }
}
