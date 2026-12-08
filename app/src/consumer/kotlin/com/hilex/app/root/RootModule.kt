@file:Suppress("UnusedParameter", "FunctionOnlyReturningConstant")

package com.hilex.app.root

import android.content.Context
import androidx.compose.runtime.Composable
import com.hilex.core.model.Clock
import com.hilex.core.model.SafetyProfile
import com.hilex.core.policy.GrantState
import com.hilex.core.policy.UserScope
import com.hilex.tools.framework.ToolRegistry

/** Consumer distribution has no libsu dependency, Root registry entries or Root UI. */
internal object RootModule {
    fun register(
        context: Context,
        clock: Clock,
        registry: ToolRegistry,
    ) = Unit

    fun capabilityState(): GrantState = GrantState.UNAVAILABLE

    fun onAppBackgrounded() = Unit

    fun scopeFor(toolName: String?): UserScope? = null

    fun closeSession() = Unit

    @Composable
    @Suppress("FunctionName")
    fun Section(profile: SafetyProfile) = Unit
}
