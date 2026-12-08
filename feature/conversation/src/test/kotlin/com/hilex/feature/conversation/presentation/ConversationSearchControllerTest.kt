package com.hilex.feature.conversation.presentation

import com.hilex.core.model.TurnState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ConversationSearchControllerTest {
    @Test fun repeatedSearchAndFocusReuseOneScanUntilTheQueryChangesOrClears() {
        val rows = CountingRows(listOf(message("first"), message("second")))
        val projection = ConversationTimelineProjection(rows)
        val beforeSearch = rows.scans
        val controller = ConversationSearchController()
        controller.onQueryChange("needle", projection)
        controller.selectTarget("second")
        controller.updateMatches(projection)
        controller.onQueryChange(" needle ", projection)
        assertEquals(beforeSearch + 1, rows.scans)
        assertEquals("second", controller.currentMatch?.targetId)

        controller.onQueryChange("absent", projection)
        controller.updateMatches(projection)
        assertEquals(beforeSearch + 2, rows.scans)
        assertNull(controller.currentMatch)
        controller.clear()
        controller.onQueryChange("absent", projection)
        assertEquals(beforeSearch + 3, rows.scans)
        controller.onQueryChange("  ", projection)
        controller.onQueryChange("absent", projection)
        assertEquals(beforeSearch + 4, rows.scans)
    }

    @Test fun replacementWindowAndStreamingRevisionRefreshMatchesBeforeFocusSelection() {
        val controller = ConversationSearchController()
        val turn = TurnUi("turn", TurnState.RECEIVING_MODEL, "needle stream", null, false)
        val progress = ConversationRow.Progress(turn)
        val old = ConversationTimelineProjection(listOf(message("first"), progress))
        controller.onQueryChange("needle", old)
        assertEquals(listOf("first", progress.key), controller.matches.map { it.targetId })

        val newWindow = listOf(ConversationRow.Older, message("second"))
        controller.updateMatches(ConversationTimelineProjection(newWindow + ConversationRow.Progress(turn)))
        assertNull(controller.selectTarget("first"))
        assertEquals(1, controller.selectTarget("second")?.listIndex)
        assertEquals(2, controller.selectTarget(progress.key)?.listIndex)

        val revised = ConversationRow.Progress(turn.copy(streamingText = "replaced"))
        assertEquals(progress.key, revised.key)
        assertNotEquals(progress.key, ConversationRow.Progress(turn.copy(modelStep = 1)).key)
        assertNotEquals(progress.key, ConversationRow.Progress(turn.copy(id = "next")).key)
        controller.updateMatches(ConversationTimelineProjection(newWindow + revised))
        assertEquals("second", controller.matches.single().targetId)
        assertEquals(0, controller.currentMatchIndex)
    }

    private fun message(id: String): ConversationRow.Content {
        val message = MessageUi(id, "user", "needle", "turn")
        val entry = ConversationEntry("turn", listOf(message), emptyList(), emptyList())
        return ConversationRow.Content(entry, ConversationContent.Message(message, 0), false)
    }

    private class CountingRows(
        private val rows: List<ConversationRow>,
    ) : List<ConversationRow> by rows {
        var scans = 0
            private set

        override fun iterator(): Iterator<ConversationRow> {
            scans++
            return rows.iterator()
        }
    }
}
