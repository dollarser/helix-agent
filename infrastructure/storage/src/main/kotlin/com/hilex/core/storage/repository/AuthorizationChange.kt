package com.hilex.core.storage.repository

import kotlinx.serialization.json.JsonObject

/** A user configuration write captured at its revision. Publish only after the owning transaction commits. */
data class AuthorizationChange(
    val event: String,
    val sessionId: String?,
    val changedAt: Long,
    val fields: JsonObject,
)
