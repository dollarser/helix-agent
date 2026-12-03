package com.hilex.app.terminal

import com.helix.tools.framework.ExecutionOwnership
import com.hilex.app.proot.ExecutionControlUnreadable

/** Durable control identities are history, never physical execution slots. */
internal class ManualTerminalBindings(
    private val stores: () -> List<ExecutionOwnership.Store>,
    private val allocate: () -> ExecutionOwnership.Store,
) {
    fun owners(requireComplete: Boolean = true): List<Pair<ExecutionOwnership.Store, ExecutionOwnership.Owner>> {
        val seen = mutableSetOf<ExecutionOwnership.Owner>()
        return stores().mapNotNull { store ->
            val retained =
                try {
                    readWindow(store)
                } catch (failure: ExecutionControlUnreadable) {
                    // Not addressable. Preserve its bytes; a partial inventory never authorizes workspace cleanup.
                    if (requireComplete) throw failure
                    null
                } catch (failure: java.io.IOException) {
                    if (requireComplete) throw failure
                    null
                }
            retained?.let { owner ->
                if (seen.add(owner)) {
                    store to owner
                } else {
                    check(store.compareAndSet(owner, null)) { "Duplicate terminal binding changed" }
                    null
                }
            }
        }
    }

    private fun readWindow(store: ExecutionOwnership.Store): ExecutionOwnership.Owner? {
        val owners = store.owners()
        if (owners.size > 1) throw ExecutionControlUnreadable()
        return owners.singleOrNull()
    }

    fun find(sessionId: String?): Pair<ExecutionOwnership.Store, ExecutionOwnership.Owner> =
        checkNotNull(
            owners(requireComplete = sessionId == null).firstOrNull {
                sessionId == null ||
                    it.second.executionId == sessionId
            },
        ) {
            "Terminal identity not found"
        }

    fun fresh(): ExecutionOwnership.Store =
        allocate().also {
            check(it.read() == null) { "New terminal identity already exists" }
        }
}
