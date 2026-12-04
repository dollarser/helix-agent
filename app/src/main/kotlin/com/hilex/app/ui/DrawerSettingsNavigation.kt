package com.hilex.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.hilex.app.R
import com.hilex.ui.shared.SharedSheet

/** A fixed entry opens the same settings authorities without displacing conversation navigation. */
@Composable
@Suppress("FunctionName")
internal fun DrawerSettingsNavigation(
    currentRoute: String,
    enabled: Boolean,
    onNavigate: (String) -> Unit,
) {
    if (!enabled) return
    var open by rememberSaveable { mutableStateOf(false) }
    val selectedTool = moreToolEntries.any { it.matches(currentRoute) }
    DrawerRow(
        label = { Text(stringResource(R.string.nav_group_settings)) },
        iconRes = R.drawable.ic_drawer_settings,
        badge = { DrawerChevron() },
        selected = selectedTool || settingsDrawerEntries.any { it.matches(currentRoute) },
        onClick = { open = true },
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp).testTag("navigation-group-settings"),
    )
    if (open) {
        SharedSheet(stringResource(R.string.nav_group_settings), "drawer-settings", { open = false }) {
            Column {
                var more by rememberSaveable { mutableStateOf(false) }
                val navigate: (String) -> Unit = {
                    open = false
                    onNavigate(it)
                }
                settingsDrawerEntries.forEach { entry -> SettingsDrawerRow(entry, currentRoute, navigate) }
                DrawerRow(
                    label = { Text(stringResource(R.string.nav_more_tools)) },
                    iconRes = R.drawable.ic_drawer_work,
                    badge = { DrawerChevron(more) },
                    selected = selectedTool,
                    onClick = { more = !more },
                    modifier = Modifier.testTag("navigation-more-tools"),
                )
                if (more) {
                    Column(Modifier.padding(start = 16.dp)) {
                        moreToolEntries.forEach { entry -> SettingsDrawerRow(entry, currentRoute, navigate) }
                    }
                }
            }
        }
    }
}

@Composable
@Suppress("FunctionName")
private fun SettingsDrawerRow(
    entry: DrawerEntry,
    currentRoute: String,
    onNavigate: (String) -> Unit,
) {
    DrawerRow(
        label = { DrawerEntryLabel(entry) },
        iconRes = drawerIcon(entry.route),
        selected = entry.matches(currentRoute),
        onClick = { onNavigate(entry.route) },
        modifier = Modifier.testTag("navigation-${entry.route}"),
    )
}
