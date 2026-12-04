package com.hilex.app.proot

import android.content.Context
import com.hilex.runtime.proot.app.ProotNative
import com.hilex.runtime.proot.app.ProotRuntimeInstaller
import com.hilex.runtime.proot.core.InstallOutcome
import com.hilex.runtime.proot.core.RootFsInstaller

/** Each job suite owns its prerequisite instead of depending on JUnit class ordering. */
internal fun ensureInstalledRuntime(context: Context) {
    val outcome =
        RootFsInstaller.install(
            ProotRuntimeInstaller.buildInstallRequest(
                context,
                ProotRuntimeInstaller.loadEmbeddedLock(context),
                ProotNative.pageSizeBytes(),
                System.currentTimeMillis(),
            ),
        )
    check(outcome is InstallOutcome.Success) { "Embedded runtime installation failed: $outcome" }
}
