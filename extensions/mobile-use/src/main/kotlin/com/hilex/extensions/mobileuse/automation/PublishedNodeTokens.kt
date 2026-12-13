package com.hilex.extensions.mobileuse.automation

/** Hints for retaining already authorized node bindings across internal reads; never an admission check. */
internal object PublishedNodeTokens {
    @Volatile private var tokens: Set<String> = emptySet()

    fun replace(current: Set<String>) {
        tokens = current
    }

    fun contains(token: String) = token in tokens
}
