package com.hilex.app.proot

import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.HelixApplication
import com.hilex.app.MainActivity
import com.hilex.app.terminal.ManualTerminal
import com.hilex.core.model.SafetyProfile
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

/** Product facade -> private foreground service -> actual PRoot. Renderer acceptance remains separate. */
class ProotTerminalSessionDeviceTest {
    @org.junit.Before fun settleOnlyOwnedTemporaryPackageSessions() =
        runBlocking {
            check(
                context.packageName.endsWith(".asrvalidation"),
            ) { "This lifecycle fixture requires the owned temporary package" }
            ensureInstalledRuntime(context)
            val terminal = checkNotNull(container.manualTerminal)
            assertTrue(
                com.hilex.app.terminal
                    .resetTerminalSessions(terminal)
                    .isEmpty(),
            )
        }

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val container get() = (context.applicationContext as HelixApplication).appContainer

    @Test
    fun manualSessionMapsRealWorkspaceReconnectsAndSettlesOriginalOwner() {
        ensureInstalledRuntime(context)
        ActivityScenario.launch(MainActivity::class.java).use {
            runBlocking {
                container.chatService.closeSession()
                withTimeout(5_000) {
                    while (container.chatService.screen.value.openSessionId != null) delay(25)
                }

                val terminal = checkNotNull(container.manualTerminal)
                val relative = "terminal-test-${UUID.randomUUID()}"
                val directory = File(context.filesDir, "workspaces/app/terminal/$relative").apply { check(mkdirs()) }
                try {
                    check(container.profileStore.profile == com.hilex.core.model.SafetyProfile.ADVANCED)
                    terminal.start(directory.canonicalPath, 30_000)
                    assertTrue(terminal.hasSession())
                    verifyRetainedAdmission()
                    val extras = (1 until terminal.maxSessions).map { terminal.start(directory.canonicalPath, 30_000) }
                    assertTrue(runCatching { terminal.start(directory.canonicalPath) }.isFailure)
                    extras.forEach { extra ->
                        terminal.stop(extra.sessionId)
                        withTimeout(10_000) {
                            while (!terminal.query(extra.sessionId).canSettle) delay(25)
                        }
                        terminal.settle(extra.sessionId)
                    }
                    assertTrue(runCatching { terminal.settle() }.isFailure)
                    exerciseConnections(terminal, directory)
                    terminal.stop()
                    val stopped = awaitStopped(terminal)
                    assertEquals("USER", stopped.stopReason)
                    assertTrue(stopped.canSettle)
                    terminal.settle()
                    assertFalse(terminal.hasSession())
                } finally {
                    assertTrue(
                        com.hilex.app.terminal
                            .resetTerminalSessions(terminal)
                            .isEmpty(),
                    )
                    directory.deleteRecursively()
                }
            }
        }
    }

    @Test
    fun manualLeaseExpiresWithoutGoalBudgetAndReleasesOnlyAfterSettlement() {
        ensureInstalledRuntime(context)
        ActivityScenario.launch(MainActivity::class.java).use {
            runBlocking {
                val terminal = checkNotNull(container.manualTerminal)
                try {
                    check(container.profileStore.profile == com.hilex.core.model.SafetyProfile.ADVANCED)
                    val start = runCatching { terminal.start(leaseMs = 1500) }
                    // A lease shorter than foreground handoff may expire before the shell is ready.
                    // That must be an explicit failed start, never a fabricated ready terminal or replay.
                    start.exceptionOrNull()?.let { assertEquals("SHELL_START_FAILED", it.message) }
                    assertEquals(1, terminal.sessions().size)
                    val stopped = awaitStopped(terminal)
                    start.getOrNull()?.let { assertEquals(it.sessionId, stopped.sessionId) }
                    assertEquals("LEASE_EXPIRED", stopped.stopReason)
                    assertTrue(terminal.hasSession())
                    terminal.settle()
                    assertFalse(terminal.hasSession())
                } finally {
                    assertTrue(
                        com.hilex.app.terminal
                            .resetTerminalSessions(terminal)
                            .isEmpty(),
                    )
                }
            }
        }
    }

    @Test
    fun leaseTerminatesAnAlreadyRunningLongCommandBeforeSettlement() {
        ensureInstalledRuntime(context)
        ActivityScenario.launch(MainActivity::class.java).use {
            runBlocking {
                val terminal = checkNotNull(container.manualTerminal)
                val relative = "terminal-lease-${UUID.randomUUID()}"
                val directory = File(context.filesDir, "workspaces/app/terminal/$relative").apply { check(mkdirs()) }
                try {
                    check(container.profileStore.profile == com.hilex.core.model.SafetyProfile.ADVANCED)
                    terminal.start(directory.canonicalPath, leaseMs = 7000)
                    val connection = terminal.attach()
                    try {
                        awaitText(connection, "/workspace $ ")
                        // Publish only after echo has closed the file; exists() alone can see an empty redirection.
                        assertEquals(
                            "ACCEPTED",
                            connection.write(
                                "sh -c 'echo $$ > child.pid.tmp; mv child.pid.tmp child.pid; exec sleep 120'\n"
                                    .toByteArray(),
                            ),
                        )
                        val pidFile = File(directory, "child.pid")
                        withTimeout(4000) { while (!pidFile.exists()) delay(25) }
                        val pid = pidFile.readText().trim().toInt()
                        require(pid > 1)
                        val cmdline = File("/proc/$pid/cmdline")
                        withTimeout(4000) { while (!cmdline.readText().contains("sleep")) delay(25) }
                        assertEquals("RUNNING", terminal.query().phase)
                        verifyRetainedAdmission()
                        val stopped = awaitStopped(terminal)
                        assertEquals("LEASE_EXPIRED", stopped.stopReason)
                        assertTrue(stopped.canSettle)
                        assertFalse("Lease left the long command alive", File("/proc/$pid").exists())
                        assertTrue(terminal.hasSession())
                        verifyRetainedAdmission()
                    } finally {
                        connection.detach()
                    }
                    terminal.settle()
                    assertFalse(terminal.hasSession())
                } finally {
                    assertTrue(
                        com.hilex.app.terminal
                            .resetTerminalSessions(terminal)
                            .isEmpty(),
                    )
                    directory.deleteRecursively()
                }
            }
        }
    }

    private suspend fun exerciseConnections(
        terminal: ManualTerminal,
        directory: File,
    ) {
        val first = terminal.attach()
        try {
            awaitText(first, "/workspace $ ")
            verifyDirectoryPrompt(first)
            verifyDiskFree(first, directory)
            assertTrue(runCatching { terminal.attach() }.isFailure)
            assertEquals(
                "ACCEPTED",
                first.write("export KEEP=present; printf real > bound.txt\n".toByteArray()),
            )
            withTimeout(10_000) { while (!File(directory, "bound.txt").exists()) delay(25) }
            assertEquals("real", File(directory, "bound.txt").readText())
        } finally {
            coroutineScope {
                launch {
                    currentCoroutineContext().cancel()
                    first.detach()
                }.join()
            }
        }
        val second = terminal.attach()
        try {
            second.resize(33, 99)
            assertEquals(
                "ACCEPTED",
                second.write("printf 'STATE_%s\\n' \"\$KEEP\"; stty size\n".toByteArray()),
            )
            awaitText(second, "STATE_present")
            awaitText(second, "33 99")
        } finally {
            second.detach()
        }
    }

    private suspend fun verifyDirectoryPrompt(connection: ManualTerminal.Connection) {
        val name = "项目 long directory name that should remain completely visible"
        val path = "one/two/$name"

        suspend fun command(
            text: String,
            prompt: String,
        ) {
            assertEquals("ACCEPTED", connection.write("$text\n".toByteArray()))
            awaitText(connection, prompt)
        }
        command("mkdir -p '$path' && cd one", "/workspace/one $ ")
        command("cd two", "…/one/two $ ")
        command("cd '$name'", "…/two/$name $ ")
        command("cd", "~ $ ")
        command("cd /", "/ $ ")
        command("cd /workspace", "/workspace $ ")
    }

    private suspend fun verifyDiskFree(
        connection: ManualTerminal.Connection,
        directory: File,
    ) {
        val command =
            "df -lh >df.out 2>df.err; ok=\$?; df -lh /missing-terminal-fixture >missing.out 2>missing.err; " +
                "printf '%s %s' \"\$ok\" \"\$?\" >df.status; printf 'DF_%s\\n' complete\n"
        assertEquals("ACCEPTED", connection.write(command.toByteArray()))
        awaitText(connection, "DF_complete")
        assertEquals("0 1", File(directory, "df.status").readText())
        assertEquals("", File(directory, "df.err").readText())
        assertTrue(File(directory, "df.out").readLines().any { it.endsWith(" /workspace") })
        assertTrue(File(directory, "missing.err").readText().contains("/missing-terminal-fixture"))
    }

    private fun verifyRetainedAdmission() {
        val store = ExecutionOwnershipStore(File(context.filesDir, "execution-admission/owner"))
        check(store.owners().isNotEmpty())
        val competing =
            com.hilex.tools.framework
                .ExecutionOwnership(store)
        checkNotNull(competing.acquire("competing-local-write")).close()
    }

    private suspend fun awaitText(
        connection: ManualTerminal.Connection,
        expected: String,
    ) {
        withTimeout(10_000) {
            while (!connection
                    .read(null)
                    .bytes
                    .toString(Charsets.UTF_8)
                    .contains(expected)
            ) {
                delay(25)
            }
        }
    }

    private suspend fun awaitStopped(terminal: ManualTerminal): ManualTerminal.State =
        withTimeout(10_000) {
            var state = terminal.query()
            while (!state.canSettle) {
                check(state.phase != "UNKNOWN") { "Unexpected unknown terminal" }
                delay(25)
                state = terminal.query()
            }
            state
        }
}
