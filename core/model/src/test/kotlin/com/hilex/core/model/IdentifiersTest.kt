package com.hilex.core.model

import org.junit.Assert.assertEquals
import org.junit.Test

private data class IdFactory(
    val kind: String,
    val create: (String) -> Any,
)

private val ID_FACTORIES: List<IdFactory> =
    listOf(
        IdFactory("sessionId") { SessionId(it) },
        IdFactory("turnId") { TurnId(it) },
        IdFactory("modelCallId") { ModelCallId(it) },
        IdFactory("toolCallId") { ToolCallId(it) },
        IdFactory("approvalId") { ApprovalId(it) },
        IdFactory("executionId") { ExecutionId(it) },
        IdFactory("providerId") { ProviderId(it) },
        IdFactory("planId") { PlanId(it) },
        IdFactory("goalId") { GoalId(it) },
        IdFactory("mcpServerId") { McpServerId(it) },
        IdFactory("skillId") { SkillId(it) },
        IdFactory("executionTargetId") { ExecutionTargetId(it) },
        IdFactory("correlationId") { CorrelationId(it) },
    )

class IdentifiersTest {
    @Test
    fun allIdTypesArePresent() {
        assertEquals(13, ID_FACTORIES.size)
    }

    @Test
    fun allIdTypesAcceptValidValues() {
        val validValues = listOf("a", "abc-123_456", "A0_Z", "id-99", "a".repeat(64))
        for (factory in ID_FACTORIES) {
            for (value in validValues) {
                val id = factory.create(value)
                assertEquals("${factory.kind} toString", value, id.toString())
                assertEquals("${factory.kind} equality", factory.create(value), id)
                assertEquals("${factory.kind} hashCode", factory.create(value).hashCode(), id.hashCode())
            }
        }
    }

    @Test
    fun allIdTypesRejectInvalidValues() {
        val invalidValues =
            mapOf(
                "empty" to "",
                "too long" to "a".repeat(65),
                "space" to "a b",
                "path slash" to "a/b",
                "backslash" to "a" + '\\' + "b",
                "newline" to "a" + '\n' + "b",
                "carriage return" to "a" + '\r' + "b",
                "tab" to "a" + '\t' + "b",
                "colon" to "a:b",
                "dot" to "a.b",
                "unicode" to "café",
                "symbol" to "a#b",
            )
        for (factory in ID_FACTORIES) {
            for ((label, value) in invalidValues) {
                assertThrows<IllegalArgumentException>("${factory.kind} accepts $label value") {
                    factory.create(value)
                }
            }
        }
    }

    @Test
    fun idTypesAreDistinctFromEachOther() {
        val turn: Any = TurnId("same-value")
        val execution: Any = ExecutionId("same-value")
        org.junit.Assert.assertNotEquals(turn, execution)
    }
}
