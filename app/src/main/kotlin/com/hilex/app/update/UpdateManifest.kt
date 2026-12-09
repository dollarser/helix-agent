package com.hilex.app.update

import com.hilex.app.BuildConfig
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

internal const val PROJECT_WEB_URL = "https://github.com/${BuildConfig.PUBLIC_GITHUB_REPOSITORY}"
internal const val MODELSCOPE_PROJECT = "https://modelscope.cn/datasets/dollars/Helix"
internal const val UPDATE_MANIFEST_URL = "$MODELSCOPE_PROJECT/resolve/master/releases/update-manifest.json"

internal enum class ReleaseChannel(
    val packageName: String,
    val label: String,
) {
    STANDARD("com.hilex.agent", "Standard"),
    ADVANCED("com.hilex.agent.pro", "Pro"),
    ;

    companion object {
        fun forPackage(packageName: String): ReleaseChannel =
            requireNotNull(
                entries.find {
                    it.packageName ==
                        packageName
                },
            )
    }
}

internal data class AppRelease(
    val versionName: String,
    val versionCode: Long,
    val packageName: String,
    val abis: List<String>,
    val apkUrl: String,
    val sha256: String,
    val sizeBytes: Long,
) {
    val channel: ReleaseChannel = ReleaseChannel.forPackage(packageName)
    val version: AppVersion = AppVersion.parse(versionName)
    val releaseNotesUrl: String get() = "$PROJECT_WEB_URL/releases/tag/v$versionName"
}

/** Manifest metadata is untrusted. It can offer only an APK in the owner's ModelScope repository. */
internal object UpdateManifest {
    fun parse(text: String): List<AppRelease> {
        val root = Json.parseToJsonElement(text).jsonObject
        require(root.getValue("schemaVersion").jsonPrimitive.integerValue() == 1L)
        val rows = root.getValue("releases").jsonArray
        require(rows.size in 1..32)
        return rows
            .map { element ->
                val row = element.jsonObject
                AppRelease(
                    versionName = row.getValue("versionName").jsonPrimitive.stringValue(),
                    versionCode = row.getValue("versionCode").jsonPrimitive.integerValue(),
                    packageName = row.getValue("packageName").jsonPrimitive.stringValue(),
                    abis = row.getValue("abis").jsonArray.map { it.jsonPrimitive.stringValue() },
                    apkUrl = row.getValue("apkUrl").jsonPrimitive.stringValue(),
                    sha256 = row.getValue("sha256").jsonPrimitive.stringValue(),
                    sizeBytes = row.getValue("sizeBytes").jsonPrimitive.integerValue(),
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
        require(release.versionCode > 0)
        require(release.abis.isNotEmpty() && release.abis.distinct().size == release.abis.size)
        require(release.abis.all { it in setOf("arm64-v8a", "x86_64") })
        require(release.sizeBytes in 1..2_000_000_000L)
        require(release.sha256.matches(Regex("[a-f0-9]{64}")))
        require(isDownloadUrl(release.apkUrl, release.versionName))
    }

    private fun JsonPrimitive.integerValue(): Long {
        require(!isString)
        return long
    }

    private fun JsonPrimitive.stringValue(): String {
        require(isString)
        return content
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
            .filter { it.packageName == packageName && it.abis.any(supportedAbis::contains) }
            .sortedWith(
                compareByDescending<AppRelease> { it.version }
                    .thenBy { release -> supportedAbis.indexOfFirst { it in release.abis } },
            ).firstOrNull()
}
