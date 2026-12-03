package com.hilex.app.search

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.helix.core.model.SecretAlias
import com.helix.core.storage.SecretStore
import com.helix.tools.android.WebSearchProvider
import com.hilex.app.R
import com.hilex.app.internal.InMemoryLineStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap

class WebSearchSettingsFormDeviceTest {
    @get:Rule val compose = createComposeRule()

    private val settings = WebSearchSettings(InMemoryLineStore(), SyntheticSecrets())
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val header get() = compose.onNodeWithTag("settings-web-search")
    private val standalone get() = compose.onNodeWithTag("web-search-enabled")
    private val native get() = compose.onNodeWithTag("native-openai-search")
    private val key get() = compose.onNodeWithTag("web-search-key")

    @Test
    fun reselectingProviderPreservesDraftKeyAndSwitchUntilSaved() {
        openForm()
        // The help text also mentions this provider.
        val providerButton =
            compose.onNode((hasText("DeepSeek") or hasText("✓ DeepSeek")) and hasClickAction())
        providerButton.performScrollTo().performClick()
        standalone.performScrollTo().performClick()
        key.performScrollTo().performTextInput("synthetic-deepseek-key")
        repeat(2) { providerButton.performScrollTo().performClick() }
        standalone.assertIsOn()
        assertSummary(null, false)
        assertFalse(settings.hasKey(WebSearchProvider.DEEPSEEK))

        action(R.string.web_search_save).assertIsEnabled().performScrollTo().performClick()
        awaitSummary("DeepSeek", false)
        assertEquals(WebSearchProvider.DEEPSEEK, settings.configuredSearch()?.provider)
        assertEquals("synthetic-deepseek-key", settings.configuredSearch()?.key)
        header.performScrollTo().performClick()
        key.assertDoesNotExist()
        assertSummary("DeepSeek", false)
        header.performClick()
        awaitForm()
        standalone.assertIsOn()
        assertSummary("DeepSeek", false)
    }

    @Test
    fun nativeSaveSucceedsWithoutKeyAndDoesNotSaveStandaloneDraft() {
        openForm()
        standalone.performScrollTo().performClick()
        native.performScrollTo().performClick()
        action(R.string.web_search_save).assertIsNotEnabled()
        assertSummary(null, false)
        action(R.string.native_search_save).assertIsEnabled().performScrollTo().performClick()
        awaitSummary(null, true)
        assertTrue(settings.nativeOpenAiEnabled)
        assertFalse(settings.enabled)
        assertFalse(settings.hasKey)
        standalone.assertIsOn()

        native.assertIsOn().performScrollTo().performClick()
        assertSummary(null, true)
        header.performScrollTo().performClick()
        native.assertDoesNotExist()
        assertSummary(null, true)
        header.performClick()
        awaitForm()
        native.assertIsOn()
        standalone.assertIsOff()
    }

    private fun openForm() {
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    WebSearchSettingsEntry { settings }
                }
            }
        }
        awaitSummary(null, false)
        header.performClick()
        awaitForm()
    }

    private fun awaitForm() {
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodes(hasTestTag("web-search-key")).fetchSemanticsNodes().size == 1
        }
    }

    private fun action(resource: Int) = compose.onNodeWithText(context.getString(resource))

    private fun summary(
        provider: String?,
        nativeEnabled: Boolean,
    ) = hasTestTag("settings-web-search") and
        hasText(
            context.getString(
                R.string.web_search_summary,
                provider ?: context.getString(R.string.web_search_off),
                context.getString(if (nativeEnabled) R.string.web_search_on else R.string.web_search_off),
            ),
        )

    private fun assertSummary(
        provider: String?,
        nativeEnabled: Boolean,
    ) {
        compose.onNode(summary(provider, nativeEnabled)).assertExists()
    }

    private fun awaitSummary(
        provider: String?,
        nativeEnabled: Boolean,
    ) {
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodes(summary(provider, nativeEnabled)).fetchSemanticsNodes().size == 1
        }
    }

    private class SyntheticSecrets : SecretStore {
        private val data = ConcurrentHashMap<SecretAlias, String>()

        override fun put(
            alias: SecretAlias,
            secret: String,
        ) {
            data[alias] = secret
        }

        override fun get(alias: SecretAlias): String = data.getValue(alias)

        override fun delete(alias: SecretAlias) {
            data.remove(alias)
        }

        override fun contains(alias: SecretAlias): Boolean = data.containsKey(alias)

        override fun aliases(): Set<SecretAlias> = data.keys.toSet()
    }
}
