package com.hilex.app.network

import android.app.Service
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import com.hilex.core.policy.network.NativeNetwork

/** Debug-only, non-exported observation of the real subscriptions process. Never performs network I/O. */
class NativeDnsProbeService : Service() {
    private val messenger =
        Messenger(
            Handler(Looper.getMainLooper()) { request ->
                if (request.what == ARCHIVE_EVENT) {
                    val owner = requireNotNull(request.data.getString("owner"))
                    com.hilex.app.diagnostics.DiagnosticArchives.record(
                        com.hilex.app.diagnostics.DiagnosticKind.LOG,
                        "fixture.remote",
                        Process.myPid().toString(),
                        owner = owner,
                        observedAt = request.data.getLong("observedAt"),
                    )
                }
                val addresses = NativeNetwork.settings?.lookup("helix-dns-fixture.invalid").orEmpty()
                request.replyTo.send(
                    Message.obtain().apply {
                        data =
                            Bundle().apply {
                                putStringArrayList("addresses", ArrayList(addresses.map { it.hostAddress!! }))
                                putInt("pid", Process.myPid())
                                putLong("observedAt", System.currentTimeMillis())
                            }
                    },
                )
                true
            },
        )

    override fun onBind(intent: Intent) = messenger.binder

    companion object {
        const val ARCHIVE_EVENT = 1
    }
}
