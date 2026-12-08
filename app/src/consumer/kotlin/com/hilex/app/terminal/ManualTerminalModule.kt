package com.hilex.app.terminal

import android.content.Context
import com.hilex.app.profile.SafetyProfileStore
import com.hilex.tools.framework.ExecutionOwnership

internal object ManualTerminalModule {
    @Suppress("UnusedParameter") // No terminal Activity or renderer is packaged in consumer.
    fun open(
        context: Context,
        directory: String? = null,
        openLinuxEnvironment: Boolean = false,
    ) = Unit

    @Suppress("UnusedParameter", "FunctionOnlyReturningConstant") // Deliberate consumer flavor seam.
    fun create(
        context: Context,
        ownership: ExecutionOwnership,
        profile: SafetyProfileStore,
        allowedRoots: () -> List<java.io.File>,
    ): ManualTerminal? = null
}
