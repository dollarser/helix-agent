package com.hilex.app.proot

import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.HelixApplication
import com.hilex.core.agent.SubmitTurnCommand
import com.hilex.core.model.AgentMode
import com.hilex.core.model.ProviderId
import com.hilex.core.model.SafetyProfile
import com.hilex.core.model.SessionId
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.model.TurnBudgets
import com.hilex.core.policy.SessionPermissionConfig
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.UUID

/** Opt-in real provider, new synthetic session only. Credentials stay inside the normal Provider path. */
class LiveJobAwaitDeviceTest {
    @Test fun settleEarlierSyntheticFixtureExecutions(): Unit =
        runBlocking {
            assumeTrue(InstrumentationRegistry.getArguments().getString("liveJob") == "true")
            val app = ApplicationProvider.getApplicationContext<HelixApplication>()
            val c = app.appContainer

            check(c.profileStore.profile == com.hilex.core.model.SafetyProfile.ADVANCED)
            ensureInstalledRuntime(app)
            val jobs =
                DetachedJobDashboard.read(c.storage).filter {
                    it.settlementPending && c.storage.sessions
                        .resolve(it.sessionId)
                        .title == "Live original Job fixture"
                }
            jobs.forEach { job ->
                val call = requireNotNull(c.storage.toolCalls.byTurnAndCallId(job.turnId, job.callId))
                val args =
                    kotlinx.serialization.json.Json
                        .parseToJsonElement(call.argsJson)
                        as kotlinx.serialization.json.JsonObject
                val script = (args["script"] as? kotlinx.serialization.json.JsonPrimitive)?.content
                check(script?.matches(Regex("sleep 2; printf J1_LIVE_[a-f0-9]{32} > result.txt")) == true)
                ProotToolModule.performBackgroundJobAction(job, BackgroundJobAction.CANCEL) { false }
                val binding = ProotJobBindingStore(c.storage).resolveDetached(job.sessionId, job.callId)
                val client =
                    com.hilex.runtime.proot.client
                        .DetachedJobClient(app)
                withTimeout(30_000) {
                    while (client
                            .query(binding)
                            .record
                            ?.state
                            ?.isTerminal != true
                    ) {
                        delay(100)
                    }
                }
                check(
                    ProotToolModule.performBackgroundJobAction(job, BackgroundJobAction.COLLECT) { false } ==
                        BackgroundJobActionOutcome.SETTLED,
                )
            }
            InstrumentationRegistry.getInstrumentation().sendStatus(
                0,
                android.os.Bundle().apply {
                    putString("stream", "SYNTHETIC_ORIGINAL_SETTLED=${jobs.size}\n")
                },
            )
        }

    // Preserve every primary test failure; cleanup is suppressed on it, or independently fails the test.
    @Test fun realModelWaitsAndCollectsOneOriginalExecution() = runJourney(auto = false)

    @Test fun realModelAutoWaitsAndSettlesOneOriginalExecution() = runJourney(auto = true)

    @Suppress("LongMethod", "TooGenericExceptionCaught", "ThrowingExceptionFromFinally")
    private fun runJourney(auto: Boolean) =
        runBlocking {
            val args = InstrumentationRegistry.getArguments()
            assumeTrue("Owner-authorized live model inputs required", args.getString("liveJob") == "true")
            val provider = requireNotNull(args.getString("liveProviderId"))
            val model = requireNotNull(args.getString("liveModel"))
            val app = ApplicationProvider.getApplicationContext<HelixApplication>()
            val c = app.appContainer
            require(
                c.storage.providerConfigs
                    .resolve(provider)
                    .model == model,
            )

            val marker = "J1_LIVE_${UUID.randomUUID().toString().replace("-", "") }"
            val session = c.chatService.createSession("Live original Job fixture", provider, model)
            val output =
                c.storage.workspaces
                    .managedDirectory(
                        requireNotNull(c.storage.workspaces.binding(session)).workspaceId,
                    ).resolve("result.txt")
                    .toFile()
            var turn: String? = null
            var failure: Throwable? = null
            try {
                ensureInstalledRuntime(app)
                check(c.profileStore.profile == com.hilex.core.model.SafetyProfile.ADVANCED)
                check(ProotToolModule.verifyNow() is com.hilex.runtime.proot.ipc.ProotRuntimeAvailability.Verified)
                c.storage.sessionPermissionConfigs.setForSession(
                    session,
                    SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
                    System.currentTimeMillis(),
                )
                val discovery =
                    if (args.getString("liveDiscoveryExplicit") == "true") {
                        "First call tools_search with query='linux job time await', limit=8. " +
                            "Use only returned schemas on the next request. " +
                            "Each successful search REPLACES the discovery window; " +
                            "do not run separate exact searches in parallel. "
                    } else {
                        ""
                    }
                val manualInstruction =
                    "Only use tools_search, bash, time_now, jobs_await " +
                        "and code_linux_job_collect. Start exactly ONE Linux Job with script " +
                        "`sleep 2; printf $marker > result.txt`, run_in_background=true, " +
                        "leaseSeconds=20 and artifacts=[\"result.txt\"]." +
                        "  Read the time, await the ORIGINAL handle, " +
                        "collect the original result, then reply DONE. Never repeat the script. " +
                        "A start acceptance is not completion. Do not use other tools."
                val autoInstruction =
                    "Only use tools_search and bash. Start exactly ONE Linux Job " +
                        "with script `sleep 2; printf $marker > result.txt`, run_in_background=true, " +
                        "leaseSeconds=20, waitMode=AUTO, waitMillis=15000 and artifacts=[\"result.txt\"]. " +
                        "When executionComplete is true, use that original completed result and reply DONE. " +
                        "Never repeat the script or collect an already settled result."
                val instruction = discovery + if (auto) autoInstruction else manualInstruction
                turn =
                    c.agentRuntime
                        .submit(
                            SubmitTurnCommand(
                                session = SessionId(session),
                                providerId = ProviderId(provider),
                                mode = AgentMode.ACT,
                                text = instruction,
                                budgets = TurnBudgets(maxOutputTokens = 2048),
                                clientRequestId = UUID.randomUUID().toString(),
                            ),
                        ).value
                withTimeout(240_000) {
                    while (c.storage.turns
                            .resolve(requireNotNull(turn))
                            .state !in
                        setOf("COMPLETED", "FAILED", "CANCELLED", "INTERRUPTED", "NEEDS_REVIEW")
                    ) {
                        delay(200)
                    }
                }
                val record = c.storage.turns.resolve(requireNotNull(turn))
                assertEquals(record.errorCode, "COMPLETED", record.state)
                val calls = c.storage.toolCalls.listByTurn(requireNotNull(turn))
                assertTrue(calls.single { it.name == LinuxRunTool.NAME }.isDetachedBash())
                if (auto) {
                    val start = calls.single { it.name == LinuxRunTool.NAME }
                    val startArgs =
                        kotlinx.serialization.json.Json
                            .parseToJsonElement(start.argsJson)
                            as kotlinx.serialization.json.JsonObject
                    assertEquals("AUTO", (startArgs["waitMode"] as kotlinx.serialization.json.JsonPrimitive).content)
                    assertEquals("COMPLETED", start.state)
                    val body =
                        c.storage.toolResults
                            .byToolCall(start.callId)
                            ?.let(c.storage.toolResults::readContent)
                    val result =
                        kotlinx.serialization.json.Json
                            .parseToJsonElement(requireNotNull(body))
                            as kotlinx.serialization.json.JsonObject
                    assertEquals(
                        start.callId,
                        (result["originalCallId"] as kotlinx.serialization.json.JsonPrimitive).content,
                    )
                    assertEquals("true", result["executionComplete"]?.toString())
                    assertEquals("true", result["resultAvailable"]?.toString())
                    assertTrue(calls.none { it.name == DetachedJobTools.AWAIT || it.name == DetachedJobTools.COLLECT })
                } else {
                    assertManualJourney(calls)
                }
                assertEquals(marker, output.readText())
                val job = DetachedJobDashboard.read(c.storage).single { it.sessionId == session }
                assertTrue(!job.settlementPending)
                val modelCalls = c.storage.modelCalls.listByTurn(requireNotNull(turn))
                val count = modelCalls.size
                val usage = modelCalls.map { it.usage }
                InstrumentationRegistry.getInstrumentation().sendStatus(
                    0,
                    android.os.Bundle().apply {
                        val message =
                            "LIVE_JOB auto=$auto model=$model modelCalls=$count " +
                                "toolCalls=${calls.size} usage=$usage\n"
                        putString("stream", message)
                    },
                )
            } catch (error: Throwable) {
                failure = error
                throw error
            } finally {
                try {
                    turn?.let { c.chatService.stopTask(it) }
                    val jobs =
                        DetachedJobDashboard
                            .read(
                                c.storage,
                            ).filter { it.sessionId == session && it.settlementPending }
                    jobs.forEach { job ->
                        ProotToolModule.performBackgroundJobAction(job, BackgroundJobAction.CANCEL) { false }
                        val binding = ProotJobBindingStore(c.storage).resolveDetached(session, job.callId)
                        val client =
                            com.hilex.runtime.proot.client
                                .DetachedJobClient(app)
                        withTimeout(30_000) {
                            while (client
                                    .query(binding)
                                    .record
                                    ?.state
                                    ?.isTerminal != true
                            ) {
                                delay(100)
                            }
                        }
                        check(
                            ProotToolModule.performBackgroundJobAction(job, BackgroundJobAction.COLLECT) { false } ==
                                BackgroundJobActionOutcome.SETTLED,
                        )
                    }
                } catch (cleanup: Throwable) {
                    if (failure == null) throw cleanup else failure.addSuppressed(cleanup)
                } finally {
                    c.storage.sessions.archive(session, System.currentTimeMillis())
                    output.delete()
                }
            }
        }

    private fun assertManualJourney(calls: List<com.hilex.core.storage.entity.ToolCallEntity>) {
        assertTrue(calls.any { it.name == "time_now" && it.state == "COMPLETED" })
        assertTrue(calls.any { it.name == DetachedJobTools.AWAIT && it.state == "COMPLETED" })
        assertTrue(calls.any { it.name == DetachedJobTools.COLLECT && it.state == "COMPLETED" })
    }
}
