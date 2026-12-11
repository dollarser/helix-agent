package com.hilex.app.provider.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.hilex.app.R
import com.hilex.app.provider.ProviderRowUi

@Composable
@Suppress("FunctionName")
internal fun ProviderConnectionTestAction(
    row: ProviderRowUi,
    testing: Boolean,
    detectingCapabilities: Boolean,
    onTest: () -> Unit,
) {
    val highlight = row.managedExternally && !row.chatSelectable
    val label =
        when {
            testing && !detectingCapabilities -> R.string.provider_testing
            highlight -> R.string.subscription_setup_test_action
            row.managedExternally -> R.string.provider_account_connection_test
            else -> R.string.provider_connection_test
        }
    val modifier = Modifier.testTag("provider-test")
    if (highlight) {
        FilledTonalButton(onClick = onTest, enabled = !testing, modifier = modifier) {
            Text(stringResource(label))
        }
    } else {
        OutlinedButton(onClick = onTest, enabled = !testing, modifier = modifier) {
            Text(stringResource(label))
        }
    }
}
