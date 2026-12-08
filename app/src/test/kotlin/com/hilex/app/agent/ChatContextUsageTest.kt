package com.hilex.app.agent

import com.hilex.feature.conversation.presentation.ChatContextBreakdown
import com.hilex.feature.conversation.presentation.ChatContextUsage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChatContextUsageTest {
    private val measured =
        ChatContextProjection.InputSample(
            snapshot = """{"transportIdentity":"endpoint","model":"a"}""",
            usage = """{"inputTokens":100,"cachedInputTokens":0}""",
            completed = true,
            summary = false,
            budgetRequest = """{"instructions":8,"history":120,"tools":6,"images":0,"windowSource":"provider"}""",
        )

    @Test fun newConversationStartsAtZeroWithoutTreatingMissingTelemetryAsZero() {
        assertEquals(0L, ChatContextUsage.emptyConversation().usedTokens)
        assertEquals("0%", ChatContextUsage.emptyConversation().percentageLabel)
        assertNull(ChatContextUsage().usedTokens)
        val failed = ChatContextProjection.InputSample("{}", null, false, false)
        assertNull(ChatContextProjection.select(sequenceOf(failed), "endpoint", "model").usedTokens)
    }

    @Test fun projectedSurfaceIncludesRetainedAnswerAndToolGrowthWithoutAddingBillingOutput() {
        val snapshot = """{"transportIdentity":"endpoint","model":"a"}"""
        val sample =
            ChatContextProjection.InputSample(
                snapshot,
                """{"inputTokens":1000,"outputTokens":9000}""",
                true,
                false,
                retainedGrowth = { 200 },
            )
        val usage = ChatContextProjection.select(sequenceOf(sample), "endpoint", "a")
        assertEquals(1000L, usage.inputTokens)
        assertEquals(1200L, usage.usedTokens)
        assertEquals(12L, usage.copy(windowTokens = 10000).percentage)
        val withoutGrowth = sample.copy(retainedGrowth = { null })
        assertEquals(1000L, ChatContextProjection.select(sequenceOf(withoutGrowth), "endpoint", "a").usedTokens)
        assertEquals(
            Long.MAX_VALUE,
            ChatContextProjection
                .select(
                    sequenceOf(sample.copy(retainedGrowth = { Long.MAX_VALUE })),
                    "endpoint",
                    "a",
                ).usedTokens,
        )
        assertNull(ChatContextProjection.select(sequenceOf(sample), "endpoint", "other").usedTokens)
    }

    @Test fun completedIntermediateRequestReplacesUsageWhileNextRequestIsPending() {
        val snapshot = """{"transportIdentity":"endpoint","model":"a"}"""
        val samples =
            sequenceOf(
                ChatContextProjection.InputSample(snapshot, null, false, false),
                ChatContextProjection.InputSample(snapshot, """{"inputTokens":9200}""", true, false),
                ChatContextProjection.InputSample(snapshot, """{"inputTokens":7474}""", true, false),
            )
        assertEquals(9200L, ChatContextProjection.select(samples, "endpoint", "a").inputTokens)
    }

    @Test fun pendingFailedAndDiscardedSummaryRequestsPreserveLastConfirmedInput() {
        val snapshot = """{"transportIdentity":"endpoint","model":"a"}"""
        val previous = ChatContextProjection.InputSample(snapshot, """{"inputTokens":7474}""", true, false)
        for (latest in listOf(
            ChatContextProjection.InputSample(snapshot, null, false, false),
            ChatContextProjection.InputSample(snapshot, """{"inputTokens":872}""", false, true),
            ChatContextProjection.InputSample(snapshot, """{"inputTokens":872}""", true, true),
        )) {
            val result = ChatContextProjection.select(sequenceOf(latest, previous), "endpoint", "a")
            assertEquals(7474L, result.inputTokens)
            assertEquals(false, result.estimatedAfterCompaction)
        }
    }

    @Test fun onlyCommittedSummaryChangesContextAndNextOrdinaryReplyReplacesEstimate() {
        val snapshot = """{"transportIdentity":"endpoint","model":"a"}"""
        val compacted = ChatContextProjection.InputSample(snapshot, """{"inputTokens":872}""", true, true, 2500)
        val result = ChatContextProjection.select(sequenceOf(compacted), "endpoint", "a")
        assertEquals(2500L, result.inputTokens)
        assertEquals(true, result.estimatedAfterCompaction)
        val next = ChatContextProjection.InputSample(snapshot, """{"inputTokens":3000}""", true, false)
        assertEquals(3000L, ChatContextProjection.select(sequenceOf(next, compacted), "endpoint", "a").inputTokens)
        assertNull(ChatContextProjection.select(sequenceOf(next, compacted), "endpoint", "other").inputTokens)
    }

    @Test fun detailsComeFromTheSelectedMeasurementOnly() {
        val skipped = measured.copy(retainedGrowth = { error("Unselected call loaded history") })
        val samples =
            sequenceOf(
                skipped.copy(usage = """{"cachedInputTokens":20}"""),
                skipped.copy(summary = true),
                skipped.copy(completed = false),
                measured,
                skipped,
            )
        val result = ChatContextProjection.select(samples, "endpoint", "a")
        assertEquals(ChatContextBreakdown(8, 120, 6, 0), result.breakdown)
        assertEquals(0L, result.cachedInputTokens)
        assertNull(result.windowSource)

        for (latest in listOf(
            skipped.copy(summary = true, committedEstimate = 30),
            skipped.copy(snapshot = """{"transportIdentity":"other","model":"a"}"""),
            measured.copy(usage = """{"inputTokens":10}""", budgetRequest = null),
        )) {
            val usage = ChatContextProjection.select(sequenceOf(latest, measured), "endpoint", "a")
            assertNull(usage.breakdown)
            assertNull(usage.cachedInputTokens)
            assertNull(usage.windowSource)
        }
    }

    @Test fun corruptDetailsPreserveIndependentMeasurements() {
        for (budget in listOf("broken", "{}", "[]")) {
            val sample = measured.copy(budgetRequest = budget)
            val result = ChatContextProjection.select(sequenceOf(sample), "endpoint", "a")
            assertEquals(100L, result.inputTokens)
            assertEquals(0L, result.cachedInputTokens)
            assertNull(result.breakdown)
            assertNull(result.windowSource)
        }
        for (invalid in listOf("null", "-1", "1.5", "{}", "\"0\"")) {
            val budget = requireNotNull(measured.budgetRequest).replace("\"images\":0", "\"images\":$invalid")
            val sample = measured.copy(budgetRequest = budget)
            val result = ChatContextProjection.select(sequenceOf(sample), "endpoint", "a")
            assertNull(result.breakdown)
            assertNull(result.windowSource)
        }
        val sample = measured.copy(usage = """{"inputTokens":10,"cachedInputTokens":11}""")
        val result = ChatContextProjection.select(sequenceOf(sample), "endpoint", "a")
        assertNull(result.cachedInputTokens)
        assertEquals(ChatContextBreakdown(8, 120, 6, 0), result.breakdown)
    }

    @Test fun missingOrInvalidTelemetryIsNotAnEmptyContext() {
        assertNull(ChatContextUsage().fraction)
        assertNull(ChatContextUsage(100, null).percentage)
        assertNull(ChatContextUsage(-1, 100).fraction)
        assertNull(ChatContextUsage(100, 0).fraction)
    }

    @Test fun overflowIsVisibleWhileRingRemainsBounded() {
        assertEquals(120L, ChatContextUsage(120, 100).percentage)
        assertEquals(1f, ChatContextUsage(120, 100).fraction)
        assertEquals(0f, ChatContextUsage(0, 100).fraction)
        assertEquals(85L, ChatContextUsage(8500, 10000).percentage)
    }

    @Test fun percentageLabelsRoundDownIncludingSmallNonzeroUsage() {
        assertEquals("0%", ChatContextUsage(500, 262144).percentageLabel)
        assertEquals("1%", ChatContextUsage(199, 10000).percentageLabel)
        assertEquals("0%", ChatContextUsage(0, 262144).percentageLabel)
        assertEquals("25%", ChatContextUsage(65536, 262144).percentageLabel)
        assertEquals("?", ChatContextUsage(null, 262144).percentageLabel)
        assertEquals("?", ChatContextUsage(500, null).percentageLabel)
    }

    @Test fun onlyMatchingModelAndEndpointCanSupplyUsage() {
        val snapshot = """{"transportIdentity":"https://example.test/v1","model":"a"}"""
        val usage = """{"inputTokens":85,"outputTokens":10}"""
        assertEquals(85L, ChatContextProjection.inputFor(snapshot, usage, "https://example.test/v1", "a"))
        assertNull(ChatContextProjection.inputFor(snapshot, usage, "https://other.test", "a"))
        assertNull(ChatContextProjection.inputFor(snapshot, usage, "https://example.test/v1", "b"))
        assertNull(ChatContextProjection.inputFor(snapshot, null, "https://example.test/v1", "a"))
        assertNull(ChatContextProjection.inputFor(snapshot, "{}", "https://example.test/v1", "a"))
        assertNull(ChatContextProjection.inputFor("broken", usage, "https://example.test/v1", "a"))
        assertNull(ChatContextProjection.inputFor(snapshot, """{"inputTokens":-1}""", "https://example.test/v1", "a"))
    }

    @Test fun timingOnlyRequestsDoNotEraseMeasuredInputFloor() {
        val snapshot = """{"transportIdentity":"endpoint","model":"a"}"""

        fun call(
            id: String,
            usage: String?,
            state: String = "COMPLETED",
        ) = com.hilex.core.storage.entity
            .ModelCallEntity(id, "turn", snapshot, state, usage, null)
        val measured = call("measured", """{"inputTokens":7474}""")
        val timing = call("timing", """{"clientObservation":{"durationMs":12,"summary":false}}""")
        val summary = call("summary", """{"inputTokens":9000}""").copy(summaryRequest = true)
        val failed = call("failed", """{"inputTokens":10000}""", "FAILED")
        assertEquals(
            7474L,
            ContextPressure.lastMeasuredInput(
                listOf(measured, timing, summary, failed),
                "endpoint",
                "a",
            ),
        )
        assertNull(ContextPressure.lastMeasuredInput(listOf(measured, timing), "other", "a"))
        assertEquals(
            0L,
            ContextPressure.lastMeasuredInput(
                listOf(measured, call("zero", """{"inputTokens":0}""")),
                "endpoint",
                "a",
            ),
        )
    }
}
