package com.hilex.app.diagnostics

import android.util.Log
import androidx.test.core.app.ApplicationProvider
import com.hilex.app.HelixApplication
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.util.UUID

class AppLogSnapshotDeviceTest {
    @Test
    fun followsCurrentPidAfterOpeningAndMasksBeforeSearch(): Unit =
        runBlocking {
            val application = ApplicationProvider.getApplicationContext<HelixApplication>()
            val service = DiagnosticReportService(application, application.appContainer.storage)
            val marker = UUID.randomUUID().toString()
            val beforeOpen = "before-$marker"
            val afterOpen = "after-$marker"
            val foreign = "other-$marker"
            val token = "ghp_" + "A".repeat(32)
            Log.i("HelixSynthetic", beforeOpen)
            var emitted = false
            val result =
                withTimeout(10_000) {
                    service.appLogs().first { lines ->
                        if (!emitted && lines.any { beforeOpen in it }) {
                            emitted = true
                            // Same UID, different PID. Its entry precedes the final current-process marker.
                            assertEquals(
                                0,
                                ProcessBuilder("/system/bin/log", "-t", "HelixSynthetic", foreign).start().waitFor(),
                            )
                            Log.i("HelixSynthetic", "$afterOpen $token")
                        }
                        lines.any { afterOpen in it }
                    }
                }
            assertFalse(result.any { foreign in it || token in it })
        }
}
