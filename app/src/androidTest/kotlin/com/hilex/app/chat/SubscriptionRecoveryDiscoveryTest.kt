package com.hilex.app.chat

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.hilex.app.infrastructure.chat.RoomRecoveryObservationStore
import com.hilex.core.model.TurnState
import com.hilex.core.storage.HelixStorage
import com.hilex.core.storage.entity.SubscriptionJobEntity
import com.hilex.feature.conversation.application.recovery.subscriptionRecoveriesFor
import com.hilex.feature.conversation.presentation.SubscriptionRecoveryUi
import com.hilex.provider.api.SubscriptionRecoveryStatus
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

/** Local discovery must survive newer turns without waking a Runtime or leaking another session. */
class SubscriptionRecoveryDiscoveryTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val name = "subscription-discovery-${UUID.randomUUID()}"
    private val content = File(context.cacheDir, name)
    private val storage = HelixStorage.open(context, name, content)

    @After fun cleanup() {
        storage.close()
        context.deleteDatabase(name)
        content.deleteRecursively()
    }

    @Test fun olderInterruptedCallRemainsAfterNewTurn() {
        session("s")
        call("old", "s", interrupted = true)
        call("new", "s", interrupted = false)
        assertEquals(listOf("call-old"), discover("s").map { it.modelCallId })
    }

    @Test fun anotherSessionAndClosedConversationNeverReuseVisibleRows() {
        session("a")
        session("b")
        call("a", "a", interrupted = true)
        val rows = discover("a")
        assertEquals(1, rows.size)
        assertTrue(subscriptionRecoveriesFor(RoomRecoveryObservationStore(storage), "b", rows).isEmpty())
        assertTrue(subscriptionRecoveriesFor(RoomRecoveryObservationStore(storage), null, rows).isEmpty())
    }

    @Test fun onlyAnInterruptedModelCallWithItsOwnBindingIsRecoverable() {
        session("s")
        call("missing", "s", interrupted = true, prepared = false)
        call("completed", "s", interrupted = true, modelState = "COMPLETED")
        assertTrue(discover("s").isEmpty())
    }

    @Test fun deletingOneSessionRemovesOnlyItsRuntimeBindings() {
        listOf("a", "b").forEach {
            session(it)
            call(it, it, interrupted = true)
        }
        storage.deleteSessionPermanently("a")
        assertEquals(null, storage.runtimeJobs.subscription("call-a"))
        assertEquals(listOf("call-b"), storage.runtimeJobs.subscriptionIds("b"))
    }

    @Test fun refreshPreservesOnlyTheMatchingVisibleStatus() {
        session("s")
        call("one", "s", interrupted = true)
        call("two", "s", interrupted = true)
        val previous = SubscriptionRecoveryUi("one", "call-one", true, SubscriptionRecoveryStatus.RUNNING)
        val rows = subscriptionRecoveriesFor(RoomRecoveryObservationStore(storage), "s", listOf(previous))
        assertEquals(previous, rows.single { it.modelCallId == "call-one" })
        assertEquals(SubscriptionRecoveryUi("two", "call-two"), rows.single { it.modelCallId == "call-two" })
    }

    @Test fun originalObservationReadsOnlyTheOriginalTurnsRecoverableCallIdentities() {
        session("s")
        call("one", "s", interrupted = true)
        call("two", "s", interrupted = true)
        storage.toolCalls.append("t1", "one", "unknown-bash", "bash", "1", "{}", "INTERRUPTED")
        storage.toolCalls.append("t2", "one", "unknown-skill", "skills_run", "1", "{}", "NEEDS_REVIEW")
        storage.toolCalls.append("t3", "one", "finished", "bash", "1", "{}", "SUCCEEDED")
        storage.toolCalls.append("t4", "one", "unrelated", "read", "1", "{}", "INTERRUPTED")
        storage.toolCalls.append("t5", "two", "other-turn", "bash", "1", "{}", "INTERRUPTED")

        val facts = RoomRecoveryObservationStore(storage).originalTurn("one")
        assertEquals("one", facts.turnId)
        assertEquals("s", facts.sessionId)
        assertEquals(listOf("call-one"), facts.subscriptionModelCallIds)
        assertEquals(listOf("unknown-bash", "unknown-skill"), facts.unknownProotCallIds)
    }

    private fun discover(sessionId: String) =
        subscriptionRecoveriesFor(RoomRecoveryObservationStore(storage), sessionId, emptyList())

    private fun session(id: String) {
        storage.sessions.create(id, "Recovery fixture", null, null, 1L)
    }

    private fun call(
        id: String,
        session: String,
        interrupted: Boolean,
        prepared: Boolean = true,
        modelState: String = "INTERRUPTED",
    ) {
        val turn = storage.turns.start(id, session, 2L)
        if (interrupted) storage.turns.updateState(turn, TurnState.INTERRUPTED, 0, 3L, null)
        storage.modelCalls.append("call-$id", id, "fixture", modelState)
        if (prepared) {
            storage.runtimeJobs.prepare(SubscriptionJobEntity("call-$id", "{}"))
        }
    }
}
