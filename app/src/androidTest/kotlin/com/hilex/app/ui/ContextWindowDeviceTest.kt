package com.hilex.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.feature.conversation.R
import com.hilex.feature.conversation.presentation.ChatContextBreakdown
import com.hilex.feature.conversation.presentation.ChatContextUsage
import com.hilex.feature.conversation.presentation.ContextWindowIndicator
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ContextWindowDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test fun unknownUsageAndPressureAreDistinctAndInspectable() {
        val usage = mutableStateOf(ChatContextUsage())
        compose.setContent { MaterialTheme { ContextWindowIndicator(usage.value) } }
        compose
            .onNodeWithTag("chat-context-window")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ProgressBarRangeInfo))
        compose.onNodeWithText("?").assertIsDisplayed()
        compose.onNodeWithTag("chat-context-window").performClick()
        compose.onNodeWithTag("chat-context-usage-details").assertIsDisplayed()
        compose.onNodeWithText(text(R.string.chat_context_usage_unknown)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.chat_context_remaining)).assertDoesNotExist()
        compose.runOnIdle { usage.value = ChatContextUsage.emptyConversation() }
        compose.onNodeWithText(text(R.string.chat_context_empty)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("chat-context-details-close").performClick()
        compose.runOnIdle { usage.value = ChatContextUsage(500, 262144) }
        compose.onNodeWithText("0%").assertIsDisplayed()
        compose.runOnIdle { usage.value = ChatContextUsage(8500, 10000) }
        compose.onNodeWithText("85%").assertIsDisplayed()
        compose.onNodeWithTag("chat-context-window").performClick()
        compose
            .onNodeWithTag(
                "chat-context-usage-details",
            ).assertIsDisplayed()
            .assertTextContains("8500", substring = true)
    }

    @Test fun compactRingKeepsPercentageReadableAndTouchTargetUsableAtLargeFonts() {
        val scale = mutableStateOf(1f)
        val usage = mutableStateOf(ChatContextUsage(8000, 10000))
        compose.setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, scale.value)) {
                MaterialTheme { ContextWindowIndicator(usage.value) }
            }
        }
        val small = compose.onNodeWithTag("chat-context-ring", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue("Default circle is compact", (small.right - small.left).value <= 30f)
        val target = compose.onNodeWithTag("chat-context-window").getUnclippedBoundsInRoot()
        assertTrue("Keep accessible touch target", (target.bottom - target.top).value >= 48f)
        compose.runOnIdle {
            scale.value = 1.8f
            usage.value = ChatContextUsage(10000, 10000, estimatedAfterCompaction = true)
        }
        val ring = compose.onNodeWithTag("chat-context-ring", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val label = compose.onNodeWithText("100%", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue("Full percentage fits ring", label.left >= ring.left && label.right <= ring.right)
        compose.onNodeWithTag("chat-context-window").performClick()
        compose
            .onNodeWithTag(
                "chat-context-usage-details",
            ).assertIsDisplayed()
            .assertTextContains("10000", substring = true)
        compose.onNodeWithText(text(R.string.chat_context_compacted)).performScrollTo().assertIsDisplayed()
    }

    @Test fun estimatesUseWholeWindowAndCacheIsPartOfMeasuredInput() {
        val usage =
            ChatContextUsage(
                inputTokens = 500,
                windowTokens = 1000,
                projectedTokens = 600,
                breakdown = ChatContextBreakdown(instructions = 50, history = 250, tools = 70, images = 30),
                cachedInputTokens = 200,
                windowSource = "manual",
            )
        compose.setContent { MaterialTheme { ContextWindowIndicator(usage) } }
        compose.onNodeWithTag("chat-context-window").performClick()
        compose.onNodeWithText(text(R.string.chat_context_percent_used, "60%")).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.chat_context_measured, "500")).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(text(R.string.chat_context_cached, "200")).performScrollTo().assertIsDisplayed()
        assertPortion(R.string.chat_context_history, "250", "25%")
        assertPortion(R.string.chat_context_instructions, "50", "5%")
        assertPortion(R.string.chat_context_tools, "70", "7%")
        assertPortion(R.string.chat_context_images, "30", "3%")
        assertPortion(R.string.chat_context_gap, "100", "10%")
        assertPortion(R.string.chat_context_growth, "100", "10%")
        assertPortion(R.string.chat_context_remaining, "400", "40%")
        compose.onNodeWithText(text(R.string.chat_context_manual)).performScrollTo().assertIsDisplayed()
    }

    @Test fun estimatesAboveMeasurementKeepActualRemainingCapacity() {
        val usage = ChatContextUsage(20, 100, breakdown = ChatContextBreakdown(10, 40, 0, 0))
        compose.setContent { MaterialTheme { ContextWindowIndicator(usage) } }
        compose.onNodeWithTag("chat-context-window").performClick()
        compose.onNodeWithText(text(R.string.chat_context_excess)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(text(R.string.chat_context_gap)).assertDoesNotExist()
        assertPortion(R.string.chat_context_remaining, "≤80", "≤80%")
    }

    private fun assertPortion(
        label: Int,
        amount: String,
        percent: String,
    ) {
        compose
            .onNodeWithText(text(label))
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains(text(R.string.chat_context_portion, amount, percent))
    }

    private fun text(
        resource: Int,
        vararg args: String,
    ): String = InstrumentationRegistry.getInstrumentation().targetContext.getString(resource, *args)
}
