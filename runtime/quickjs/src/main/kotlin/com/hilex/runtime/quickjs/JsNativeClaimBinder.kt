package com.hilex.runtime.quickjs

import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.Process
import java.util.concurrent.atomic.AtomicReference

/** The bound component exposes only claim transactions. Execution/control require the granted endpoint. */
internal class JsNativeClaimBinder(
    private val watchdog: JsNativeWatchdog,
    private val executionEndpoint: (String) -> IBinder,
) : Binder() {
    override fun onTransact(
        code: Int,
        data: Parcel,
        reply: Parcel?,
        flags: Int,
    ): Boolean {
        if (code != JsProtocol.CODE_CLAIM_NATIVE && code != JsProtocol.CODE_CLAIM_RETIREMENT) {
            return super.onTransact(code, data, reply, flags)
        }
        check(getCallingUid() == Process.myUid())
        val response = requireNotNull(reply)
        val executionId = requireNotNull(data.readString()).also { require(it.isNotBlank()) }
        val retirement = code == JsProtocol.CODE_CLAIM_RETIREMENT
        val acquired = owner.compareAndSet(null, executionId) || (retirement && owner.get() == executionId)
        response.writeNoException()
        if (acquired) {
            response.writeInt(JsProtocol.CLAIM_GRANTED)
            response.writeStrongBinder(if (retirement) retirementEndpoint else executionEndpoint(executionId))
        } else {
            response.writeInt(JsProtocol.CLAIM_BUSY)
        }
        return true
    }

    private val retirementEndpoint =
        object : Binder() {
            override fun onTransact(
                code: Int,
                data: Parcel,
                reply: Parcel?,
                flags: Int,
            ): Boolean {
                if (code != JsProtocol.CODE_TERMINATE_NATIVE) return super.onTransact(code, data, reply, flags)
                check(getCallingUid() == Process.myUid())
                watchdog.requestStop()
                return true
            }
        }

    private companion object {
        // Never reset: even a recreated Service in this process cannot admit another execution.
        val owner = AtomicReference<String?>(null)
    }
}
