package com.hilex.app.diagnostics

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.HelixApplication
import com.hilex.app.network.NativeDnsProbeService
import com.hilex.core.model.TurnState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class PrivateWriterArchiveDeviceTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val application get() = context.applicationContext as HelixApplication

    @Test fun mainReadsLateEventAndStartupFromTrustedSubscriptionsProcess() =
        runBlocking {
            withTimeout(30_000) { application.awaitAppContainer() }
            assertEquals(context.packageName, Application.getProcessName())
            val owner = UUID.randomUUID().toString()
            val filter = DiagnosticFilter(owner = owner)
            val component = ComponentName(context, NativeDnsProbeService::class.java)

            @Suppress("DEPRECATION")
            val info = context.packageManager.getServiceInfo(component, 0)
            assertEquals("${context.packageName}:subscriptions", info.processName)
            assertTrue(!info.exported)
            val connected = CompletableDeferred<Messenger>()
            val connection =
                object : ServiceConnection {
                    override fun onServiceConnected(
                        name: ComponentName,
                        service: IBinder,
                    ) {
                        connected.complete(Messenger(service))
                    }

                    override fun onServiceDisconnected(name: ComponentName) = Unit
                }
            assertTrue(context.bindService(Intent().setComponent(component), connection, Context.BIND_AUTO_CREATE))
            try {
                val remote = withTimeout(10_000) { connected.await() }
                DiagnosticArchives.record(DiagnosticKind.LOG, "fixture.main", "{}", owner)
                val main = awaitRow(filter)
                val observation = probe(remote, owner)
                val observed = observation.getLong("observedAt")
                assertTrue(observed > 0)
                assertEquals(1, DiagnosticArchives.clear(filter))
                assertTrue(DiagnosticArchives.query(filter).entries.isEmpty())
                val pid = probe(remote, owner, observed).getInt("pid")
                assertEquals(observation.getInt("pid"), pid)
                assertNotEquals(Process.myPid(), pid)
                val row = awaitRow(filter)
                assertEquals("fixture.remote", row.event)
                assertEquals(observed, row.observedAt)
                val producer = requireNotNull(row.processInstance)
                assertNotEquals(main.processInstance, producer)
                val detail = Json.parseToJsonElement(requireNotNull(DiagnosticArchives.detail(row.id))).jsonObject
                assertEquals(pid.toString(), detail.getValue("body").jsonPrimitive.content)
                assertTrue(hasProcessStart(producer))
            } finally {
                context.unbindService(connection)
                DiagnosticArchives.clear(filter)
            }
        }

    @Test fun scopedClearPreservesPinnedAndUncollectedTurnUntilReleased() =
        runBlocking {
            val storage = withTimeout(30_000) { application.awaitAppContainer() }.storage
            val session = UUID.randomUUID().toString()
            val turn = "$session-turn"
            val now = System.currentTimeMillis()
            val filter = DiagnosticFilter(sessionId = session)
            storage.sessions.create(session, "Archive protection fixture", null, null, now)
            var pinned: String? = null
            try {
                val created = storage.turns.start(turn, session, now)
                storage.turns.updateState(created, TurnState.INTERRUPTED, 0, now, null)
                val scope = DiagnosticContext(sessionId = session)
                DiagnosticArchives.record(
                    DiagnosticKind.LOG,
                    "fixture.pinned",
                    "{}",
                    owner = "$session-pin",
                    context = scope,
                )
                DiagnosticArchives.record(DiagnosticKind.LOG, "fixture.turn", "{}", context = scope.copy(turnId = turn))
                DiagnosticArchives.record(DiagnosticKind.LOG, "fixture.clearable", "{}", context = scope)
                DiagnosticArchives.export(filter, {}) {}
                val id =
                    DiagnosticArchives
                        .query(filter)
                        .entries
                        .single { it.event == "fixture.pinned" }
                        .id
                DiagnosticArchives.pin(id, true)
                pinned = id
                assertEquals(1, DiagnosticArchives.clear(filter))
                assertEquals(
                    setOf("fixture.pinned", "fixture.turn"),
                    DiagnosticArchives
                        .query(filter)
                        .entries
                        .map { it.event }
                        .toSet(),
                )
                assertTrue(storage.turns.collectResult(turn, now))
                assertEquals(1, DiagnosticArchives.clear(filter))
                assertEquals(
                    id,
                    DiagnosticArchives
                        .query(filter)
                        .entries
                        .single()
                        .id,
                )
                DiagnosticArchives.pin(id, false)
                pinned = null
                assertEquals(1, DiagnosticArchives.clear(filter))
                assertTrue(DiagnosticArchives.query(filter).entries.isEmpty())
            } finally {
                pinned?.let { DiagnosticArchives.pin(it, false) }
                storage.deleteSessionPermanently(session)
                DiagnosticArchives.clear(filter)
            }
        }

    private suspend fun awaitRow(filter: DiagnosticFilter): DiagnosticLogEntry =
        withTimeout(10_000) {
            var row = DiagnosticArchives.query(filter).entries.singleOrNull()
            while (row == null) {
                delay(25)
                row = DiagnosticArchives.query(filter).entries.singleOrNull()
            }
            row
        }

    private suspend fun probe(
        remote: Messenger,
        owner: String,
        observed: Long? = null,
    ): Bundle {
        val reply = CompletableDeferred<Bundle>()
        remote.send(
            Message.obtain().apply {
                if (observed != null) {
                    what = NativeDnsProbeService.ARCHIVE_EVENT
                    data.putString("owner", owner)
                    data.putLong("observedAt", observed)
                }
                replyTo =
                    Messenger(
                        Handler(Looper.getMainLooper()) { message ->
                            reply.complete(message.data)
                            true
                        },
                    )
            },
        )
        return withTimeout(10_000) { reply.await() }
    }

    private fun hasProcessStart(producer: String): Boolean {
        var cursor: DiagnosticCursor? = null
        do {
            val page = DiagnosticArchives.query(DiagnosticFilter(event = "process.start"), cursor)
            if (page.entries.any { it.processInstance == producer }) return true
            cursor = page.next
        } while (cursor != null)
        return false
    }
}
