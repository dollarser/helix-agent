package com.hilex.app.proot

import android.content.Context
import com.hilex.app.APP_SCOPE_ID
import com.hilex.app.approval.SessionPermissionService
import com.hilex.app.tool.SessionToolEffectClassifier
import com.hilex.core.model.SystemClock
import com.hilex.core.storage.HelixStorage
import com.hilex.feature.conversation.application.ChatService
import com.hilex.runtime.proot.client.DetachedJobClient
import com.hilex.tools.framework.BashBackgroundPermission
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ExecutionOwnership
import com.hilex.tools.framework.JobObservationService
import com.hilex.tools.framework.ToolExecutor
import com.hilex.tools.framework.ToolExecutorResult
import com.hilex.tools.framework.ToolRegistry
import java.io.File

/** Cold wiring only. Runtime and Goal calls happen inside an authorized executor, never during registration. */
internal object DetachedJobRegistration {
    @Suppress("LongParameterList") // One composition boundary reuses the existing app-owned services.
    fun register(
        context: Context,
        storage: HelixStorage,
        registry: ToolRegistry,
        ownership: ExecutionOwnership,
        chat: () -> ChatService,
        gate: () -> LinuxRuntimeGate,
        secrets: () -> Set<String>,
        prepareWorkspace: (LinuxRunTool.ParsedLinuxCall) -> LinuxRunTool.ParsedResult,
        foreground: ToolExecutor,
        bridgeDecorator: (ToolExecutor) -> ToolExecutor = { it },
    ): DetachedJobUserActions {
        val workspaceFor: (String) -> String? = { session ->
            storage.sessions
                .list()
                .firstOrNull { it.id == session }
                ?.let { it.directoryRef ?: APP_SCOPE_ID }
        }
        val permissions =
            SessionPermissionService(storage.sessionPermissionConfigs, storage.toolAvailability, workspaceFor)
        val bindings = ProotJobBindingStore(storage, permissions::configFor) { DetachedJobBootProof.current(context) }
        val recheck =
            LinuxSessionPermissionRecheck(
                permissions,
                permissions,
                SessionToolEffectClassifier(workspaceFor),
                LinuxRunTool.descriptor(),
                { call -> samePreparedWorkspace(call, prepareWorkspace) },
            )
        val launcher = launcher(context, ownership, chat, gate, secrets, bindings, recheck)
        val collection =
            DetachedJobCollection(context, storage, ownership) { binding, record ->
                chat().settleDetachedJobBudget(
                    binding.sessionId,
                    binding.turnId,
                    binding.executionId,
                    record?.terminalElapsedMs,
                )
            }
        val control = DetachedJobControl.create(context, storage, ownership)
        val observations = JobObservationService(LinuxJobObservationPort.create(context, storage), SystemClock())
        val executors =
            listOf(
                LinuxRunTool.descriptor() to
                    startWithWait(
                        observations,
                        collection,
                        ownership,
                        bridgeDecorator(bashExecutor(foreground, start(launcher, prepareWorkspace))),
                    ),
                DetachedJobTools.control(false) to observations.statusExecutor(),
                DetachedJobTools.await() to observations.awaitExecutor(),
                DetachedJobTools.control(true) to control.executor(),
                DetachedJobTools.collect() to collection.executor(),
            )
        for ((descriptor, executor) in executors) {
            registry.register(descriptor, executor)
        }
        return DetachedJobUserActions(
            storage,
            ownership,
            mapOf(
                BackgroundJobAction.CANCEL to control.executor(),
                BackgroundJobAction.COLLECT to collection.executor(),
            ),
            observations,
        )
    }

    internal fun bashExecutor(
        foreground: ToolExecutor,
        detached: ToolExecutor,
    ): ToolExecutor =
        object : ToolExecutor {
            override fun execute(call: ExecutableToolCall): ToolExecutorResult =
                if (call.cancel.isCancelled()) {
                    ToolExecutorResult.Cancelled
                } else if (BashBackgroundPermission.requested(call.args)) {
                    detached.execute(call)
                } else {
                    foreground.execute(call)
                }
        }

    private fun startWithWait(
        observations: JobObservationService,
        collection: DetachedJobCollection,
        ownership: ExecutionOwnership,
        launch: ToolExecutor,
    ): ToolExecutor {
        val clock = SystemClock()
        val controlled =
            object : ToolExecutor {
                override fun execute(call: ExecutableToolCall): ToolExecutorResult =
                    ownership.executeControlWithinDeadline(collection.executor(), call, clock)
            }
        return observations.launchWaitExecutor(
            launch,
            DetachedJobWait::millis,
            { call, launched, observed -> DetachedJobWait.finish(controlled, call, launched, observed) },
            usesCompletion = BashBackgroundPermission::requested,
        )
    }

    @Suppress("LongParameterList") // Shares the same composition inputs without a second service container.
    private fun launcher(
        context: Context,
        ownership: ExecutionOwnership,
        chat: () -> ChatService,
        gate: () -> LinuxRuntimeGate,
        secrets: () -> Set<String>,
        bindings: ProotJobBindingStore,
        recheck: LinuxSessionPermissionRecheck,
    ): DetachedJobLaunch =
        DetachedJobLaunch(
            DetachedJobClient(context),
            gate,
            File(context.filesDir, "proot-jobs"),
            ownership,
            secrets,
            recheck::check,
            prepare = { call, spec ->
                bindings.recordDetached(call, spec)
                chat().prepareDetachedJobBudget(
                    requireNotNull(call.sessionId),
                    requireNotNull(call.turnId),
                    spec.executionId,
                    spec.deadlineMs,
                )
            },
            reject = { call, spec ->
                chat().rejectDetachedJobBudget(
                    requireNotNull(call.sessionId),
                    requireNotNull(call.turnId),
                    spec.executionId,
                )
            },
        )

    private fun start(
        launcher: DetachedJobLaunch,
        prepareWorkspace: (LinuxRunTool.ParsedLinuxCall) -> LinuxRunTool.ParsedResult,
    ): ToolExecutor =
        object : ToolExecutor {
            override fun execute(call: ExecutableToolCall): ToolExecutorResult =
                when (val parsed = DetachedJobTools.parsed(call)) {
                    is LinuxRunTool.ParsedResult.ParseFailure -> {
                        LinuxRunTool.failed(parsed.detail)
                    }

                    is LinuxRunTool.ParsedResult.Ok -> {
                        when (val prepared = prepareWorkspace(parsed.call)) {
                            is LinuxRunTool.ParsedResult.ParseFailure -> {
                                LinuxRunTool.failed(prepared.detail, "WORKSPACE_UNAVAILABLE")
                            }

                            is LinuxRunTool.ParsedResult.Ok -> {
                                launcher.execute(prepared.call) { call.cancel.isCancelled() }
                            }
                        }
                    }
                }
        }
}
