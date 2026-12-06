package com.hilex.app.proot

import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import com.hilex.app.HelixApplication
import com.hilex.app.MainActivity
import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.NoCancellation
import com.hilex.core.model.OperationEffect
import com.hilex.core.model.OperationRule
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.model.ToolAvailabilityScope
import com.hilex.core.model.ToolAvailabilityState
import com.hilex.core.model.TurnState
import com.hilex.core.policy.SessionPermissionConfig
import com.hilex.core.storage.HelixStorage
import com.hilex.runtime.proot.client.DetachedJobClient
import com.hilex.runtime.proot.ipc.ProotJobState
import com.hilex.runtime.proot.ipc.ProotRuntimeProtocol
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ExecutionOwnership
import com.hilex.tools.framework.ToolExecutorResult
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.io.IOException
import java.time.Instant
import java.util.UUID

class DetachedJobCollectionDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val context get() = ApplicationProvider.getApplicationContext<HelixApplication>()

    @Test fun missingAndFailedBeforePreparationCallsRejectBeforeRuntimeImportOrSettlement() {
        Fixture(context).use { f ->
            val collector =
                DetachedJobCollection(
                    context,
                    f.storage,
                    f.ownership,
                    { _, _ -> error("Invalid handle reached settlement") },
                )
            val failedStart = "failed-before-preparation"
            f.storage.toolCalls.append(
                UUID.randomUUID().toString(),
                f.job.binding.turnId,
                failedStart,
                LinuxRunTool.NAME,
                "1",
                """{"run_in_background":true}""",
                "FAILED",
            )
            assertNull(f.storage.runtimeJobs.proot(failedStart))
            val executor = f.ownership.guard(collector.executor())
            listOf("never-prepared", failedStart).forEach { original ->
                val call = f.call.copy(args = buildJsonObject { put("originalCallId", original) })
                val result = executor.execute(call) as ToolExecutorResult.Failed
                assertTrue(result.sideEffectFree)
                assertFalse(result.requiresReview)
                assertTrue(result.detail.startsWith("JOB_HANDLE_INVALID:"))
                assertEquals(f.owner, f.ownership.retainedOwners().singleOrNull())
                requireNotNull(f.ownership.acquireReconciliation(f.owner)).close()
            }
        }
    }

    @Test fun settlementFailureRetainsOwnerAndRetryReturnsOriginalStreams() {
        ensureInstalledRuntime(context)
        val script = "printf collected-out; printf collected-err >&2; printf collection-proof > result.txt"
        Fixture(context, script).use { f ->
            finish(f)
            var settled = 0
            var fail = true
            val collector =
                DetachedJobCollection(context, f.storage, f.ownership) { binding, record ->
                    assertEquals(f.job.binding, binding)
                    assertEquals(ProotJobState.SUCCEEDED, record?.state)
                    if (fail) throw IOException("injected settlement failure")
                    settled++
                }
            val executor = f.ownership.guard(collector.executor())
            assertThrows(IOException::class.java) { executor.execute(f.call) }
            assertEquals(f.owner, f.ownership.retainedOwners().singleOrNull())
            requireNotNull(f.ownership.acquire("unrelated-writer")).close()
            fail = false
            assertEquals(0, settled)
            val pending =
                requireNotNull(
                    CommandResultBrowser.browseSync(f.storage, f.job.binding.turnId, f.job.binding.toolCallId),
                )
            assertEquals(CommandDetailState.SUCCEEDED, pending.state)
            assertTrue(pending.settlementPending)
            assertCollectedStreams(executor.execute(f.call))
            assertNull(f.ownership.retainedOwners().singleOrNull())
            assertEquals(1, settled)
            val collected =
                requireNotNull(
                    CommandResultBrowser.browseSync(f.storage, f.job.binding.turnId, f.job.binding.toolCallId),
                )
            assertEquals(CommandDetailState.SUCCEEDED, collected.state)
            assertFalse(collected.settlementPending)
            assertCollectedStreams(executor.execute(f.call))
        }
    }

    @Test fun budgetRetryUsesDurableReceiptAndForeignSessionNeverImports() {
        ensureInstalledRuntime(context)
        Fixture(context).use { f ->
            finish(f)
            var settlements = 0

            fun collector() =
                DetachedJobCollection(context, f.storage, f.ownership, { _, _ ->
                    settlements++
                    if (settlements == 1) throw IOException("injected Goal settlement failure")
                })
            val first = f.ownership.guard(collector().executor())
            val foreign = first.execute(f.call.copy(sessionId = "foreign")) as ToolExecutorResult.Failed
            assertTrue(foreign.sideEffectFree)
            assertFalse(foreign.requiresReview)
            assertEquals(0, settlements)
            assertNull(requireNotNull(f.storage.runtimeJobs.proot(f.job.binding.toolCallId)).collectedCommit)
            assertThrows(IOException::class.java) { first.execute(f.call) }
            assertEquals(f.owner, f.ownership.retainedOwners().singleOrNull())
            assertFalse(requireNotNull(DetachedJobObservationStore(f.storage).read(f.job.binding)).settled)
            val reloaded = f.ownership.guard(collector().executor())
            assertTrue(reloaded.execute(f.call) is ToolExecutorResult.Completed)
            assertTrue(requireNotNull(f.storage.runtimeJobs.proot(f.job.binding.toolCallId)).collectedCommit != null)
            assertEquals(2, settlements)
            assertNull(f.ownership.retainedOwners().singleOrNull())
            assertTrue(requireNotNull(DetachedJobObservationStore(f.storage).read(f.job.binding)).settled)
        }
    }

    @Test fun prelaunchFailureReturnsSameSafeFactsOnAutoStartAndCollect() {
        ensureInstalledRuntime(context)
        val missing = File(context.cacheDir, "absent-private-${UUID.randomUUID()}")
        Fixture(context, scriptDirectory = missing).use { f ->
            finish(f, ProotJobState.FAILED)
            val auto =
                DetachedJobWait.finish(
                    f.outputCollector(),
                    f.call.copy(toolCallId = f.job.binding.toolCallId),
                    ToolExecutorResult.Completed(buildJsonObject { put("accepted", true) }),
                    ToolExecutorResult.Completed(buildJsonObject { put("reason", "CONDITION_MET") }),
                )
            val start = (auto as ToolExecutorResult.Completed).output.jsonObject
            val collected = (f.outputCollector().execute(f.call) as ToolExecutorResult.Completed).output.jsonObject
            listOf(start, collected).forEach { result ->
                assertEquals("LIFECYCLE_FAILED", result.getValue("failureReason").jsonPrimitive.content)
                assertEquals(kotlinx.serialization.json.JsonNull, result.getValue("exitCode"))
                assertFalse(result.toString().contains(missing.name))
            }
            assertEquals(start.getValue("terminalCommit"), collected.getValue("terminalCommit"))
        }
    }

    @Test fun failedExecutionPreservesDiagnosticsWithoutInventingUserArtifacts() {
        ensureInstalledRuntime(context)
        Fixture(context, "printf failure-out; printf failure-err >&2; exit 7").use { f ->
            finish(f, ProotJobState.FAILED)
            var effects = 0
            val collector =
                DetachedJobCollection(context, f.storage, f.ownership) { _, record ->
                    assertEquals(ProotJobState.FAILED, record?.state)
                    assertEquals(7, record?.exitCode)
                    effects++
                }
            val result = f.ownership.guard(collector.executor()).execute(f.call) as ToolExecutorResult.Completed
            val output = result.output.jsonObject
            assertEquals("true", output.getValue("streamsAvailable").jsonPrimitive.content)
            assertEquals("failure-out", output.getValue("stdout").jsonPrimitive.content)
            assertEquals("failure-err", output.getValue("stderr").jsonPrimitive.content)
            assertEquals("FAILED", output.getValue("state").jsonPrimitive.content)
            assertEquals("7", output.getValue("exitCode").jsonPrimitive.content)
            assertEquals("false", output.getValue("resultAvailable").jsonPrimitive.content)
            assertFalse(output.containsKey("artifactDirectory"))
            assertEquals(1, effects)
            assertNull(f.ownership.retainedOwners().singleOrNull())
        }
    }

    @Test fun artifactRegistrationHonorsCurrentDenialAndNeverOverwritesLaterEdits() {
        ensureInstalledRuntime(context)
        Fixture(context, declareArtifact = true).use { f ->
            finish(f)
            f.storage.sessionPermissionConfigs.setForSession(
                f.job.binding.sessionId,
                SessionPermissionConfig.custom(mapOf(OperationEffect.FILE_READ_EXTERNAL to OperationRule.DENY)),
                1,
            )
            val executor = f.outputCollector()
            assertThrows(IllegalStateException::class.java) { executor.execute(f.call) }
            assertEquals("collection-proof", f.outputFile.readText())
            assertTrue(
                f.storage.artifacts
                    .listBySession(f.job.binding.sessionId)
                    .none { it.purpose == "OUTPUT" },
            )
            assertEquals(f.owner, f.ownership.retainedOwners().singleOrNull())
            f.storage.sessionPermissionConfigs.setForSession(
                f.job.binding.sessionId,
                SessionPermissionConfig.of(SessionPermissionMode.APPROVAL_REQUIRED),
                2,
            )
            assertTrue(executor.execute(f.call) is ToolExecutorResult.Completed)
            assertEquals("collection-proof", f.outputFile.readText())
            assertNull(f.ownership.retainedOwners().singleOrNull())
            f.outputFile.writeText("later user edit")
            assertTrue(executor.execute(f.call) is ToolExecutorResult.Completed)
            assertEquals("later user edit", f.outputFile.readText())
        }
    }

    @Test fun disabledOriginalToolCannotRegisterDeferredArtifacts() {
        ensureInstalledRuntime(context)
        Fixture(context, declareArtifact = true).use { f ->
            finish(f)
            f.storage.toolAvailability.set(
                LinuxRunTool.descriptor().origin.canonicalOf(),
                LinuxRunTool.NAME,
                ToolAvailabilityScope.SESSION,
                f.job.binding.sessionId,
                ToolAvailabilityState.DISABLED,
                1,
            )
            assertThrows(IllegalStateException::class.java) { f.outputCollector().execute(f.call) }
            assertEquals("collection-proof", f.outputFile.readText())
            assertTrue(
                f.storage.artifacts
                    .listBySession(f.job.binding.sessionId)
                    .none { it.purpose == "OUTPUT" },
            )
            assertEquals(f.owner, f.ownership.retainedOwners().singleOrNull())
        }
    }

    private fun finish(
        f: Fixture,
        expected: ProotJobState = ProotJobState.SUCCEEDED,
    ) {
        val client = DetachedJobClient(context)
        assertTrue(f.job.submit(client).accepted)
        val until = android.os.SystemClock.elapsedRealtime() + 20_000
        var record = client.query(f.job.binding).record
        while (record?.state?.isTerminal != true && android.os.SystemClock.elapsedRealtime() < until) {
            Thread.sleep(100)
            record = client.query(f.job.binding).record
        }
        assertEquals(expected, record?.state)
    }

    @Test fun missingRecordNeedsRebootAndKeepsOwnershipWhenBudgetSettlementFails() {
        Fixture(context).use { f ->
            var boot = 1
            var status = ProotRuntimeProtocol.REPLY_JOB_NOT_FOUND
            var failBudget = true
            val collector =
                DetachedJobMissingCollection(f.storage, { boot }) {
                    if (failBudget) throw IOException("injected settlement failure")
                }
            val executor =
                f.ownership.guard(
                    f.ownership.controlExecutor(
                        resolve = { f.owner },
                        execute = { call, permit -> collector.collect(f.job.binding, status, call.cancel, permit) },
                    ),
                )
            assertTrue(executor.execute(f.call) is ToolExecutorResult.Failed)
            f.storage.turns.updateState(
                f.storage.turns.resolve(f.job.binding.turnId),
                TurnState.INTERRUPTED,
                0,
                3,
                null,
            )
            assertTrue(executor.execute(f.call) is ToolExecutorResult.Failed)
            assertEquals(f.owner, f.ownership.retainedOwners().singleOrNull())
            boot = 2
            status = ProotRuntimeProtocol.REPLY_JOB_UNAVAILABLE
            assertTrue(executor.execute(f.call) is ToolExecutorResult.Failed)
            assertEquals(f.owner, f.ownership.retainedOwners().singleOrNull())
            status = ProotRuntimeProtocol.REPLY_JOB_NOT_FOUND
            assertThrows(IOException::class.java) { executor.execute(f.call) }
            assertEquals(f.owner, f.ownership.retainedOwners().singleOrNull())
            assertNull(DetachedJobObservationStore(f.storage).read(f.job.binding))
            failBudget = false
            assertTrue(executor.execute(f.call) is ToolExecutorResult.Completed)
            assertNull(f.ownership.retainedOwners().singleOrNull())
            assertEquals(
                DetachedCommandFacts("UNKNOWN", null, true),
                DetachedJobObservationStore(f.storage).read(f.job.binding),
            )
            assertTrue(executor.execute(f.call) is ToolExecutorResult.Completed)
        }
    }

    @Test fun cancelledMissingCollectionDoesNotConsumeBudgetOrReleaseOwnership() {
        Fixture(context).use { f ->
            val collector = DetachedJobMissingCollection(f.storage, { 2 }) { error("must not settle") }
            val executor =
                f.ownership.guard(
                    f.ownership.controlExecutor(
                        resolve = { f.owner },
                        execute = { _, permit ->
                            collector.collect(
                                f.job.binding,
                                ProotRuntimeProtocol.REPLY_JOB_NOT_FOUND,
                                object : com.hilex.core.model.CancelSignal {
                                    override fun isCancelled() = true
                                },
                                permit,
                            )
                        },
                    ),
                )
            assertEquals(ToolExecutorResult.Cancelled, executor.execute(f.call))
            assertEquals(f.owner, f.ownership.retainedOwners().singleOrNull())
        }
    }

    private fun assertCollectedStreams(result: ToolExecutorResult) {
        val output = (result as ToolExecutorResult.Completed).output.jsonObject
        assertEquals("collected-out", output.getValue("stdout").jsonPrimitive.content)
        assertEquals("collected-err", output.getValue("stderr").jsonPrimitive.content)
        assertEquals("true", output.getValue("streamsAvailable").jsonPrimitive.content)
        assertEquals("false", output.getValue("streamsTruncated").jsonPrimitive.content)
        assertFalse(output.containsKey("artifactDirectory"))
    }

    private class Fixture(
        private val context: HelixApplication,
        script: String = "printf collection-proof > result.txt",
        declareArtifact: Boolean = false,
        scriptDirectory: File? = null,
    ) : AutoCloseable {
        private val name = "bound-control-${UUID.randomUUID()}"
        private val root = File(context.cacheDir, name)
        private val live = File(context.filesDir, "workspaces/app/$name").canonicalFile.apply { check(mkdirs()) }
        private val paths = if (declareArtifact) listOf("result.txt") else emptyList()
        val job =
            DetachedJobFixture(context, script, workspace = live, artifacts = paths, scriptDirectory = scriptDirectory)

        val storage = HelixStorage.open(context, name, File(root, "content"))
        val owner = ExecutionOwnership.Owner(job.binding.executionId, job.binding.jobId)
        private var retained: Set<ExecutionOwnership.Owner> = emptySet()
        val ownership =
            ExecutionOwnership(
                object : ExecutionOwnership.Store {
                    override fun owners() = retained

                    override fun update(
                        expected: Set<ExecutionOwnership.Owner>,
                        replacement: Set<ExecutionOwnership.Owner>,
                    ): Boolean {
                        if (retained != expected) return false
                        retained = replacement
                        return true
                    }
                },
            )
        val call =
            ExecutableToolCall(
                "control-call",
                "code_linux_job_collect",
                "1",
                buildJsonObject { put("originalCallId", job.binding.toolCallId) },
                ExecutionTargetType.LOCAL_PROOT,
                Instant.now().plusSeconds(30),
                NoCancellation,
                job.binding.sessionId,
                job.binding.turnId,
            )

        init {
            val binding = job.binding
            storage.sessions.create(binding.sessionId, "Control test", null, null, 1)
            storage.turns.start(binding.turnId, binding.sessionId, 2)
            storage.toolCalls.append(
                "stored-call",
                binding.turnId,
                binding.toolCallId,
                LinuxRunTool.NAME,
                "1",
                buildJsonObject {
                    put("workspace", "scope:app:$name")
                    put("run_in_background", true)
                }.toString(),
                "RUNNING",
            )
            ProotJobBindingStore(storage).recordDetached(
                LinuxRunTool.ParsedLinuxCall(
                    binding.toolCallId,
                    binding.turnId,
                    binding.sessionId,
                    job.spec.command,
                    "",
                    emptyMap(),
                    emptyList(),
                    System.currentTimeMillis() + 60_000,
                    runInBackground = true,
                    workspaceReference = "scope:app:$name",
                    artifactPaths = paths,
                ),
                job.spec,
            )
            requireNotNull(ownership.acquire("launch")).use { check(it.retain(owner)) }
        }

        val outputFile get() = File(live, "result.txt")

        fun outputCollector() =
            ownership.guard(DetachedJobCollection(context, storage, ownership) { _, _ -> }.executor())

        override fun close() {
            storage.close()
            context.deleteDatabase(name)
            root.deleteRecursively()
            live.deleteRecursively()
            job.directory.deleteRecursively()
        }
    }
}
