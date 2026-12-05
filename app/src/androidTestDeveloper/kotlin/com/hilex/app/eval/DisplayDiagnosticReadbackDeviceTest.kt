package com.hilex.app.eval

import android.os.Bundle
import android.os.Process
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.MainActivity
import com.hilex.app.ui.SETTINGS_AUDIT_ROUTE
import com.hilex.app.ui.navigateTo
import com.hilex.app.ui.resetDeterministicUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class DisplayDiagnosticReadbackDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun persistedEventsAppearInOriginalInstanceOrder() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue("Needs producer instrumentation", args.containsKey("helixDisplayOwner"))
        val owner = requireNotNull(args.getString("helixDisplayOwner"))
        check(Process.myPid() != requireNotNull(args.getString("helixProducerPid")).toInt())
        compose.resetDeterministicUiState()
        compose.navigateTo(SETTINGS_AUDIT_ROUTE)
        compose.onNodeWithTag("log-search-query").performTextReplacement(owner)
        val firstResult = hasTestTag("log-entry-0") and hasAnyDescendant(hasText(owner, substring = true))
        compose.waitUntil(10_000) {
            compose.onAllNodes(firstResult, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        val events = readEventRows(owner)
        val active = events.indexOf("display.ACTIVE")
        val invalid = events.indexOf("owner_invalid.grant_missing")
        val firstLoss =
            events.indexOfFirst {
                it in
                    setOf(
                        "display.RELEASED",
                        "display.CONNECTION_LOST",
                        "display.RELEASE_UNKNOWN",
                        "display.UNKNOWN",
                        "display.UNAVAILABLE",
                    )
            }
        assertTrue("No active display before loss: $events", active >= 0 && firstLoss > active)
        when (args.getString("helixDisplayScenario")) {
            "release" -> {
                assertEquals("display.RELEASED", events[firstLoss])
                assertTrue("Grant must be lost before release: $events", invalid in (active + 1) until firstLoss)
            }

            "disconnect" -> {
                assertEquals("display.CONNECTION_LOST", events[firstLoss])
                assertTrue("Disconnect must precede cleanup: $events", invalid == -1 || firstLoss < invalid)
            }

            else -> {
                error("Expected release or disconnect")
            }
        }
        InstrumentationRegistry.getInstrumentation().sendStatus(
            0,
            Bundle().apply {
                putString(
                    "stream",
                    "DISPLAY_UI_READBACK=$owner;pid=${Process.myPid()};events=${events.joinToString(",")}\n",
                )
            },
        )
    }

    private fun readEventRows(owner: String): List<String> {
        val events = mutableListOf<String>()
        val ownerToken = Regex("(?<![\\w-])${Regex.escape(owner)}(?![\\w-])")
        val list = compose.onNodeWithTag("log-search-list")
        val eventKey = Regex("(?:display|owner_invalid|preview|overlay_closed)\\.[A-Za-z_]+")
        while (true) {
            val tag = "log-entry-${events.size}"
            if (compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()) {
                val text =
                    compose
                        .onAllNodes(hasAnyAncestor(hasTestTag(tag)), useUnmergedTree = true)
                        .fetchSemanticsNodes()
                        .flatMap { node ->
                            node.config
                                .getOrNull(SemanticsProperties.Text)
                                .orEmpty()
                                .map { it.text }
                        }
                assertTrue("$tag is not from $owner: $text", text.any(ownerToken::containsMatchIn))
                events += text.single { eventKey.matches(it) }
            } else {
                val range = list.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
                if (range.value() >= range.maxValue()) return events
                val before = range.value()
                val page = list.fetchSemanticsNode().boundsInRoot.height / 2f
                list.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, page) }
                compose.waitForIdle()
                check(list.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value() > before)
            }
        }
    }
}
