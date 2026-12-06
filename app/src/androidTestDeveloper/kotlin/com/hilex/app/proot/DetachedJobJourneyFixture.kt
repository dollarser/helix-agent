package com.hilex.app.proot

import com.hilex.app.HelixApplication
import com.hilex.core.model.AgentMode
import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.OperationEffect
import com.hilex.core.model.OperationRule
import com.hilex.core.model.SafetyProfile
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.model.ToolDispatchOutcome
import com.hilex.core.model.ToolName
import com.hilex.core.model.ToolVersion
import com.hilex.core.policy.DataOrigin
import com.hilex.core.policy.SessionPermissionConfig
import com.hilex.runtime.proot.client.DetachedJobClient
import com.hilex.runtime.proot.ipc.ProotJobRecord
import com.hilex.runtime.proot.ipc.ProotRuntimeAvailability
import com.hilex.tools.framework.ToolDispatchRequest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.UUID
import java.util.concurrent.TimeUnit

/** Real production Dispatcher/Runtime; only the producing model request is a fixture. */
internal class DetachedJobJourneyFixture(
    private val app: HelixApplication,
) : AutoCloseable {
    val container = app.appContainer
    val storage = container.storage
    val id = UUID.randomUUID().toString()
    val output get() =
        storage.workspaces
            .managedDirectory(
                requireNotNull(storage.workspaces.binding(id)).workspaceId,
            ).resolve("result.txt")
            .toFile()
    val job = BackgroundJobUi(id, id, id, "Tasks Job $id", CommandDetailState.SUBMITTED, true)
    private val profile = container.profileStore.profile

    fun start(
        script: String,
        prepareArguments: (JsonObject) -> JsonObject = { it },
    ) {
        check(container.profileStore.profile == com.hilex.core.model.SafetyProfile.ADVANCED)
        if (ProotToolModule.verifyNow() !is ProotRuntimeAvailability.Verified) {
            ensureInstalledRuntime(app)
            check(ProotToolModule.verifyNow() is ProotRuntimeAvailability.Verified)
        }
        storage.sessions.create(id, job.title, null, null, System.currentTimeMillis())
        permission(SessionPermissionMode.FULL_ACCESS)
        storage.turns.start(id, id, System.currentTimeMillis())
        val args =
            prepareArguments(
                buildJsonObject {
                    put("script", script)
                    put("workspace", "scope:${requireNotNull(storage.workspaces.binding(id)).workspaceId}:")
                    put(
                        "artifacts",
                        kotlinx.serialization.json.JsonArray(
                            listOf(kotlinx.serialization.json.JsonPrimitive("result.txt")),
                        ),
                    )
                    put("run_in_background", true)
                    put("leaseSeconds", 60)
                },
            )
        val outcome = dispatch(id, id, id, LinuxRunTool.NAME, args)
        check(outcome is ToolDispatchOutcome.Succeeded) { "START failed: $outcome" }
    }

    fun dispatch(
        sessionId: String,
        turnId: String,
        callId: String,
        name: String,
        args: JsonObject,
    ): ToolDispatchOutcome {
        storage.toolCalls.append(callId, turnId, callId, name, "1", args.toString(), "RUNNING")
        val request =
            ToolDispatchRequest(
                toolCallId = callId,
                turnId = turnId,
                sessionId = sessionId,
                toolName = ToolName(name),
                toolVersion = ToolVersion(1),
                args = args,
                mode = AgentMode.ACT,
                profile = SafetyProfile.ADVANCED,
                executionTarget = ExecutionTargetType.LOCAL_PROOT,
                dataOrigin = DataOrigin.WORKSPACE,
                scope = null,
                uiToken = "chat:$sessionId",
            )
        return container.toolPipeline.dispatcher
            .dispatchCompletion(request)
            .get(30, TimeUnit.SECONDS)
    }

    fun permission(
        mode: SessionPermissionMode,
        sessionId: String = id,
    ) {
        storage.sessionPermissionConfigs.setForSession(
            sessionId,
            SessionPermissionConfig.of(mode),
            System.currentTimeMillis(),
        )
    }

    fun denyOutput() {
        storage.sessionPermissionConfigs.setForSession(
            id,
            // Artifact registration rechecks read access to the producing workspace.
            SessionPermissionConfig.custom(mapOf(OperationEffect.FILE_READ_WORKSPACE to OperationRule.DENY)),
            System.currentTimeMillis(),
        )
    }

    fun awaitTerminal(): ProotJobRecord {
        val binding = ProotJobBindingStore(storage).resolveDetached(id, id)
        val client = DetachedJobClient(app)
        val until = android.os.SystemClock.elapsedRealtime() + 30_000
        while (android.os.SystemClock.elapsedRealtime() < until) {
            val record = client.query(binding).record
            if (record?.state?.isTerminal == true) return record
            Thread.sleep(100)
        }
        error("Original Job did not terminate")
    }

    override fun close() {
        if (storage.sessions.find(id) == null) {
            return
        }
        try {
            if (storage.runtimeJobs.prootForSession(id).isEmpty()) return
            val binding = ProotJobBindingStore(storage).resolveDetached(id, id)
            DetachedJobClient(app).cancel(binding)
            awaitTerminal()
            permission(SessionPermissionMode.FULL_ACCESS)
            check(
                ProotToolModule.performBackgroundJobAction(job, BackgroundJobAction.COLLECT) { false } ==
                    BackgroundJobActionOutcome.SETTLED,
            )
        } finally {
            output.delete()
            storage.sessions.archive(id, System.currentTimeMillis())
        }
    }
}
