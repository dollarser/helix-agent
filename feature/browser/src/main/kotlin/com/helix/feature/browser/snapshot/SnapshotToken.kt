package com.helix.feature.browser.snapshot

import com.helix.feature.browser.BrowserTab
import java.math.BigInteger
import java.security.SecureRandom

/** Opaque references resolve only within the host's current cached observation for the tab. */
object SnapshotToken {
    const val DEFAULT_TTL_MILLIS = 60_000L
    private val random = SecureRandom()

    internal fun mint(): String = "n" + BigInteger(80, random).toString(36).padStart(16, '0')

    @Suppress("ReturnCount")
    fun resolve(
        token: String,
        tab: BrowserTab?,
        snapshot: BrowserSnapshot?,
        nowMillis: Long,
    ): TokenVerdict {
        if (tab == null) return TokenVerdict.WrongTab
        if (snapshot == null) return TokenVerdict.UnknownToken
        if (snapshot.tabId != tab.id) return TokenVerdict.WrongTab
        if (snapshot.origin != BrowserOrigin.of(tab.url)) return TokenVerdict.StaleOrigin
        if (snapshot.navigationGeneration != tab.navigationGeneration) return TokenVerdict.StaleGeneration
        val node = snapshot.nodes.singleOrNull { it.token == token } ?: return TokenVerdict.UnknownToken
        if (nowMillis - snapshot.mintedAtMillis > DEFAULT_TTL_MILLIS) return TokenVerdict.Expired
        return TokenVerdict.Valid(node, snapshot.fingerprint)
    }
}

sealed interface TokenVerdict {
    data class Valid(
        val node: SnapshotNode,
        val fingerprint: String,
    ) : TokenVerdict

    data object UnknownToken : TokenVerdict

    data object WrongTab : TokenVerdict

    data object StaleOrigin : TokenVerdict

    data object StaleGeneration : TokenVerdict

    data object Expired : TokenVerdict
}
