package com.hilex.app.eval

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserSearch94TraceTest {
    private val origin = "https://search.example"
    private val url = "https://www.iana.org/help/example-domains"
    private val link = "/redirect?key=" + "a".repeat(220)
    private val click = JSONObject().put("status", "performed").put("tag", "a")

    private fun snapshot(
        generation: Int,
        href: String = link.take(200),
    ): JSONObject =
        JSONObject()
            .put("navigationGeneration", generation)
            .put("fingerprint", "fp$generation")
            .put("urlTruncated", false)
            .put("originTruncated", false)
            .put("origin", if (generation == 3) origin else "https://www.iana.org")
            .put("url", if (generation == 3) "$origin/search?q=$url" else url)
            .put(
                "links",
                JSONArray().put(
                    JSONObject().put("token", "t").put("href", href).put(
                        "hrefMayBeTruncated",
                        href.length == 200,
                    ),
                ),
            )

    private fun trace(
        reply: String = "[$url]($url)",
        original: String = origin + link,
    ): BrowserSearch94Trace {
        val trace = BrowserSearch94Trace(reply) { _, _ -> original to url }
        val start = JSONObject().put("tabId", "a").put("origin", origin).put("status", "started")
        trace.observe("browser_search", "a", "", start, start)
        return trace
    }

    private fun BrowserSearch94Trace.see(
        generation: Int,
        tab: String = "a",
    ) = observe("browser_snapshot", tab, "", snapshot(generation), snapshot(generation))

    @Test fun directLinkMustReachTheModelAndMatchTheWholeCitation() {
        val direct = snapshot(3, url)
        val trace = trace()
        trace.observe("browser_snapshot", "a", "", direct, snapshot(3))
        assertFalse(trace.effect)
        trace.observe("browser_snapshot", "a", "", direct, direct)
        assertTrue(trace.effect)
        for (suffix in listOf("/other", "?query", ".fake", "#fragment")) assertFalse(trace(url + suffix).answer)
    }

    @Test fun deliveredClickAndMatchingHistoryProveLandingEvenWithClippedHref() {
        val trace = trace()
        trace.see(3)
        trace.observe("browser_find", "a", "", JSONObject(), null)
        trace.observe("browser_click", "a", "t", click, click)
        assertFalse(trace.effect)
        trace.see(4)
        assertTrue(trace.effect)
    }

    @Test fun findMustDeliverTheExactUnexpiredNodeWhenFullSnapshotWasClipped() {
        val full = snapshot(3)
        val nodes = full.remove("links") as JSONArray
        nodes.getJSONObject(0).put("index", 0)
        full.put("nodes", nodes)

        fun find(
            index: Int,
            expired: Boolean = false,
        ) = JSONObject()
            .put("observationExpired", expired)
            .put("matches", JSONArray().put(JSONObject().put("token", "t").put("index", index)))
        val match = find(0)
        for (delivery in listOf(match, find(1), find(0, true), null)) {
            val trace = trace()
            trace.observe("browser_snapshot", "a", "", full, JSONObject())
            trace.observe("browser_find", "a", "", match, delivery)
            trace.observe("browser_click", "a", "t", click, click)
            trace.see(4)
            assertTrue(trace.effect == (delivery === match))
        }
    }

    @Test fun unrelatedNavigationCannotSupplyEvidence() {
        for (case in listOf(
            "history",
            "token",
            "delivery",
            "navigate",
            "open",
            "unchanged",
            "skipped",
            "duplicate",
            "truncated",
        )) {
            val trace = if (case == "history") trace(original = url) else trace()
            trace.see(3)
            val token = if (case == "token") "other" else "t"
            trace.observe("browser_click", "a", token, click, click.takeUnless { case == "delivery" })
            when (case) {
                "navigate" -> {
                    trace.observe("browser_navigate", "a", "", JSONObject(), null)
                }

                "duplicate" -> {
                    trace.observe("browser_click", "a", "t", click, click)
                }

                "unchanged" -> {
                    trace.see(3)
                }

                "truncated" -> {
                    trace.observe(
                        "browser_snapshot",
                        "a",
                        "",
                        snapshot(4),
                        snapshot(4).put("urlTruncated", true),
                    )
                }
            }
            trace.see(if (case == "skipped") 5 else 4, if (case == "open") "b" else "a")
            assertFalse(case, trace.effect)
        }
    }
}
