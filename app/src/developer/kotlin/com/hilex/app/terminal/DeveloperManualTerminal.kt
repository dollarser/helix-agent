package com.hilex.app.terminal

import android.content.Context
import android.provider.Settings
import com.hilex.app.internal.PrefsLineStore
import com.hilex.app.profile.SafetyProfileStore
import com.hilex.app.proot.ExecutionOwnershipStore
import com.hilex.core.model.SafetyProfile
import com.hilex.runtime.proot.client.PtySessionClient
import com.hilex.runtime.proot.core.RuntimeExecutionCapacity
import com.hilex.runtime.proot.ipc.PtySessionKey
import com.hilex.runtime.proot.ipc.PtySessionReply
import com.hilex.runtime.proot.ipc.TerminalWorkspaceUnavailable
import com.hilex.tools.framework.ExecutionOwnership
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import com.hilex.runtime.proot.ipc.PtySessionProtocol as Wire

/** Shares the exact host admission instance used by tools. Construction performs no IPC. */
@Suppress("TooManyFunctions") // Manual operations plus exact-identity settlement share this admission mutex.
internal class DeveloperManualTerminal(
    private val context: Context,
    private val ownership: ExecutionOwnership,
    private val profile: SafetyProfileStore,
    private val allowedRoots: () -> List<File>,
) : ManualTerminal {
    private fun launchDirectory(directory: String?): File =
        TerminalWorkspaceUnavailable.resolve {
            val target = directory?.let(::File) ?: File(context.filesDir.canonicalFile, "workspaces/app/terminal")
            require(target.isAbsolute && target.canonicalPath == (directory ?: target.path))
            require(allowedRoots().any { target.toPath().startsWith(it.toPath()) })
            if (directory == null && !target.isDirectory) check(target.mkdirs() || target.isDirectory)
            target
        }

    override val maxSessions: Int
        get() = Runtime.getRuntime().availableProcessors().coerceIn(1, RuntimeExecutionCapacity.MAX_TERMINALS)

    private val windows = TerminalWindowSlots(PrefsLineStore(context, "manual-terminal-windows", synchronous = true))
    private val identities = File(context.filesDir, "execution-admission/terminals")
    private val bindings =
        ManualTerminalBindings(
            stores = {
                ExecutionOwnershipStore.requireAdmissionDirectory(identities)
                if (!identities.exists()) {
                    emptyList()
                } else {
                    checkNotNull(identities.listFiles()) { "Terminal identities unavailable" }
                        .filter { it.name.endsWith(".owner") }
                        .sortedByDescending { it.lastModified() }
                        .map(::ExecutionOwnershipStore)
                }
            },
            allocate = { ExecutionOwnershipStore(File(identities, "${UUID.randomUUID()}.owner")) },
        )
    private val mutex = Mutex()
    private var startupOutput: PtySessionReply? = null
    private val reclamation =
        TerminalReclamation(
            PrefsLineStore(context, "manual-terminal-reclamation", synchronous = true),
            identities,
        )
    private val bootRecovery =
        TerminalBootRecovery(PrefsLineStore(context, "terminal-boot-recovery", synchronous = true))

    override suspend fun hasSession(): Boolean =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                bindings.owners().isNotEmpty()
            }
        }

    override suspend fun sessions(): List<ManualTerminal.State> =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                PtySessionClient(context).use { client ->
                    client.connect()
                    val observed = mutableMapOf<ExecutionOwnership.Owner, PtySessionReply>()
                    reclaimWith(client, observed)
                    presentWindows(client, observed = observed)
                }
            }
        }

    @Suppress("TooGenericExceptionCaught") // Only the optional window refresh is caught after verified START.
    override suspend fun start(
        directory: String?,
        leaseMs: Long,
    ): ManualTerminal.State =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                check(profile.profile == SafetyProfile.ADVANCED) { "Manual terminal requires Pro" }
                require(leaseMs in 1000..Wire.MAX_LEASE_MS)
                val targetBinding = bindings.fresh()
                val workspace = launchDirectory(directory)
                val owner = ExecutionOwnership.Owner(UUID.randomUUID().toString(), UUID.randomUUID().toString())
                val key = ptyKey(owner)
                val reply =
                    kotlinx.coroutines.runInterruptible {
                        TerminalStartTransaction(ownership, targetBinding).launch(
                            "manual-${key.sessionId}",
                            owner,
                            submit = { submitting -> launchSession(context, key, workspace, leaseMs, submitting) },
                            refused = { it.outcome in Wire.START_REFUSALS },
                            refusalDetail = {
                                if (it.outcome == "CAPACITY_EXHAUSTED") "CAPACITY_FULL" else it.outcome
                            },
                        )
                    }
                val started = terminalState(reply)
                startupOutput = reply.takeIf { it.page != null }
                // START already returned a verified shell. Failure to refresh tab labels cannot undo it.
                try {
                    PtySessionClient(context).use { client ->
                        client.connect()
                        presentWindows(client, owner, started).firstOrNull { it.sessionId == started.sessionId }
                            ?: started
                    }
                } catch (cancel: java.util.concurrent.CancellationException) {
                    throw cancel
                } catch (failure: Exception) {
                    android.util.Log.w("HelixTerminal", "Created terminal; window list refresh deferred", failure)
                    started
                }
            }
        }

    @Suppress("TooGenericExceptionCaught") // Window discovery is read-only; direct controls still report their errors.
    private fun presentWindows(
        client: PtySessionClient,
        startedOwner: ExecutionOwnership.Owner? = null,
        started: ManualTerminal.State? = null,
        observed: Map<ExecutionOwnership.Owner, PtySessionReply> = emptyMap(),
    ): List<ManualTerminal.State> {
        val states =
            bindings.owners(requireComplete = false).mapNotNull { (_, owner) ->
                if (owner == startedOwner) return@mapNotNull started
                try {
                    recoverState(observed[owner] ?: client.request(ptyKey(owner), Wire.QUERY), owner)
                } catch (cancel: java.util.concurrent.CancellationException) {
                    throw cancel
                } catch (failure: Exception) {
                    android.util.Log.w("HelixTerminal", "Window status unavailable", failure)
                    null
                }
            }
        return windows.present(states)
    }

    override suspend fun reclaim() =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                PtySessionClient(context).use { client ->
                    client.connect()
                    reclaimWith(client)
                }
            }
        }

    @Suppress("TooGenericExceptionCaught") // Cleanup is retryable and cannot block opening a fresh window.
    private fun reclaimWith(
        client: PtySessionClient,
        observed: MutableMap<ExecutionOwnership.Owner, PtySessionReply>? = null,
    ) {
        try {
            ExecutionOwnershipStore.requireAdmissionDirectory(identities)
            identities
                .listFiles()
                .orEmpty()
                .map { it.name.removeSuffix(".reclaim") }
                .filter { it.endsWith(".owner") }
                .distinct()
                .forEach { name ->
                    try {
                        reclamation.discardEmpty(ExecutionOwnershipStore(File(identities, name)))
                    } catch (_: com.hilex.app.proot.ExecutionControlUnreadable) {
                        // Not a known-empty header. Leave this record untouched and reclaim other proven exits.
                        Unit
                    }
                }
            bindings.owners(requireComplete = false).forEach { (binding, owner) ->
                val response = client.request(ptyKey(owner), Wire.QUERY)
                val record = response.record
                if (record != null && record.stopProof == null) observed?.put(owner, response)
                val proven =
                    record?.stopProof != null ||
                        (response.outcome == "NOT_FOUND" && bootRecovery.observe(owner, currentBoot()))
                if (proven && binding is ExecutionOwnershipStore) reclamation.stage(binding, owner)
            }
            reclamation.retry(
                settle = { binding, owner -> settleBinding(client, binding, owner, reclaiming = true) },
                removeRuntime = { owner ->
                    check(client.request(ptyKey(owner), Wire.RECLAIM) { it.writeInt(1) }.outcome == "OK")
                    // Covers a lost Runtime removal reply or a reboot-proven missing journal.
                    com.hilex.runtime.proot.core.PtyStateFiles.removeTemporary(
                        File(context.filesDir, "runtime"),
                        owner.executionId,
                    )
                },
                failed = { android.util.Log.w("HelixTerminal", "Manual state cleanup pending", it) },
                completed = bootRecovery::forget,
            )
        } catch (cancel: java.util.concurrent.CancellationException) {
            throw cancel
        } catch (failure: Exception) {
            android.util.Log.w("HelixTerminal", "Manual state cleanup deferred", failure)
        }
    }

    override suspend fun query(sessionId: String?): ManualTerminal.State = operation(Wire.QUERY, sessionId)

    override fun withWorkspaceCleanup(
        workspace: File,
        cleanup: () -> Unit,
    ) = kotlinx.coroutines.runBlocking {
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val root = workspace.canonicalFile.toPath()
                val owners = bindings.owners().map { it.second }
                if (owners.isNotEmpty()) {
                    PtySessionClient(context).use { client ->
                        client.connect()
                        owners.forEach { owner ->
                            val record =
                                checkNotNull(client.request(ptyKey(owner), Wire.QUERY).record) {
                                    "Terminal workspace is unknown; workspace retained"
                                }
                            check(!File(record.origin.workspace).canonicalFile.toPath().startsWith(root)) {
                                "Terminal still retains this workspace"
                            }
                        }
                    }
                }
                cleanup()
            }
        }
    }

    override suspend fun stop(sessionId: String?): ManualTerminal.State = operation(Wire.STOP, sessionId)

    override suspend fun settle(sessionId: String?) {
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val (targetBinding, owner) = bindings.find(sessionId)
                PtySessionClient(context).use { client ->
                    client.connect()
                    settleBinding(client, targetBinding, owner)
                }
            }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    override suspend fun attach(sessionId: String?): ManualTerminal.Connection {
        var acquired: ManualTerminalConnection? = null
        try {
            return withContext(Dispatchers.IO) {
                mutex.withLock {
                    check(profile.profile == SafetyProfile.ADVANCED)
                    val (_, owner) = bindings.find(sessionId)
                    val key = ptyKey(owner)
                    val preview = startupOutput?.takeIf { it.record?.let(key::matches) == true }?.page
                    val conn =
                        ManualTerminalConnection(context, key, preview) {
                            profile.profile == SafetyProfile.ADVANCED
                        }.connect()
                    acquired = conn
                    if (sessionId == null) {
                        check(conn.isWriter) { "Writer is busy" }
                    }
                    if (preview != null) startupOutput = null
                    conn
                }
            }
        } catch (failure: Exception) {
            try {
                acquired?.detach()
            } catch (cleanup: Exception) {
                failure.addSuppressed(cleanup)
            }
            throw failure
        }
    }

    private suspend fun operation(
        code: Int,
        sessionId: String?,
    ): ManualTerminal.State =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val (_, owner) = bindings.find(sessionId)
                PtySessionClient(context).use { client ->
                    client.connect()
                    recoverState(client.request(ptyKey(owner), code), owner)
                }
            }
        }

    private fun currentBoot(): Int? =
        runCatching { Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1) }
            .getOrNull()
            ?.takeIf { it >= 0 }

    private fun recoverState(
        reply: PtySessionReply,
        owner: ExecutionOwnership.Owner,
    ): ManualTerminal.State {
        val state = terminalState(reply, owner).let { it.copy(displayNumber = windows.number(it.sessionId)) }
        return if (reply.record == null && bootRecovery.observe(owner, currentBoot())) {
            state.copy(stopReason = "DEVICE_REBOOT_JOURNAL_MISSING", canSettle = true)
        } else {
            state
        }
    }

    private fun settleBinding(
        client: PtySessionClient,
        binding: ExecutionOwnership.Store,
        owner: ExecutionOwnership.Owner,
        reclaiming: Boolean = false,
    ) {
        val reply = client.request(ptyKey(owner), Wire.QUERY)
        if (reply.record == null) {
            check(reply.outcome == "NOT_FOUND") { "Original terminal query failed" }
            bootRecovery.settle(owner, currentBoot(), ownership, binding)
            return
        }
        settleTerminalBinding(
            ownership,
            binding,
            owner,
            query = { client.request(ptyKey(owner), Wire.QUERY).record },
            acknowledge = {
                if (reclaiming) {
                    client.request(ptyKey(owner), Wire.RECLAIM) { it.writeInt(0) }.record
                } else {
                    client.request(ptyKey(owner), Wire.ACK).record
                }
            },
        )
    }
}

private fun ptyKey(owner: ExecutionOwnership.Owner): PtySessionKey =
    PtySessionKey(owner.executionId, owner.generation, owner.executionId)

internal fun terminalState(
    reply: com.hilex.runtime.proot.ipc.PtySessionReply,
    retainedOwner: ExecutionOwnership.Owner? = null,
): ManualTerminal.State {
    val record =
        reply.record ?: run {
            check(reply.outcome == "NOT_FOUND" && retainedOwner != null) { reply.outcome }
            // A submitted START can have no journal. Keep its exact identity visible, never silently free it.
            return ManualTerminal.State(retainedOwner.executionId, "UNKNOWN", ".", "START_UNCONFIRMED", null, false)
        }
    return ManualTerminal.State(
        record.origin.sessionId,
        record.phase.name,
        record.origin.workspace,
        record.stopReason?.name,
        record.exitStatus,
        record.stopProof != null,
    )
}

private fun launchSession(
    context: Context,
    key: PtySessionKey,
    workspace: File,
    leaseMs: Long,
    submitting: () -> Unit,
) = PtySessionClient(context).use { client ->
    client.connect()
    submitting()
    val reply =
        client.request(key, Wire.START) { data ->
            data.writeString(workspace.path)
            data.writeLong(leaseMs)
        }
    if (reply.record == null) {
        reply
    } else {
        awaitShellPrompt(
            key = key,
            read = { cursor -> client.request(key, Wire.READ) { it.writeString(cursor) } },
        )
    }
}
