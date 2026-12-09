package com.hilex.feature.conversation.presentation

import android.content.Context
import androidx.annotation.StringRes
import com.hilex.feature.conversation.R
import com.hilex.feature.conversation.R as ConversationR

/** Maps internal submission rejection reasons to localized strings while preserving gate messages. */
object ChatSubmissionErrorMapper {
    private val REASONS =
        mapOf(
            "ADMISSION_FAILED" to R.string.chat_submission_rejected_admission_failed,
            "SESSION_CHANGED" to R.string.chat_submission_rejected_session_changed,
            "CONFIRMATION_PENDING" to R.string.chat_submission_rejected_confirmation_pending,
            "INVALID_INPUT" to R.string.chat_submission_rejected_invalid_input,
            "PREPARING_DRAFT" to R.string.chat_submission_rejected_preparing_draft,
            "ATTACHMENTS_CHANGED" to R.string.chat_blocked_attachments_changed,
            "ATTACHMENT_PREPARATION_FAILED" to R.string.chat_submission_rejected_attachment_prep_failed,
            "REQUEST_ID_ALREADY_USED" to R.string.chat_submission_rejected_request_id_reused,
            "CONFIRMATION_CHANGED" to R.string.chat_submission_rejected_confirmation_changed,
            "NO_PROVIDER" to R.string.chat_blocked_no_provider_bound,
            "NO_MODEL_SELECTED" to ConversationR.string.chat_model_required_before_send,
            "ATTACHMENT_VERIFICATION_FAILED" to R.string.chat_blocked_snapshot_verify_failed,
            "TURN_NOT_ACCEPTED" to R.string.chat_submission_rejected_turn_not_accepted,
            "INPUT_NOT_FOUND" to R.string.session_input_rejected_not_found,
            "INPUT_REVALIDATION_FAILED" to R.string.session_input_rejected_revalidation,
            "REFERENCE_TOOLS_REQUIRED" to R.string.reference_tools_required,
            "KNOWLEDGE_REFERENCE_CHANGED" to R.string.knowledge_reference_changed,
            "REFERENCE_RESELECT_REQUIRED" to R.string.chat_blocked_reference_unavailable,
            "INPUT_CHANGED" to R.string.session_input_rejected_changed,
            "INPUT_QUEUE_FULL" to R.string.session_input_rejected_queue_full,
            "INPUT_QUEUE_BYTES" to R.string.session_input_rejected_queue_bytes,
            "INPUT_CONFIGURATION_CHANGED" to R.string.session_input_rejected_configuration,
            "INPUT_DELIVERY_FAILED" to R.string.session_input_rejected_delivery,
            "INPUT_ATTACHMENT_CHANGED" to R.string.session_input_rejected_attachment,
            "INPUT_ATTACHMENT_UNSUPPORTED" to R.string.session_input_rejected_attachment,
            "INPUT_ATTACHMENT_UNAVAILABLE" to R.string.session_input_rejected_attachment,
            "INPUT_CREDENTIAL_DETECTED" to R.string.egress_credential_rejected,
            com.hilex.core.model.input.InputSkillActivations.NAME_CONFLICT to R.string.composer_skill_name_conflict,
            "SKILL_ACTIVATION_UNAVAILABLE" to R.string.composer_skill_unavailable,
            "TURN_NEEDS_REVIEW" to R.string.tasks_state_needs_review,
            "SESSION_DELEGATION_REVOKED" to R.string.session_input_delegation_revoked,
            "REFERENCE_SOURCE_UNAVAILABLE" to R.string.chat_blocked_reference_unavailable,
            "REFERENCE_SOURCE_CHANGED" to R.string.chat_blocked_reference_unavailable,
            "REFERENCE_IDENTITY_CHANGED" to R.string.chat_blocked_reference_unavailable,
            "SESSION_NEEDS_ATTENTION" to R.string.session_input_needs_attention,
            "STEER_TARGET_FINISHED" to R.string.session_input_rejected_target_stale,
            "STEER_TARGET_NOT_LIVE" to R.string.session_input_rejected_target_stale,
            "TURN_CANCELLING" to R.string.chat_submission_rejected_turn_not_accepted,
            "TURN_NOT_COMPLETED" to R.string.chat_submission_rejected_turn_not_accepted,
            "USER_STOP" to R.string.chat_submission_rejected_turn_not_accepted,
        )

    @StringRes
    fun stringResFor(reason: String): Int? = REASONS[reason]

    fun mapReason(
        reason: String,
        context: Context,
    ): String? {
        if (reason == "USER_CANCELLED") return null
        val resId = stringResFor(reason)
        return if (resId != null) {
            context.getString(resId)
        } else if (reason.startsWith("INPUT_")) {
            context.getString(R.string.session_input_rejected_generic)
        } else {
            reason
        }
    }

    fun mapReason(
        reason: String,
        resolver: (Int) -> String,
    ): String? {
        if (reason == "USER_CANCELLED") return null
        val resId = stringResFor(reason)
        return if (resId != null) {
            resolver(resId)
        } else if (reason.startsWith("INPUT_")) {
            resolver(R.string.session_input_rejected_generic)
        } else {
            reason
        }
    }
}
