package com.hilex.app.chat

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.hilex.app.agent.ContextCompaction
import com.hilex.app.agent.ContextHistory
import com.hilex.app.agent.TurnStartSpec
import com.hilex.app.infrastructure.agent.createRoomTurnEngine
import com.hilex.app.test.bindFixtureLifecycle
import com.hilex.app.test.fixtureAdmissionCommand
import com.hilex.app.test.settleFixtureTerminal
import com.hilex.app.test.startFixtureTurn
import com.hilex.core.agent.GoalWakeReason
import com.hilex.core.agent.ModelStreamTerminal
import com.hilex.core.agent.RunControlConfig
import com.hilex.core.agent.runtime.TurnEngine
import com.hilex.core.agent.turn.TurnAdmissionResult
import com.hilex.core.agent.turn.TurnRoundCoordinator
import com.hilex.core.model.AgentMode
import com.hilex.core.model.Clock
import com.hilex.core.model.GoalBudgets
import com.hilex.core.model.ReasoningEffort
import com.hilex.core.model.TurnBudgets
import com.hilex.core.model.TurnState
import com.hilex.core.storage.HelixStorage
import com.hilex.core.storage.content.ContentRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.Instant
import java.util.UUID

class MessageRevisionDeviceTest {
    @Test fun revisionExcludesOldAnswerToolsAndSummaryButRetainsAuditAndLateResults() =
        fixture { storage ->
            storage.messages.append("prefix", "s", null, "USER", "TEXT", "keep prefix")
            val old = start(storage, "old", "wrong input")
            storage.messages.append("answer", "s", "old", "ASSISTANT", "TEXT", "wrong answer")
            storage.messages.append("tool", "s", "old", "TOOL", "TOOL_RESULT", "old tool result")
            storage.messages.append(
                "summary",
                "s",
                "old",
                "ASSISTANT",
                ContextCompaction.KIND,
                """{"coveredThrough":3,"summary":"wrong summary"}""",
            )
            old.settleFixtureTerminal(ModelStreamTerminal(TurnState.COMPLETED, null))
            val target = storage.messages.latestUser("s")!!.id
            start(
                storage,
                "edit",
                "correct input",
                target,
            ).settleFixtureTerminal(ModelStreamTerminal(TurnState.COMPLETED, null))
            storage.messages.append("late", "s", "old", "TOOL", "TOOL_RESULT", "late old result")
            val history = ContextHistory.load(storage, "s")
            assertNull(history.checkpoint)
            assertEquals(listOf("keep prefix", "correct input"), history.rows.map { storage.messages.readContent(it) })
            assertEquals("edit", storage.messages.resolve("late").supersededBy)
            assertEquals("wrong answer", storage.messages.readContent(storage.messages.resolve("answer")))
            assertEquals(2, storage.turns.listBySession("s").size)
            assertEquals(1, storage.sessions.list().size)
            assertTrue(
                storage.sessionSearch
                    .search("wrong input")
                    .hits
                    .isEmpty(),
            )
            assertTrue(
                storage.sessionSearch
                    .search("correct input")
                    .hits
                    .isNotEmpty(),
            )
            val reply = storage.messages.append("reply", "s", "edit", "ASSISTANT", "TEXT", "new reply")
            SessionFork(storage).create("s", reply.id, "branch", "Revised branch", 2)
            assertEquals(
                listOf("keep prefix", "correct input", "new reply"),
                storage.messages
                    .listBySession("branch")
                    .filter { it.kind == "TEXT" }
                    .map { storage.messages.readContent(it) },
            )
            assertTrue(storage.turns.listBySession("branch").isEmpty())
        }

    @Test fun earlierTargetCanBeRevisedButBusyStaleContentAndSupersededTargetsCannot() =
        fixture { storage ->
            val running = start(storage, "old", "original")
            val target = storage.messages.latestUser("s")!!.id
            // A busy session is refused by admission (Blocked result), not by a thrown exception.
            assertTrue(admit(storage, "blocked", "edit", target) is TurnAdmissionResult.Blocked)
            assertEquals(listOf("old"), storage.turns.listBySession("s").map { it.id })
            running.settleFixtureTerminal(ModelStreamTerminal(TurnState.CANCELLED, null))
            start(storage, "next", "new latest").settleFixtureTerminal(ModelStreamTerminal(TurnState.COMPLETED, null))
            assertThrows(IllegalArgumentException::class.java) {
                admit(storage, "stale", "edit", target, expectedVersion = "0".repeat(64))
            }
            assertEquals(
                listOf("original", "new latest"),
                storage.messages.listBySession("s").map { storage.messages.readContent(it) },
            )
            assertTrue(storage.messages.allRevisions("s").all { it.supersededBy == null })
            assertNull(storage.turns.find("stale"))
            start(
                storage,
                "revision",
                "edit",
                target,
            ).settleFixtureTerminal(ModelStreamTerminal(TurnState.COMPLETED, null))
            assertEquals("edit", storage.messages.readContent(storage.messages.listBySession("s").single()))
            assertThrows(IllegalArgumentException::class.java) { admit(storage, "superseded", "edit", target) }
            assertEquals(
                setOf("old", "next", "revision"),
                storage.turns
                    .listBySession("s")
                    .map { it.id }
                    .toSet(),
            )
        }

    @Test fun failedAtomicTurnCreationRollsBackSupersedingAndRepeatedRevisionsKeepPrefix() =
        fixture { storage ->
            start(storage, "old", "original").settleFixtureTerminal(ModelStreamTerminal(TurnState.COMPLETED, null))
            val target = storage.messages.latestUser("s")!!.id
            assertThrows(Exception::class.java) {
                startFixtureTurn(
                    storage,
                    testClock,
                    { "new-message" },
                    TurnStartSpec(
                        "s",
                        "broken",
                        "model-old",
                        "snapshot",
                        "edit",
                        clientRequestId = "broken",
                        revisedMessageId = target,
                    ),
                )
            }
            assertEquals("original", storage.messages.readContent(storage.messages.latestUser("s")!!))
            assertEquals(1, storage.turns.listBySession("s").size)
            val first = start(storage, "edit1", "first revision", target)
            first.settleFixtureTerminal(ModelStreamTerminal(TurnState.COMPLETED, null))
            val last = start(storage, "edit2", "second revision", storage.messages.latestUser("s")!!.id)
            last.settleFixtureTerminal(ModelStreamTerminal(TurnState.COMPLETED, null))
            val bodies = ContextHistory.load(storage, "s").rows.map { storage.messages.readContent(it) }
            assertEquals(listOf("second revision"), bodies)
            assertEquals(3, storage.messages.allRevisions("s").size)
        }

    /**
     * REVISE is an admission concern (HXA-220 moved history mutation out of `TurnRoundCoordinator.start`,
     * which now only creates the Turn row). The fixture must therefore go through `TurnAdmission`
     * for a revision to take effect at all.
     */
    private fun start(
        storage: HelixStorage,
        id: String,
        text: String,
        target: String? = null,
    ): TurnRoundCoordinator =
        (
            admit(storage, id, text, target) as TurnAdmissionResult.Started
        ).turn.coordinator.also { kotlinx.coroutines.runBlocking { it.beginModelStream() } }

    private fun admit(
        storage: HelixStorage,
        id: String,
        text: String,
        target: String? = null,
        expectedVersion: String? =
            target?.let { id ->
                storage.messages
                    .resolve(id)
                    .contentRef
                    ?.let { ContentRef.parse(it).sha256 }
                    .orEmpty()
            },
    ): TurnAdmissionResult {
        val engine =
            createRoomTurnEngine(storage, testClock, idGenerator = {
                UUID.randomUUID().toString()
            })
        return engine
            .admit(
                fixtureAdmissionCommand(
                    TurnStartSpec(
                        sessionId = "s",
                        turnId = id,
                        firstModelCallId = "model-$id",
                        providerSnapshot = "snapshot",
                        userText = text,
                        clientRequestId = id,
                        revisedMessageId = target,
                        revisionContentVersion = expectedVersion,
                    ),
                    control = control,
                    wakeReason = GoalWakeReason.USER_OPEN,
                    providerId = "provider",
                    modelId = "model",
                ),
            ).bindFixtureLifecycle(engine)
    }

    private val control =
        RunControlConfig(
            mode = AgentMode.CHAT,
            chatToolsEnabled = true,
            budgets = TurnBudgets(maxOutputTokens = 2_000),
            reasoning = ReasoningEffort.LOW,
            goalBudgets = GoalBudgets(maxGoalRounds = 256),
        )

    private val testClock =
        object : Clock {
            override fun now(): Instant = Instant.ofEpochMilli(1000)
        }

    private fun fixture(block: (HelixStorage) -> Unit) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "revision-${UUID.randomUUID()}.db"
        val root = File(context.filesDir, name)
        val storage = HelixStorage.open(context, name, root)
        try {
            com.hilex.app.test
                .seedFixtureProvider(storage, "provider", "model")
            storage.sessions.create("s", "Revision", "provider", "model", 1)
            block(storage)
        } finally {
            storage.close()
            context.deleteDatabase(name)
            root.deleteRecursively()
        }
    }
}
