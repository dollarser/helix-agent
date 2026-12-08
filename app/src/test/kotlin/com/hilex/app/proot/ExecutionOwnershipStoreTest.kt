package com.hilex.app.proot

import com.hilex.tools.framework.ExecutionOwnership
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ExecutionOwnershipStoreTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun currentIdentityDoesNotBlockUnrelatedCalls() {
        val file = temporary.newFile("current")
        val owner = ExecutionOwnership.Owner("terminal", "generation")
        java.io.DataOutputStream(file.outputStream()).use {
            it.writeInt(1)
            it.writeInt(1)
            it.writeUTF(owner.executionId)
            it.writeUTF(owner.generation)
        }
        val host = ExecutionOwnership(ExecutionOwnershipStore(file))
        assertEquals(setOf(owner), host.retainedOwners())
        requireNotNull(host.acquire("js")).close()
        val next = ExecutionOwnership.Owner("job", "job-generation")
        requireNotNull(host.acquire("bash")).use { assertTrue(it.retain(next)) }
        assertEquals(setOf(owner, next), ExecutionOwnershipStore(file).owners())
        assertTrue(host.settle(next))
        assertEquals(setOf(owner), ExecutionOwnershipStore(file).owners())
    }

    @Test fun competingStoreUpdatesCannotLoseAnotherExecution() {
        val file = temporary.root.resolve("many")
        val first = ExecutionOwnershipStore(file)
        val second = ExecutionOwnershipStore(file)
        val a = ExecutionOwnership.Owner("a", "ga")
        val b = ExecutionOwnership.Owner("b", "gb")
        assertTrue(first.update(emptySet(), setOf(a)))
        assertFalse(second.update(emptySet(), setOf(b)))
        assertTrue(second.update(setOf(a), setOf(a, b)))
        assertFalse(first.update(setOf(a), emptySet()))
        assertEquals(setOf(a, b), ExecutionOwnershipStore(file).owners())
    }

    @Test fun durableIdentityAndClearedRecordSurviveReopening() {
        val file = temporary.root.resolve("admission/owner")
        val owner = ExecutionOwnership.Owner("execution", "generation")
        val store = ExecutionOwnershipStore(file)
        assertNull(store.read())
        assertTrue(store.compareAndSet(null, owner))
        val reopened = ExecutionOwnershipStore(file)
        assertEquals(owner, reopened.read())
        assertFalse(reopened.compareAndSet(null, owner.copy(generation = "other")))
        assertFalse(reopened.compareAndSet(owner.copy(generation = "old"), null))
        assertTrue(reopened.compareAndSet(owner, null))
        assertNull(ExecutionOwnershipStore(file).read())
    }

    @Test fun corruptRecordCannotBecomeAnEmptyAdmission() {
        val file = temporary.newFile("owner")
        file.writeText("broken")
        val store = ExecutionOwnershipStore(file)
        assertThrows(IllegalStateException::class.java) { store.read() }
        assertThrows(IllegalStateException::class.java) {
            store.compareAndSet(null, ExecutionOwnership.Owner("execution", "generation"))
        }
        assertEquals("broken", file.readText())
    }

    @Test fun sharedRecoveryPreservesOriginalAndRestoresExactWindowIdentitiesAcrossReopen() {
        val file = temporary.newFile("owner")
        val directory = temporary.newFolder("terminals")
        val window = ExecutionOwnership.Owner("window", "generation")
        assertTrue(ExecutionOwnershipStore(directory.resolve("known.owner")).compareAndSet(null, window))
        val brokenWindow = directory.resolve("damaged.owner").apply { writeText("damaged") }
        val prefix = ExecutionOwnership.Owner("unsettled", "original")
        java.io.DataOutputStream(file.outputStream()).use {
            it.writeInt(1)
            it.writeInt(2)
            it.writeUTF(prefix.executionId)
            it.writeUTF(prefix.generation)
        }
        val original = file.readBytes()
        val store = ExecutionOwnershipStore.shared(file)
        val host = ExecutionOwnership(store)
        assertEquals(setOf(window), host.retainedOwners())
        assertNull(host.acquireReconciliation(prefix))
        assertFalse(store.update(setOf(prefix), emptySet()))
        assertTrue(temporary.root.listFiles()!!.none { it.extension == "unknown" })
        org.junit.Assert.assertArrayEquals(original, file.readBytes())
        requireNotNull(host.acquireReconciliation(window)).use { assertTrue(it.settle()) }
        assertFalse(store.update(ExecutionOwnership.Inventory(emptySet()), setOf(window)))
        val reopened = ExecutionOwnership(ExecutionOwnershipStore.shared(file))
        assertTrue(reopened.retainedOwners().isEmpty())
        val native = ExecutionOwnership.Owner("quickjs-native:fresh", "fresh")
        reopened.acquire("native")!!.use { permit -> assertTrue(permit.retain(native)) }
        assertTrue(reopened.settle(native))
        reopened.acquire("fresh")!!.use { permit ->
            assertTrue(permit.retain(ExecutionOwnership.Owner("ordinary", "fresh")))
        }
        assertTrue(reopened.settle(ExecutionOwnership.Owner("ordinary", "fresh")))
        assertThrows(IllegalStateException::class.java) { reopened.withIdleProfile { error("replaced") } }.also {
            assertEquals("RESTORE_EXECUTIONS_ACTIVE", it.message)
        }
        assertTrue(store.inventory().hasUnknownOwners)
        assertEquals("damaged", brokenWindow.readText())
        val evidence = temporary.root.listFiles()!!.single { it.extension == "unknown" }
        org.junit.Assert.assertArrayEquals(original, evidence.readBytes())
    }

    @Test fun laterBootReleasesOnlyAnonymousPhysicalCapacityNotOriginalEvidence() {
        val file = temporary.newFile("owner").apply { writeText("original") }
        val evidence = temporary.root.resolve("evidence")
        var boot = -1

        fun reopen() = ExecutionOwnership(ExecutionOwnershipStore.shared(file, evidence) { boot })
        val native = ExecutionOwnership.Owner("quickjs-native:new", "new")

        fun attempt(): Boolean = requireNotNull(reopen().acquire("new")).use { it.retain(native) }
        assertThrows(IllegalStateException::class.java) { reopen().withIdleProfile { Unit } }
        assertEquals("original", file.readText())
        boot = 10
        assertTrue(attempt())
        assertTrue(reopen().settle(native))
        boot = 9
        assertThrows(IllegalStateException::class.java) { reopen().withIdleProfile { Unit } }
        boot = 10
        assertThrows(IllegalStateException::class.java) { reopen().withIdleProfile { Unit } }
        boot = 11
        assertTrue(attempt())
        assertThrows(IllegalStateException::class.java) { reopen().withIdleProfile { Unit } }
        assertTrue(reopen().settle(native))
        assertEquals("idle", reopen().withIdleProfile { "idle" })
        val inventory = ExecutionOwnershipStore.shared(file, evidence) { boot }.inventory()
        assertTrue(inventory.hasUnknownOwners)
        assertFalse(inventory.unknownMayBeRunning)
        assertEquals("original", evidence.listFiles()!!.single().readText())
    }

    @Test fun retainedHistoryDoesNotConsumeFreshPhysicalCapacity() {
        val store = ExecutionOwnershipStore.shared(temporary.root.resolve("owner"))
        val history = (1..1024).map { ExecutionOwnership.Owner("old-$it", "generation") }.toSet()
        assertTrue(store.update(emptySet(), history))
        val host = ExecutionOwnership(store)
        val fresh = ExecutionOwnership.Owner("fresh", "new")
        requireNotNull(host.acquire("call")).use { assertTrue(it.retain(fresh)) }
        assertEquals(history + fresh, store.owners())
        assertFalse(store.inventory().hasUnknownOwners)
    }

    @Test fun linkedControlDirectoryOrFileCannotSupplyOrReplaceAnOwner() {
        val outside = temporary.newFolder("outside")
        val retained = java.io.File(outside, "session.owner")
        val original = ExecutionOwnership.Owner("original", "generation")
        assertTrue(ExecutionOwnershipStore(retained).compareAndSet(null, original))
        val root = temporary.newFolder("execution-admission")
        val terminals = java.io.File(root, "terminals")
        java.nio.file.Files
            .createSymbolicLink(terminals.toPath(), outside.toPath())
        val linked = ExecutionOwnershipStore(java.io.File(terminals, retained.name))
        assertThrows(ExecutionControlUnreadable::class.java) { linked.read() }
        assertTrue(terminals.delete() && terminals.mkdir())
        java.nio.file.Files
            .createSymbolicLink(linked.file.toPath(), retained.toPath())
        assertThrows(ExecutionControlUnreadable::class.java) { linked.compareAndSet(original, null) }
        assertEquals(original, ExecutionOwnershipStore(retained).read())
    }

    @Test fun rejectedOversizedReplacementPreservesPreviousIdentity() {
        val file = temporary.newFile("owner").also { it.delete() }
        val store = ExecutionOwnershipStore(file)
        val owner = ExecutionOwnership.Owner("execution", "generation")
        assertTrue(store.compareAndSet(null, owner))
        assertThrows(IllegalArgumentException::class.java) {
            store.compareAndSet(owner, owner.copy(generation = "x".repeat(129)))
        }
        assertEquals(owner, store.read())
        assertEquals(listOf("owner"), temporary.root.list()?.toList())
    }
}
