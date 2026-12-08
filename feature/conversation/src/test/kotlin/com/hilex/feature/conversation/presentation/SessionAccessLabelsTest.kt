package com.hilex.feature.conversation.presentation

import com.hilex.ui.shared.UiLabels
import org.junit.Assert.assertEquals
import org.junit.Test

class SessionAccessLabelsTest {
    private val first = SessionRowUi("first", "Travel", 1_700_000_000_000L, false, null, null)
    private val second = first.copy(id = "second")

    @Test fun duplicateTargetsPreferCreationTimeThenProviderOverIdentity() {
        val later = second.copy(createdAt = first.createdAt + 120_000L)
        assertEquals("Travel\n${UiLabels.formatTime(later.createdAt)}", labels(first, later)[second.id])
        val provider = second.copy(providerName = "Local server")
        val caption = "Travel\n${UiLabels.formatTime(first.createdAt)}"
        assertEquals("$caption · Local server", labels(first, provider)[second.id])
        assertEquals("Travel\n${UiLabels.formatTime(first.createdAt)}\nsecond", labels(first, second)[second.id])
    }

    @Test fun missingTargetsRetainRevocationIdentityWithoutInventingCatalogFacts() {
        val missing = SessionAccessSelection("missing", true, false)
        val grants = listOf(missing, missing.copy(targetSessionId = "other"))
        assertEquals(mapOf("missing" to "Unavailable"), labels(grants = listOf(missing)))
        val expected = mapOf("missing" to "Unavailable\nmissing", "other" to "Unavailable\nother")
        assertEquals(expected, labels(grants = grants))
        assertEquals(mapOf("first" to "Untitled"), labels(first.copy(title = ""), first.copy(id = "source")))
    }

    private fun labels(
        vararg targets: SessionRowUi,
        grants: List<SessionAccessSelection> = emptyList(),
    ) = sessionAccessLabels("source", targets.toList(), grants, "Untitled", "Unavailable")
}
