package com.hilex.core.storage

import android.content.Context
import androidx.room.Room
import com.hilex.core.storage.content.ContentRef
import com.hilex.core.storage.content.ContentStore
import com.hilex.core.storage.content.FileContentStore
import com.hilex.core.storage.content.StorageGarbageCollector
import com.hilex.core.storage.content.StorageGcResult
import com.hilex.core.storage.export.SessionExportRepository
import com.hilex.core.storage.repository.A2aAgentRepository
import com.hilex.core.storage.repository.A2aCapabilityRepository
import com.hilex.core.storage.repository.A2aTaskRepository
import com.hilex.core.storage.repository.ApprovalRepository
import com.hilex.core.storage.repository.ArtifactRepository
import com.hilex.core.storage.repository.AuthorizationChange
import com.hilex.core.storage.repository.CapabilityGrantRepository
import com.hilex.core.storage.repository.ExecutionRepository
import com.hilex.core.storage.repository.ExecutionTargetRepository
import com.hilex.core.storage.repository.GoalRepository
import com.hilex.core.storage.repository.GoalRunRepository
import com.hilex.core.storage.repository.GoalTurnBindingRepository
import com.hilex.core.storage.repository.GoalUsageReservationRepository
import com.hilex.core.storage.repository.HighSensitivityRuleRepository
import com.hilex.core.storage.repository.InteractionReceiptRepository
import com.hilex.core.storage.repository.McpCapabilityRepository
import com.hilex.core.storage.repository.McpServerRepository
import com.hilex.core.storage.repository.MessageAttachmentRepository
import com.hilex.core.storage.repository.MessageReferenceSnapshotRepository
import com.hilex.core.storage.repository.MessageRepository
import com.hilex.core.storage.repository.ModelCallRepository
import com.hilex.core.storage.repository.PlanRepository
import com.hilex.core.storage.repository.ProviderConfigRepository
import com.hilex.core.storage.repository.RuntimeInstallRepository
import com.hilex.core.storage.repository.SessionExpertRepository
import com.hilex.core.storage.repository.SessionPermissionConfigRepository
import com.hilex.core.storage.repository.SessionRepository
import com.hilex.core.storage.repository.SessionRunControlRepository
import com.hilex.core.storage.repository.SessionSearchRepository
import com.hilex.core.storage.repository.SkillRepository
import com.hilex.core.storage.repository.SkillSnapshotRepository
import com.hilex.core.storage.repository.ToolAvailabilityRepository
import com.hilex.core.storage.repository.ToolCallRepository
import com.hilex.core.storage.repository.ToolCallReviewRepository
import com.hilex.core.storage.repository.ToolResultRepository
import com.hilex.core.storage.repository.TurnRepository
import com.hilex.core.storage.repository.TurnReviewReceiptRepository
import com.hilex.core.storage.repository.TurnRuntimeRecordRepository
import java.io.File

/**
 * Composition root for local persistence (HXA-014). The UI never touches the DAOs directly
 * (AGENTS.md); feature code receives a [HelixStorage] and works through its repositories.
 *
 * [withTransaction] runs [block] inside a single Room transaction — use it whenever a domain
 * operation must pair writes, e.g. a turn/tool-call state update with its audit event
 * (doc 9.2).
 */
class HelixStorage internal constructor(
    internal val database: HelixDatabase,
    val contentStore: ContentStore,
    val secrets: SecretStore,
    private val workspaceRoot: File =
        File(requireNotNull((contentStore as? FileContentStore)?.root?.parentFile), "workspaces"),
    private val composerDirectory: File =
        File(requireNotNull((contentStore as? FileContentStore)?.root), "composer-input"),
    private val observeGrant: (AuthorizationChange) -> Unit = {},
) {
    fun scheduledTurnChanges() = database.invalidationTracker.createFlow("turns", "tool_calls", "tool_call_reviews")

    val portableState by lazy {
        com.hilex.core.storage.backup
            .PortableStateRepository(database, contentStore)
    }

    val experts by lazy {
        com.hilex.core.storage.repository
            .ExpertLibraryRepository(database.expertDao())
    }

    val projects by lazy {
        com.hilex.core.storage.repository.ProjectRepository(
            database.projectDao(),
            ::withTransaction,
            directoryAvailable = { ref -> workspaces.find(ref.scopeId)?.availability == "READY" },
        )
    }

    val connectorMutationLock = Any()

    val connectors by lazy { database.connectorDao() }

    val workspaceCleanup by lazy {
        com.hilex.core.storage.repository.WorkspaceCleanupRepository(
            database.workspaceDao(),
            File(workspaceRoot, "managed").toPath(),
            transaction = { block -> database.runInTransaction(block) },
            directoryIdentity = WorkspaceNativeIdentity::witness,
        )
    }

    val workspaces by lazy {
        com.hilex.core.storage.repository.WorkspaceRepository(
            database.workspaceDao(),
            File(workspaceRoot, "managed").toPath(),
            transaction = { block -> database.runInTransaction(block) },
            directoryIdentity = WorkspaceNativeIdentity::witness,
        )
    }

    val sessions: SessionRepository by lazy {
        SessionRepository(
            database.sessionDao(),
            ::withTransaction,
            directoryForSession = { id, ref ->
                if (ref == null) workspaces.defaultDirectory(id, System.currentTimeMillis()) else ref
            },
            bindWorkspace = workspaces::bind,
        ) { id, timestamp ->
            sessionPermissionConfigs.setForSession(id, sessionPermissionConfigs.appDefault(), timestamp)
            connectors.snapshotDefaults(id)
        }
    }

    /** Optional input cache: no DAO, foreign key, or database transaction. */
    val composerDrafts by lazy {
        com.hilex.core.storage.input.ComposerInputCache(
            composerDirectory,
        )
    }

    val messages: MessageRepository by lazy {
        MessageRepository(database.messageDao(), contentStore, database.sessionSearchDao(), ::withTransaction)
    }
    val sessionCreation get() = database.sessionCreationDao()

    val sessionAccess by lazy {
        com.hilex.core.storage.repository.SessionAccessRepository(
            database.sessionAccessDao(),
            database.sessionHistoryDao(),
            { change -> afterCommit { observeGrant(change) } },
        )
    }

    val sessionHistory by lazy {
        com.hilex.core.storage.repository
            .SessionHistoryRepository(database.sessionHistoryDao(), contentStore, sessionAccess) { messageId ->
                sessionInputs.forMessage(messageId)?.delegation
            }
    }
    val sessionInputs by lazy {
        com.hilex.core.storage.repository
            .SessionInputRepository(database, contentStore)
    }
    val sessionExports: SessionExportRepository by lazy { SessionExportRepository(database, contentStore) }

    /**
     * Read-only search over the transactionally published text projection. Returned hits are bounded;
     * the source history is not truncated. The caller runs it off the UI thread.
     */
    val sessionSearch: SessionSearchRepository by lazy {
        SessionSearchRepository(database.sessionSearchDao())
    }
    val messageAttachments: MessageAttachmentRepository by lazy {
        MessageAttachmentRepository(database.messageAttachmentDao())
    }
    val messageReferenceSnapshots: MessageReferenceSnapshotRepository by lazy {
        MessageReferenceSnapshotRepository(database.messageReferenceSnapshotDao(), contentStore)
    }
    val turnTraces get() = database.turnTraceDao()
    val turns: TurnRepository by lazy { TurnRepository(database.turnDao()) }
    val turnRuntimeRecords: TurnRuntimeRecordRepository by lazy {
        TurnRuntimeRecordRepository(database.turnRuntimeRecordDao())
    }
    val turnReviewReceipts: TurnReviewReceiptRepository by lazy {
        TurnReviewReceiptRepository(database.turnReviewReceiptDao())
    }
    val modelCalls: ModelCallRepository by lazy { ModelCallRepository(database.modelCallDao(), ::withTransaction) }

    fun recordScriptParent(
        sessionId: String,
        turnId: String,
        childCallId: String,
        parentCallId: String,
        parentName: String,
        retainingExecution: Boolean,
    ) = withTransaction {
        require(turns.resolve(turnId).sessionId == sessionId && childCallId != parentCallId) { "SCRIPT_OWNER_MISMATCH" }
        val parent = toolCalls.byTurnAndCallId(turnId, parentCallId)
        require(
            parent != null && parent.name == parentName &&
                (parent.state == "RUNNING" || (retainingExecution && parent.state == "COMPLETED")),
        ) { "SCRIPT_PARENT_NOT_RUNNING" }
        database.scriptCallParentDao().insert(
            com.hilex.core.storage.entity
                .ScriptCallParentEntity(turnId, childCallId, parent.id),
        )
    }

    fun scriptParentId(
        turnId: String,
        childCallId: String,
    ): String? = database.scriptCallParentDao().parentId(turnId, childCallId)

    val toolCalls: ToolCallRepository by lazy { ToolCallRepository(database.toolCallDao(), ::withTransaction) }
    val toolResults: ToolResultRepository by lazy { ToolResultRepository(database.toolResultDao(), contentStore) }
    val toolCallReviews: ToolCallReviewRepository by lazy {
        ToolCallReviewRepository(
            database.toolCallReviewDao(),
            database.toolCallDao(),
            database.turnDao(),
        )
    }
    val approvals: ApprovalRepository by lazy { ApprovalRepository(database.approvalDao()) }

    /**
     * Session permission configurations (HXA-209, ADR-PERMISSIONS-001): the per-session
     * compiled config rows, the app-default row and the per-session CUSTOM draft (the
     * copied-then-edited snapshot that survives a preset switch). Written by the user
     * application service; the dispatcher reads [SessionPermissionConfigRepository.forSession]
     * / [SessionPermissionConfigRepository.appDefault].
     */
    val sessionPermissionConfigs: SessionPermissionConfigRepository by lazy {
        SessionPermissionConfigRepository(
            database.sessionPermissionConfigDao(),
            database.sessionPermissionDefaultsDao(),
            database.sessionPermissionDraftDao(),
        )
    }

    val sessionRunControls: SessionRunControlRepository by lazy {
        SessionRunControlRepository(database.sessionRunControlDao())
    }

    val sessionExperts: SessionExpertRepository by lazy {
        SessionExpertRepository(database.sessionExpertDao())
    }

    /**
     * Two-state tool availability per identity + scope (HXA-209, ADR-PERMISSIONS-001 section
     * 1.1); the dispatcher and every exposure surface read through
     * [ToolAvailabilityRepository.statesFor].
     */
    val toolAvailability: ToolAvailabilityRepository by lazy {
        ToolAvailabilityRepository(database.toolAvailabilityDao())
    }

    val interactionReceipts: InteractionReceiptRepository by lazy {
        InteractionReceiptRepository(database.interactionReceiptDao())
    }
    val executions: ExecutionRepository by lazy { ExecutionRepository(database.executionDao()) }
    val documentSnapshots by lazy { database.documentSnapshotDao() }
    val artifacts: ArtifactRepository by lazy {
        ArtifactRepository(database.artifactDao()) { reference, write ->
            database.runInTransaction {
                if (reference.startsWith("scope:ws-")) {
                    val scope =
                        com.hilex.core.workspace.FileScopePath
                            .fromModelReference(reference)
                            .scopeId
                    require(database.workspaceDao().find(scope)?.availability == "READY") {
                        "Workspace must be ready before artifact registration"
                    }
                }
                write()
            }
        }
    }
    val jobObservations by lazy { database.jobObservationDao() }
    val runtimeJobs by lazy { database.runtimeJobDao() }
    val providerConfigs: ProviderConfigRepository by lazy {
        ProviderConfigRepository(database.providerConfigDao())
    }

    val runtimeInstalls: RuntimeInstallRepository by lazy {
        RuntimeInstallRepository(database.runtimeInstallDao())
    }

    val executionTargets: ExecutionTargetRepository by lazy {
        ExecutionTargetRepository(database.executionTargetDao())
    }

    val capabilityGrants: CapabilityGrantRepository by lazy {
        CapabilityGrantRepository(database.capabilityGrantDao())
    }

    val plans: PlanRepository by lazy {
        val contentRoot = requireNotNull((contentStore as? FileContentStore)?.root)
        PlanRepository(database.planDao(), File(contentRoot.parentFile, "${contentRoot.name}-plans").toPath())
    }
    val goals: GoalRepository by lazy { GoalRepository(database.goalDao()) }
    val goalControls: com.hilex.core.storage.dao.GoalControlDao by lazy { database.goalControlDao() }
    val goalTurnBindings: GoalTurnBindingRepository by lazy { GoalTurnBindingRepository(database.goalTurnBindingDao()) }
    val goalUsageReservations: GoalUsageReservationRepository by lazy {
        GoalUsageReservationRepository(database.goalUsageReservationDao())
    }
    val goalRuns: GoalRunRepository by lazy { GoalRunRepository(database.goalRunDao()) }
    val mcpServers: McpServerRepository by lazy { McpServerRepository(database.mcpServerDao()) }
    val mcpCapabilities: McpCapabilityRepository by lazy {
        McpCapabilityRepository(database.mcpCapabilityDao())
    }

    val skills: SkillRepository by lazy { SkillRepository(database.skillDao()) }
    val skillSnapshots: SkillSnapshotRepository by lazy { SkillSnapshotRepository(database.skillSnapshotDao()) }

    val highSensitivityRules: HighSensitivityRuleRepository by lazy {
        HighSensitivityRuleRepository(database.highSensitivityRuleDao())
    }

    val a2aAgents: A2aAgentRepository by lazy { A2aAgentRepository(database.a2aAgentDao()) }
    val a2aCapabilities: A2aCapabilityRepository by lazy {
        A2aCapabilityRepository(database.a2aAgentDao(), database.a2aCapabilityDao())
    }
    val a2aTasks: A2aTaskRepository by lazy { A2aTaskRepository(database.a2aTaskDao()) }

    private class CommitScope {
        val observations = mutableListOf<() -> Unit>()
        var rollbackOnly = false
    }

    private val commitScope = ThreadLocal<CommitScope>()

    /** Synchronous commands share the outer Room transaction and its commit outcome. */
    fun withTransaction(block: () -> Unit) {
        val outer = commitScope.get()
        val scope = outer ?: CommitScope()
        var completed = false
        try {
            if (outer == null) commitScope.set(scope)
            contentStore.withPublication { database.runInTransaction(Runnable { block() }) }
            completed = true
        } finally {
            if (!completed) scope.rollbackOnly = true
            if (outer == null) commitScope.remove()
        }
        if (outer == null && !scope.rollbackOnly) {
            scope.observations.forEach(::afterCommit)
        }
    }

    /** Unmanaged Room transactions have no observable commit here. Omit diagnostics in that case. */
    fun afterCommit(observe: () -> Unit) {
        val scope = commitScope.get()
        if (scope != null) {
            scope.observations.add(observe)
        } else if (!database.inTransaction()) {
            observe()
        }
    }

    /** Closes the database; a later [open] over the same file sees exactly the committed rows. */
    fun close() {
        database.close()
    }

    /**
     * Irreversible, user-confirmed privacy erase. Normal conversation removal remains archive.
     * Room rows and unbound interaction/audit rows commit atomically; content-addressed bodies
     * are removed afterwards only when no surviving row references the same hash. Workspace paths
     * are returned to the app layer, which owns the scoped filesystem and deletes only paths no
     * surviving artifact row references.
     */
    fun deleteSessionPermanently(
        sessionId: String,
        expectedIdleTurnCount: Int? = null,
    ): SessionDeletionManifest =
        contentStore.withPublication {
            require(sessionId.isNotBlank()) { "sessionId must not be blank" }
            val messageRefs = database.messageDao().contentRefsBySession(sessionId)
            val referenceRefs = database.messageReferenceSnapshotDao().contentRefsByTargetSession(sessionId)
            val resultRefs = database.toolResultDao().contentRefsBySession(sessionId)
            val inputRefs = database.sessionInputDao().contentRefsBySession(sessionId)
            val documentRefs = documentSnapshots.contentRefsBySession(sessionId)
            val artifactPaths = database.artifactDao().listBySession(sessionId).map { it.relativePath }
            val removedGoalIds = mutableListOf<String>()
            database.runInTransaction {
                require(database.sessionDao().byId(sessionId) != null) { "session not found: $sessionId" }
                if (expectedIdleTurnCount != null) {
                    check(
                        turns.countForDeletion(sessionId) == expectedIdleTurnCount,
                    ) { "SESSION_CHANGED_DURING_DELETION" }
                }
                goalControls.bySession(sessionId).forEach { control ->
                    val goal = goals.resolve(control.goalId)
                    check(goal.state != "RUNNING" && goalRuns.listOpenByGoal(goal.id).isEmpty())
                    goals.delete(goal.id)
                    removedGoalIds += goal.id
                    goal.planId?.takeIf { goals.countByPlan(it) == 0 }?.let(plans::delete)
                }
                database.workspaceDao().releaseOwnership(sessionId)
                database.interactionReceiptDao().deleteBySession(sessionId)
                check(database.sessionDao().deletePermanently(sessionId) == 1) { "session deletion lost its target" }
            }
            val deletedBodies =
                (messageRefs + referenceRefs + resultRefs + inputRefs + documentRefs).distinct().mapNotNull { encoded ->
                    val stillReferenced =
                        database.messageDao().countByContentRef(encoded) > 0 ||
                            database.messageReferenceSnapshotDao().countByContentRef(encoded) > 0 ||
                            database.toolResultDao().countByContentRef(encoded) > 0 ||
                            database.sessionInputDao().countByContentRef(encoded) > 0 ||
                            documentSnapshots.countByContentRef(encoded) > 0
                    if (!stillReferenced && contentStore.delete(ContentRef.parse(encoded))) encoded else null
                }
            val unreferencedPaths =
                artifactPaths.distinct().filter { path ->
                    database.artifactDao().countByRelativePath(path) == 0
                }
            composerDrafts.removeSession(sessionId)
            SessionDeletionManifest(sessionId, deletedBodies.size, unreferencedPaths, removedGoalIds)
        }

    /**
     * Reclaims abandoned temporary write files and orphaned large content bodies that have
     * no references in Room (e.g. after database pruning or aborted transactions).
     */
    fun collectGarbage(
        gracePeriodMillis: Long = StorageGarbageCollector.DEFAULT_GRACE_PERIOD_MS,
        now: Long = System.currentTimeMillis(),
    ): StorageGcResult {
        val root = (contentStore as? FileContentStore)?.root ?: return StorageGcResult(0, 0, 0L, 0)
        return StorageGarbageCollector.collectGarbage(root, database, gracePeriodMillis, now)
    }

    companion object {
        fun create(
            context: Context,
            observeGrant: (AuthorizationChange) -> Unit = {},
        ): HelixStorage {
            val database = openDevelopmentDatabase(context, HelixDatabase.DATABASE_NAME)
            val contentStore = FileContentStore(File(context.filesDir, CONTENT_DIR))
            return HelixStorage(
                database,
                contentStore,
                AndroidKeystoreSecretStore.create(context),
                File(context.filesDir, "workspaces"),
                File(context.noBackupFilesDir, "composer-input"),
                observeGrant,
            )
        }

        /**
         * Opens a database with an explicit name and content directory. Callers see [HelixStorage]
         * only — the Room types stay inside this module (feature layers never touch them).
         */
        fun open(
            context: Context,
            databaseName: String,
            contentDir: File,
            observeGrant: (AuthorizationChange) -> Unit = {},
        ): HelixStorage {
            val database = openDevelopmentDatabase(context, databaseName)
            return HelixStorage(
                database,
                FileContentStore(contentDir),
                AndroidKeystoreSecretStore.create(context),
                File(contentDir.parentFile, "workspaces-$databaseName"),
                observeGrant = observeGrant,
            )
        }

        private const val CONTENT_DIR = "helix-content"

        /** Startup maintenance can inspect the same guard without opening a persistent Room instance. */
        fun requireCurrentPreview(context: Context) =
            PreviewDatabaseGate.requireCompatible(context, HelixDatabase.DATABASE_NAME)

        /** Old previews stay untouched until the foreground startup warning is explicitly confirmed. */
        internal fun openDevelopmentDatabase(
            context: Context,
            name: String,
        ): HelixDatabase {
            PreviewDatabaseGate.requireCompatible(context, name)
            val database =
                Room
                    .databaseBuilder(context, HelixDatabase::class.java, name)
                    .openHelperFactory(PreservingSQLiteOpenHelperFactory())
                    .build()
            var opened = false
            try {
                database.openHelper.writableDatabase
                opened = true
                return database
            } finally {
                if (!opened) database.close()
            }
        }
    }
}

data class SessionDeletionManifest(
    val sessionId: String,
    val deletedContentBodies: Int,
    val unreferencedWorkspacePaths: List<String>,
    val removedGoalIds: List<String>,
)
