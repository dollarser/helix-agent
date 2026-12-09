@file:Suppress("TooManyFunctions") // two archive tools share the private schema/arg/store helpers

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
import com.hilex.core.workspace.WorkspaceQuota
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
import java.nio.file.FileAlreadyExistsException
import kotlin.time.Duration.Companion.seconds

object FilesArchiveTool {
    const val NAME: String = "files_archive"

    const val VERSION: Int = 1

    fun descriptor(): ToolDescriptor =
        ToolDescriptor(
            name = ToolName(NAME),
            version = ToolVersion(VERSION),
            description =
                "Create a restricted .zip or .tar archive of a workspace directory and write it " +
                    "into work/. Only regular files and directories are included; symlinks and " +
                    "device entries are refused.",
            inputSchema = inputSchema(),
            outputSchema = outputSchema(),
            operationClass = ToolOperationClass.LOCAL_MUTATION,
            timeout = 60.seconds,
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
                        "source",
                        archiveToolsStrSchema(
                            512,
                            "Directory to archive in input/, work/ or output/. $FILE_PATH_HELP",
                        ),
                    )
                    put(
                        "destination",
                        archiveToolsStrSchema(
                            512,
                            "Archive file to create inside work/ in the source scope. $FILE_PATH_HELP",
                        ),
                    )
                    put(
                        "format",
                        archiveToolsEnumSchema(listOf("zip", "tar"), "Container format: zip (default) or tar"),
                    )
                    put(
                        "overwrite",
                        archiveToolsBoolSchema("Replace the archive file if it already exists (default: refuse)"),
                    )
                },
            )
            put("required", JsonArray(listOf(JsonPrimitive("source"), JsonPrimitive("destination"))))
            put("additionalProperties", JsonPrimitive(false))
        }

    private fun outputSchema(): JsonObject =
        buildJsonObject {
            put("type", JsonPrimitive("object"))
            put(
                "properties",
                buildJsonObject {
                    put("destination", archiveToolsStrSchema(512, null))
                    put("format", archiveToolsStrSchema(8, null))
                    put("entryCount", archiveToolsIntSchema())
                    put("sizeBytes", archiveToolsIntSchema())
                    put("sha256", archiveToolsStrSchema(64, null))
                    put("usageBytesAfter", archiveToolsIntSchema())
                },
            )
            put(
                "required",
                JsonArray(
                    listOf(
                        JsonPrimitive("destination"),
                        JsonPrimitive("format"),
                        JsonPrimitive("entryCount"),
                        JsonPrimitive("sizeBytes"),
                        JsonPrimitive("sha256"),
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
                return runArchive(store, call)
            }

            @Suppress("ReturnCount", "SwallowedException", "LongMethod") // distinct refusals; sanitized detail
            private fun runArchive(
                store: WorkspaceArtifactStore,
                call: ExecutableToolCall,
            ): ToolExecutorResult {
                val source = archiveToolsRefArg(call.args, "source")
                val dest = archiveToolsRefArg(call.args, "destination")
                if (source == null || dest == null) {
                    return ToolExecutorResult.Failed("invalid 'files_archive' arguments")
                }
                if (source.scopeId != dest.scopeId) {
                    return ToolExecutorResult.Failed("source and destination must be in the same scope")
                }
                if (archiveToolsUserRegionOf(source) == null) {
                    return ToolExecutorResult.Failed(
                        "source must be inside input/, work/ or output/: ${source.toModelReference()}",
                    )
                }
                if (WorkspaceLayout.regionOf(dest.relativePath) != WorkspaceLayout.WORK) {
                    return ToolExecutorResult.Failed(
                        "destination must be inside work/: ${dest.toModelReference()}",
                    )
                }
                return try {
                    val srcStat = store.stat(source)
                    if (!srcStat.isDirectory) {
                        return ToolExecutorResult.Failed("source is not a directory: ${source.toModelReference()}")
                    }
                    val destStat = store.stat(dest)
                    if (destStat.isDirectory) {
                        return ToolExecutorResult.Failed(
                            "destination is a directory, not a file: ${dest.toModelReference()}",
                        )
                    }
                    if (destStat.isRegularFile && !archiveToolsBoolArg(call.args, "overwrite")) {
                        return ToolExecutorResult.Failed(
                            "destination already exists; pass overwrite=true to replace it: " +
                                "${dest.toModelReference()}",
                        )
                    }
                    val format = archiveToolsParseFormat(call.args)
                    if (format == null) {
                        return ToolExecutorResult.Failed("invalid 'format' argument (must be 'zip' or 'tar')")
                    }
                    val members = ArrayList<ArchiveMember>()
                    archiveToolsCollectMembers(store, source.scopeId, source.relativePath, members, 0)
                    if (members.isEmpty()) {
                        return ToolExecutorResult.Failed(
                            "source directory is empty; nothing to archive",
                        )
                    }
                    val bytes = ArchiveCodec.create(format, members)
                    if (bytes.size.toLong() > MAX_ARCHIVE_FILE_BYTES) {
                        return ToolExecutorResult.Failed("archive exceeds the maximum size")
                    }
                    archiveToolsEnsureParentDir(store, dest, WorkspaceLayout.WORK)
                    val out = store.writeArtifact(dest, bytes, WorkspaceLayout.WORK)
                    fileMutationResult(
                        buildJsonObject {
                            put("destination", JsonPrimitive(dest.toModelReference()))
                            put("format", JsonPrimitive(format.name.lowercase()))
                            put("entryCount", JsonPrimitive(members.size))
                            put("sizeBytes", JsonPrimitive(bytes.size.toLong()))
                            put("sha256", JsonPrimitive(out.record.sha256))
                            put("usageBytesAfter", JsonPrimitive(out.usageBytesAfter))
                        },
                    )
                } catch (e: ArchivePolicyError) {
                    ToolExecutorResult.Failed(e.detail)
                } catch (e: ArchiveCodecException) {
                    ToolExecutorResult.Failed(archiveToolsCodecMessage(e.reason))
                } catch (e: WorkspaceQuota.QuotaExceeded) {
                    ToolExecutorResult.Failed("workspace quota exceeded; the archive was not written")
                } catch (e: SymlinkInPath) {
                    ToolExecutorResult.Failed("path rejected: ${e.message}")
                } catch (e: SymlinkEscapesRoot) {
                    ToolExecutorResult.Failed("path rejected: ${e.message}")
                } catch (e: ScopeNotAvailable) {
                    ToolExecutorResult.Failed("scope not available: ${e.message}")
                } catch (e: FileNotFoundException) {
                    ToolExecutorResult.Failed("source not found: ${source.toModelReference()}")
                } catch (e: FileAlreadyExistsException) {
                    ToolExecutorResult.Failed(
                        "cannot create the archive directory for: ${dest.toModelReference()}",
                    )
                } catch (e: IOException) {
                    ToolExecutorResult.Failed("workspace I/O failure; the archive was not written")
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
