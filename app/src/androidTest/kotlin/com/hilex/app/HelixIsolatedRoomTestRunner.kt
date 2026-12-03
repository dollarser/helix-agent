package com.hilex.app

import android.app.Application
import android.content.Context
import android.os.Bundle
import androidx.test.runner.AndroidJUnitRunner

/** Test-only host: never constructs HelixApplication or opens its production container. */
class HelixIsolatedRoomTestRunner : AndroidJUnitRunner() {
    override fun newApplication(
        cl: ClassLoader,
        className: String,
        context: Context,
    ): Application {
        check(context.packageName in ISOLATED_PACKAGES) { "Isolated Room tests require the validation APK" }
        return super.newApplication(cl, Application::class.java.name, context)
    }

    override fun onCreate(arguments: Bundle?) {
        check(targetContext.packageName in ISOLATED_PACKAGES)
        requireNotNull(arguments)
        check(arguments.getString("helix.isolatedRoom") == "true")
        check(arguments.getString("helix.preserveUserSettings") == "true")
        val selected = requireNotNull(arguments.getString("class")) { "Select explicit isolated test classes" }
        if (targetContext.packageName == "com.hilex.agent.asrvalidation") {
            check(selected == "com.hilex.app.files.SafSystemDirectoryReliabilityDeviceTest")
        }
        check(
            selected.split(',').all { selection ->
                val name = selection.substringBefore('#')
                name in CLASSES && (selection == name || selection.substringAfter('#') in METHODS[name].orEmpty())
            },
        ) { "Test selection is not allowed in the plain Application host" }
        check(arguments.getString("package") == null && arguments.getString("notClass") == null)
        super.onCreate(arguments)
    }

    private companion object {
        val ISOLATED_PACKAGES = setOf("com.hilex.agent.advanced.asrvalidation", "com.hilex.agent.asrvalidation")
        val CLASSES =
            setOf(
                "com.hilex.app.infrastructure.conversation.ConversationReferenceKnowledgeDeviceTest",
                "com.hilex.app.chat.ConversationPersistenceBoundaryDeviceTest",
                "com.hilex.app.infrastructure.conversation.ConversationGoalPlanBoundaryDeviceTest",
                "com.hilex.app.chat.AttachmentNormalizationBindingDeviceTest",
                "com.hilex.app.chat.ConversationScreenSnapshotDeviceTest",
                "com.hilex.app.infrastructure.chat.RoomSessionInputCommandsDeviceTest",
                "com.hilex.app.chat.MessageRegenerateDeviceTest",
                "com.hilex.app.chat.AutomaticRecoveryPersistenceDeviceTest",
                "com.hilex.app.documents.SafSnapshotCapacityDeviceTest",
                "com.hilex.app.files.SafDirectoryReliabilityDeviceTest",
                "com.hilex.app.documents.SafPlatformCancellationDeviceTest",
                "com.hilex.app.files.SafSystemDirectoryReliabilityDeviceTest",
                "com.hilex.app.files.SafSourcePermissionRemovalDeviceTest",
                "com.hilex.app.ui.FilesSafRefreshDeviceTest",
                "com.hilex.app.provider.ui.ProviderUnifiedSettingsDeviceTest",
                "com.hilex.app.provider.ui.ProviderApiKeyVisibilityDeviceTest",
                "com.hilex.app.provider.ProviderKeyRevealDeviceTest",
                "com.hilex.app.provider.ProviderModelsIntegrationDeviceTest",
                "com.hilex.app.provider.ProviderDirectoryWireDeviceTest",
                "com.hilex.app.provider.ui.ProviderAccountDialogDeviceTest",
                "com.hilex.app.provider.ui.ProviderModelsDialogDeviceTest",
                "com.hilex.app.provider.ui.ProviderModelActionFailureDeviceTest",
                "com.hilex.app.provider.ProviderDraftSaveDeviceTest",
                "com.hilex.app.ui.ProviderSettingsFormDeviceTest",
                "com.hilex.app.ui.ProviderModelPickerDeviceTest",
                "com.hilex.app.files.SafSystemProcessRecoveryDeviceTest",
                "com.hilex.app.eval.BackgroundPreviewUiDeviceTest",
            )

        // Whole audited classes are preferred; method selection is explicit rather than a wildcard.
        val METHODS =
            mapOf(
                "com.hilex.app.documents.SafSnapshotCapacityDeviceTest" to
                    setOf(
                        "cancellationRetainsPhysicalCapacityAndStagingUntilProviderActuallyReturns",
                        "timeoutRetainsPhysicalCapacityAndStagingUntilProviderActuallyReturns",
                    ),
                "com.hilex.app.files.SafDirectoryReliabilityDeviceTest" to
                    setOf(
                        "readDotPagesUseTheDocumentProviderAndRejectRevocation",
                        "nestedSearchHonorsResultAndScanLimitsAndHidesMetadata",
                        "bidirectionalAdditionsAndSingleSideEditsUseVerifiedProviderBytes",
                        "doubleEditConflictSurvivesReopenUntilExplicitContentReconciliation",
                        "oneSidedDeletionAndTypeReplacementNeverDestroyTheOtherSide",
                        "revokedGrantStopsSyncAndReauthorizationResumesFromSavedBaseline",
                        "providerScanDepthLimitLeavesBothTreesUntouched",
                        "interruptedPrivateTransferBlocksSyncUntilExplicitRecovery",
                    ),
                "com.hilex.app.documents.SafPlatformCancellationDeviceTest" to
                    setOf(
                        "cooperativeProviderCanCancelQueryAndAssetOpen",
                        "cancellationDoesNotForceAnUncooperativeProviderToReturn",
                        "providerCancellationCallbackCanItselfBlockItsCallingThread",
                    ),
                "com.hilex.app.files.SafSystemProcessRecoveryDeviceTest" to
                    setOf("publishedSyncSurvivesProcessDeathWithoutAutomaticReplay"),
                "com.hilex.app.files.SafSystemDirectoryReliabilityDeviceTest" to
                    setOf("systemProviderSearchAndSyncConflictRecoverAfterServiceReopen"),
                "com.hilex.app.infrastructure.conversation.ConversationReferenceKnowledgeDeviceTest" to
                    setOf(
                        "referencesKeepTheirCapturedCeilingAndRejectChangedCapturedHistory",
                        "onlyOwnedUnsupersededTerminalRepliesPublishAndRepeatedSaveIsIdempotent",
                        "notePublicationDoesNotHoldRoomAndCannotRetargetItsCapturedReply",
                    ),
                "com.hilex.app.chat.ConversationPersistenceBoundaryDeviceTest" to
                    setOf(
                        "retrySourceDoesNotBorrowFutureOrForeignInput",
                        "regenerateChecksMessageOwnerAndSourceFromOneRead",
                        "locatedWindowIsDetachedFromLaterHistoryWrites",
                        "messageEditorUsesOpaqueVersionAndRefusesStaleSnapshot",
                    ),
                "com.hilex.app.infrastructure.conversation.ConversationGoalPlanBoundaryDeviceTest" to
                    setOf(
                        "approvalAndAuditRollbackTogether",
                        "reviseAndCancelAuditFailuresLeaveThePlanReviewable",
                        "adapterRejectsStaleExecutionBindingsWithoutCreatingGoals",
                        "concurrentApprovedExecutionReturnsOneBoundGoalAndOneAudit",
                        "invalidAndStaleObjectiveEditsDoNotClaimAnUnboundGoal",
                        "objectiveEditCommitsOwnershipRevisionAndAuditTogether",
                        "objectiveAuditFailureRollsBackTheEditAndNewOwnership",
                    ),
                "com.hilex.app.chat.ConversationScreenSnapshotDeviceTest" to
                    setOf(
                        "durableFactsAreDetachedAndMissingIsNotAReadFailure",
                    ),
                "com.hilex.app.chat.MessageRegenerateDeviceTest" to
                    setOf(
                        "completedAndBlockedGoalsRefuseRegenerationWithoutHidingHistory",
                        "exhaustedGoalKeepsBudgetBlockButDoesNotSupersedeAnswer",
                        "admittedGoalRegenerationCommitsHistoryRunAndRuntimeTogether",
                        "invalidHistoryAfterGoalAdmissionRollsBackTheNewRunAndTurn",
                    ),
                "com.hilex.app.chat.AutomaticRecoveryPersistenceDeviceTest" to
                    setOf(
                        "stopDuringInputRevalidationCannotResumeOrFailTheParkedInput",
                        "inputEditDuringRevalidationCannotBeFailedUsingItsNewRevision",
                        "archivedSessionDuringRevalidationCannotResumeOrFailItsInput",
                    ),
            )
    }
}
