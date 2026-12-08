package com.hilex.app.proot

import android.provider.Settings
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.HelixApplication
import com.hilex.app.MainActivity
import com.hilex.app.internal.PrefsLineStore
import com.hilex.core.model.SafetyProfile
import com.hilex.runtime.proot.core.PtySessionOrigin
import com.hilex.runtime.proot.core.PtySessionRecord
import com.hilex.runtime.proot.core.PtySessionStore
import com.hilex.runtime.proot.core.RuntimeExecutionCapacity
import com.hilex.tools.framework.ExecutionOwnership
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

/** Synthetic never-launched history plus a real new PTY. Never touches a daily package. */
class TerminalFreshStartDeviceTest {
    @Test fun moreUnknownRecordsThanPhysicalSlotsCannotBlockANewInteractiveShell() =
        verifyFreshStart(damageSharedOwner = false)

    @Test fun damagedSharedOwnerAllowsANewInteractiveShellWithoutReplayingUnknownSessions() =
        verifyFreshStart(damageSharedOwner = true)

    private fun verifyFreshStart(damageSharedOwner: Boolean) =
        runBlocking {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            check(context.packageName.endsWith(".asrvalidation"))
            ensureInstalledRuntime(context)
            ActivityScenario.launch(MainActivity::class.java).use {
                val container = (context.applicationContext as HelixApplication).appContainer
                val terminal = checkNotNull(container.manualTerminal)

                val root = File(context.filesDir, "terminal-sessions")
                val store = PtySessionStore(root)
                val bindings = File(context.filesDir, "execution-admission/terminals")
                val synthetic = seedHistory(context, store, bindings)
                val windows = PrefsLineStore(context, "manual-terminal-windows", synchronous = true)
                val shared = File(bindings.parentFile, "owner")
                val damagedHeader = byteArrayOf(0, 0, 0, 1, 0)
                var injectedDamage = false
                try {
                    check(container.profileStore.profile == SafetyProfile.ADVANCED)
                    if (damageSharedOwner) {
                        check(ExecutionOwnershipStore(shared).owners().isEmpty())
                        shared.writeBytes(damagedHeader)
                        injectedDamage = true
                        val duplicateSlots =
                            listOf("1", synthetic[0].first.executionId, "1", synthetic[1].first.executionId, "1")
                        windows.setLines("windows", duplicateSlots)
                        assertEquals(duplicateSlots, windows.lines("windows"))
                    }
                    checkNewSession(terminal, store, synthetic, windows)
                } finally {
                    if (injectedDamage && shared.isFile && shared.readBytes().contentEquals(damagedHeader)) {
                        check(shared.delete())
                    }
                    // Remove only this test's never-executed synthetic journal/binding files.
                    synthetic.forEach { (_, binding, record) ->
                        check(binding.delete())
                        check(File(root, "${record.origin.sessionId}.pty").delete())
                    }
                    terminal.reclaim()
                }
            }
        }

    private suspend fun checkNewSession(
        terminal: com.hilex.app.terminal.ManualTerminal,
        store: PtySessionStore,
        synthetic: List<Triple<ExecutionOwnership.Owner, File, PtySessionRecord>>,
        windows: PrefsLineStore,
    ) {
        val previousIds = store.records().map { it.origin.sessionId }.toSet()
        val started = terminal.start(leaseMs = 30_000)
        val id = started.sessionId
        try {
            assertEquals("RUNNING", started.phase)
            assertEquals(1L, started.displayNumber)
            assertEquals(listOf("1", id, "1"), windows.lines("windows"))
            verifyInteractiveShell(terminal, id)
            assertTrue(id !in previousIds)
            assertEquals(previousIds + id, store.records().map { it.origin.sessionId }.toSet())
            synthetic.forEach { (owner, binding, record) ->
                assertEquals(record.phase.name, terminal.query(owner.executionId).phase)
                assertEquals(record, store.read(owner.executionId))
                assertEquals(owner, ExecutionOwnershipStore(binding).read())
            }
        } finally {
            terminal.stop(id)
            withTimeout(10_000) { while (!terminal.query(id).canSettle) delay(25) }
            terminal.settle(id)
        }
    }

    private fun seedHistory(
        context: android.content.Context,
        store: PtySessionStore,
        bindings: File,
    ): List<Triple<ExecutionOwnership.Owner, File, PtySessionRecord>> {
        val bootCount = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT)
        return (0..RuntimeExecutionCapacity.MAX_TERMINALS).map {
            val id = "fixture-${UUID.randomUUID()}"
            val owner = ExecutionOwnership.Owner(id, "fixture")
            val binding = File(bindings, "$id.owner")
            check(ExecutionOwnershipStore(binding).compareAndSet(null, owner))
            val initial =
                PtySessionRecord(
                    PtySessionOrigin(
                        id,
                        "fixture",
                        id,
                        context.filesDir.path,
                        "fixture",
                        bootCount,
                        System.currentTimeMillis(),
                        android.os.SystemClock.elapsedRealtime(),
                        android.os.SystemClock.elapsedRealtime() + 60_000,
                    ),
                )
            val record = initial.runtimeLost()
            // Fixture-only seed: no process was launched for these exact identities.
            check(store.compareAndSet(null, initial))
            check(store.compareAndSet(initial, record))
            Triple(owner, binding, record)
        }
    }

    private suspend fun verifyInteractiveShell(
        terminal: com.hilex.app.terminal.ManualTerminal,
        id: String,
    ) {
        val connection = terminal.attach(id)
        try {
            var cursor: String? = null

            suspend fun awaitOutput(expected: String) =
                withTimeout(10_000) {
                    val text = StringBuilder()
                    while (!text.contains(expected)) {
                        val page = connection.read(cursor)
                        text.append(page.bytes.toString(Charsets.UTF_8))
                        cursor = page.cursor
                        if (!text.contains(expected)) delay(25)
                    }
                }
            awaitOutput("/workspace $ ")
            assertEquals("ACCEPTED", connection.write("printf 'FRESH_%s\\n' SHELL_OK\n".toByteArray()))
            awaitOutput("FRESH_SHELL_OK")
        } finally {
            connection.detach()
        }
    }
}
