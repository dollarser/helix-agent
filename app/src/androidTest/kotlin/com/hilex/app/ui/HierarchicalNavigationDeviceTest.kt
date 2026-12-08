package com.hilex.app.ui

import android.view.KeyEvent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeRight
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.MainActivity
import com.hilex.app.provider.BuiltInModel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class HierarchicalNavigationDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Before fun prepareShell() = compose.resetDeterministicUiState()

    @Test fun drawerRequiresExplicitOpenAndUsesBoundedReadableWidth() {
        compose.onNodeWithTag("chat-composer").performTouchInput { swipeRight() }
        compose.onNodeWithTag("drawer-new-conversation").assertIsNotDisplayed()
        compose.onNodeWithTag("open-navigation").performClick()
        compose.onNodeWithTag("drawer-new-conversation").assertIsDisplayed()
        val width =
            compose
                .onNodeWithTag("drawer-panel")
                .getUnclippedBoundsInRoot()
                .let { (it.right - it.left).value }
        val screen =
            compose
                .onRoot()
                .getUnclippedBoundsInRoot()
                .let { (it.right - it.left).value }
        org.junit.Assert.assertEquals((screen * 0.86f).coerceAtMost(330f), width, 1f)
        compose.onNodeWithTag("drawer-search-conversations").assertDoesNotExist()
    }

    @Test fun closingDrawerRevealsHistoryWithoutTheOutgoingPage() {
        compose.onNodeWithTag("open-navigation").performClick()
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        try {
            compose.onNodeWithTag("drawer-all-conversations").performClick()
            compose.mainClock.advanceTimeBy(64)
            compose.onNodeWithTag("drawer-panel").assertIsDisplayed()
            compose.onNodeWithTag("chat-composer").assertDoesNotExist()
            compose.onNodeWithTag("chat-session-search-open").assertExists()
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    @Test fun drawerSectionSwitchDoesNotAccumulatePreviousSections() {
        compose.navigateTo("settings")
        compose.navigateTo("models")
        compose.onNodeWithTag("provider-group-USER_CONFIGURED").performClick()
        compose.onNodeWithTag("provider-add").assertIsDisplayed()
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.onNodeWithTag("chat-composer").assertIsDisplayed()
    }

    @Test fun drawerSectionSwitchPreservesComposerDraftWithoutSending() {
        compose.onNodeWithTag("chat-input").performTextInput("navigation draft")
        androidx.test.espresso.Espresso
            .closeSoftKeyboard()
        compose.navigateTo("models")
        compose.navigateTo("settings")
        compose.onNodeWithTag("screen-settings").assertIsDisplayed()
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.onNodeWithTag("chat-input").assertTextContains("navigation draft", substring = true)
    }

    @Test fun conversationScheduleDraftCanRebindAndCancelWithoutSavingOrChangingChat() {
        val container = compose.container()
        val scheduled = requireNotNull(container.scheduledAgents)
        val before = runBlocking { scheduled.rules.first() }
        val now = System.currentTimeMillis()
        val current = "schedule-source-$now"
        val other = "schedule-other-$now"
        listOf(current, other).forEach { id ->
            container.storage.sessions.create(id, "Result: $id", BuiltInModel.PROVIDER_ID, BuiltInModel.MODEL_ID, now)
        }
        container.chatService.openSession(current)
        compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) { container.chatService.screen.value.openSessionId == current }
        compose.onNodeWithTag("chat-conversation-details").performClick()
        compose.onNodeWithTag("chat-create-scheduled-task").performScrollTo().performClick()
        compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) { compose.onNodeWithTag("scheduled-editor").isDisplayed() }
        compose.onNodeWithTag("scheduled-session-picker").performScrollTo()
        compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) {
            compose
                .onAllNodes(hasTestTag("scheduled-session-picker") and hasText("Result: $current"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        compose.onNodeWithTag("scheduled-session-picker").performClick()
        compose.onNodeWithTag("scheduled-editor").performScrollToNode(hasTestTag("scheduled-session-$current"))
        compose.onNodeWithTag("scheduled-session-$current").assertIsSelected()
        compose.onNodeWithTag("scheduled-editor").performScrollToNode(hasTestTag("scheduled-session-$other"))
        compose.onNodeWithTag("scheduled-session-$other").performClick()
        compose.onNodeWithTag("scheduled-editor").performScrollToNode(hasTestTag("scheduled-session-picker"))
        compose.onNodeWithTag("scheduled-session-picker").assertTextContains("Result: $other")
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) { compose.onNodeWithTag("chat-composer").isDisplayed() }
        org.junit.Assert.assertEquals(current, container.chatService.screen.value.openSessionId)
        org.junit.Assert.assertEquals(before, runBlocking { scheduled.rules.first() })

        compose.navigateTo("reminders")
        compose.onNodeWithTag("scheduled-entry").performClick()
        compose.onNodeWithTag("scheduled-list").assertIsDisplayed()
    }

    @Test fun headerBackPopsSharedPermissionRoute() {
        compose.navigateTo(SETTINGS_SYSTEM_PERMISSIONS_ROUTE)
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("screen-permissions").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("permission-files").assertDoesNotExist()
        compose.onNodeWithTag("navigate-back").performClick()
        compose.onNodeWithTag("chat-composer").assertIsDisplayed()
    }

    @Test fun openDrawerConsumesBackWithoutClosingProviderCategory() {
        compose.navigateTo("models")
        compose.onNodeWithTag("provider-group-USER_CONFIGURED").performClick()
        compose.onNodeWithTag("open-navigation").performClick()
        compose.waitUntil(10_000) { compose.onNodeWithTag("drawer-new-conversation").isDisplayed() }
        compose.waitForIdle()
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.waitUntil(10_000) { compose.onNodeWithTag("provider-add").isDisplayed() }
        compose.onNodeWithTag("provider-add").assertIsDisplayed()
    }

    @Test fun templateDialogBackKeepsProviderCategoryOpen() {
        compose.navigateTo("models")
        compose.onNodeWithTag("provider-group-USER_CONFIGURED").performClick()
        compose.onNodeWithTag("provider-add").performClick()
        compose.onNodeWithTag("provider-template-picker").assertIsDisplayed()
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.onNodeWithTag("provider-template-picker").assertDoesNotExist()
        compose.onNodeWithTag("provider-add").assertIsDisplayed()
        compose.onNodeWithTag("provider-groups-back").assertDoesNotExist()
        compose.onNodeWithTag("provider-group-USER_CONFIGURED").assertIsDisplayed()
    }
}
