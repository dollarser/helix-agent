package com.helix.app.proot

import android.app.ActivityManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.helix.core.model.CancelSignal
import com.helix.runtime.proot.client.ProotConnection
import com.helix.runtime.proot.client.ProotJobClient
import com.helix.runtime.proot.client.ProotRuntimeSupervisor
import com.helix.runtime.proot.core.LiveJobWorkspace
import com.helix.runtime.proot.ipc.ProotJobCommand
import com.helix.runtime.proot.ipc.ProotJobState
import com.helix.tools.framework.ExecutableToolCall
import com.helix.tools.framework.ToolExecutorResult
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.Instant
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/** Host-bracketed lifecycle cases; the integrated runner drives the two private-process death phases. */
@RunWith(AndroidJUnit4::class)
@Suppress("TooManyFunctions")
class ProotLifecycleE2eDeviceTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val supervisor = ProotRuntimeSupervisor(context)
    private val jobClient = ProotJobClient(supervisor)
    private val counter = AtomicLong(0)
    private val scratch = mutableListOf<File>()

    @Before
    fun warm() {
        if (InstrumentationRegistry.getArguments().containsKey("prootDeathRun")) {
            if (!supervisor.installationReady()) ensureInstalledRuntime(context)
            return
        }
        org.junit.Assume.assumeTrue(
            "host-bracketed lifecycle class: run via scripts/accept-hxa-086-lifecycle.sh",
            androidx.test.platform.app.InstrumentationRegistry
                .getArguments()
                .getString("hxa086_host_phase") == "1",
        )
        org.junit.Assume.assumeTrue(
            "companion not installed — install runtime/proot-app/.../proot-app-debug.apk",
            companionInstalled(context),
        )
        // The zero-Job verification (the user's one-time settings action) is
        // only possible/needed while the companion is not force-stopped: a
        // force-stopped companion is the REFUSAL subject of one of the phases
        // below (the script creates that state).
        if (!probeStoppedState(context)) {
            runOnWorker(timeoutMs = 90_000L) {
                val result = supervisor.verify(System.currentTimeMillis())
                assertTrue(
                    "the zero-Job verification must succeed on a warm companion: $result",
                    result is com.helix.runtime.proot.ipc.ProotRuntimeAvailability.Verified,
                )
                Unit
            }
        }
    }

    @After
    fun cleanScratch() {
        scratch.forEach { it.deleteRecursively() }
        scratch.clear()
        ranMarker?.delete()
        ranMarker = null
    }

    // ------------------------------------------------------------------ phases

    /** The first job after a clean (never-started-this-session) companion: cold bind. */
    @Test
    fun phaseFirstJobAfterCleanStateRunsByColdBind() {
        runOnWorker(timeoutMs = 180_000L) {
            val workspace = newWorkspace()
            markRan("e2e-lc-ran-cold")
            val args =
                buildJsonObject {
                    put("script", JsonPrimitive("echo COLD-BIND-OK"))
                    put("timeoutSeconds", JsonPrimitive(60))
                }
            val result = LinuxRunTool.executor(productionExecutor(workspace)).execute(linuxCall("tc-lc-cold-", args))
            val completed = result as? ToolExecutorResult.Completed ?: error("cold-bind job failed: $result")
            assertEquals(
                "SUCCEEDED",
                completed.output.jsonObject["state"]!!
                    .jsonPrimitive.content,
            )
            assertTrue(
                completed.output.jsonObject["stdout"]!!
                    .jsonPrimitive.content
                    .contains("COLD-BIND-OK"),
            )
            Unit
        }
    }

    /**
     * Companion-state phase. The gate is the REAL production gate (no
     * injection): a force-stopped companion (fresh install / user
     * force-stop — created by the acceptance script) must be stably REFUSED
     * with the unavailable detail, never silently re-bound or repaired in the
     * background; a live companion must run the trivial job. The refusal is
     * asserted against the OBSERVED state, so the phase is honest in both
     * the script bracket and a plain full-suite run.
     */
    @Test
    fun phaseForceStoppedCompanionIsStablyRefusedForJobs() {
        runOnWorker(timeoutMs = 120_000L) {
            val workspace = newWorkspace()
            markRan("e2e-lc-ran-fs")
            val args =
                buildJsonObject {
                    put("script", JsonPrimitive("true"))
                    put("timeoutSeconds", JsonPrimitive(30))
                }
            val result =
                LinuxRunTool
                    .executor(productionExecutor(workspace, gate = { supervisorGate() }))
                    .execute(linuxCall("tc-lc-fs-", args))
            if (probeStoppedState(context)) {
                val failed =
                    result as? ToolExecutorResult.Failed
                        ?: error("a force-stopped companion must be refused, got: $result")
                assertTrue(
                    "the refusal must be the stable unavailable line (user-gated recovery), not a crash: $failed",
                    "unavailable" in failed.detail && "force-stopped" in failed.detail,
                )
            } else {
                // Live companion: the same trivial job must run (no false refusal).
                val completed =
                    result as? ToolExecutorResult.Completed
                        ?: error("a live companion must run the job, got: $result")
                assertEquals(
                    "SUCCEEDED",
                    completed.output.jsonObject["state"]!!
                        .jsonPrimitive.content,
                )
            }
            Unit
        }
    }

    /**
     * Submits a 90 s job, confirms it is RUNNING, prints its id and RETURNS.
     * The instrumentation run ending force-stops the main app (unbind, no FGS):
     * the host observes the job's fate and reconciles by job id afterwards.
     */
    @Test
    fun phaseLongJobThenReturnWithJobId() {
        runOnWorker(timeoutMs = 120_000L) {
            markRan("e2e-lc-ran-long")
            // The executor waits for the terminal state; we must NOT wait — a
            // raw client submit is the right tool for the host-bracketed phase.
            val (spec, specArchive) = sleepSpec(45L)
            val (inputPfd, outputPfd) = pfdPair(specArchive)
            val submit = jobClient.submit(spec, inputPfd, outputPfd)
            val accepted =
                submit as? com.helix.runtime.proot.client.ProotJobClient.SubmitOutcome.Accepted
                    ?: error("the job must be accepted, got: $submit")
            val jobId = accepted.record.jobId
            // Confirm RUNNING before returning (the host then kills the main app).
            val start = System.currentTimeMillis()
            var state = accepted.record.state
            while (state == com.helix.runtime.proot.ipc.ProotJobState.PENDING) {
                val q = jobClient.query(jobId)
                if (q is com.helix.runtime.proot.client.ProotJobClient.JobStateOutcome.Ok) state = q.record.state
                if (System.currentTimeMillis() - start > 30_000L) break
                Thread.sleep(500L)
            }
            assertTrue(
                "the job must reach RUNNING before the host kills the main app: $state",
                state == com.helix.runtime.proot.ipc.ProotJobState.RUNNING,
            )
            // The host-readable marker (same-uid filesDir): the script parses it
            // to feed the post-death reconciliation phase. (System.out does not
            // cross the instrumentation stream on this platform.)
            File(context.filesDir, "LIFECYCLE-JOB-ID").writeText(jobId)
            Unit
        }
    }

    private fun deathRun(): String {
        val run = InstrumentationRegistry.getArguments().getString("prootDeathRun")
        org.junit.Assume.assumeTrue("Requires the integrated runtime host driver", run != null)
        return requireNotNull(run).also { require(it.matches(Regex("[0-9a-f]{32}"))) }
    }

    @Test
    fun phaseAwaitJobWhileTheHostKillsTheCompanion() {
        val run = deathRun()
        runOnWorker {
            // Keep a distinct connection so submit/query can close their own connections.
            val observer = ProotRuntimeSupervisor(context)
            val binder = (observer.openConnection() as ProotConnection.Opened).binder
            try {
                val death = CountDownLatch(1)
                binder.linkToDeath({ death.countDown() }, 0)
                publishRunningJob(run)
                assertTrue("Host did not kill the held runtime Binder", death.await(45, TimeUnit.SECONDS))
            } finally {
                observer.closeConnection()
            }
        }
    }

    private fun deathWorkspace(run: String): File =
        File(context.filesDir, "workspaces/app/proot-death-$run").canonicalFile

    private fun publishRunningJob(run: String) {
        val workspace = deathWorkspace(run)
        check(workspace.mkdirs())
        val (base, archive) = sleepSpec(90L)
        val spec =
            base.copy(
                workspacePath = workspace.path,
                workspaceWitness = LiveJobWorkspace.witness(workspace),
                command = ProotJobCommand.Script("echo started >> starts; sleep 90"),
            )
        val (input, output) = pfdPair(archive)
        val accepted = jobClient.submit(spec, input, output) as ProotJobClient.SubmitOutcome.Accepted
        assertEquals(spec.jobId, accepted.record.jobId)
        val until = SystemClock.elapsedRealtime() + 30_000
        val starts = File(workspace, "starts")
        while (starts.length() == 0L && SystemClock.elapsedRealtime() < until) Thread.sleep(100)
        assertEquals(listOf("started"), starts.readLines())
        val record = (jobClient.query(spec.jobId) as ProotJobClient.JobStateOutcome.Ok).record
        assertEquals(ProotJobState.RUNNING, record.state)
        val processes = context.getSystemService(ActivityManager::class.java).runningAppProcesses
        val runtime =
            processes.single {
                it.processName == context.packageName + ":proot" && it.uid == android.os.Process.myUid()
            }
        val ready = File(context.noBackupFilesDir, "proot-death-$run")
        val tmp = File(context.noBackupFilesDir, "proot-death-$run.tmp")
        tmp.writeText(
            listOf(runtime.pid, spec.jobId, spec.executionId, spec.inputManifestSha256, record.createdAtEpochMs)
                .joinToString(" "),
        )
        check(tmp.renameTo(ready))
    }

    @Test
    fun phaseQueryTheOrphanedJobByJobId() {
        val run = deathRun()
        val ready = File(context.noBackupFilesDir, "proot-death-$run")
        val fields = ready.readText().split(" ")
        check(fields.size == 5)
        val jobId = fields[1]
        val execution = fields[2]
        val hash = fields[3]
        val created = fields[4]
        assertEquals(jobId, InstrumentationRegistry.getArguments().getString("job_id"))
        runOnWorker {
            val terminal =
                jobClient.awaitTerminal(jobId, pollIntervalMs = 200L, timeoutMs = 30_000L) as
                    ProotJobClient.AwaitOutcome.Terminal
            val record = terminal.record
            assertEquals(jobId, record.jobId)
            assertEquals(execution, record.executionId)
            assertEquals(hash, record.inputManifestSha256)
            assertEquals(created.toLong(), record.createdAtEpochMs)
            assertEquals(ProotJobState.ORPHANED, record.state)
            assertEquals(null, record.exitCode)
            assertNotNull(record.terminalCommit)
            assertEquals(record, (jobClient.query(jobId) as ProotJobClient.JobStateOutcome.Ok).record)
        }
        val workspace = deathWorkspace(run)
        assertEquals(listOf("started"), File(workspace, "starts").readLines())
        check(workspace.deleteRecursively())
        check(ready.delete())
    }

    /** A 12 s job awaited to SUCCEEDED: the wake-lock sampler samples during it. */
    @Test
    fun phaseLongJobForWakelockSampling() {
        runOnWorker(timeoutMs = 120_000L) {
            val workspace = newWorkspace()
            markRan("e2e-lc-ran-wl")
            val args =
                buildJsonObject {
                    put("script", JsonPrimitive("sleep 12 && echo WAKELOCK-SAMPLE-OK"))
                    put("timeoutSeconds", JsonPrimitive(60))
                }
            val completed =
                LinuxRunTool.executor(productionExecutor(workspace)).execute(linuxCall("tc-lc-wl-", args))
                    as ToolExecutorResult.Completed
            assertEquals(
                "SUCCEEDED",
                completed.output.jsonObject["state"]!!
                    .jsonPrimitive.content,
            )
            Unit
        }
    }

    // ------------------------------------------------------------------ helpers

    private fun sleepSpec(secs: Long): Pair<com.helix.runtime.proot.ipc.ProotJobSpec, File> {
        val cacheDir = File(context.filesDir, "lc-spec-" + nextId()).apply { mkdirs() }
        scratch += cacheDir
        val manifest =
            com.helix.runtime.proot.core.JobManifestCodec.encode(
                com.helix.runtime.proot.core
                    .JobManifest(emptyList()),
            )
        val archive = File(cacheDir, "input.zip")
        com.helix.runtime.proot.core.JobZipWriter(archive.outputStream()).use { writer ->
            writer.writeManifest(manifest)
        }
        // The wire field is the canonical MANIFEST-DOCUMENT hash (the
        // manifest.json bytes), exactly like the production tool computes it.
        val inputSha =
            java.security.MessageDigest
                .getInstance("SHA-256")
                .digest(manifest.encodeToByteArray())
                .joinToString("") { b -> "%02x".format(b) }
        return com.helix.runtime.proot.ipc.ProotJobSpec(
            executionId = "exec-lc-" + System.nanoTime().toUInt().toString(16),
            jobId =
                "job_" +
                    java.util.UUID
                        .randomUUID()
                        .toString()
                        .replace("-", "")
                        .take(12)
                        .lowercase(),
            command =
                com.helix.runtime.proot.ipc.ProotJobCommand
                    .Argv(listOf("/bin/sh", "-c", "sleep $secs")),
            relativeWorkingDirectory = "",
            environment = emptyMap(),
            deadlineMs = (secs + 30) * 1000L,
            maxOutputBytes = 1_048_576L,
            inputManifestSha256 = inputSha,
        ) to archive
    }

    private fun pfdPair(archive: File): Pair<android.os.ParcelFileDescriptor, android.os.ParcelFileDescriptor> {
        val dir = File(context.filesDir, "lc-pfd-" + nextId()).apply { mkdirs() }
        scratch += dir
        val inputPfd = android.os.ParcelFileDescriptor.open(archive, android.os.ParcelFileDescriptor.MODE_READ_ONLY)
        val outputPfd =
            android.os.ParcelFileDescriptor.open(
                File(dir, "output.zip"),
                android.os.ParcelFileDescriptor.MODE_CREATE or android.os.ParcelFileDescriptor.MODE_WRITE_ONLY,
            )
        return inputPfd to outputPfd
    }

    private fun linuxCall(
        prefix: String,
        args: kotlinx.serialization.json.JsonObject,
    ): ExecutableToolCall =
        ExecutableToolCall(
            toolCallId = prefix + nextId(),
            toolName = LinuxRunTool.NAME,
            toolVersion = "1",
            args = args,
            executionTarget = com.helix.core.model.ExecutionTargetType.LOCAL_PROOT,
            deadline = Instant.now().plusSeconds(170),
            cancel =
                object : CancelSignal {
                    override fun isCancelled(): Boolean = false
                },
        )

    private fun productionExecutor(
        workspace: File,
        gate: () -> LinuxRuntimeGate = { LinuxRuntimeGate.READY },
    ): LinuxRunTool.LinuxExecutor {
        val scratchRoot = File(context.filesDir, "proot-lc-e2e-" + nextId())
        scratch += scratchRoot
        val executor =
            LinuxJobExecution(
                client = jobClient,
                gate = gate,
                registeredArtifacts = { call ->
                    check(call.artifactPaths.isEmpty())
                    ProotLiveArtifacts.summary(requireNotNull(call.workspaceReference), emptyList())
                },
                scratchRoot = scratchRoot,
                jobIdProvider = {
                    "job_" +
                        java.util.UUID
                            .randomUUID()
                            .toString()
                            .replace("-", "")
                            .take(12)
                            .lowercase()
                },
                knownSecretValues = { emptySet() },
                recheckBeforeSubmit = { null },
                persistVerifiedResult = { _, _, _ -> }, // Direct fixture has no session-owned archive.
                beforeSubmit = { _, _ -> }, // Direct client fixture has no persisted ToolCall.
            )
        return boundTestExecutor(workspace, executor)
    }

    /** The gate the module uses: local state + the persisted anchor (no bind). */
    private fun supervisorGate(): LinuxRuntimeGate {
        val cause = supervisor.checkLocalState()
        return when {
            cause != null -> {
                when (cause) {
                    com.helix.runtime.proot.ipc.UnavailableCause.NOT_INSTALLED -> {
                        LinuxRuntimeGate.NOT_INSTALLED
                    }

                    else -> {
                        LinuxRuntimeGate.DISABLED_OR_FORCED_STOPPED
                    }
                }
            }

            supervisor.installationReady() -> {
                LinuxRuntimeGate.READY
            }

            else -> {
                LinuxRuntimeGate.NEEDS_MAINTENANCE
            }
        }
    }

    private fun newWorkspace(): File =
        File(context.filesDir, "workspaces/app/test-${java.util.UUID.randomUUID()}").canonicalFile.also {
            check(it.mkdirs())
            scratch += it
        }

    /** Fresh host-side marker (test process filesDir): proof the test body ran. */
    private var ranMarker: File? = null

    private fun markRan(tag: String) {
        val m = File(context.filesDir, tag)
        m.writeText("ran at " + System.currentTimeMillis())
        ranMarker = m
    }

    private fun nextId(): String = counter.incrementAndGet().toString()

    private fun runOnWorker(
        timeoutMs: Long = 120_000L,
        block: () -> Unit,
    ) {
        val future = CompletableFuture.runAsync { block() }
        future.get(timeoutMs, TimeUnit.MILLISECONDS)
    }

    @Suppress("SwallowedException") // a missing companion package is the expected absent state
    private fun companionAppInfo(ctx: Context): ApplicationInfo? =
        try {
            ctx.packageManager
                .getPackageInfo(
                    context.packageName,
                    0,
                ).applicationInfo
        } catch (e: PackageManager.NameNotFoundException) {
            null
        }

    private fun companionInstalled(ctx: Context): Boolean = companionAppInfo(ctx) != null

    private fun probeStoppedState(ctx: Context): Boolean {
        val appInfo = companionAppInfo(ctx) ?: return false
        return appInfo.flags and ApplicationInfo.FLAG_STOPPED != 0
    }
}
