package com.hilex.app.proot

import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import com.hilex.app.HelixApplication
import com.hilex.app.MainActivity
import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.NoCancellation
import com.hilex.core.storage.HelixStorage
import com.hilex.runtime.proot.client.DetachedJobClient
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ExecutionOwnership
import com.hilex.tools.framework.ToolExecutorResult
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.time.Instant
import java.util.UUID

class DetachedJobControlDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val context get() = ApplicationProvider.getApplicationContext<HelixApplication>()

    @Test fun boundControlQueriesAndCancelsWithoutReleasingUnsettledEffects() {
        ensureInstalledRuntime(context)
        Fixture(context).use { fixture ->
            val client = DetachedJobClient(context)
            try {
                assertTrue(fixture.job.submit(client).accepted)
                val first = fixture.query() as ToolExecutorResult.Completed
                assertEquals(
                    fixture.job.binding.jobId,
                    first.output.jsonObject
                        .getValue("jobId")
                        .jsonPrimitive.content,
                )
                requireNotNull(fixture.ownership.acquire("foreign-writer")).close()
                val cancel = fixture.ownership.guard(fixture.control.executor())
                assertTrue(cancel.execute(fixture.call) is ToolExecutorResult.Completed)
                val until = android.os.SystemClock.elapsedRealtime() + 15_000
                var state = ""
                while (android.os.SystemClock.elapsedRealtime() < until && state != "CANCELLED") {
                    val report = fixture.query() as ToolExecutorResult.Completed
                    state =
                        report.output.jsonObject
                            .getValue("state")
                            .jsonPrimitive.content
                    Thread.sleep(100)
                }
                assertEquals("CANCELLED", state)
                assertEquals(fixture.owner, fixture.ownership.retainedOwners().singleOrNull())
                requireNotNull(fixture.ownership.acquire("writer-before-import")).close()
            } finally {
                client.cancel(fixture.job.binding)
            }
        }
    }

    @Test fun foreignSessionAndUnknownOriginalCallFailBeforeRuntimeAccess() {
        Fixture(context).use { fixture ->
            val cancel = fixture.ownership.guard(fixture.control.executor())
            val foreign = fixture.call.copy(sessionId = "foreign-session")
            val missing = fixture.call.copy(args = buildJsonObject { put("originalCallId", "missing") })
            listOf(cancel.execute(foreign), cancel.execute(missing), fixture.query(foreign)).forEach { result ->
                val rejected = result as ToolExecutorResult.Failed
                assertTrue(rejected.sideEffectFree)
                assertFalse(rejected.requiresReview)
                assertTrue(rejected.detail.startsWith("JOB_HANDLE_INVALID:"))
            }
            val observation = fixture.query(missing) as ToolExecutorResult.Failed
            assertTrue(observation.sideEffectFree)
            assertTrue(observation.detail.startsWith("JOB_HANDLE_INVALID:"))
            assertEquals(fixture.owner, fixture.ownership.retainedOwners().singleOrNull())
            requireNotNull(fixture.ownership.acquireReconciliation(fixture.owner)).close()
        }
    }

    private class Fixture(
        private val context: HelixApplication,
    ) : AutoCloseable {
        val job = DetachedJobFixture(context, "sleep 60")
        private val name = "bound-control-${UUID.randomUUID()}"
        private val root = File(context.cacheDir, name)
        private val storage = HelixStorage.open(context, name, File(root, "content"))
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
        val control = DetachedJobControl.create(context, storage, ownership)
        private val observations =
            com.hilex.tools.framework.JobObservationService(
                LinuxJobObservationPort.create(context, storage),
                object : com.hilex.core.model.Clock {
                    override fun now(): Instant = Instant.now()
                },
            )

        fun query(request: ExecutableToolCall = call): ToolExecutorResult =
            observations
                .statusForUser(request.copy(toolCallId = UUID.randomUUID().toString()))
                .get(5, java.util.concurrent.TimeUnit.SECONDS)

        val call =
            ExecutableToolCall(
                "control-call",
                "code_linux_job_status",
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
                "bash",
                "1",
                """{"run_in_background":true}""",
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
                ),
                job.spec,
            )
            requireNotNull(ownership.acquire("launch")).use { check(it.retain(owner)) }
        }

        override fun close() {
            observations.close()
            storage.close()
            context.deleteDatabase(name)
            root.deleteRecursively()
            job.directory.deleteRecursively()
        }
    }
}
