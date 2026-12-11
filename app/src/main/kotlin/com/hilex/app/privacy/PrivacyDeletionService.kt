package com.hilex.app.privacy

import com.hilex.app.goal.GoalDeletionCoordinator
import com.hilex.core.storage.HelixStorage
import com.hilex.core.storage.content.StorageGarbageCollector
import com.hilex.core.storage.content.StorageGcResult
import com.hilex.core.workspace.WorkspaceArtifactStore
import com.hilex.feature.conversation.application.ChatService

data class DeletionResult(
    val subject: String,
    val deletedItems: Int,
    val providerEvidence: ProviderEvidenceCleanup = ProviderEvidenceCleanup(),
)

/**
 * User-action-only deletion facade; never registered as a model Tool. One explicit action per
 * domain delegates to its real owner rather than introducing another lifecycle framework.
 */
class PrivacyDeletionService(
    private val storage: HelixStorage,
    private val workspace: WorkspaceArtifactStore,
    private val chat: ChatService,
    private val stopSessionJobs: (String) -> Unit,
    private val cancelGoalReminder: (String) -> Unit,
    private val cleanProviderEvidence: (String?) -> ProviderEvidenceCleanup = { ProviderEvidenceCleanup() },
) {
    fun deleteSession(sessionId: String): DeletionResult {
        chat.requireIdleForDeletion(sessionId)
        val turnCount = storage.turns.countForDeletion(sessionId)
        stopSessionJobs(sessionId)
        val manifest = storage.deleteSessionPermanently(sessionId, expectedIdleTurnCount = turnCount)
        chat.onSessionPermanentlyDeleted(sessionId)
        manifest.removedGoalIds.forEach(cancelGoalReminder)
        // Only app-owned import snapshots are recoverably retired. Projects/external files stay in place.
        manifest.unreferencedWorkspacePaths.forEach { reference ->
            val path =
                com.hilex.core.workspace.FileScopePath
                    .fromModelReference(reference)
            storage.withTransaction {
                if (com.hilex.core.workspace.AttachmentSnapshotPath
                        .contains(path) &&
                    storage.artifacts.referenceCount(reference) == 0 && workspace.stat(path).exists
                ) {
                    workspace.ensureLayout(path.scopeId)
                    workspace.retireAttachmentSnapshot(path)
                }
            }
        }

        return DeletionResult("session:$sessionId", 1 + manifest.deletedContentBodies, cleanReplayEvidence())
    }

    /** Explicit local cleanup/retry, never a model tool or a passive Runtime startup. */
    fun cleanReplayEvidence(after: String? = null): ProviderEvidenceCleanup = cleanProviderEvidence(after)

    fun deleteGoal(goalId: String): DeletionResult {
        GoalDeletionCoordinator(storage, cancelGoalReminder).delete(goalId)
        if (chat.reminderGoal.value == goalId) chat.dismissGoalReminder()
        return DeletionResult("goal:$goalId", 1)
    }

    fun cleanOrphanFiles(gracePeriodMillis: Long = StorageGarbageCollector.DEFAULT_GRACE_PERIOD_MS): StorageGcResult =
        storage.collectGarbage(gracePeriodMillis)
}
