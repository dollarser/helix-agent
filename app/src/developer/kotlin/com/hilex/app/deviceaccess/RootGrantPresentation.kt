package com.hilex.app.deviceaccess

import com.hilex.app.R
import com.hilex.tools.root.RootAccessStatus
import com.hilex.tools.root.RootGrantState
import com.hilex.tools.root.RootServiceState

internal data class RootGrantPresentation(
    val label: Int,
    val canRequest: Boolean,
    val reuseGrant: Boolean,
)

/** App authorization only. A cached grant says nothing about a plugin connection. */
internal fun rootGrantPresentation(
    status: RootAccessStatus,
    cached: Boolean?,
): RootGrantPresentation {
    val requesting = status.grant == RootGrantState.REQUESTING
    return RootGrantPresentation(
        label =
            when {
                requesting -> R.string.device_root_requesting
                cached == false || status.grant == RootGrantState.DENIED -> R.string.device_root_denied
                cached == true -> R.string.device_root_granted
                else -> R.string.device_root_unknown
            },
        canRequest = !requesting && status.service != RootServiceState.CONNECTING,
        reuseGrant = cached == true && status.grant != RootGrantState.DENIED,
    )
}
