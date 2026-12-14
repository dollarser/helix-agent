package com.hilex.extensions.mobileuse.tools

import com.hilex.extensions.mobileuse.automation.AutomationDisplayIssue
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutomationTargetHintTest {
    @Test fun observedBackgroundEvidenceIsDistinctFromDisplayPreflight() {
        val evidence =
            mapOf(
                AutomationDisplayIssue.SCOPED_WINDOW_UNCONFIRMED to "scoped read",
                AutomationDisplayIssue.NO_VISIBLE_APP_WINDOW_OR_TASK to "No app window or visible task",
                AutomationDisplayIssue.MULTIPLE_VISIBLE_TASKS to "no unique target",
                AutomationDisplayIssue.TASK_METADATA_UNAVAILABLE to "metadata could not be read",
            )
        for ((reason, fact) in evidence) {
            val hint = requireNotNull(missingTargetHint("TARGET_UNAVAILABLE", true, reason))
            assertTrue(hint.contains(fact))
            assertTrue(hint.contains("owned background display"))
            assertTrue(hint.length <= 512)
        }
        for (status in backgroundPreflightStatuses) {
            val hint = requireNotNull(missingTargetHint(status, true))
            assertFalse(hint.contains("mobile_launch"))
            assertTrue(hint.contains("cannot fix"))
        }
    }

    @Test fun emptyTaskScreenReportsAMissingObjectWithAnActionableNextStep() {
        val hint = requireNotNull(missingTargetHint("TARGET_UNAVAILABLE"))
        assertTrue(hint.contains("No actionable app or window"))
        assertTrue(hint.contains("mobile_launch"))
        assertTrue(hint.contains("bounded mobile_wait"))
        assertTrue(hint.contains("authorized app"))
        assertTrue(hint.contains("close/status-only"))
        assertNull(missingTargetHint("UNSUPPORTED_UI"))
        assertNull(missingTargetHint("ROOT_UNAVAILABLE"))
        assertNull(missingTargetHint("TARGET_NOT_ALLOWLISTED"))
    }
}
