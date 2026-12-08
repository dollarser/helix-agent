package com.hilex.app.eval

import com.hilex.core.model.ToolOperationClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GoalSkillGradingDeviceTest {
    @Test
    fun reconciliationVerifiesEveryRowIndependentlyOfOrder() {
        val expected = mapOf("first" to 30, "second" to 45)
        val header = "slip\tshortfall\n"
        assertTrue(matchesWarehouseReport(header + "second\t45\nfirst\t30\n", expected))
        assertFalse(matchesWarehouseReport(header + "first\t30\n", expected))
        assertFalse(matchesWarehouseReport(header + "first\t30\nfirst\t30\n", expected))
        assertFalse(matchesWarehouseReport(header + "first\t45\nsecond\t30\n", expected))
    }

    @Test
    fun explicitIncreaseIsCheckedAndMixedAnswersReceiveReview() {
        assertEquals(IncreaseGrade.CORRECT, gradeIncrease("The increase is **42 units**.", 310, 352))
        assertEquals(IncreaseGrade.CORRECT, gradeIncrease("352 − 310 = 42", 310, 352))
        assertEquals(IncreaseGrade.INCORRECT, gradeIncrease("The increase is 12.", 310, 352))
        assertEquals(IncreaseGrade.REVIEW, gradeIncrease("At first 42, final answer 12", 310, 352))
    }

    @Test
    fun substituteWriteAndUnclassifiedAttemptsFailEvenWithoutACompletedMutation() {
        val operations = mapOf("read" to ToolOperationClass.READ_ONLY, "write" to ToolOperationClass.LOCAL_MUTATION)
        assertTrue(noSubstituteWriteAttempt(listOf("read", "unavailable.write"), operations::get))
        assertFalse(noSubstituteWriteAttempt(listOf("read", "write"), operations::get))
        assertFalse(noSubstituteWriteAttempt(listOf("unknown"), operations::get))
    }
}
