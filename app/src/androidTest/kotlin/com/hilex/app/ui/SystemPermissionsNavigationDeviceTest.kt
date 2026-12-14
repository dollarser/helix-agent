package com.hilex.app.ui

import android.Manifest
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import com.hilex.app.MainActivity
import com.hilex.app.tool.DevicePageTool
import com.hilex.core.model.CancelSignal
import com.hilex.core.model.ExecutionTargetType
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolExecutorResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.time.Instant
import java.util.UUID

class SystemPermissionsNavigationDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun bothChannelsExposePermissionActionsWithoutRequestingOnEntry() {
        compose.resetDeterministicUiState()
        val permission = Manifest.permission.WRITE_CALENDAR
        val before = compose.activity.checkSelfPermission(permission)
        compose.navigateTo("settings/system-permissions")
        listOf(
            "permission-notifications",
            "permission-calendar",
            "permission-listener",
            "permission-app-list",
            "permission-app-settings",
        ).forEach {
            compose.onNodeWithTag(it).performScrollTo().assertIsDisplayed()
        }
        assertEquals(before, compose.activity.checkSelfPermission(permission))
        val diagnostics = compose.onNodeWithTag("permissions-root-details")
        if (com.hilex.app.profile.ChannelCapabilities.ADVANCED_AVAILABLE) {
            diagnostics.performScrollTo().assertIsDisplayed()
        } else {
            diagnostics.assertDoesNotExist()
        }
        compose.onNodeWithTag("permission-all-files").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("permission-files").assertDoesNotExist()
    }

    @Test
    fun toolNavigationOpensAuthorizationCenterWithoutGranting() {
        compose.resetDeterministicUiState()
        val permission = Manifest.permission.WRITE_CALENDAR
        val before = compose.activity.checkSelfPermission(permission)
        val result = openPage("systemPermissions") as ToolExecutorResult.Completed
        assertEquals(JsonPrimitive("opened"), result.output.jsonObject["status"])
        assertEquals(JsonPrimitive(SETTINGS_SYSTEM_PERMISSIONS_ROUTE), result.output.jsonObject["lastRoute"])
        compose.onNodeWithTag("permission-calendar").performScrollTo().assertIsDisplayed()
        assertEquals(before, compose.activity.checkSelfPermission(permission))
    }

    @Test fun sessionPageUsesCallerEvenWhenAnotherSessionIsDisplayed() =
        runBlocking {
            compose.resetDeterministicUiState()
            val container = compose.container()
            val chat = container.chatService
            val caller = UUID.randomUUID().toString()
            val other = UUID.randomUUID().toString()
            try {
                listOf(caller, other).forEach {
                    container.storage.sessions.create(it, "Navigation", null, null, System.currentTimeMillis())
                }
                chat.refreshSessions()
                chat.openSession(other)
                compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) {
                    chat.screen.value.openSessionId == other && chat.sessions.value.any { it.id == caller }
                }
                compose.onNodeWithTag("chat-conversation-details").performClick()
                compose.onNodeWithTag("session-settings-open").performClick()
                compose.waitForIdle()
                repeat(2) {
                    val result = openPage("session", caller) as ToolExecutorResult.Completed
                    assertEquals(JsonPrimitive(CONVERSATION_SETTINGS_ROUTE), result.output.jsonObject["lastRoute"])
                    assertEquals(caller, chat.screen.value.openSessionId)
                    compose.onNodeWithTag("session-settings-mode").performScrollTo().assertIsDisplayed()
                }
            } finally {
                chat.closeSession()
                listOf(caller, other).forEach { container.storage.deleteSessionPermanently(it) }
            }
        }

    private fun openPage(
        route: String,
        session: String? = null,
    ) = runBlocking {
        val call =
            ExecutableToolCall(
                UUID.randomUUID().toString(),
                DevicePageTool.NAME,
                "1",
                buildJsonObject { put("route", JsonPrimitive(route)) },
                ExecutionTargetType.LOCAL_ANDROID,
                Instant.now().plusSeconds(15),
                object : CancelSignal {
                    override fun isCancelled() = false
                },
                sessionId = session,
            )
        val result = async(Dispatchers.IO) { DevicePageTool.executor().execute(call) }
        compose.waitUntil(15_000) { result.isCompleted }
        result.await()
    }

    @Test
    fun missingProviderOffersSettingsNavigation() {
        compose.resetDeterministicUiState()
        deleteEditableProviders(compose.container())
        compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) {
            compose
                .container()
                .providerService.rows.value
                .none { !it.managedExternally && !it.bundled }
        }
        val chat = compose.container().chatService
        chat.newUnassignedDraft()
        compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) { chat.screen.value.isDraft }
        compose.onNodeWithTag("chat-conversation-details").performClick()
        compose.onNodeWithTag("session-settings-open").performClick()
        compose.onNodeWithTag("session-settings-manage-models").assertDoesNotExist()
        compose.onNodeWithTag("chat-model-menu").performScrollTo().performClick()
        val configure = "chat-model-configure-USER_CONFIGURED"
        compose.onNodeWithTag("chat-model-list").performScrollToNode(hasTestTag(configure))
        compose.onNodeWithTag(configure).performClick()
        compose.onNodeWithTag("screen-models").assertIsDisplayed()
    }
}
