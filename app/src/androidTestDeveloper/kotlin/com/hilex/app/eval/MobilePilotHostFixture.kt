package com.hilex.app.eval

import android.os.Bundle
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID

/** Two fixed checkpoints in the host-driven journey. Only the host runs device setup commands. */
internal class MobilePilotHostFixture {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    val run: UUID = UUID.fromString(checkNotNull(InstrumentationRegistry.getArguments().getString(ARG_RUN)))

    fun prepare() {
        checkpoint("prepare")
        MobileInteractionFixture().await("host-prepared Helix accessibility service") {
            com.hilex.extensions.mobileuse.automation.AutomationServiceController
                .isConnected()
        }
    }

    fun capture() = checkpoint("capture")

    private fun checkpoint(phase: String) {
        val marker = "mobile-pilot-$run-$phase"
        val acknowledgement = File(instrumentation.targetContext.filesDir, marker)
        check(!acknowledgement.exists()) { "Stale host checkpoint: $phase" }
        instrumentation.sendStatus(2, Bundle().apply { putString("stream", marker) })
        val deadline = SystemClock.elapsedRealtime() + 90_000
        while (!acknowledgement.exists()) {
            check(SystemClock.elapsedRealtime() < deadline) { "Host did not complete $phase" }
            SystemClock.sleep(100)
        }
        check(acknowledgement.delete()) { "Could not consume host checkpoint: $phase" }
    }

    companion object {
        private const val ARG_RUN = "helixMobilePilotHostRun"

        fun requested(): Boolean = InstrumentationRegistry.getArguments().containsKey(ARG_RUN)
    }
}
