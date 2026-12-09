package com.hilex.tools.files

import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.ToolName
import com.hilex.core.model.ToolOperationClass
import com.hilex.core.model.ToolVersion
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
import java.io.IOException
import kotlin.time.Duration.Companion.seconds

object FilesMkdirTool {
    const val NAME: String = "files_mkdir"

    const val VERSION: Int = 1

    fun descriptor(): ToolDescriptor =
        ToolDescriptor(
            name = ToolName(NAME),
            version = ToolVersion(VERSION),
            description =
                "Create a directory (and missing parents); " +
                    "fails if it exists.",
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
                        filesMetaToolsStr(
                            maxLength = 512,
                            "Directory to create. .helix/ is reserved. $FILE_PATH_HELP",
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
                    put("path", filesMetaToolsStr(maxLength = 512, null))
                    put("created", filesMetaToolsBool())
                },
            )
            put("required", JsonArray(listOf(JsonPrimitive("path"), JsonPrimitive("created"))))
            put("additionalProperties", JsonPrimitive(false))
        }

    fun executor(store: WorkspaceArtifactStore): ToolExecutor =
        object : ToolExecutor {
            @Suppress("ReturnCount", "SwallowedException") // sanitized failure; outcomes are distinct
            override fun execute(call: ExecutableToolCall): ToolExecutorResult {
                if (call.cancel.isCancelled()) return ToolExecutorResult.Cancelled
                val path =
                    filesMetaToolsParsePath(call.args)
                        ?: return ToolExecutorResult.Failed("invalid 'files_mkdir' arguments")
                val ref = path.toModelReference()
                return try {
                    val region = WorkspaceLayout.regionOf(path.relativePath)
                    if (region == null || !WorkspaceLayout.isRegion(region)) {
                        return ToolExecutorResult.Failed(
                            "destination must be a user file or directory, outside .helix/: $ref",
                        )
                    }
                    store.mkdir(path, region)
                    ToolExecutorResult.Completed(
                        buildJsonObject {
                            put("path", JsonPrimitive(ref))
                            put("created", JsonPrimitive(true))
                        },
                    )
                } catch (e: java.nio.file.FileAlreadyExistsException) {
                    ToolExecutorResult.Failed("already exists: $ref")
                } catch (e: SymlinkInPath) {
                    ToolExecutorResult.Failed("path rejected: ${e.message}")
                } catch (e: SymlinkEscapesRoot) {
                    ToolExecutorResult.Failed("path rejected: ${e.message}")
                } catch (e: ScopeNotAvailable) {
                    ToolExecutorResult.Failed("scope not available: ${e.message}")
                } catch (e: com.hilex.core.workspace.WorkspaceMutationUncertain) {
                    ToolExecutorResult.Failed("Directory creation requires review: $ref", requiresReview = true)
                } catch (e: IOException) {
                    ToolExecutorResult.Failed("directory creation failed: $ref")
                }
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
