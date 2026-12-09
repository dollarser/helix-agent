package com.hilex.app.proot

import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.hilex.app.HelixApplication
import com.hilex.app.MainActivity
import com.hilex.runtime.proot.ipc.ProotJobState
import com.hilex.runtime.proot.ipc.ProotRuntimeAvailability
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.util.UUID

class ProotAlpineToolsDeviceTest {
    private val app get() = ApplicationProvider.getApplicationContext<HelixApplication>()

    @Test
    fun bashJobUsesMagicDatabaseAndJqRegex() {
        ActivityScenario.launch(MainActivity::class.java).use {
            DetachedJobJourneyFixture(app).use { job ->
                job.start(probe)
                val record = job.awaitTerminal()
                assertEquals(record.toString(), ProotJobState.SUCCEEDED, record.state)
                assertEquals("pdf", job.output.readText().trim())
            }
        }
    }

    @Test
    fun manualTerminalUsesMagicDatabaseAndJqRegex() {
        if (ProotToolModule.verifyNow() !is ProotRuntimeAvailability.Verified) ensureInstalledRuntime(app)
        val terminal = checkNotNull(app.appContainer.manualTerminal)
        val workspace = File(app.filesDir, "workspaces/app/terminal/alpine-${UUID.randomUUID()}")
        check(workspace.mkdirs())
        try {
            File(workspace, "probe.sh").writeText(probe)
            ActivityScenario.launch(MainActivity::class.java).use {
                runBlocking {
                    val session = terminal.start(workspace.canonicalPath, 60_000).sessionId
                    try {
                        val connection = terminal.attach(session)
                        try {
                            val command = "bash probe.sh 2>error; echo \$? >status.tmp; mv status.tmp status\n"
                            assertEquals("ACCEPTED", connection.write(command.toByteArray()))
                            val status = File(workspace, "status")
                            withTimeout(30_000) { while (!status.exists()) delay(50) }
                            assertEquals(File(workspace, "error").readText(), "0", status.readText().trim())
                            assertEquals("pdf", File(workspace, "result.txt").readText().trim())
                        } finally {
                            connection.detach()
                        }
                    } finally {
                        terminal.stop(session)
                        withTimeout(15_000) { while (!terminal.query(session).canSettle) delay(50) }
                        terminal.settle(session)
                    }
                }
            }
        } finally {
            workspace.deleteRecursively()
        }
    }

    private val probe =
        """
        set -euo pipefail
        test "$(command -v file)" = /usr/bin/file
        test "$(command -v jq)" = /usr/bin/jq
        printf '%%PDF-1.7\n' > unknown.bin
        mime=$(file --brief --mime-type unknown.bin)
        printf '{"mime":"%s"}\n' "${'$'}mime" | jq -er '.mime | capture("^application/(?<format>pdf)$").format' > result.txt
        """.trimIndent()
}
