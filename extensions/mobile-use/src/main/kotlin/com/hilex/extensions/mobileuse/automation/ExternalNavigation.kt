package com.hilex.extensions.mobileuse.automation

import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import java.net.URI

/** Only the built-in Settings and HTTP(S) intents cross the background launch boundary. */
data class ExternalNavigation(
    val action: String,
    val data: String,
    val handler: ComponentName,
    val displayIdentity: String?,
) {
    init {
        require(AndroidPackageName.isValid(handler.packageName) && handler.className.length in 1..512)
        require(displayIdentity == null || displayIdentity.length in 1..64)
        when (action) {
            Intent.ACTION_VIEW -> {
                val uri = URI(data)
                require(
                    data.length <= 2048 && uri.scheme?.lowercase() in setOf("http", "https") &&
                        !uri.host.isNullOrBlank(),
                )
            }

            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Settings.ACTION_APPLICATION_DETAILS_SETTINGS -> {
                require(data.startsWith("package:") && AndroidPackageName.isValid(data.removePrefix("package:")))
            }

            else -> {
                throw IllegalArgumentException("Unsupported navigation")
            }
        }
    }

    fun intent(): Intent =
        Intent(action, Uri.parse(data)).apply {
            if (action == Intent.ACTION_VIEW) addCategory(Intent.CATEGORY_BROWSABLE)
        }
}

data class ExternalNavigationReceipt(
    val requestedDisplayId: Int,
    val observedDisplayId: Int?,
)
