package com.hilex.app.terminal

import android.content.Context
import com.hilex.app.profile.SafetyProfileStore
import com.hilex.tools.framework.ExecutionOwnership

internal object ManualTerminalModule {
    const val OPEN_LINUX_ENVIRONMENT = "openLinuxEnvironment"

    fun open(
        context: Context,
        directory: String? = null,
        openLinuxEnvironment: Boolean = false,
    ) {
        context.startActivity(
            android.content
                .Intent(context, ManualTerminalActivity::class.java)
                .putExtra(ManualTerminalActivity.DIRECTORY, directory)
                .putExtra(OPEN_LINUX_ENVIRONMENT, openLinuxEnvironment),
        )
    }

    fun create(
        context: Context,
        ownership: ExecutionOwnership,
        profile: SafetyProfileStore,
        allowedRoots: () -> List<java.io.File>,
    ): ManualTerminal = DeveloperManualTerminal(context.applicationContext, ownership, profile, allowedRoots)
}
