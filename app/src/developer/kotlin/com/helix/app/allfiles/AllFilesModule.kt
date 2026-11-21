package com.helix.app.allfiles

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.helix.app.R
import com.helix.core.policy.GrantState
import com.helix.feature.files.allfiles.AllFilesRootCatalog
import com.helix.feature.files.allfiles.AllFilesSystemProbe
import com.helix.ui.shared.indicatedVerticalScroll
import java.nio.file.Path

/** Developer shared-storage scopes are available while Android grants all-files access. */
internal object AllFilesModule {
    const val AVAILABLE: Boolean = true

    /**
     * The live `Environment.isExternalStorageManager()` probe (doc 02 section 9.1: re-read on
     * every call, never cached). Guarded to API 30+ — the method is absent on API 29.
     */
    private val probe =
        AllFilesSystemProbe {
            if (Build.VERSION.SDK_INT < 30) {
                false
            } else {
                Environment.isExternalStorageManager()
            }
        }

    private var appContext: Context? = null

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    @Suppress("DEPRECATION")
    fun resolveScopeRoot(scopeId: String): Path? =
        probe.availableRoots().firstOrNull { AllFilesRootCatalog.scopeId(it.key) == scopeId }?.let {
            Environment.getExternalStoragePublicDirectory(it.directoryType).toPath()
        }

    fun allFilesSources(): List<AllFilesSource> =
        probe.availableRoots().map { root ->
            AllFilesSource(AllFilesRootCatalog.scopeId(root.key), appContext?.getString(root.labelRes) ?: root.key)
        }

    /**
     * The live `MANAGE_EXTERNAL_STORAGE` state, read from the SAME probe the scope resolver uses —
     * a plain system query, safe on the UI thread. This deliberately does NOT go through the
     * capability center: `CapabilityCenter.check` writes an execution-time `capability_grants`
     * audit row via a blocking Room insert (doc 9 section 1), which must never run on the main
     * thread and must not fire merely because the user opened this screen.
     */
    private fun allFilesState(): GrantState =
        when {
            Build.VERSION.SDK_INT < 30 -> GrantState.UNAVAILABLE
            probe.isExternalStorageManager() -> GrantState.GRANTED
            else -> GrantState.DENIED
        }

    @Composable
    @SuppressLint("ComposableNaming", "UseKtx")
    @Suppress("FunctionName", "LongMethod")
    fun render() {
        val context = LocalContext.current
        var version by remember { mutableIntStateOf(0) }
        LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { version++ }
        val state = remember(version) { allFilesState() }

        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .indicatedVerticalScroll(rememberScrollState())
                    .padding(16.dp)
                    .testTag("screen-permissions-allfiles"),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(stringResource(R.string.allfiles_title), style = MaterialTheme.typography.titleLarge)
            Text(
                stringResource(R.string.allfiles_description),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("allfiles-explanation"),
            )
            Text(
                when (state) {
                    GrantState.GRANTED -> stringResource(R.string.allfiles_state_granted)
                    GrantState.DENIED -> stringResource(R.string.allfiles_state_denied)
                    GrantState.UNAVAILABLE -> stringResource(R.string.allfiles_state_unavailable)
                    GrantState.LOST -> stringResource(R.string.allfiles_state_lost)
                },
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.testTag("allfiles-grant-state"),
            )
            if (state == GrantState.DENIED) {
                OutlinedButton(
                    onClick = {
                        if (Build.VERSION.SDK_INT >= 30) {
                            context.startActivity(
                                Intent(
                                    Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                    Uri.parse("package:${context.packageName}"),
                                ),
                            )
                        }
                    },
                    modifier = Modifier.testTag("allfiles-open-settings"),
                ) {
                    Text(stringResource(R.string.allfiles_open_settings))
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.allfiles_roots_title), style = MaterialTheme.typography.titleMedium)
                AllFilesRootCatalog.ROOTS.forEach { root ->
                    Text(
                        stringResource(root.labelRes),
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.testTag("allfiles-root-${root.key}"),
                    )
                }
            }
        }
    }
}
