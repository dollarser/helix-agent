package com.helix.app.automation

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.helix.app.R
import com.helix.extensions.mobileuse.MobileUseWorkflowEntry
import com.helix.extensions.mobileuse.MobileUseWorkflowManagement
import com.helix.ui.shared.indicatedVerticalScroll
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import com.helix.ui.shared.R as SharedR

@Composable
@Suppress("FunctionName")
internal fun MobileUseWorkflowSettings(context: Context) {
    var opened by rememberSaveable { mutableStateOf(false) }
    OutlinedButton({ opened = true }, Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.mobile_use_workflows))
    }
    if (opened) {
        val state =
            remember(context) {
                MobileUseWorkflowSettingsState(
                    list = { MobileUseWorkflowManagement.open(context).list() },
                    delete = { MobileUseWorkflowManagement.open(context).delete(it) },
                )
            }
        LaunchedEffect(state) { state.reload() }
        MobileUseWorkflowDialog(state) { opened = false }
    }
}

@Composable
@Suppress("FunctionName")
internal fun MobileUseWorkflowDialog(
    state: MobileUseWorkflowSettingsState,
    close: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val entry = state.selected
    val back = { if (entry == null) close() else state.selected = null }
    AlertDialog(
        onDismissRequest = { if (!state.busy) back() },
        title = { Text(entry?.goal ?: stringResource(R.string.mobile_use_workflows)) },
        text = {
            WorkflowContent(state, onRetry = { scope.launch { state.reload() } })
        },
        confirmButton = {
            TextButton(back, enabled = !state.busy) {
                val label = if (entry == null) SharedR.string.chat_details_close else SharedR.string.common_back
                Text(stringResource(label))
            }
        },
        dismissButton = {
            if (entry != null) {
                TextButton({ scope.launch { state.remove(entry) } }, enabled = !state.busy) {
                    Text(stringResource(R.string.files_delete), color = MaterialTheme.colorScheme.error)
                }
            }
        },
    )
}

@Composable
@Suppress("FunctionName")
private fun WorkflowContent(
    state: MobileUseWorkflowSettingsState,
    onRetry: () -> Unit,
) {
    val entry = state.selected
    val entries = state.entries
    Column {
        state.error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
        when {
            state.busy || (entries == null && state.error == null) -> {
                Text(stringResource(R.string.mobile_use_workflow_working))
            }

            entry != null -> {
                Column(Modifier.indicatedVerticalScroll(rememberScrollState())) {
                    Text(entry.packageName, style = MaterialTheme.typography.labelMedium)
                    WorkflowSteps(entry.workflow)
                }
            }

            entries == null -> {
                TextButton(onRetry) { Text(stringResource(SharedR.string.chat_retry)) }
            }

            entries.isEmpty() -> {
                Text(stringResource(R.string.mobile_use_workflows_empty))
            }

            else -> {
                LazyColumn {
                    items(entries) { item ->
                        ListItem(
                            headlineContent = { Text(item.goal) },
                            supportingContent = { Text(item.packageName) },
                            modifier = Modifier.clickable { state.review(item) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
@Suppress("FunctionName")
private fun WorkflowSteps(workflow: JsonObject) {
    workflow.getValue("steps").jsonArray.forEachIndexed { index, part ->
        Text(stringResource(R.string.mobile_use_workflow_step, index + 1, part.jsonObject.summary("action")))
    }
    Text(
        stringResource(
            R.string.mobile_use_workflow_verify,
            workflow.getValue("verify").jsonObject.summary("predicate"),
        ),
    )
}

private fun JsonObject.summary(verb: String): String =
    listOfNotNull(this[verb], this["role"], this["arg"]).joinToString(" · ") { it.jsonPrimitive.content }

internal class MobileUseWorkflowSettingsState(
    private val list: () -> List<MobileUseWorkflowEntry>,
    private val delete: (MobileUseWorkflowEntry) -> Boolean,
) {
    var busy by mutableStateOf(false)
        private set
    var entries by mutableStateOf<List<MobileUseWorkflowEntry>?>(null)
        private set
    var selected by mutableStateOf<MobileUseWorkflowEntry?>(null)
    var error by mutableStateOf<Int?>(null)
        private set

    fun review(entry: MobileUseWorkflowEntry) {
        selected = entry
        error = null
    }

    suspend fun reload() =
        perform {
            selected = null
            entries = null
            entries = withContext(Dispatchers.IO) { list() }
        }

    suspend fun remove(entry: MobileUseWorkflowEntry) {
        if (selected !== entry) return
        perform {
            if (!withContext(Dispatchers.IO) { delete(entry) }) error = R.string.mobile_use_workflow_changed
            selected = null
            entries = null
            entries = withContext(Dispatchers.IO) { list() }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun perform(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        try {
            action()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            error =
                if (selected == null) {
                    R.string.mobile_use_workflow_list_failed
                } else {
                    R.string.mobile_use_workflow_delete_failed
                }
            entries = null
            selected = null
        } finally {
            busy = false
        }
    }
}
