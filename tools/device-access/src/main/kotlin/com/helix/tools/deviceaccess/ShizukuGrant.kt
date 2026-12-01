package com.helix.tools.deviceaccess

import android.os.RemoteException
import moe.shizuku.server.IShizukuService
import rikka.shizuku.Shizuku

enum class ShizukuGrant {
    GRANTED,
    DENIED,
    NO_BINDER,
    OLD_SERVICE,
    BINDER_CHANGED,
    UNREADABLE,
}

/** The SDK caches positive permission checks. Ask the service attached to this exact binder. */
fun readShizukuGrant(): ShizukuGrant =
    readShizukuGrant(
        currentBinder = Shizuku::getBinder,
        // An attached, denied client knows its API from the attach reply but cannot call getVersion over IPC.
        attachedVersion = Shizuku::getVersion,
        granted = { IShizukuService.Stub.asInterface(it).checkSelfPermission() },
    )

internal fun <B : Any> readShizukuGrant(
    currentBinder: () -> B?,
    attachedVersion: () -> Int,
    granted: (B) -> Boolean,
): ShizukuGrant =
    try {
        val binder = currentBinder()
        if (binder == null) {
            ShizukuGrant.NO_BINDER
        } else {
            val api = attachedVersion()
            val grant =
                when {
                    api < 0 -> ShizukuGrant.UNREADABLE
                    api < 13 -> ShizukuGrant.OLD_SERVICE
                    granted(binder) -> ShizukuGrant.GRANTED
                    else -> ShizukuGrant.DENIED
                }
            if (currentBinder() === binder) grant else ShizukuGrant.BINDER_CHANGED
        }
    } catch (_: RemoteException) {
        ShizukuGrant.UNREADABLE
    } catch (_: RuntimeException) {
        ShizukuGrant.UNREADABLE
    }
