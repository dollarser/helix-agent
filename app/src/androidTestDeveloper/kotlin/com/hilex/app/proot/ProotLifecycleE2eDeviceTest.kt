package com.hilex.app.proot

import android.app.ActivityManager
import android.content.Context
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.core.model.CancelSignal
import com.hilex.runtime.proot.client.ProotConnection
import com.hilex.runtime.proot.client.ProotJobClient
import com.hilex.runtime.proot.client.ProotRuntimeSupervisor
import com.hilex.runtime.proot.core.LiveJobWorkspace
import com.hilex.runtime.proot.ipc.ProotJobCommand
import com.hilex.runtime.proot.ipc.ProotJobState
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolExecutorResult
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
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

    @After
    fun cleanScratch() {
        scratch.forEach { it.deleteRecursively() }
        scratch.clear()
    }

    // ------------------------------------------------------------------ phases

    private fun verifyFirstJobBindsCold() {
        assertEquals(null, supervisor.checkLocalState())
        val processes = context.getSystemService(ActivityManager::class.java).runningAppProcesses
        check(processes.none { it.processName == context.packageName + ":proot" }) { "Runtime was not cold" }
        runOnWorker(timeoutMs = 180_000L) {
            val workspace = newWorkspace()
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

    private fun deathRun(): String {
        val run = InstrumentationRegistry.getArguments().getString("prootDeathRun")
        org.junit.Assume.assumeTrue("Requires the integrated runtime host driver", run != null)
        return requireNotNull(run).also { require(it.matches(Regex("[0-9a-f]{32}"))) }
    }

    @Test
    fun coldJobSucceedsThenRunningJobObservesPrivateProcessDeath() {
        val run = deathRun()
        if (!supervisor.installationReady()) ensureInstalledRuntime(context)
        verifyFirstJobBindsCold()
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

    private fun sleepSpec(secs: Long): Pair<com.hilex.runtime.proot.ipc.ProotJobSpec, File> {
        val cacheDir = File(context.filesDir, "lc-spec-" + nextId()).apply { mkdirs() }
        scratch += cacheDir
        val manifest =
            com.hilex.runtime.proot.core.JobManifestCodec.encode(
                com.hilex.runtime.proot.core
                    .JobManifest(emptyList()),
            )
        val archive = File(cacheDir, "input.zip")
        com.hilex.runtime.proot.core.JobZipWriter(archive.outputStream()).use { writer ->
            writer.writeManifest(manifest)
        }
        // The wire field is the canonical MANIFEST-DOCUMENT hash (the
        // manifest.json bytes), exactly like the production tool computes it.
        val inputSha =
            java.security.MessageDigest
                .getInstance("SHA-256")
                .digest(manifest.encodeToByteArray())
                .joinToString("") { b -> "%02x".format(b) }
        return com.hilex.runtime.proot.ipc.ProotJobSpec(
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
                com.hilex.runtime.proot.ipc.ProotJobCommand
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
            executionTarget = com.hilex.core.model.ExecutionTargetType.LOCAL_PROOT,
            deadline = Instant.now().plusSeconds(170),
            cancel =
                object : CancelSignal {
                    override fun isCancelled(): Boolean = false
                },
        )

    private fun productionExecutor(workspace: File): LinuxRunTool.LinuxExecutor {
        val scratchRoot = File(context.filesDir, "proot-lc-e2e-" + nextId())
        scratch += scratchRoot
        val executor =
            LinuxJobExecution(
                client = jobClient,
                gate = { LinuxRuntimeGate.READY },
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

    private fun newWorkspace(): File =
        File(context.filesDir, "workspaces/app/test-${java.util.UUID.randomUUID()}").canonicalFile.also {
            check(it.mkdirs())
            scratch += it
        }

    private fun nextId(): String = counter.incrementAndGet().toString()

    private fun runOnWorker(
        timeoutMs: Long = 120_000L,
        block: () -> Unit,
    ) {
        val future = CompletableFuture.runAsync { block() }
        future.get(timeoutMs, TimeUnit.MILLISECONDS)
    }
}
