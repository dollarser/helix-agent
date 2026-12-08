package com.hilex.app.chat

import com.hilex.feature.conversation.presentation.HumanHandoffState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HumanHandoffStateTest {
    @Test fun malformedOrUnknownDecisionsNeverBecomeReturnAuthority() {
        assertNull(parseHumanHandoffState(null))
        assertNull(parseHumanHandoffState("unknown"))
        assertNull(parseHumanHandoffState("requested"))
        HumanHandoffState.entries.forEach { assertEquals(it, parseHumanHandoffState(it.name)) }
    }
}
