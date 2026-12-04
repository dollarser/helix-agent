package com.hilex.app.runtimebridge

import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.R
import com.hilex.app.ui.ScriptAccessSettingsSection
import com.hilex.runtime.quickjs.JsNativeAccessSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.UUID
import com.hilex.ui.shared.R as SharedR

/** Dedicated preference namespaces; never changes the daily script/native settings or grants. */
class HostToolBridgeSettingsDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test fun defaultOnPreservesExplicitOffAndRevocationAcrossRecreation() =
        withSettings { context ->
            val settings = HostToolBridgeSettings(context)
            assertTrue(settings.enabled)
            assertEquals(0L, settings.revision)
            assertTrue(settings.allows(0))
            assertTrue(JsNativeAccessSettings(context).enabled)
            settings.setEnabled(false)
            val closedRevision = settings.revision
            assertFalse(HostToolBridgeSettings(context).enabled)
            assertFalse(settings.allows(0))
            settings.setEnabled(true)
            assertTrue(HostToolBridgeSettings(context).enabled)
            assertFalse(settings.allows(0))
            assertFalse(settings.allows(closedRevision))
            assertTrue(settings.allows(settings.revision))
            assertTrue(JsNativeAccessSettings(context).enabled)
        }

    @Test fun nativeDefaultIsRevocableAndDoesNotChangeTheBridgeSetting() =
        withSettings { context ->
            val native = JsNativeAccessSettings(context)
            assertTrue(native.allows(0))
            native.setEnabled(false)
            assertFalse(JsNativeAccessSettings(context).enabled)
            assertTrue(HostToolBridgeSettings(context).enabled)
            native.setEnabled(true)
            assertFalse(native.allows(0))
            assertTrue(native.allows(native.revision))
            check(
                context
                    .getSharedPreferences(
                        "quickjs-native-access",
                        Context.MODE_PRIVATE,
                    ).edit()
                    .putString("enabled", "invalid")
                    .commit(),
            )
            assertThrows(ClassCastException::class.java) { native.enabled }
        }

    @Test fun malformedSavedSettingDoesNotBecomeDefaultAuthorization() =
        withSettings { context ->
            assertTrue(
                context
                    .getSharedPreferences(
                        "host-tool-bridge",
                        Context.MODE_PRIVATE,
                    ).edit()
                    .putString("enabled", "invalid")
                    .commit(),
            )
            assertThrows(ClassCastException::class.java) { HostToolBridgeSettings(context).enabled }
        }

    @Test fun runtimeSettingsLoadBothIndependentDefaults() =
        withSettings { context ->
            compose.setContent {
                CompositionLocalProvider(LocalContext provides context) {
                    MaterialTheme { Column { ScriptAccessSettingsSection() } }
                }
            }
            compose.waitUntil(10_000) {
                compose
                    .onAllNodesWithTag("settings-script-tool-bridge")
                    .fetchSemanticsNodes()
                    .singleOrNull()
                    ?.config
                    ?.getOrNull(SemanticsProperties.ToggleableState) != null &&
                    compose.onAllNodesWithTag("settings-script-tool-bridge").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("settings-script-tool-bridge").assertIsOn().assertIsEnabled()
            compose.onNodeWithTag("settings-quickjs-native").assertIsOn().assertIsEnabled()
            verifyRowLayout(
                context,
                R.string.quickjs_native_title,
                R.string.quickjs_native_description,
                "settings-quickjs-native",
            )
            verifyRowLayout(
                context,
                R.string.script_tools_title,
                R.string.script_tools_description,
                "settings-script-tool-bridge",
            )
            assertTrue(HostToolBridgeSettings(context).enabled)
            assertTrue(JsNativeAccessSettings(context).enabled)
        }

    @Test fun runtimeSettingKeepsTheSavedOffValueOnOpening() =
        withSettings { context ->
            val settings = HostToolBridgeSettings(context)
            JsNativeAccessSettings(context).setEnabled(false)
            settings.setEnabled(false)
            val revision = settings.revision
            compose.setContent {
                CompositionLocalProvider(LocalContext provides context) {
                    MaterialTheme { Column { ScriptAccessSettingsSection() } }
                }
            }
            compose.waitUntil(10_000) {
                compose
                    .onAllNodesWithTag("settings-script-tool-bridge")
                    .fetchSemanticsNodes()
                    .singleOrNull()
                    ?.config
                    ?.getOrNull(SemanticsProperties.ToggleableState) != null
            }
            compose.onNodeWithTag("settings-quickjs-native").assertIsOff().assertIsEnabled()
            compose.onNodeWithTag("settings-script-tool-bridge").assertIsOff().assertIsEnabled()
            assertFalse(settings.enabled)
            assertEquals(revision, settings.revision)
        }

    @Test fun unreadableSettingShowsFailureInsteadOfAnOffFallback() =
        withSettings { context ->
            check(
                context
                    .getSharedPreferences(
                        "host-tool-bridge",
                        Context.MODE_PRIVATE,
                    ).edit()
                    .putString("enabled", "invalid")
                    .commit(),
            )
            compose.setContent {
                CompositionLocalProvider(LocalContext provides context) {
                    MaterialTheme { Column { ScriptAccessSettingsSection() } }
                }
            }
            compose.waitUntil(10_000) {
                compose
                    .onAllNodesWithText(
                        context.getString(R.string.quickjs_native_save_failed),
                    ).fetchSemanticsNodes()
                    .isNotEmpty()
            }
            compose.onNodeWithText(context.getString(R.string.quickjs_native_save_failed)).assertIsDisplayed()
            val rows = compose.onAllNodesWithTag("settings-script-tool-bridge").fetchSemanticsNodes()
            assertTrue(rows.none { it.config.getOrNull(SemanticsProperties.ToggleableState) != null })
            assertThrows(ClassCastException::class.java) { HostToolBridgeSettings(context).enabled }
            check(
                context
                    .getSharedPreferences(
                        "host-tool-bridge",
                        Context.MODE_PRIVATE,
                    ).edit()
                    .putBoolean("enabled", true)
                    .commit(),
            )
            compose.onNodeWithText(context.getString(SharedR.string.chat_retry)).performClick()
            compose.waitUntil(10_000) {
                compose
                    .onAllNodesWithTag("settings-script-tool-bridge")
                    .fetchSemanticsNodes()
                    .singleOrNull()
                    ?.config
                    ?.getOrNull(SemanticsProperties.ToggleableState) != null
            }
            compose.onNodeWithTag("settings-script-tool-bridge").assertIsOn().assertIsEnabled()
        }

    private fun verifyRowLayout(
        context: Context,
        title: Int,
        description: Int,
        tag: String,
    ) {
        val label = compose.onNodeWithText(context.getString(title)).fetchSemanticsNode().boundsInRoot
        val toggle = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
        val detail = compose.onNodeWithText(context.getString(description)).fetchSemanticsNode().boundsInRoot
        assertTrue("Title and switch overlap: $label $toggle", label.right <= toggle.left)
        assertTrue(
            "Title and switch not centered: $label $toggle",
            kotlin.math.abs(label.center.y - toggle.center.y) <= 1f,
        )
        assertTrue("Description overlaps heading: $detail", detail.top >= maxOf(label.bottom, toggle.bottom))
    }

    private fun withSettings(block: (Context) -> Unit) {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val prefix = "bridge-default-test-${UUID.randomUUID()}-"
        val context =
            object : ContextWrapper(base) {
                override fun getApplicationContext(): Context = this

                override fun getSharedPreferences(
                    name: String,
                    mode: Int,
                ) = base.getSharedPreferences(prefix + name, mode)
            }
        val nativeBefore = JsNativeAccessSettings(base).enabled
        try {
            block(context)
            assertEquals(nativeBefore, JsNativeAccessSettings(base).enabled)
        } finally {
            base.deleteSharedPreferences(prefix + "host-tool-bridge")
            base.deleteSharedPreferences(prefix + "quickjs-native-access")
        }
    }
}
