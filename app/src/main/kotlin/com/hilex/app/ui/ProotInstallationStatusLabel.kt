package com.hilex.app.ui

import com.hilex.app.R
import com.hilex.app.application.runtime.ProotInstallationStatus

/** Shared UI projection for Settings and Capability Center; no adapter returns Android resources. */
internal fun ProotInstallationStatus.labelRes(): Int =
    when (this) {
        ProotInstallationStatus.NOT_AVAILABLE -> R.string.cap_status_unavailable
        ProotInstallationStatus.NOT_PREPARED -> R.string.settings_proot_not_installed
        ProotInstallationStatus.PREPARED -> R.string.settings_proot_verified
        ProotInstallationStatus.UPDATE_REQUIRED -> R.string.settings_proot_update_required
        ProotInstallationStatus.DAMAGED -> R.string.settings_proot_damaged
        ProotInstallationStatus.RECOVERY_AVAILABLE -> R.string.settings_proot_recovery_available
        ProotInstallationStatus.RESET_REQUIRED -> R.string.settings_proot_reset_required
    }
