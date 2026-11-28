@file:Suppress(
    "LongMethod", // one full tool→job→import scenario
    "TooManyFunctions", // the scenario list is the test class's purpose
)

package com.helix.app.proot

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.helix.core.model.CancelSignal
import com.helix.core.model.ExecutionTargetType
import com.helix.core.workspace.FileScopePath
import com.helix.runtime.proot.client.ProotJobClient
import com.helix.runtime.proot.client.ProotRuntimeSupervisor
import com.helix.tools.framework.ExecutableToolCall
import com.helix.tools.framework.ToolExecutorResult
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.Instant
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * HXA-085 device acceptance: the `bash` tool end-to-end from the MAIN app
 * process — descriptor gate (policy/registration), the production executor running a
 * REAL job through the separately signed PRoot Runtime (cold bind, re-handshake per
 * execution, NO replay), the hash-verified output archive, in-place changes to the original
 * workspace and registration of the declared file, the
 * environment screen at the boundary, and the STANDARD-profile policy denial.
 *
 * Warm-up requirement is the same as the HXA-084 E2E: the companion must be installed
 * and NOT force-stopped. The zero-Job verification (persisting the anchor the gate
 * requires) is performed here BY A TEST ACTION through the supervisor — on a real
 * device the user performs the same action from the settings UI ("验证 Runtime").
 */
@RunWith(AndroidJUnit4::class)
class LinuxRunToolE2eDeviceTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val supervisor = ProotRuntimeSupervisor(context)
    private val jobClient = ProotJobClient(supervisor)
    private val counter = AtomicLong(0)

    private val scratch = mutableListOf<File>()

    @Before
    fun warm() {
        ensureInstalledRuntime(context)
        assumeTrue(
            "companion not installed — install runtime/proot-app/.../proot-app-debug.apk",
            companionInstalled(context),
        )
        assumeTrue(
            "companion is force-stopped (fresh install?) — warm it via scripts/accept-hxa-083-lifecycle.sh",
            !probeStoppedState(context),
        )
        // The tool's gate requires the persisted anchor (the user completed the zero-Job
        // verification). Perform the SAME user action the settings button performs (one
        // zero-Job bind, no job submitted) so the gate is READY for the scenarios below.
        runOnWorker(timeoutMs = 90_000L) {
            val result = supervisor.verify(System.currentTimeMillis())
            assertTrue(
                "the zero-Job verification must succeed on a warm companion: $result",
                result is com.helix.runtime.proot.ipc.ProotRuntimeAvailability.Verified,
            )
            Unit
        }
    }

    @After
    fun cleanScratch() {
        scratch.forEach { it.deleteRecursively() }
        scratch.clear()
    }

    // ------------------------------------------------------------------ descriptor + policy

    @Test
    fun theDescriptorIsL2CodeExecutionOnLocalProot() {
        val d = LinuxRunTool.descriptor()
        assertEquals("bash", d.name.value)
        assertEquals(com.helix.core.model.ToolOperationClass.CODE_EXECUTION, d.operationClass)
        assertEquals(com.helix.core.model.ToolOperationClass.CODE_EXECUTION, d.operationClass)
        assertEquals(ExecutionTargetType.LOCAL_PROOT, d.executionTarget)
    }

    @Test
    fun theStandardProfilePolicyDeniesTheProotTarget() {
        // ADR-0005/0012: LOCAL_PROOT requires ADVANCED; the STANDARD profile must be
        // denied BEFORE any approval or execution, at the Policy Engine boundary.
        val d = LinuxRunTool.descriptor()
        val input =
            com.helix.core.policy.PolicyInput(
                operationClass = d.operationClass,
                mode = com.helix.core.model.AgentMode.ACT,
                profile = com.helix.core.model.SafetyProfile.STANDARD,
                source = com.helix.core.policy.ToolCallSource.BuiltIn,
                executionTarget = d.executionTarget,
                dataOrigin = com.helix.core.policy.DataOrigin.WORKSPACE,
                scope = null,
            )
        val evaluation =
            com.helix.core.policy
                .PolicyEngine(
                    com.helix.core.model
                        .SystemClock(),
                ).evaluate(input)
        val deny = evaluation.decision
        assertTrue("STANDARD must not run PRoot jobs: $deny", deny is com.helix.core.policy.PolicyDecision.Deny)
        assertEquals(
            "the denial must name the advanced-only target",
            com.helix.core.policy.PolicyDenialCode.ISOLATED_RUNTIME_REQUIRES_ADVANCED,
            (deny as com.helix.core.policy.PolicyDecision.Deny).code,
        )
    }

    // ------------------------------------------------------------------ the real job through the tool

    @Test
    fun anApprovedLinuxCallEditsTheOriginalAndRegistersTheVerifiedResult() {
        runOnWorker(timeoutMs = 180_000L) {
            val workspace = newWorkspace()
            // Real importer output is an attachment reference, not a fabricated terminal path.
            val bytes = "SEED-FROM-MAIN-APP\n".toByteArray()
            val imported =
                com.helix.feature.files
                    .AttachmentImporter(
                        com.helix.feature.files.SafImportPipeline(
                            scopeRoots =
                                com.helix.core.workspace
                                    .ScopeRootResolver { workspace.toPath() },
                            opener =
                                com.helix.feature.files
                                    .SafSourceOpener { bytes.inputStream() },
                        ),
                    ).importAttachment(
                        workspaceScopeId = "app",
                        sourceUri = "content://synthetic-attachment/seed",
                        reported =
                            com.helix.feature.files.SafSourceMetadata(
                                bytes.size.toLong(),
                                "text/plain",
                                "e2e-linux-seed.txt",
                            ),
                        cancel =
                            com.helix.feature.files
                                .SafCancelToken { false },
                        sink = null,
                        sessionId = "session",
                    )
            assertEquals(com.helix.feature.files.ImportStatus.COMPLETED, imported.status)
            val inputRef = FileScopePath.fromModelReference(requireNotNull(imported.modelRef))
            val source = workspace.resolve(inputRef.relativePath)
            val sourceDirectory = requireNotNull(source.parentFile)
            val scopeRoot = File(context.filesDir, "workspaces/app").canonicalFile
            val scope = "scope:app:${sourceDirectory.relativeTo(scopeRoot).path}"
            val output = File(sourceDirectory, "result.txt")
            // 2) The EXACT arguments the approval would bind.
            val args =
                buildJsonObject {
                    put(
                        "script",
                        JsonPrimitive(
                            "cat /workspace/${source.name} > result.txt" +
                                " && python3 -c \"from pathlib import Path; " +
                                "p=Path('/workspace/${source.name}'); " +
                                "assert p.read_bytes()==b'SEED-FROM-MAIN-APP\\n'; " +
                                "p.write_text('MODIFIED_IN_PLACE'); " +
                                "print('PYTHON_READ_OK', file=__import__('sys').stderr)\"" +
                                " && echo TOOL_OUT && echo TOOL_ERR >&2",
                        ),
                    )
                    put(
                        "files",
                        buildJsonArray { add(JsonPrimitive("$scope/${source.name}")) },
                    )
                    put("workspace", scope)
                    put("artifacts", buildJsonArray { add(JsonPrimitive("result.txt")) })
                    put("timeoutSeconds", JsonPrimitive(60))
                }
            val call =
                ExecutableToolCall(
                    toolCallId = "tc-linux-e2e-" + nextId(),
                    sessionId = "session",
                    turnId = "turn",
                    toolName = LinuxRunTool.NAME,
                    toolVersion = "1",
                    args = args,
                    executionTarget = ExecutionTargetType.LOCAL_PROOT,
                    deadline = Instant.now().plusSeconds(170),
                    cancel =
                        object : CancelSignal {
                            override fun isCancelled(): Boolean = false
                        },
                )
            val result =
                NormalProotResultFixture(context).use { persistence ->
                    val runner =
                        productionExecutor(
                            sourceDirectory,
                            registered = persistence::produced,
                            beforeSubmit = persistence::bind,
                            persistVerifiedResult = persistence::persist,
                        )
                    LinuxRunTool.executor(runner).execute(call).also { persistence.verify() }
                }

            // 3) SUCCEEDED with the captured streams + the registered result.
            val completed =
                result as? ToolExecutorResult.Completed
                    ?: error("the job must settle SUCCEEDED, got: $result")
            val out = completed.output.jsonObject
            assertEquals("SUCCEEDED", out["state"]!!.jsonPrimitive.content)
            assertEquals("0", out["exitCode"]!!.jsonPrimitive.content)
            assertTrue(out["stdout"]!!.jsonPrimitive.content.contains("TOOL_OUT"))
            assertTrue(out["stderr"]!!.jsonPrimitive.content.contains("PYTHON_READ_OK"))
            assertEquals("MODIFIED_IN_PLACE", source.readText())
            assertTrue(out["stderr"]!!.jsonPrimitive.content.contains("TOOL_ERR"))
            val resultBytes = output.readBytes()
            assertEquals("SEED-FROM-MAIN-APP\n", String(resultBytes, Charsets.UTF_8))
            val artifact = (out.getValue("artifacts") as kotlinx.serialization.json.JsonArray).single().jsonObject
            assertEquals("$scope/result.txt", artifact.getValue("path").jsonPrimitive.content)
            assertEquals(sha256(resultBytes), artifact.getValue("sha256").jsonPrimitive.content)
            // 5) The audit detail carries the job ids (reconcilable by job id, never replayed).
            val audit = completed.auditDetail!!.jsonObject
            assertTrue(audit["jobId"]!!.jsonPrimitive.content.startsWith("job_"))
            Unit
        }
    }

    @Test
    fun theEnvironmentScreenRefusesSecretValuesAtTheToolBoundary() {
        runOnWorker(timeoutMs = 60_000L) {
            val workspace = newWorkspace()
            // A value the SecretStore knows: the screen refuses it even under a harmless name.
            val args =
                buildJsonObject {
                    put("script", JsonPrimitive("true"))
                    put(
                        "environment",
                        buildJsonObject { put("HARMLESS_NAME", JsonPrimitive("e2e-known-secret-value-12345")) },
                    )
                }
            val call =
                ExecutableToolCall(
                    toolCallId = "tc-linux-env-" + nextId(),
                    toolName = LinuxRunTool.NAME,
                    toolVersion = "1",
                    args = args,
                    executionTarget = ExecutionTargetType.LOCAL_PROOT,
                    deadline = Instant.now().plusSeconds(60),
                    cancel =
                        object : CancelSignal {
                            override fun isCancelled(): Boolean = false
                        },
                )
            val executor =
                LinuxRunTool.executor(
                    productionExecutor(workspace, knownSecretValues = setOf("e2e-known-secret-value-12345")),
                )
            val failed = executor.execute(call) as ToolExecutorResult.Failed
            assertTrue(
                "the screened environment must be refused before the wire: $failed",
                failed.detail.contains("environment refused"),
            )
            Unit
        }
    }

    @Test
    fun aFailedCommandSettlesWithTheStableExitCodeFailure() {
        runOnWorker(timeoutMs = 120_000L) {
            val workspace = newWorkspace()
            val args =
                buildJsonObject {
                    put("script", JsonPrimitive("echo executed > /workspace/before-failure.txt; exit 3"))
                    put("timeoutSeconds", JsonPrimitive(60))
                }
            val call =
                ExecutableToolCall(
                    toolCallId = "tc-linux-fail-" + nextId(),
                    toolName = LinuxRunTool.NAME,
                    toolVersion = "1",
                    args = args,
                    executionTarget = ExecutionTargetType.LOCAL_PROOT,
                    deadline = Instant.now().plusSeconds(110),
                    cancel =
                        object : CancelSignal {
                            override fun isCancelled(): Boolean = false
                        },
                )
            val executor = LinuxRunTool.executor(productionExecutor(workspace))
            val failed = executor.execute(call) as ToolExecutorResult.Failed
            assertTrue(
                "a non-zero exit must settle as a stable JOB_FAILED failure: $failed",
                failed.detail.contains("FAILED"),
            )
            assertEquals("executed\n", File(workspace, "before-failure.txt").readText())
            assertTrue("An accepted, executed Job cannot claim zero effects", !failed.sideEffectFree)
            assertTrue("A known failed terminal is not an unknown remote outcome", !failed.requiresReview)
            Unit
        }
    }

    @Test
    fun aBindingPersistenceFailurePreventsSubmission() {
        runOnWorker(timeoutMs = 120_000L) {
            val workspace = newWorkspace()
            val args =
                buildJsonObject {
                    put("script", JsonPrimitive("echo executed > /workspace/before-failure.txt; exit 3"))
                    put("timeoutSeconds", JsonPrimitive(60))
                }
            val call =
                ExecutableToolCall(
                    toolCallId = "tc-linux-fail-" + nextId(),
                    toolName = LinuxRunTool.NAME,
                    toolVersion = "1",
                    args = args,
                    executionTarget = ExecutionTargetType.LOCAL_PROOT,
                    deadline = Instant.now().plusSeconds(110),
                    cancel =
                        object : CancelSignal {
                            override fun isCancelled(): Boolean = false
                        },
                )
            var preparedJob: String? = null
            val executor =
                LinuxRunTool.executor(
                    productionExecutor(workspace, beforeSubmit = { _, spec ->
                        preparedJob = spec.jobId
                        error("fixture binding persistence failure")
                    }),
                )
            val failure = runCatching { executor.execute(call) }.exceptionOrNull()
            assertEquals("fixture binding persistence failure", failure?.message)
            assertFalse(File(workspace, "before-failure.txt").exists())
            assertTrue(jobClient.query(requireNotNull(preparedJob)) is ProotJobClient.JobStateOutcome.Unknown)
            Unit
        }
    }

    @Test
    fun damagedInitialOutputRequiresReviewAndRecoversTheOriginalJob() {
        runOnWorker(timeoutMs = 180_000L) {
            for (damage in listOf("empty", "invalid")) {
                NormalProotResultFixture(context).use { persistence ->
                    var jobId: String? = null
                    var damaged = false
                    var submits = 0
                    val observer = ProotJobClient(ProotRuntimeSupervisor(context))
                    val executor =
                        productionExecutor(
                            newWorkspace(),
                            beforeSubmit = { parsed, spec ->
                                persistence.bind(parsed, spec)
                                jobId = spec.jobId
                                submits++
                            },
                            persistVerifiedResult = { _, _, _ -> error("Invalid initial bytes must not be persisted") },
                        )
                    val call =
                        ExecutableToolCall(
                            toolCallId = "tc-output-failure-" + nextId(),
                            sessionId = "session",
                            turnId = "turn",
                            toolName = LinuxRunTool.NAME,
                            toolVersion = "1",
                            args =
                                buildJsonObject {
                                    put("script", JsonPrimitive("echo TOOL_OUT"))
                                    put("timeoutSeconds", JsonPrimitive(60))
                                },
                            executionTarget = ExecutionTargetType.LOCAL_PROOT,
                            deadline = Instant.now().plusSeconds(80),
                            cancel =
                                object : CancelSignal {
                                    override fun isCancelled(): Boolean {
                                        val id = jobId
                                        if (id != null && !damaged &&
                                            observer.query(id) is ProotJobClient.JobStateOutcome.Ok
                                        ) {
                                            assertTrue(
                                                observer.awaitTerminal(id, timeoutMs = 60_000L) is
                                                    ProotJobClient.AwaitOutcome.Terminal,
                                            )
                                            val output = scratch.last().walkTopDown().single { it.name == "output.zip" }
                                            output.writeText(if (damage == "empty") "" else "invalid archive")
                                            damaged = true
                                        }
                                        return false
                                    }
                                },
                        )
                    val result = LinuxRunTool.executor(executor).execute(call) as ToolExecutorResult.Failed
                    assertTrue(damaged)
                    assertTrue("$damage must require review: $result", result.requiresReview)
                    assertTrue(!result.sideEffectFree)
                    persistence.recover(call.toolCallId, requireNotNull(jobId))
                    assertEquals(1, submits)
                }
            }
        }
    }

    // ------------------------------------------------------------------ wiring helpers

    /**
     * The production executor wired EXACTLY like [ProotToolModule.registerTools] (minus the
     * real SecretStore — the scenarios pass the value set explicitly).
     */
    private fun productionExecutor(
        workspace: File,
        registered: (LinuxRunTool.ParsedLinuxCall) -> kotlinx.serialization.json.JsonObject = { call ->
            check(call.artifactPaths.isEmpty())
            ProotLiveArtifacts.summary(requireNotNull(call.workspaceReference), emptyList())
        },
        knownSecretValues: Set<String> = emptySet(),
        beforeSubmit: (LinuxRunTool.ParsedLinuxCall, com.helix.runtime.proot.ipc.ProotJobSpec) -> Unit = { _, _ -> },
        persistVerifiedResult: (
            LinuxRunTool.ParsedLinuxCall,
            com.helix.runtime.proot.ipc.ProotJobRecord,
            File,
        ) -> Unit = { _, _, _ -> },
    ): LinuxRunTool.LinuxExecutor {
        val scratchRoot = File(context.filesDir, "proot-jobs-e2e-" + nextId())
        scratch += scratchRoot
        val executor =
            LinuxJobExecution(
                client = jobClient,
                gate = { supervisorGate() },
                registeredArtifacts = registered,
                scratchRoot = scratchRoot,
                jobIdProvider = {
                    "job_" +
                        System
                            .nanoTime()
                            .toUInt()
                            .toString(16)
                            .padStart(6, '0')
                            .takeLast(6) +
                        java.util.UUID
                            .randomUUID()
                            .toString()
                            .replace("-", "")
                            .take(6)
                            .lowercase()
                },
                knownSecretValues = { knownSecretValues },
                recheckBeforeSubmit = { null },
                persistVerifiedResult = persistVerifiedResult,
                beforeSubmit = beforeSubmit,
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

    /** A fresh app-private workspace inside the Runtime's authorized path range. */
    private fun newWorkspace(): File =
        File(context.filesDir, "workspaces/app/test-${java.util.UUID.randomUUID()}").canonicalFile.also {
            check(it.mkdirs())
            scratch += it
        }

    // ------------------------------------------------------------------ infra

    private fun nextId(): String = counter.incrementAndGet().toString()

    private fun sha256(bytes: ByteArray): String =
        java.security.MessageDigest
            .getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { b -> "%02x".format(b) }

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

/** Direct executor fixtures bypass request normalization, but bind and witness a real owned directory. */
internal fun boundTestExecutor(
    workspace: File,
    executor: LinuxRunTool.LinuxExecutor,
) = LinuxRunTool.LinuxExecutor { call, cancelled ->
    val bound = call.workspaceReference ?: "scope:app:${workspace.name}"
    val resolver = LinuxLiveWorkspace({ workspace }) { listOf(workspace.canonicalFile) }
    executor.execute(resolver.prepare(call.copy(workspaceReference = bound)), cancelled)
}
