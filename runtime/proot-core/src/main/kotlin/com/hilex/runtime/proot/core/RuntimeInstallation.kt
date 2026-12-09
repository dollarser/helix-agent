package com.hilex.runtime.proot.core

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS

/** Installation facts only: reading these never starts a process or grants execution permission. */
enum class RuntimeInstallationState {
    NOT_PREPARED,
    PREPARED,
    UPDATE_REQUIRED,
    DAMAGED,
    RECOVERY_AVAILABLE,
    RESET_REQUIRED,
}

enum class RuntimeRecoverySource {
    SOLE_INSTALLATION,
    RECORDED_ROLLBACK,
}

data class RuntimeInstallation(
    val state: RuntimeInstallationState,
    val manifest: RuntimeInstallManifest? = null,
    val diagnostic: String? = null,
    val recoverySource: RuntimeRecoverySource? = null,
) {
    companion object {
        /** Explicit structural diagnostics; persists their result on the original active installation. */
        fun check(
            runtimeRoot: File,
            bundledLock: RuntimeLock,
            facts: InstallFacts,
        ): RuntimeSmokeResult {
            val installed = inspect(runtimeRoot, bundledLock)
            val manifest = installed.manifest ?: error(installed.diagnostic ?: "Environment is not prepared")
            require(installed.state == RuntimeInstallationState.PREPARED) { "Environment requires repair or update" }
            val directory = File(runtimeRoot, manifest.installId)
            val result = InstallSmoke(manifest.lock, facts).diagnose(directory)
            InstallState.atomicWrite(
                File(directory, "manifest.json"),
                RuntimeManifestCodec.encodeManifest(manifest.copy(smoke = result)),
            )
            return result
        }

        /** Explicit metadata repair only. Caller must exclude running jobs/terminals during maintenance. */
        fun recoverActivation(
            runtimeRoot: File,
            bundledLock: RuntimeLock,
            facts: InstallFacts,
            expectedInstallId: String,
            expectedSource: RuntimeRecoverySource,
        ): RuntimeInstallation {
            val channel =
                checkNotNull(InstallState.acquireStateLock(runtimeRoot)) { "Another installation is in progress" }
            return channel.use {
                val candidate = inspect(runtimeRoot, bundledLock)
                check(
                    candidate.state == RuntimeInstallationState.RECOVERY_AVAILABLE,
                ) { "Recovery is no longer available" }
                val manifest = checkNotNull(candidate.manifest)
                check(manifest.installId == expectedInstallId && candidate.recoverySource == expectedSource) {
                    "Recovery candidate changed"
                }
                val directory = File(runtimeRoot, expectedInstallId)
                val result = InstallSmoke(manifest.lock, facts).diagnose(directory)
                if (result.status != SmokeStatus.PASSED) {
                    InstallState.atomicWrite(
                        File(directory, "manifest.json"),
                        RuntimeManifestCodec.encodeManifest(manifest.copy(smoke = result)),
                    )
                    error("Installation checks failed: ${result.failures.joinToString("; ")}")
                }
                val activation = RuntimeActivation(1, expectedInstallId, facts.nowEpochMs)
                if (expectedSource == RuntimeRecoverySource.RECORDED_ROLLBACK) {
                    InstallState.restoreRecordedRollback(runtimeRoot, activation)
                } else {
                    InstallState.writeActivation(runtimeRoot, "active.json", activation)
                }
                inspect(runtimeRoot, bundledLock).also {
                    val activated =
                        it.state == RuntimeInstallationState.PREPARED ||
                            it.state == RuntimeInstallationState.UPDATE_REQUIRED
                    check(
                        activated && it.manifest?.installId == expectedInstallId,
                    ) { "Activation could not be verified" }
                }
            }
        }

        /** Check the active copy, not merely the resources bundled in the APK. Never writes or executes. */
        fun inspect(
            runtimeRoot: File,
            bundledLock: RuntimeLock,
        ): RuntimeInstallation =
            runCatching {
                val state = File(runtimeRoot, "state")
                require(!Files.isSymbolicLink(state.toPath())) { "Invalid installation state directory" }
                val pointer = File(state, "active.json")
                if (Files.isDirectory(pointer.toPath(), NOFOLLOW_LINKS)) {
                    return RuntimeInstallation(
                        RuntimeInstallationState.RESET_REQUIRED,
                        diagnostic = "Activation path is a directory",
                    )
                }
                val absent = Files.notExists(pointer.toPath(), NOFOLLOW_LINKS)
                val active = runCatching { InstallState.readActivation(runtimeRoot, "active.json") }.getOrNull()
                if (active == null) return inspectWithoutActivation(runtimeRoot, absent)
                val directory = File(runtimeRoot, active.installId)
                if (!Files.isDirectory(directory.toPath(), NOFOLLOW_LINKS)) {
                    return recoveryCandidate(runtimeRoot, RuntimeRecoverySource.RECORDED_ROLLBACK, null)
                }
                val manifest = verifiedManifest(directory)
                if (!manifest.lock.sameInstalledArtifacts(bundledLock)) {
                    RuntimeInstallation(RuntimeInstallationState.UPDATE_REQUIRED, manifest)
                } else {
                    checkFiles(directory, manifest)
                    RuntimeInstallation(RuntimeInstallationState.PREPARED, manifest)
                }
            }.getOrElse {
                RuntimeInstallation(RuntimeInstallationState.DAMAGED, diagnostic = it.message)
            }

        private fun inspectWithoutActivation(
            root: File,
            absent: Boolean,
        ): RuntimeInstallation {
            val children = if (Files.notExists(root.toPath())) emptyArray() else checkNotNull(root.listFiles())
            val versions = children.filter { it.name.startsWith("inst_") }
            val noRollback = Files.notExists(File(root, "state/rollback.json").toPath(), NOFOLLOW_LINKS)
            if (absent && versions.isEmpty() &&
                noRollback
            ) {
                return RuntimeInstallation(RuntimeInstallationState.NOT_PREPARED)
            }
            return when {
                !noRollback -> {
                    recoveryCandidate(root, RuntimeRecoverySource.RECORDED_ROLLBACK, null)
                }

                versions.size == 1 -> {
                    recoveryCandidate(
                        root,
                        RuntimeRecoverySource.SOLE_INSTALLATION,
                        versions.single(),
                    )
                }

                else -> {
                    RuntimeInstallation(
                        RuntimeInstallationState.RESET_REQUIRED,
                        diagnostic = "No unambiguous installation to recover",
                    )
                }
            }
        }

        private fun recoveryCandidate(
            root: File,
            source: RuntimeRecoverySource,
            sole: File?,
        ): RuntimeInstallation =
            runCatching {
                val directory =
                    sole ?: File(
                        root,
                        checkNotNull(InstallState.readActivation(root, "rollback.json")) {
                            "No recorded rollback installation"
                        }.installId,
                    )
                val manifest = verifiedManifest(directory)
                checkFiles(directory, manifest)
                RuntimeInstallation(RuntimeInstallationState.RECOVERY_AVAILABLE, manifest, recoverySource = source)
            }.getOrElse { RuntimeInstallation(RuntimeInstallationState.RESET_REQUIRED, diagnostic = it.message) }

        private fun verifiedManifest(directory: File): RuntimeInstallManifest {
            require(Files.isDirectory(directory.toPath(), NOFOLLOW_LINKS)) { "Invalid installation directory" }
            val file = File(directory, "manifest.json")
            require(Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS)) { "Invalid installation manifest" }
            val manifest = RuntimeManifestCodec.parseManifest(InstallState.readRecord(file, 2 * 1024 * 1024))
            require(manifest.installId == directory.name) { "Installation identity mismatch" }
            require(manifest.smoke?.status == SmokeStatus.PASSED) { "Installation checks did not pass" }
            return manifest
        }

        private fun checkFiles(
            directory: File,
            manifest: RuntimeInstallManifest,
        ) {
            val failures = InstallSmoke(manifest.lock, InstallFacts(4096, 0)).checkRequiredFiles(directory)
            require(failures.isEmpty()) { failures.joinToString("; ") }
        }
    }
}
