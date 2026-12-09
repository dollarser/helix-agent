package com.hilex.tools.files

import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.ToolName
import com.hilex.core.model.ToolOperationClass
import com.hilex.core.model.ToolVersion
import com.hilex.core.workspace.ContentProbe
import com.hilex.core.workspace.FileScopePath
import com.hilex.core.workspace.PreconditionHashMismatch
import com.hilex.core.workspace.ScopeNotAvailable
import com.hilex.core.workspace.SymlinkEscapesRoot
import com.hilex.core.workspace.SymlinkInPath
import com.hilex.core.workspace.WorkspaceArtifactStore
import com.hilex.core.workspace.WorkspaceLayout
import com.hilex.core.workspace.WorkspaceQuota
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
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import kotlin.time.Duration.Companion.seconds

/**
 * The `edit` built-in file tool (roadmap HXA-042): a surgical, content-addressed edit of a
 * workspace text file. A single edit requires exactly one matching start position.
 * Replace-all requires a host-observed full-file digest and uses non-overlapping matches.
 * Both modes publish with the digest of the bytes actually decoded.
 *
 * The file must be present UTF-8 text over its WHOLE content: the 8 KiB probe is a fast
 * pre-filter only, and the full content is strictly decoded (any malformed byte or NUL refuses)
 * before mutation, so a bad byte past the probe window is never republished as U+FFFD. The real
 * path never appears in arguments or output (doc 10).
 */
@Suppress("TooManyFunctions") // one helper per schema primitive; splitting fragments the tool
object EditTool {
    const val NAME: String = "edit"

    const val VERSION: Int = 1

    /** The input content cap; an edit payload never needs more than one 1 MiB window. */
    const val MAX_CONTENT_CHARS: Int = 1024 * 1024

    /**
     * The hard cap on editable file size: an edit decodes the WHOLE file into memory (plus the
     * replaced copy), so an unbounded file would OOM the process — the 1 GiB quota is not an
     * in-memory bound. Larger files are refused with a stable message, not decoded.
     */
    const val MAX_EDITABLE_BYTES: Long = com.hilex.core.workspace.ReadWindow.MAX_HASH_BYTES

    /** Probe encodings acceptable for editing (EMPTY passes: the match check fails closed). */
    private val TEXT_ENCODINGS = setOf(ContentProbe.Encoding.UTF8, ContentProbe.Encoding.EMPTY)

    /** The registered contract. Input: `path`, `oldText`, `newText`, `replaceAll`. */
    fun descriptor(): ToolDescriptor =
        ToolDescriptor(
            name = ToolName(NAME),
            version = ToolVersion(VERSION),
            description =
                "Replace one exact, unique span in the current UTF-8 file. " +
                    "For replaceAll=true, reuse a complete UTF-8 read up to 32 KiB; " +
                    "for a partial or larger read, use includeSha256=true. " +
                    "Edits persist after task failure/cancellation; results are not backups. If undo is requested, " +
                    "copy the original with files_copy and verify its sha256 before editing. " +
                    "Explicit restoration must check the current hash, preserving newer changes.",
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
                            "Target file. .helix/ is reserved. $FILE_PATH_HELP " +
                                "For replaceAll=true, read the target first. Helix checks the observed version.",
                        ),
                    )
                    put(
                        "oldText",
                        stringSchema(
                            maxLength = MAX_CONTENT_CHARS,
                            "The exact existing text to replace (must occur exactly once unless replaceAll)",
                        ),
                    )
                    put(
                        "newText",
                        stringSchema(
                            maxLength = MAX_CONTENT_CHARS,
                            "Replacement text. An empty string deletes the match.",
                        ),
                    )
                    put(
                        "replaceAll",
                        buildJsonObject {
                            put("type", JsonPrimitive("boolean"))
                            put("default", JsonPrimitive(false))
                            put(
                                "description",
                                JsonPrimitive("Replace every occurrence (default: exactly one must match)"),
                            )
                        },
                    )
                },
            )
            put(
                "required",
                JsonArray(
                    listOf(
                        JsonPrimitive("path"),
                        JsonPrimitive("oldText"),
                        JsonPrimitive("newText"),
                    ),
                ),
            )
            put("additionalProperties", JsonPrimitive(false))
        }

    private fun outputSchema(): JsonObject =
        buildJsonObject {
            put("type", JsonPrimitive("object"))
            put(
                "properties",
                buildJsonObject {
                    put("path", stringSchema(maxLength = 512, null))
                    put("replacements", integerSchema())
                    put("sizeBytes", integerSchema())
                    put("sha256", stringSchema(maxLength = 64, null))
                    put("previousSha256", stringSchema(maxLength = 64, "Previous content verified at publish."))
                    put("usageBytesAfter", integerSchema())
                },
            )
            put(
                "required",
                JsonArray(
                    listOf(
                        JsonPrimitive("path"),
                        JsonPrimitive("replacements"),
                        JsonPrimitive("sizeBytes"),
                        JsonPrimitive("sha256"),
                        JsonPrimitive("previousSha256"),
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
        object : ToolExecutor {
            override fun execute(call: ExecutableToolCall): ToolExecutorResult {
                if (call.cancel.isCancelled()) return ToolExecutorResult.Cancelled
                val parsed = parseArgs(call.args)
                return when {
                    parsed == null -> {
                        ToolExecutorResult.Failed("invalid edit arguments", sideEffectFree = true)
                    }

                    parsed.replaceAll && call.observedFileVersion == null -> {
                        ToolExecutorResult.Failed(
                            "Read the target again. For a partial read or a file over 32 KiB, use includeSha256=true.",
                            sideEffectFree = true,
                        )
                    }

                    else -> {
                        runEdit(store, call, artifactSink, parsed)
                    }
                }
            }
        }

    @Suppress("ReturnCount", "SwallowedException") // sanitized failure messages; distinct outcomes
    private fun runEdit(
        store: WorkspaceArtifactStore,
        call: ExecutableToolCall,
        artifactSink: WorkspaceArtifactStore.ArtifactSink?,
        parsed: Parsed,
    ): ToolExecutorResult {
        val ref = parsed.path.toModelReference()
        var publishStarted = false
        return try {
            val region = WorkspaceLayout.regionOf(parsed.path.relativePath)
            if (region == null) {
                return ToolExecutorResult.Failed(
                    "destination must be a user file or directory, outside .helix/: $ref",
                )
            }
            val probe = store.probe(parsed.path)
            probeRefusal(probe, ref)?.let { return it }
            val loaded = loadCurrentContent(store, parsed.path, ref, call.observedFileVersion?.hex)
            val current =
                when (loaded) {
                    is CurrentContent.Refusal -> return loaded.result
                    is CurrentContent.Ready -> loaded
                }
            val count = countMatches(current.text, parsed.oldText, parsed.replaceAll)
            matchRefusal(count, parsed.replaceAll, ref)?.let { return it }
            val updated = current.text.replace(parsed.oldText, parsed.newText)
            stoppedBeforePublish(call)?.let { return it }
            publishStarted = true
            val outcome =
                store.writeArtifact(
                    path = parsed.path,
                    bytes = updated.toByteArray(Charsets.UTF_8),
                    region = region,
                    expectedPreviousSha256 = current.sha256,
                    sessionId = call.sessionId,
                    sink = artifactSink,
                    turnId = call.turnId,
                )
            fileMutationResult(output(parsed.path, count, outcome, current.sha256))
        } catch (e: PreconditionHashMismatch) {
            ToolExecutorResult.Failed(
                fileVersionConflict(ref, e),
                sideEffectFree = true,
            )
        } catch (e: FileNotFoundException) {
            ioFailure(publishStarted)
        } catch (e: WorkspaceQuota.QuotaExceeded) {
            ToolExecutorResult.Failed("workspace quota exceeded; the edit was not performed")
        } catch (e: SymlinkInPath) {
            ToolExecutorResult.Failed("path rejected: ${e.message}")
        } catch (e: SymlinkEscapesRoot) {
            ToolExecutorResult.Failed("path rejected: ${e.message}")
        } catch (e: ScopeNotAvailable) {
            ToolExecutorResult.Failed("scope not available: ${e.message}")
        } catch (e: IOException) {
            ioFailure(publishStarted)
        }
    }

    private fun stoppedBeforePublish(call: ExecutableToolCall): ToolExecutorResult? =
        when {
            call.cancel.isCancelled() -> ToolExecutorResult.Cancelled

            !java.time.Instant
                .now()
                .isBefore(call.deadline) -> ToolExecutorResult.TimedOut

            else -> null
        }

    private fun ioFailure(publishStarted: Boolean) =
        ToolExecutorResult.Failed(
            if (publishStarted) {
                "workspace I/O failure; verify the target file before retrying"
            } else {
                "file read failed before editing; no edit was attempted"
            },
            sideEffectFree = !publishStarted,
            requiresReview = publishStarted,
        )

    /** Registers both the contract and the implementation in the given registries. */
    fun register(
        registry: ToolRegistry,
        store: WorkspaceArtifactStore,
        artifactSink: WorkspaceArtifactStore.ArtifactSink? = null,
    ) {
        val d = descriptor()

        registry.register(d, executor(store, artifactSink))
    }

    /** A parsed `edit` argument set, or null when a required field is missing or malformed. */
    private data class Parsed(
        val path: FileScopePath,
        val oldText: String,
        val newText: String,
        val replaceAll: Boolean,
    )

    @Suppress("SwallowedException") // a bad reference / hash is deliberately null (sanitized)
    private fun parseArgs(args: JsonObject): Parsed? {
        val ref = args["path"]?.jsonPrimitive?.content
        val oldText = args["oldText"]?.jsonPrimitive?.content
        val newText = args["newText"]?.jsonPrimitive?.content
        val path = ref?.let { runCatching { FileScopePath.fromModelReference(it) }.getOrNull() }
        val flag = args["replaceAll"] as? JsonPrimitive
        val replaceAll = flag?.takeUnless { it.isString }?.content?.toBooleanStrictOrNull()
        val invalidFlag = "replaceAll" in args && replaceAll == null
        val missingText = oldText.isNullOrEmpty() || newText == null
        val invalidArguments = invalidFlag || "expectedSha256" in args
        if (missingText || path == null || invalidArguments) return null
        return Parsed(path, oldText, newText, replaceAll == true)
    }

    private fun matchRefusal(
        count: Int,
        replaceAll: Boolean,
        ref: String,
    ): ToolExecutorResult.Failed? {
        val detail =
            when {
                count == 0 && replaceAll -> "oldText not found: $ref"
                count == 0 -> "oldText must occur exactly once (not found); re-read the file: $ref"
                count > 1 && !replaceAll -> "oldText must occur exactly once (multiple matches); narrow the span: $ref"
                else -> return null
            }
        return ToolExecutorResult.Failed(detail, sideEffectFree = true)
    }

    private fun countMatches(
        haystack: String,
        needle: String,
        replaceAll: Boolean,
    ): Int {
        var count = 0
        var from = 0
        while (replaceAll || count < 2) {
            val i = haystack.indexOf(needle, from)
            if (i < 0) break
            count++
            from = i + if (replaceAll) needle.length else 1
        }
        return count
    }

    /**
     * The pre-decode probe gate, fail-closed: a missing file, a file too large to decode whole
     * (the full-content decode holds it in memory — the quota is not an in-memory bound, so an
     * oversized file is a stable refusal, not an OOM), and an encoding that cannot round-trip
     * through read/replace/re-encode. An EMPTY file passes — the match check fails closed.
     */
    private fun probeRefusal(
        probe: ContentProbe.Result,
        ref: String,
    ): ToolExecutorResult? =
        when {
            probe.sizeBytes < 0 -> {
                ToolExecutorResult.Failed("file not found: $ref")
            }

            probe.sizeBytes > MAX_EDITABLE_BYTES -> {
                ToolExecutorResult.Failed("file too large to edit: $ref")
            }

            probe.encoding !in TEXT_ENCODINGS -> {
                ToolExecutorResult.Failed(
                    "file is not UTF-8 text; use write to replace it whole: $ref",
                )
            }

            else -> {
                null
            }
        }

    /**
     * Strict whole-file UTF-8 gate. [ContentProbe] classifies only the leading 8 KiB, so a file
     * that is clean text in the prefix but carries an invalid sequence (or a NUL byte) in the
     * tail would otherwise pass the probe; decoding the FULL content with REPORT error action
     * refuses it fail-closed instead of republishing U+FFFD.
     *
     * @return the decoded text, or null when [bytes] is not acceptable UTF-8 text.
     */
    @Suppress("SwallowedException") // a decode failure is deliberately null (refusal, sanitized message)
    private fun decodeStrictUtf8Text(bytes: ByteArray): String? {
        if (bytes.any { it == 0.toByte() }) return null
        return try {
            Charsets.UTF_8
                .newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        } catch (e: CharacterCodingException) {
            null
        }
    }

    /** The post-probe outcome of loading a file's current content: ready text or a refusal. */
    private sealed interface CurrentContent {
        data class Ready(
            val text: String,
            val sha256: String,
        ) : CurrentContent

        data class Refusal(
            val result: ToolExecutorResult,
        ) : CurrentContent
    }

    /**
     * Loads and strictly decodes the file's current content with the post-probe guards: a file
     * that vanished or grew past the cap between the probe gate and the read is refused (the cap
     * is an in-memory bound, not just a quota matter), and any non-UTF-8 content is refused
     * strict — the probe saw only an 8 KiB prefix, so a bad tail byte is refused here, not
     * republished as U+FFFD.
     */
    private fun loadCurrentContent(
        store: WorkspaceArtifactStore,
        path: FileScopePath,
        ref: String,
        expectedSha256: String?,
    ): CurrentContent {
        val fresh = store.stat(path)
        val sizeRefusal =
            when {
                fresh.sizeBytes < 0 -> "file not found: $ref"
                fresh.sizeBytes > MAX_EDITABLE_BYTES -> "file too large to edit: $ref"
                else -> null
            }
        if (sizeRefusal != null) {
            return CurrentContent.Refusal(ToolExecutorResult.Failed(sizeRefusal))
        }
        val bytes = store.readAll(path)
        val hash =
            java.security.MessageDigest
                .getInstance(
                    "SHA-256",
                ).digest(bytes)
                .joinToString("") { "%02x".format(it) }
        if (expectedSha256 != null && hash != expectedSha256) throw PreconditionHashMismatch(expectedSha256, hash)
        val text = decodeStrictUtf8Text(bytes)
        return if (text == null) {
            CurrentContent.Refusal(
                ToolExecutorResult.Failed("file is not UTF-8 text; use write to replace it whole: $ref"),
            )
        } else {
            CurrentContent.Ready(text, hash)
        }
    }

    private fun output(
        path: FileScopePath,
        replacements: Int,
        outcome: WriteOutcome,
        previousSha256: String,
    ): JsonObject =
        buildJsonObject {
            put("path", JsonPrimitive(path.toModelReference()))
            put("replacements", JsonPrimitive(replacements.toLong()))
            put("sizeBytes", JsonPrimitive(outcome.record.sizeBytes))
            put("sha256", JsonPrimitive(outcome.record.sha256))
            put("previousSha256", JsonPrimitive(previousSha256))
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
}
