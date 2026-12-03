package com.helix.app.update

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

internal const val MODELSCOPE_PROJECT = "https://modelscope.cn/datasets/dollars/Helix"
internal const val UPDATE_MANIFEST_URL = "$MODELSCOPE_PROJECT/resolve/master/releases/update-manifest.json"

internal data class AppRelease(
    val versionName: String,
    val versionCode: Long,
    val packageName: String,
    val abis: List<String>,
    val apkUrl: String,
    val sha256: String,
    val sizeBytes: Long,
) {
    val version: AppVersion = AppVersion.parse(versionName)
}

/** Manifest metadata is untrusted. It can offer only an APK in the owner's ModelScope repository. */
internal object UpdateManifest {
    private val officialPackages =
        mapOf(
            "com.helix.agent" to "com.hilex.agent",
            "com.helix.agent.developer" to "com.hilex.agent.advanced",
        )

    fun parse(text: String): List<AppRelease> {
        val root = Json.parseToJsonElement(text).jsonObject
        require(root.getValue("schemaVersion").jsonPrimitive.long == 1L)
        val rows = root.getValue("releases").jsonArray
        require(rows.size in 1..32)
        return rows
            .map { element ->
                val row = element.jsonObject
                AppRelease(
                    versionName = row.getValue("versionName").jsonPrimitive.content,
                    versionCode = row.getValue("versionCode").jsonPrimitive.long,
                    packageName = row.getValue("packageName").jsonPrimitive.content,
                    abis = row.getValue("abis").jsonArray.map { it.jsonPrimitive.content },
                    apkUrl = row.getValue("apkUrl").jsonPrimitive.content,
                    sha256 = row.getValue("sha256").jsonPrimitive.content,
                    sizeBytes = row.getValue("sizeBytes").jsonPrimitive.long,
                ).also(::validate)
            }.also { releases ->
                val identities =
                    releases.flatMap { release ->
                        release.abis.map { Triple(release.packageName, release.versionName, it) }
                    }
                require(identities.distinct().size == identities.size)
            }
    }

    private fun validate(release: AppRelease) {
        require(release.packageName in officialPackages.values)
        require(release.versionCode > 0)
        require(release.abis.isNotEmpty() && release.abis.distinct().size == release.abis.size)
        require(release.abis.all { it in setOf("arm64-v8a", "x86_64") })
        require(release.sizeBytes in 1..2_000_000_000L)
        require(release.sha256.matches(Regex("[a-f0-9]{64}")))
        require(isDownloadUrl(release.apkUrl, release.versionName))
    }

    fun isDownloadUrl(
        value: String,
        versionName: String,
    ): Boolean {
        val directory = "$MODELSCOPE_PROJECT/resolve/master/releases/v$versionName/"
        return value.startsWith(directory) && value.removePrefix(directory).matches(Regex("[A-Za-z0-9_+.\\-]+\\.apk"))
    }

    fun newestCompatible(
        releases: List<AppRelease>,
        packageName: String,
        supportedAbis: List<String>,
    ): AppRelease? =
        releases
            .filter { it.packageName == officialPackages[packageName] && it.abis.any(supportedAbis::contains) }
            .sortedWith(
                compareByDescending<AppRelease> { it.version }
                    .thenBy { release -> supportedAbis.indexOfFirst { it in release.abis } },
            ).firstOrNull()
}
