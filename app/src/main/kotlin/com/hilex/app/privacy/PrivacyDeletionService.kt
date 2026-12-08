package com.hilex.app.privacy

import com.hilex.app.APP_SCOPE_ID
import com.hilex.app.a2a.A2aAppService
import com.hilex.app.goal.GoalDeletionCoordinator
import com.hilex.app.mcp.McpAppService
import com.hilex.app.provider.ProviderService
import com.hilex.app.root.RootModule
import com.hilex.core.storage.HelixStorage
import com.hilex.core.storage.content.StorageGarbageCollector
import com.hilex.core.storage.content.StorageGcResult
import com.hilex.core.workspace.WorkspaceArtifactStore
import com.hilex.extensions.skills.SkillKey
import com.hilex.extensions.skills.SkillRepository
import com.hilex.feature.browser.BrowserController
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
@Suppress("LongParameterList", "TooManyFunctions")
class PrivacyDeletionService(
    private val storage: HelixStorage,
    private val workspace: WorkspaceArtifactStore,
    private val browser: BrowserController,
    private val providers: ProviderService,
    private val mcp: McpAppService,
    private val a2a: A2aAppService,
    private val skills: SkillRepository,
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

    suspend fun deleteProvider(providerId: String): DeletionResult {
        providers.delete(providerId)
        return DeletionResult("provider:$providerId", 1)
    }

    fun deleteMcpServer(serverId: String): DeletionResult {
        mcp.delete(serverId)
        return DeletionResult("mcp:$serverId", 1)
    }

    fun deleteA2aAgent(agentId: String): DeletionResult {
        a2a.delete(agentId)
        return DeletionResult("a2a:$agentId", 1)
    }

    fun deleteImportedSkill(key: SkillKey): DeletionResult {
        skills.removePermanentlyForPrivacy(key)
        return DeletionResult("skill:${key.name}", 1)
    }

    fun deleteGoal(goalId: String): DeletionResult {
        GoalDeletionCoordinator(storage, cancelGoalReminder).delete(goalId)
        if (chat.reminderGoal.value == goalId) chat.dismissGoalReminder()
        return DeletionResult("goal:$goalId", 1)
    }

    fun clearWorkspace(): DeletionResult {
        workspace.clearForPrivacy(APP_SCOPE_ID)
        return DeletionResult("workspace:$APP_SCOPE_ID", 1)
    }

    fun clearSiteData(): DeletionResult {
        browser.clearCookies()
        browser.clearCache()
        browser.clearHistory()
        return DeletionResult("browser-site-data", 1)
    }

    fun closeRootSession(): DeletionResult {
        RootModule.closeSession()
        return DeletionResult("root-session", 1)
    }

    fun cleanOrphanFiles(gracePeriodMillis: Long = StorageGarbageCollector.DEFAULT_GRACE_PERIOD_MS): StorageGcResult =
        storage.collectGarbage(gracePeriodMillis)
}
