package com.hilex.app.proot

import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import com.hilex.app.HelixApplication
import com.hilex.app.MainActivity
import com.hilex.app.diagnostics.DiagnosticArchives
import com.hilex.app.diagnostics.DiagnosticFilter
import com.hilex.app.provider.ScriptedTaskModelServer
import com.hilex.app.ui.resetDeterministicUiState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.security.MessageDigest

/** Real Provider stream, AgentLoop, Dispatcher and Runtime with a local scripted model, not a real account. */
@Suppress("TooManyFunctions") // Each distinct original-execution boundary remains an independently reported test.
class JobAwaitLoopDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val app get() = ApplicationProvider.getApplicationContext<HelixApplication>()

    @Test fun loopAwaitsOriginalExecutionThenCollectsVerifiedOutput() = journey(false)

    @Test fun openManualTerminalDoesNotBlockBackgroundTimeWaitAndCollect() = journey(true)

    @Test fun autoFastJobCollectsSameOriginalResultWithoutASecondToolCall() = journey(false, auto = true, fast = true)

    @Test fun autoWaitExpiryReturnsSameHandleAndOriginalJobCanBeAwaitedAndCollected() = journey(false, auto = true)

    @Test fun autoWaitingDoesNotExtendTheApprovedExecutionLease() =
        journey(false, auto = true, fast = true, expireLease = true)

    @Test fun userBackgroundReleaseKeepsTheSameJobAndRepeatedReleaseDoesNotReplay() =
        journey(false, auto = true, releaseWait = true)

    // One lifecycle joins each Runtime case with binding/hash checks and scoped cleanup.
    @Suppress("LongMethod", "CyclomaticComplexMethod")
    private fun journey(
        withTerminal: Boolean,
        auto: Boolean = false,
        fast: Boolean = false,
        expireLease: Boolean = false,
        releaseWait: Boolean = false,
    ): Unit =
        runBlocking {
            compose.resetDeterministicUiState()
            ScriptedTaskModelServer().use { server ->
                server.start()
                val fixture = DetachedGoalFixture(app, server)
                var terminalId: String? = null
                try {
                    fixture.prepare()
                    if (withTerminal) {
                        terminalId = requireNotNull(fixture.container.manualTerminal).start(".", 60_000).sessionId
                    }
                    fixture.submitAwaitJourney(auto, fast, expireLease, releaseWait)
                    if (releaseWait) {
                        compose.waitUntil(30_000) {
                            ProotToolModule.backgroundJobs(fixture.storage).any {
                                it.sessionId == fixture.session && it.canReleaseLaunchWait
                            }
                        }
                        val waiting =
                            ProotToolModule.backgroundJobs(fixture.storage).single {
                                it.sessionId == fixture.session
                            }
                        assertEquals(
                            BackgroundJobActionOutcome.WAIT_STOPPED,
                            ProotToolModule.performBackgroundJobAction(
                                waiting,
                                BackgroundJobAction.BACKGROUND,
                            ) { false },
                        )
                        compose.waitUntil(10_000) {
                            ProotToolModule.backgroundJobs(fixture.storage).none {
                                it.sessionId == fixture.session && it.canReleaseLaunchWait
                            }
                        }
                        assertEquals(
                            BackgroundJobActionOutcome.NOT_WAITING,
                            ProotToolModule.performBackgroundJobAction(
                                waiting,
                                BackgroundJobAction.BACKGROUND,
                            ) { false },
                        )
                    }
                    compose.waitUntil(60_000) {
                        fixture.storage.turns
                            .resolve(fixture.turn)
                            .state in
                            setOf("COMPLETED", "FAILED", "CANCELLED", "NEEDS_REVIEW", "INTERRUPTED")
                    }
                    assertEquals(
                        "COMPLETED",
                        fixture.storage.turns
                            .resolve(fixture.turn)
                            .state,
                    )
                    val allCalls = fixture.storage.toolCalls.listByTurn(fixture.turn)
                    assertEquals(
                        if (fast) 1 else 4,
                        allCalls.count {
                            it.name == "tools_search" &&
                                it.state == "COMPLETED"
                        },
                    )
                    val calls = allCalls.filter { it.name != "tools_search" }
                    assertEquals(
                        if (fast) {
                            listOf(DetachedJobTools.START)
                        } else {
                            listOf(DetachedJobTools.START, "time_now", DetachedJobTools.AWAIT, DetachedJobTools.COLLECT)
                        },
                        calls.map { it.name },
                    )
                    assertTrue(calls.all { it.state == "COMPLETED" })
                    assertEquals(
                        1,
                        fixture.storage.turns
                            .listBySession(fixture.session)
                            .size,
                    )
                    if (expireLease) {
                        assertFalse(fixture.output.exists())
                    } else {
                        assertEquals(sha256("await-result".toByteArray()), sha256(fixture.output.readBytes()))
                    }
                    val job = DetachedJobDashboard.read(fixture.storage).single { it.sessionId == fixture.session }
                    assertFalse(job.settlementPending)
                    if (!fast) assertObservationContext(fixture, calls.first().callId, server)
                    if (auto) {
                        val body =
                            fixture.storage.toolResults
                                .byToolCall(calls.first().callId)
                                ?.let(fixture.storage.toolResults::readContent)
                        val result =
                            kotlinx.serialization.json.Json
                                .parseToJsonElement(requireNotNull(body))
                                as kotlinx.serialization.json.JsonObject
                        assertEquals(
                            calls.first().callId,
                            result["originalCallId"]
                                ?.let {
                                    it as kotlinx.serialization.json.JsonPrimitive
                                }?.content,
                        )
                        assertEquals(fast.toString(), result["executionComplete"]?.toString())
                        if (expireLease) {
                            assertEquals("\"TIMED_OUT\"", result["state"]?.toString())
                            assertEquals("false", result["resultAvailable"]?.toString())
                        }
                        val prepared = requireNotNull(fixture.storage.runtimeJobs.proot(calls.first().callId))
                        assertEquals(fixture.turn, prepared.turnId)
                    }
                    terminalId?.let { id ->
                        assertFalse(requireNotNull(fixture.container.manualTerminal).query(id).canSettle)
                    }
                } finally {
                    try {
                        cleanupJob(fixture)
                    } finally {
                        try {
                            closeTerminal(fixture, terminalId)
                        } finally {
                            fixture.close()
                        }
                    }
                }
            }
        }

    private suspend fun closeTerminal(
        fixture: DetachedGoalFixture,
        id: String?,
    ) {
        if (id == null) return
        val terminal = requireNotNull(fixture.container.manualTerminal)
        terminal.stop(id)
        kotlinx.coroutines.withTimeout(30_000) {
            while (!terminal.query(id).canSettle) kotlinx.coroutines.delay(100)
        }
        terminal.settle(id)
    }

    private fun assertObservationContext(
        fixture: DetachedGoalFixture,
        originalCallId: String,
        server: ScriptedTaskModelServer,
    ) {
        val observations =
            fixture.storage.jobObservations.recent(
                fixture.session,
                64,
            )
        assertTrue(observations.isNotEmpty())
        val modelCalls =
            fixture.storage.modelCalls
                .listByTurn(fixture.turn)
                .map { it.id }
                .toSet()
        val observedIds = observations.map { it.id }.toSet()
        val received = observedIds.intersect(server.receivedJobRefs)
        assertTrue("No persisted job observation reached the provider request", received.isNotEmpty())
        var found = false
        val gaps =
            DiagnosticArchives.export(
                DiagnosticFilter(
                    event = "context.job_observations",
                    sessionId = fixture.session,
                    turnId = fixture.turn,
                ),
            ) { line ->
                val event = org.json.JSONObject(line)
                val references = org.json.JSONObject(event.getString("body")).getJSONArray("references")
                val matchesRequest = (0 until references.length()).any { references.getString(it) in received }
                if (matchesRequest && event.getString("modelCallId") in modelCalls) {
                    found = true
                }
            }
        assertTrue(gaps.isEmpty())
        assertTrue("No model call referenced a persisted job observation", found)
        val binding = ProotJobBindingStore(fixture.storage).resolveDetached(fixture.session, originalCallId)
        org.junit.Assert.assertThrows(IllegalStateException::class.java) {
            ProotJobBindingStore(fixture.storage).resolveDetached("fork", binding.toolCallId)
        }
    }

    private suspend fun cleanupJob(fixture: DetachedGoalFixture) {
        // Never replay a failed fixture command or delete unresolved original execution evidence.
        if (fixture.turn.isEmpty()) return
        fixture.container.chatService.stopTask(fixture.turn)
        val jobs = DetachedJobDashboard.read(fixture.storage).filter { it.sessionId == fixture.session }
        jobs.filter { it.settlementPending }.forEach { job ->
            ProotToolModule.performBackgroundJobAction(job, BackgroundJobAction.CANCEL) { false }
            val binding = ProotJobBindingStore(fixture.storage).resolveDetached(job.sessionId, job.callId)
            val client =
                com.hilex.runtime.proot.client
                    .DetachedJobClient(app)
            compose.waitUntil(30_000) {
                client
                    .query(binding)
                    .record
                    ?.state
                    ?.isTerminal == true
            }
            val result = ProotToolModule.performBackgroundJobAction(job, BackgroundJobAction.COLLECT) { false }
            check(result == BackgroundJobActionOutcome.SETTLED)
        }
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
