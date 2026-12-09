package com.hilex.tools.files

import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.ToolName
import com.hilex.core.model.ToolOperationClass
import com.hilex.core.model.ToolVersion
import com.hilex.core.workspace.FileScopePath
import com.hilex.core.workspace.ReadWindow
import com.hilex.core.workspace.ScopeNotAvailable
import com.hilex.core.workspace.SymlinkEscapesRoot
import com.hilex.core.workspace.SymlinkInPath
import com.hilex.core.workspace.WorkspaceArtifactStore
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.Idempotency
import com.hilex.tools.framework.ToolDescriptor
import com.hilex.tools.framework.ToolDiscoveryHints
import com.hilex.tools.framework.ToolExecutor
import com.hilex.tools.framework.ToolExecutorResult
import com.hilex.tools.framework.ToolJsonNumbers
import com.hilex.tools.framework.ToolOrigin
import com.hilex.tools.framework.ToolRegistry
import com.hilex.tools.framework.withModelInputShape
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.FileNotFoundException
import java.io.IOException
import kotlin.time.Duration.Companion.seconds

/** Scoped byte windows for files and sorted entry pages for directories, sharing one read policy. */
@Suppress("TooManyFunctions") // one helper per schema primitive; splitting fragments the tool
object ReadTool {
    const val NAME: String = "read"

    const val VERSION: Int = 1

    const val DEFAULT_MAX_BYTES: Long = 1024L * 1024L // one 1 MiB chunk: a 10 MiB file is 10 reads

    private const val DEFAULT_ENTRIES = 200
    private const val MAX_ENTRIES = 1000

    fun descriptor(): ToolDescriptor =
        ToolDescriptor(
            name = ToolName(NAME),
            version = ToolVersion(VERSION),
            description =
                "Read a file (byte offset/maxBytes) or directory (sorted immediate names, entry offset/maxEntries). " +
                    "Offsets start at 0; continue with nextOffset until eof. Directory pages are capped at 16 KiB. " +
                    "Read a known file path directly. For unknown paths, use glob (names) or grep (contents) " +
                    "to narrow candidates before reading many files. " +
                    "A single edit can match unique text in the current file. For " +
                    "replaceAll, append or overwrite, reuse a complete UTF-8 read up to 32 KiB. " +
                    "For a partial or larger read, set includeSha256=true to hash the full file (up to 32 MiB).",
            inputSchema = inputSchema(),
            outputSchema = outputSchema(),
            operationClass = ToolOperationClass.READ_ONLY,
            timeout = 30.seconds,
            maxOutputBytes = ReadWindow.MAX_WINDOW_BYTES * 4,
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
                    put("path", stringSchema(maxLength = 512, FILE_PATH_HELP))
                    put(
                        "offset",
                        buildJsonObject {
                            put("type", JsonPrimitive("integer"))
                            put("minimum", JsonPrimitive(0))
                            put("maximum", JsonPrimitive(Long.MAX_VALUE))
                            put("default", JsonPrimitive(0))
                            put(
                                "description",
                                "Zero-based byte offset for files, entry offset for directories (default 0)",
                            )
                        },
                    )
                    put(
                        "maxEntries",
                        filesMetaToolsIntObject(
                            1,
                            MAX_ENTRIES,
                            DEFAULT_ENTRIES,
                            "Directory entries per page (default $DEFAULT_ENTRIES)",
                        ),
                    )
                    put(
                        "includeSha256",
                        buildJsonObject {
                            put("type", JsonPrimitive("boolean"))
                            put("default", JsonPrimitive(false))
                            put(
                                "description",
                                "Include the otherwise omitted whole-file SHA-256 (up to 32 MiB), " +
                                    "independent of window size. Use maxBytes=1 for a digest check.",
                            )
                        },
                    )
                    put(
                        "maxBytes",
                        buildJsonObject {
                            put("type", JsonPrimitive("integer"))
                            put("minimum", JsonPrimitive(1))
                            put("maximum", JsonPrimitive(ReadWindow.MAX_WINDOW_BYTES))
                            put("default", JsonPrimitive(DEFAULT_MAX_BYTES))
                            put(
                                "description",
                                "Byte window size; request a small preview when sufficient. " +
                                    "Default 1048576; continue with nextOffset.",
                            )
                        },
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
                    put("path", stringSchema(maxLength = 512, null))
                    put("offset", integerSchema())
                    put(
                        "type",
                        buildJsonObject {
                            put("type", JsonPrimitive("string"))
                            put("enum", JsonArray(listOf(JsonPrimitive("file"), JsonPrimitive("directory"))))
                        },
                    )
                    put("entries", filesMetaToolsStringArray(MAX_ENTRIES))
                    put("text", buildJsonObject { put("type", JsonPrimitive("string")) })
                    put("base64", buildJsonObject { put("type", JsonPrimitive("string")) })
                    put("windowLength", integerSchema())
                    put("sizeBytes", integerSchema())
                    put("encoding", stringSchema(maxLength = 16, null))
                    put("consumedBytes", integerSchema())
                    put("nextOffset", integerSchema())
                    put("eof", booleanSchema())
                    put(
                        "sha256",
                        stringSchema(
                            64,
                            "Full-file hash of the stream supplying this window; present only when requested",
                        ),
                    )
                },
            )
            put(
                "required",
                JsonArray(
                    listOf(
                        JsonPrimitive("path"),
                        JsonPrimitive("offset"),
                        JsonPrimitive("type"),
                        JsonPrimitive("nextOffset"),
                        JsonPrimitive("eof"),
                    ),
                ),
            )
            put("additionalProperties", JsonPrimitive(false))
        }

    /** The implementation bound to [descriptor]. */
    fun executor(store: WorkspaceArtifactStore): ToolExecutor =
        object : ToolExecutor {
            override fun execute(call: ExecutableToolCall): ToolExecutorResult {
                if (call.cancel.isCancelled()) return ToolExecutorResult.Cancelled
                return runRead(store, call)
            }

            /**
             * Parses, reads and shapes one call; every terminal condition is a stable, sanitized report
             * (the internal exception text is dropped on purpose — it may carry scope ids or path
             * grammar the model must never see).
             */
            @Suppress("SwallowedException") // sanitized messages deliberately drop the internal exception detail
            private fun runRead(
                store: WorkspaceArtifactStore,
                call: ExecutableToolCall,
            ): ToolExecutorResult {
                val parsed =
                    parseArgs(call.args) ?: return ToolExecutorResult.Failed(
                        "invalid read arguments: provide a file or directory path, " +
                            "nonnegative offset and a valid page size. " +
                            "For a saved tool result use tools_read_result with resultRef instead.",
                        sideEffectFree = true,
                    )
                return try {
                    val checkpoint = {
                        if (call.cancel.isCancelled() ||
                            !java.time.Instant
                                .now()
                                .isBefore(call.deadline)
                        ) {
                            throw ReadStopped()
                        }
                    }
                    checkpoint()
                    executeRead(store, call, parsed, checkpoint)
                } catch (_: ReadStopped) {
                    if (call.cancel.isCancelled()) ToolExecutorResult.Cancelled else ToolExecutorResult.TimedOut
                } catch (_: IllegalArgumentException) {
                    ToolExecutorResult.Failed(
                        "read refused: invalid range, hash exceeds 32 MiB, or provider cannot supply this page",
                        sideEffectFree = true,
                    )
                } catch (e: FileNotFoundException) {
                    ToolExecutorResult.Failed("path not found or unavailable: ${parsed.path.toModelReference()}")
                } catch (e: SymlinkInPath) {
                    ToolExecutorResult.Failed("path rejected: ${e.message}")
                } catch (e: SymlinkEscapesRoot) {
                    ToolExecutorResult.Failed("path rejected: ${e.message}")
                } catch (e: ScopeNotAvailable) {
                    ToolExecutorResult.Failed("scope not available: ${e.message}")
                } catch (cancelled: java.util.concurrent.CancellationException) {
                    throw cancelled
                } catch (_: IllegalStateException) {
                    ToolExecutorResult.Failed("document provider could not complete the read", sideEffectFree = true)
                } catch (_: SecurityException) {
                    ToolExecutorResult.Failed("read permission denied", sideEffectFree = true)
                } catch (_: java.nio.file.DirectoryIteratorException) {
                    ToolExecutorResult.Failed("directory enumeration failed", sideEffectFree = true)
                } catch (e: IOException) {
                    // Fallback: a raw NIO IOException (permissions, volume I/O error) would carry
                    // the absolute real path in its message — report a sanitized failure instead
                    // (doc 10: real paths never reach model or UI text).
                    ToolExecutorResult.Failed("file read failed: ${parsed.path.toModelReference()}")
                }
            }
        }

    private fun executeRead(
        store: WorkspaceArtifactStore,
        call: ExecutableToolCall,
        parsed: Parsed,
        checkpoint: () -> Unit,
    ): ToolExecutorResult {
        val stat = store.stat(parsed.path)
        if (!stat.exists) throw FileNotFoundException()
        val directory = stat.isDirectory
        val argumentError =
            when {
                !directory && !stat.isRegularFile -> {
                    "read supports only regular files and directories"
                }

                directory && ("maxBytes" in call.args || parsed.includeSha256) -> {
                    "maxBytes and includeSha256 apply to files only"
                }

                !directory && "maxEntries" in call.args -> {
                    "maxEntries applies to directories only"
                }

                else -> {
                    null
                }
            }
        return if (argumentError != null) {
            ToolExecutorResult.Failed(argumentError, sideEffectFree = true)
        } else {
            val result =
                if (directory) {
                    val page = store.listDir(parsed.path, parsed.maxEntries, parsed.offset, checkpoint)
                    directoryOutput(parsed.path, parsed.offset, page)
                } else {
                    val window =
                        store.readWindow(
                            parsed.path,
                            parsed.offset,
                            parsed.maxBytes,
                            parsed.includeSha256,
                            checkpoint,
                        )
                    output(window, parsed.path)
                }
            checkpoint()
            ToolExecutorResult.Completed(result)
        }
    }

    /** Registers both the contract and the implementation in the given registries. */
    fun register(
        registry: ToolRegistry,
        store: WorkspaceArtifactStore,
    ) {
        val d = descriptor()

        registry.register(d, executor(store))
    }

    /** A parsed `read` argument set, or null when `path` is missing or its reference is invalid. */
    private data class Parsed(
        val path: FileScopePath,
        val offset: Long,
        val maxBytes: Long,
        val includeSha256: Boolean,
        val maxEntries: Int,
    )

    private class ReadStopped : java.util.concurrent.CancellationException()

    /**
     * Extracts [Parsed] from the (already schema-validated) arguments. A malformed model reference
     * is reported as absent (null) — the sanitized "invalid arguments" message keeps the internal
     * reference grammar and scope ids away from the model.
     */
    @Suppress("ReturnCount") // Fail closed when a required reference or numeric argument is invalid.
    private fun parseArgs(args: JsonObject): Parsed? {
        val ref = (args["path"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        val path = ref?.let { runCatching { FileScopePath.fromModelReference(it) }.getOrNull() } ?: return null
        val hash = args["includeSha256"]
        val includeHash = if (hash == null) false else (hash as? JsonPrimitive)?.booleanOrNull
        val offset = pageNumber(args, "offset", 0, 0..Long.MAX_VALUE)
        val bytes = pageNumber(args, "maxBytes", DEFAULT_MAX_BYTES, 1..DEFAULT_MAX_BYTES)
        val entries = pageNumber(args, "maxEntries", DEFAULT_ENTRIES.toLong(), 1..MAX_ENTRIES.toLong()) ?: return null
        return if (includeHash != null && offset != null && bytes != null) {
            Parsed(path, offset, bytes, includeHash, entries.toInt())
        } else {
            null
        }
    }

    private fun pageNumber(
        args: JsonObject,
        name: String,
        default: Long,
        range: LongRange,
    ): Long? = if (name !in args) default else ToolJsonNumbers.longOrNull(args[name])?.takeIf { it in range }

    private fun output(
        window: ReadWindow,
        path: FileScopePath,
    ): JsonObject =
        buildJsonObject {
            put("path", JsonPrimitive(path.toModelReference()))
            put("type", JsonPrimitive("file"))
            put("offset", JsonPrimitive(window.offset))
            put("windowLength", JsonPrimitive(window.windowLength.toLong()))
            put("sizeBytes", JsonPrimitive(window.sizeBytes))
            put("encoding", JsonPrimitive(window.encoding.name))
            put("consumedBytes", JsonPrimitive(window.consumedBytes))
            put("nextOffset", JsonPrimitive(window.nextOffset))
            put("eof", JsonPrimitive(window.eof))
            window.sha256?.let { put("sha256", JsonPrimitive(it)) }
            window.text?.let { put("text", JsonPrimitive(it)) }
            window.base64?.let { put("base64", JsonPrimitive(it)) }
        }

    private fun stringSchema(
        maxLength: Int,
        description: String?,
    ): JsonObject =
        buildJsonObject {
            put("type", JsonPrimitive("string"))
            put("maxLength", JsonPrimitive(maxLength))
            description?.let { put("description", JsonPrimitive(it)) }
        }

    private fun integerSchema(): JsonObject = buildJsonObject { put("type", JsonPrimitive("integer")) }

    private fun booleanSchema(): JsonObject = buildJsonObject { put("type", JsonPrimitive("boolean")) }
}
