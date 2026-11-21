package com.helix.feature.browser.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.helix.feature.browser.BrowserTabController
import com.helix.feature.browser.R
import com.helix.feature.browser.RecentlyClosedTabs

@Composable
@Suppress("FunctionName", "LongMethod")
internal fun TabManagementActions(
    recent: RecentlyClosedTabs,
    openCount: Int,
    reopen: (String) -> Boolean,
    opened: () -> Unit,
) {
    val atCapacity = openCount >= BrowserTabController.DEFAULT_MAX_TABS
    var showRecent by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val limit = stringResource(R.string.browser_tab_limit, BrowserTabController.DEFAULT_MAX_TABS)

    fun restore(id: String) {
        if (reopen(id)) {
            showRecent = false
            opened()
        } else {
            failed = true
        }
    }

    Column(Modifier.padding(horizontal = 12.dp)) {
        if (atCapacity) Text(limit, modifier = Modifier.testTag("browser-tab-limit"))
        if (failed && !showRecent) Text(stringResource(R.string.browser_tab_reopen_failed))
        if (recent.entries.isNotEmpty()) {
            Row {
                TextButton(
                    {
                        failed = false
                        showRecent = true
                    },
                    modifier = Modifier.testTag("browser-tab-recent"),
                ) { Text(stringResource(R.string.browser_tab_recent)) }
                recent.undoId?.let { id ->
                    TextButton(
                        onClick = { restore(id) },
                        enabled = !atCapacity,
                        modifier = Modifier.testTag("browser-tab-undo"),
                    ) { Text(stringResource(R.string.browser_tab_undo)) }
                }
            }
        }
    }
    if (showRecent) {
        AlertDialog(
            onDismissRequest = { showRecent = false },
            title = { Text(stringResource(R.string.browser_tab_recent)) },
            text = {
                Column {
                    if (atCapacity) Text(limit)
                    if (failed) Text(stringResource(R.string.browser_tab_reopen_failed))
                    LazyColumn(Modifier.heightIn(max = 280.dp)) {
                        items(recent.entries, key = { it.id }) { entry ->
                            TextButton(onClick = { restore(entry.id) }, enabled = !atCapacity) {
                                Text(entry.label, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton({ showRecent = false }) { Text(stringResource(R.string.browser_dismiss)) }
            },
        )
    }
}
