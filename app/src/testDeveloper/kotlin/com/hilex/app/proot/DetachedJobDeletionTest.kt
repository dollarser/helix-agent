package com.hilex.app.proot

import com.helix.runtime.proot.client.DetachedJobClient
import com.helix.runtime.proot.ipc.DetachedJobBinding
import com.helix.runtime.proot.ipc.ProotJobRecord
import com.helix.runtime.proot.ipc.ProotJobState
import com.helix.runtime.proot.ipc.ProotRuntimeProtocol
import com.helix.tools.framework.ExecutionOwnership
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DetachedJobDeletionTest {
    private val original = DetachedJobBinding("s", "t", "c", "job_0123456789ab", "exec-1", "a".repeat(64))

    @Test fun cancellationAckAloneCannotReleaseEvenWhenItAlreadySaysCancelled() {
        val changes = listOf(ProotJobState.PENDING, ProotJobState.RUNNING, ProotJobState.CANCELLED).iterator()
        val calls = mutableListOf<String>()
        val result =
            DetachedJobDeletion.stopAndVerify(
                original,
                {
                    assertEquals(original, it)
                    calls += "cancel"
                    reply(ProotJobState.CANCELLED)
                },
                {
                    assertEquals(original, it)
                    calls += "query"
                    reply(changes.next())
                },
                { 1L },
                {},
            )
        assertEquals(ProotJobState.CANCELLED, result.state)
        assertEquals(listOf("cancel", "query", "query", "query"), calls)
    }

    @Test fun orphanMissingForeignIdentityOrDeadlineIsNotExit() {
        val responses =
            listOf(
                reply(ProotJobState.ORPHANED),
                reply(ProotJobState.CANCELLED).copy(record = null),
                reply(ProotJobState.CANCELLED, "exec-2"),
                reply(ProotJobState.RUNNING),
            )
        for (response in responses) {
            var now = 0L
            assertThrows(IllegalStateException::class.java) {
                DetachedJobDeletion.stopAndVerify(original, { reply(ProotJobState.RUNNING) }, { response }, { now }, {
                    now +=
                        30_000
                })
            }
        }
    }

    @Test fun autoCollectedCompletedAndRebootedJobsDoNotReceiveAnotherCancel() {
        val noRuntime = { error("unnecessary Runtime IPC") }
        for (receipt in listOf(
            DetachedCommandFacts("SUCCEEDED", 0, true),
            DetachedCommandFacts("CANCELLED", null, false),
        )) {
            DetachedJobDeletion.verifyExit(receipt, { error("unnecessary boot read") }, noRuntime)
        }
        DetachedJobDeletion.verifyExit(DetachedCommandFacts("UNKNOWN", null, true), { false }, noRuntime)
        val orphan = DetachedCommandFacts("ORPHANED", null, false)
        DetachedJobDeletion.verifyExit(orphan, { DetachedJobBootProof.provesStopped(3, 4) }, noRuntime)
        var controls = 0
        DetachedJobDeletion.verifyExit(orphan, { DetachedJobBootProof.provesStopped(3, 3) }) { controls++ }
        assertEquals(1, controls)
    }

    @Test fun onlyOriginalOwnerReleasedAfterProofAndFailureKeepsItRetained() {
        val target = ExecutionOwnership.Owner(original.executionId, original.jobId)
        val peer = ExecutionOwnership.Owner("peer", "other-job")
        val ownership =
            ExecutionOwnership(
                object : ExecutionOwnership.Store {
                    var owners = setOf(target, peer)

                    override fun owners() = owners

                    override fun update(
                        expected: Set<ExecutionOwnership.Owner>,
                        replacement: Set<ExecutionOwnership.Owner>,
                    ): Boolean {
                        check(owners == expected)
                        owners = replacement
                        return true
                    }
                },
            )
        assertThrows(IllegalStateException::class.java) {
            DetachedJobDeletion.withOriginalOwner(ownership, original) { error("unknown") }
        }
        assertTrue(ownership.isRetained(target))
        DetachedJobDeletion.withOriginalOwner(ownership, original) { assertTrue(ownership.isRetained(target)) }
        assertFalse(ownership.isRetained(target))
        assertThrows(IllegalStateException::class.java) {
            DetachedJobDeletion.withOriginalOwner(ownership, original) { error("empty owner store is not exit") }
        }
        assertTrue(ownership.isRetained(peer))
    }

    @Test fun onlyDefinitiveOriginalLaunchRefusalsProveNoSubmission() {
        assertTrue(DetachedJobDeletion.neverSubmitted("FAILED", "FAILED", "BUDGET_EXHAUSTED_BEFORE_SUBMIT"))
        assertFalse(DetachedJobDeletion.neverSubmitted("FAILED", "FAILED", "SUBMISSION_UNKNOWN"))
        assertFalse(DetachedJobDeletion.neverSubmitted("FAILED", null, null))
        assertFalse(DetachedJobDeletion.neverSubmitted("NEEDS_REVIEW", "FAILED", "EXECUTION_BUSY"))
    }

    @Test fun unknownPreservesFailureButDoesNotSkipPeersAndInterruptionStopsImmediately() {
        val visited = mutableListOf<Int>()
        val jobs = listOf(1, 2, 3)
        val error =
            assertThrows(IllegalStateException::class.java) {
                DetachedJobDeletion.stopEach(jobs) {
                    visited += it
                    check(it == 2) { "unknown $it" }
                }
            }
        assertEquals(jobs, visited)
        assertEquals("unknown 1", error.message)
        assertEquals("unknown 3", error.suppressed.single().message)
        visited.clear()
        assertThrows(InterruptedException::class.java) {
            DetachedJobDeletion.stopEach(jobs) {
                visited += it
                throw InterruptedException()
            }
        }
        assertEquals(listOf(1), visited)
    }

    private fun reply(
        state: ProotJobState,
        execution: String = original.executionId,
    ) = DetachedJobClient.Reply(
        ProotRuntimeProtocol.REPLY_JOB_STATE,
        ProotJobRecord(
            original.jobId,
            execution,
            original.inputManifestSha256,
            state,
            1,
            2L.takeIf { state.isTerminal },
        ),
        null,
    )
}
