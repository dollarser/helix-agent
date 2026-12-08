package com.hilex.app.proot

import com.hilex.core.policy.SessionPermissionConfig
import com.hilex.core.storage.HelixStorage
import com.hilex.core.storage.entity.ProotJobEntity
import com.hilex.core.storage.entity.ToolCallEntity
import com.hilex.runtime.proot.ipc.DetachedJobBinding
import com.hilex.runtime.proot.ipc.ProotJobSpec
import com.hilex.tools.framework.BashBackgroundPermission
import com.hilex.tools.framework.ExecutionOwnership
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * Write-ahead identity only; never authorization or proof that submission succeeded.
 *
 * HXA-209 C5 (ADR section 4 + section 5): the prepared-job row BINDS the background work to
 * its session and to the authorization configuration that covered its approval — the
 * session id, the mode and the rule-set [SessionPermissionConfig.configVersion]. The row is
 * written just before `ProotJobClient.submit`, so it exists for exactly the jobs that are
 * or become real; the recheck refusal happens BEFORE it and writes nothing.
 */
internal class ProotJobBindingStore(
    private val storage: HelixStorage,
    /**
     * The live session-config read for the current binding row. The default (no config) is for
     * the RECOVERY PATHS, which only call [resolve] and never [record]; the single writer
     * (the tool module) passes the live seam so every prepared-job row carries the
     * authorization version.
     */
    private val configFor: (sessionId: String) -> SessionPermissionConfig? = { null },
    private val bootCount: () -> Int? = { null },
) {
    fun record(
        call: LinuxRunTool.ParsedLinuxCall,
        spec: ProotJobSpec,
    ) = recordPrepared(call, spec, detached = false)

    fun recordDetached(
        call: LinuxRunTool.ParsedLinuxCall,
        spec: ProotJobSpec,
    ) = recordPrepared(call, spec, detached = true)

    private fun recordPrepared(
        call: LinuxRunTool.ParsedLinuxCall,
        spec: ProotJobSpec,
        detached: Boolean,
    ) {
        val turn = storage.turns.resolve(requireNotNull(call.turnId))
        check(call.sessionId == turn.sessionId) { "job session does not match its turn" }
        val stored = requireNotNull(storage.toolCalls.byTurnAndCallId(turn.id, call.toolCallId))
        check(stored.state == "RUNNING")
        check(stored.name == call.originalToolName && stored.isDetachedBash() == detached) { "Job launch mode changed" }
        val payload =
            jobPreparedPayload(stored.callId, turn.id, turn.sessionId, spec, configFor(turn.sessionId), detached)
                .let { prepared ->
                    JsonObject(
                        prepared +
                            buildJsonObject {
                                put("bootCount", bootCount())
                                put("workspaceReference", call.workspaceReference)
                                put("workspacePath", spec.workspacePath)
                                put("workspaceWitness", spec.workspaceWitness)
                                put(
                                    "artifactPaths",
                                    kotlinx.serialization.json.JsonArray(
                                        call.artifactPaths.map { kotlinx.serialization.json.JsonPrimitive(it) },
                                    ),
                                )
                            },
                    )
                }
        storage.runtimeJobs.prepare(ProotJobEntity(call.toolCallId, turn.id, payload.toString()))
    }

    fun resolve(toolCallId: String): JsonObject {
        val row = requireNotNull(storage.runtimeJobs.proot(toolCallId))
        val payload = Json.parseToJsonElement(row.binding) as JsonObject
        check(payload.getValue("turnId").jsonPrimitive.content == row.turnId)
        requireVersion(payload)
        check(payload.getValue("toolCallId").jsonPrimitive.content == toolCallId)
        return payload
    }

    /** Resolve only by an original call ID and the trusted current session, never model-supplied job fields. */
    fun resolveDetached(
        sessionId: String,
        toolCallId: String,
    ): DetachedJobBinding {
        val binding = detachedBinding(resolve(toolCallId), sessionId, toolCallId)
        val turn = storage.turns.resolve(binding.turnId)
        check(turn.sessionId == sessionId) { "job turn belongs to another session" }
        check(
            storage.toolCalls.byTurnAndCallId(turn.id, toolCallId)?.isDetachedBash() == true,
        ) { "original job call missing" }
        return binding
    }

    /** Read-only control admission; storage failures remain exceptions, not proven no-effect results. */
    @Suppress("ThrowsCount") // Each missing identity fact rejects before Runtime or control admission.
    fun resolveDetachedForAdmission(
        sessionId: String,
        toolCallId: String,
    ): DetachedJobBinding {
        val event =
            storage.runtimeJobs.proot(toolCallId)
                ?: throw ExecutionOwnership.ControlBindingRejected()
        val binding = controlBinding(event.binding, sessionId, toolCallId)
        if (event.turnId != binding.turnId) throw ExecutionOwnership.ControlBindingRejected()
        val turn = storage.turns.find(binding.turnId) ?: throw ExecutionOwnership.ControlBindingRejected()
        if (turn.sessionId != sessionId ||
            storage.toolCalls.byTurnAndCallId(turn.id, toolCallId)?.isDetachedBash() != true
        ) {
            throw ExecutionOwnership.ControlBindingRejected()
        }
        return binding
    }

    /** Only the current binding shape is accepted; execution mode is not a format version. */
    private fun requireVersion(payload: JsonObject) {
        val version = payload.getValue("version").jsonPrimitive.content
        check(version == PAYLOAD_VERSION.toString()) { "unsupported proot job payload version: $version" }
    }

    companion object {
        const val PAYLOAD_VERSION = 1

        /** Parsing only: no Runtime, database mutation, import or settlement can have started here. */
        internal fun controlBinding(
            payload: String,
            sessionId: String,
            toolCallId: String,
        ): DetachedJobBinding =
            try {
                detachedBinding(Json.parseToJsonElement(payload) as JsonObject, sessionId, toolCallId)
            } catch (_: IllegalArgumentException) {
                throw ExecutionOwnership.ControlBindingRejected()
            } catch (_: IllegalStateException) {
                throw ExecutionOwnership.ControlBindingRejected()
            } catch (_: ClassCastException) {
                throw ExecutionOwnership.ControlBindingRejected()
            } catch (_: NoSuchElementException) {
                throw ExecutionOwnership.ControlBindingRejected()
            }

        internal fun detachedBinding(
            payload: JsonObject,
            sessionId: String,
            toolCallId: String,
        ): DetachedJobBinding {
            check(
                payload.getValue("version").jsonPrimitive.content == PAYLOAD_VERSION.toString(),
            ) { "not a detached job binding" }
            check(payload.getValue("executionMode").jsonPrimitive.content == "DETACHED")
            check(payload.getValue("sessionId").jsonPrimitive.content == sessionId) { "job belongs to another session" }
            check(payload.getValue("toolCallId").jsonPrimitive.content == toolCallId) { "original call does not match" }
            return DetachedJobBinding(
                sessionId,
                payload.getValue("turnId").jsonPrimitive.content,
                toolCallId,
                payload.getValue("jobId").jsonPrimitive.content,
                payload.getValue("executionId").jsonPrimitive.content,
                payload.getValue("inputManifestSha256").jsonPrimitive.content,
            )
        }

        /**
         * The redacted payload of one prepared background job (version [PAYLOAD_VERSION]):
         * the job identity, the session/task it belongs to (ADR section 4: background work
         * must belong to the session + task) and the authorization configuration version
         * that covered its approval (section 5). Primitives only — no command, environment
         * or path. Stateless on purpose: host-testable without a storage instance.
         */
        internal fun jobPreparedPayload(
            toolCallId: String,
            turnId: String,
            sessionId: String,
            spec: ProotJobSpec,
            config: SessionPermissionConfig?,
            detached: Boolean = false,
        ): JsonObject =
            buildJsonObject {
                put("version", PAYLOAD_VERSION)
                if (detached) put("executionMode", "DETACHED")
                put("toolCallId", toolCallId)
                put("turnId", turnId)
                put("sessionId", sessionId)
                // Absent session config (unwired seam / missing row): present-but-null keys,
                // the shape stays stable.
                put("mode", config?.mode?.name)
                put("configVersion", config?.configVersion)
                put("jobId", spec.jobId)
                put("executionId", spec.executionId)
                put("inputManifestSha256", spec.inputManifestSha256)
            }
    }
}

internal fun ToolCallEntity.isDetachedBash(): Boolean =
    name == LinuxRunTool.NAME && BashBackgroundPermission.requested(Json.parseToJsonElement(argsJson).jsonObject)
