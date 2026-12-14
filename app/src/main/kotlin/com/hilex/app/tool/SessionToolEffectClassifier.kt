package com.hilex.app.tool

import com.hilex.app.application.tools.BoundFileIdentity
import com.hilex.app.documents.HtmlPdfExport
import com.hilex.app.documents.OfficeTextExport
import com.hilex.core.model.OperationEffect
import com.hilex.core.model.ToolOperationClass
import com.hilex.core.policy.OperationFootprint
import com.hilex.core.policy.RmCommandRule
import com.hilex.core.workspace.FileScopePath
import com.hilex.extensions.documents.HtmlPdfTool
import com.hilex.extensions.documents.OfficeTextTool
import com.hilex.tools.framework.BashBackgroundPermission
import com.hilex.tools.framework.CallEffectClassification
import com.hilex.tools.framework.ToolDescriptor
import com.hilex.tools.framework.ToolDispatchRequest
import com.hilex.tools.framework.ToolEffectClassifier
import com.hilex.tools.framework.ToolOrigin
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The app's [ToolEffectClassifier] (HXA-209 B3, ADR-PERMISSIONS-001 section 2 step 4,
 * execution-domain matrix section 5): the platform-side effect classification of every
 * execution lane, feeding the single session permission resolver.
 *
 * Rules (fail-closed: an unproven effect is UNDETERMINED, never dropped; a parseable effect is
 * never guessed optimistic):
 * - Shell (`bash`, developer only): COMMAND_EXECUTION is determined; the six other
 *   categories are UNDETERMINED — a `cd` is not a containment boundary and no isolation layer
 *   proves the absence of a file/network/device effect. The explicit `rm -rf` hit is the
 *   separate floor rule (ADR section 3).
 * - QuickJS (`code_javascript_run`): the sandboxed engine is the whole effect surface —
 *   COMMAND_EXECUTION, nothing else (its host bridge is a closed, platform-owned set; doc 03).
 * - MCP / A2A origins: UNDETERMINED remote business mutation — a `readOnlyHint`, a tool name
 *   and the model-visible description never prove the absence of a remote write (ADR 1.2);
 *   the HTTP method is never a classification input.
 * - File lane: each `scope:<scopeId>:<relative>` argument is resolved against the session's
 *   bound directory, including witnessed aliases on the same shared volume. Inside is _WORKSPACE;
 *   anything else is _EXTERNAL. A move mutates its source; copy/extract read theirs.
 * - Everything else READ_ONLY: no gated effect (local reads and network reads are never gated —
 *   READ_ONLY still allows network queries and browsing).
 * - Browser interaction (click/type/scroll/download): UNDETERMINED remote business mutation.
 * - Everything else the app can mutate (device/external actions, privileged, unknown):
 *   UNDETERMINED device system mutation — the conservative bucket that ASKs in every preset
 *   that asks for device operations.
 */
class SessionToolEffectClassifier(
    /** The session's bound workspace scope id (`session.directoryRef ?: APP_SCOPE_ID`), or null. */
    private val sessionWorkspace: (sessionId: String) -> String?,
    private val documentSource: ((sessionId: String, reference: String) -> String?)? = null,
    private val fileIdentity: BoundFileIdentity = BoundFileIdentity(),
) : ToolEffectClassifier {
    constructor(sessionWorkspace: (String) -> String?) : this(sessionWorkspace, null)

    fun isWorkspacePath(
        path: FileScopePath,
        sessionId: String,
    ): Boolean = insideWorkspace(path, sessionWorkspace(sessionId))

    override fun classify(
        request: ToolDispatchRequest,
        descriptor: ToolDescriptor,
    ): CallEffectClassification {
        val special = specialFootprint(request, descriptor)
        if (special != null) return special
        val name = descriptor.name.value
        return when (name) {
            "skills_preview", "skills_install" -> {
                val reads = fileFootprint(name, request.args, request.sessionId, readTool = true).footprint
                val installation =
                    if (name == "skills_install") setOf(OperationEffect.DEVICE_SYSTEM_MUTATION) else emptySet()
                CallEffectClassification(reads.copy(undeterminedEffects = reads.undeterminedEffects + installation))
            }

            LINUX_RUN, "skills_run" -> {
                linuxClassification(request.args, name == LINUX_RUN && BashBackgroundPermission.requested(request.args))
            }

            LINUX_JOB_COLLECT -> {
                CallEffectClassification(OperationFootprint())
            }

            QUICKJS_RUN -> {
                if ((request.args["access"] as? JsonPrimitive)?.content == "native") {
                    linuxClassification(JsonObject(emptyMap()))
                } else {
                    CallEffectClassification(OperationFootprint(effects = setOf(OperationEffect.COMMAND_EXECUTION)))
                }
            }

            LINUX_JOB_CANCEL -> {
                CallEffectClassification(
                    OperationFootprint(effects = setOf(OperationEffect.COMMAND_EXECUTION)),
                )
            }

            else -> {
                classifyOther(request, descriptor)
            }
        }
    }

    private fun specialFootprint(
        request: ToolDispatchRequest,
        descriptor: ToolDescriptor,
    ): CallEffectClassification? =
        when {
            com.hilex.extensions.documents.DocumentTools
                .owns(descriptor) -> {
                documentFootprint(request, descriptor)
            }

            descriptor.isBrowserUpload() -> {
                val reads =
                    fileFootprint(
                        descriptor.name.value,
                        request.args,
                        request.sessionId,
                        readTool = true,
                    ).footprint
                CallEffectClassification(
                    reads.copy(
                        undeterminedEffects =
                            reads.undeterminedEffects + OperationEffect.REMOTE_BUSINESS_MUTATION,
                    ),
                )
            }

            else -> {
                null
            }
        }

    private fun handoffEffects(
        request: ToolDispatchRequest,
        name: String,
    ): CallEffectClassification {
        val references =
            request.args["path"]?.let { listOf(it) } ?: (request.args["paths"] as? JsonArray).orEmpty()
        val reads =
            references.map { reference ->
                fileFootprint(
                    name,
                    JsonObject(mapOf("path" to reference)),
                    request.sessionId,
                    readTool = true,
                ).footprint
            }
        return CallEffectClassification(
            OperationFootprint(
                effects = reads.flatMap { it.effects }.toSet(),
                undeterminedEffects =
                    reads.flatMap { it.undeterminedEffects }.toSet() +
                        OperationEffect.DEVICE_SYSTEM_MUTATION,
            ),
        )
    }

    private fun classifyOther(
        request: ToolDispatchRequest,
        descriptor: ToolDescriptor,
    ): CallEffectClassification {
        val name = descriptor.name.value
        return when {
            descriptor.isDeviceFileHandoff() -> {
                handoffEffects(request, name)
            }

            descriptor.origin is ToolOrigin.McpOrigin || descriptor.origin is ToolOrigin.A2aOrigin -> {
                undetermined(OperationEffect.REMOTE_BUSINESS_MUTATION)
            }

            descriptor.origin == ToolOrigin.BuiltInOrigin && name in builtInEffects -> {
                CallEffectClassification(OperationFootprint(setOf(builtInEffects.getValue(name))))
            }

            name in FILE_READ_TOOLS -> {
                fileFootprint(name, request.args, request.sessionId, readTool = true)
            }

            name in FILE_MUTATION_TOOLS -> {
                fileFootprint(name, request.args, request.sessionId, readTool = false)
            }

            descriptor.isBuiltInMetadata() -> {
                // Closed session metadata is admitted by Policy, not device mutation.
                // The registry forbids external tools from claiming METADATA.
                CallEffectClassification(OperationFootprint())
            }

            descriptor.operationClass == ToolOperationClass.READ_ONLY -> {
                CallEffectClassification(OperationFootprint())
            }

            com.hilex.core.model.Capability.WEB_BROWSING in descriptor.requiredCapabilities -> {
                undetermined(OperationEffect.REMOTE_BUSINESS_MUTATION)
            }

            name in NETWORK_READ_TOOLS -> {
                CallEffectClassification(OperationFootprint())
            }

            descriptor.operationClass == ToolOperationClass.NETWORK -> {
                undetermined(OperationEffect.REMOTE_BUSINESS_MUTATION)
            }

            else -> {
                undetermined(OperationEffect.DEVICE_SYSTEM_MUTATION)
            }
        }
    }

    private fun documentFootprint(
        request: ToolDispatchRequest,
        descriptor: ToolDescriptor,
    ): CallEffectClassification {
        val name = descriptor.name.value
        if (name == OfficeTextTool.NAME || name == HtmlPdfTool.NAME) {
            return documentMutation(request, name)
        }
        val source =
            if (name == "documents_inspect") {
                (request.args["path"] as? JsonPrimitive)?.content
            } else {
                (request.args["documentRef"] as? JsonPrimitive)?.content?.let {
                    documentSource?.invoke(
                        request.sessionId,
                        it,
                    )
                }
            }
        return if (source == null || !source.startsWith("scope:")) {
            undetermined(OperationEffect.FILE_READ_EXTERNAL)
        } else {
            fileFootprint(name, JsonObject(mapOf("path" to JsonPrimitive(source))), request.sessionId, readTool = true)
        }
    }

    private fun documentMutation(
        request: ToolDispatchRequest,
        name: String,
    ): CallEffectClassification {
        val workspace = sessionWorkspace(request.sessionId)
        val reference = (request.args["path"] as? JsonPrimitive)?.content
        val source = reference?.let { runCatching { FileScopePath.fromModelReference(it) }.getOrNull() }
        val filename = (request.args["filename"] as? JsonPrimitive)?.content
        val destination =
            runCatching {
                when {
                    name == HtmlPdfTool.NAME -> {
                        filename?.let(HtmlPdfExport::destination)
                            ?: HtmlPdfExport.outputDirectory
                    }

                    source == null -> {
                        null
                    }

                    OfficeTextExport.editsOriginal(source, filename) -> {
                        source
                    }

                    else -> {
                        OfficeTextExport.destination(requireNotNull(filename))
                    }
                }
            }.getOrNull()
        val mutation =
            if (destination != null && insideWorkspace(destination, workspace)) {
                OperationEffect.FILE_MUTATION_WORKSPACE
            } else {
                OperationEffect.FILE_MUTATION_EXTERNAL
            }
        val effects = mutableSetOf(mutation)
        if (name == OfficeTextTool.NAME || reference != null) {
            effects += fileReadEffect(source != null && insideWorkspace(source, workspace))
        }
        return CallEffectClassification(OperationFootprint(effects))
    }

    /** The Shell lane: a command runs with the app's full reach; only the rm floor is determined. */
    private fun linuxClassification(
        args: JsonObject,
        background: Boolean = false,
    ): CallEffectClassification {
        val argv =
            (args["argv"] as? JsonArray)?.mapNotNull { element ->
                (element as? JsonPrimitive)?.takeIf { it.isString }?.content
            }
        val script = (args["script"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        val rmCommandHit =
            when {
                argv != null -> RmCommandRule.checkArgv(argv) is RmCommandRule.Verdict.RmRfDir
                script != null -> RmCommandRule.checkScript(script) is RmCommandRule.Verdict.RmRfDir
                else -> false
            }
        return CallEffectClassification(
            OperationFootprint(
                effects =
                    if (background) {
                        setOf(OperationEffect.COMMAND_EXECUTION, OperationEffect.BACKGROUND_COMMAND_EXECUTION)
                    } else {
                        setOf(OperationEffect.COMMAND_EXECUTION)
                    },
                undeterminedEffects =
                    setOf(
                        OperationEffect.FILE_READ_WORKSPACE,
                        OperationEffect.FILE_READ_EXTERNAL,
                        OperationEffect.FILE_MUTATION_WORKSPACE,
                        OperationEffect.FILE_MUTATION_EXTERNAL,
                        OperationEffect.REMOTE_BUSINESS_MUTATION,
                        OperationEffect.DEVICE_SYSTEM_MUTATION,
                    ),
            ),
            rmCommandHit = rmCommandHit,
        )
    }

    /**
     * The file lane: every `scope:<scopeId>:<...>` argument maps to a read and/or a mutation
     * effect, WORKSPACE when contained in the bound directory, EXTERNAL otherwise
     * (including every unparseable reference — fail closed).
     */
    private fun fileFootprint(
        name: String,
        args: JsonObject,
        sessionId: String,
        readTool: Boolean,
    ): CallEffectClassification {
        val workspaceId = sessionWorkspace(sessionId)
        val effects = mutableSetOf<OperationEffect>()
        for ((key, element) in args) {
            val reference = (element as? JsonPrimitive)?.takeIf { it.isString }?.content
            if (reference == null || !reference.startsWith(SCOPE_PREFIX)) continue
            val path = runCatching { FileScopePath.fromModelReference(reference) }.getOrNull()
            val inWorkspace = path != null && insideWorkspace(path, workspaceId)
            val read = fileReadEffect(inWorkspace)
            val mutation =
                if (inWorkspace) OperationEffect.FILE_MUTATION_WORKSPACE else OperationEffect.FILE_MUTATION_EXTERNAL
            when {
                readTool -> {
                    effects += read
                }

                key in SOURCE_KEYS -> {
                    effects += read
                    // A move also MUTATES its source (a copy whose source is deleted).
                    if (name == FILES_MOVE) effects += mutation
                }

                key in TARGET_KEYS -> {
                    effects += mutation
                }

                // An unrecognized scope-referencing argument on a mutation tool is a mutation:
                // a file tool that gains a path argument is never silently under-classified.
                else -> {
                    effects += mutation
                }
            }
        }
        return CallEffectClassification(OperationFootprint(effects = effects))
    }

    private fun insideWorkspace(
        path: FileScopePath,
        reference: String?,
    ): Boolean {
        val workspace =
            reference?.let {
                runCatching {
                    if (it.startsWith(SCOPE_PREFIX)) FileScopePath.fromModelReference(it) else FileScopePath(it, "")
                }.getOrNull()
            } ?: return false
        return fileIdentity.contains(workspace, path)
    }

    companion object {
        private val builtInEffects =
            com.hilex.app.memory.MemoryTools.reads
                .associateWith { OperationEffect.FILE_READ_EXTERNAL } +
                com.hilex.app.memory.MemoryTools.writes
                    .associateWith { OperationEffect.FILE_MUTATION_EXTERNAL } +
                mapOf(
                    "session_rename" to OperationEffect.DEVICE_SYSTEM_MUTATION,
                    "session_create" to OperationEffect.DEVICE_SYSTEM_MUTATION,
                    "session_queue" to OperationEffect.DEVICE_SYSTEM_MUTATION,
                    "session_steer" to OperationEffect.DEVICE_SYSTEM_MUTATION,
                    "session_archive" to OperationEffect.DEVICE_SYSTEM_MUTATION,
                    "session_restore" to OperationEffect.DEVICE_SYSTEM_MUTATION,
                    "settings_apply" to OperationEffect.DEVICE_SYSTEM_MUTATION,
                    "device_open_settings" to OperationEffect.DEVICE_SYSTEM_MUTATION,
                    "hilex_request_permission" to OperationEffect.DEVICE_SYSTEM_MUTATION,
                    "provider_setup" to OperationEffect.DEVICE_SYSTEM_MUTATION,
                )

        const val LINUX_RUN: String = "bash"
        const val LINUX_JOB_CANCEL: String = "code_linux_job_cancel"
        const val LINUX_JOB_COLLECT: String = "code_linux_job_collect"

        const val QUICKJS_RUN: String = "code_javascript_run"

        const val HTTP_FETCH: String = "http_fetch"

        private val NETWORK_READ_TOOLS = setOf(HTTP_FETCH, "web_fetch")

        private const val SCOPE_PREFIX = "scope:"

        private const val FILES_MOVE: String = "files_move"

        private val FILE_READ_TOOLS: Set<String> =
            setOf("read", "view_image", "files_stat", "glob", "grep")

        private val FILE_MUTATION_TOOLS: Set<String> =
            setOf(
                "write",
                "edit",
                "files_copy",
                "files_move",
                "files_delete",
                "files_mkdir",
                "files_extract",
                "files_archive",
            )

        private val SOURCE_KEYS: Set<String> = setOf("source")

        private val TARGET_KEYS: Set<String> = setOf("path", "destination")
    }
}

private fun undetermined(effect: OperationEffect) =
    CallEffectClassification(OperationFootprint(undeterminedEffects = setOf(effect)))

private fun fileReadEffect(inWorkspace: Boolean): OperationEffect =
    if (inWorkspace) OperationEffect.FILE_READ_WORKSPACE else OperationEffect.FILE_READ_EXTERNAL

private fun ToolDescriptor.isDeviceFileHandoff(): Boolean =
    origin == ToolOrigin.BuiltInOrigin && name.value in setOf(DeviceFileTools.SHARE, DeviceFileTools.OPEN)

private fun ToolDescriptor.isBrowserUpload(): Boolean {
    val owner = origin
    return name.value == "browser_upload" && owner is ToolOrigin.PluginOrigin &&
        owner.pluginId == "browser" && owner.runtimeId == "browser"
}

private fun ToolDescriptor.isBuiltInMetadata(): Boolean =
    origin == ToolOrigin.BuiltInOrigin && operationClass == ToolOperationClass.METADATA
