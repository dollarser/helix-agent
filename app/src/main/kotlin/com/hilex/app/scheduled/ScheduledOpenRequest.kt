package com.hilex.app.scheduled

import java.net.URI
import java.util.UUID

/** Untrusted navigation only. Neither this URI nor its request ID authorizes execution. */
internal data class ScheduledOpenRequest(
    val ruleId: String,
    val requestId: String,
    val result: Boolean = false,
) {
    companion object {
        fun parse(raw: String): ScheduledOpenRequest? =
            runCatching {
                require(raw.length <= 256)
                val uri = URI(raw)
                require(uri.scheme == "helix" && uri.rawAuthority == "automation")
                require(uri.rawFragment == null && uri.rawPath == uri.path)
                val rule = requireNotNull(uri.path.removePrefix("/").takeIf { "/$it" == uri.path })
                require(UUID.fromString(rule).toString() == rule)
                val query = requireNotNull(uri.rawQuery)
                val key = query.substringBefore('=')
                require(key == "requestId" || key == "attemptId")
                val request = query.substringAfter('=')
                require(UUID.fromString(request).toString() == request)
                ScheduledOpenRequest(rule, request, result = key == "attemptId")
            }.getOrNull()
    }
}
