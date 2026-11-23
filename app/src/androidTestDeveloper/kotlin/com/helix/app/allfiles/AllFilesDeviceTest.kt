package com.helix.app.allfiles

import android.content.Context
import android.os.Build
import android.os.Environment
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.helix.app.MainActivity
import com.helix.app.R
import com.helix.app.ui.navigateTo
import com.helix.app.ui.resetDeterministicUiState
import com.helix.core.workspace.FileScopePath
import com.helix.core.workspace.ScopeNotAvailable
import com.helix.core.workspace.ScopeRootResolver
import com.helix.core.workspace.resolveFileScopePath
import com.helix.feature.files.allfiles.AllFilesRootCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.file.Files

/** Exercises Developer scope resolution against the device's current storage grant. */
@RunWith(AndroidJUnit4::class)
class AllFilesDeviceTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    private val context: Context = ApplicationProvider.getApplicationContext()

    /** The exact resolver the production AppContainer builds for all-files scopes. */
    private val scopeResolver =
        ScopeRootResolver { scopeId ->
            AllFilesModule.resolveScopeRoot(scopeId) ?: throw ScopeNotAvailable("unknown scope: $scopeId")
        }

    private fun downloadScopeId() = AllFilesRootCatalog.scopeId("download")

    @Before
    fun setUp() {
        AllFilesModule.init(context)
    }

    @Test
    @Suppress("DEPRECATION")
    fun catalogSourcesAndResolutionAgreeWithTheLiveSystemGrant() {
        val granted = Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager()
        val expectedSources =
            if (granted) AllFilesRootCatalog.ROOTS.map { AllFilesRootCatalog.scopeId(it.key) } else emptyList()
        assertEquals(expectedSources, AllFilesModule.allFilesSources().map { it.scopeId })
        AllFilesRootCatalog.ROOTS.forEach { root ->
            val expected =
                if (granted) Environment.getExternalStoragePublicDirectory(root.directoryType).toPath() else null
            assertEquals(expected, AllFilesModule.resolveScopeRoot(AllFilesRootCatalog.scopeId(root.key)))
        }
    }

    @Test
    fun anUnknownAllFilesScopeNeverResolves() {
        assertNull(AllFilesModule.resolveScopeRoot("af-unknown"))
        assertNull(AllFilesModule.resolveScopeRoot("af-../Download"))
        assertThrows(ScopeNotAvailable::class.java) {
            resolveFileScopePath(FileScopePath("af-unknown", "input/a.txt"), scopeResolver)
        }
    }

    @Test
    fun aNonAllFilesScopeIdIsNotHandledByThisModule() {
        // The app-private "app" scope and a SAF id are outside the all-files module's `af-` surface.
        assertNull(AllFilesModule.resolveScopeRoot("app"))
        assertNull(AllFilesModule.resolveScopeRoot("saf-abc123"))
    }

    @Test
    fun aPathEscapingTheCatalogRootIsRefusedAtTheStringLayer() {
        // `..` above the scope root is rejected at FileScopePath construction (before any I/O), so a
        // model reference can never name a file outside the catalog root.
        assertThrows(IllegalArgumentException::class.java) { FileScopePath(downloadScopeId(), "../sibling") }
        assertThrows(IllegalArgumentException::class.java) { FileScopePath(downloadScopeId(), "a/../../b") }
    }

    @Test
    fun aCatalogRootResolvesAndStaysContainedWithinTheGrant() {
        Assume.assumeTrue(
            "the happy path needs the API 30+ grant (the run harness grants it via appops); " +
                "the SDK check guards the call itself — the method is absent below API 30 — " +
                "and fail-closed branches are proven unconditionally by the other tests",
            Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager(),
        )
        val root = AllFilesModule.resolveScopeRoot(downloadScopeId())
        assertNotNull(root)
        Files.createDirectories(root) // ensure the public root exists for toRealPath
        val resolved = resolveFileScopePath(FileScopePath(downloadScopeId(), "input/a.txt"), scopeResolver)
        assertTrue(
            "the resolved path must stay under the catalog root",
            resolved.toString().startsWith(root.toString()),
        )
    }

    // ── Consent screen (doc 09 section 4.1: explanation + system-settings jump + live state) ────

    @Test
    fun consentScreenShowsLiveStateAndTheSettingsJumpWhenDenied() {
        composeRule.resetDeterministicUiState()
        composeRule.navigateTo("settings/system-permissions")
        composeRule.onNodeWithTag("permission-files").performScrollTo().performClick()

        composeRule.onNodeWithTag("allfiles-explanation").performScrollTo().assertIsDisplayed()
        if (Build.VERSION.SDK_INT < 30) {
            // API < 30: the grant does not exist on the platform — the screen reports the
            // state as unavailable and offers no settings jump (there is no settings screen
            // for a permission the system does not have).
            composeRule
                .onNodeWithText(context.getString(R.string.allfiles_state_unavailable))
                .assertIsDisplayed()
            assertTrue(
                "no settings jump below API 30 (there is no screen to jump to)",
                composeRule.onAllNodesWithTag("allfiles-open-settings").fetchSemanticsNodes().isEmpty(),
            )
        } else if (Environment.isExternalStorageManager()) {
            composeRule.onNodeWithText(context.getString(R.string.allfiles_state_granted)).assertIsDisplayed()
        } else {
            composeRule.onNodeWithText(context.getString(R.string.allfiles_state_denied)).assertIsDisplayed()
            // The system-settings jump is offered only while the grant is missing.
            composeRule.onNodeWithTag("allfiles-open-settings").assertIsDisplayed()
        }
        composeRule.onNodeWithTag("allfiles-root-download").performScrollTo().assertIsDisplayed()
        composeRule.onNode(isToggleable()).assertDoesNotExist()
    }
}
