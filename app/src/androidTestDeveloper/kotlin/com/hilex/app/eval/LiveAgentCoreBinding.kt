package com.hilex.app.eval
import android.os.Bundle
import androidx.test.platform.app.InstrumentationRegistry
import com.helix.core.agent.MAX_MODEL_TEXT_CHARS
import com.helix.feature.conversation.R
import com.helix.feature.conversation.application.ChatService
import com.helix.feature.conversation.input.ChatSubmission
import com.helix.feature.conversation.input.ChatSubmissionOutcome
import com.hilex.app.HelixApplication
import com.hilex.app.language.AppLanguageStore
import com.hilex.app.provider.BuiltInModel
import com.hilex.app.sendTestMessage

internal fun accountCoreEnabled(): Boolean =
    InstrumentationRegistry.getArguments().getString("helix.liveAgentCore") == "true"

internal suspend fun accountCoreProvider(
    app: HelixApplication,
    model: String,
): String? {
    if (!accountCoreEnabled()) return null
    app.account.restore()
    check(app.account.signedIn.value)
    val provider =
        app
            .awaitAppContainer()
            .storage.providerConfigs
            .resolve(BuiltInModel.PROVIDER_ID)
    check(provider.model == model)
    app.awaitAppContainer().providerService.refreshModelCatalog(provider.id)
    return provider.id
}

internal suspend fun ChatService.sendFixedEvalInput(
    session: String,
    text: String,
) {
    if (!accountCoreEnabled()) {
        sendTestMessage(session, text)
        return
    }

    awaitFixedSession(session)
    val input =
        ChatSubmission(
            session,
            0,
            java.util.UUID
                .randomUUID()
                .toString(),
            text,
        )
    val first = sendSubmission(input).await().outcome
    recordAdmission("send", first.category())
    val actual =
        if (first is ChatSubmissionOutcome.PendingConfirmation) {
            val pending = screen.value.pendingDisclosure
            val scope =
                when {
                    pending == null -> "MISSING"
                    pending.providerId != BuiltInModel.PROVIDER_ID -> "PROVIDER_MISMATCH"
                    pending.attachments.isNotEmpty() -> "ATTACHMENTS_PRESENT"
                    pending.hasHighSensitive -> "SENSITIVE"
                    else -> "EXPECTED"
                }
            recordAdmission("disclosure", scope)
            check(scope == "EXPECTED") { "Unexpected disclosure scope" }
            confirmSubmission(input).await().outcome.also { recordAdmission("confirm", it.category()) }
        } else {
            first
        }
    check(actual is ChatSubmissionOutcome.Accepted) { "Fixed evaluation requires an accepted turn" }
}

private fun recordAdmission(
    stage: String,
    category: String,
) {
    InstrumentationRegistry.getInstrumentation().sendStatus(
        2,
        Bundle().apply {
            putString("liveCoreAdmission", "$stage/$category")
        },
    )
}

private suspend fun ChatService.awaitFixedSession(session: String) {
    fun ready() =
        screen.value.let {
            it.openSessionId == session && !it.preparingDraft && it.modelBindingIssue == null &&
                it.selectedModel?.providerId == BuiltInModel.PROVIDER_ID
        }
    val readyInTime =
        kotlinx.coroutines.withTimeoutOrNull(15_000) {
            while (!ready()) kotlinx.coroutines.delay(25)
            true
        } == true
    if (!readyInTime) {
        val state = screen.value
        if (state.openSessionId != session) recordAdmission("preflight", "SESSION_CHANGED")
        if (state.preparingDraft) recordAdmission("preflight", "PREPARING_DRAFT")
        if (state.modelBindingIssue != null) recordAdmission("preflight", "BINDING_ISSUE")
        if (state.selectedModel?.providerId !=
            BuiltInModel.PROVIDER_ID
        ) {
            recordAdmission("preflight", "MODEL_SELECTION_MISMATCH")
        }
        recordAdmission("preflight", "TIMEOUT")
        error("Fixed evaluation projection timed out")
    }
    if (screen.value.pendingAttachments.isNotEmpty()) {
        recordAdmission("preflight", "ATTACHMENTS_PRESENT")
        error("Unexpected attachments")
    }
}

private fun ChatSubmissionOutcome.category(): String =
    when (this) {
        is ChatSubmissionOutcome.Accepted -> "ACCEPTED"
        is ChatSubmissionOutcome.Enqueued -> "ENQUEUED"
        ChatSubmissionOutcome.PendingConfirmation -> "PENDING_CONFIRMATION"
        is ChatSubmissionOutcome.Rejected -> "REJECTED_" + rejectionCategory(reason)
    }

private val knownCodes =
    setOf(
        "ADMISSION_FAILED",
        "ATTACHMENTS_CHANGED",
        "ATTACHMENT_PREPARATION_FAILED",
        "ATTACHMENT_VERIFICATION_FAILED",
        "CONFIRMATION_CHANGED",
        "CONFIRMATION_PENDING",
        "HANDOFF_CHANGED",
        "INPUT_ATTACHMENT_CHANGED",
        "INPUT_CHANGED",
        "INPUT_CONFIGURATION_CHANGED",
        "INPUT_ID_CONFLICT",
        "INPUT_NOT_FOUND",
        "INPUT_QUEUE_BYTES",
        "INPUT_QUEUE_FULL",
        "INPUT_REVALIDATION_FAILED",
        "INPUT_SESSION_MISSING",
        "INPUT_SESSION_UNAVAILABLE",
        "INPUT_TARGET_UNAVAILABLE",
        "INVALID_INPUT",
        "NO_MODEL_SELECTED",
        "NO_PROVIDER",
        "PREPARING_DRAFT",
        "REQUEST_ID_ALREADY_USED",
        "REVISION_SESSION_BUSY",
        "REVISION_TARGET_CHANGED",
        "SESSION_CHANGED",
        "SESSION_DELEGATION_CYCLE",
        "SESSION_DELEGATION_UNAVAILABLE",
        "SKILL_ACTIVATION_REQUIRES_NEW_INPUT",
        "SKILL_ACTIVATION_UNAVAILABLE",
        "STEER_TARGET_NOT_LIVE",
        "TURN_CANCELLING",
        "TURN_NOT_ACCEPTED",
        "USER_CANCELLED",
        "USER_COMPLETED_NO_EXECUTION",
    )

private fun rejectionCategory(reason: String): String {
    if (reason in knownCodes) return reason
    return localizedRejectionCategory(reason)
}

private fun localizedRejectionCategory(reason: String): String {
    val base = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
    val localized = AppLanguageStore.wrapForLocale(base, AppLanguageStore.localeListFor(AppLanguageStore.stored(base)))
    if (reason ==
        localized.getString(R.string.chat_blocked_message_invalid, MAX_MODEL_TEXT_CHARS)
    ) {
        return "MESSAGE_INVALID"
    }
    val labels =
        listOf(
            R.string.builtin_model_tasks_missing to "BUILTIN_MODEL_TASKS_MISSING",
            R.string.chat_blocked_attachments_changed to "CHAT_BLOCKED_ATTACHMENTS_CHANGED",
            R.string.chat_blocked_egress_target_changed to "CHAT_BLOCKED_EGRESS_TARGET_CHANGED",
            R.string.chat_blocked_egress_unconfirmed to "CHAT_BLOCKED_EGRESS_UNCONFIRMED",
            R.string.chat_blocked_no_provider_bound to "CHAT_BLOCKED_NO_PROVIDER_BOUND",
            R.string.chat_blocked_provider_untested to "CHAT_BLOCKED_PROVIDER_UNTESTED",
            R.string.chat_blocked_reference_unavailable to "CHAT_BLOCKED_REFERENCE_UNAVAILABLE",
            R.string.chat_blocked_vision_unconfirmed to "CHAT_BLOCKED_VISION_UNCONFIRMED",
            R.string.chat_directory_failed to "CHAT_DIRECTORY_FAILED",
            R.string.chat_model_authentication to "CHAT_MODEL_AUTHENTICATION",
            R.string.chat_model_missing to "CHAT_MODEL_MISSING",
            R.string.chat_model_network to "CHAT_MODEL_NETWORK",
            R.string.chat_model_source_changed to "CHAT_MODEL_SOURCE_CHANGED",
            R.string.chat_model_source_deleted to "CHAT_MODEL_SOURCE_DELETED",
            R.string.chat_model_test_failed to "CHAT_MODEL_TEST_FAILED",
            R.string.chat_model_unavailable to "CHAT_MODEL_UNAVAILABLE",
            R.string.egress_credential_rejected to "EGRESS_CREDENTIAL_REJECTED",
            R.string.knowledge_reference_changed to "KNOWLEDGE_REFERENCE_CHANGED",
            R.string.model_error_generic to "MODEL_ERROR_GENERIC",
            R.string.provider_model_not_chat to "PROVIDER_MODEL_NOT_CHAT",
        )
    return labels.firstOrNull { (id, _) -> localized.getString(id) == reason }?.second ?: "UNCLASSIFIED_LOCAL_REASON"
}
