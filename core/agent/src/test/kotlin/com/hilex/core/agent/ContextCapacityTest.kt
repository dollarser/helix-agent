package com.hilex.core.agent

import com.hilex.core.agent.ContextCapacity
import com.hilex.core.agent.ModelInputEstimate
import com.hilex.core.agent.TokenEstimator
import com.hilex.core.agent.TurnContextRequest
import com.hilex.provider.api.ProviderContextSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ContextCapacityTest {
    @Test fun continuationCountsAssembledSystemPromptOnceAndPreservesHistory() {
        val system =
            com.hilex.core.model
                .ModelMessage(com.hilex.core.model.ModelRole.SYSTEM, "policy ".repeat(200))
        val history = listOf(system)
        val request = TurnContextRequest("fixture", history, emptyList(), 100, com.hilex.core.model.ReasoningEffort.OFF)
        val text = "Continue the original task"
        val next =
            request.copy(
                messages =
                    history +
                        com.hilex.core.model
                            .ModelMessage(com.hilex.core.model.ModelRole.USER, text),
            )
        val settings = ProviderContextSettings(manualWindow = 1024)
        val projected = ContextCapacity.projectRequest(next.copy(maxOutputTokens = 512), settings)
        assertEquals(256L, projected.maxOutputTokens)
        assertEquals(listOf(system) + next.messages.last(), projected.messages)
        assertEquals(history, request.messages)
        assertNull(ContextCapacity.requestFailure(projected, maxOf(projected.inputTokens(), 768), settings.window))
        assertEquals("CONTEXT_WINDOW_LIMIT", ContextCapacity.requestFailure(projected, 769, settings.window))
    }

    @Test fun inputTriggerIsIndependentOfOutputUntilTheHardWindowIsExceeded() {
        val settings = ProviderContextSettings(manualWindow = 200_000)
        val request =
            TurnContextRequest("fixture", emptyList(), emptyList(), 16_384, com.hilex.core.model.ReasoningEffort.OFF)
        for (output in listOf(1024L, 16_384L)) {
            val bounded = request.copy(maxOutputTokens = output)
            assertEquals(false, ContextCapacity.shouldCompact(bounded, settings, Long.MAX_VALUE, 159_999))
            assertEquals(true, ContextCapacity.shouldCompact(bounded, settings, Long.MAX_VALUE, 160_000))
        }
        val highTrigger = settings.copy(triggerPercent = 95)
        assertEquals(false, ContextCapacity.shouldCompact(request, highTrigger, Long.MAX_VALUE, 183_616))
        assertEquals(true, ContextCapacity.shouldCompact(request, highTrigger, Long.MAX_VALUE, 183_617))
    }

    @Test fun continuationIncludesNewInputInTheMessageLimit() {
        val history =
            List(512) {
                com.hilex.core.model
                    .ModelMessage(com.hilex.core.model.ModelRole.USER, "message")
            }
        val request = TurnContextRequest("fixture", history, emptyList(), 100, com.hilex.core.model.ReasoningEffort.OFF)
        val next = request.copy(messages = history + history.last().copy(text = "next"))
        val projected = ContextCapacity.projectRequest(next, ProviderContextSettings())
        assertEquals(
            "CONTEXT_MESSAGE_LIMIT",
            ContextCapacity.requestFailure(projected, projected.inputTokens(), 100000),
        )
    }

    @Test fun inputOutputAndMessageLimitsAreDistinctAndDoNotOverflow() {
        assertNull(ContextCapacity.failure(512, 900, 100, 900, 1000))
        assertEquals("CONTEXT_MESSAGE_LIMIT", ContextCapacity.failure(513, 900, 100, 900, 1000))
        assertEquals("INPUT_TOKEN_LIMIT", ContextCapacity.failure(512, 901, 100, 900, 1000))
        assertEquals("CONTEXT_WINDOW_LIMIT", ContextCapacity.failure(512, 900, 101, 900, 1000))
        assertEquals(
            "CONTEXT_WINDOW_LIMIT",
            ContextCapacity.failure(1, Long.MAX_VALUE, 1, Long.MAX_VALUE, Long.MAX_VALUE),
        )
    }

    @Test fun summaryAdmissionUsesFullSummaryOutputAndMeasuredScale() {
        val request =
            com.hilex.core.model.ModelRequest(
                "fixture",
                listOf(
                    com.hilex.core.model
                        .ModelMessage(com.hilex.core.model.ModelRole.USER, "a".repeat(800)),
                ),
                maxOutputTokens = 256,
            )
        val estimate = ModelInputEstimate.of(request).total
        assertNull(ContextCapacity.forSummary(request, estimate, estimate, 1024))
        assertNull(
            ContextCapacity.forSummary(
                request,
                estimate,
                estimate,
                1024,
            ),
        )
        assertEquals(
            "CONTEXT_WINDOW_LIMIT",
            ContextCapacity.forSummary(request, estimate * 10, estimate, 1024),
        )
        assertEquals(
            "CONTEXT_WINDOW_LIMIT",
            ContextCapacity.forSummary(request.copy(maxOutputTokens = 1000), estimate, estimate, 1024),
        )
    }

    @Test fun utf8CountingMatchesJvmIncludingUnpairedSurrogates() {
        val samples =
            listOf("", "ascii", "\u4e2d\u6587", "\uD83D\uDE00", "\uD800", "\uDC00", "\uD800x\uDC00") +
                (0..65535).chunked(257).map { codes -> codes.map(Int::toChar).joinToString("") }
        samples.forEach { assertEquals(it.toByteArray(Charsets.UTF_8).size.toLong(), TokenEstimator.utf8Bytes(it)) }
    }

    @Test fun fallbackAndManualWindowsAreNotReportedAsProviderFacts() {
        assertEquals("fallback", ProviderContextSettings().windowSource)
        assertEquals("manual", ProviderContextSettings(manualWindow = 8192, serverWindow = 32000).windowSource)
        assertEquals("provider", ProviderContextSettings(manualWindow = 32000, serverWindow = 8192).windowSource)
    }
}
