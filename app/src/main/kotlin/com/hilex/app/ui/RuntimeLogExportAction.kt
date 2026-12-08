package com.hilex.app.ui

import android.content.ActivityNotFoundException
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.hilex.app.R
import com.hilex.app.diagnostics.DiagnosticFilter
import com.hilex.app.export.RuntimeLogExportService
import com.hilex.app.export.exportScope
import com.hilex.app.export.restoreExportScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Place next to the filter it exports (not inside a dismissed popup). No document action on composition. */
@Composable
@Suppress("FunctionName", "LongMethod", "TooGenericExceptionCaught")
internal fun RuntimeLogExportAction(
    filter: DiagnosticFilter,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val service = remember(context) { RuntimeLogExportService(context) }
    val scope = rememberCoroutineScope()
    var pending by rememberSaveable { mutableStateOf<String?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    var notice by rememberSaveable { mutableStateOf<String?>(null) }
    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/x-ndjson")) { uri ->
            val snapshot = pending
            pending = null
            if (uri != null && snapshot != null) {
                // Saved if the Activity is lost mid-write; never replay an interrupted export.
                notice = resources.getString(R.string.runtime_export_interrupted)
                val delivery =
                    scope.launch(start = CoroutineStart.UNDISPATCHED) {
                        try {
                            val coverage = service.export(restoreExportScope(snapshot), uri)
                            val result =
                                resources.getString(
                                    R.string.runtime_export_result,
                                    coverage.events,
                                    coverage.unreadableRanges,
                                )
                            notice = if (coverage.unreadableRanges > 0) result else null
                            if (notice == null) Toast.makeText(context, result, Toast.LENGTH_LONG).show()
                        } catch (cancel: CancellationException) {
                            notice = resources.getString(R.string.runtime_export_cancelled)
                            throw cancel
                        } catch (_: Exception) {
                            notice = resources.getString(R.string.runtime_export_failed)
                        } finally {
                            job = null
                        }
                    }
                job = delivery.takeIf { it.isActive }
            } else if (uri != null) {
                // Do not silently use the current filter for a picker result with no matching request.
                notice = resources.getString(R.string.runtime_export_interrupted)
            }
        }
    Column(modifier) {
        if (job != null) {
            TextButton({ job?.cancel() }, Modifier.testTag("runtime-export-cancel")) {
                Text(stringResource(R.string.runtime_export_cancel))
            }
        } else {
            TextButton(
                onClick = {
                    pending = filter.exportScope().toString()
                    notice = null
                    try {
                        picker.launch("hilex-runtime-events.jsonl")
                    } catch (_: ActivityNotFoundException) {
                        pending = null
                        notice = resources.getString(R.string.runtime_export_picker_unavailable)
                    }
                },
                enabled = pending == null,
                modifier = Modifier.testTag("runtime-export"),
            ) { Text(stringResource(R.string.runtime_export_action)) }
            notice?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
        }
    }
}
