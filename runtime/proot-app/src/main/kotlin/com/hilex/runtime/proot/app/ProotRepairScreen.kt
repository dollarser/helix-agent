@file:Suppress("FunctionName")

package com.hilex.runtime.proot.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.dp
import com.hilex.runtime.proot.core.RuntimeInstallation
import com.hilex.runtime.proot.core.RuntimeInstallationState
import com.hilex.runtime.proot.core.RuntimeRecoverySource
import com.hilex.ui.shared.indicatedVerticalScroll
import com.hilex.ui.shared.R as SharedR

internal data class RepairPage(
    val installation: RuntimeInstallation,
    val rollback: Boolean,
    val removable: Boolean,
    val receipt: ProotMaintenancePresentation.Receipt,
)

internal enum class RepairAction(
    val label: Int,
    val progress: Int,
    val success: Int,
    val confirmation: Int? = null,
) {
    PREPARE(R.string.proot_repair_install, R.string.proot_install_progress, R.string.proot_install_success),
    REPAIR(
        R.string.proot_environment_repair,
        R.string.proot_install_progress,
        R.string.proot_install_success,
        R.string.proot_replace_confirm_body,
    ),
    UPDATE(
        R.string.proot_repair_update,
        R.string.proot_install_progress,
        R.string.proot_install_success,
        R.string.proot_replace_confirm_body,
    ),
    RECOVER(R.string.proot_recover_action, R.string.proot_recover_progress, R.string.proot_recover_success),
    RESET(
        R.string.proot_environment_reset,
        R.string.proot_install_progress,
        R.string.proot_install_success,
        R.string.proot_reset_confirm_body,
    ),
    CHECK(
        R.string.proot_environment_check,
        R.string.proot_environment_checking,
        R.string.proot_environment_check_passed,
    ),
    REMOVE(
        R.string.proot_repair_remove,
        R.string.proot_remove_progress,
        R.string.proot_remove_success,
        R.string.proot_remove_confirm_body,
    ),
    ROLLBACK(
        R.string.proot_repair_rollback,
        R.string.proot_rollback_progress,
        R.string.proot_rollback_success,
        R.string.proot_rollback_confirm_body,
    ),
}

private val RuntimeInstallationState.presentation: Pair<Int, RepairAction?>
    get() =
        when (this) {
            RuntimeInstallationState.NOT_PREPARED -> {
                R.string.proot_install_state_none to RepairAction.PREPARE
            }

            RuntimeInstallationState.PREPARED -> {
                R.string.proot_runtime_installed to null
            }

            RuntimeInstallationState.UPDATE_REQUIRED -> {
                R.string.proot_environment_update_required to RepairAction.UPDATE
            }

            RuntimeInstallationState.DAMAGED -> {
                R.string.proot_environment_damaged to RepairAction.REPAIR
            }

            RuntimeInstallationState.RECOVERY_AVAILABLE -> {
                R.string.proot_environment_recovery_available to
                    RepairAction.RECOVER
            }

            RuntimeInstallationState.RESET_REQUIRED -> {
                R.string.proot_environment_reset_required to RepairAction.RESET
            }
        }

@OptIn(ExperimentalMaterial3Api::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
internal fun RepairScreen(
    page: RepairPage?,
    back: () -> Unit,
    legal: () -> Unit,
    execute: (RepairAction, RuntimeInstallation) -> Unit,
) {
    var details by remember { mutableStateOf(false) }
    var confirmation by remember(page?.installation) { mutableStateOf<RepairAction?>(null) }
    val choose: (RepairAction) -> Unit = { action ->
        if (page != null && !page.receipt.busy) {
            if (action.confirmation == null) execute(action, page.installation) else confirmation = action
        }
    }
    Scaffold(
        modifier = Modifier.fillMaxSize().semantics { testTagsAsResourceId = true },
        topBar = {
            RepairHeader(page, back, legal, choose) { details = !details }
        },
    ) { padding ->
        Column(
            Modifier.padding(padding).indicatedVerticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (page != null) RepairContent(page, details, choose)
        }
    }
    confirmation?.let { action ->
        // A Dialog owns a separate Android composition; resolve its copy in the localized screen.
        val title = stringResource(action.label)
        val message = stringResource(requireNotNull(action.confirmation))
        val cancel = stringResource(android.R.string.cancel)
        val confirm = stringResource(R.string.proot_environment_confirm)
        AlertDialog(
            onDismissRequest = { confirmation = null },
            title = { Text(title) },
            text = { Text(message) },
            dismissButton = { TextButton({ confirmation = null }) { Text(cancel) } },
            confirmButton = {
                TextButton({
                    confirmation = null
                    if (page != null) execute(action, page.installation)
                }) {
                    Text(confirm)
                }
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
private fun RepairHeader(
    page: RepairPage?,
    back: () -> Unit,
    legal: () -> Unit,
    choose: (RepairAction) -> Unit,
    toggleDetails: () -> Unit,
) {
    var more by remember { mutableStateOf(false) }
    // Keep the host language when DropdownMenu creates a popup with its own window context.
    val resources = LocalResources.current
    TopAppBar(
        title = { Text(stringResource(R.string.proot_repair_title), Modifier.testTag("proot_repair_title")) },
        navigationIcon = {
            TextButton(back, Modifier.testTag("proot_repair_back")) { Text(stringResource(SharedR.string.common_back)) }
        },
        actions = {
            IconButton({ more = true }, Modifier.testTag("proot_repair_more")) {
                Icon(
                    painterResource(SharedR.drawable.ic_more_vertical),
                    stringResource(R.string.proot_environment_more),
                )
            }
            DropdownMenu(more, { more = false }, Modifier.semantics { testTagsAsResourceId = true }) {
                MaintenanceItems(page, resources) {
                    more = false
                    choose(it)
                }
                MenuItem(resources.getString(R.string.proot_repair_details), "details") {
                    more = false
                    toggleDetails()
                }
                MenuItem(resources.getString(R.string.proot_legal_title), "legal") {
                    more = false
                    legal()
                }
            }
        },
    )
}

@Composable
private fun RepairContent(
    page: RepairPage,
    details: Boolean,
    choose: (RepairAction) -> Unit,
) {
    val (status, primary) = page.installation.state.presentation
    Text(stringResource(status), Modifier.testTag("proot_repair_status"), style = MaterialTheme.typography.titleMedium)
    if (primary == RepairAction.RECOVER) {
        val label =
            if (page.installation.recoverySource == RuntimeRecoverySource.RECORDED_ROLLBACK) {
                R.string.proot_recover_rollback_candidate
            } else {
                R.string.proot_recover_single_candidate
            }
        Text(stringResource(label))
    }
    if (page.receipt.busy || page.receipt.needsAttention) Text(page.receipt.message)
    if (primary != null) {
        Button({ choose(primary) }, Modifier.testTag("proot_repair_primary"), enabled = !page.receipt.busy) {
            Text(stringResource(primary.label))
        }
    }
    if (details) {
        Text(stringResource(R.string.proot_environment_boundary))
        if (page.installation.state != RuntimeInstallationState.RECOVERY_AVAILABLE) {
            page.installation.manifest?.let { manifest ->
                val installed =
                    java.text.DateFormat.getDateTimeInstance().format(
                        java.util.Date(manifest.installedAtEpochMs),
                    )
                Text(stringResource(R.string.proot_install_state_active, installed))
            }
        }
        page.installation.diagnostic?.let { Text(it) }
        if (page.receipt.message.isNotBlank() && !page.receipt.busy) {
            Text(stringResource(R.string.proot_maintenance_previous_result, page.receipt.message))
        }
        if (page.receipt.details.isNotBlank()) Text(page.receipt.details)
    }
}

@Composable
private fun MaintenanceItems(
    page: RepairPage?,
    resources: android.content.res.Resources,
    choose: (RepairAction) -> Unit,
) {
    if (page == null) return
    val enabled = !page.receipt.busy
    if (page.installation.state == RuntimeInstallationState.PREPARED) {
        MenuItem(resources.getString(RepairAction.CHECK.label), "check", enabled) { choose(RepairAction.CHECK) }
    }
    if (page.rollback) {
        MenuItem(resources.getString(RepairAction.ROLLBACK.label), "rollback", enabled) {
            choose(RepairAction.ROLLBACK)
        }
    }
    if (page.removable) {
        MenuItem(resources.getString(RepairAction.REMOVE.label), "remove", enabled) { choose(RepairAction.REMOVE) }
    }
}

@Composable
private fun MenuItem(
    label: String,
    tag: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    DropdownMenuItem(
        text = { Text(label) },
        onClick = onClick,
        modifier = Modifier.testTag("proot_repair_$tag"),
        enabled = enabled,
    )
}
