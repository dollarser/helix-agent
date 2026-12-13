package com.hilex.app.chat

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.hilex.app.HelixApplication
import com.hilex.app.agent.TurnStartSpec
import com.hilex.app.diagnostics.DiagnosticArchives
import com.hilex.app.diagnostics.DiagnosticFilter
import com.hilex.app.infrastructure.agent.AutomaticRecoverySettlement
import com.hilex.app.infrastructure.agent.ProviderSubmissionSnapshots
import com.hilex.app.infrastructure.agent.RoomTurnLifecycleStore
import com.hilex.app.infrastructure.agent.createRoomTurnEngine
import com.hilex.app.provider.BuiltInModel
import com.hilex.app.scheduled.ScheduledRuntimeFixture
import com.hilex.app.test.assertReadOnlyRecoverySuccessors
import com.hilex.app.test.discoverFixtureTool
import com.hilex.app.test.fixtureAdmissionCommand
import com.hilex.core.agent.BufferedModelToolCall
import com.hilex.core.agent.GoalWakeReason
import com.hilex.core.agent.LocalToolCallBatch
import com.hilex.core.agent.RunControlConfig
import com.hilex.core.agent.turn.TurnAdmissionResult
import com.hilex.core.agent.turn.TurnRoundCoordinator
import com.hilex.core.agent.turn.TurnStopSource
import com.hilex.core.model.AgentMode
import com.hilex.core.model.Clock
import com.hilex.core.model.CompactManifestCodec
import com.hilex.core.model.ExposedToolBinding
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.model.TurnBudgets
import com.hilex.core.model.TurnState
import com.hilex.core.model.input.InputConfiguration
import com.hilex.core.model.input.InputRecoveryValidation
import com.hilex.core.model.input.SessionInputDelivery
import com.hilex.core.model.input.SessionInputSpec
import com.hilex.core.policy.SessionPermissionConfig
import com.hilex.core.storage.HelixStorage
import com.hilex.core.storage.RoomInputRecoveryStore
import com.hilex.core.storage.repository.SessionInputState
import com.hilex.core.storage.repository.ToolCallOrigin
import com.hilex.core.workspace.ScopeRootResolver
import com.hilex.core.workspace.WorkspaceArtifactStore
import com.hilex.feature.conversation.application.recovery.AutomaticInputRecovery
import com.hilex.feature.conversation.application.recovery.AutomaticTurnRecovery
import com.hilex.feature.conversation.application.recovery.RecoveryDisposition
import com.hilex.tools.files.ReadTool
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.Instant
import java.util.UUID

class AutomaticRecoveryPersistenceDeviceTest {
    private val clock =
        object : Clock {
            override fun now(): Instant = Instant.ofEpochMilli(100)
        }

    @Test fun queueRecoveryIsDurableAcrossCoordinatorRecreation() =
        runBlocking {
            withStorage { storage ->
                storage.sessionInputs.accept(input())
                storage.sessionInputs.parkSessionInputs("session", "PROCESS_INTERRUPTED", 2)
                var checks = 0

                fun recovery() =
                    AutomaticInputRecovery(RoomInputRecoveryStore(storage, Any()), clock, {
                        checks++
                        InputRecoveryValidation.Ready
                    }, { "Ended" })
                recovery().recover("session")
                assertEquals(SessionInputState.PENDING, storage.sessionInputs.get("input")?.state)
                storage.sessionInputs.parkSessionInputs("session", "INPUT_DELIVERY_FAILED", 3)
                recovery().recover("session")
                recovery().recover("session")
                assertEquals(1, checks)
                val failed = requireNotNull(storage.sessionInputs.get("input"))
                assertEquals(SessionInputState.FAILED, failed.state)
                assertEquals("Original request", storage.sessionInputs.readText(failed))
                assertEquals(1, storage.messages.listBySession("session").count { it.kind == "INPUT_RECOVERY_NOTICE" })
            }
        }

    @Test fun startupWakeCandidatesKeepPendingAndParkedInputsWithoutWakingSettledOrArchivedHistory() =
        runBlocking {
            withStorage { storage ->
                assertTrue(storage.sessionInputs.sessionsWithPending().isEmpty())
                for (id in listOf("parked", "withdrawn", "failed", "archived", "empty")) {
                    storage.sessions.create(id, "Synthetic $id", null, null, 0)
                }
                for (id in listOf("session", "parked", "withdrawn", "failed", "archived")) {
                    storage.sessionInputs.accept(input().copy(inputId = "$id-input", sessionId = id))
                }
                storage.sessionInputs.accept(input().copy(inputId = "second-input"))
                storage.sessionInputs.parkSessionInputs("parked", "PROCESS_INTERRUPTED", 2)
                assertTrue(storage.sessionInputs.withdrawPending("withdrawn-input", 0, 2))
                assertTrue(storage.sessionInputs.failPending("failed-input", 0, "SYNTHETIC_FAILURE", 2))
                storage.sessions.archive("archived", 2)
                assertEquals(listOf("parked", "session"), storage.sessionInputs.sessionsWithPending())
                storage.sessions.restore("archived")
                assertEquals(listOf("archived", "parked", "session"), storage.sessionInputs.sessionsWithPending())
                storage.sessionInputs.parkSessionInputs("session", "USER_STOP", 3)
                // Candidate selection does not grant execution: stopped and attention states stay parked.
                assertEquals(listOf("archived", "parked", "session"), storage.sessionInputs.sessionsWithPending())
                assertEquals(SessionInputState.NEEDS_ATTENTION, storage.sessionInputs.get("second-input")?.state)
            }
        }

    @Test fun userStopDoesNotReleaseParkedInputs() =
        runBlocking {
            withStorage { storage ->
                storage.sessionInputs.accept(input())
                storage.sessionInputs.parkSessionInputs("session", "PROCESS_INTERRUPTED", 2)
                val turn = storage.turns.start("stopped", "session", 1)
                storage.turns.updateState(turn, TurnState.INTERRUPTED, 0, 2, "USER_STOP")
                AutomaticInputRecovery(RoomInputRecoveryStore(storage, Any()), clock, {
                    error("must not revalidate after Stop")
                }, { "Ended" })
                    .recover("session")
                assertEquals(SessionInputState.NEEDS_ATTENTION, storage.sessionInputs.get("input")?.state)
            }
        }

    @Test fun stopDuringInputRevalidationCannotResumeOrFailTheParkedInput() =
        runBlocking {
            withStorage { storage ->
                val turn = storage.turns.start("parent", "session", 1)
                storage.turns.updateState(turn, TurnState.INTERRUPTED, 0, 2, null)
                storage.sessionInputs.accept(input())
                storage.sessionInputs.parkSessionInputs("session", "PROCESS_INTERRUPTED", 2)
                val before = requireNotNull(storage.sessionInputs.get("input"))
                val engine = createRoomTurnEngine(storage, clock, idGenerator = { UUID.randomUUID().toString() })
                AutomaticInputRecovery(RoomInputRecoveryStore(storage, engine.executionGate), clock, {
                    engine.requestCancel("parent", "session", false, false, "USER_STOP", TurnStopSource.RUNTIME_COMMAND)
                    InputRecoveryValidation.Ready
                }, { "Ended" }).recover("session")
                assertEquals("USER_STOP", storage.turns.resolve("parent").errorCode)
                assertEquals(before, storage.sessionInputs.get("input"))
                assertTrue(storage.messages.listBySession("session").isEmpty())
            }
        }

    @Test fun inputEditDuringRevalidationCannotBeFailedUsingItsNewRevision() =
        runBlocking {
            withStorage { storage ->
                storage.sessionInputs.accept(input())
                storage.sessionInputs.parkSessionInputs("session", "PROCESS_INTERRUPTED", 2)
                val original = requireNotNull(storage.sessionInputs.get("input"))
                AutomaticInputRecovery(RoomInputRecoveryStore(storage, Any()), clock, {
                    assertTrue(
                        storage.sessionInputs.editPending(
                            "input",
                            original.revision,
                            input().copy(revision = original.revision + 1, text = "User replacement"),
                        ),
                    )
                    InputRecoveryValidation.AttachmentChanged
                }, { "Ended" }).recover("session")
                val current = requireNotNull(storage.sessionInputs.get("input"))
                assertEquals(original.revision + 1, current.revision)
                assertEquals(SessionInputState.NEEDS_ATTENTION, current.state)
                assertEquals("User replacement", storage.sessionInputs.readText(current))
                assertTrue(storage.messages.listBySession("session").isEmpty())
            }
        }

    @Test fun archivedSessionDuringRevalidationCannotResumeOrFailItsInput() =
        runBlocking {
            withStorage { storage ->
                storage.sessionInputs.accept(input())
                storage.sessionInputs.parkSessionInputs("session", "PROCESS_INTERRUPTED", 2)
                val before = storage.sessionInputs.get("input")
                AutomaticInputRecovery(RoomInputRecoveryStore(storage, Any()), clock, {
                    storage.sessions.archive("session", 3)
                    InputRecoveryValidation.Ready
                }, { "Ended" }).recover("session")
                assertEquals(before, storage.sessionInputs.get("input"))
                assertTrue(storage.messages.listBySession("session").isEmpty())
            }
        }

    @Test fun missingRuntimeEndsOnceWithoutModelOrExecutorReplay() =
        runBlocking {
            withStorage { storage ->
                val turn = storage.turns.start("parent", "session", 1)
                storage.turns.updateState(turn, TurnState.INTERRUPTED, 0, 2, null)
                val settlement = AutomaticRecoverySettlement(storage, clock)
                val recovery =
                    AutomaticTurnRecovery(
                        com.hilex.app.infrastructure.agent
                            .RoomTurnRecoveryStore(storage, Any(), settlement::finish),
                        clock,
                        { _, snapshot ->
                            org.junit.Assert.assertNull(snapshot)
                            RecoveryDisposition.UNAVAILABLE
                        },
                        { throw it },
                    )
                recovery.recover("parent")
                DiagnosticArchives.clear(DiagnosticFilter(turnId = "parent"))
                val ended = storage.turns.resolve("parent")
                recovery.recover("parent")
                assertEquals(ended, storage.turns.resolve("parent"))
                assertEquals(1, storage.turns.listBySession("session").size)
                assertEquals(
                    1,
                    storage.messages.listBySession("session").count {
                        it.kind ==
                            com.hilex.core.agent.TurnInterruptionNotice.KIND
                    },
                )
                assertTrue(ended.recoveryClaimedAt != null && ended.recoveryEndedReason != null)
            }
        }

    @Test fun stopDuringUnknownPersistsWithoutPretendingEffectsWereCancelled() =
        runBlocking {
            withStorage { storage ->
                var turn = storage.turns.start("unknown", "session", 1)
                listOf(
                    TurnState.BUILDING_CONTEXT,
                    TurnState.WAITING_MODEL,
                    TurnState.RECEIVING_MODEL,
                    TurnState.RUNNING_TOOL,
                    TurnState.NEEDS_REVIEW,
                ).forEach {
                    turn = storage.turns.updateState(turn, it, 0, null, null)
                }
                val engine =
                    createRoomTurnEngine(storage, clock, idGenerator = {
                        UUID.randomUUID().toString()
                    })
                engine.requestCancel(turn.id, "session", false, false, "USER_STOP", TurnStopSource.RUNTIME_COMMAND)
                val stopped = storage.turns.resolve(turn.id)
                assertEquals("NEEDS_REVIEW", stopped.state)
                assertEquals("USER_STOP", stopped.errorCode)
                AutomaticRecoverySettlement(storage, clock).finish(turn.id, "RECOVERY_INSPECTION_FINISHED", true)
                assertEquals(
                    0,
                    storage.messages.byTurn(turn.id).count {
                        it.kind == com.hilex.core.agent.TurnInterruptionNotice.KIND
                    },
                )
                assertTrue(
                    !com.hilex.app.infrastructure.agent.AutomaticRecoveryPolicy
                        .eligible(stopped),
                )
            }
        }

    @Test fun phoneScriptTimeoutKeepsOriginalReceiptsWithoutAChildModel() =
        runBlocking {
            val wire = ScriptedSseWire()
            ScheduledRuntimeFixture(wire.wireClient).use { f ->
                f.ready()
                val childArgs = """{"access":"native","code":"return {m: native.android.context}"}"""
                val args =
                    org.json
                        .JSONObject()
                        .put("access", "native")
                        .put("code", "const c=await hilex.call('code_javascript_run',$childArgs); return c")
                        .toString()
                seedReview(f, "code_javascript_run", args)
                val storage = f.storage
                storage.toolCalls.append("inner", "parent", "inner", "code_javascript_run", "1", childArgs, "CANCELLED")
                val outer =
                    storage.toolResults.append(
                        "outer-result",
                        "outer",
                        "NEEDS_REVIEW",
                        """{"status":"SCRIPT_CHILD_REQUIRES_REVIEW","childCallIds":["inner"],""" +
                            """"scriptOutcome":"TIMEOUT"}""",
                        null,
                    )
                val inner =
                    storage.toolResults.append(
                        "inner-result",
                        "inner",
                        "CANCELLED",
                        "Cancelled before execution began.",
                        null,
                    )
                f.chat.onRecoveryCompleted()
                awaitRecovery(f)
                assertEquals("RECOVERY_HOST_FINISHED", storage.turns.resolve("parent").errorCode)
                assertEquals(listOf("parent"), storage.turns.listBySession("bound").map { it.id })
                assertEquals(listOf("original-model"), storage.modelCalls.listByTurn("parent").map { it.id })
                assertEquals(0, wire.callCount)
                assertEquals(outer, storage.toolResults.byToolCall("outer"))
                assertEquals(inner, storage.toolResults.byToolCall("inner"))
                assertEquals(listOf("outer"), storage.toolCallReviews.unresolvedToolCallIds("parent"))
            }
        }

    @Test fun interruptedMoveInspectsDestinationAndReturnsReadReceiptToTheChildModel() =
        runBlocking {
            val wire = ScriptedSseWire()
            ScheduledRuntimeFixture(wire.wireClient).use { f ->
                f.ready()
                val storage = f.storage
                val root = requireNotNull(storage.workspaces.binding("bound")).workspaceId
                val files = WorkspaceArtifactStore(ScopeRootResolver { id -> storage.workspaces.managedDirectory(id) })
                files.ensureLayout(root)
                val destination = "scope:$root:work/moved.txt"
                val receipt = "move-receipt-${UUID.randomUUID()}"
                storage.workspaces
                    .managedDirectory(root)
                    .resolve("work/moved.txt")
                    .toFile()
                    .writeText(receipt)
                f.pipeline.registry.register(ReadTool.descriptor(), ReadTool.executor(files))
                discoverFixtureTool(f.pipeline, "bound", "read")
                wire.scriptResponsesToolCall("inspection-read", "read", """{"path":"$destination"}""")
                wire.script(
                    sseResponse(
                        SessionInputProtocolStreams.responsesText(
                            "Read the destination; the original move remains unconfirmed.",
                        ),
                    ),
                )
                seedReview(
                    f,
                    "files_move",
                    """{"source":"scope:$root:work/original.txt","destination":"$destination"}""",
                )
                f.chat.onRecoveryCompleted()
                awaitRecovery(f)
                val child = storage.turns.listBySession("bound").single { it.recoveryFromTurnId == "parent" }
                assertEquals("COMPLETED", child.state)
                assertReadOnlyRecoverySuccessors(storage, storage.turns.resolve("parent"))
                assertEquals(listOf("COMPLETED", "COMPLETED"), storage.modelCalls.listByTurn(child.id).map { it.state })
                val read = storage.toolCalls.listByTurn(child.id).single()
                assertEquals("read", read.name)
                assertEquals(destination, org.json.JSONObject(read.argsJson).getString("path"))
                val result = requireNotNull(storage.toolResults.byToolCall(read.id))
                assertTrue(result.verified && result.status == "SUCCEEDED")
                assertTrue(
                    storage.toolResults
                        .readContent(result)
                        .orEmpty()
                        .contains(receipt),
                )
                assertReadOnWire(wire, destination, receipt)
                assertEquals(listOf("outer"), storage.toolCallReviews.unresolvedToolCallIds("parent"))
                assertEquals(listOf("files_move"), storage.toolCalls.listByTurn("parent").map { it.name })
            }
        }

    private fun assertReadOnWire(
        wire: ScriptedSseWire,
        destination: String,
        receipt: String,
    ) {
        assertEquals(2, wire.callCount)
        val prompt = org.json.JSONObject(wire.allBodies.first()).getJSONArray("input")
        assertTrue(
            (0 until prompt.length()).any {
                val text = prompt.getJSONObject(it).optString("content")
                text.contains("readOnlyTargets") && text.contains(destination)
            },
        )
        assertTrue(!wire.allBodies.first().contains(receipt))
        val backfill = org.json.JSONObject(wire.lastRequestBody).getJSONArray("input")
        assertTrue(
            (0 until backfill.length()).map(backfill::getJSONObject).any {
                it.optString("type") == "function_call_output" && it.optString("call_id") == "inspection-read" &&
                    it.optString("output").contains(receipt)
            },
        )
    }

    private suspend fun awaitRecovery(f: ScheduledRuntimeFixture) {
        withTimeout(15_000) {
            while (f.storage.turns
                    .resolve("parent")
                    .recoveryEndedReason == null
            ) {
                delay(20)
            }
        }
    }

    /** Seed the original model/tool boundary only; recovery uses the real ChatService, Room and scripted wire. */
    private suspend fun seedReview(
        f: ScheduledRuntimeFixture,
        tool: String,
        args: String,
    ) {
        val storage = f.storage
        val app = ApplicationProvider.getApplicationContext<HelixApplication>()
        val binding =
            requireNotNull(
                app.appContainer.toolPipeline.registry
                    .resolveLatestBinding(tool),
            ).ref
        val round = admitOriginal(f)
        val manifest =
            CompactManifestCodec.bounded(
                "original-model",
                100,
                messages = emptyList(),
                inputIds = emptyList(),
                tools = listOf(ExposedToolBinding(tool, binding)),
            )
        storage.modelCalls.recordRequestManifest("original-model", CompactManifestCodec.encodeCompact(manifest))
        storage.workspaces.recordRequest("original-model", requireNotNull(storage.workspaces.binding("bound")))
        round.beginModelStream()
        round.beginToolBatch(listOf("outer"))
        val batch = LocalToolCallBatch(listOf(BufferedModelToolCall("provider-outer", tool, args))) { "outer" }
        round.commitModelToolStep(
            ChatToolMessageEncoder {
                res,
                values,
                ->
                app.getString(res, *values)
            }.assistantToolStepJson(batch),
        )
        storage.toolCalls.append(
            "outer",
            "parent",
            "outer",
            tool,
            "1",
            args,
            "NEEDS_REVIEW",
            origin = ToolCallOrigin("original-model", 0),
        )
        storage.turns.updateState(storage.turns.resolve("parent"), TurnState.NEEDS_REVIEW, 1, null, null)
    }

    private suspend fun admitOriginal(f: ScheduledRuntimeFixture): TurnRoundCoordinator {
        val storage = f.storage
        storage.sessionPermissionConfigs.setForSession(
            "bound",
            SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
            100,
        )
        val provider = BuiltInModel.PROVIDER_ID
        val model = BuiltInModel.MODEL_ID
        val snapshot = ProviderSubmissionSnapshots(f.providers).capture(provider, model)
        val admission =
            RoomTurnLifecycleStore(storage, clock, { UUID.randomUUID().toString() }).admit(
                fixtureAdmissionCommand(
                    TurnStartSpec("bound", "parent", "original-model", snapshot.encoded, "Original task"),
                    RunControlConfig(AgentMode.ACT, true, TurnBudgets(4096)),
                    GoalWakeReason.USER_OPEN,
                    provider,
                    model,
                ),
            ) as TurnAdmissionResult.Started
        return admission.turn.coordinator
    }

    private fun input() =
        SessionInputSpec(
            "input",
            "session",
            SessionInputDelivery.QUEUE,
            null,
            0,
            "Original request",
            emptyList(),
            InputConfiguration("provider", "model", "ACT", "config"),
            1,
        )

    private suspend fun withStorage(block: suspend (HelixStorage) -> Unit) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "automatic-recovery-${UUID.randomUUID()}.db"
        val directory = File(context.cacheDir, name)
        val storage = HelixStorage.open(context, name, File(directory, "content"))
        try {
            storage.sessions.create("session", "Recovery", null, null, 0)
            block(storage)
        } finally {
            storage.close()
            context.deleteDatabase(name)
            directory.deleteRecursively()
        }
    }
}
