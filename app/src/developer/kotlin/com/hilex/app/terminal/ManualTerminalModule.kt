package com.hilex.app.terminal

import android.content.Context
import com.helix.tools.framework.ExecutionOwnership
import com.hilex.app.profile.SafetyProfileStore

internal object ManualTerminalModule {
    fun open(
        context: Context,
        directory: String,
    ) {
        context.startActivity(
            android.content
                .Intent(context, ManualTerminalActivity::class.java)
                .putExtra(ManualTerminalActivity.DIRECTORY, directory),
        )
    }

    fun create(
        context: Context,
        ownership: ExecutionOwnership,
        profile: SafetyProfileStore,
        directoryResolver: (String) -> java.io.File,
    ): ManualTerminal = DeveloperManualTerminal(context.applicationContext, ownership, profile, directoryResolver)
}
