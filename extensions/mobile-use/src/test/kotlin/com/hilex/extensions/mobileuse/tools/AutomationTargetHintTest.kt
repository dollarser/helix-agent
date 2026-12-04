package com.hilex.extensions.mobileuse.tools

import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutomationTargetHintTest {
    @Test fun emptyTaskScreenReportsAMissingObjectWithAnActionableNextStep() {
        val hint = requireNotNull(missingTargetHint("TARGET_UNAVAILABLE"))
        assertTrue(hint.contains("No actionable app or window"))
        assertTrue(hint.contains("ui_launch"))
        assertTrue(hint.contains("bounded ui_wait"))
        assertNull(missingTargetHint("UNSUPPORTED_UI"))
        assertNull(missingTargetHint("ROOT_UNAVAILABLE"))
        assertNull(missingTargetHint("TARGET_NOT_ALLOWLISTED"))
    }
}
