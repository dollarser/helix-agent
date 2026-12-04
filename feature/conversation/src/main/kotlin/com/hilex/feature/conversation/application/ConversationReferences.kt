package com.hilex.feature.conversation.application

import com.hilex.core.model.input.ConversationReferenceKind
import com.hilex.core.model.input.ConversationReferenceSnapshotInput

/** Captured conversation authority is a fixed source revision, never the latest available history. */
interface ConversationReferences {
    fun prepare(
        targetSessionId: String,
        sourceSessionId: String,
        kind: ConversationReferenceKind,
    ): ConversationReferenceSnapshotInput

    fun matches(reference: ConversationReferenceSnapshotInput): Boolean
}
