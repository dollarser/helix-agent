package com.hilex.runtime.proot.app

import android.app.Service
import android.content.Intent
import android.os.IBinder
import com.hilex.runtime.proot.ipc.ProotRuntimeProtocol
import com.hilex.runtime.proot.ipc.ProotRuntimeServiceBinder

/**
 * The host binds its non-exported :proot service by explicit component. Each transaction
 * verifies its live caller in [ProotRuntimeServiceBinder]. The last unbind releases the binding.
 */
class ProotRuntimeService : Service() {
    override fun onBind(intent: Intent): IBinder? {
        // DEBUG-only null-bind seam (same house pattern as the TX_DEBUG_SELF_KILL
        // seam): lets the device test drive the client's onNullBinding path
        // (immediate BIND_REFUSED, never a fake timeout). Release ignores it.
        if (BuildConfig.DEBUG && intent.getBooleanExtra(ProotRuntimeProtocol.EXTRA_DEBUG_NULL_BIND, false)) {
            return null
        }
        // The manifest is derived fresh per bind (see ProotHandshakeManifest): a
        // rebinding process inherits no authority from a previous incarnation.
        // The verifier runs per-transaction inside the binder (see its KDoc);
        // debug builds additionally enable the crash-injection seam so the device
        // test can drive the binder-death path.
        return ProotRuntimeServiceBinder(
            manifestProvider = { ProotHandshakeManifest.build(this) },
            callerVerifier = { uid -> ProotCallerVerifier.verify(this, uid) },
            debugSelfKill = BuildConfig.DEBUG,
            jobHandler = ProotJobRunner.get(this),
        )
    }

    override fun onUnbind(intent: Intent): Boolean = false
}
