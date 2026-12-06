package com.hilex.feature.conversation.presentation

import com.hilex.feature.conversation.R

data class ComposerAvailability(
    val input: Boolean = true,
    val delivery: Boolean = true,
    val attachments: Boolean = true,
    val localCommands: Boolean = true,
    val modelSelected: Boolean = true,
    val deliveryReason: Int? = null,
    val submitting: Boolean = false,
) {
    fun canAttach(): Boolean = input && attachments

    fun unavailableReason(
        localOnly: Boolean,
        commandPending: Boolean,
        permissionPending: Boolean,
    ): Int? =
        when {
            commandPending -> R.string.composer_mode_switching
            permissionPending -> R.string.composer_permission_saving
            submitting && deliveryReason == null -> null
            !canAttempt(localOnly) -> deliveryReason ?: R.string.composer_temporarily_unavailable
            else -> null
        }

    /** Clicking can explain a missing model; all actual deliveries still require a selection. */
    fun canAttempt(localOnly: Boolean): Boolean = !submitting && (if (localOnly) localCommands else delivery)

    fun canDeliver(localOnly: Boolean): Boolean = canAttempt(localOnly) && (localOnly || modelSelected)
}
