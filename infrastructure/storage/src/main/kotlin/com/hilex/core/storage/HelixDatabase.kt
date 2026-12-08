package com.hilex.core.storage

import androidx.room.Database
import androidx.room.RoomDatabase
import com.hilex.core.storage.dao.A2aAgentDao
import com.hilex.core.storage.dao.A2aCapabilityDao
import com.hilex.core.storage.dao.A2aTaskDao
import com.hilex.core.storage.dao.ApprovalDao
import com.hilex.core.storage.dao.ArtifactDao
import com.hilex.core.storage.dao.CapabilityGrantDao
import com.hilex.core.storage.dao.ExecutionDao
import com.hilex.core.storage.dao.ExecutionTargetDao
import com.hilex.core.storage.dao.GoalDao
import com.hilex.core.storage.dao.GoalRunDao
import com.hilex.core.storage.dao.GoalTurnBindingDao
import com.hilex.core.storage.dao.GoalUsageReservationDao
import com.hilex.core.storage.dao.HighSensitivityRuleDao
import com.hilex.core.storage.dao.InteractionReceiptDao
import com.hilex.core.storage.dao.JobObservationDao
import com.hilex.core.storage.dao.McpCapabilityDao
import com.hilex.core.storage.dao.McpServerDao
import com.hilex.core.storage.dao.MessageAttachmentDao
import com.hilex.core.storage.dao.MessageDao
import com.hilex.core.storage.dao.MessageReferenceSnapshotDao
import com.hilex.core.storage.dao.ModelCallDao
import com.hilex.core.storage.dao.PlanDao
import com.hilex.core.storage.dao.ProviderConfigDao
import com.hilex.core.storage.dao.RuntimeInstallDao
import com.hilex.core.storage.dao.RuntimeJobDao
import com.hilex.core.storage.dao.SessionDao
import com.hilex.core.storage.dao.SessionExpertDao
import com.hilex.core.storage.dao.SessionPermissionConfigDao
import com.hilex.core.storage.dao.SessionPermissionDefaultsDao
import com.hilex.core.storage.dao.SessionPermissionDraftDao
import com.hilex.core.storage.dao.SkillDao
import com.hilex.core.storage.dao.SkillSnapshotDao
import com.hilex.core.storage.dao.ToolAvailabilityDao
import com.hilex.core.storage.dao.ToolCallDao
import com.hilex.core.storage.dao.ToolCallReviewDao
import com.hilex.core.storage.dao.ToolResultDao
import com.hilex.core.storage.dao.TurnDao
import com.hilex.core.storage.dao.TurnReviewReceiptDao
import com.hilex.core.storage.dao.TurnRuntimeRecordDao
import com.hilex.core.storage.entity.A2aAgentEntity
import com.hilex.core.storage.entity.A2aCapabilityEntity
import com.hilex.core.storage.entity.A2aTaskEntity
import com.hilex.core.storage.entity.ApprovalEntity
import com.hilex.core.storage.entity.ArtifactEntity
import com.hilex.core.storage.entity.CapabilityGrantEntity
import com.hilex.core.storage.entity.ExecutionEntity
import com.hilex.core.storage.entity.ExecutionTargetEntity
import com.hilex.core.storage.entity.GoalEntity
import com.hilex.core.storage.entity.GoalRunEntity
import com.hilex.core.storage.entity.GoalTurnBindingEntity
import com.hilex.core.storage.entity.GoalUsageReservationEntity
import com.hilex.core.storage.entity.HighSensitivityRuleEntity
import com.hilex.core.storage.entity.InteractionReceiptEntity
import com.hilex.core.storage.entity.McpCapabilityEntity
import com.hilex.core.storage.entity.McpServerEntity
import com.hilex.core.storage.entity.MessageAttachmentEntity
import com.hilex.core.storage.entity.MessageEntity
import com.hilex.core.storage.entity.MessageReferenceSnapshotEntity
import com.hilex.core.storage.entity.ModelCallEntity
import com.hilex.core.storage.entity.PlanEntity
import com.hilex.core.storage.entity.ProviderConfigEntity
import com.hilex.core.storage.entity.RuntimeInstallEntity
import com.hilex.core.storage.entity.SessionEntity
import com.hilex.core.storage.entity.SessionExpertEntity
import com.hilex.core.storage.entity.SessionPermissionConfigEntity
import com.hilex.core.storage.entity.SessionPermissionDefaultsEntity
import com.hilex.core.storage.entity.SessionPermissionDraftEntity
import com.hilex.core.storage.entity.SkillEntity
import com.hilex.core.storage.entity.SkillSnapshotEntity
import com.hilex.core.storage.entity.ToolAvailabilityEntity
import com.hilex.core.storage.entity.ToolCallEntity
import com.hilex.core.storage.entity.ToolCallReviewEntity
import com.hilex.core.storage.entity.ToolResultEntity
import com.hilex.core.storage.entity.TurnEntity
import com.hilex.core.storage.entity.TurnReviewReceiptEntity
import com.hilex.core.storage.entity.TurnRuntimeRecordEntity

/**
 * Helix local database. The current pre-launch baseline remains version 1; incompatible
 * earlier internal schemas require explicit owner reset, not an App migration chain.
 *
 * Foreign keys and indexes are declared by the current entities and enforced by Room. The
 * committed schema exports define the current baseline. Managed credentials
 * stay in SecretStore: provider/MCP rows store aliases. User content and search projections may
 * contain user-provided sensitive text; content files are not an encryption boundary.
 */
@Database(
    entities =
        [
            com.hilex.core.storage.entity.ProjectEntity::class,
            com.hilex.core.storage.entity.ConversationStartProjectEntity::class,
            com.hilex.core.storage.entity.ProjectSessionEntity::class,
            SessionEntity::class,
            com.hilex.core.storage.entity.SessionAccessGrantEntity::class,
            com.hilex.core.storage.entity.SessionCreationGrantEntity::class,
            com.hilex.core.storage.entity.SessionCreationReceiptEntity::class,
            com.hilex.core.storage.entity.WorkspaceEntity::class,
            com.hilex.core.storage.entity.SessionWorkspaceEntity::class,
            com.hilex.core.storage.entity.ModelCallWorkspaceEntity::class,
            com.hilex.core.storage.entity.ConnectorInstallationEntity::class,
            com.hilex.core.storage.entity.SessionConnectorEntity::class,
            com.hilex.core.storage.entity.ConnectorEndpointEntity::class,
            MessageEntity::class,
            com.hilex.core.storage.entity.MessageSearchEntity::class,
            MessageAttachmentEntity::class,
            MessageReferenceSnapshotEntity::class,
            com.hilex.core.storage.entity.DocumentSnapshotEntity::class,
            TurnEntity::class,
            ModelCallEntity::class,
            ToolCallEntity::class,
            com.hilex.core.storage.entity.ScriptCallParentEntity::class,
            ToolResultEntity::class,
            ApprovalEntity::class,
            InteractionReceiptEntity::class,
            ExecutionEntity::class,
            ArtifactEntity::class,
            com.hilex.core.storage.entity.JobObservationEntity::class,
            com.hilex.core.storage.entity.ProotJobEntity::class,
            com.hilex.core.storage.entity.SubscriptionJobEntity::class,
            ProviderConfigEntity::class,
            RuntimeInstallEntity::class,
            PlanEntity::class,
            GoalEntity::class,
            GoalRunEntity::class,
            GoalTurnBindingEntity::class,
            GoalUsageReservationEntity::class,
            McpServerEntity::class,
            McpCapabilityEntity::class,
            SkillEntity::class,
            SkillSnapshotEntity::class,
            CapabilityGrantEntity::class,
            ExecutionTargetEntity::class,
            HighSensitivityRuleEntity::class,
            A2aAgentEntity::class,
            A2aCapabilityEntity::class,
            A2aTaskEntity::class,
            com.hilex.core.storage.entity.GoalControlEntity::class,
            SessionPermissionConfigEntity::class,
            ToolAvailabilityEntity::class,
            SessionPermissionDefaultsEntity::class,
            SessionPermissionDraftEntity::class,
            SessionExpertEntity::class,
            com.hilex.core.storage.entity.ExpertEntity::class,
            com.hilex.core.storage.entity.SessionRunControlEntity::class,
            com.hilex.core.storage.entity.SessionInputEntity::class,
            com.hilex.core.storage.entity.SessionDelegationReceiptEntity::class,
            com.hilex.core.storage.entity.SessionInputAttachmentEntity::class,
            ToolCallReviewEntity::class,
            TurnRuntimeRecordEntity::class,
            TurnReviewReceiptEntity::class,
        ],
    version = 1,
    exportSchema = true,
)
@Suppress("TooManyFunctions") // Room @Database requires one accessor per persisted aggregate/feature table.
abstract class HelixDatabase : RoomDatabase() {
    abstract fun documentSnapshotDao(): com.hilex.core.storage.dao.DocumentSnapshotDao

    abstract fun projectDao(): com.hilex.core.storage.dao.ProjectDao

    abstract fun connectorDao(): com.hilex.core.storage.dao.ConnectorDao

    abstract fun goalControlDao(): com.hilex.core.storage.dao.GoalControlDao

    abstract fun sessionInputDao(): com.hilex.core.storage.dao.SessionInputDao

    abstract fun workspaceDao(): com.hilex.core.storage.dao.WorkspaceDao

    abstract fun sessionDao(): SessionDao

    abstract fun messageDao(): MessageDao

    abstract fun sessionSearchDao(): com.hilex.core.storage.dao.SessionSearchDao

    abstract fun sessionCreationDao(): com.hilex.core.storage.dao.SessionCreationDao

    abstract fun sessionAccessDao(): com.hilex.core.storage.dao.SessionAccessDao

    abstract fun sessionHistoryDao(): com.hilex.core.storage.dao.SessionHistoryDao

    abstract fun messageAttachmentDao(): MessageAttachmentDao

    abstract fun messageReferenceSnapshotDao(): MessageReferenceSnapshotDao

    abstract fun turnDao(): TurnDao

    abstract fun turnTraceDao(): com.hilex.core.storage.dao.TurnTraceDao

    abstract fun turnRuntimeRecordDao(): TurnRuntimeRecordDao

    abstract fun turnReviewReceiptDao(): TurnReviewReceiptDao

    abstract fun modelCallDao(): ModelCallDao

    abstract fun scriptCallParentDao(): com.hilex.core.storage.dao.ScriptCallParentDao

    abstract fun toolCallDao(): ToolCallDao

    abstract fun toolResultDao(): ToolResultDao

    abstract fun toolCallReviewDao(): ToolCallReviewDao

    abstract fun approvalDao(): ApprovalDao

    abstract fun interactionReceiptDao(): InteractionReceiptDao

    abstract fun executionDao(): ExecutionDao

    abstract fun artifactDao(): ArtifactDao

    abstract fun jobObservationDao(): JobObservationDao

    abstract fun runtimeJobDao(): RuntimeJobDao

    abstract fun providerConfigDao(): ProviderConfigDao

    abstract fun runtimeInstallDao(): RuntimeInstallDao

    abstract fun executionTargetDao(): ExecutionTargetDao

    abstract fun capabilityGrantDao(): CapabilityGrantDao

    abstract fun planDao(): PlanDao

    abstract fun goalDao(): GoalDao

    abstract fun goalRunDao(): GoalRunDao

    abstract fun goalUsageReservationDao(): GoalUsageReservationDao

    abstract fun goalTurnBindingDao(): GoalTurnBindingDao

    abstract fun mcpServerDao(): McpServerDao

    abstract fun mcpCapabilityDao(): McpCapabilityDao

    abstract fun skillDao(): SkillDao

    abstract fun skillSnapshotDao(): SkillSnapshotDao

    abstract fun highSensitivityRuleDao(): HighSensitivityRuleDao

    abstract fun a2aAgentDao(): A2aAgentDao

    abstract fun a2aCapabilityDao(): A2aCapabilityDao

    abstract fun a2aTaskDao(): A2aTaskDao

    abstract fun sessionPermissionConfigDao(): SessionPermissionConfigDao

    abstract fun sessionPermissionDraftDao(): SessionPermissionDraftDao

    abstract fun expertDao(): com.hilex.core.storage.dao.ExpertDao

    abstract fun sessionExpertDao(): SessionExpertDao

    abstract fun toolAvailabilityDao(): ToolAvailabilityDao

    abstract fun sessionPermissionDefaultsDao(): SessionPermissionDefaultsDao

    abstract fun sessionRunControlDao(): com.hilex.core.storage.dao.SessionRunControlDao

    companion object {
        const val DATABASE_NAME = "helix.db"
    }
}
