package com.hilex.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import com.helix.extensions.mobileuse.MobileUseWorkflowEntry
import com.helix.extensions.mobileuse.config.MobileUseGrantStore
import com.hilex.app.HelixApplication
import com.hilex.app.R
import com.hilex.app.automation.MobileUseDisplayOptions
import com.hilex.app.automation.MobileUseSettings
import com.hilex.app.automation.MobileUseSettingsState
import com.hilex.app.automation.MobileUseWorkflowDialog
import com.hilex.app.automation.MobileUseWorkflowSettings
import com.hilex.app.automation.MobileUseWorkflowSettingsState
import com.hilex.app.eval.OwnedAccessibilityBackend
import com.hilex.app.eval.WorkflowIsolationFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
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

    @Test fun youTubeMarkdownIsIdenticalAcrossAuthorizedSessionsAndSettings() {
        val app = ApplicationProvider.getApplicationContext<HelixApplication>()
        val pkg = "com.google.android.youtube"
        val goal = "查找热门视频"
        val markdown = "# 查找热门视频\n\n1. 点按搜索。\n2. 输入本次请求的关键词。\n3. 提交搜索。\n\n**成功标志：** 搜索结果可见。"
        val plugins = app.appContainer.pluginService
        runBlocking { app.runtimeRecoveryReady.await() }
        val plugin = plugins.list().single { it.native?.pluginId == "mobile-use" }
        try {
            plugins.setEnabled(plugin.id, true)
            WorkflowIsolationFixture(app, pkg, goal, markdown).use { fixture ->
                runBlocking(Dispatchers.IO) {
                    OwnedAccessibilityBackend(app).use { backend ->
                        backend.connect()
                        fixture.prepare(JSONObject())
                    }
                }
                compose.setContent { MaterialTheme { MobileUseWorkflowSettings(app) } }
                compose.onNodeWithText(app.getString(R.string.mobile_use_workflows)).performClick()
                compose.waitUntil(5_000) { compose.onAllNodes(hasScrollAction()).fetchSemanticsNodes().isNotEmpty() }
                val row = hasText(goal) and hasText(pkg)
                compose.onNode(hasScrollAction()).performScrollToNode(row)
                compose.onNode(row).performClick()
                compose.onNodeWithText(pkg).assertIsDisplayed()
                compose.onNodeWithText(markdown).assertIsDisplayed()
            }
        } finally {
            plugins.setEnabled(plugin.id, plugin.enabled)
        }
    }

    @Test fun workflowDetailsDeleteOnlyTheReviewedRevision() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val first = MobileUseWorkflowEntry("org.example", "打开列表", "first", "1. 打开列表。")
        val second = first.copy(revision = "second", markdown = "1. 打开列表。\n2. 确认列表项可见。")
        val current =
            java.util.concurrent.atomic
                .AtomicReference<MobileUseWorkflowEntry?>(first)
        val state =
            MobileUseWorkflowSettingsState({ listOfNotNull(current.get()) }, { current.compareAndSet(it, null) })
        kotlinx.coroutines.runBlocking { state.reload() }
        compose.setContent { MaterialTheme { MobileUseWorkflowDialog(state) {} } }
        compose.onNodeWithText(first.goal).performClick()
        compose.onNodeWithText(first.markdown).assertIsDisplayed()
        val delete = context.getString(R.string.files_delete)
        current.set(second)
        compose.onNodeWithText(delete).performClick()
        val changed = context.getString(R.string.mobile_use_workflow_changed)
        compose.waitUntil(5_000) { compose.onAllNodesWithText(changed).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(current.get() === second)
        compose.onNodeWithText(second.goal).performClick()
        compose.onNodeWithText(second.markdown).assertIsDisplayed()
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
