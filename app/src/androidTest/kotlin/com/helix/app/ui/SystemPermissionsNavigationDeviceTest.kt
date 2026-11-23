package com.helix.app.ui

import android.Manifest
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import com.helix.app.MainActivity
import com.helix.app.allfiles.AllFilesModule
import com.helix.app.tool.DevicePageTool
import com.helix.core.model.CancelSignal
import com.helix.core.model.ExecutionTargetType
import com.helix.tools.framework.ExecutableToolCall
import com.helix.tools.framework.ToolExecutorResult
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.time.Instant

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
        if (com.helix.app.profile.ChannelCapabilities.ADVANCED_AVAILABLE) {
            diagnostics.performScrollTo().assertIsDisplayed()
        } else {
            diagnostics.assertDoesNotExist()
        }
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            compose.onNodeWithTag("permission-all-files").performScrollTo().assertIsDisplayed()
        }
        if (AllFilesModule.AVAILABLE) {
            compose.onNodeWithTag("permission-files").performScrollTo().assertIsDisplayed()
        } else {
            compose.onNodeWithTag("permission-files").assertDoesNotExist()
        }
    }

    @Test
    fun toolNavigationOpensAuthorizationCenterWithoutGranting() {
        compose.resetDeterministicUiState()
        val permission = Manifest.permission.WRITE_CALENDAR
        val before = compose.activity.checkSelfPermission(permission)
        val tool = DevicePageTool
        val result =
            tool.executor().execute(
                ExecutableToolCall(
                    "open-permissions",
                    tool.NAME,
                    "1",
                    buildJsonObject {
                        put("route", JsonPrimitive("systemPermissions"))
                    },
                    ExecutionTargetType.LOCAL_ANDROID,
                    Instant.now().plusSeconds(30),
                    object : CancelSignal {
                        override fun isCancelled() = false
                    },
                ),
            )
        assertTrue(result is ToolExecutorResult.Completed)
        compose.onNodeWithTag("permission-calendar").performScrollTo().assertIsDisplayed()
        assertEquals(before, compose.activity.checkSelfPermission(permission))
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
