package com.hilex.feature.browser.snapshot

import com.hilex.feature.browser.BrowserTab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SnapshotTokenTest {
    private val tab = BrowserTab(id = "tab-1", url = "https://example.org/page", navigationGeneration = 3)
    private val now = 1_000_000L
    private val raw =
        """{"v":1,"truncated":false,"text":"","textTruncated":false,"nodes":[
        {"i":0,"routeInTab":false,"tag":"button","role":"button","text":"A"},
        {"i":1,"routeInTab":false,"tag":"button","role":"button","text":"B"}]}"""
    private val snapshot = (SnapshotBinder.bind(raw, tab, now) as SnapshotResult.Success).snapshot
    private val node = snapshot.nodes.last()

    @Test fun resolvesOnlyExactIssuedShortReferences() {
        for (entry in snapshot.nodes) {
            assertTrue(entry.token.matches(Regex("n[0-9a-z]{16}")))
            assertEquals(
                TokenVerdict.Valid(entry, snapshot.fingerprint),
                SnapshotToken.resolve(entry.token, tab, snapshot, now),
            )
        }
        assertNotEquals(node.token, snapshot.nodes.first().token)
        val invalidRefs =
            listOf("", "1", node.token.dropLast(1), node.token.uppercase(), " ${node.token}", "eyJ2IjoxfQ")
        for (invalid in invalidRefs) {
            assertEquals(TokenVerdict.UnknownToken, SnapshotToken.resolve(invalid, tab, snapshot, now))
        }
    }

    @Test fun refreshedOrRemovedCacheRetiresReferencesEvenAtTheSameIndex() {
        for (tree in listOf(raw, raw.replace("button", "link"))) {
            val next = (SnapshotBinder.bind(tree, tab, now) as SnapshotResult.Success).snapshot
            assertEquals(TokenVerdict.UnknownToken, SnapshotToken.resolve(node.token, tab, next, now))
        }
        assertEquals(TokenVerdict.UnknownToken, SnapshotToken.resolve(node.token, tab, null, now))
    }

    @Test fun originsWithTheSameDisplayPrefixStillHaveDifferentIdentities() {
        val host = List(4) { "a".repeat(62) }.joinToString(".")
        val original = tab.copy(url = "https://$host:8001/page")
        val other = original.copy(url = "https://$host:8002/page")
        val observed = (SnapshotBinder.bind(raw, original, now) as SnapshotResult.Success).snapshot
        val ref = observed.nodes.first().token
        assertEquals(
            TokenVerdict.Valid(observed.nodes.first(), observed.fingerprint),
            SnapshotToken.resolve(ref, original, observed, now),
        )
        assertEquals(TokenVerdict.StaleOrigin, SnapshotToken.resolve(ref, other, observed, now))
    }

    @Test fun liveTabOriginGenerationAndOriginalDeadlineBindTheReference() {
        fun resolve(
            live: BrowserTab?,
            at: Long = now,
        ) = SnapshotToken.resolve(node.token, live, snapshot, at)
        assertEquals(TokenVerdict.WrongTab, resolve(null))
        assertEquals(TokenVerdict.WrongTab, resolve(tab.copy(id = "tab-2")))
        assertEquals(TokenVerdict.StaleOrigin, resolve(tab.copy(url = "https://other.org/page")))
        assertEquals(TokenVerdict.StaleGeneration, resolve(tab.copy(navigationGeneration = 4)))
        val deadline = now + SnapshotToken.DEFAULT_TTL_MILLIS
        assertEquals(TokenVerdict.Valid(node, snapshot.fingerprint), resolve(tab, deadline))
        assertEquals(TokenVerdict.Expired, resolve(tab, deadline + 1))
    }
}
