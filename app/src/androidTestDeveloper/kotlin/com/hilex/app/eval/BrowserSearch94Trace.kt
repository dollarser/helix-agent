package com.hilex.app.eval

import org.json.JSONObject

/** A click can explain only the next committed document in its own search tab. */
internal class BrowserSearch94Trace(
    reply: String,
    private val history: (String, Long) -> Pair<String, String>?,
) {
    private val source = Regex("""https://(?:www\.)?iana\.org/(?:help/example-domains|domains/reserved)/?""")
    private val citations =
        Regex("""(?<![\w/?=&])${source.pattern}(?=$|[\s)>\]，。；、】`]|[.,](?=\s|$))""")
            .findAll(reply)
            .map { it.value.trimEnd('/') }
            .toSet()
    val answer get() = citations.isNotEmpty()
    var effect = false
        private set

    private class Search(
        val origin: String,
    ) {
        var generation = 0L
        var links = emptyMap<String, String>()
        var indexed = emptyMap<Pair<String, Int>, String>()
        var clicked: String? = null
    }

    private val searches = mutableMapOf<String, Search>()

    fun observe(
        name: String,
        tab: String,
        token: String,
        saved: JSONObject,
        sent: JSONObject?,
    ) {
        if (tab.isBlank()) return
        val search = searches[tab]
        when {
            name == "browser_search" -> {
                searches.remove(tab)
                val origin = saved.optString("origin")
                val started =
                    listOf(saved, sent).all {
                        it?.optString("status") == "started" && it.optString("origin") == origin &&
                            it.optString("tabId") == tab
                    }
                if (origin.isNotBlank() && started) {
                    searches[tab] = Search(origin)
                }
            }

            search == null -> {
                return
            }

            name == "browser_snapshot" -> {
                snapshot(tab, search, saved, sent)
            }

            name == "browser_find" -> {
                val matches = references(saved) intersect sent?.let(::references).orEmpty()
                search.links += search.indexed.filterKeys { it in matches }.mapKeys { it.key.first }
            }

            name == "browser_click" -> {
                val performed =
                    listOf(saved, sent).all {
                        it?.optString("status") == "performed" && it.optString("tag") == "a"
                    }
                search.clicked = search.links[token]?.takeIf { performed }
                search.links = emptyMap()
                search.indexed = emptyMap()
            }

            name.startsWith("browser_") && name !in observations -> {
                searches.remove(tab)
            }
        }
    }

    private fun snapshot(
        tab: String,
        search: Search,
        saved: JSONObject,
        sent: JSONObject?,
    ) {
        val generation = saved.optLong("navigationGeneration")
        val url = saved.optString("url")
        val clicked = search.clicked
        search.clicked = null
        search.links = emptyMap()
        search.indexed = emptyMap()
        if (sent == null || generation <= 0) return
        if (search.origin == saved.optString("origin")) {
            // Full snapshots can exceed the delivery budget. A fresh find may deliver the exact cached node.
            search.generation = generation
            search.indexed = indexedLinks(saved)
            val delivered = if (sameObservation(saved, sent)) links(sent) else emptyMap()
            search.links = links(saved).filter { (token, href) -> delivered[token] == href }
            if (search.links.values.any(::cited)) effect = true
        } else {
            searches.remove(tab)
            if (clicked == null || generation != search.generation + 1 || !sameObservation(saved, sent)) return
            if (cited(url) &&
                history(tab, generation)?.let { (original, final) ->
                    final == url && matchesLink(search.origin, clicked, original)
                } == true
            ) {
                effect = true
            }
        }
    }

    private fun references(payload: JSONObject): Set<Pair<String, Int>> {
        val matches = payload.optJSONArray("matches")
        if (matches == null || payload.optBoolean("observationExpired", true)) return emptySet()
        return (0 until matches.length())
            .mapNotNull { i ->
                val match = matches.optJSONObject(i) ?: return@mapNotNull null
                match.optString("token") to match.optInt("index", -1)
            }.toSet()
    }

    private fun indexedLinks(payload: JSONObject): Map<Pair<String, Int>, String> =
        buildMap {
            val nodes = payload.optJSONArray("nodes") ?: return@buildMap
            for (i in 0 until nodes.length()) {
                val node = nodes.optJSONObject(i) ?: continue
                val token = node.optString("token")
                val href = node.optString("href")
                if (token.isNotBlank() && href.isNotBlank() && node.optInt("index", -1) == i) put(token to i, href)
            }
        }

    private fun sameObservation(
        saved: JSONObject,
        sent: JSONObject,
    ): Boolean =
        listOf("url", "origin", "fingerprint", "navigationGeneration").all {
            saved.optString(it).isNotBlank() && saved.opt(it) == sent.opt(it)
        } && listOf(saved, sent).none { it.optBoolean("urlTruncated", true) || it.optBoolean("originTruncated", true) }

    private fun matchesLink(
        origin: String,
        href: String,
        original: String,
    ): Boolean {
        val observed = if (href.startsWith('/') && !href.startsWith("//")) origin.trimEnd('/') + href else href
        if (!observed.startsWith("https://")) return false
        return if (href.length == 200) original.startsWith(observed) else original == observed
    }

    private fun cited(url: String) = source.matches(url) && url.trimEnd('/') in citations

    private fun links(payload: JSONObject): Map<String, String> =
        buildMap {
            for (key in listOf("links", "nodes")) {
                val links = payload.optJSONArray(key) ?: continue
                for (i in 0 until links.length()) {
                    val link = links.optJSONObject(i) ?: continue
                    val token = link.optString("token")
                    val href = link.optString("href")
                    val usable = !link.optBoolean("hrefMayBeTruncated") || href.length == 200
                    if (token.isNotBlank() && href.isNotBlank() && usable) {
                        put(token, href)
                    }
                }
            }
        }

    private companion object {
        val observations =
            setOf("browser_wait", "browser_screenshot", "browser_scroll", "browser_status")
    }
}
