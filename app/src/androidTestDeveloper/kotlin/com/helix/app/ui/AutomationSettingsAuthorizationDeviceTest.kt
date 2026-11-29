package com.helix.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.helix.app.R
import com.helix.app.automation.MobileUseDisplayOptions
import com.helix.app.automation.MobileUseSettings
import com.helix.app.automation.MobileUseSettingsState
import com.helix.app.automation.MobileUseWorkflowDialog
import com.helix.app.automation.MobileUseWorkflowSettingsState
import com.helix.extensions.mobileuse.MobileUseWorkflowEntry
import com.helix.extensions.mobileuse.config.MobileUseGrantStore
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.atomic.AtomicReference

class AutomationSettingsAuthorizationDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test fun pluginSettingsAreGlobalAndSavingDoesNotSelectAConversation() {
        val records = mutableMapOf<String, List<String>>()
        val selections = mutableMapOf<String, String>()
        val store =
            MobileUseGrantStore({ records[it].orEmpty() }, { key, value -> records[key] = value }, selections::get)
        var permissionsOpened = false
        compose.setContent {
            MaterialTheme {
                MobileUseSettings(ApplicationProvider.getApplicationContext(), store) { permissionsOpened = true }
            }
        }
        waitForScope()
        compose.onNodeWithTag("permission-root-authorize").assertDoesNotExist()
        compose.onNodeWithTag("permission-shizuku-manage").assertDoesNotExist()
        compose.onNodeWithTag("permission-accessibility").assertDoesNotExist()
        compose.onNodeWithTag("automation-all-applications").performScrollTo().assertIsSelected()
        assertTrue(store.globalConfiguration()!!.scope.allApplications)
        assertTrue(records.isEmpty())
        compose.onNodeWithTag("automation-specific-applications").performScrollTo().performClick()
        compose
            .onNodeWithTag("mobile-use-save-settings")
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsNotEnabled()
        compose.onNodeWithTag("automation-all-applications").performScrollTo().performClick()
        compose
            .onNodeWithTag("mobile-use-save-settings")
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsEnabled()
        compose.onNodeWithTag("mobile-use-save-settings").performScrollTo().performClick()
        compose.waitUntil(5_000) { records.containsKey(MobileUseGrantStore.CONFIG_KEY) }
        assertTrue(store.globalConfiguration()!!.scope.allApplications)
        assertNull(store.find("session"))
        assertFalse(permissionsOpened)
        compose.onNodeWithTag("mobile-use-open-permissions").performScrollTo().performClick()
        assertTrue(permissionsOpened)
        selections["session"] = "selected-1"
        assertTrue(store.find("session")!!.scope.allApplications)
        store.configureGlobal(setOf("com.example.allowed"), false)
        assertFalse(store.find("session")!!.scope.allApplications)
        assertTrue(store.find("session")!!.scope.permitsPackage("com.example.allowed"))
    }

    @Test fun backgroundCheckboxChecksCurrentBackendOnEveryEnable() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val store = MobileUseGrantStore({ emptyList() }, { _, _ -> error("unexpected write") }, { null })
        val state = MobileUseSettingsState(store)
        kotlinx.coroutines.runBlocking { state.load() }
        val reason = AtomicReference<Int?>(R.string.mobile_use_shell_unavailable)
        compose.setContent { MaterialTheme { MobileUseDisplayOptions(state, reason::get) } }
        val checkbox = compose.onNodeWithTag("mobile-use-background-display")
        checkbox.assertIsOff().performClick()
        compose.waitUntil(5_000) { state.backgroundError == R.string.mobile_use_shell_unavailable }
        checkbox.assertIsOff()
        compose.onNodeWithText(context.getString(R.string.mobile_use_shell_unavailable)).assertIsDisplayed()
        reason.set(null)
        checkbox.performClick()
        compose.waitUntil(5_000) { state.background }
        checkbox.assertIsOn()
        reason.set(R.string.mobile_use_shell_unavailable)
        checkbox.performClick().assertIsOff().performClick()
        compose.waitUntil(5_000) { state.backgroundError == R.string.mobile_use_shell_unavailable }
        checkbox.assertIsOff()
        assertFalse(state.dirty)
    }

    @Test fun failedSaveKeepsScopeEditableAndDoesNotGrantAccess() {
        val store = MobileUseGrantStore({ emptyList() }, { _, _ -> error("write failed") }, { null })
        compose.setContent {
            MaterialTheme {
                MobileUseSettings(ApplicationProvider.getApplicationContext(), store) {}
            }
        }
        waitForScope()
        compose.onNodeWithTag("automation-all-applications").performScrollTo().assertIsSelected()
        compose.onNodeWithTag("mobile-use-save-settings").performScrollTo().performClick()
        compose.waitUntil(
            5_000,
        ) { compose.onAllNodesWithTag("mobile-use-save-error").fetchSemanticsNodes().isNotEmpty() }
        compose
            .onNodeWithTag("mobile-use-save-settings")
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsEnabled()
        assertNull(store.find("session"))
    }

    @Test fun existingAppScopeIsNotExpandedByOpeningSettings() {
        val records = mutableMapOf<String, List<String>>()
        val store = MobileUseGrantStore({ records[it].orEmpty() }, { key, value -> records[key] = value }, { null })
        store.configureGlobal(setOf("com.example.allowed"), false)
        compose.setContent {
            MaterialTheme { MobileUseSettings(ApplicationProvider.getApplicationContext(), store) {} }
        }
        waitForScope()
        compose.onNodeWithTag("automation-all-applications").performScrollTo().assertIsNotSelected()
        assertFalse(store.globalConfiguration()!!.scope.allApplications)
        assertTrue(store.globalConfiguration()!!.scope.permitsPackage("com.example.allowed"))
    }

    @Test fun changedScopeRequiresSaveOrDiscardBeforeLeaving() {
        val records = mutableMapOf<String, List<String>>()
        val store = MobileUseGrantStore({ records[it].orEmpty() }, { key, value -> records[key] = value }, { null })
        store.configureGlobal(setOf("com.example.allowed"), false)
        var left = false
        compose.setContent {
            MaterialTheme {
                MobileUseSettings(ApplicationProvider.getApplicationContext(), store, onBack = { left = true }) {}
            }
        }
        waitForScope()
        compose.onNodeWithTag("automation-all-applications").performScrollTo().performClick()
        androidx.test.espresso.Espresso
            .pressBack()
        compose.onNodeWithTag("mobile-use-save-leave").assertIsDisplayed()
        assertFalse(left)
        assertFalse(store.globalConfiguration()!!.scope.allApplications)
        compose.onNodeWithTag("mobile-use-save-leave").performClick()
        compose.waitUntil(5_000) { left }
        assertTrue(store.globalConfiguration()!!.scope.allApplications)
    }

    @Test fun loadingFailureOffersRetryAndDoesNotShowSaved() {
        val fail =
            java.util.concurrent.atomic
                .AtomicBoolean(true)
        val store =
            MobileUseGrantStore({ if (fail.get()) error("read failure") else emptyList() }, { _, _ -> }, { null })
        compose.setContent {
            MaterialTheme { MobileUseSettings(ApplicationProvider.getApplicationContext(), store) {} }
        }
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("mobile-use-reload").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("mobile-use-save-settings").assertIsNotEnabled()
        fail.set(false)
        compose.onNodeWithTag("mobile-use-reload").performScrollTo().performClick()
        waitForScope()
        compose.onNodeWithTag("mobile-use-save-settings").assertIsEnabled()
    }

    @Test fun workflowDetailsDeleteOnlyTheReviewedRevision() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val workflow =
            kotlinx.serialization.json.Json
                .parseToJsonElement(
                    """{"steps":[{"action":"tap","role":"list"}],"verify":{"predicate":"visible","role":"item"}}""",
                ).jsonObject
        val first = MobileUseWorkflowEntry("org.example", "open-list", "first", workflow)
        val second = MobileUseWorkflowEntry("org.example", "open-list", "second", workflow)
        val current =
            java.util.concurrent.atomic
                .AtomicReference<MobileUseWorkflowEntry?>(first)
        val state =
            MobileUseWorkflowSettingsState({ listOfNotNull(current.get()) }, { current.compareAndSet(it, null) })
        kotlinx.coroutines.runBlocking { state.reload() }
        compose.setContent { MaterialTheme { MobileUseWorkflowDialog(state) {} } }
        compose.onNodeWithText(first.goal).performClick()
        val step = context.getString(R.string.mobile_use_workflow_step, 1, "tap · list")
        compose.onNodeWithText(step).assertIsDisplayed()
        val delete = context.getString(R.string.files_delete)
        current.set(second)
        compose.onNodeWithText(delete).performClick()
        val changed = context.getString(R.string.mobile_use_workflow_changed)
        compose.waitUntil(5_000) { compose.onAllNodesWithText(changed).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(current.get() === second)
        compose.onNodeWithText(second.goal).performClick()
        compose.onNodeWithText(delete).performClick()
        val empty = context.getString(R.string.mobile_use_workflows_empty)
        compose.waitUntil(5_000) { compose.onAllNodesWithText(empty).fetchSemanticsNodes().isNotEmpty() }
        assertNull(current.get())
    }

    private fun waitForScope() {
        compose.waitUntil(5_000) {
            runCatching {
                compose.onNodeWithTag("automation-all-applications").performScrollTo().assertIsEnabled()
            }.isSuccess
        }
    }
}
