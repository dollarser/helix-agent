package com.helix.app.deviceaccess

import com.helix.app.R

internal enum class ShizukuGrantState(
    val status: Int,
    val action: Int,
) {
    CHECKING(R.string.device_access_status_checking, R.string.permissions_request),
    UNAVAILABLE(R.string.device_access_shizuku_unavailable, R.string.device_access_shizuku_open),
    REQUIRED(R.string.shizuku_not_granted, R.string.permissions_request),
    GRANTED(R.string.device_access_authorized, R.string.shizuku_manage_permission),
}
