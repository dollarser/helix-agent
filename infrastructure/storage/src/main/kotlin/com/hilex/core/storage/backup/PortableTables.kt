package com.hilex.core.storage.backup

import com.hilex.core.model.input.ModelDelegationOrigin
import com.hilex.core.model.input.SessionInputOrigin
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

/** Closed current-format product records. Authorization tickets, caches and live ownership are excluded. */
internal object PortableTables {
    val columns =
        linkedMapOf(
            "tool_call_reviews" to listOf("toolCallId", "decision", "reviewedAt"),
            "turn_review_receipts" to listOf("turnId", "clientActionId", "actionFingerprint"),
            "projects" to
                listOf(
                    "id",
                    "name",
                    "description",
                    "instructions",
                    "workspaceId",
                    "relativePath",
                    "revision",
                    "createdAt",
                    "updatedAt",
                    "archivedAt",
                ),
            "workspaces" to
                listOf(
                    "id",
                    "backend",
                    "locator",
                    "identityKey",
                    "ownership",
                    "availability",
                    "witness",
                    "ownerSessionId",
                    "createdAt",
                ),
            "provider_configs" to
                listOf(
                    "id",
                    "displayName",
                    "protocol",
                    "endpoint",
                    "model",
                    "headersJson",
                    "secretAlias",
                    "capabilitySnapshot",
                    "provisioningKind",
                    "transportKind",
                    "authKind",
                ),
            "sessions" to
                listOf(
                    "id",
                    "title",
                    "providerId",
                    "modelId",
                    "createdAt",
                    "archivedAt",
                    "directoryRef",
                    "lastActivityAt",
                    "searchTitle",
                ),
            "project_sessions" to
                listOf(
                    "sessionId",
                    "projectId",
                ),
            "session_workspaces" to
                listOf(
                    "sessionId",
                    "workspaceId",
                    "relativePath",
                    "revision",
                    "recoveredAt",
                ),
            "turns" to
                listOf(
                    "id",
                    "sessionId",
                    "state",
                    "stepCount",
                    "startedAt",
                    "endedAt",
                    "errorCode",
                    "resultCollectedAt",
                    "pauseRequestedAt",
                    "clientRequestId",
                    "inputFingerprint",
                    "recoveryFromTurnId",
                    "loopResetOrdinal",
                    "recoveryClaimedAt",
                    "recoveryEndedReason",
                    "humanHandoffState",
                    "humanHandoffAt",
                ),
            "model_calls" to
                listOf(
                    "id",
                    "turnId",
                    "providerSnapshot",
                    "state",
                    "usage",
                    "requestId",
                    "promptFingerprint",
                    "promptSections",
                    "requestManifest",
                    "ordinal",
                    "createdAt",
                    "settledAt",
                    "toolMessageId",
                    "summaryRequest",
                    "budgetRequest",
                    "failureFacts",
                ),
            "model_call_workspaces" to
                listOf(
                    "modelCallId",
                    "workspaceId",
                    "relativePath",
                    "bindingRevision",
                ),
            "messages" to
                listOf(
                    "id",
                    "sessionId",
                    "turnId",
                    "role",
                    "kind",
                    "contentRef",
                    "sequence",
                    "supersededBy",
                    "createdAt",
                ),
            "artifacts" to
                listOf(
                    "id",
                    "sessionId",
                    "relativePath",
                    "mediaType",
                    "size",
                    "sha256",
                    "turnId",
                    "purpose",
                ),
            "message_attachments" to
                listOf(
                    "rowId",
                    "messageId",
                    "artifactId",
                    "ordinal",
                    "purpose",
                    "boundSha256",
                ),
            "message_reference_snapshots" to
                listOf(
                    "rowId",
                    "messageId",
                    "ordinal",
                    "sourceSessionId",
                    "sourceSessionTitle",
                    "selectionKind",
                    "sourceMessageIdsJson",
                    "contentRef",
                    "contentSha256",
                    "createdAtEpoch",
                ),
            "document_snapshots" to
                listOf(
                    "id",
                    "sessionId",
                    "sourcePath",
                    "format",
                    "contentRef",
                ),
            "tool_calls" to
                listOf(
                    "id",
                    "turnId",
                    "callId",
                    "name",
                    "version",
                    "argsJson",
                    "argsHash",
                    "state",
                    "modelIntent",
                    "modelCallId",
                    "callIndex",
                    "ordinal",
                    "createdAt",
                    "executionStarted",
                    "correctableRejection",
                ),
            "script_call_parents" to listOf("turnId", "childCallId", "parentToolCallId"),
            "tool_results" to
                listOf(
                    "id",
                    "toolCallId",
                    "status",
                    "summary",
                    "contentRef",
                    "verified",
                ),
            "executions" to
                listOf(
                    "id",
                    "toolCallId",
                    "runtime",
                    "limitsJson",
                    "exitCode",
                    "signal",
                ),
            "plans" to
                listOf(
                    "id",
                    "objective",
                    "version",
                    "hash",
                    "state",
                    "evidenceRef",
                    "approvedSnapshot",
                ),
            "goals" to
                listOf(
                    "id",
                    "objective",
                    "criteria",
                    "budgets",
                    "state",
                    "planId",
                    "planHash",
                    "nextCheckpoint",
                    "correlationId",
                    "runCount",
                    "modelCalls",
                    "toolCalls",
                    "totalTokens",
                    "runTimeMillis",
                    "currentWakeMillis",
                    "lastWakeReason",
                    "error",
                    "finishReason",
                ),
            "goal_runs" to
                listOf(
                    "id",
                    "goalId",
                    "wakeReason",
                    "outcome",
                    "startedAt",
                    "endedAt",
                    "wakeDurationMillis",
                    "modelCalls",
                    "toolCalls",
                    "tokens",
                ),
            "goal_turn_bindings" to
                listOf(
                    "turnId",
                    "runId",
                ),
            "goal_controls" to
                listOf(
                    "goalId",
                    "sessionId",
                    "revision",
                    "pendingTurnId",
                    "pendingJson",
                ),
            "connector_installations" to
                listOf(
                    "id",
                    "identity",
                    "revision",
                    "manifest",
                    "defaultSelected",
                ),
            "session_connectors" to
                listOf(
                    "sessionId",
                    "connectorId",
                    "selectionId",
                ),
            "connector_endpoints" to
                listOf(
                    "id",
                ),
            "mcp_servers" to
                listOf(
                    "id",
                    "transport",
                    "endpointRef",
                    "commandRef",
                    "authAlias",
                    "enabled",
                    "trustState",
                ),
            "skills" to
                listOf(
                    "id",
                    "name",
                    "source",
                    "version",
                    "rootRef",
                    "contentHash",
                    "enabled",
                ),
            "skill_snapshots" to
                listOf(
                    "runId",
                    "skillId",
                    "contentHash",
                    "catalogEntry",
                ),
            "a2a_agents" to
                listOf(
                    "id",
                    "endpointRef",
                    "authAlias",
                    "enabled",
                    "cardHash",
                ),
            "session_experts" to
                listOf(
                    "sessionId",
                    "profileId",
                    "displayName",
                    "instruction",
                    "recommendedSkillIdsJson",
                    "recommendedConnectorIdsJson",
                    "recommendedMode",
                    "revision",
                    "createdAtEpoch",
                    "updatedAtEpoch",
                ),
            "experts" to
                listOf(
                    "id",
                    "displayName",
                    "instruction",
                ),
            "session_run_controls" to
                listOf(
                    "sessionId",
                    "mode",
                    "chatToolsEnabled",
                    "turnOutputBudgetJson",
                    "reasoning",
                    "goalContinuationBudgetJson",
                    "configVersion",
                    "revision",
                    "createdAtEpoch",
                    "updatedAtEpoch",
                    "immediateMessages",
                ),
            "session_inputs" to
                listOf(
                    "inputId",
                    "schemaVersion",
                    "sessionId",
                    "sequence",
                    "delivery",
                    "expectedTurnId",
                    "revision",
                    "textRef",
                    "textBytes",
                    "referenceSourceSessionId",
                    "referenceSourceSessionTitle",
                    "referenceSelectionKind",
                    "referenceSourceMessageIdsJson",
                    "referenceContentRef",
                    "referenceContentBytes",
                    "referenceContentSha256",
                    "providerId",
                    "modelId",
                    "mode",
                    "configurationFingerprint",
                    "state",
                    "consumedTurnId",
                    "messageId",
                    "requestModelCallId",
                    "blockedReason",
                    "createdAt",
                    "updatedAt",
                    "skillActivationsJson",
                    "skillActivationsRevoked",
                    "knowledgeReferencesJson",
                    "inputOrigin",
                    "delegationSourceSessionId",
                    "delegationSourceTurnId",
                    "delegationSourceCallId",
                    "delegationRequestKey",
                    "delegationGrantRevision",
                    "recoveryClaimRevision",
                    "recoveryResumedAt",
                ),
            "session_input_attachments" to
                listOf(
                    "inputId",
                    "ordinal",
                    "artifactId",
                    "boundSha256",
                ),
        )
    val integers =
        mapOf(
            "tool_call_reviews" to setOf("reviewedAt"),
            "turn_review_receipts" to emptySet(),
            "projects" to setOf("revision", "createdAt", "updatedAt", "archivedAt"),
            "workspaces" to setOf("createdAt"),
            "provider_configs" to setOf(),
            "sessions" to setOf("createdAt", "archivedAt", "lastActivityAt"),
            "project_sessions" to setOf(),
            "session_workspaces" to setOf("revision", "recoveredAt"),
            "turns" to
                setOf(
                    "stepCount",
                    "startedAt",
                    "endedAt",
                    "resultCollectedAt",
                    "pauseRequestedAt",
                    "loopResetOrdinal",
                    "recoveryClaimedAt",
                    "humanHandoffAt",
                ),
            "model_calls" to setOf("ordinal", "createdAt", "settledAt", "summaryRequest"),
            "model_call_workspaces" to setOf("bindingRevision"),
            "messages" to setOf("sequence", "createdAt"),
            "artifacts" to setOf("size"),
            "message_attachments" to setOf("rowId", "ordinal"),
            "message_reference_snapshots" to setOf("rowId", "ordinal", "createdAtEpoch"),
            "document_snapshots" to setOf(),
            "tool_calls" to setOf("callIndex", "ordinal", "createdAt", "executionStarted", "correctableRejection"),
            "script_call_parents" to emptySet(),
            "tool_results" to setOf("verified"),
            "executions" to setOf("exitCode"),
            "plans" to setOf("version"),
            "goals" to
                setOf(
                    "nextCheckpoint",
                    "runCount",
                    "modelCalls",
                    "toolCalls",
                    "totalTokens",
                    "runTimeMillis",
                    "currentWakeMillis",
                ),
            "goal_runs" to setOf("startedAt", "endedAt", "wakeDurationMillis", "modelCalls", "toolCalls", "tokens"),
            "goal_turn_bindings" to setOf(),
            "goal_controls" to setOf("revision"),
            "connector_installations" to setOf("revision", "defaultSelected"),
            "session_connectors" to setOf(),
            "connector_endpoints" to setOf(),
            "mcp_servers" to setOf("enabled"),
            "skills" to setOf("enabled"),
            "skill_snapshots" to setOf(),
            "a2a_agents" to setOf("enabled"),
            "session_experts" to setOf("revision", "createdAtEpoch", "updatedAtEpoch"),
            "experts" to setOf(),
            "session_run_controls" to
                setOf(
                    "chatToolsEnabled",
                    "configVersion",
                    "revision",
                    "createdAtEpoch",
                    "updatedAtEpoch",
                    "immediateMessages",
                ),
            "session_inputs" to
                setOf(
                    "schemaVersion",
                    "sequence",
                    "revision",
                    "textBytes",
                    "referenceContentBytes",
                    "createdAt",
                    "updatedAt",
                    "skillActivationsRevoked",
                    "delegationGrantRevision",
                    "recoveryClaimRevision",
                    "recoveryResumedAt",
                ),
            "session_input_attachments" to setOf("ordinal"),
        )
}

internal fun validatePortableInputOrigin(row: JsonObject) {
    fun text(key: String) =
        row
            .getValue(key)
            .takeUnless { it == JsonNull }
            ?.jsonPrimitive
            ?.content
    val session = text("delegationSourceSessionId")
    val turn = text("delegationSourceTurnId")
    val call = text("delegationSourceCallId")
    val request = text("delegationRequestKey")
    val revision =
        row
            .getValue("delegationGrantRevision")
            .takeUnless { it == JsonNull }
            ?.jsonPrimitive
            ?.long
    when (SessionInputOrigin.valueOf(row.getValue("inputOrigin").jsonPrimitive.content)) {
        SessionInputOrigin.USER -> {
            require(session == null && turn == null && call == null && request == null && revision == null)
        }

        SessionInputOrigin.MODEL_DELEGATION -> {
            ModelDelegationOrigin(
                requireNotNull(session),
                requireNotNull(turn),
                requireNotNull(call),
                requireNotNull(request),
                requireNotNull(revision),
            )
        }
    }
}
