package com.helix.core.agent.runtime

import com.helix.core.agent.runtime.TurnObservation
import com.helix.core.agent.runtime.TurnObservationHub
import com.helix.core.model.TurnState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TurnObservationHubTest {
    private fun observation(
        state: TurnState,
        text: String? = null,
    ) = TurnObservation("t1", state, streamingText = text)

    @Test
    fun untrackedTurnYieldsEmptyFlow() {
        val hub = TurnObservationHub()
        assertTrue(runBlocking { hub.observe("never-opened").toList() }.isEmpty())
    }

    @Test
    fun orphanObservationIsDropped() {
        val hub = TurnObservationHub()
        hub.emit(observation(TurnState.RECEIVING_MODEL, "orphan"))
        assertTrue(runBlocking { hub.observe("t1").toList() }.isEmpty())
    }

    @Test
    fun keepingUpConsumerReceivesFramesThroughTerminal() {
        val hub = TurnObservationHub()
        hub.open("t1")
        runBlocking {
            val received = mutableListOf<TurnObservation>()
            val collector = launch { received += hub.observe("t1").toList() }
            yield()
            hub.emit(observation(TurnState.RECEIVING_MODEL, "hello"))
            yield()
            hub.emit(observation(TurnState.COMPLETED))
            collector.join()

            assertEquals(listOf(TurnState.RECEIVING_MODEL, TurnState.COMPLETED), received.map { it.state })
            assertEquals("hello", received.first().streamingText)
        }
    }

    @Test
    fun slowConsumerStillReceivesTerminal() {
        val hub = TurnObservationHub()
        hub.open("t1")
        runBlocking {
            val received = mutableListOf<TurnObservation>()
            val collector =
                launch(start = CoroutineStart.UNDISPATCHED) {
                    received += hub.observe("t1").toList()
                }
            hub.emit(observation(TurnState.RECEIVING_MODEL, "hello"))
            hub.emit(observation(TurnState.COMPLETED))
            collector.join()

            assertTrue(received.isNotEmpty())
            assertEquals(TurnState.COMPLETED, received.last().state)
        }
    }

    @Test(timeout = 5000)
    fun pausedCollectorSeesFinalStateAfterBurstWhileResubscriberGetsLatestText() =
        runBlocking {
            val hub = TurnObservationHub()
            hub.open("t1")
            val paused = CompletableDeferred<Unit>()
            val resume = CompletableDeferred<Unit>()
            val received = mutableListOf<TurnObservation>()
            val collector =
                launch(start = CoroutineStart.UNDISPATCHED) {
                    hub.observe("t1").collect {
                        received += it
                        paused.complete(Unit)
                        resume.await()
                    }
                }
            val first = observation(TurnState.RECEIVING_MODEL, "start")
            hub.emit(first)
            paused.await()
            repeat(256) { hub.emit(observation(TurnState.RECEIVING_MODEL, "frame-$it")) }
            assertEquals(
                "frame-255",
                hub
                    .observe("t1")
                    .take(1)
                    .toList()
                    .single()
                    .streamingText,
            )
            val terminal = observation(TurnState.COMPLETED, "final")
            hub.emit(terminal)
            resume.complete(Unit)
            collector.join()
            assertEquals(listOf(first, terminal), received)
            assertTrue(hub.observe("t1").toList().isEmpty())
        }

    @Test
    fun lateSubscriberToLiveTurnReceivesLatestObservation() {
        val hub = TurnObservationHub()
        hub.open("t1")
        hub.emit(observation(TurnState.RECEIVING_MODEL, "hello"))
        hub.emit(observation(TurnState.RUNNING_TOOL, "working"))

        val seen = runBlocking { hub.observe("t1").take(1).toList() }

        assertEquals(TurnState.RUNNING_TOOL, seen.single().state)
        assertEquals("working", seen.single().streamingText)
    }

    @Test
    fun parkedReviewCanCloseObservationWithoutPretendingTerminal() {
        val hub = TurnObservationHub()
        hub.open("t1")
        runBlocking {
            val received = mutableListOf<TurnObservation>()
            val collector = launch { received += hub.observe("t1").toList() }
            yield()
            hub.emit(observation(TurnState.NEEDS_REVIEW))
            hub.close("t1")
            collector.join()

            assertEquals(listOf(TurnState.NEEDS_REVIEW), received.map { it.state })
        }
        assertTrue(runBlocking { hub.observe("t1").toList() }.isEmpty())
    }

    @Test
    fun terminalObservationStopsTrackingTurn() {
        val hub = TurnObservationHub()
        hub.open("t1")
        hub.emit(observation(TurnState.FAILED))
        assertTrue(runBlocking { hub.observe("t1").toList() }.isEmpty())
    }
}
