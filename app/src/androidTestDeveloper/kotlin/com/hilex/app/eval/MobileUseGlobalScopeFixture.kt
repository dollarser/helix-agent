package com.hilex.app.eval

import android.content.Context
import com.hilex.app.internal.PrefsLineStore
import com.hilex.extensions.mobileuse.config.MobileUseGrantStore

/** Temporarily configure an owned fixture scope, restoring the user's exact global record. */
internal class MobileUseGlobalScopeFixture(
    context: Context,
) : AutoCloseable {
    private val lines = PrefsLineStore(context, "helix-mobile-use", synchronous = true)
    private val key = MobileUseGrantStore.CONFIG_KEY
    private val original = lines.lines(key)
    private val originalExecution = lines.lines(MobileUseGrantStore.EXECUTION_KEY)

    init {
        MobileUseGrantStore(lines::lines, lines::setLines, { null }).configureGlobal(emptySet(), true)
    }

    fun configure(
        packages: Set<String>,
        wholePhone: Boolean,
    ) {
        MobileUseGrantStore(lines::lines, lines::setLines, { null }).configureGlobal(packages, wholePhone)
    }

    override fun close() {
        lines.setLines(key, original)
        lines.setLines(MobileUseGrantStore.EXECUTION_KEY, originalExecution)
    }
}
