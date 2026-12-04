package com.hilex.app.proot

import android.os.Parcel
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.HelixApplication
import com.hilex.app.MainActivity
import com.hilex.runtime.proot.client.DetachedJobClient
import com.hilex.runtime.proot.client.ProotConnection
import com.hilex.runtime.proot.client.ProotRuntimeSupervisor
import com.hilex.runtime.proot.core.ZipJobExtractor
import com.hilex.runtime.proot.ipc.DetachedJobBinding
import com.hilex.runtime.proot.ipc.ProotJobRecord
import com.hilex.runtime.proot.ipc.ProotJobState
import com.hilex.runtime.proot.ipc.ProotRuntimeProtocol
import com.hilex.runtime.quickjs.JsExecuteParams
import com.hilex.runtime.quickjs.JsExecutionClient
import com.hilex.runtime.quickjs.JsExecutionStatus
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.io.File

@Suppress("TooManyFunctions") // Separate device cases for admission, ownership, budget, cancellation and recovery.
class ProotDetachedJobDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val context get() = ApplicationProvider.getApplicationContext<HelixApplication>()
    private val client by lazy { DetachedJobClient(context) }
    private val jobs = mutableListOf<DetachedJobFixture>()

    @Before fun prepare() {
        ensureInstalledRuntime(context)
    }

    @After fun cleanup() {
        jobs.forEach { client.cancel(it.binding) }
    }

    @Test fun foregroundOwnerContinuesAfterHomeAndReturnsVerifiedOutput() = backgroundJob(false)

    @Test fun foregroundOwnerContinuesAfterScreenOffAndReturnsVerifiedOutput() = backgroundJob(true)

    private fun backgroundJob(screenOff: Boolean) {
        val job = fixture("sleep 2; printf DETACHED_OK")
        assertTrue(job.submit(client).accepted)
        shell("input keyevent KEYCODE_HOME")
        if (screenOff) shell("input keyevent KEYCODE_SLEEP")
        val record =
            try {
                client.awaitTerminal(job.binding)
            } finally {
                if (screenOff) shell("input keyevent KEYCODE_WAKEUP")
            }
        assertEquals(ProotJobState.SUCCEEDED, record.state)
        val extracted = File(job.directory, "verified")
        assertEquals(record.outputManifestSha256, ZipJobExtractor.extract(job.output, extracted).manifestSha256)
        assertEquals("DETACHED_OK", File(extracted, "stdout.txt").readText())
        assertTrue(requireNotNull(record.elapsedDurationMs) >= 2_000)
        assertTrue(requireNotNull(record.terminalElapsedMs) <= android.os.SystemClock.elapsedRealtime())
        assertTrue(record.terminalElapsedMs!! >= record.elapsedDurationMs!!)
    }

    @Test fun duplicateDoesNotRestartOrRenewAndForeignBindingCannotObserveOrCancel() {
        val job = fixture("sleep 3; printf ONCE")
        val initial = job.submit(client)
        assertTrue(initial.accepted)
        val repeated = job.submit(client)
        assertEquals(ProotRuntimeProtocol.REPLY_JOB_DUPLICATE, repeated.status)
        assertEquals(initial.record!!.createdAtEpochMs, repeated.record!!.createdAtEpochMs)
        val foreign = job.binding.copy(sessionId = "other-session")
        assertEquals(ProotRuntimeProtocol.REPLY_JOB_REJECTED, client.query(foreign).status)
        assertEquals(ProotRuntimeProtocol.REPLY_JOB_REJECTED, client.cancel(foreign).status)
        assertEquals(ProotJobState.SUCCEEDED, client.awaitTerminal(job.binding).state)
    }

    @Test fun budgetTightensLeaseAndTerminatesTheProcess() {
        val job = fixture("sleep 60")
        val start = android.os.SystemClock.elapsedRealtime()
        assertTrue(job.submit(client, budgetMs = 3_000).accepted)
        val record = client.awaitTerminal(job.binding)
        assertEquals(ProotJobState.TIMED_OUT, record.state)
        assertTrue(requireNotNull(record.elapsedDurationMs) in 1_000..15_000)
        assertTrue(android.os.SystemClock.elapsedRealtime() - start < 15_000)
    }

    @Test fun exhaustedClientBudgetDoesNotSubmitOrCreateAJob() {
        val job = fixture("printf MUST_NOT_RUN")
        val reply = job.submit(client, budgetMs = 999)
        assertEquals(ProotRuntimeProtocol.REPLY_JOB_REJECTED, reply.status)
        assertEquals("BUDGET_EXHAUSTED_BEFORE_SUBMIT", reply.refusal)
        assertEquals(null, client.query(job.binding).record)
    }

    @Test fun cancellationDuringBindingPreventsSubmission() {
        val job = fixture("printf MUST_NOT_RUN")
        var checks = 0
        val reply = job.submit(client, isCancelled = { ++checks >= 2 })
        assertEquals("CANCELLED_BEFORE_SUBMIT", reply.refusal)
        assertEquals(ProotRuntimeProtocol.REPLY_JOB_REJECTED, reply.status)
        assertEquals(2, checks)
        assertEquals(null, client.query(job.binding).record)
    }

    @Test fun liveBudgetRecheckAfterBindingPreventsSubmission() {
        val job = fixture("printf MUST_NOT_RUN")
        var checked = false
        val reply =
            job.submit(client, remainingBudget = {
                checked = true
                999L
            })
        assertTrue(checked)
        assertEquals("BUDGET_EXHAUSTED_BEFORE_SUBMIT", reply.refusal)
        assertEquals(ProotRuntimeProtocol.REPLY_JOB_REJECTED, reply.status)
        assertEquals(null, client.query(job.binding).record)
    }

    @Test fun cancellationIsDurableAndIdempotent() {
        val job = fixture("printf BEGIN; sleep 60")
        assertTrue(job.submit(client).accepted)
        assertNotNull(client.cancel(job.binding).record)
        val record = client.awaitTerminal(job.binding)
        assertEquals(ProotJobState.CANCELLED, record.state)
        assertEquals(record.terminalCommit, client.cancel(job.binding).record!!.terminalCommit)
    }

    @Test fun independentJobsAreAdmittedUntilPhysicalCapacityAndBudgetLimits() {
        val exhausted = fixture("printf MUST_NOT_RUN")
        assertFalse(exhausted.submit(client, 999).accepted)
        val live = (1..4).map { fixture("sleep 60") }
        live.forEach { assertTrue(it.submit(client).accepted) }
        val overflow = fixture("printf MUST_NOT_RUN")
        assertEquals("EXECUTION_BUSY", overflow.submit(client).refusal)
        live.forEach {
            client.cancel(it.binding)
            assertEquals(ProotJobState.CANCELLED, client.awaitTerminal(it.binding).state)
        }
    }

    @Test fun completedUncollectedJobDoesNotBlockAnotherWhileFirstKeepsRunning() {
        val first = fixture("sleep 60")
        assertTrue(first.submit(client).accepted)
        val second = fixture("printf second")
        assertTrue(second.submit(client).accepted)
        assertEquals(ProotJobState.SUCCEEDED, client.awaitTerminal(second.binding).state)
        assertFalse(requireNotNull(client.query(first.binding).record).state.isTerminal)
        val third = fixture("printf third")
        assertTrue(third.submit(client).accepted)
        assertEquals(ProotJobState.SUCCEEDED, client.awaitTerminal(third.binding).state)
        client.cancel(first.binding)
        assertEquals(ProotJobState.CANCELLED, client.awaitTerminal(first.binding).state)
    }

    @Test fun isolatedJsDeathLeavesFullJobPoolAndManualTerminalUsable() =
        runBlocking {
            val terminal = checkNotNull(context.appContainer.manualTerminal)
            val session = terminal.start(leaseMs = 60_000).sessionId
            try {
                val live = (1..4).map { fixture("sleep 60") }
                live.forEach { assertTrue(it.submit(client).accepted) }
                val next = fixture("printf recovered")
                assertEquals("EXECUTION_BUSY", next.submit(client).refusal)
                val js = JsExecutionClient(context)
                val crash =
                    JsExecuteParams(
                        java.util.UUID
                            .randomUUID()
                            .toString(),
                        "while (true) {}",
                        debugInjectCrash = true,
                    )
                assertEquals(JsExecutionStatus.CRASHED, js.execute(crash).status)
                val fresh =
                    js.execute(
                        JsExecuteParams(
                            java.util.UUID
                                .randomUUID()
                                .toString(),
                            "return 6 * 7",
                        ),
                    )
                assertEquals(JsExecutionStatus.SUCCESS, fresh.status)
                assertEquals("42", fresh.outputUtf8.toString(Charsets.UTF_8))
                assertEquals("RUNNING", terminal.query(session).phase)
                live.forEach { assertFalse(requireNotNull(client.query(it.binding).record).state.isTerminal) }
                assertEquals("EXECUTION_BUSY", next.submit(client).refusal)
                client.cancel(live.first().binding)
                assertEquals(ProotJobState.CANCELLED, client.awaitTerminal(live.first().binding).state)
                assertTrue(next.submit(client).accepted)
                assertEquals(ProotJobState.SUCCEEDED, client.awaitTerminal(next.binding).state)
                val extracted = File(next.directory, "verified")
                ZipJobExtractor.extract(next.output, extracted)
                assertEquals("recovered", File(extracted, "stdout.txt").readText())
            } finally {
                terminal.stop(session)
                withTimeout(10_000) { while (!terminal.query(session).canSettle) delay(50) }
                terminal.settle(session)
            }
        }

    @Test fun platformForegroundDenialDoesNotLaunchAJob() {
        val job = fixture("printf MUST_NOT_RUN")
        shell("appops set ${context.packageName} START_FOREGROUND deny")
        try {
            val result = job.submit(client)
            assertFalse(result.accepted)
            assertEquals("BACKGROUND_UNAVAILABLE", result.refusal)
            assertEquals(null, client.query(job.binding).record)
        } finally {
            shell("appops set ${context.packageName} START_FOREGROUND allow")
        }
    }

    @Test fun runtimeDeathReconcilesWithoutReplay() {
        val job = fixture("sleep 60; printf MUST_NOT_REPLAY")
        assertTrue(job.submit(client).accepted)
        val supervisor = ProotRuntimeSupervisor(context)
        val connection = supervisor.openConnection() as ProotConnection.Opened
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            runCatching { connection.binder.transact(ProotRuntimeProtocol.TX_DEBUG_SELF_KILL, data, reply, 0) }
        } finally {
            data.recycle()
            reply.recycle()
            supervisor.closeConnection()
        }
        val orphan = client.awaitTerminal(job.binding)
        assertEquals(ProotJobState.ORPHANED, orphan.state)
        assertEquals(null, orphan.elapsedDurationMs)
        assertEquals(null, orphan.terminalElapsedMs)
        assertEquals(ProotRuntimeProtocol.REPLY_JOB_DUPLICATE, job.submit(client).status)
    }

    private fun fixture(script: String): DetachedJobFixture = DetachedJobFixture(context, script).also(jobs::add)
}

private fun shell(command: String) =
    InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command).use {
        android.os.ParcelFileDescriptor
            .AutoCloseInputStream(it)
            .bufferedReader()
            .readText()
    }

private fun DetachedJobClient.awaitTerminal(binding: DetachedJobBinding): ProotJobRecord {
    val deadline = android.os.SystemClock.elapsedRealtime() + 30_000
    while (android.os.SystemClock.elapsedRealtime() < deadline) {
        val record = query(binding).record
        if (record?.state?.isTerminal == true) return record
        Thread.sleep(100)
    }
    error("Job did not settle: ${query(binding)}")
}
