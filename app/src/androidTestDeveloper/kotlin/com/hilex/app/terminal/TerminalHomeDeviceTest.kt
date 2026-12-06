package com.hilex.app.terminal

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.view.accessibility.AccessibilityEvent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.HelixApplication
import com.hilex.app.R
import com.hilex.app.proot.ensureInstalledRuntime
import com.hilex.app.test.PrivateRepairWindow
import com.hilex.runtime.proot.ipc.ProotRuntimeProtocol
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.Locale
import java.util.UUID

class TerminalHomeDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val terminal get() =
        runBlocking {
            checkNotNull((context.applicationContext as HelixApplication).awaitAppContainer().manualTerminal)
        }

    @Test fun chineseEmptyHomeCentersMessageAndStartTargetAtLargeFont() = checkEmptyHome(Locale.SIMPLIFIED_CHINESE)

    @Test fun englishEmptyHomeCentersMessageAndStartTargetAtLargeFont() = checkEmptyHome(Locale.ENGLISH)

    private fun checkEmptyHome(locale: Locale) {
        val empty =
            object : ManualTerminal by terminal {
                override suspend fun sessions() = emptyList<ManualTerminal.State>()
            }
        val config =
            Configuration(context.resources.configuration).apply {
                setLocale(locale)
                fontScale = 2f
            }
        val localized = context.createConfigurationContext(config)
        compose.setContent {
            val model = remember { ManualTerminalViewModel(empty) }
            CompositionLocalProvider(
                LocalContext provides localized,
                LocalResources provides localized.resources,
                LocalConfiguration provides config,
                LocalDensity provides Density(LocalDensity.current.density, config.fontScale),
            ) {
                MaterialTheme {
                    Box(Modifier.width(320.dp)) { ManualTerminalScreen(model, ".", onBack = {}) }
                }
            }
        }
        val screen = compose.onNodeWithTag("manual-terminal-screen").fetchSemanticsNode().boundsInRoot
        val message =
            compose
                .onNodeWithTag("terminal-empty-message")
                .assertIsDisplayed()
                .assertTextEquals(localized.getString(R.string.terminal_initial_help))
        val start =
            compose
                .onNodeWithTag("terminal-start")
                .assertIsDisplayed()
                .assertIsEnabled()
                .assertHasClickAction()
                .assertTextEquals(
                    localized.getString(R.string.terminal_start),
                )
        val bounds = message.fetchSemanticsNode().boundsInRoot
        val layouts = mutableListOf<TextLayoutResult>()
        message.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { assertTrue(it(layouts)) }
        val layout = layouts.single()
        assertTrue("Expected wrapped help at 320dp and 2x font", layout.lineCount > 1)
        for (line in 0 until layout.lineCount) {
            val center = bounds.left + (layout.getLineLeft(line) + layout.getLineRight(line)) / 2f
            assertEquals("Help line $line center (px)", screen.center.x, center, 2f)
        }
        val button = start.fetchSemanticsNode()
        assertEquals("Start button center (px)", screen.center.x, button.boundsInRoot.center.x, 1f)
        val minimum = with(compose.density) { 48.dp.roundToPx() }
        val touch = button.touchBoundsInRoot
        assertTrue("Start touch bounds $touch; minimum ${minimum}px", touch.width >= minimum && touch.height >= minimum)
    }

    @Test fun runtimeEnvironmentOpensBeforeAndAfterStartAndBackRetainsCurrentSession() {
        val backend = terminal
        check(runBlocking { backend.sessions().isEmpty() }) { "Fixture needs an empty terminal session list" }
        ensureInstalledRuntime(context)
        val directory = "terminal-home-${UUID.randomUUID()}"
        val workspace = File(context.filesDir, "workspaces/app/terminal/$directory").apply { check(mkdirs()) }
        val intent =
            Intent(
                context,
                ManualTerminalActivity::class.java,
            ).putExtra(ManualTerminalActivity.DIRECTORY, workspace.canonicalPath)
        try {
            ActivityScenario.launch<ManualTerminalActivity>(intent).use { scenario ->
                awaitNode("terminal-viewport")
                val closeLabel = scenario.readActivityString(R.string.terminal_stop_close)
                compose.onNodeWithTag("terminal-settle").performClick()
                compose.onNode(hasText(closeLabel) and hasClickAction()).performClick()
                awaitNode("terminal-start")
                runBlocking { withTimeout(15_000) { while (backend.sessions().isNotEmpty()) delay(50) } }
                failEnvironmentEntryAndRestoreComponent(scenario.readActivityString(R.string.runtime_entry_failed))
                visitEnvironmentAndReturn(scenario)
                assertTrue(runBlocking { backend.sessions().isEmpty() })
                compose
                    .onNodeWithTag("terminal-start")
                    .assertIsDisplayed()
                    .assertIsEnabled()
                    .performClick()
                awaitNode("terminal-viewport")
                val active = runBlocking { backend.sessions().single() }
                assertEquals(workspace.canonicalPath, File(active.workspace).canonicalPath)
                visitEnvironmentAndReturn(scenario)
                awaitNode("terminal-viewport")
                scenario.onActivity {
                    val state = ViewModelProvider(it)[ManualTerminalViewModel::class.java].state.value
                    assertEquals(active.sessionId, state.activeSessionId)
                }
                assertEquals(listOf(active.sessionId), runBlocking { backend.sessions().map { it.sessionId } })
            }
        } finally {
            runBlocking {
                fun owns(session: ManualTerminal.State) =
                    File(session.workspace).canonicalFile == workspace.canonicalFile
                backend.sessions().filter(::owns).forEach { backend.stop(it.sessionId) }
                withTimeout(15_000) { while (backend.sessions().any(::owns)) delay(50) }
                backend.reclaim()
            }
            check(workspace.deleteRecursively())
        }
    }

    private fun ActivityScenario<ManualTerminalActivity>.readActivityString(resource: Int): String {
        lateinit var label: String
        onActivity { label = it.getString(resource) }
        return label
    }

    private fun failEnvironmentEntryAndRestoreComponent(warning: String) {
        val pm = context.packageManager
        val entry = ComponentName(context.packageName, ProotRuntimeProtocol.REPAIR_ACTIVITY_CLASS)
        val previous = pm.getComponentEnabledSetting(entry)
        try {
            pm.setComponentEnabledSetting(
                entry,
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP,
            )
            InstrumentationRegistry.getInstrumentation().uiAutomation.executeAndWaitForEvent(
                { openEnvironmentFromMenu() },
                { event ->
                    event.eventType == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED &&
                        event.text.any { it.toString() == warning }
                },
                10_000,
            )
            awaitNode("terminal-start")
        } finally {
            pm.setComponentEnabledSetting(entry, previous, PackageManager.DONT_KILL_APP)
        }
    }

    private fun openEnvironmentFromMenu() {
        compose.onNodeWithTag("terminal-menu").performClick()
        compose.onNodeWithTag("terminal-runtime-settings").assertIsDisplayed().performClick()
    }

    private fun visitEnvironmentAndReturn(scenario: ActivityScenario<ManualTerminalActivity>) {
        openEnvironmentFromMenu()
        PrivateRepairWindow.backToCaller(scenario)
        awaitNode("manual-terminal-screen")
    }

    private fun awaitNode(tag: String) {
        compose.waitUntil(30_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag(tag).assertIsDisplayed()
    }
}
