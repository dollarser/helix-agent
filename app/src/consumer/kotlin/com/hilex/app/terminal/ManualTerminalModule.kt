package com.hilex.app.terminal

import android.content.Context
import com.helix.tools.framework.ExecutionOwnership
import com.hilex.app.profile.SafetyProfileStore

internal object ManualTerminalModule {
    @Suppress("UnusedParameter") // No terminal Activity or renderer is packaged in consumer.
    fun open(
        context: Context,
        directory: String,
    ) = Unit

    @Suppress("UnusedParameter", "FunctionOnlyReturningConstant") // Deliberate consumer flavor seam.
    fun create(
        context: Context,
        ownership: ExecutionOwnership,
        profile: SafetyProfileStore,
        directoryResolver: (String) -> java.io.File,
    ): ManualTerminal? = null
}
