package com.hilex.app.proot

import android.content.Context
import android.provider.Settings
import com.hilex.core.storage.HelixStorage
import com.hilex.runtime.proot.ipc.DetachedJobBinding

/** Reboot proves old local processes cannot still execute; wall clocks and elapsed uptime do not. */
internal object DetachedJobBootProof {
    fun reviewReason(current: Int?): String =
        if (current != null) {
            "JOB_REBOOT_REQUIRED: reboot the device, then collect the original Job; nothing will be replayed."
        } else {
            "JOB_REQUIRES_REVIEW: execution interrupted; original ownership remains retained."
        }

    fun current(context: Context): Int? =
        try {
            Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT).takeIf { it >= 0 }
        } catch (_: Settings.SettingNotFoundException) {
            null
        } catch (_: SecurityException) {
            null
        }

    fun provesStopped(
        original: Int?,
        current: Int?,
    ): Boolean = original != null && original >= 0 && current != null && current > original

    /** If the launch boot is unknown, observe this boot and require a later reboot before release. */
    fun canSettle(
        storage: HelixStorage,
        binding: DetachedJobBinding,
        original: Int?,
        current: Int?,
    ): Boolean {
        if (original != null) return provesStopped(original, current)
        var stopped = false
        storage.withTransaction {
            check(ProotJobBindingStore(storage).resolveDetached(binding.sessionId, binding.toolCallId) == binding)
            if (current != null) storage.runtimeJobs.observeBoot(binding.toolCallId, current)
            val observed = requireNotNull(storage.runtimeJobs.proot(binding.toolCallId)).observedBoot
            stopped = provesStopped(observed, current)
        }
        return stopped
    }
}
