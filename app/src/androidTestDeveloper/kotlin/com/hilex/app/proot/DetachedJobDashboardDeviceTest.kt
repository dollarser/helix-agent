package com.hilex.app.proot

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import com.hilex.app.HelixApplication
import com.hilex.app.MainActivity
import com.hilex.app.agent.TurnStartSpec
import com.hilex.app.chat.BackgroundTaskQuery
import com.hilex.app.test.settleFixtureTerminal
import com.hilex.app.test.startFixtureTurn
import com.hilex.app.ui.ASYNC_UI_TIMEOUT_MILLIS
import com.hilex.app.ui.navigateTo
import com.hilex.app.ui.resetDeterministicUiState
import com.hilex.core.agent.ModelStreamTerminal
import com.hilex.core.agent.turn.TurnRoundCoordinator
import com.hilex.core.model.ModelEvent
import com.hilex.core.model.SystemClock
import com.hilex.core.model.TurnState
import com.hilex.core.storage.HelixStorage
import com.hilex.core.storage.entity.ProotJobEntity
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.UUID

/** Room and UI projection fixtures; no Runtime process or Provider request is started. */
class DetachedJobDashboardDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val context get() = ApplicationProvider.getApplicationContext<HelixApplication>()

    @Test fun oldPendingJobSurvivesCollectedTurnAndRecentHistoryLimits() {
        val name = "dashboard-${UUID.randomUUID()}"
        val root = File(context.cacheDir, name)
        val storage = HelixStorage.open(context, name, File(root, "content"))
        try {
            val old = seed(storage)
            assertTrue(storage.turns.collectResult(old, System.currentTimeMillis()))
            val latest = seed(storage)
            val foreground = seed(storage, detached = false)
            assertFalse(storage.isForegroundProotCall(storage.toolCalls.resolve(old)))
            assertTrue(storage.isForegroundProotCall(storage.toolCalls.resolve(foreground)))
            storage.withTransaction {
                repeat(201) { storage.turns.start("later-$it", latest, Long.MAX_VALUE - 300 + it) }
            }
            assertFalse(BackgroundTaskQuery(storage).read().any { it.id == old })
            assertTrue(storage.toolCalls.detachedJobCandidates(1).any { it.callId == old })
            assertEquals(
                CommandDetailState.SUBMITTED,
                DetachedJobDashboard.read(storage).single { it.callId == old }.state,
            )
            terminal(storage, old, settled = false)
            assertTrue(DetachedJobDashboard.read(storage).single { it.callId == old }.settlementPending)
            settle(storage, old)
            terminal(storage, latest, settled = true)
            assertEquals(listOf(latest), storage.toolCalls.detachedJobCandidates(1).map { it.callId })
            assertFalse(storage.toolCalls.detachedJobCandidates().any { it.callId == foreground })
        } finally {
            storage.close()
            context.deleteDatabase(name)
            root.deleteRecursively()
        }
    }

    @Test fun preparedOnlyIsUnknownAndTerminalReceiptCannotBeSettledByTurnCompletion() {
        val name = "dashboard-${UUID.randomUUID()}"
        val root = File(context.cacheDir, name)
        val storage = HelixStorage.open(context, name, File(root, "content"))
        try {
            val id = seed(storage, accepted = false)
            val before = storage.runtimeJobs.prootForSession(id)
            assertEquals(CommandDetailState.UNKNOWN, DetachedJobDashboard.read(storage).single().state)
            assertEquals(before, storage.runtimeJobs.prootForSession(id))
            terminal(storage, id, settled = false)
            val pending = DetachedJobDashboard.read(storage).single()
            assertEquals(CommandDetailState.SUCCEEDED, pending.state)
            assertTrue(pending.settlementPending)
            settle(storage, id)
            assertFalse(DetachedJobDashboard.read(storage).single().settlementPending)
        } finally {
            storage.close()
            context.deleteDatabase(name)
            root.deleteRecursively()
        }
    }

    @Test fun tasksJobOpensOriginalCommandAfterItsTurnHasBeenCollected() {
        val storage = context.appContainer.storage
        val id = seed(storage)
        storage.turns.collectResult(id, System.currentTimeMillis())
        val before = storage.runtimeJobs.prootForSession(id)
        compose.resetDeterministicUiState()
        compose.navigateTo("tasks")
        compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) {
            context.appContainer.taskDashboard.jobs.value
                .any { it.callId == id }
        }
        compose.onNodeWithTag("screen-tasks").performScrollToNode(hasTestTag("tasks-job-detail-$id"))
        compose.onNodeWithTag("tasks-job-pending-$id").assertIsDisplayed()
        compose.onNodeWithTag("tasks-job-detail-$id").performClick()
        compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) {
            compose.onAllNodesWithTag("command-detail-state-submitted").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("command-detail-settlement-pending").assertIsDisplayed()
        assertEquals(before, storage.runtimeJobs.prootForSession(id))
        storage.sessions.archive(id, System.currentTimeMillis())
    }

    @Test fun malformedJobIdentityIsVisibleAsUnknownAndDetailsDoNotThrow() {
        val name = "dashboard-${UUID.randomUUID()}"
        val root = File(context.cacheDir, name)
        val storage = HelixStorage.open(context, name, File(root, "content"))
        try {
            val id = seed(storage, malformed = true)
            assertEquals(CommandDetailState.UNKNOWN, DetachedJobDashboard.read(storage).single().state)
            assertEquals(
                CommandDetailState.READ_FAILED,
                requireNotNull(CommandResultBrowser.browseSync(storage, id, id)).state,
            )
        } finally {
            storage.close()
            context.deleteDatabase(name)
            root.deleteRecursively()
        }
    }

    @Test fun missingStartBodyDoesNotBreakTheListOrHideTerminalProof() {
        val name = "dashboard-${UUID.randomUUID()}"
        val root = File(context.cacheDir, name)
        val storage = HelixStorage.open(context, name, File(root, "content"))
        try {
            val id = seed(storage)
            val ref =
                com.hilex.core.storage.content.ContentRef.parse(
                    requireNotNull(storage.toolResults.byToolCall(id)?.contentRef),
                )
            val other = seed(storage, accepted = false)
            terminal(storage, other, settled = true)
            assertTrue(File(File(root, "content"), ref.relativePath).delete())
            val jobs = DetachedJobDashboard.read(storage)
            assertEquals(CommandDetailState.SUCCEEDED, jobs.single { it.callId == other }.state)
            assertEquals(CommandDetailState.UNKNOWN, jobs.single { it.callId == id }.state)
            assertEquals(
                CommandDetailState.UNKNOWN,
                requireNotNull(CommandResultBrowser.browseSync(storage, id, id)).state,
            )
            terminal(storage, id, settled = false)
            val job = DetachedJobDashboard.read(storage).single { it.callId == id }
            assertEquals(CommandDetailState.SUCCEEDED, job.state)
            assertTrue(job.settlementPending)
            val detail = requireNotNull(CommandResultBrowser.browseSync(storage, id, id))
            assertEquals(CommandDetailState.SUCCEEDED, detail.state)
            assertTrue(detail.settlementPending)
        } finally {
            storage.close()
            context.deleteDatabase(name)
            root.deleteRecursively()
        }
    }

    private fun seed(
        storage: HelixStorage,
        accepted: Boolean = true,
        malformed: Boolean = false,
        detached: Boolean = true,
    ): String {
        val id = UUID.randomUUID().toString()
        storage.sessions.create(id, "Background fixture", null, null, 1)
        startFixtureTurn(
            storage,
            SystemClock(),
            { UUID.randomUUID().toString() },
            TurnStartSpec(id, id, "$id-model", "fixture", "Job projection"),
        ).apply {
            kotlinx.coroutines.runBlocking {
                beginModelStream().apply(ModelEvent.TextDelta("Turn complete"))
            }
            settleFixtureTerminal(ModelStreamTerminal(TurnState.COMPLETED, null))
        }
        val args =
            buildJsonObject {
                put("script", "sleep 30")
                put("run_in_background", detached)
            }
        storage.toolCalls.append(id, id, id, LinuxRunTool.NAME, "1", args.toString(), "COMPLETED")
        storage.runtimeJobs.prepare(
            ProotJobEntity(
                id,
                id,
                buildJsonObject {
                    put("version", ProotJobBindingStore.PAYLOAD_VERSION)
                    if (detached) put("executionMode", "DETACHED")
                    put("sessionId", id)
                    put("turnId", id)
                    put("toolCallId", id)
                    put("jobId", if (malformed) id else jobId(id))
                    put("executionId", id)
                    put("inputManifestSha256", "a".repeat(64))
                }.toString(),
            ),
        )
        if (accepted) storage.toolResults.append("$id-result", id, "SUCCEEDED", "Accepted", """{"accepted":true}""")
        return id
    }

    private fun terminal(
        storage: HelixStorage,
        id: String,
        settled: Boolean,
    ) {
        storage.runtimeJobs.recordTerminal(
            id,
            buildJsonObject {
                put("version", 1)
                put("jobId", jobId(id))
                put("terminalCommit", "b".repeat(64))
                put("state", "SUCCEEDED")
                put("exitCode", 0)
            }.toString(),
        )
        if (settled) settle(storage, id)
    }

    private fun settle(
        storage: HelixStorage,
        id: String,
    ) {
        storage.runtimeJobs.settle(id, "b".repeat(64))
    }

    private fun jobId(id: String) = "job_${id.replace("-", "").take(12)}"
}
