package com.hilex.feature.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RecentlyClosedTabsTest {
    @Test fun recordsOnlyOrdinaryWebPagesAndKeepsUndoBoundToTheLastClose() {
        val regular = BrowserTab("regular", "https://example.com/notes", "Notes")
        val noHistory = regular.copy(id = "private", isIncognito = true)
        val task = regular.copy(id = "task", originSessionId = "session")
        val inline = regular.copy(id = "inline", url = "data:text/html,notes")
        val blank = BrowserTab("blank")
        val recent = RecentlyClosedTabs().record(listOf(regular, noHistory, task, inline, blank))
        assertEquals(listOf("regular"), recent.entries.map { it.id })
        assertEquals("regular", recent.undoId)
        val later = recent.record(listOf(noHistory))
        assertNull(later.undoId)
        assertEquals(recent.entries, later.entries)
    }

    @Test fun keepsNewestEntriesWithinCapacityAndRemovesOnlyTheReopenedEntry() {
        var recent = RecentlyClosedTabs()
        repeat(12) {
            recent = recent.record(listOf(BrowserTab("id-$it", "https://example.com/$it")))
        }
        assertEquals(8, recent.entries.size)
        assertEquals("id-11", recent.undoId)
        assertEquals("id-4", recent.entries.last().id)
        val reopened = recent.remove("id-11")
        assertEquals("id-10", reopened.entries.first().id)
        assertNull(reopened.undoId)
    }
}
