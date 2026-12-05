package com.hilex.app.ui

import android.content.Context
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.AppContainer
import com.hilex.app.HelixApplication
import com.hilex.app.language.AppLanguage
import com.hilex.app.language.AppLanguageStore
import com.hilex.core.model.ProviderProvisioningKind
import com.hilex.core.model.SafetyProfile
import kotlinx.coroutines.runBlocking

/* Shared instrumented UI helpers: reset only fixture navigation and first-launch state.
 * Capability identity is fixed by the build channel and is never reset by a test. */

/** IO-backed UI projections wait up to ten seconds, returning as soon as state arrives; not a latency SLA. */
internal const val ASYNC_UI_TIMEOUT_MILLIS = 10_000L

/** The production container of the running app (instrumentation runs in-app). */
fun AndroidComposeTestRule<*, *>.container(): AppContainer = (activity.application as HelixApplication).appContainer

/**
 * Re-arms the first-launch gate, recreates the
 * activity, and waits for the new composition. Because the gate is re-armed,
 * the fresh composition shows the notice over the shell — the helper
 * dismisses it so tests land on a deterministic, gate-free shell (the
 * FirstLaunchNoticeTest exercises the gate itself and does not use this).
 */
fun AndroidComposeTestRule<*, *>.resetDeterministicUiState() {
    waitForIdle()
    val container = container()
    container.firstLaunch.reset()
    // Conversation-first fixture: every UI test starts from a fresh ephemeral conversation.
    // History/search tests must explicitly navigate to their secondary routes.
    // Keep the reset in one UI turn so Conversation's null-session effect cannot interleave.
    runOnUiThread {
        container.chatService.closeSession()
        container.chatService.newUnassignedDraft()
    }
    waitUntil(10_000) { container.chatService.screen.value.isDraft }
    runOnUiThread { activity.recreate() }
    waitForIdle()
    dismissFirstLaunchIfNeeded()
    waitUntil(10_000) {
        container.chatService.screen.value.openSessionId != null &&
            onAllNodesWithTag("chat-header").fetchSemanticsNodes().isNotEmpty()
    }
}

/** Dismisses the first-launch notice when it is on screen (idempotent). */
fun AndroidComposeTestRule<*, *>.dismissFirstLaunchIfNeeded() {
    if (onAllNodesWithTag("first-launch-continue").fetchSemanticsNodes().isNotEmpty()) {
        onNodeWithTag("first-launch-continue").performScrollTo().performClick()
        waitForIdle()
    }
    if (onAllNodesWithTag("startup-permissions-continue").fetchSemanticsNodes().isNotEmpty()) {
        onNodeWithTag("startup-permissions-continue").performClick()
        waitForIdle()
    }
}

/**
 * Deletes editable provider configurations while retaining Runtime-managed and bundled rows.
 * [ProviderService.delete] also prunes their secrets, statuses and bindings; the
 * test thread waits for each suspend Room/Keystore operation to finish.
 */
fun deleteEditableProviders(container: AppContainer) {
    runBlocking {
        container.providerService.rows.value
            .filterNot { it.managedExternally || it.bundled }
            .forEach { row -> container.providerService.delete(row.id) }
    }
}

/** Selects a control in the editable fixture row, excluding retained subscription rows. */
fun editableProviderTag(tag: String) = hasTestTag(tag) and editableProviderRow()

fun editableProviderText(text: String) = hasText(text, substring = true) and editableProviderRow()

private fun editableProviderRow(): androidx.compose.ui.test.SemanticsMatcher {
    val application =
        InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as HelixApplication
    // These end-to-end fixtures delete prior editable services, then create exactly one.
    // Resolve that durable identity rather than matching a shared action or localized label.
    val fixtures =
        application.appContainer.providerService.rows.value.filter {
            !it.bundled && !it.managedExternally && it.provisioning == ProviderProvisioningKind.USER_CONFIGURED
        }
    check(fixtures.size == 1) { "Expected one editable provider fixture, found ${fixtures.size}" }
    val fixtureId = fixtures.single().id
    return hasAnyAncestor(
        hasTestTag("provider-row") and hasAnyDescendant(hasTestTag("provider-manage-models-$fixtureId")),
    )
}

/** Navigates through the production IA. Secondary routes must be reached through their landing. */
fun AndroidComposeTestRule<*, *>.navigateTo(route: String) {
    if (route == "git") {
        navigatePrimary("sessions")
        onNodeWithTag("chat-conversation-details").performClick()
        onNodeWithTag("session-git-open").performScrollTo().performClick()
        waitForIdle()
        return
    }
    if (route in setOf(CONVERSATION_HISTORY_ROUTE, CONVERSATION_SEARCH_ROUTE, PROJECT_MANAGEMENT_ROUTE)) {
        navigatePrimary("sessions")
        openTestNavigation()
        waitForIdle()
        onNodeWithTag("drawer-all-conversations").performScrollTo().performClick()
        waitForIdle()
        if (route == PROJECT_MANAGEMENT_ROUTE) {
            waitUntil(
                ASYNC_UI_TIMEOUT_MILLIS,
            ) { onAllNodesWithTag("chat-session-list").fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag("chat-session-list").performScrollToNode(hasTestTag("history-manage-projects"))
            onNodeWithTag("history-manage-projects").performClick()
            waitForIdle()
        } else if (route == CONVERSATION_SEARCH_ROUTE) {
            onNodeWithTag("chat-session-search-field").performClick()
        }
        return
    }
    val path =
        when (route) {
            SETUP_READINESS_ROUTE, "setup" -> {
                SETTINGS_AUDIT_ROUTE to listOf("log-more", "log-maintenance", "diagnostics-open-readiness")
            }

            SETUP_CAPABILITIES_ROUTE -> {
                SETTINGS_AUDIT_ROUTE to listOf("log-more", "log-maintenance", "diagnostics-open-capabilities")
            }

            else -> {
                route to emptyList()
            }
        }
    navigatePrimary(path.first)
    path.second.forEach { tag ->
        val node = onNodeWithTag(tag)
        if (tag != "log-more" && tag != "log-maintenance") node.performScrollTo()
        node.performClick()
        waitForIdle()
    }
}

private fun AndroidComposeTestRule<*, *>.navigatePrimary(route: String) {
    repeat(4) {
        if (permanentTestNavigation()) return@repeat
        if (onAllNodesWithTag("open-navigation").fetchSemanticsNodes().isNotEmpty()) return@repeat
        if (onAllNodesWithTag("navigate-back").fetchSemanticsNodes().isNotEmpty()) {
            onNodeWithTag("navigate-back").performClick()
            waitForIdle()
        }
    }
    openTestNavigation()
    waitForIdle()
    if (route == "sessions") {
        val currentTag = "drawer-current-conversation"
        if (onAllNodesWithTag(currentTag).fetchSemanticsNodes().isNotEmpty()) {
            onNodeWithTag(currentTag).performScrollTo().performClick()
        } else {
            onNodeWithTag("drawer-new-conversation").performScrollTo().performClick()
        }
        waitUntil(10_000) { onAllNodesWithTag("chat-header").fetchSemanticsNodes().isNotEmpty() }
        return
    }
    val destinationTag = "navigation-$route"
    val groupTag = drawerGroupForRoute(route)
    if (groupTag != null && onAllNodesWithTag(destinationTag).fetchSemanticsNodes().isEmpty()) {
        if (groupTag == "navigation-group-settings") {
            onNodeWithTag(groupTag).performClick()
        } else {
            onNodeWithTag(groupTag).performScrollTo().performClick()
        }
        waitForIdle()
    }
    if (moreToolEntries.any { it.route == route }) {
        onNodeWithTag("navigation-more-tools").performScrollTo().performClick()
    }
    onNodeWithTag(destinationTag).performScrollTo().performClick()
    if (permanentTestNavigation()) {
        waitForIdle()
        return
    }
    waitUntil(10_000) {
        onAllNodesWithTag(destinationTag).fetchSemanticsNodes().isEmpty() ||
            !onNodeWithTag(destinationTag).isDisplayed()
    }
}

private fun AndroidComposeTestRule<*, *>.permanentTestNavigation(): Boolean =
    activity.resources.configuration.let { permanentNavigation(it.screenWidthDp, it.screenHeightDp, it.fontScale) }

private fun AndroidComposeTestRule<*, *>.openTestNavigation() {
    if (!permanentTestNavigation()) onNodeWithTag("open-navigation").performClick()
}

private fun drawerGroupForRoute(route: String): String? =
    when (route) {
        "git", "knowledge", "reminders" -> "navigation-group-work"
        "tasks", "artifacts" -> "navigation-group-settings"
        SETTINGS_STORAGE_ROUTE, SETTINGS_AUDIT_ROUTE -> "navigation-group-settings"
        "files", "browser", "terminal" -> "navigation-group-tools"
        else -> if (route == "settings" || route.startsWith("settings/")) "navigation-group-settings" else null
    }

/**
 * HXA-069: a zh-CN [Context] for the locale-deterministic UI fixtures. The headless
 * `createComposeRule()` composes in the app context's locale — en-US on an English-locale
 * emulator, because [HelixApplication] is instantiated before the runner's ZH_CN pin takes
 * effect. These fixtures assert the app's canonical Chinese-first copy, so they compose inside
 * a zh-CN `LocalContext` (the same createConfigurationContext primitive the app applies via
 * AppLanguageStore.wrapForLocale) to stay independent of the device locale.
 */
fun canonicalZhContext(): Context =
    AppLanguageStore.wrapForLocale(
        InstrumentationRegistry.getInstrumentation().targetContext.applicationContext,
        AppLanguageStore.localeListFor(AppLanguage.ZH_CN),
    )
