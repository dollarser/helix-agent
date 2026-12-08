package com.hilex.app.proot

import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.MainActivity
import com.hilex.app.application.runtime.ProotInstallationStatus
import com.hilex.app.terminal.ManualTerminalActivity
import com.hilex.app.terminal.ManualTerminalModule
import com.hilex.app.test.PrivateRepairWindow
import com.hilex.app.ui.ASYNC_UI_TIMEOUT_MILLIS
import com.hilex.app.ui.SETUP_CAPABILITIES_ROUTE
import com.hilex.app.ui.container
import com.hilex.app.ui.navigateTo
import com.hilex.app.ui.resetDeterministicUiState
import com.hilex.runtime.proot.app.ProotNative
import com.hilex.runtime.proot.app.ProotRuntimeInstaller
import com.hilex.runtime.proot.client.ProotRuntimeSupervisor
import com.hilex.runtime.proot.core.InstallOutcome
import com.hilex.runtime.proot.core.RootFsInstaller
import com.hilex.runtime.proot.ipc.ProotRuntimeAvailability
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import com.hilex.runtime.proot.app.R as RepairR

/** Installed files drive readiness; entering settings or returning never repairs them. */
@RunWith(AndroidJUnit4::class)
@Suppress("TooManyFunctions")
class CapabilityReadinessRuntimeDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    /** Actual installation and an explicit diagnostic handshake agree with the readiness projection. */
    @Test
    fun actualRuntimeInitializationMakesTheEnvironmentReady() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        installRuntime(context)
        assertTrue(
            "the installed environment must pass the diagnostic handshake",
            ProotRuntimeSupervisor(context).verify(System.currentTimeMillis())
                is ProotRuntimeAvailability.Verified,
        )
        assertReadinessRuntimeReady()
    }

    @Test fun damagedInstallationOffersMaintenanceWithoutStartingRepair() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        installRuntime(context)
        val root = ProotRuntimeInstaller.runtimeRoot(context)
        val active = requireNotNull(RootFsInstaller.currentActive(root))
        val manifest = java.io.File(root, "${active.installId}/manifest.json")
        val original = manifest.readText()
        val store = compose.container().profileStore
        try {
            manifest.writeText("damaged")
            compose.resetDeterministicUiState()
            check(store.profile == com.hilex.core.model.SafetyProfile.ADVANCED)
            compose.navigateTo("setup/readiness")
            compose.onNodeWithTag("capability-readiness-goal-linux").performClick()
            waitRuntimeItem()
            val sourceResources = compose.activity.resources
            compose.onNodeWithTag("capability-readiness-action-manage-runtime").performClick()
            PrivateRepairWindow.awaitStatus(sourceResources.getString(RepairR.string.proot_environment_damaged))
            PrivateRepairWindow.backToCaller(compose.activityRule.scenario)
            compose.onNodeWithTag("capability-readiness-action-manage-runtime").assertIsDisplayed()
            assertEquals("damaged", manifest.readText())
        } finally {
            manifest.writeText(original)
        }
    }

    @Test fun returningToRuntimeRefreshesActualInstallationStatus() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        installRuntime(context)
        val root = ProotRuntimeInstaller.runtimeRoot(context)
        val active = requireNotNull(RootFsInstaller.currentActive(root))
        val manifest = java.io.File(root, "${active.installId}/manifest.json")
        val original = manifest.readText()
        compose.resetDeterministicUiState()
        val store = compose.container().profileStore
        check(store.profile == com.hilex.core.model.SafetyProfile.ADVANCED)
        try {
            compose.navigateTo(SETUP_CAPABILITIES_ROUTE)
            val sourceResources = compose.activity.resources
            compose.activityRule.scenario.onActivity { source ->
                source.startActivity(
                    Intent(source, ManualTerminalActivity::class.java)
                        .putExtra(ManualTerminalModule.OPEN_LINUX_ENVIRONMENT, true),
                )
            }
            assertEquals(ProotInstallationStatus.PREPARED, ProotToolModule.installationStatus())
            PrivateRepairWindow.awaitStatus(sourceResources.getString(RepairR.string.proot_runtime_installed))
            PrivateRepairWindow.openLegal(sourceResources.getString(RepairR.string.proot_legal_title))
            manifest.writeText("damaged")
            PrivateRepairWindow.systemBack()
            assertEquals(ProotInstallationStatus.DAMAGED, ProotToolModule.installationStatus())
            PrivateRepairWindow.awaitStatus(sourceResources.getString(RepairR.string.proot_environment_damaged))
            PrivateRepairWindow.backToCaller(compose.activityRule.scenario)
            compose.onNodeWithTag("screen-capabilities").assertIsDisplayed()
            assertEquals("damaged", manifest.readText())
        } finally {
            manifest.writeText(original)
        }
    }

    // ---------- helpers ----------

    private fun assertReadinessRuntimeReady() {
        val container = compose.container()
        compose.resetDeterministicUiState()
        check(container.profileStore.profile == com.hilex.core.model.SafetyProfile.ADVANCED)
        compose.navigateTo("setup/readiness")
        compose.onNodeWithTag("capability-readiness-goal-linux").performClick()
        waitRuntimeItem()
        compose.onNodeWithTag("capability-readiness-item-runtime").assertIsDisplayed()
        compose.onNodeWithTag("capability-readiness-action-manage-runtime").assertDoesNotExist()
    }

    private fun installRuntime(context: Context) {
        val outcome =
            RootFsInstaller.install(
                ProotRuntimeInstaller.buildInstallRequest(
                    context,
                    ProotRuntimeInstaller.loadEmbeddedLock(context),
                    ProotNative.pageSizeBytes(),
                    System.currentTimeMillis(),
                ),
            )
        assertTrue("Actual embedded RootFS must install: $outcome", outcome is InstallOutcome.Success)
    }

    private fun waitRuntimeItem() {
        compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) {
            compose
                .onAllNodesWithTag("capability-readiness-item-runtime")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
    }
}
