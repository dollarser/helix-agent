package com.hilex.app.terminal

import com.helix.runtime.proot.core.PtyProcessIdentity
import com.helix.runtime.proot.core.PtySessionOrigin
import com.helix.runtime.proot.core.PtySessionRecord
import com.helix.tools.framework.ExecutionOwnership
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class ManualTerminalBindingsTest {
    private class Store(
        var value: ExecutionOwnership.Owner? = null,
    ) : ExecutionOwnership.Store {
        override fun owners() = setOfNotNull(value)

        override fun update(
            expected: Set<ExecutionOwnership.Owner>,
            replacement: Set<ExecutionOwnership.Owner>,
        ): Boolean {
            if (owners() != expected) return false
            value = replacement.singleOrNull()
            return true
        }
    }

    private val owner = ExecutionOwnership.Owner("terminal", "generation")
    private val record =
        PtySessionRecord(
            PtySessionOrigin("terminal", "generation", "terminal", "/workspace", "r1", 7, 10_000, 1000, 61_000),
        ).started(PtyProcessIdentity(123, 42))

    @Test fun retainedIdentitiesNeverConsumeFreshPhysicalSlots() {
        val stores = MutableList(8) { index -> Store(ExecutionOwnership.Owner("old$index", "g$index")) }
        val bindings = ManualTerminalBindings({ stores }) { Store().also(stores::add) }
        val fresh = bindings.fresh()
        assertNull(fresh.read())
        assertEquals(8, bindings.owners().size)
        assertEquals("old7", bindings.find("old7").second.executionId)
        assertEquals(owner, Store(owner).read())
    }

    @Test fun unreadableWindowDoesNotBlockAnExplicitFreshStartOrGrantControlOverTheOldWindow() {
        val unreadable =
            object : ExecutionOwnership.Store {
                override fun owners(): Set<ExecutionOwnership.Owner> =
                    throw com.hilex.app.proot
                        .ExecutionControlUnreadable()

                override fun update(
                    expected: Set<ExecutionOwnership.Owner>,
                    replacement: Set<ExecutionOwnership.Owner>,
                ): Boolean = error("Must not replace the unknown binding")
            }
        val fresh = Store()
        val bindings = ManualTerminalBindings({ listOf(unreadable, fresh) }) { fresh }
        val submits = mutableListOf<String>()
        TerminalStartTransaction(ExecutionOwnership(Store()), bindings.fresh()).launch(
            "explicit-start",
            owner,
            submit = { submitted ->
                submitted()
                submits.add(owner.executionId)
            },
            refused = { false },
        )
        assertEquals(listOf(owner.executionId), submits)
        assertEquals(listOf(fresh to owner), bindings.owners(requireComplete = false))
        assertEquals(owner, bindings.find(owner.executionId).second)
        assertThrows(IllegalStateException::class.java) { bindings.find("old") }
        assertThrows(com.hilex.app.proot.ExecutionControlUnreadable::class.java) { bindings.owners() }
    }

    @Test fun multiOwnerRecordCannotBindAWindowOrBlockAnotherWindow() {
        val invalid =
            object : ExecutionOwnership.Store by Store() {
                override fun owners() = setOf(owner, ExecutionOwnership.Owner("other", "generation"))
            }
        val valid = Store(owner)
        val bindings = ManualTerminalBindings({ listOf(invalid, valid) }) { Store() }
        assertEquals(valid to owner, bindings.find(owner.executionId))
        assertThrows(com.hilex.app.proot.ExecutionControlUnreadable::class.java) { bindings.owners() }
    }

    @Test fun duplicateBindingOnlyClearsTheDuplicateWithExactCas() {
        val first = Store(owner)
        val second = Store(owner)
        assertEquals(1, ManualTerminalBindings({ listOf(first, second) }) { Store() }.owners().size)
        assertEquals(owner, first.value)
        assertNull(second.value)
    }

    @Test fun unknownOrMissingExitNeverAcksOrReleasesIdentity() {
        val binding = Store(owner)
        val retained = Store(owner)
        val ownership = ExecutionOwnership(retained)
        for (uncertain in listOf(record, record.runtimeLost(), null)) {
            assertThrows(IllegalStateException::class.java) {
                settleTerminalBinding(ownership, binding, owner, { uncertain }, { error("must not ACK") })
            }
            assertEquals(owner, binding.value)
            assertEquals(owner, retained.value)
        }
    }

    @Test fun provenExitIsAcknowledgedThenReleasesOnlyOriginalBinding() {
        val binding = Store(owner)
        val retained = Store(owner)
        val ownership = ExecutionOwnership(retained)
        val stopped = record.stoppedTree(0)
        var acked = false
        settleTerminalBinding(ownership, binding, owner, { stopped }) {
            assertEquals(owner, binding.value)
            assertEquals(owner, retained.value)
            acked = true
            stopped.acknowledge()
        }
        assertEquals(true, acked)
        assertNull(binding.value)
        assertFalse(ownership.isRetained(owner))
        assertNull(binding.read())
    }

    @Test fun staleAckAndChangedBindingDoNotClearReplacement() {
        val binding = Store(owner)
        val retained = Store(owner)
        val ownership = ExecutionOwnership(retained)
        val stopped = record.stoppedTree(0)
        assertThrows(IllegalStateException::class.java) {
            settleTerminalBinding(ownership, binding, owner, { stopped }, { stopped })
        }
        assertEquals(owner, retained.value)
        val replacement = ExecutionOwnership.Owner("replacement", "next")
        assertThrows(IllegalStateException::class.java) {
            settleTerminalBinding(ownership, binding, owner, { stopped }) {
                binding.value = replacement
                stopped.acknowledge()
            }
        }
        assertEquals(replacement, binding.value)
    }
}
