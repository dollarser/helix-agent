package com.hilex.core.model

/** Host-only budget inputs; protocol encoders send the selected message text, not these fields. */
data class ToolTextDelivery(
    val canonicalText: String,
    val previewText: String,
    val readReference: String?,
    val nextOffset: Int,
    val inlineLimited: Boolean,
    val observation: SnapshotObservation? = null,
)

data class SnapshotObservation(
    val fingerprint: String,
    val observedAtMillis: Long,
    val repeatedText: String,
)

enum class ToolTextPreview { INLINE_LIMIT, REQUEST_BUDGET, READER_UNAVAILABLE, REPEATED_SNAPSHOT }

enum class ToolMediaOmission {
    AUDIO_NOT_SUPPORTED,
    BLOB_NOT_INLINE,
    MIME_MISMATCH,
    ARTIFACT_UNAVAILABLE,
    IMAGE_UNAVAILABLE,
}
