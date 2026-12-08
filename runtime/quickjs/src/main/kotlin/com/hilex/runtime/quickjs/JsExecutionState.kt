package com.hilex.runtime.quickjs

import android.os.IBinder
import android.os.Parcel
import android.os.RemoteException
import java.util.concurrent.ConcurrentHashMap

/** Snapshot on a live binding. FINISHED requires worker exit or rejection before worker creation. */
enum class JsExecutionState {
    PREPARING,
    EVALUATING,
    FINISHED,
}

internal class JsExecutionBindings {
    private val active = ConcurrentHashMap<String, IBinder>()

    fun <T> observe(
        id: String,
        endpoint: IBinder,
        execute: () -> T,
    ): T {
        check(active.putIfAbsent(id, endpoint) == null) { "Duplicate active JavaScript execution identity" }
        return try {
            execute()
        } finally {
            active.remove(id, endpoint)
        }
    }

    @Suppress("SwallowedException") // A disconnected endpoint cannot provide a fresh observation.
    fun state(id: String): JsExecutionState? {
        val endpoint = active[id] ?: return null
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeString(id)
            if (endpoint.transact(JsProtocol.CODE_STATE, data, reply, 0)) {
                val name = reply.readString()
                JsExecutionState.entries.find { it.name == name }
            } else {
                null
            }
        } catch (_: RemoteException) {
            null
        } finally {
            reply.recycle()
            data.recycle()
        }
    }
}
