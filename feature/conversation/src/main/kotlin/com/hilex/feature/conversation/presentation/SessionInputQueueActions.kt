package com.hilex.feature.conversation.presentation

import com.hilex.feature.conversation.input.PendingInputView

data class SessionInputQueueActions(
    val edit: (PendingInputView) -> Unit,
    val delete: (PendingInputView) -> Unit,
    val send: (PendingInputView, String?) -> Unit,
)
