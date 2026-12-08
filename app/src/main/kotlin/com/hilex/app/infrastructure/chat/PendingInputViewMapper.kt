package com.hilex.app.infrastructure.chat

import com.hilex.core.storage.repository.SessionInputRecord
import com.hilex.core.storage.repository.SessionInputState
import com.hilex.feature.conversation.input.PendingInputView

/** Durable delivery state stays here; the composer receives only undelivered presentation facts. */
internal fun SessionInputRecord.toPendingInputView(): PendingInputView? =
    when (state) {
        SessionInputState.PENDING, SessionInputState.NEEDS_ATTENTION -> {
            PendingInputView(
                inputId = inputId,
                revision = revision,
                delivery = delivery,
                needsAttention = state == SessionInputState.NEEDS_ATTENTION,
                blockedReason = blockedReason,
                knowledgeReferences = knowledgeReferences,
                delegationSourceSessionId = delegation?.sourceSessionId,
            )
        }

        SessionInputState.APPENDED, SessionInputState.WITHDRAWN, SessionInputState.FAILED -> {
            null
        }
    }
