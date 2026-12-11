package com.hilex.extensions.mobileuse.automation

/** Exact platform packages shown to the user before granting a Settings session. */
internal object SystemSettingsTargets {
    val packages =
        setOf(
            "com.android.settings",
            "com.android.systemui",
            "com.android.settings.intelligence",
            "com.google.android.settings.intelligence",
        )
}
