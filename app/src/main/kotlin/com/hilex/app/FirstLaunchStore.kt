package com.hilex.app

import com.hilex.app.internal.LineStore

internal enum class StartupOnboarding { PERMISSIONS, COMPLETE }

/** Records completion of the optional first-launch permission review. */
class FirstLaunchStore(
    private val backing: LineStore,
) {
    val completed: Boolean
        get() = backing.lines(KEY) == listOf("1")

    internal val onboarding: StartupOnboarding
        get() = if (completed) StartupOnboarding.COMPLETE else StartupOnboarding.PERMISSIONS

    fun markSeen() {
        backing.setLines(KEY, listOf("1"))
    }

    /** Test seam: re-arm the first-launch gate. */
    fun reset() {
        backing.setLines(KEY, emptyList())
    }

    private companion object {
        const val KEY = "first_launch"
    }
}
