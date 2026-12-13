package com.hilex.app.chat

import android.content.Context
import android.os.Process
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.infrastructure.agent.RoomTurnLifecycleStore
import com.hilex.app.scheduled.ScheduledRuntimeFixture
import com.hilex.core.model.ModelRole
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.model.SystemClock
import com.hilex.core.policy.SessionPermissionConfig
import com.hilex.feature.conversation.input.ChatSubmission
import com.hilex.feature.conversation.input.ChatSubmissionOutcome
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

/** Two instrumentation processes, one private Room database, no real account, provider or device service. */
class ToolResultProcessKillDeviceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val marker get() = File(context.noBackupFilesDir, "tool-result-settled.pid")
    private val executions get() = File(context.noBackupFilesDir, "tool-result-executions")

    @Test fun settledResultSurvivesKillBeforeBackfillWire() =
        runBlocking {
            val phase = InstrumentationRegistry.getArguments().getString("recoveryPhase")
            assumeTrue("Requires a dedicated setup/verify process pair", phase != null)
            when (phase) {
                "setup" -> prepare()
                "verify" -> verify()
                else -> error("Invalid tool-result recovery phase")
            }
        }

    private suspend fun prepare() {
        check(!marker.exists() && !executions.exists() && !context.getDatabasePath(DB).exists())
        val wire = ScriptedSseWire().apply { scriptResponsesToolCall(WIRE_ID, "time_now", "{}") }
        lateinit var fixture: ScheduledRuntimeFixture
        fixture =
            ScheduledRuntimeFixture(
                wire.wireClient,
                databaseName = DB,
                retainStorage = true,
                beforeModelWire = { turn, request ->
                    if (request.messages.last().role == ModelRole.TOOL) {
                        assertReceipt(fixture, turn)
                        assertEquals(1, wire.callCount)
                        assertEquals(1, executions.readLines().size)
                        assertEquals(
                            WIRE_ID,
                            request.messages
                                .last()
                                .toolCallId
                                ?.value,
                        )
                        assertTrue(
                            request.messages
                                .last()
                                .text
                                .startsWith("[SUCCEEDED]"),
                        )
                        // Send is still behind this production pre-wire guard. The PID proves which process died.
                        persist(marker, Process.myPid().toString())
                        Process.killProcess(Process.myPid())
                        awaitCancellation()
                    }
                },
            )
        fixture.use {
            fixture.afterTool = { persist(executions, "executed\n", append = true) }
            open(fixture)
            val original = submit(fixture, FIRST)
            withTimeout(25_000) {
                while (fixture.storage.turns
                        .resolve(original)
                        .state !in
                    setOf("COMPLETED", "FAILED", "INTERRUPTED")
                ) {
                    delay(25)
                }
            }
            error("Fixture never reached the settled, unsent backfill")
        }
    }

    private suspend fun verify() {
        assertNotEquals(Process.myPid(), marker.readText().toInt())
        val wire = ScriptedSseWire()
        ScheduledRuntimeFixture(wire.wireClient, databaseName = DB, reopenExisting = true).use { f ->
            f.afterTool = { persist(executions, "executed\n", append = true) }
            val original =
                f.storage.turns
                    .listBySession(SESSION)
                    .single()
            assertEquals(FIRST, original.clientRequestId)
            val call = assertReceipt(f, original.id)
            val recovery = RoomTurnLifecycleStore(f.storage, SystemClock(), { UUID.randomUUID().toString() })
            recovery.recoverOnStartup()
            assertEquals(
                "INTERRUPTED",
                f.storage.turns
                    .resolve(original.id)
                    .state,
            )
            assertEquals(call, assertReceipt(f, original.id))
            assertTrue(recovery.recoverOnStartup().interruptedTurns.isEmpty())
            open(f)
            assertEquals(0, wire.callCount)
            assertEquals(1, executions.readLines().size)
            // INTERRUPTED has no FAILED-only retry button: the explicit retry is the same user input submitted anew.
            wire.scriptResponsesToolCall(WIRE_ID, "time_now", "{}")
            wire.script(sseResponse(SessionInputProtocolStreams.responsesText("New submission completed.")))
            val retry = submit(f, SECOND)
            withTimeout(25_000) {
                while (f.storage.turns
                        .resolve(retry)
                        .state !in setOf("COMPLETED", "FAILED")
                ) {
                    delay(25)
                }
            }
            assertEquals(
                "COMPLETED",
                f.storage.turns
                    .resolve(retry)
                    .state,
            )
            assertNotEquals(original.id, retry)
            assertEquals(
                SECOND,
                f.storage.turns
                    .resolve(retry)
                    .clientRequestId,
            )
            assertNotEquals(call, assertReceipt(f, retry))
            assertEquals(call, assertReceipt(f, original.id))
            assertEquals(2, wire.callCount)
            assertEquals(2, executions.readLines().size)
        }
        check(marker.delete() && executions.delete())
    }

    private suspend fun open(f: ScheduledRuntimeFixture) {
        f.ready()
        f.storage.sessionPermissionConfigs.setForSession(
            SESSION,
            SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
            100,
        )
        f.chat.openSession(SESSION)
        withTimeout(10_000) { while (f.chat.screen.value.openSessionId != SESSION) delay(25) }
    }

    private suspend fun submit(
        f: ScheduledRuntimeFixture,
        request: String,
    ): String {
        val submission = ChatSubmission(SESSION, 0, request, "Call time_now once.", emptyList())
        return (
            f.chat
                .sendSubmission(submission)
                .await()
                .outcome as ChatSubmissionOutcome.Accepted
        ).turnId
    }

    private fun assertReceipt(
        f: ScheduledRuntimeFixture,
        turn: String,
    ): String {
        val call =
            f.storage.toolCalls
                .listByTurn(turn)
                .single()
        assertEquals("time_now", call.name)
        assertEquals("COMPLETED", call.state)
        val receipt = requireNotNull(f.storage.toolResults.byToolCall(call.id))
        assertEquals("SUCCEEDED", receipt.status)
        assertTrue(
            receipt.verified &&
                !f.storage.toolResults
                    .readContent(receipt)
                    .isNullOrBlank(),
        )
        val row =
            f.storage.messages
                .byTurn(turn)
                .single { it.role == "TOOL" }
        assertTrue(requireNotNull(f.storage.messages.readContent(row)).contains("\"id\":\"$WIRE_ID\""))
        return call.id
    }

    private fun persist(
        file: File,
        text: String,
        append: Boolean = false,
    ) {
        FileOutputStream(file, append).use { output ->
            output.write(text.toByteArray())
            output.fd.sync()
        }
    }

    private companion object {
        const val DB = "tool-result-kill.db"
        const val SESSION = "bound"
        const val FIRST = "tool-result-first-request"
        const val SECOND = "tool-result-explicit-retry"
        const val WIRE_ID = "same-provider-call"
    }
}
