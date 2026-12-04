package com.hilex.runtime.proot.app

import com.hilex.runtime.proot.core.DetachedLease
import com.hilex.runtime.proot.core.JobAdmission
import com.hilex.runtime.proot.ipc.DetachedJobBinding
import com.hilex.runtime.proot.ipc.ProotJobCommand
import com.hilex.runtime.proot.ipc.ProotJobSpec
import com.hilex.runtime.proot.ipc.ProotJobState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DetachedJobStoreTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun duplicateCannotChangeFilesystemViewUnderTheOriginalIdentity() {
        val original =
            ProotJobSpec(
                executionId = "exec_abcdef123456",
                jobId = "job_abcdef123456",
                command = ProotJobCommand.Script("pwd"),
                relativeWorkingDirectory = "",
                environment = emptyMap(),
                deadlineMs = 5_000,
                maxOutputBytes = 1_024,
                inputManifestSha256 = "a".repeat(64),
                workspacePath = "/private/test",
                workspaceWitness = "original-inode",
            )
        val digest = DetachedJobStore.requestHash(original)
        assertEquals(digest, DetachedJobStore.requestHash(original.copy()))
        for (changed in listOf(
            original.copy(bindSharedVolumes = true),
            original.copy(workspacePath = "/private/new"),
            original.copy(workspaceWitness = "replaced-inode"),
        )) {
            assertNotEquals(digest, DetachedJobStore.requestHash(changed))
        }
    }

    @Test fun cancellationBeforeSubmissionSurvivesReopeningAndCannotBeDiscarded() {
        val root = temporary.newFolder()
        val journal = ProotJobStore(root)
        val store = DetachedJobStore(journal)
        val owner =
            DetachedJobStore.Record(
                DetachedJobBinding("session", "turn", "call", "job_abcdef123456", "exec_abcdef123456", "a".repeat(64)),
                DetachedLease("generation", 1_000, 100, 5_000),
                "b".repeat(64),
            )
        val gate = JobAdmission()
        val cancelled = gate.cancel { store.cancelUnsubmitted(owner) }
        assertNull(gate.start { error("cancelled command must not launch") })
        assertEquals(ProotJobState.CANCELLED, cancelled.state)
        assertNotNull(cancelled.terminalCommit)
        store.discardUnsubmitted(owner.binding.jobId)
        val reopened = ProotJobStore(root)
        assertEquals(cancelled, reopened.load(owner.binding.jobId))
        assertEquals(cancelled, DetachedJobStore(reopened).cancelUnsubmitted(owner))
    }
}
