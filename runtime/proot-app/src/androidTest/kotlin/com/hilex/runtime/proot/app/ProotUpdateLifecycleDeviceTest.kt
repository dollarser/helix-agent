package com.hilex.runtime.proot.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hilex.runtime.proot.core.InstallOutcome
import com.hilex.runtime.proot.core.RollbackOutcome
import com.hilex.runtime.proot.core.RootFsInstaller
import com.hilex.runtime.proot.core.RuntimeInstallation
import com.hilex.runtime.proot.core.RuntimeInstallationState
import com.hilex.runtime.proot.core.RuntimeLockCodec
import com.hilex.runtime.proot.core.RuntimeTreeDeletion
import com.hilex.runtime.proot.ipc.ProotJobState
import com.hilex.runtime.proot.ipc.ProotRuntimeProtocol
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Bundled runtime legal content, installation, rollback and removal. */
@RunWith(AndroidJUnit4::class)
class ProotUpdateLifecycleDeviceTest {
    private lateinit var context: Context
    private lateinit var runtimeRoot: File
    private var originalActive: String? = null

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        runtimeRoot = ProotRuntimeInstaller.runtimeRoot(context)
        ensureActiveRuntime()
        originalActive = RootFsInstaller.currentActive(runtimeRoot)?.installId
    }

    @After
    fun tearDown() {
        // Leave the device with a working active install (the suite baseline):
        // a test that removed it reinstalls; one that installed an extra version
        // rolls nothing back (the extra version stays as rollback — harmless).
        RootFsInstaller.currentActive(runtimeRoot)?.let { return }
        val lock = ProotRuntimeInstaller.loadEmbeddedLock(context)
        val outcome =
            RootFsInstaller.install(
                ProotRuntimeInstaller.buildInstallRequest(
                    context,
                    lock,
                    ProotNative.pageSizeBytes(),
                    System.currentTimeMillis(),
                ),
            )
        assertTrue("teardown reinstall failed: $outcome", outcome is InstallOutcome.Success)
    }

    private fun ensureActiveRuntime() {
        RootFsInstaller.currentActive(runtimeRoot)?.let { return }
        installEmbedded()
    }

    /** Installs one more embedded version; returns the new active install id. */
    private fun installEmbedded(root: File = runtimeRoot): String {
        val lock = ProotRuntimeInstaller.loadEmbeddedLock(context)
        val outcome =
            RootFsInstaller.install(
                ProotRuntimeInstaller
                    .buildInstallRequest(
                        context,
                        lock,
                        ProotNative.pageSizeBytes(),
                        System.currentTimeMillis(),
                    ).copy(runtimeRoot = root),
            )
        assertTrue("install failed: $outcome", outcome is InstallOutcome.Success)
        return (outcome as InstallOutcome.Success).installId
    }

    @Test
    fun theLegalActivityRemainsPrivateToTheHostRuntimeProcess() {
        val pm = context.packageManager
        val info =
            pm.getActivityInfo(
                android.content.ComponentName(
                    context.packageName,
                    ProotRuntimeProtocol.LEGAL_ACTIVITY_CLASS,
                ),
                0,
            )
        assertFalse("integrated legal activity must remain private", info.exported)
        assertEquals("${context.packageName}:proot", info.processName)
        assertNull(info.permission)
    }

    @Test
    fun theLegalPageContentIsOfflineAndCarriesTheEmbeddedLock() {
        val lock = ProotRuntimeInstaller.loadEmbeddedLock(context)
        val page = ProotLegalPage.build(context, lock)
        // Offline notice (HXA-087 离线 notice):
        for (notice in context.resources.getStringArray(R.array.proot_legal_offline_notice)) {
            assertTrue("localized offline notice missing", notice in page)
        }
        assertTrue("offline page subtitle missing", context.getString(R.string.proot_legal_page_subtitle) in page)
        // Build manifest (HXA-087 build manifest): canonical fingerprint + ABI:
        assertTrue("canonical lock fingerprint missing", RuntimeLockCodec.sha256Hex(lock) in page)
        assertTrue("ABI missing", lock.abi.wire in page)
        // Per-component source URLs (HXA-087 source URL; displayed, never fetched):
        for (component in lock.components) {
            assertTrue(
                "component ${component.id} url missing from the page",
                component.url in page,
            )
            assertTrue(
                "component ${component.id} license missing",
                component.license.spdx in page,
            )
        }
        // Full embedded license texts (offline 法律页): every distinct textRef of
        // the embedded lock must be present verbatim (the page is the obligation).
        val distinctTextRefs = lock.components.map { it.license.textRef }.toSet()
        for (ref in distinctTextRefs) {
            val text =
                context.assets
                    .open("runtime/$ref")
                    .bufferedReader()
                    .use { it.readText() }
            assertTrue(
                "license text for $ref not shown in full",
                page.contains(text),
            )
        }
    }

    @Test
    fun theHostCanStartItsPrivateLegalActivity() {
        context.startActivity(
            android.content
                .Intent()
                .setComponent(
                    android.content.ComponentName(
                        context.packageName,
                        ProotRuntimeProtocol.LEGAL_ACTIVITY_CLASS,
                    ),
                ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    @Test
    fun aSecondInstallKeepsARollbackAndRollbackRestoresTheFirst() {
        val first = RootFsInstaller.currentActive(runtimeRoot)!!.installId
        assertEquals(first, originalActive)
        val second = installEmbedded()
        assertTrue(second != first)
        val rollbackId = RootFsInstaller.currentRollback(runtimeRoot)?.installId
        assertEquals("the first install must be kept as the rollback", first, rollbackId)
        val lock = ProotRuntimeInstaller.loadEmbeddedLock(context)
        assertEquals(
            RuntimeInstallationState.PREPARED,
            RuntimeInstallation.inspect(runtimeRoot, lock).state,
        )
        // Rollback: pointers swap, no files move, the FIRST version is active again:
        val outcome =
            RootFsInstaller.activateRollback(runtimeRoot, System.currentTimeMillis())
        assertTrue("rollback must succeed, got: $outcome", outcome is RollbackOutcome.Done)
        assertEquals(first, (outcome as RollbackOutcome.Done).newActiveId)
        assertEquals(second, RootFsInstaller.currentRollback(runtimeRoot)?.installId)
        // The rolled-back (first) version still RUNS a real job:
        val runner = ProotJobRunner.get(context)
        val job = runEchoJob(runner, "rollback-still-runs-" + first)
        assertEquals(ProotJobState.SUCCEEDED, job.first.state)
        assertEquals(0, job.second)
    }

    @Test
    fun rollbackWithoutARollbackVersionIsNoRollback() {
        val root = File(context.filesDir, "rollback-test-${java.util.UUID.randomUUID()}")
        try {
            val activeId = installEmbedded(root)
            assertEquals(activeId, RootFsInstaller.currentActive(root)?.installId)
            assertNull(RootFsInstaller.currentRollback(root))
            assertEquals(RollbackOutcome.NoRollback, RootFsInstaller.activateRollback(root, System.currentTimeMillis()))
            assertEquals(activeId, RootFsInstaller.currentActive(root)?.installId)
            assertNull(RootFsInstaller.currentRollback(root))
        } finally {
            assertTrue("could not remove isolated installation", RuntimeTreeDeletion.remove(root))
        }
    }

    @Test
    fun removalDeletesTheRuntimeTreeAndNothingElse() {
        // A sibling file in the companion's filesDir must survive the removal
        // (the scoping property: ONLY filesDir/runtime may be deleted):
        val sibling = File(context.filesDir, "keep-me-" + System.nanoTime())
        sibling.writeText("survivor")
        val activeBefore = RootFsInstaller.currentActive(runtimeRoot)
        assertNotNull(activeBefore)
        val result = ProotRuntimeRemoval.remove(runtimeRoot)
        assertTrue("removal must report success", result.removed)
        assertTrue("removal must report the previous active install", result.hadActive)
        assertEquals(activeBefore!!.installId, result.activeInstallId)
        assertTrue("the runtime state tree must be gone", !runtimeRoot.exists())
        assertNull(RootFsInstaller.currentActive(runtimeRoot))
        assertTrue("the sibling file must survive", sibling.exists() && sibling.readText() == "survivor")
        sibling.delete()
        // The install path works again from the clean slate:
        installEmbedded()
    }

    @Test
    fun removalRefusesAWrongRoot() {
        // Defense: a caller bug that passes any OTHER directory is refused
        // (fail closed), never silently deleted:
        val foreign = File(context.filesDir, "not-runtime-" + System.nanoTime()).apply { mkdirs() }
        File(foreign, "x.txt").writeText("x")
        val refused =
            runCatching { ProotRuntimeRemoval.remove(foreign) }.exceptionOrNull()
        assertTrue(
            "removal must refuse a non-runtime root (got: $refused)",
            refused is IllegalArgumentException,
        )
        assertTrue("the foreign directory must be untouched", foreign.exists())
        foreign.deleteRecursively()
    }

    @Suppress("LongMethod")
    private fun runEchoJob(
        runner: ProotJobRunner,
        token: String,
    ): Pair<com.hilex.runtime.proot.ipc.ProotJobRecord, Int> {
        val jobId =
            "job_" + (0 until 12).map { "0123456789ab"[(Math.random() * 12).toInt()] }.joinToString("")
        val cacheDir = File(context.cacheDir, "upd-$jobId").apply { mkdirs() }
        val emptyManifest =
            com.hilex.runtime.proot.core.JobManifestCodec.encode(
                com.hilex.runtime.proot.core
                    .JobManifest(emptyList()),
            )
        val archive = File(cacheDir, "input.zip")
        com.hilex.runtime.proot.core
            .JobZipWriter(archive.outputStream())
            .use { it.writeManifest(emptyManifest) }
        val inputSha =
            com.hilex.runtime.proot.core.sha256Hex(
                java.security.MessageDigest
                    .getInstance("SHA-256")
                    .apply { update(emptyManifest.encodeToByteArray()) },
            )
        val spec =
            com.hilex.runtime.proot.ipc.ProotJobSpec(
                executionId = "exec-upd-" + System.nanoTime().toUInt().toString(16),
                jobId = jobId,
                command =
                    com.hilex.runtime.proot.ipc.ProotJobCommand.Argv(
                        listOf("/bin/sh", "-c", "echo $token"),
                    ),
                relativeWorkingDirectory = "",
                environment = mapOf("PATH" to "/usr/bin:/bin", "HOME" to "/root"),
                deadlineMs = 60_000L,
                maxOutputBytes = 1_048_576L,
                inputManifestSha256 = inputSha,
            )
        val inputPfd =
            android.os.ParcelFileDescriptor.open(archive, android.os.ParcelFileDescriptor.MODE_READ_ONLY)
        val outputFile = File(cacheDir, "output.zip")
        val outputPfd =
            android.os.ParcelFileDescriptor.open(
                outputFile,
                android.os.ParcelFileDescriptor.MODE_CREATE or android.os.ParcelFileDescriptor.MODE_WRITE_ONLY,
            )
        val result = runner.submit(spec, inputPfd, outputPfd)
        assertTrue(
            "submit must be accepted, got: $result",
            result is com.hilex.runtime.proot.ipc.ProotJobSubmitResult.Accepted,
        )
        val start = System.currentTimeMillis()
        while (System.currentTimeMillis() - start < 120_000L) {
            val record = runner.query(jobId) ?: error("job disappeared: $jobId")
            if (record.state.isTerminal) return Pair(record, record.exitCode ?: -1)
            Thread.sleep(200L)
        }
        error("job $jobId did not reach a terminal state in 120s")
    }
}
