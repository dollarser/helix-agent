package com.hilex.core.storage

/** Picker metadata; message bodies remain in ContentStore. */
data class ReferenceSessionSummary(
    @androidx.room.Embedded val session: com.hilex.core.storage.entity.SessionEntity,
    val messageCount: Int,
)
