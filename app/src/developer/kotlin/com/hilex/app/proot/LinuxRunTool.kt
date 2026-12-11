package com.hilex.app.proot

import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.ToolName
import com.hilex.core.model.ToolOperationClass
import com.hilex.core.model.ToolVersion
import com.hilex.runtime.proot.client.ProotEnvScreen
import com.hilex.runtime.proot.core.GuestMedia
import com.hilex.runtime.proot.ipc.ProotJobCommand
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.Idempotency
import com.hilex.tools.framework.ToolDescriptor
import com.hilex.tools.framework.ToolDiscoveryHints
import com.hilex.tools.framework.ToolExecutor
import com.hilex.tools.framework.ToolExecutorResult
import com.hilex.tools.framework.ToolJsonNumbers
import com.hilex.tools.framework.ToolOrigin
import com.hilex.tools.framework.withModelInputShape
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.security.MessageDigest
import kotlin.time.Duration.Companion.seconds

/** Passive installation admission; actual execution still checks scope, permission and physical capacity. */
enum class LinuxRuntimeGate {
    READY,
    NOT_INSTALLED,
    DISABLED_OR_FORCED_STOPPED,
    NEEDS_MAINTENANCE,
}

/**
 * The `bash` built-in tool (roadmap HXA-085): runs an Agent-proposed Linux
 * command in the bundled private PRoot process.
 *
 * Contract:
 * - [ToolOperationClass.CODE_EXECUTION]: current session effect rules determine approval.
 *   Required approval binds the exact call and never comes from model output.
 * - [ExecutionTargetType.LOCAL_PROOT]: the Policy Engine's `ISOLATED_RUNTIME_REQUIRES_ADVANCED`
 *   denial is the STANDARD-profile gate (ADR-0012). Independent jobs use bounded physical
 *   capacity and may overlap terminal sessions or file tools. Shared output correctness
 *   belongs to the caller, not a global runtime lane or implicit result lock.
 * - ADR-0049: trusted developer execution shares app data and network permissions.
 */
object LinuxRunTool {
    const val NAME: String = "bash"

    /**
     * The minimum future distance of a job's kill deadline (the wire invariant: the
     * companion's watchdog kills the process group AT the deadline, so it must still be
     * in the future at submit time).
     */
    internal const val MIN_JOB_DEADLINE_MS: Long = 1_000L

    const val VERSION: Int = 1

    /** Fixed execution budget; the model may lower (per call) but never raise it. */
    const val DEFAULT_DEADLINE_SECONDS: Long = 60

    /** Framework hard bound: the job deadline + the client's own wait grace. */
    private const val TOOL_TIMEOUT_SECONDS: Long = DEFAULT_DEADLINE_SECONDS + 60

    private const val MAX_SCRIPT_CHARS: Int = 8192

    private const val ENV_MAX_ENTRIES: Int = 64

    private const val MAX_FILES_PER_JOB: Int = 64

    internal const val LINUX_PATH_HELP =
        "Alpine /tmp is per job. Save files for later jobs or view_image " +
            "under the approved /workspace. /sdcard maps authorized primary shared storage. "

    internal const val SCRIPT_TOOL_HELP =
        "With user-enabled delegation: Python `import hilex; hilex.call(name, args)`; " +
            "Node `import {call} from 'hilex'; await call(name, args)`. Normal tool authorization applies."

    private val commandSchema = inputSchema()
    private val commandFields = (commandSchema.getValue("properties") as JsonObject).keys

    /** Bounded model-visible stdout/stderr capture. */
    internal const val MAX_CAPTURE_BYTES: Long = 1L * 1024L * 1024L

    /**
     * The registered contract. Input: a required `/bin/bash` script, optional
     * `workspace` (frozen resource reference), nested `cwd`, optional screened environment,
     * `files` (references within the workspace), `artifacts` (deliverables), and optional `timeoutSeconds`.
     */
    fun descriptor(): ToolDescriptor {
        val base = foregroundDescriptor()
        val fields = commandSchema.getValue("properties") as JsonObject
        val outputFields = base.outputSchema.getValue("properties") as JsonObject
        val jobFields =
            buildJsonObject {
                for (field in listOf(
                    "accepted",
                    "executionComplete",
                    "settlementPending",
                    "acknowledged",
                    "resultAvailable",
                    "streamsAvailable",
                    "streamsTruncated",
                )) {
                    put(field, buildJsonObject { put("type", "boolean") })
                }
                for (field in listOf("originalCallId", "jobId", "waitReason", "failureReason")) {
                    put(field, buildJsonObject { put("type", "string") })
                }
                // The schema subset has no null type; a terminal Job may have no process exit code or receipt.
                put(
                    "exitCode",
                    buildJsonObject { put("description", "Integer process exit code, or null if unknown.") },
                )
                put(
                    "terminalCommit",
                    buildJsonObject { put("description", "Original terminal receipt hash, or null.") },
                )
            }
        return base
            .copy(
                inputSchema =
                    JsonObject(
                        commandSchema + ("properties" to JsonObject(fields + DetachedJobTools.launchProperties)),
                    ),
                outputSchema =
                    JsonObject(
                        base.outputSchema +
                            mapOf(
                                "properties" to JsonObject(outputFields + jobFields),
                                "required" to JsonArray(listOf(JsonPrimitive("state"))),
                            ),
                    ),
                maxOutputBytes = DetachedJobTools.COLLECTION_OUTPUT_BYTES + 256L,
                discoveryCompanions = DetachedJobTools.companions,
            ).withModelInputShape(fieldDescriptions = true)
    }

    internal fun foregroundDescriptor(): ToolDescriptor =
        ToolDescriptor(
            name = ToolName(NAME),
            version = ToolVersion(VERSION),
            description =
                "Run trusted Linux commands in a private process sharing Helix UID and network. " +
                    "PRoot provides neither sandboxing nor ADB/root. Use Mobile Use for Android UI. " +
                    LINUX_PATH_HELP + "Cancellation does not undo writes. " +
                    "Listing files does not limit OS access. " +
                    "Pass one script string to /bin/bash -c. " +
                    "Android shell (app UID): PATH=/system/bin /system/bin/sh -c 'getprop ro.product.model'. " +
                    "Returns stdout/stderr and exit code. " +
                    "In-place files stay at their paths; list artifacts for verified references. " +
                    "Requires ADVANCED and current session authorization. " +
                    "FFmpeg guide: read ${GuestMedia.GUEST_ROOT}/bin/README.md inside the guest using bash. " +
                    "For longer tasks set run_in_background=true; use the original handle, never replay. " +
                    SCRIPT_TOOL_HELP,
            inputSchema = commandSchema,
            outputSchema = outputSchema(),
            operationClass = ToolOperationClass.CODE_EXECUTION,
            timeout = TOOL_TIMEOUT_SECONDS.seconds,
            maxOutputBytes = 256L * 1024L,
            requiredCapabilities = emptySet(),
            idempotency = Idempotency.NON_IDEMPOTENT,
            executionTarget = ExecutionTargetType.LOCAL_PROOT,
            origin = ToolOrigin.BuiltInOrigin,
            discovery =
                ToolDiscoveryHints(
                    category = "code",
                    keywords = setOf("ffmpeg", "ffprobe", "video", "extract frames"),
                ),
        )

    @Suppress("LongMethod") // the schema is the contract: every field is a review surface
    private fun inputSchema(): JsonObject =
        buildJsonObject {
            put("type", JsonPrimitive("object"))
            put(
                "properties",
                buildJsonObject {
                    put(
                        "workspace",
                        buildJsonObject {
                            put("type", "string")
                            put(
                                "description",
                                "Approval-bound workspace. Use a path relative to the current session working " +
                                    "directory or an explicit scope reference. Omit to use the current directory.",
                            )
                        },
                    )
                    put(
                        "artifacts",
                        buildJsonObject {
                            put("type", "array")
                            put("maxItems", 64)
                            put("items", buildJsonObject { put("type", "string") })
                            put(
                                "description",
                                "Optional deliverable paths relative to workspace, not cwd. " +
                                    "In-place files stay there; no output/ convention or copy is required.",
                            )
                        },
                    )
                    put(
                        "script",
                        buildJsonObject {
                            put("type", JsonPrimitive("string"))
                            put("minLength", 1)
                            put("maxLength", JsonPrimitive(MAX_SCRIPT_CHARS))
                            put(
                                "description",
                                JsonPrimitive(
                                    "The entire command as one string passed to /bin/bash -c, including plain " +
                                        "program invocations. The FULL script is shown on the approval card.",
                                ),
                            )
                        },
                    )
                    put(
                        "cwd",
                        buildJsonObject {
                            put("type", JsonPrimitive("string"))
                            put("maxLength", JsonPrimitive(128))
                            put(
                                "description",
                                JsonPrimitive(
                                    "Existing workspace-relative directory, e.g. src/main. " +
                                        "Omit or use . for the workspace root. No absolute paths or ../ escapes.",
                                ),
                            )
                        },
                    )
                    put(
                        "environment",
                        buildJsonObject {
                            put("type", JsonPrimitive("object"))
                            put("maxProperties", ENV_MAX_ENTRIES)
                            put(
                                "additionalProperties",
                                buildJsonObject {
                                    put("type", JsonArray(listOf("string", "number", "boolean").map(::JsonPrimitive)))
                                },
                            )
                            put(
                                "description",
                                JsonPrimitive(
                                    "Environment values are strings; numbers and booleans convert to text. " +
                                        "Only the allowlist " +
                                        "(HOME, PATH, LANG, LC_ALL, TMPDIR, TERM, USER, " +
                                        "SHELL) plus explicitly allowed task variables " +
                                        "pass; secret-named, secret-valued or " +
                                        "credential-shaped entries are refused before " +
                                        "the wire.",
                                ),
                            )
                        },
                    )
                    put(
                        "files",
                        buildJsonObject {
                            put("type", JsonPrimitive("array"))
                            put("items", buildJsonObject { put("type", JsonPrimitive("string")) })
                            put("maxItems", JsonPrimitive(MAX_FILES_PER_JOB))
                            put(
                                "description",
                                JsonPrimitive(
                                    "References must belong to the mounted workspace; no copying.",
                                ),
                            )
                        },
                    )
                    put(
                        "timeoutSeconds",
                        buildJsonObject {
                            put("type", JsonPrimitive("integer"))
                            put("minimum", JsonPrimitive(1))
                            put("maximum", JsonPrimitive(DEFAULT_DEADLINE_SECONDS))
                            put(
                                "description",
                                JsonPrimitive(
                                    "Foreground only. Optional per-call deadline in seconds (≤ " +
                                        DEFAULT_DEADLINE_SECONDS.toString() + "); the job's process " +
                                        "group is killed when it passes.",
                                ),
                            )
                        },
                    )
                },
            )
            put("required", JsonArray(listOf(JsonPrimitive("script"))))
            put("additionalProperties", JsonPrimitive(false))
        }

    @Suppress("LongMethod") // the schema is the contract: every field is a review surface
    private fun outputSchema(): JsonObject =
        buildJsonObject {
            put("type", JsonPrimitive("object"))
            put(
                "properties",
                buildJsonObject {
                    put(
                        "state",
                        buildJsonObject {
                            put("type", JsonPrimitive("string"))
                            put("description", JsonPrimitive("SUCCEEDED or a stable failure code."))
                        },
                    )
                    put(
                        "exitCode",
                        buildJsonObject {
                            put("type", JsonPrimitive("integer"))
                            put("description", JsonPrimitive("The process exit code (0 on success)."))
                        },
                    )
                    put(
                        "stdout",
                        buildJsonObject {
                            put("type", JsonPrimitive("string"))
                            put("description", JsonPrimitive("Captured stdout (bounded)."))
                        },
                    )
                    put(
                        "stderr",
                        buildJsonObject {
                            put("type", JsonPrimitive("string"))
                            put("description", JsonPrimitive("Captured stderr (bounded)."))
                        },
                    )
                    put("artifactDirectory", buildJsonObject { put("type", "string") })
                    put("artifactCount", buildJsonObject { put("type", "integer") })
                    put(
                        "unavailableArtifacts",
                        buildJsonObject {
                            put("type", "array")
                            put("items", buildJsonObject { put("type", "object") })
                        },
                    )
                    put("artifactsTruncated", buildJsonObject { put("type", "boolean") })
                    put("logTruncated", buildJsonObject { put("type", "boolean") })
                    put("execution", buildJsonObject { put("type", "object") })
                    put(
                        "artifacts",
                        buildJsonObject {
                            put("type", "array")
                            put("items", buildJsonObject { put("type", "object") })
                        },
                    )
                },
            )
            put(
                "required",
                JsonArray(
                    listOf(
                        JsonPrimitive("state"),
                        JsonPrimitive("exitCode"),
                        JsonPrimitive("stdout"),
                        JsonPrimitive("stderr"),
                    ),
                ),
            )
            put("additionalProperties", JsonPrimitive(false))
        }

    /**
     * The fully validated execution view of one call (the approval hash already bound the
     * raw arguments; this is what runs). [environment] is still the RAW model values — the
     * production executor screens it before the wire; tests verify the screen call.
     */
    data class ParsedLinuxCall(
        val toolCallId: String,
        val turnId: String?,
        /** The trusted dispatch session (HXA-209 C5: the background-job authorization recheck). */
        val sessionId: String? = null,
        val command: ProotJobCommand,
        val cwd: String,
        val environment: Map<String, String>,
        val inputReferences: List<String>,
        /** The APPROVAL-BOUND absolute deadline (epoch ms) — the job's kill deadline. */
        val deadlineEpochMs: Long,
        val workspaceReference: String? = null,
        val artifactPaths: List<String> = emptyList(),
        val resolvedWorkspacePath: String? = null,
        val workspaceWitness: String? = null,
        val toolBridge: com.hilex.tools.framework.HostToolBridge? = null,
        val scriptDirectory: String? = null,
        val scriptSnapshotHash: String? = null,
        val originalToolName: String = NAME,
        val runInBackground: Boolean = false,
    )

    /**
     * The execution seam (production wires the real [ProotJobClient] + [WorkspaceArtifactStore]
     * + gate; tests inject fakes). One call = one job = one stable result; the seam NEVER
     * retries and never fakes success.
     */
    fun interface LinuxExecutor {
        fun execute(
            call: ParsedLinuxCall,
            isCancelled: () -> Boolean,
        ): ToolExecutorResult
    }

    /**
     * The implementation bound to [descriptor]. The runner (production or test seam) is
     * responsible for the [ProotJobSpec] deadline: the framework's [ToolDescriptor.timeout]
     * is the hard outer bound, and the job deadline stays ≤ the per-call `timeoutSeconds`.
     */
    fun executor(runner: LinuxExecutor): ToolExecutor =
        object : ToolExecutor {
            override fun execute(call: ExecutableToolCall): ToolExecutorResult {
                if (call.cancel.isCancelled()) return ToolExecutorResult.Cancelled
                return when (val parsed = parsed(call)) {
                    is ParsedResult.ParseFailure -> failed(parsed.detail)
                    is ParsedResult.Ok -> runner.execute(parsed.call, { call.cancel.isCancelled() })
                }
            }
        }

    /**
     * Parses + validates the call arguments into the execution view, or a stable
     * [ParseFailure] (rendered as a side-effect-free [ToolExecutorResult.Failed] by
     * [executor] — nothing touched the Runtime and no journal entry was created).
     */
    sealed interface ParsedResult {
        data class Ok(
            val call: ParsedLinuxCall,
        ) : ParsedResult

        data class ParseFailure(
            val detail: String,
        ) : ParsedResult
    }

    fun parsed(
        call: ExecutableToolCall,
        defaultDeadlineSeconds: Long = DEFAULT_DEADLINE_SECONDS,
        maximumDeadlineSeconds: Long = DEFAULT_DEADLINE_SECONDS,
        clampToCallDeadline: Boolean = true,
    ): ParsedResult {
        val args = call.args
        if (args[DetachedJobTools.BACKGROUND]?.let { it != JsonPrimitive(false) } == true ||
            !commandFields.containsAll(args.keys - DetachedJobTools.BACKGROUND)
        ) {
            return ParsedResult.ParseFailure(
                "Invalid foreground bash argument; background options require run_in_background=true",
            )
        }
        val script = (args["script"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        return if (script.isNullOrBlank() || '\u0000' in script ||
            script.codePointCount(0, script.length) > MAX_SCRIPT_CHARS
        ) {
            ParsedResult.ParseFailure(
                "invalid `script`: expected nonblank shell text within $MAX_SCRIPT_CHARS characters and no NUL",
            )
        } else {
            parseExecutionOptions(
                call,
                ProotJobCommand.Script(script),
                defaultDeadlineSeconds,
                maximumDeadlineSeconds,
                clampToCallDeadline,
            )
        }
    }

    @Suppress("LongMethod", "CyclomaticComplexMethod", "ReturnCount")
    internal fun parseExecutionOptions(
        call: ExecutableToolCall,
        command: ProotJobCommand,
        defaultDeadlineSeconds: Long = DEFAULT_DEADLINE_SECONDS,
        maximumDeadlineSeconds: Long = DEFAULT_DEADLINE_SECONDS,
        clampToCallDeadline: Boolean = true,
    ): ParsedResult {
        val args = call.args
        val requestedCwd = (args["cwd"] as? JsonPrimitive)?.content.orEmpty()
        val cwd = if (command is ProotJobCommand.Script && requestedCwd == ".") "" else requestedCwd
        if (cwd.isNotEmpty()) {
            try {
                com.hilex.runtime.proot.core.JobPath
                    .validate(cwd)
            } catch (_: com.hilex.runtime.proot.core.JobArchiveException) {
                return ParsedResult.ParseFailure("invalid `cwd`: a strict workspace-relative directory is required")
            }
        }
        val variables = args["environment"]
        if (variables != null && variables !is JsonObject) {
            return ParsedResult.ParseFailure("invalid `environment`: expected an object")
        }
        val entries = (variables as? JsonObject).orEmpty()
        if (entries.size > ENV_MAX_ENTRIES) {
            return ParsedResult.ParseFailure("invalid `environment`: at most $ENV_MAX_ENTRIES entries are allowed")
        }
        val environment =
            entries.mapValues { (_, value) ->
                if (value !is JsonPrimitive || value is JsonNull) {
                    return ParsedResult.ParseFailure("invalid `environment`: expected string, number or boolean")
                }
                value.content
            }
        val inputReferences = (args["files"] as? JsonArray)?.map { (it as JsonPrimitive).content } ?: emptyList()
        if (inputReferences.size > MAX_FILES_PER_JOB) {
            return ParsedResult.ParseFailure("invalid `files`: at most $MAX_FILES_PER_JOB files are allowed")
        }
        // The deadline is bound to the CALL (approval) deadline, clamped down by the
        // model's optional `timeoutSeconds` — never extended past the approved window.
        val perCallMs =
            args["timeoutSeconds"]?.let { value ->
                val seconds = ToolJsonNumbers.longOrNull(value)
                if (seconds != null && seconds in 1..maximumDeadlineSeconds) {
                    seconds * 1000L
                } else {
                    return ParsedResult.ParseFailure("invalid `timeoutSeconds`: must be 1..$maximumDeadlineSeconds")
                }
            } ?: defaultDeadlineSeconds * 1000L
        if (call.deadline.toEpochMilli() < System.currentTimeMillis() + MIN_JOB_DEADLINE_MS) {
            return ParsedResult.ParseFailure(
                "the approval deadline has already passed — the call must be re-approved as a NEW ToolCall",
            )
        }
        // The job's kill deadline: the SOONER of the approval (call) deadline and the
        // per-call `timeoutSeconds` window — never extended past either, always in the
        // future at submit time (the wire invariant).
        val deadlineEpochMs =
            if (clampToCallDeadline) {
                call.deadline.toEpochMilli().coerceAtMost(System.currentTimeMillis() + perCallMs)
            } else {
                // Detached lease is bound by its own approved argument, not the short submit-call timeout.
                System.currentTimeMillis() + perCallMs
            }
        return ParsedResult.Ok(
            ParsedLinuxCall(
                toolCallId = call.toolCallId,
                turnId = call.turnId,
                sessionId = call.sessionId,
                command = command,
                cwd = cwd,
                environment = environment,
                inputReferences = inputReferences,
                deadlineEpochMs = deadlineEpochMs,
                workspaceReference = (args["workspace"] as? JsonPrimitive)?.content,
                artifactPaths = (args["artifacts"] as? JsonArray)?.map { (it as JsonPrimitive).content }.orEmpty(),
                toolBridge = call.hostToolBridge,
                originalToolName = call.toolName,
            ),
        )
    }

    internal fun failed(detail: String): ToolExecutorResult.Failed =
        ToolExecutorResult.Failed(detail, sideEffectFree = true)

    /** The production executor's failure: detail (model-visible) + the stable code (audit). */
    internal fun failed(
        detail: String,
        code: String,
        sideEffectFree: Boolean = true,
        requiresReview: Boolean = false,
    ): ToolExecutorResult.Failed =
        ToolExecutorResult.Failed(
            detail,
            sideEffectFree = sideEffectFree,
            requiresReview = requiresReview,
            auditDetail =
                buildJsonObject {
                    put("code", JsonPrimitive(code))
                },
        )

    @Suppress("SwallowedException", "TooGenericExceptionCaught")
    internal fun sha256Hex(bytes: ByteArray): String {
        val digest =
            try {
                MessageDigest.getInstance("SHA-256").digest(bytes)
            } catch (e: Exception) {
                error("SHA-256 unavailable")
            }
        return digest.joinToString("") { b -> "%02x".format(b) }
    }
}
