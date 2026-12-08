package com.hilex.runtime.proot.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.tukaani.xz.LZMA2Options
import org.tukaani.xz.XZOutputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import java.security.MessageDigest

class RootFsInstallerTest {
    @Rule
    @JvmField
    var tmp = TemporaryFolder()

    @Test fun readinessUsesInstalledFilesWithoutAManualVerificationRecord() {
        val root = tmp.newFolder("runtime")
        val req = request(root)
        assertEquals(RuntimeInstallationState.NOT_PREPARED, RuntimeInstallation.inspect(root, req.lock).state)
        val success = RootFsInstaller.install(req) as InstallOutcome.Success
        assertEquals(RuntimeInstallationState.PREPARED, RuntimeInstallation.inspect(root, req.lock).state)
        File(root, "${success.installId}/bin/loader").delete()
        assertEquals(RuntimeInstallationState.DAMAGED, RuntimeInstallation.inspect(root, req.lock).state)
    }

    @Test fun changedBundledVersionRequiresUpdateInsteadOfAcceptingAnOldReceipt() {
        val root = tmp.newFolder("runtime")
        val req = request(root)
        RootFsInstaller.install(req)
        val changed = req.lock.copy(components = req.lock.components.map { it.copy(version = it.version + "-new") })
        assertEquals(RuntimeInstallationState.UPDATE_REQUIRED, RuntimeInstallation.inspect(root, changed).state)
    }

    @Test fun provenanceOnlyChangesDoNotRequireReinstallOrRewriteInstalledReceipt() {
        val root = tmp.newFolder("runtime")
        val req = request(root)
        val installed = RootFsInstaller.install(req) as InstallOutcome.Success
        val receipt = File(root, "${installed.installId}/manifest.json")
        val original = receipt.readBytes()
        val changed =
            req.lock.copy(
                components =
                    req.lock.components.reversed().map {
                        it.copy(
                            url = "https://example.test/mirror/${it.id}",
                            source = it.source.copy(repository = "https://example.test/source"),
                        )
                    },
            )
        assertEquals(RuntimeInstallationState.PREPARED, RuntimeInstallation.inspect(root, changed).state)
        assertTrue(original.contentEquals(receipt.readBytes()))
        File(root, "${installed.installId}/bin/loader").delete()
        assertEquals(RuntimeInstallationState.DAMAGED, RuntimeInstallation.inspect(root, changed).state)
    }

    @Test fun changedArtifactHashOrSizeStillRequiresUpdate() {
        val root = tmp.newFolder("runtime")
        val req = request(root)
        RootFsInstaller.install(req)
        val component = req.lock.components.first()
        val replacements = listOf(component.copy(sha256 = "a".repeat(64)), component.copy(size = component.size + 1))
        replacements.forEach { replacement ->
            val changed = req.lock.copy(components = listOf(replacement) + req.lock.components.drop(1))
            assertEquals(
                RuntimeInstallationState.UPDATE_REQUIRED,
                RuntimeInstallation.inspect(root, changed).state,
            )
        }
    }

    @Test fun missingOrCorruptManifestCannotClaimPrepared() {
        val root = tmp.newFolder("runtime")
        val req = request(root)
        val installed = RootFsInstaller.install(req) as InstallOutcome.Success
        val manifest = File(root, "${installed.installId}/manifest.json")
        val original = manifest.readText()
        manifest.writeText("broken")
        assertEquals(RuntimeInstallationState.DAMAGED, RuntimeInstallation.inspect(root, req.lock).state)
        manifest.delete()
        assertEquals(RuntimeInstallationState.DAMAGED, RuntimeInstallation.inspect(root, req.lock).state)
        manifest.writeText(original)
        assertEquals(RuntimeInstallationState.PREPARED, RuntimeInstallation.inspect(root, req.lock).state)
    }

    @Test fun missingOrCorruptActivationCanBeRecoveredWithoutReplacingTheEnvironment() {
        for (missing in listOf(true, false)) {
            val root = tmp.newFolder()
            val req = request(root)
            val installed = RootFsInstaller.install(req) as InstallOutcome.Success
            val saved = File(root, "${installed.installId}/home/saved").apply { writeText("keep") }
            val pointer = File(root, "state/active.json")
            if (missing) assertTrue(pointer.delete()) else pointer.writeText("broken")
            val changed = req.lock.copy(components = req.lock.components.map { it.copy(version = it.version + "-new") })
            val currentLock = if (missing) req.lock else changed
            val candidate = RuntimeInstallation.inspect(root, currentLock)
            assertEquals(RuntimeInstallationState.RECOVERY_AVAILABLE, candidate.state)
            assertEquals(installed.installId, candidate.manifest?.installId)
            assertTrue(RootFsInstaller.install(request(root)) is InstallOutcome.Failure)
            assertEquals(if (missing) null else "broken", pointer.takeIf { it.exists() }?.readText())
            val result =
                RuntimeInstallation.recoverActivation(
                    root,
                    currentLock,
                    req.facts,
                    installed.installId,
                    RuntimeRecoverySource.SOLE_INSTALLATION,
                )
            assertEquals(
                if (missing) RuntimeInstallationState.PREPARED else RuntimeInstallationState.UPDATE_REQUIRED,
                result.state,
            )
            assertEquals(installed.installId, RootFsInstaller.currentActive(root)?.installId)
            assertEquals("keep", saved.readText())
        }
    }

    @Test fun ambiguousOrUnverifiedIdentityNeverWritesActivationOrSweepsVersions() {
        val root = tmp.newFolder()
        val req = request(root)
        val installed = RootFsInstaller.install(req) as InstallOutcome.Success
        val pointer = File(root, "state/active.json").apply { writeText("broken") }
        val other = File(root, "inst_000000000000").apply { mkdir() }

        fun assertRefused() {
            assertEquals(RuntimeInstallationState.RESET_REQUIRED, RuntimeInstallation.inspect(root, req.lock).state)
            assertTrue(
                runCatching {
                    RuntimeInstallation.recoverActivation(
                        root,
                        req.lock,
                        req.facts,
                        installed.installId,
                        RuntimeRecoverySource.SOLE_INSTALLATION,
                    )
                }.isFailure,
            )
            assertTrue(RootFsInstaller.install(request(root)) is InstallOutcome.Failure)
            assertEquals("broken", pointer.readText())
        }
        assertRefused()
        assertTrue(other.delete())
        val rollback = File(root, "state/rollback.json").apply { writeText("broken") }
        assertRefused()
        assertTrue(rollback.delete())
        assertTrue(File(root, "${installed.installId}/bin/loader").delete())
        assertRefused()
    }

    @Test fun recordedRollbackRestoresOnlyTheConfirmedCopyAndRetainsDisplacedDataAcrossInstalls() {
        val root = tmp.newFolder()
        val req = request(root)
        val backup = (RootFsInstaller.install(req) as InstallOutcome.Success).installId
        val oldActive = (RootFsInstaller.install(request(root)) as InstallOutcome.Success).installId
        val backupHome = File(root, "$backup/home/saved").apply { writeText("backup") }
        val displaced = File(root, "$oldActive/home/saved").apply { writeText("displaced") }
        val pointer = File(root, "state/active.json")
        assertTrue(pointer.delete())
        val candidate = RuntimeInstallation.inspect(root, req.lock)
        assertEquals(RuntimeInstallationState.RECOVERY_AVAILABLE, candidate.state)
        assertEquals(RuntimeRecoverySource.RECORDED_ROLLBACK, candidate.recoverySource)
        assertEquals(backup, candidate.manifest?.installId)
        assertTrue(RootFsInstaller.install(request(root)) is InstallOutcome.Failure)

        fun recover(source: RuntimeRecoverySource) =
            RuntimeInstallation.recoverActivation(root, req.lock, req.facts, backup, source)
        assertTrue(runCatching { recover(RuntimeRecoverySource.SOLE_INSTALLATION) }.isFailure)
        assertFalse(pointer.exists())
        val blockedRetention = File(root, "state/retained").apply { writeText("not a directory") }
        assertTrue(runCatching { recover(RuntimeRecoverySource.RECORDED_ROLLBACK) }.isFailure)
        assertFalse(pointer.exists())
        assertEquals(backup, RootFsInstaller.currentRollback(root)?.installId)
        assertTrue(blockedRetention.delete())
        val result = recover(RuntimeRecoverySource.RECORDED_ROLLBACK)
        assertEquals(RuntimeInstallationState.PREPARED, result.state)
        assertEquals(backup, RootFsInstaller.currentActive(root)?.installId)
        assertEquals(null, RootFsInstaller.currentRollback(root))
        assertEquals("backup", backupHome.readText())
        val next = RootFsInstaller.install(request(root)) as InstallOutcome.Success
        assertEquals(backup, next.rollbackId)
        assertEquals("backup", backupHome.readText())
        val latest = RootFsInstaller.install(request(root)) as InstallOutcome.Success
        assertEquals(next.installId, latest.rollbackId)
        assertEquals(latest.installId, RootFsInstaller.currentActive(root)?.installId)
        assertEquals("displaced", displaced.readText())
    }

    @Test fun reinstallAfterAnInterruptedSwapNeverDeletesItsOwnRollback() {
        val root = tmp.newFolder()
        val req = request(root)
        val old = (RootFsInstaller.install(req) as InstallOutcome.Success).installId
        File(root, "state/active.json").copyTo(File(root, "state/rollback.json"))
        val saved = File(root, "$old/home/saved").apply { writeText("keep") }
        val next = RootFsInstaller.install(request(root)) as InstallOutcome.Success
        assertEquals(old, next.rollbackId)
        assertEquals(next.installId, RootFsInstaller.currentActive(root)?.installId)
        assertEquals(old, RootFsInstaller.currentRollback(root)?.installId)
        assertEquals("keep", saved.readText())
    }

    @Test fun invalidRecordedRollbackDoesNotFallBackToAnotherValidVersion() {
        val root = tmp.newFolder()
        val req = request(root)
        val backup = (RootFsInstaller.install(req) as InstallOutcome.Success).installId
        val oldActive = (RootFsInstaller.install(request(root)) as InstallOutcome.Success).installId
        File(root, "state/active.json").writeText("broken")
        File(root, "$backup/manifest.json").writeText("broken")
        assertEquals(RuntimeInstallationState.RESET_REQUIRED, RuntimeInstallation.inspect(root, req.lock).state)
        assertEquals(backup, RootFsInstaller.currentRollback(root)?.installId)
        assertTrue(File(root, "$oldActive/home").isDirectory)
    }

    @Test fun recoveryRechecksLockExpectedIdentityAndStructuralSmokeBeforeWriting() {
        val root = tmp.newFolder()
        val req = request(root)
        val installed = RootFsInstaller.install(req) as InstallOutcome.Success
        val pointer = File(root, "state/active.json")
        assertTrue(pointer.delete())

        fun refused(id: String) =
            runCatching {
                RuntimeInstallation.recoverActivation(
                    root,
                    req.lock,
                    req.facts,
                    id,
                    RuntimeRecoverySource.SOLE_INSTALLATION,
                )
            }.isFailure
        checkNotNull(InstallState.acquireStateLock(root)).use { assertTrue(refused(installed.installId)) }
        assertTrue(refused("different"))
        assertFalse(pointer.exists())
        val node = File(root, "${installed.installId}/rootfs/usr/bin/node")
        node.writeBytes(node.readBytes().apply { this[18] = 0 })
        assertTrue(refused(installed.installId))
        assertFalse(pointer.exists())
        assertEquals(RuntimeInstallationState.RESET_REQUIRED, RuntimeInstallation.inspect(root, req.lock).state)
    }

    @Test fun installedIdentityAndActivationMustMatch() {
        val root = tmp.newFolder("runtime")
        val req = request(root)
        val installed = RootFsInstaller.install(req) as InstallOutcome.Success
        val file = File(root, "${installed.installId}/manifest.json")
        val original = RuntimeManifestCodec.parseManifest(file.readText())
        file.writeText(RuntimeManifestCodec.encodeManifest(original.copy(installId = "inst_000000000000")))
        assertEquals(RuntimeInstallationState.DAMAGED, RuntimeInstallation.inspect(root, req.lock).state)
    }

    @Test fun explicitCheckPersistsFailureAndReinstallRestoresReadiness() {
        val root = tmp.newFolder("runtime")
        val req = request(root)
        val installed = RootFsInstaller.install(req) as InstallOutcome.Success
        val file = File(root, "${installed.installId}/rootfs/usr/bin/node")
        val bytes = file.readBytes()
        bytes[18] = 0 // Wrong ELF machine while all required files still exist.
        file.writeBytes(bytes)
        val checked = RuntimeInstallation.check(root, req.lock, req.facts)
        assertEquals(SmokeStatus.FAILED, checked.status)
        assertEquals(RuntimeInstallationState.DAMAGED, RuntimeInstallation.inspect(root, req.lock).state)
        assertTrue(RootFsInstaller.install(request(root)) is InstallOutcome.Success)
        assertEquals(RuntimeInstallationState.PREPARED, RuntimeInstallation.inspect(root, req.lock).state)
    }

    @Test fun explicitCheckKeepsOriginalInstallationIdentity() {
        val root = tmp.newFolder("runtime")
        val req = request(root)
        val installed = RootFsInstaller.install(req) as InstallOutcome.Success
        assertEquals(SmokeStatus.PASSED, RuntimeInstallation.check(root, req.lock, req.facts).status)
        assertEquals(installed.installId, RootFsInstaller.currentActive(root)?.installId)
    }

    @Test fun concurrentFirstUseInstallsOnlyOnceAndNeverReplacesExistingEnvironment() {
        val root = tmp.newFolder("runtime")
        val req = request(root)
        val preparation = RuntimePreparation()
        val installs =
            java.util.concurrent.atomic
                .AtomicInteger()
        val pool =
            java.util.concurrent.Executors
                .newFixedThreadPool(4)
        try {
            val futures =
                (1..4).map {
                    pool.submit<RuntimeInstallation> {
                        preparation.ensurePrepared(
                            { RuntimeInstallation.inspect(root, req.lock) },
                            {
                                installs.incrementAndGet()
                                RootFsInstaller.install(req)
                            },
                        )
                    }
                }
            futures.forEach { assertEquals(RuntimeInstallationState.PREPARED, it.get().state) }
            assertEquals(1, installs.get())
        } finally {
            pool.shutdownNow()
        }
        val manifest = RuntimeInstallation.inspect(root, req.lock).manifest!!
        File(root, "${manifest.installId}/bin/loader").delete()
        org.junit.Assert.assertThrows(IllegalStateException::class.java) {
            preparation.ensurePrepared({ RuntimeInstallation.inspect(root, req.lock) }) {
                error("Must not silently repair")
            }
        }
        assertEquals(1, installs.get())
    }

    @Test fun failedFirstPreparationIsNeverReportedAsPrepared() {
        val root = tmp.newFolder("runtime")
        val req = request(root, pageSize = 65536)
        org.junit.Assert.assertThrows(IllegalStateException::class.java) {
            RuntimePreparation().ensurePrepared({ RuntimeInstallation.inspect(root, req.lock) }) {
                RootFsInstaller.install(req)
            }
        }
        assertEquals(RuntimeInstallationState.NOT_PREPARED, RuntimeInstallation.inspect(root, req.lock).state)
    }

    // --- fakes ------------------------------------------------------------------

    private val elf = SyntheticElf.elf64Le()
    private val fakeSha = "ab".repeat(32)

    private fun tarBytes(): ByteArray =
        SyntheticTar.archive(
            SyntheticTar.Entry("etc/", type = '5', mode = 0x1ED),
            SyntheticTar.Entry("bin/", type = '5', mode = 0x1ED),
            SyntheticTar.Entry("bin/sh", content = "#!/bin/sh\n", mode = 0x1ED),
            SyntheticTar.Entry("bin/bash", content = elf, mode = 0x1ED),
            SyntheticTar.Entry("bin/busybox", content = elf, mode = 0x1ED),
            SyntheticTar.Entry("lib/", type = '5', mode = 0x1ED),
            SyntheticTar.Entry("lib/ld-musl-aarch64.so.1", content = elf, mode = 0x1ED),
            SyntheticTar.Entry("usr/", type = '5', mode = 0x1ED),
            SyntheticTar.Entry("usr/bin/", type = '5', mode = 0x1ED),
            SyntheticTar.Entry("usr/bin/git", content = elf, mode = 0x1ED),
            SyntheticTar.Entry("usr/bin/python3", content = elf, mode = 0x1ED),
            SyntheticTar.Entry("usr/bin/node", content = elf, mode = 0x1ED),
            SyntheticTar.Entry("usr/bin/rg", content = elf, mode = 0x1ED),
            // An absolute target inside the tree (PRoot chroot semantics) and a
            // dangling runtime path: both must be legal, never host-resolved.
            SyntheticTar.Entry("etc/mtab", type = '2', linkTarget = "/proc/self/mounts"),
            SyntheticTar.Entry("usr/bin/rg.bak", type = '2', linkTarget = "rg"),
        )

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") {
            (it.toInt() and 0xFF).toString(16).padStart(2, '0')
        }

    private fun lockJson(archive: ByteArray): String =
        """
        {
          "lockVersion": 1,
          "abi": "arm64-v8a",
          "components": [
            {
              "id": "proot",
              "version": "5.1.107.92",
              "abi": "arm64-v8a",
              "url": "https://example.com/proot.deb",
              "size": 1,
              "sha256": "$fakeSha",
              "license": {
                "spdx": "GPL-2.0-or-later",
                "name": "PRoot",
                "textRef": "licenses/GPL-2.0-or-later.txt"
              },
              "source": {
                "repository": "https://github.com/termux/proot",
                "ref": "v5.1.107.92",
                "patches": []
              },
              "packages": []
            },
            {
              "id": "alpine-rootfs",
              "version": "3.22.5",
              "abi": "arm64-v8a",
              "url": "https://example.com/alpine-rootfs.tar",
              "size": ${archive.size},
              "sha256": "${sha256Hex(archive)}",
              "license": {
                "spdx": "NOASSERTION",
                "name": "Alpine Linux rootfs",
                "textRef": "licenses/ALPINE-README.md"
              },
              "source": {
                "repository": "https://dl-cdn.alpinelinux.org/alpine/v3.22",
                "ref": "releases/aarch64",
                "patches": []
              },
              "packages": [
                {"name": "bash", "version": "5.2.37-r0", "licenseSpdx": "GPL-3.0-or-later"},
                {"name": "git", "version": "2.49.1-r0", "licenseSpdx": "GPL-2.0-or-later"},
                {"name": "python3", "version": "3.12.14-r0", "licenseSpdx": "PSF-2.0"},
                {"name": "nodejs", "version": "22.23.2-r0", "licenseSpdx": "MIT"},
                {"name": "ripgrep", "version": "14.1.1-r0", "licenseSpdx": "(MIT OR Apache-2.0) AND Unicode-3.0"}
              ]
            }
          ]
        }
        """.trimIndent()

    private fun request(
        root: File,
        archive: ByteArray = tarBytes(),
        pageSize: Long = 4096L,
        installId: String = RootFsInstaller.newInstallId(),
        lockArchive: ByteArray = archive,
    ): InstallRequest {
        val lock = RuntimeLockCodec.parse(lockJson(lockArchive)).requireBaseline()
        return InstallRequest(
            runtimeRoot = root,
            lock = lock,
            rootfsArchiveStream = { ByteArrayInputStream(archive) },
            prootAssets =
                listOf(
                    ProotAssetSource("proot", { ByteArrayInputStream(elf) }),
                    ProotAssetSource("loader", { ByteArrayInputStream(elf) }),
                    ProotAssetSource("lib/libtalloc.so.2", { ByteArrayInputStream(elf) }),
                ),
            facts =
                InstallFacts(
                    pageSizeBytes = pageSize,
                    nowEpochMs = 1_767_225_600_000L,
                    installIdGenerator = { installId },
                ),
        )
    }

    private fun rootChildren(root: File): List<String> =
        root
            .listFiles()
            .orEmpty()
            .map { it.name }
            .sorted()

    // --- tests --------------------------------------------------------------------

    private fun compressedArchive(): ByteArray =
        ByteArrayOutputStream()
            .also { output ->
                XZOutputStream(output, LZMA2Options(1)).use { it.write(tarBytes()) }
            }.toByteArray()

    @Test
    fun compressedInstallPreservesOriginalLockIdentity() {
        val root = tmp.newFolder("compressed")
        val original = request(root)
        val outcome =
            RootFsInstaller.install(
                original.copy(
                    rootfsArchiveStream = {
                        RootFsCompression.open({ ByteArrayInputStream(compressedArchive()) }, tarBytes().size.toLong())
                    },
                ),
            )
        assertTrue("expected success, got $outcome", outcome is InstallOutcome.Success)
        val success = outcome as InstallOutcome.Success
        val manifest = RuntimeManifestCodec.parseManifest(File(root, "${success.installId}/manifest.json").readText())
        assertEquals(RuntimeLockCodec.sha256Hex(original.lock), manifest.lockSha256)
        assertTrue(File(root, "${success.installId}/rootfs/usr/bin/node").exists())
    }

    @Test
    fun compressedFailureKeepsActiveVersionAndCleansPartialTree() {
        val root = tmp.newFolder("compressed-failure")
        val first = RootFsInstaller.install(request(root)) as InstallOutcome.Success
        val encoded = compressedArchive().dropLast(3).toByteArray()
        val outcome =
            RootFsInstaller.install(
                request(root).copy(
                    rootfsArchiveStream = {
                        RootFsCompression.open({ ByteArrayInputStream(encoded) }, tarBytes().size.toLong())
                    },
                ),
            )
        assertTrue(outcome is InstallOutcome.Failure)
        assertEquals(first.installId, RootFsInstaller.currentActive(root)?.installId)
        assertFalse(root.listFiles().orEmpty().any { it.name.startsWith(".partial-") })
        assertTrue(File(root, "${first.installId}/rootfs/usr/bin/node").exists())
    }

    @Test
    fun aFreshInstallPromotesVerifiesAndActivates() {
        val root = tmp.newFolder("runtime")
        val req = request(root)
        val outcome = RootFsInstaller.install(req)
        assertTrue("expected success, got $outcome", outcome is InstallOutcome.Success)
        val success = outcome as InstallOutcome.Success
        val dir = File(root, success.installId)
        for (p in listOf(
            "manifest.json",
            "bin/proot",
            "bin/loader",
            "bin/lib/libtalloc.so.2",
            "rootfs/bin/sh",
            "rootfs/usr/bin/rg",
            "home",
            "tmp",
        )) {
            assertTrue("missing $p", File(dir, p).exists())
        }
        // symlink survived with its stored target (never host-resolved)
        val mtab = Files.readSymbolicLink(dir.toPath().resolve("rootfs/etc/mtab"))
        assertEquals("/proc/self/mounts", mtab.toString())
        // manifest parses through the strict codec; smoke + lock fingerprint recorded
        val manifest = RuntimeManifestCodec.parseManifest(File(dir, "manifest.json").readText())
        assertEquals(success.installId, manifest.installId)
        assertEquals(RuntimeLockCodec.sha256Hex(req.lock), manifest.lockSha256)
        assertEquals(SmokeStatus.PASSED, manifest.smoke?.status)
        assertTrue(manifest.smoke?.failures?.isEmpty() == true)
        // activation: active set, no rollback on a first install
        assertEquals(success.installId, RootFsInstaller.currentActive(root)?.installId)
        assertEquals(null, RootFsInstaller.currentRollback(root))
        assertFalse(File(File(root, "state"), "rollback.json").exists())
        // no partials left; only state + the version dir
        assertEquals(listOf(success.installId, "state"), rootChildren(root))
    }

    @Test
    fun symlinksAtRequiredRootfsPathsPassTheStructuralSmoke() {
        // The real rootfs multiplexes through symlinks (busybox layout):
        // bin/sh -> /bin/busybox, usr/bin/python3 -> python3.12, ... Absolute
        // targets are dangling on the host (macOS/Android) but must not fail the
        // structural check — under PRoot they resolve inside the chroot.
        val archive =
            SyntheticTar.archive(
                SyntheticTar.Entry("etc/", type = '5', mode = 0x1ED),
                SyntheticTar.Entry("bin/", type = '5', mode = 0x1ED),
                SyntheticTar.Entry("bin/busybox", content = elf, mode = 0x1ED),
                SyntheticTar.Entry("bin/sh", type = '2', linkTarget = "/bin/busybox"),
                SyntheticTar.Entry("bin/bash", type = '2', linkTarget = "busybox"),
                SyntheticTar.Entry("lib/", type = '5', mode = 0x1ED),
                SyntheticTar.Entry("lib/ld-musl-aarch64.so.1", content = elf, mode = 0x1ED),
                SyntheticTar.Entry("usr/", type = '5', mode = 0x1ED),
                SyntheticTar.Entry("usr/bin/", type = '5', mode = 0x1ED),
                SyntheticTar.Entry("usr/libexec/", type = '5', mode = 0x1ED),
                SyntheticTar.Entry("usr/libexec/git-core/", type = '5', mode = 0x1ED),
                SyntheticTar.Entry("usr/libexec/git-core/git", content = elf, mode = 0x1ED),
                SyntheticTar.Entry("usr/bin/git", type = '2', linkTarget = "/usr/libexec/git-core/git"),
                SyntheticTar.Entry("usr/bin/python3.12", content = elf, mode = 0x1ED),
                SyntheticTar.Entry("usr/bin/python3", type = '2', linkTarget = "python3.12"),
                SyntheticTar.Entry("usr/bin/node", content = elf, mode = 0x1ED),
                SyntheticTar.Entry("usr/bin/rg", content = elf, mode = 0x1ED),
            )
        val root = tmp.newFolder("symlink-smoke")
        val outcome = RootFsInstaller.install(request(root, archive = archive, lockArchive = archive))
        assertTrue("expected success, got $outcome", outcome is InstallOutcome.Success)
        assertEquals(SmokeStatus.PASSED, (outcome as InstallOutcome.Success).smoke.status)
    }

    @Test
    fun anUpdateKeepsOneRollbackAndSweepsOlderVersions() {
        val root = tmp.newFolder("runtime")
        val a = "inst_" + "aa".repeat(6)
        val b = "inst_" + "bb".repeat(6)
        val c = "inst_" + "cc".repeat(6)
        assertTrue(RootFsInstaller.install(request(root, installId = a)) is InstallOutcome.Success)
        val workspace = tmp.newFolder("workspace")
        val saved = File(workspace, "saved.txt").apply { writeText("keep") }
        Files.createSymbolicLink(File(root, "$a/workspace").toPath(), workspace.toPath())
        assertTrue(RootFsInstaller.install(request(root, installId = b)) is InstallOutcome.Success)
        val outcomeC = RootFsInstaller.install(request(root, installId = c))
        assertTrue(outcomeC is InstallOutcome.Success)
        assertEquals(c, RootFsInstaller.currentActive(root)?.installId)
        assertEquals(b, RootFsInstaller.currentRollback(root)?.installId)
        // exactly two version directories remain: the old active kept, the older swept
        val versions =
            root
                .listFiles()
                .orEmpty()
                .filter { it.name.startsWith("inst_") }
                .map { it.name }
                .sorted()
        assertEquals(listOf(b, c), versions)
        // a stays until AFTER the activation writes, then is deleted by the old-rollback
        // cleanup (it is still referenced by rollback.json at sweep time, so not "swept").
        assertEquals(emptyList<String>(), (outcomeC as InstallOutcome.Success).swept)
        assertEquals("keep", saved.readText())
    }

    @Test
    fun aHashMismatchFailsBeforePromotionAndLeavesStateUntouched() {
        val root = tmp.newFolder("runtime")
        val first = "inst_" + "aa".repeat(6)
        assertTrue(RootFsInstaller.install(request(root, installId = first)) is InstallOutcome.Success)
        // second install with one tampered archive byte
        val bad = tarBytes().copyOf()
        bad[700] = (bad[700].toInt() xor 0xFF).toByte()
        val outcome = RootFsInstaller.install(request(root, archive = bad, installId = "inst_" + "bb".repeat(6)))
        assertTrue("expected failure, got $outcome", outcome is InstallOutcome.Failure)
        assertEquals("archive", (outcome as InstallOutcome.Failure).stage)
        // prior state fully intact, no partials
        assertEquals(first, RootFsInstaller.currentActive(root)?.installId)
        assertFalse(rootChildren(root).any { it.startsWith(".partial-") })
        assertEquals(listOf(first, "state"), rootChildren(root))
        // and the system recovers: a good install succeeds afterwards
        val third = "inst_" + "cc".repeat(6)
        assertTrue(RootFsInstaller.install(request(root, installId = third)) is InstallOutcome.Success)
        assertEquals(third, RootFsInstaller.currentActive(root)?.installId)
        assertEquals(first, RootFsInstaller.currentRollback(root)?.installId)
    }

    @Test
    fun anArchiveLongerThanTheLockFailsClosed() {
        val root = tmp.newFolder("runtime")
        val full = tarBytes()
        val extra = full + "garbage".encodeToByteArray()
        val outcome = RootFsInstaller.install(request(root, archive = extra, lockArchive = full))
        assertTrue(outcome is InstallOutcome.Failure)
        assertEquals("archive", (outcome as InstallOutcome.Failure).stage)
    }

    @Test
    fun aTruncatedArchiveFailsClosed() {
        val root = tmp.newFolder("runtime")
        val full = tarBytes()
        // The lock describes the full archive; the stream dies after one header block.
        val outcome = RootFsInstaller.install(request(root, archive = full.copyOf(512), lockArchive = full))
        assertTrue(outcome is InstallOutcome.Failure)
        assertEquals("archive", (outcome as InstallOutcome.Failure).stage)
    }

    @Test
    fun aZipSlipMemberPathIsRejected() {
        val root = tmp.newFolder("runtime")
        val evil =
            SyntheticTar.archive(
                SyntheticTar.Entry("bin/", type = '5'),
                SyntheticTar.Entry("../evil", content = "x"),
            )
        val outcome = RootFsInstaller.install(request(root, archive = evil))
        assertTrue(outcome is InstallOutcome.Failure)
        assertEquals("archive", (outcome as InstallOutcome.Failure).stage)
        assertFalse(File(root.parentFile, "evil").exists())
    }

    @Test
    fun aSymlinkEscapeIsRejected() {
        val root = tmp.newFolder("runtime")
        val evil =
            SyntheticTar.archive(
                SyntheticTar.Entry("etc/", type = '5'),
                SyntheticTar.Entry("etc/pwn", type = '2', linkTarget = "../../evil"),
            )
        val outcome = RootFsInstaller.install(request(root, archive = evil))
        assertTrue(outcome is InstallOutcome.Failure)
        assertEquals("archive", (outcome as InstallOutcome.Failure).stage)
    }

    @Test
    fun anInTreeDottedSymlinkIsAccepted() {
        // /etc/os-release -> ../usr/lib/os-release is the real Alpine shape: legal.
        val root = tmp.newFolder("runtime")
        val archive =
            rootfsArchive(
                elf,
                SyntheticTar.Entry("usr/lib/", type = '5'),
                SyntheticTar.Entry("usr/lib/os-release", content = "id=alpine\n"),
                SyntheticTar.Entry("etc/os-release", type = '2', linkTarget = "../usr/lib/os-release"),
            )
        val outcome = RootFsInstaller.install(request(root, archive = archive))
        assertTrue("expected success, got $outcome", outcome is InstallOutcome.Success)
        val id = (outcome as InstallOutcome.Success).installId
        val link =
            Files.readSymbolicLink(
                File(root, id).toPath().resolve("rootfs/etc/os-release"),
            )
        assertEquals("../usr/lib/os-release", link.toString())
        // and it resolves to content inside the tree
        val resolved = File(File(root, id), "rootfs/etc/os-release").toPath().toRealPath()
        assertEquals("id=alpine\n", Files.readString(resolved))
    }

    @Test
    fun aForbiddenMemberTypeIsRejected() {
        val root = tmp.newFolder("runtime")
        val evil = SyntheticTar.archive(SyntheticTar.forbidden("dev/null", type = '3'))
        val outcome = RootFsInstaller.install(request(root, archive = evil))
        assertTrue(outcome is InstallOutcome.Failure)
        assertEquals("archive", (outcome as InstallOutcome.Failure).stage)
    }

    private fun rootfsArchive(
        binary: ByteArray,
        vararg extra: SyntheticTar.Entry,
    ): ByteArray =
        SyntheticTar.archive(
            SyntheticTar.Entry("etc/", type = '5'),
            SyntheticTar.Entry("bin/", type = '5'),
            SyntheticTar.Entry("bin/sh", content = "#!/bin/sh\n"),
            SyntheticTar.Entry("bin/bash", content = binary, mode = 0x1ED),
            SyntheticTar.Entry("bin/busybox", content = binary, mode = 0x1ED),
            SyntheticTar.Entry("lib/", type = '5'),
            SyntheticTar.Entry("lib/ld-musl-aarch64.so.1", content = binary, mode = 0x1ED),
            SyntheticTar.Entry("usr/", type = '5'),
            SyntheticTar.Entry("usr/bin/", type = '5'),
            SyntheticTar.Entry("usr/bin/git", content = binary, mode = 0x1ED),
            SyntheticTar.Entry("usr/bin/python3", content = binary, mode = 0x1ED),
            SyntheticTar.Entry("usr/bin/node", content = binary, mode = 0x1ED),
            SyntheticTar.Entry("usr/bin/rg", content = binary, mode = 0x1ED),
            *extra,
        )

    @Test
    fun theElfPreCheckBlocksMisalignmentAtTheDevicePageSize() {
        val misaligned = SyntheticElf.elf64Le(pAlign = 0x1000L)
        val archive = rootfsArchive(misaligned)
        // 16 KiB page: 4 KiB-aligned ELFs must be blocked pre-activation
        val root = tmp.newFolder("runtime")
        val blocked = RootFsInstaller.install(request(root, archive = archive, pageSize = 16_384L))
        assertTrue(blocked is InstallOutcome.Failure)
        assertEquals("smoke", (blocked as InstallOutcome.Failure).stage)
        assertTrue(blocked.reason.contains("page alignment"))
        assertEquals(null, RootFsInstaller.currentActive(root))
        // the same archive passes on a 4 KiB device
        val root2 = tmp.newFolder("runtime2")
        assertTrue(
            RootFsInstaller.install(request(root2, archive = archive, pageSize = 4096L)) is InstallOutcome.Success,
        )
    }

    @Test
    fun theElfPreCheckBlocksAnAbiMismatch() {
        val x64 = SyntheticElf.elf64Le(machine = 62)
        val root = tmp.newFolder("runtime")
        val outcome = RootFsInstaller.install(request(root, archive = rootfsArchive(x64)))
        assertTrue(outcome is InstallOutcome.Failure)
        assertEquals("smoke", (outcome as InstallOutcome.Failure).stage)
        assertTrue(outcome.reason.contains("ABI mismatch"))
    }

    @Test
    fun theElfPreCheckRejectsAnUnverifiableProgramHeaderTable() {
        // An ELF whose e_phoff points past the smoke's bounded read prefix (64 KiB)
        // cannot have its PT_LOAD alignment verified — it must fail closed rather
        // than be skipped. The bound exists so a large member (51 MB in the
        // pinned rootfs) is never buffered whole in a memory-limited process.
        val phoffBeyondPrefix = SyntheticElf.elf64Le().copyOf()
        // NOTE: ByteBuffer.wrap(arr, off, len) wraps the WHOLE array at position
        // off (not a slice) — use a full-array wrap with an absolute put.
        java.nio.ByteBuffer
            .wrap(phoffBeyondPrefix)
            .order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .putLong(0x20, 0x0100_0000L)
        val root = tmp.newFolder("runtime")
        val outcome = RootFsInstaller.install(request(root, archive = rootfsArchive(phoffBeyondPrefix)))
        assertTrue(outcome is InstallOutcome.Failure)
        assertEquals("smoke", (outcome as InstallOutcome.Failure).stage)
        assertTrue(outcome.reason.contains("e_phoff out of bounds"))
    }

    @Test
    fun aCorruptActivationFileFailsClosed() {
        val root = tmp.newFolder("runtime")
        val first = "inst_" + "aa".repeat(6)
        assertTrue(RootFsInstaller.install(request(root, installId = first)) is InstallOutcome.Success)
        File(File(root, "state"), "active.json").writeText("{ not json")
        val outcome = RootFsInstaller.install(request(root, installId = "inst_" + "bb".repeat(6)))
        assertTrue(outcome is InstallOutcome.Failure)
        assertEquals("state", (outcome as InstallOutcome.Failure).stage)
    }

    @Test
    fun stalePartialsAndOrphansAreSwept() {
        val root = tmp.newFolder("runtime")
        val active = (RootFsInstaller.install(request(root)) as InstallOutcome.Success).installId
        File(root, "inst_" + "dd".repeat(6)).mkdirs() // orphan alongside an authoritative active version
        File(root, ".partial-junk").mkdirs() // crashed install remnant
        val workspace = tmp.newFolder("workspace")
        val saved = File(workspace, "saved.txt").apply { writeText("keep") }
        Files.createSymbolicLink(File(root, ".partial-junk/workspace").toPath(), workspace.toPath())
        Files.createSymbolicLink(File(root, ".partial-link").toPath(), workspace.toPath())
        val id = "inst_" + "ee".repeat(6)
        val outcome = RootFsInstaller.install(request(root, installId = id))
        assertTrue(outcome is InstallOutcome.Success)
        val swept = (outcome as InstallOutcome.Success).swept.sorted()
        assertEquals(listOf(".partial-junk", ".partial-link", "inst_" + "dd".repeat(6)), swept)
        assertEquals(listOf(active, id, "state").sorted(), rootChildren(root))
        assertEquals("keep", saved.readText())
    }

    @Test
    fun rollbackActivationSwapsThePointers() {
        val root = tmp.newFolder("runtime")
        val a = "inst_" + "aa".repeat(6)
        val b = "inst_" + "bb".repeat(6)
        assertTrue(RootFsInstaller.install(request(root, installId = a)) is InstallOutcome.Success)
        assertTrue(RootFsInstaller.install(request(root, installId = b)) is InstallOutcome.Success)
        val done = RootFsInstaller.activateRollback(root, 1_767_225_700_000L)
        assertTrue("expected Done, got $done", done is RollbackOutcome.Done)
        assertEquals(a, (done as RollbackOutcome.Done).newActiveId)
        assertEquals(b, done.newRollbackId)
        assertEquals(a, RootFsInstaller.currentActive(root)?.installId)
        assertEquals(b, RootFsInstaller.currentRollback(root)?.installId)
        // both version directories still exist (rollback needs its files)
        assertTrue(File(root, a).isDirectory)
        assertTrue(File(root, b).isDirectory)
        // swapping again restores the forward state
        val back = RootFsInstaller.activateRollback(root, 1_767_225_800_000L)
        assertTrue(back is RollbackOutcome.Done)
        assertEquals(b, (back as RollbackOutcome.Done).newActiveId)
        assertEquals(a, back.newRollbackId)
    }

    @Test
    fun rollbackWithoutStateReportsStably() {
        val empty = tmp.newFolder("empty")
        assertEquals(RollbackOutcome.NoActive, RootFsInstaller.activateRollback(empty, 0L))
        val root = tmp.newFolder("runtime")
        val a = "inst_" + "aa".repeat(6)
        assertTrue(RootFsInstaller.install(request(root, installId = a)) is InstallOutcome.Success)
        assertEquals(RollbackOutcome.NoRollback, RootFsInstaller.activateRollback(root, 0L))
    }

    @Test
    fun aContendedLockFailsFast() {
        val root = tmp.newFolder("runtime")
        val lockFile = File(File(root, "state"), "install.lock")
        lockFile.parentFile!!.mkdirs()
        lockFile.createNewFile()
        // Hold the channel across the install: closing it releases the lock.
        val channel = FileChannel.open(lockFile.toPath(), StandardOpenOption.WRITE)
        channel.lock()
        val outcome =
            try {
                RootFsInstaller.install(request(root))
            } finally {
                channel.close()
            }
        assertTrue(outcome is InstallOutcome.Failure)
        assertEquals("lock", (outcome as InstallOutcome.Failure).stage)
    }
}
