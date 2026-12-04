package com.hilex.feature.browser

internal data class ClosedBrowserTab(
    val id: String,
    val url: String,
    val label: String,
)

internal data class RecentlyClosedTabs(
    val entries: List<ClosedBrowserTab> = emptyList(),
    val undoId: String? = null,
) {
    fun record(tabs: List<BrowserTab>): RecentlyClosedTabs {
        val added =
            tabs
                .filter { tab ->
                    !tab.isIncognito && tab.originSessionId == null && urlDisplayHost(tab.url) != null &&
                        BrowserUrlPolicy.evaluate(tab.url) is BrowserUrlDecision.Allowed
                }.map { ClosedBrowserTab(it.id, it.url, it.label ?: it.url) }
        return RecentlyClosedTabs(
            (added + entries).take(BrowserTabController.DEFAULT_MAX_TABS),
            added.singleOrNull()?.id,
        )
    }

    fun remove(id: String): RecentlyClosedTabs =
        RecentlyClosedTabs(entries.filterNot { it.id == id }, undoId?.takeUnless { it == id })
}
