package com.hilex.tools.framework

/**
 * Original execution identities and per-execution control, not a global file/result lock.
 * Retained jobs and terminals do not exclude unrelated work. Only the singleton native
 * JavaScript service keeps a physical lane until exit is proven. Capacity belongs to
 * bounded execution pools and the Runtime; authorization remains in the Dispatcher.
 */
@Suppress("TooManyFunctions") // Keep ownership admission and trusted control identity in one authority.
class ExecutionOwnership(
    private val store: Store,
    private val admissionAllowed: () -> Boolean = { true },
) {
    data class Owner(
        val executionId: String,
        val generation: String,
    ) {
        init {
            require(executionId.isNotBlank() && generation.isNotBlank())
        }
    }

    data class Inventory(
        val owners: Set<Owner>,
        val hasUnknownOwners: Boolean = false,
        val unknownMayBeRunning: Boolean = hasUnknownOwners,
    )

    /** Persist only execution identity. Runtime remains the owner of execution state. */
    interface Store {
        fun owners(): Set<Owner>

        fun inventory(): Inventory = Inventory(owners())

        /** A real singleton or replacement request may record a boot witness; pure reads never do. */
        fun admissionInventory(): Inventory = inventory()

        /** Atomic identity-set update. A thrown write may have committed: callers inspect before cleanup. */
        fun update(
            expected: Set<Owner>,
            replacement: Set<Owner>,
        ): Boolean

        /** Admission must also match the completeness observed before a singleton launch. */
        fun update(
            expected: Inventory,
            replacement: Set<Owner>,
        ): Boolean = update(expected.owners, replacement)

        /** Single-slot projection used by the two manual terminal bindings, never the global registry. */
        fun read(): Owner? = owners().also { check(it.size <= 1) { "Not a single execution binding" } }.singleOrNull()

        fun compareAndSet(
            expected: Owner?,
            replacement: Owner?,
        ): Boolean = update(setOfNotNull(expected), setOfNotNull(replacement))
    }

    private val lock = Any()
    private val active = mutableSetOf<String>()
    private val launching = mutableMapOf<String, Owner>()
    private val nativeActive = mutableSetOf<String>()
    private val reconciling = mutableSetOf<Owner>()

    /** Existing scheduler still decides parallelism between ordinary calls. */
    fun acquire(callId: String): Permit? =
        synchronized(lock) {
            require(callId.isNotBlank())
            if (!admissionAllowed()) return@synchronized null
            check(callId !in active) { "execution admission identity already active" }
            if (active.size >= MAX_ACTIVE_CALLS) return@synchronized null
            active += callId
            Permit(callId)
        }

    // Anonymous history cannot identify a native holder. The service claims its own instance before EXECUTE.
    private fun Inventory.hasNativeOwner(): Boolean = owners.any(::isNative)

    private fun acquireNative(callId: String): Permit? =
        synchronized(lock) {
            if (nativeActive.isNotEmpty() ||
                store.admissionInventory().hasNativeOwner()
            ) {
                return@synchronized null
            }
            acquire(callId)?.also { nativeActive += callId }
        }

    /**
     * Trusted host reconciliation only, after resolving the original session/call binding.
     * Keep admission across terminal proof and output import. Never derive this exemption
     * from a tool name, model arguments, or a read-only effect declaration.
     */
    fun acquireReconciliation(owner: Owner): ReconciliationPermit? =
        synchronized(lock) {
            if (owner !in store.owners()) return@synchronized null
            acquireControl(owner)
        }

    /** User-directed cleanup and tool controls share the same per-execution exclusion. */
    fun withOriginalControl(
        owner: Owner,
        action: (ReconciliationPermit?) -> Unit,
    ): Boolean {
        val permit = acquireControl(owner) ?: return false
        permit.use { action(it.takeIf { it.wasRetained }) }
        return true
    }

    private fun acquireControl(owner: Owner): ReconciliationPermit? =
        synchronized(lock) {
            if (owner in reconciling || owner in launching.values) return@synchronized null
            val current = store.owners()
            if (current.any { it.executionId == owner.executionId && it != owner }) return@synchronized null
            reconciling += owner
            ReconciliationPermit(owner, owner in current)
        }

    /** Diagnostic snapshot only; no owner IDs, paths or authority to clear an execution. */
    fun busyFailure(): ToolExecutorResult.Failed =
        ToolExecutorResult.Failed(
            "EXECUTION_BUSY: runtime capacity or this execution's control lane is occupied; " +
                "unrelated work may continue.",
            sideEffectFree = true,
        )

    /** Read-only projection. It never starts a Runtime, renews a lease, or clears a holder. */
    fun retainedOwners(): Set<Owner> = synchronized(lock) { store.owners().toSet() }

    /** Profile replacement is a concrete storage operation; never evicts or cancels live executors. */
    fun <T> withIdleProfile(block: () -> T): T =
        synchronized(lock) {
            check(
                active.isEmpty() && launching.isEmpty() && nativeActive.isEmpty() && reconciling.isEmpty() &&
                    store.admissionInventory().let { !it.unknownMayBeRunning && it.owners.isEmpty() },
            ) {
                "RESTORE_EXECUTIONS_ACTIVE"
            }
            block()
        }

    fun isRetained(owner: Owner): Boolean = synchronized(lock) { owner in store.owners() }

    /**
     * Atomically transfers retained ownership from [expected] to [replacement].
     * Returns true if successful, false if expected owner does not match or admission is active.
     */
    fun transferRetained(
        expected: Owner,
        replacement: Owner,
    ): Boolean =
        synchronized(lock) {
            if (expected in launching.values || expected in reconciling) return@synchronized false
            val current = store.owners()
            if (expected !in current || replacement in current) return@synchronized false
            store.update(current, current - expected + replacement)
        }

    /** Trusted launching executor records its own identity before IPC, without excluding other launches. */
    fun retainForCall(
        callId: String,
        owner: Owner,
    ): Boolean =
        synchronized(lock) {
            check(callId in active) { "execution admission is not active" }
            val previous = launching[callId]
            if (previous != null && previous != owner) return@synchronized false
            val inventory = if (isNative(owner)) store.admissionInventory() else store.inventory()
            val current = inventory.owners
            if (owner in current) return@synchronized previous == owner
            if (current.any { it.executionId == owner.executionId } || owner in reconciling) return@synchronized false
            if (isNative(owner) &&
                (inventory.hasNativeOwner() || nativeActive.any { it != callId })
            ) {
                return@synchronized false
            }
            // Write may commit then throw; keep the original launching identity for exact rollback.
            launching[callId] = owner
            if (isNative(owner)) nativeActive += callId
            store.update(inventory, current + owner)
        }

    /** Trusted launcher only, after a definitive no-submit/no-start result; affects only its own identity. */
    fun releaseUnsubmittedForCall(
        callId: String,
        owner: Owner,
    ): Boolean =
        synchronized(lock) {
            check(callId in active && launching[callId] != null) { "Original launcher is not active" }
            launching[callId] == owner && removeOwner(owner)
        }

    /** Original launcher only, after its Runtime has proved exit; this does not erase side-effect facts. */
    fun releaseStoppedForCall(
        callId: String,
        owner: Owner,
    ): Boolean =
        synchronized(lock) {
            check(callId in active && launching[callId] != null) { "Original launcher is not active" }
            if (launching[callId] != owner) return@synchronized false
            val inventory = store.inventory()
            if (owner in inventory.owners) return@synchronized store.update(inventory, inventory.owners - owner)
            // The original client observed exit while its durable identity was lost to corruption.
            // Leave the anonymous evidence and all other owners untouched.
            isNative(owner) && inventory.hasUnknownOwners &&
                inventory.owners.none { it.executionId == owner.executionId }
        }

    /** Acquire inside the executor thread, so a deadline cannot release a still-running effect. */
    fun guard(executor: ToolExecutor): ToolExecutor =
        object : ToolExecutor by executor {
            override fun execute(call: ExecutableToolCall): ToolExecutorResult =
                when {
                    call.cancel.isCancelled() -> executor.cancelledBeforeStart()
                    executor is ControlExecutor -> executor.runGuarded(call, this@ExecutionOwnership)
                    executor is MetadataExecutor -> executor.runGuarded(call, this@ExecutionOwnership)
                    executor is NativeExecutor -> executor.runGuarded(call, this@ExecutionOwnership)
                    else -> runOrdinary(executor, call)
                }
        }

    /** Only the concrete trusted control binding may use reserved reconciliation capacity. */
    internal fun isControlExecutor(executor: ToolExecutor): Boolean = executor is ControlExecutor

    /** Trusted continuation of an approved execution; retains its deadline and physical control capacity. */
    fun executeControlWithinDeadline(
        executor: ToolExecutor,
        call: ExecutableToolCall,
        clock: com.hilex.core.model.Clock,
    ): ToolExecutorResult {
        require(isControlExecutor(executor)) { "Original control binding required" }
        return ToolDeadlineRunner(clock, ToolExecutionPools.control).executeWithinDeadline(guard(executor), call)
            ?: ToolExecutorResult.Failed("CONTROL_DEADLINE_EXPIRED: no control effect started", sideEffectFree = true)
    }

    /** Only platform wiring can wrap the singleton native engine; ordinary isolated JS stays independent. */
    fun nativeExecutor(executor: ToolExecutor): ToolExecutor = NativeExecutor(executor)

    private inner class NativeExecutor(
        private val delegate: ToolExecutor,
    ) : ToolExecutor by delegate {
        override fun execute(call: ExecutableToolCall): ToolExecutorResult =
            ToolExecutorResult.Failed("Native execution requires its host guard.", sideEffectFree = true)

        @Suppress("ReturnCount") // Invalid binding and busy control are distinct pre-effect refusals.
        fun runGuarded(
            call: ExecutableToolCall,
            host: ExecutionOwnership,
        ): ToolExecutorResult {
            check(host === this@ExecutionOwnership)
            val native = (call.args["access"] as? kotlinx.serialization.json.JsonPrimitive)?.content == "native"
            val permit =
                (if (native) acquireNative(call.toolCallId) else acquire(call.toolCallId))
                    ?: return busyFailure()
            return permit.use {
                if (call.cancel.isCancelled()) delegate.cancelledBeforeStart() else delegate.execute(call)
            }
        }
    }

    /** Trusted composition only: closed session metadata, never a descriptor-based exemption. */
    fun metadataExecutor(executor: ToolExecutor): ToolExecutor = MetadataExecutor(executor)

    private inner class MetadataExecutor(
        private val delegate: ToolExecutor,
    ) : ToolExecutor {
        override fun execute(call: ExecutableToolCall): ToolExecutorResult =
            ToolExecutorResult.Failed("Metadata requires its host execution guard.", sideEffectFree = true)

        @Suppress("ReturnCount") // Invalid binding and busy control are distinct pre-effect refusals.
        fun runGuarded(
            call: ExecutableToolCall,
            host: ExecutionOwnership,
        ): ToolExecutorResult {
            check(host === this@ExecutionOwnership) { "metadata belongs to another admission host" }
            if (call.sessionId.isNullOrBlank() || call.turnId.isNullOrBlank()) {
                return ToolExecutorResult.Failed(
                    "Metadata requires trusted session and turn context.",
                    sideEffectFree = true,
                )
            }
            // No execution permit or owner mutation: the bound metadata implementation keeps its own validation.
            return delegate.execute(call)
        }
    }

    /** Trusted resolver rejection before control admission; never catches failures from the action. */
    class ControlBindingRejected : IllegalArgumentException("Original execution binding is unavailable")

    /** Only trusted platform wiring supplies the binding resolver; model metadata cannot opt in. */
    fun controlExecutor(
        resolve: (ExecutableToolCall) -> Owner,
        execute: (ExecutableToolCall, ReconciliationPermit?) -> ToolExecutorResult,
    ): ToolExecutor = ControlExecutor(resolve, execute)

    private inner class ControlExecutor(
        private val resolve: (ExecutableToolCall) -> Owner,
        private val action: (ExecutableToolCall, ReconciliationPermit?) -> ToolExecutorResult,
    ) : ToolExecutor {
        override fun execute(call: ExecutableToolCall): ToolExecutorResult =
            ToolExecutorResult.Failed("Runtime control requires execution admission.", sideEffectFree = true)

        @Suppress("ReturnCount") // Invalid binding and busy control are distinct pre-effect refusals.
        fun runGuarded(
            call: ExecutableToolCall,
            host: ExecutionOwnership,
        ): ToolExecutorResult {
            check(host === this@ExecutionOwnership) { "control belongs to another admission host" }
            val original =
                try {
                    resolve(call)
                } catch (_: ControlBindingRejected) {
                    return ToolExecutorResult.Failed(
                        "JOB_HANDLE_INVALID: original execution is unavailable in this session; " +
                            "no control action started.",
                        sideEffectFree = true,
                    )
                }
            val permit = acquireControl(original) ?: return busy()
            return permit.use {
                invoke(call, it.takeIf { it.wasRetained })
            }
        }

        private fun invoke(
            call: ExecutableToolCall,
            permit: ReconciliationPermit?,
        ): ToolExecutorResult = if (call.cancel.isCancelled()) ToolExecutorResult.Cancelled else action(call, permit)

        private fun busy() = busyFailure()
    }

    /**
     * Called only by trusted reconciliation after the original execution is proven stopped.
     * An old result cannot release a newer generation, even when an execution ID is reused.
     */
    fun settle(owner: Owner): Boolean =
        synchronized(lock) {
            // A query can race the write-ahead holder BEFORE submission. "Not found" then
            // does not authorize releasing a launcher that can still submit afterwards.
            if (owner in launching.values || owner in reconciling) return@synchronized false
            removeOwner(owner)
        }

    private fun removeOwner(owner: Owner): Boolean {
        val current = store.owners()
        return owner in current && store.update(current, current - owner)
    }

    inner class ReconciliationPermit internal constructor(
        private val owner: Owner,
        internal val wasRetained: Boolean,
    ) : AutoCloseable {
        private var closed = false

        /** Call only after terminal proof and durable result settlement/import. */
        fun settle(): Boolean =
            synchronized(lock) {
                check(!closed) { "reconciliation admission already closed" }
                removeOwner(owner)
            }

        /** Failure/uncertainty keeps the durable owner; release only this host operation. */
        override fun close() {
            synchronized(lock) {
                if (!closed) {
                    reconciling.remove(owner)
                    closed = true
                }
            }
        }
    }

    inner class Permit internal constructor(
        private val callId: String,
    ) : AutoCloseable {
        private var closed = false

        /**
         * Write-ahead identity before detached/PTY submission, independent of unrelated calls.
         * A failed/uncertain submit keeps the durable owner until explicit reconciliation.
         */
        fun retain(owner: Owner): Boolean =
            synchronized(lock) {
                check(!closed) { "execution admission already closed" }
                retainForCall(callId, owner)
            }

        /** Closing a launching call never releases its retained execution. */
        override fun close() {
            synchronized(lock) {
                if (!closed) {
                    active.remove(callId)
                    nativeActive.remove(callId)
                    launching.remove(callId)
                    closed = true
                }
            }
        }
    }

    private companion object {
        const val MAX_ACTIVE_CALLS = 32

        fun isNative(owner: Owner): Boolean = owner.executionId.startsWith("quickjs-native:")
    }
}

private fun ExecutionOwnership.runOrdinary(
    executor: ToolExecutor,
    call: ExecutableToolCall,
): ToolExecutorResult {
    val permit =
        acquire(call.toolCallId)
            ?: return busyFailure()
    return permit.use {
        if (call.cancel.isCancelled()) executor.cancelledBeforeStart() else executor.execute(call)
    }
}
