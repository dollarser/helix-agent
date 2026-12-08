package com.hilex.app.ui

import androidx.annotation.StringRes
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import com.hilex.app.R
import kotlinx.coroutines.delay

private const val LOCAL_LOADING_DELAY_MS = 500L

@Composable
internal fun showLocalLoading(
    pending: Boolean,
    vararg requestKeys: Any?,
): Boolean {
    if (!pending) return false
    var visible by remember(*requestKeys) { mutableStateOf(false) }
    LaunchedEffect(*requestKeys) {
        delay(LOCAL_LOADING_DELAY_MS)
        visible = true
    }
    return visible
}

@Composable
@Suppress("FunctionName")
internal fun LogReadStatus(
    @StringRes label: Int,
    vararg requestKeys: Any?,
) {
    if (label != R.string.command_output_loading || showLocalLoading(true, *requestKeys)) {
        Text(stringResource(label))
    }
}
