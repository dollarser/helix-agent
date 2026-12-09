package com.hilex.tools.files

import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.ToolName
import com.hilex.core.model.ToolOperationClass
import com.hilex.core.model.ToolVersion
import com.hilex.core.workspace.FileScopePath
import com.hilex.core.workspace.PreconditionHashMismatch
import com.hilex.core.workspace.ScopeNotAvailable
import com.hilex.core.workspace.SymlinkEscapesRoot
import com.hilex.core.workspace.SymlinkInPath
import com.hilex.core.workspace.WorkspaceArtifactStore
import com.hilex.core.workspace.WorkspaceLayout
import com.hilex.core.workspace.WorkspaceQuota
import com.hilex.core.workspace.WriteDestinationExists
import com.hilex.core.workspace.WriteOutcome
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
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.IOException
import kotlin.time.Duration.Companion.seconds

/**
 * The `write` tool publishes UTF-8 content at a model-safe [FileScopePath]. Creation requires
 * an unused name. Overwrite requires a full-file digest. The local writer checks the digest
 * after staging, immediately before rename. External writers can still race the hash read and
 * rename. Document providers perform optimistic checks and may expose partial writes.
 *
 * Contract: LOCAL_MUTATION, non-idempotent (a fresh append is another effect),
 * LOCAL_ANDROID, built-in origin, no
 * required capabilities (workspace writes need no OS permission). Ordinary workspace root files
 * are writable; `.helix/` internals remain protected.
 */
@Suppress("TooManyFunctions") // one helper per schema primitive; splitting fragments the tool
object WriteTool {
    const val NAME: String = "write"

    const val VERSION: Int = 1

    /**
     * The hard cap on `content` length (chars, so up to 4× that in UTF-8 bytes): `write` holds the
     * whole payload in memory before the atomic publish, so an unbounded string would OOM the
     * process. The schema declares it; [parseArgs] re-checks it defensively (schema validation is
     * a contract, not a boundary).
     */
    const val MAX_CONTENT_LENGTH: Int = 1 shl 22

    /** The registered contract. Input: `path`, `content`, optional `overwrite`. */
    fun descriptor(): ToolDescriptor =
        ToolDescriptor(
            name = ToolName(NAME),
            version = ToolVersion(VERSION),
            description =
                "Create a new UTF-8 file directly with write(path,content); creation refuses an existing target. " +
                    "For append=true or overwrite=true, reuse a complete UTF-8 read up to 32 KiB of the target. " +
                    "For a partial or larger read, use includeSha256=true up to 32 MiB (maxBytes=1 suffices). " +
                    "For delegated writes, read and write in the same script invocation. " +
                    "The parent directory must already exist: " +
                    "use files_mkdir first when creating a new output directory " +
                    "(discover it with tools_search if needed). Writes persist after task failure/cancellation; " +
                    "the result is a receipt, not a backup. If undo is requested, first copy the original " +
                    "with files_copy, verify its sha256 against the original, then overwrite. " +
                    "Restore only explicitly, checking the current file hash to avoid replacing newer changes.",
            inputSchema = inputSchema(),
            outputSchema = outputSchema(),
            operationClass = ToolOperationClass.LOCAL_MUTATION,
            timeout = 30.seconds,
            maxOutputBytes = 8 * 1024,
            requiredCapabilities = emptySet(),
            idempotency = Idempotency.NON_IDEMPOTENT,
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
                        stringSchema(
                            maxLength = 512,
                            description =
                                "Target file. .helix/ is reserved. $FILE_PATH_HELP " +
                                    "For overwrite=true or append=true, read the target first. " +
                                    "Helix checks its version.",
                        ),
                    )
                    put(
                        "content",
                        stringSchema(
                            maxLength = MAX_CONTENT_LENGTH,
                            description = "The UTF-8 text content to write",
                        ),
                    )
                    put(
                        "append",
                        buildJsonObject {
                            put("type", JsonPrimitive("boolean"))
                            put(
                                "description",
                                JsonPrimitive("Extend an existing text file, up to 32 MiB; not with overwrite."),
                            )
                        },
                    )
                    put(
                        "overwrite",
                        buildJsonObject {
                            put("type", JsonPrimitive("boolean"))
                            put("default", JsonPrimitive(false))
                            put("description", JsonPrimitive("Replace the file if it already exists (default false)"))
                        },
                    )
                },
            )
            put("required", JsonArray(listOf(JsonPrimitive("path"), JsonPrimitive("content"))))
            put("additionalProperties", JsonPrimitive(false))
        }

    private fun outputSchema(): JsonObject =
        buildJsonObject {
            put("type", JsonPrimitive("object"))
            put(
                "properties",
                buildJsonObject {
                    put("path", stringSchema(maxLength = 512, description = null))
                    put("sizeBytes", integerSchema())
                    put("sha256", stringSchema(maxLength = 64, description = null))
                    put(
                        "previousSha256",
                        stringSchema(
                            maxLength = 64,
                            description = "Previous content verified at publish; absent for unguarded writes.",
                        ),
                    )
                    put("encoding", stringSchema(maxLength = 16, description = null))
                    put("mimeType", stringSchema(maxLength = 64, description = null))
                    put("overwritten", booleanSchema())
                    put("usageBytesAfter", integerSchema())
                },
            )
            put(
                "required",
                JsonArray(
                    listOf(
                        JsonPrimitive("path"),
                        JsonPrimitive("sizeBytes"),
                        JsonPrimitive("sha256"),
                        JsonPrimitive("encoding"),
                        JsonPrimitive("mimeType"),
                        JsonPrimitive("overwritten"),
                        JsonPrimitive("usageBytesAfter"),
                    ),
                ),
            )
            put("additionalProperties", JsonPrimitive(false))
        }

    /** The implementation bound to [descriptor]. */
    fun executor(
        store: WorkspaceArtifactStore,
        artifactSink: WorkspaceArtifactStore.ArtifactSink? = null,
    ): ToolExecutor =
        executorWithPublisher(store) { path, bytes, region, expected, call ->
            store.writeArtifact(
                path,
                bytes,
                region,
                expected,
                call.sessionId,
                artifactSink,
                call.turnId,
                createOnly = expected == null,
            )
        }

    internal fun executorWithPublisher(
        store: WorkspaceArtifactStore,
        publish: (FileScopePath, ByteArray, String, String?, ExecutableToolCall) -> WriteOutcome,
    ): ToolExecutor =
        object : ToolExecutor {
            override fun execute(call: ExecutableToolCall): ToolExecutorResult {
                if (call.cancel.isCancelled()) return ToolExecutorResult.Cancelled
                return runWrite(store, call, publish)
            }
        }

    @Suppress("ReturnCount", "SwallowedException") // sanitized failure messages; distinct outcomes
    private fun runWrite(
        store: WorkspaceArtifactStore,
        call: ExecutableToolCall,
        publish: (FileScopePath, ByteArray, String, String?, ExecutableToolCall) -> WriteOutcome,
    ): ToolExecutorResult {
        val parsed =
            parseArgs(call.args) ?: return ToolExecutorResult.Failed(
                "invalid write arguments. $FILE_PATH_HELP Content must be text.",
                sideEffectFree = true,
            )
        return try {
            val preflight = writePreflight(store, parsed, call.observedFileVersion?.hex)
            val ok =
                when (preflight) {
                    is WritePreflight.Reject -> {
                        return ToolExecutorResult.Failed(preflight.message, sideEffectFree = true)
                    }

                    is WritePreflight.Ok -> {
                        preflight
                    }
                }
            val expected = call.observedFileVersion?.hex
            val suffix = parsed.content.toByteArray(Charsets.UTF_8)
            val bytes =
                if (parsed.append) {
                    AppendText.prepare(store, parsed.path, ok.sizeBytes, suffix, requireNotNull(expected))
                } else {
                    suffix
                }
            if (call.cancel.isCancelled()) return ToolExecutorResult.Cancelled
            val outcome =
                publish(
                    parsed.path,
                    bytes,
                    ok.region,
                    expected,
                    call,
                )
            fileMutationResult(output(parsed.path, outcome, ok.exists, expected), setOf("encoding", "mimeType"))
        } catch (e: AppendText.Refused) {
            ToolExecutorResult.Failed(requireNotNull(e.message), sideEffectFree = true)
        } catch (e: WriteDestinationExists) {
            ToolExecutorResult.Failed(
                "file already exists; re-read before overwrite: ${parsed.path.toModelReference()}",
                sideEffectFree = true,
            )
        } catch (e: PreconditionHashMismatch) {
            ToolExecutorResult.Failed(fileVersionConflict(parsed.path.toModelReference(), e), sideEffectFree = true)
        } catch (e: WorkspaceQuota.QuotaExceeded) {
            ToolExecutorResult.Failed("workspace quota exceeded; the write was not performed")
        } catch (e: SymlinkInPath) {
            ToolExecutorResult.Failed("path rejected: ${e.message}")
        } catch (e: SymlinkEscapesRoot) {
            ToolExecutorResult.Failed("path rejected: ${e.message}")
        } catch (e: ScopeNotAvailable) {
            ToolExecutorResult.Failed("scope not available: ${e.message}")
        } catch (e: IOException) {
            // The target may already have been published when metadata/probing fails.
            // Do not claim zero effects or disclose the raw filesystem exception.
            ToolExecutorResult.Failed(
                "workspace I/O failure; verify the target file before retrying",
                requiresReview = true,
            )
        }
    }

    /**
     * Resolves the destination region and pre-publish guards for a parsed `write` — a non-user
     * region, a directory target, or an existing file without `overwrite` — returning a stable
     * reject message or the resolved region + existence flag. [WorkspaceArtifactStore.stat] may
     * throw, so the caller runs this inside its guarded block.
     */
    private fun writePreflight(
        store: WorkspaceArtifactStore,
        parsed: Parsed,
        observedVersion: String?,
    ): WritePreflight {
        val region = WorkspaceLayout.regionOf(parsed.path.relativePath)
        if (region == null || !WorkspaceLayout.isRegion(region)) {
            return WritePreflight.Reject(
                "destination must be a user file or directory, outside .helix/: ${parsed.path.toModelReference()}",
            )
        }
        // stat (not probe): a directory target reports "absent" to the probe, and letting
        // it through would make the atomic move fail with a raw exception whose message
        // carries real paths (doc 10) — refuse it up front with a stable message.
        val st = store.stat(parsed.path)
        val reject =
            when {
                !store.stat(parsed.path.parent).isDirectory -> {
                    "destination parent directory does not exist: create it with files_mkdir first, " +
                        "or choose a file in an existing directory"
                }

                st.isDirectory -> {
                    "destination is a directory, not a file: ${parsed.path.toModelReference()}"
                }

                else -> {
                    versionGuard(parsed, st.isRegularFile, observedVersion)
                }
            }
        return reject?.let { WritePreflight.Reject(it) } ?: WritePreflight.Ok(region, st.isRegularFile, st.sizeBytes)
    }

    private fun versionGuard(
        parsed: Parsed,
        exists: Boolean,
        observedVersion: String?,
    ): String? {
        val guarded = parsed.overwrite || parsed.append
        return when {
            parsed.append && !exists -> {
                "Append needs an existing file. Create the first block with write(path,content)."
            }

            exists && !guarded -> {
                "file already exists; read it, then append=true to extend or overwrite=true to replace: " +
                    parsed.path.toModelReference()
            }

            !guarded && observedVersion != null -> {
                "a version-guarded replacement requires overwrite=true"
            }

            guarded && observedVersion == null -> {
                "Read the target again with maxBytes=1 and includeSha256=true. " +
                    "In a script, read and write in the same invocation."
            }

            else -> {
                null
            }
        }
    }

    /** The resolved pre-publish state of a `write`, or a stable reject message. */
    private sealed interface WritePreflight {
        data class Ok(
            val region: String,
            val exists: Boolean,
            val sizeBytes: Long,
        ) : WritePreflight

        data class Reject(
            val message: String,
        ) : WritePreflight
    }

    /** Registers both the contract and the implementation in the given registries. */
    fun register(
        registry: ToolRegistry,
        store: WorkspaceArtifactStore,
        artifactSink: WorkspaceArtifactStore.ArtifactSink? = null,
    ) {
        val d = descriptor()

        registry.register(d, executor(store, artifactSink))
    }

    /** A parsed `write` argument set, or null when any required field is missing or malformed. */
    private data class Parsed(
        val path: FileScopePath,
        val content: String,
        val overwrite: Boolean,
        val append: Boolean,
    )

    /**
     * Extracts [Parsed] from the (already schema-validated) arguments. A malformed model reference
     * or a removed argument is reported as absent (null). The caller supplies public
     * schema guidance without disclosing internal host paths.
     */
    @Suppress("SwallowedException") // a bad model reference / hash is deliberately null, not propagated (sanitized)
    private fun parseArgs(args: JsonObject): Parsed? {
        val ref = args["path"]?.jsonPrimitive?.content
        val content = args["content"]?.jsonPrimitive?.content
        val path = ref?.let { runCatching { FileScopePath.fromModelReference(it) }.getOrNull() }
        val missing = ref == null || content == null || path == null
        // Defensive cap: the schema already bounds `content`, but the executor must not depend
        // on the caller validating it — an unbounded payload would be held whole in memory.
        val oversized = content != null && content.length > MAX_CONTENT_LENGTH
        val overwrite = boolValue(args["overwrite"]) ?: false
        val append = boolValue(args["append"]) ?: false
        val invalidOptions = "expectedSha256" in args || (overwrite && append)
        if (missing || oversized || invalidOptions) return null
        return Parsed(path, content, overwrite, append)
    }

    /** Reads an optional boolean argument, or null when absent/not a boolean. */
    private fun boolValue(element: JsonElement?): Boolean? =
        (element as? JsonPrimitive)?.let { p ->
            when {
                p.isString -> p.content.toBooleanStrictOrNull()
                p.content == "true" -> true
                p.content == "false" -> false
                else -> null
            }
        }

    private fun output(
        path: FileScopePath,
        outcome: WriteOutcome,
        overwritten: Boolean,
        previousSha256: String?,
    ): JsonObject =
        buildJsonObject {
            put("path", JsonPrimitive(path.toModelReference()))
            put("sizeBytes", JsonPrimitive(outcome.record.sizeBytes))
            put("sha256", JsonPrimitive(outcome.record.sha256))
            previousSha256?.let { put("previousSha256", JsonPrimitive(it)) }
            put("encoding", JsonPrimitive(outcome.probe.encoding.name))
            put("mimeType", JsonPrimitive(outcome.record.mediaType))
            put("overwritten", JsonPrimitive(overwritten))
            put("usageBytesAfter", JsonPrimitive(outcome.usageBytesAfter))
        }

    private fun stringSchema(
        maxLength: Int?,
        description: String?,
    ): JsonObject =
        buildJsonObject {
            put("type", JsonPrimitive("string"))
            maxLength?.let { put("maxLength", JsonPrimitive(it)) }
            description?.let { put("description", JsonPrimitive(it)) }
        }

    private fun integerSchema(): JsonObject = buildJsonObject { put("type", JsonPrimitive("integer")) }

    private fun booleanSchema(): JsonObject = buildJsonObject { put("type", JsonPrimitive("boolean")) }
}
