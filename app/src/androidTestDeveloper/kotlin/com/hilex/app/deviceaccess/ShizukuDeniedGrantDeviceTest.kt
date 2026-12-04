package com.hilex.app.deviceaccess

import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.tools.deviceaccess.ShizukuGrant
import com.hilex.tools.deviceaccess.readShizukuGrant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import rikka.shizuku.Shizuku

class ShizukuDeniedGrantDeviceTest {
    /** The runner starts Shizuku and revokes Helix externally before starting this process. */
    @Test fun attachedDeniedClientReadsDenialWithoutPrivilegedVersionRpc() {
        val fixture = InstrumentationRegistry.getArguments().getString("shizukuDeniedFixture")
        assumeTrue(fixture != null)
        require(fixture == "true")
        val deadline = SystemClock.elapsedRealtime() + 10_000
        while (!attached() && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(50)
        assertTrue("Fixture requires an attached Shizuku API 13+ service", attached())
        assertEquals(ShizukuGrant.DENIED, readShizukuGrant())
    }

    private fun attached() = Shizuku.pingBinder() && Shizuku.getVersion() >= 13
}
