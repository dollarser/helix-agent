package com.helix.app.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.helix.app.R
import com.helix.app.update.AppRelease
import com.helix.app.update.UpdateCheckException
import kotlinx.coroutines.launch

@Composable
@Suppress("FunctionName")
internal fun AboutHelixSection() {
    val context = LocalContext.current
    AboutHelixContent(LocalLatestRelease.current) { openProjectLink(context, it) }
}

@Composable
@Suppress("FunctionName")
internal fun AboutHelixContent(
    latestRelease: suspend () -> AppRelease?,
    onOpen: (String) -> Boolean,
) {
    val scope = rememberCoroutineScope()
    var loading by remember { mutableStateOf(false) }
    var error by remember { androidx.compose.runtime.mutableIntStateOf(0) }

    fun open(url: String) {
        error = if (onOpen(url)) 0 else R.string.about_link_failed
    }

    SettingsGroup {
        Column(Modifier.fillMaxWidth().testTag("settings-about"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.about_helix_title), style = MaterialTheme.typography.titleMedium)
            AboutLinkButton(AboutHelixLink.PROJECT, ::open)
            TextButton(
                onClick = {
                    loading = true
                    error = 0
                    scope.launch {
                        try {
                            val release = latestRelease()
                            if (release == null) error = R.string.update_no_compatible else open(release.apkUrl)
                        } catch (failure: UpdateCheckException) {
                            error = updateFailureMessage(failure.reason)
                        } finally {
                            loading = false
                        }
                    }
                },
                enabled = !loading,
                modifier = Modifier.testTag("about-download"),
            ) { Text(stringResource(if (loading) R.string.update_checking else R.string.about_download)) }
            AppUpdateEntry()
            AboutLinkButton(AboutHelixLink.FEEDBACK, ::open)
            if (error != 0) {
                Text(
                    stringResource(error),
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("about-link-error"),
                )
            }
        }
    }
}

@Composable
@Suppress("FunctionName")
private fun AboutLinkButton(
    link: AboutHelixLink,
    open: (String) -> Unit,
) {
    TextButton({ open(link.url) }, Modifier.testTag(link.tag)) { Text(stringResource(link.label)) }
}

internal enum class AboutHelixLink(
    val label: Int,
    val url: String,
    val tag: String,
) {
    PROJECT(R.string.about_helix_project, "https://github.com/dollarser/helix-agent", "about-project"),
    FEEDBACK(R.string.about_helix_feedback, "https://github.com/dollarser/helix-agent/issues", "about-feedback"),
}

private fun openProjectLink(
    context: Context,
    url: String,
): Boolean =
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri()))
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }
