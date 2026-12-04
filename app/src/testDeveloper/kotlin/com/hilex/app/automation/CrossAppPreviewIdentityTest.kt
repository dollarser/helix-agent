package com.hilex.app.automation

import com.hilex.feature.conversation.presentation.DisplayExecutionState
import com.hilex.feature.conversation.presentation.DisplayExecutionUi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CrossAppPreviewIdentityTest {
    private val original = DisplayExecutionUi("session", "turn", DisplayExecutionState.ACTIVE, generation = 2)

    @Test fun originalOwnerSurvivesUnrelatedOrOutOfOrderEvents() {
        val updated = original.copy(lastObservedPackage = "example.changed")
        assertEquals(
            updated,
            original.activePreviewIn(
                listOf(updated, original.copy(sessionId = "other", generation = 9), original.copy(generation = 1)),
            ),
        )
    }

    @Test fun missingReplacedOrInactiveOwnerNeverRetargets() {
        assertNull(original.activePreviewIn(emptyList()))
        assertNull(original.activePreviewIn(listOf(original, original.copy(turnId = "new", generation = 3))))
        assertNull(original.activePreviewIn(listOf(original.copy(turnId = "other"))))
        assertNull(original.activePreviewIn(listOf(original.copy(state = DisplayExecutionState.CONNECTION_LOST))))
        assertNull(original.copy(state = DisplayExecutionState.RELEASED).activePreviewIn(listOf(original)))
    }
}
