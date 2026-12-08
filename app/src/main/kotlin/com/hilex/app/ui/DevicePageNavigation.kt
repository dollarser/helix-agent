package com.hilex.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.navigation.NavHostController
import com.hilex.app.tool.DevicePageTool

/** UI consumes a closed navigation request; it does not execute tools or grant authority. */
@Composable
@Suppress("FunctionName")
internal fun DevicePageNavigation(
    navigation: NavHostController,
    departure: NavigationDeparture,
) {
    val observedRequest by DevicePageTool.pending.collectAsState()
    val request = observedRequest
    RequestedPageNavigation(
        request?.id,
        request?.route.orEmpty(),
        navigation,
        departure,
        onConsumed = {
            request?.let {
                val entry = navigation.currentBackStackEntry
                if (it.providerSetup != null && entry?.arguments?.getString("setupId") == it.id) {
                    androidx.lifecycle.ViewModelProvider(requireNotNull(entry))[
                        com.hilex.app.provider.ui.ProviderEditorState::class.java,
                    ].requestedSetup = it.providerSetup
                }
                DevicePageTool.pending.compareAndSet(it, null)
            }
        },
        onCancelled = { request?.let { DevicePageTool.pending.compareAndSet(it, null) } },
    )
}
