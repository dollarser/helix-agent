package com.hilex.app.vision

import com.hilex.core.model.ImageReference
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.policy.SessionPermissionConfig
import com.hilex.core.storage.HelixStorage
import com.hilex.core.storage.entity.ApprovalEntity
import com.hilex.core.storage.entity.ToolCallEntity
import com.hilex.provider.api.ProviderConfig

internal fun HelixStorage.allowsApprovedSnapshot(
    config: SessionPermissionConfig,
    call: ToolCallEntity,
    image: ImageReference,
    recipient: ProviderConfig,
): Boolean {
    val model = image.binding?.modelId
    val trusted = config == SessionPermissionConfig.of(SessionPermissionMode.WORKSPACE_TRUSTED)
    if (model == null || call.name != "view_image" || !trusted) return false
    val target = ToolVisionConsent.recipientHash(model, recipient)
    return approvedImageSnapshot(approvals.byToolCall(call.id), call, image, target.hex, System.currentTimeMillis())
}

internal fun approvedImageSnapshot(
    approval: ApprovalEntity?,
    call: ToolCallEntity,
    image: ImageReference,
    recipientHash: String,
    now: Long,
): Boolean {
    val artifactHash = image.binding?.sha256
    if (approval == null || artifactHash == null) return false
    val decided = approval.decidedAt
    val consumed = approval.consumedAt
    val spent = decided != null && consumed != null && consumed in decided..now
    val approved = spent && approval.decision == "APPROVED" && now < approval.expiresAt
    val sameCall =
        call.name == "view_image" && approval.toolCallId == call.id && approval.imageArgsHash == call.argsHash
    val sameSnapshot =
        approval.imageSourceHash?.matches(SOURCE_HASH) == true &&
            approval.imageArtifactId == image.ref.value && approval.imageArtifactHash == artifactHash
    return approved && sameCall && sameSnapshot &&
        approval.imageRecipientHash == recipientHash
}

private val SOURCE_HASH = Regex("[a-f0-9]{64}")
