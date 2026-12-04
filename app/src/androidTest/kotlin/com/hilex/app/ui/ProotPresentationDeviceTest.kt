package com.hilex.app.ui

import android.app.ActivityManager
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.HelixApplication
import com.hilex.app.application.runtime.ProotInstallationStatus
import com.hilex.app.proot.ProotToolModule
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/** The capability projection distinguishes installation states without starting the private process. */
class ProotPresentationDeviceTest {
    @Test fun resetRequiredIsNotPresentedAsRepairableDamage() {
        assertEquals(
            com.hilex.app.R.string.settings_proot_reset_required,
            ProotInstallationStatus.RESET_REQUIRED.labelRes(),
        )
        assertEquals(com.hilex.app.R.string.settings_proot_damaged, ProotInstallationStatus.DAMAGED.labelRes())
    }

    @Test fun passiveAdapterDoesNotStartRuntimeProcess(): Unit =
        runBlocking {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            require(context.packageName.endsWith(".asrvalidation"))
            (context.applicationContext as HelixApplication).awaitAppContainer()
            val manager = context.getSystemService(ActivityManager::class.java)

            fun runtimeProcesses() =
                manager.runningAppProcesses
                    .orEmpty()
                    .filter { it.processName == "${context.packageName}:proot" }
                    .map { it.pid }
                    .toSet()
            val before = runtimeProcesses()
            assertEquals(emptySet<Int>(), before)
            val expected =
                if (ProotToolModule.AVAILABLE) {
                    ProotInstallationStatus.NOT_PREPARED
                } else {
                    ProotInstallationStatus.NOT_AVAILABLE
                }
            repeat(3) { assertEquals(expected, ProotToolModule.installationStatus()) }
            assertEquals(before, runtimeProcesses())
        }
}
