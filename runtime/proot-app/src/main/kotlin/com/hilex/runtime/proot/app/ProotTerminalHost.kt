package com.hilex.runtime.proot.app

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import com.hilex.runtime.proot.core.PtySessionOrigin
import com.hilex.runtime.proot.core.PtySessionRecord
import com.hilex.runtime.proot.core.PtySessionStore
import com.hilex.runtime.proot.core.RuntimeInstallationState
import com.hilex.runtime.proot.core.RuntimePreparationRequired
import com.hilex.runtime.proot.ipc.PtySessionKey
import com.hilex.runtime.proot.ipc.PtySessionProtocol
import com.hilex.runtime.proot.ipc.PtySessionReply
import com.hilex.runtime.proot.ipc.TerminalWorkspaceUnavailable
import java.io.File
import java.util.UUID

/** Bounded live manual executions; retained history is not physical capacity. */
internal class ProotTerminalHost(
    private val context: Context,
) {
    private val generation = UUID.randomUUID().toString()
    private val store = PtySessionStore(File(context.filesDir, "terminal-sessions"))
    private val runner = ProotJobRunner.get(context)
    private val sessions = mutableMapOf<String, ProotPtySession>()
    private val attachedSessions = mutableSetOf<String>()
    private val sessionActivity = mutableMapOf<String, Long>()

    @Synchronized
    // Pre-launch refusals differ from an uncertain submitted execution.
    @Suppress("ReturnCount", "TooGenericExceptionCaught")
    fun start(
        key: PtySessionKey,
        workspace: String,
        leaseMs: Long,
        foreground: () -> Boolean,
    ): PtySessionReply {
        require(leaseMs in 1000..PtySessionProtocol.MAX_LEASE_MS)
        val existing = store.read(key.sessionId)
        if (existing != null) {
            require(key.matches(existing) && existing.origin.workspace == workspace)
            return PtySessionReply(query(key), outcome = "DUPLICATE")
        }
        sessions.values.filter { it.workerFinished && it.record.stopProof != null }.forEach {
            runner.releaseManualTerminal(it.record.origin.sessionId)
        }
        when (runner.reserveTerminal(key.sessionId)) {
            ProotJobRunner.TerminalAdmission.FULL -> return PtySessionReply(null, outcome = "CAPACITY_EXHAUSTED")
            ProotJobRunner.TerminalAdmission.MAINTENANCE -> return PtySessionReply(null, outcome = "ENVIRONMENT_BUSY")
            ProotJobRunner.TerminalAdmission.RESERVED -> Unit
        }
        val prepared = prepareLaunch(context, workspace, key.sessionId)
        val launch =
            prepared.launch ?: run {
                runner.releaseManualTerminal(key.sessionId)
                return PtySessionReply(null, outcome = prepared.refusal)
            }
        val now = SystemClock.elapsedRealtime()
        val initial =
            PtySessionRecord(
                PtySessionOrigin(
                    key.sessionId,
                    key.generation,
                    key.executionId,
                    launch.workspace.path,
                    generation,
                    bootCount(context),
                    System.currentTimeMillis(),
                    now,
                    Math.addExact(now, leaseMs),
                ),
            )
        val session =
            try {
                ProotPtySession(initial, store, launch::spawn)
            } catch (failure: Exception) {
                runner.releaseManualTerminal(key.sessionId)
                throw failure
            }
        sessions[key.sessionId] = session
        sessionActivity[key.sessionId] = now
        val promoted = tryForeground(foreground)
        session.start(allowLaunch = promoted)
        return PtySessionReply(session.record)
    }

    @Synchronized
    fun query(key: PtySessionKey): PtySessionRecord? {
        val live = sessions[key.sessionId]?.takeIf { key.matches(it.record) }
        if (live != null) return live.record
        return store.read(key.sessionId)?.let { old ->
            require(key.matches(old))
            var next = old.runtimeLost()
            val boot = bootCount(context)
            val originalBoot = next.origin.bootCount
            val rebooted = originalBoot != null && boot != null && boot > originalBoot
            if (next.stopProof == null && rebooted) {
                next = next.afterReboot(boot)
            }
            if (next.stopProof == null) {
                packageReplacement(context, boot)?.takeIf { it.provesExit(next.origin) }?.let {
                    next = next.afterPackageReplacement(it)
                }
            }
            if (next != old) check(store.compareAndSet(old, next))
            next
        }
    }

    @Synchronized
    fun live(key: PtySessionKey): ProotPtySession =
        checkNotNull(sessions[key.sessionId]?.takeIf { key.matches(it.record) })

    @Synchronized
    fun activity(
        sessionId: String? = null,
        attached: Boolean? = null,
    ) {
        val now = SystemClock.elapsedRealtime()
        if (sessionId != null) {
            sessionActivity[sessionId] = now
            if (attached != null) {
                if (attached) attachedSessions.add(sessionId) else attachedSessions.remove(sessionId)
            }
        }
    }

    @Synchronized
    fun stop(key: PtySessionKey): PtySessionRecord? {
        sessions[key.sessionId]?.takeIf { key.matches(it.record) }?.stop(PtySessionRecord.StopReason.USER)
        return query(key)
    }

    @Synchronized
    fun acknowledge(key: PtySessionKey): PtySessionRecord {
        val record = checkNotNull(query(key))
        check(record.stopProof != null)
        val live = sessions[key.sessionId]?.takeIf { it.record.origin == record.origin }
        check(live == null || live.workerFinished) { "Terminal physical cleanup is still running" }
        val acknowledged = record.acknowledge()
        if (record != acknowledged) check(store.compareAndSet(record, acknowledged))
        if (sessions[key.sessionId]?.record?.origin == record.origin) {
            sessions.remove(key.sessionId)
            attachedSessions.remove(key.sessionId)
            sessionActivity.remove(key.sessionId)
        }
        runner.releaseManualTerminal(key.sessionId)
        // Retain the acknowledgement so a lost reply cannot turn an idempotent ACK into NOT_FOUND.
        return acknowledged
    }

    @Synchronized
    fun reclaim(key: PtySessionKey) {
        check(key.sessionId !in attachedSessions) { "Terminal view is still attached" }
        check(sessions[key.sessionId]?.workerFinished != false) { "Terminal cleanup is still running" }
        val record = store.read(key.sessionId) ?: return
        require(key.matches(record) && record.reconciled && record.stopProof != null)
        com.hilex.runtime.proot.core.PtyStateFiles.removeTemporary(
            ProotRuntimeInstaller.runtimeRoot(context),
            key.sessionId,
        )
        check(store.removeReconciled(record)) { "Terminal record changed" }
    }

    @Synchronized
    fun tick(): Boolean {
        if (sessions.isEmpty()) return false
        var anyActive = false
        val now = SystemClock.elapsedRealtime()
        for ((id, session) in sessions.toList()) {
            when {
                session.record.stopProof != null && session.workerFinished -> {
                    val origin = session.record.origin
                    runner.releaseManualTerminal(origin.sessionId)
                }

                session.record.phase == PtySessionRecord.Phase.UNKNOWN -> {
                    // An uncertain outcome can still have a worker cleaning up physical execution.
                    if (!session.workerFinished) anyActive = true
                }

                else -> {
                    // A stop request is not an exit receipt. Keep the foreground owner through cleanup.
                    anyActive = true
                    val lastAct = sessionActivity[id] ?: session.record.origin.startedAtElapsedMs
                    if (now >= session.record.origin.deadlineElapsedMs) {
                        session.stop(PtySessionRecord.StopReason.LEASE_EXPIRED)
                    } else if (!attachedSessions.contains(id) && now - lastAct >= PtySessionProtocol.IDLE_MS) {
                        session.stop(PtySessionRecord.StopReason.IDLE)
                    }
                }
            }
        }
        return anyActive
    }

    @Synchronized
    fun destroy() {
        sessions.values.forEach { it.stop(PtySessionRecord.StopReason.USER) }
    }
}

private data class TerminalPreparation(
    val launch: ProotTerminalLaunch? = null,
    val refusal: String = "ENVIRONMENT_PREPARATION_FAILED",
)

@Suppress("TooGenericExceptionCaught") // Map pre-submit failures; the original exception stays in internal logs.
private fun prepareLaunch(
    context: Context,
    workspace: String,
    sessionId: String,
): TerminalPreparation =
    try {
        TerminalPreparation(ProotTerminalLaunch(context, workspace, sessionId))
    } catch (failure: TerminalWorkspaceUnavailable) {
        android.util.Log.w("ManualPty", "Terminal workspace unavailable", failure)
        TerminalPreparation(refusal = TerminalWorkspaceUnavailable.OUTCOME)
    } catch (failure: RuntimePreparationRequired) {
        android.util.Log.w("ManualPty", "Manual terminal preparation failed", failure)
        TerminalPreparation(
            refusal =
                when (failure.state) {
                    RuntimeInstallationState.UPDATE_REQUIRED -> "ENVIRONMENT_UPDATE_REQUIRED"
                    RuntimeInstallationState.DAMAGED -> "ENVIRONMENT_DAMAGED"
                    RuntimeInstallationState.RECOVERY_AVAILABLE -> "ENVIRONMENT_RECOVERY_AVAILABLE"
                    RuntimeInstallationState.RESET_REQUIRED -> "ENVIRONMENT_RESET_REQUIRED"
                    else -> "ENVIRONMENT_PREPARATION_FAILED"
                },
        )
    } catch (failure: Exception) {
        android.util.Log.w("ManualPty", "Manual terminal preparation failed", failure)
        TerminalPreparation()
    }

@Suppress("TooGenericExceptionCaught")
private fun tryForeground(foreground: () -> Boolean): Boolean =
    try {
        foreground()
    } catch (failure: Exception) {
        android.util.Log.w("ManualPty", "Manual terminal promotion failed", failure)
        false
    }

private fun bootCount(context: Context): Int? =
    Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1).takeIf {
        it >= 0
    }
