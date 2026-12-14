package com.hilex.feature.browser

import com.hilex.core.policy.BrowserTabScope
import com.hilex.feature.browser.snapshot.BrowserSnapshot
import com.hilex.feature.browser.snapshot.SnapshotFailure
import com.hilex.feature.browser.snapshot.SnapshotNode
import com.hilex.feature.browser.snapshot.UntrustedWebContent
import com.hilex.tools.browser.BrowserObservationContext
import com.hilex.tools.browser.BrowserWaitCondition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserObservationFactsTest {
    @Test fun snapshotReadinessDistinguishesLoadingErrorAndLostHost() {
        val page = BrowserTab("tab", "https://example.com", navigationGeneration = 1)
        assertEquals(null, BrowserObservationFacts.snapshotFailure(page, true))
        assertEquals(SnapshotFailure.NO_PAGE, BrowserObservationFacts.snapshotFailure(null, true))
        assertEquals(SnapshotFailure.NO_PAGE, BrowserObservationFacts.snapshotFailure(BrowserTab("blank"), false))
        assertEquals(SnapshotFailure.HOST_UNAVAILABLE, BrowserObservationFacts.snapshotFailure(page, false))
        assertEquals(
            SnapshotFailure.PAGE_LOADING,
            BrowserObservationFacts.snapshotFailure(page.copy(isLoading = true), true),
        )
        assertEquals(
            SnapshotFailure.PAGE_LOADING,
            BrowserObservationFacts.snapshotFailure(page.copy(navigationGeneration = 0), true),
        )
        assertEquals(
            SnapshotFailure.PAGE_ERROR,
            BrowserObservationFacts.snapshotFailure(
                page.copy(error = PolicyBlockedError("file:///secret", DenialReason.UNSUPPORTED_SCHEME)),
                true,
            ),
        )
    }

    @Test fun metadataPrefixKeepsUnicodePairsWhole() {
        assertEquals("abc", BrowserObservationFacts.prefix("abc😀", 4))
        assertEquals("abc😀", BrowserObservationFacts.prefix("abc😀", 5))
        assertEquals("", BrowserObservationFacts.prefix("😀", 1))
    }

    @Test fun discoveryRequiresOriginalSessionOrExactCurrentScope() {
        val tab = BrowserTab("tab-a", navigationGeneration = 2, originSessionId = "original")
        assertTrue(BrowserObservationFacts.allowed(tab, BrowserObservationContext("original", null)))
        assertFalse(BrowserObservationFacts.allowed(tab, BrowserObservationContext("other", null)))
        assertFalse(
            BrowserObservationFacts.allowed(
                tab.copy(originSessionId = null),
                BrowserObservationContext("original", null),
            ),
        )
        assertFalse(BrowserObservationFacts.allowed(tab, BrowserObservationContext(null, null)))
        assertTrue(
            BrowserObservationFacts.allowed(
                tab,
                BrowserObservationContext("other", BrowserTabScope(tab.id, 2).toScopeRef()),
            ),
        )
        assertFalse(
            BrowserObservationFacts.allowed(
                tab,
                BrowserObservationContext("original", BrowserTabScope(tab.id, 1).toScopeRef()),
            ),
        )
        assertFalse(BrowserObservationFacts.allowed(tab, BrowserObservationContext("original", "unrecognized-scope")))
    }

    @Test fun paragraphWaitDoesNotCreateNodesOrProveAbsenceFromPartialText() {
        val page =
            BrowserSnapshot(
                "tab",
                UntrustedWebContent("data:"),
                UntrustedWebContent("Title"),
                "data:opaque",
                1,
                "fp",
                1000,
                false,
                0,
                emptyList(),
                UntrustedWebContent("Status Ready"),
            )
        val present = BrowserWaitCondition.PRESENT
        val absent = BrowserWaitCondition.ABSENT
        val hit = requireNotNull(BrowserObservationFacts.satisfiedWait(page, "ready", present))
        assertTrue(hit.textMatched)
        assertTrue(requireNotNull(hit.observation).matches.isEmpty())
        assertEquals(null, BrowserObservationFacts.satisfiedWait(page, "Ready", absent))
        assertEquals(null, BrowserObservationFacts.satisfiedWait(page, "Missing", present))
        assertFalse(requireNotNull(BrowserObservationFacts.satisfiedWait(page, "Missing", absent)).textMatched)
        for (partial in listOf(page.copy(textTruncated = true), page.copy(truncated = true))) {
            assertEquals(null, BrowserObservationFacts.satisfiedWait(partial, "Missing", absent))
            assertTrue(requireNotNull(BrowserObservationFacts.satisfiedWait(partial, "Ready", present)).textMatched)
        }
    }

    @Test fun matchCountIsNotTheReturnedHitLimitAndTruncationCannotProveUniqueness() {
        val nodes =
            (0..79).map {
                SnapshotNode(
                    it,
                    "button",
                    "button",
                    UntrustedWebContent("Same"),
                    null,
                    null,
                    null,
                    false,
                    "t$it",
                )
            }
        val snapshot =
            BrowserSnapshot(
                "tab-a",
                UntrustedWebContent("data:"),
                UntrustedWebContent("Fixture"),
                "data:opaque",
                2,
                "fp",
                1000,
                false,
                nodes.size,
                nodes,
            )
        val found = BrowserObservationFacts.find(snapshot, "same", false)
        assertEquals(80, found.matchCount)
        assertEquals(50, found.matches.size)
        assertTrue(found.truncated)
        assertFalse(found.observationExpired)
        assertEquals(1000L, found.observedAtMillis)
        assertTrue(
            BrowserObservationFacts
                .find(
                    snapshot.copy(nodes = nodes.take(1), truncated = true),
                    "same",
                    true,
                ).truncated,
        )
        val uncaptured = BrowserObservationFacts.find(snapshot.copy(truncated = true), "missing", false)
        assertEquals(0, uncaptured.matchCount)
        assertTrue(uncaptured.truncated)
        assertTrue(BrowserObservationFacts.find(snapshot, "missing", true).observationExpired)
    }
}
