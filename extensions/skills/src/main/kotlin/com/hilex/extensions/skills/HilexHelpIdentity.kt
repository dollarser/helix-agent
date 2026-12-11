package com.hilex.extensions.skills

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Facts supplied by the installed host; absent facts must never be guessed by bundled help. */
data class HilexHelpIdentity(
    val versionName: String? = null,
    val versionCode: Long? = null,
    val distribution: String? = null,
    val applicationId: String? = null,
    val debuggable: Boolean? = null,
) {
    internal fun bind(
        manifest: JsonObject,
        revision: String,
    ): String =
        buildJsonObject {
            manifest.forEach { (key, value) -> put(key, value) }
            put("revision", revision)
            put("appVersion", versionName)
            put("appVersionCode", versionCode)
            put("distribution", distribution)
            put("applicationId", applicationId)
            put("debuggable", debuggable)
        }.toString()
}
