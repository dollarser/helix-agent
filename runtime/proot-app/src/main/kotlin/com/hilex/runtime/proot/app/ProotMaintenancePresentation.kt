package com.hilex.runtime.proot.app

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** UI receipt only. Installed state is always read from the runtime files, never inferred here. */
internal object ProotMaintenancePresentation {
    data class Receipt(
        val message: String,
        val details: String,
        val needsAttention: Boolean,
        val busy: Boolean,
    )

    private val changes = MutableStateFlow(0L)
    val revisions: StateFlow<Long> = changes
    private var active = false
    private var persistenceFailed = false

    @Synchronized
    fun begin(
        context: Context,
        message: Int,
    ): Boolean {
        if (active) return false
        persistenceFailed =
            !commitReceipt(context) {
                putBoolean("running", true)
                putString("messageKey", context.resources.getResourceEntryName(message))
                remove("details")
                remove("failed")
            }
        active = !persistenceFailed
        changes.value++
        return active
    }

    @Synchronized
    fun finish(
        context: Context,
        message: Int,
        failure: Throwable?,
    ) {
        persistenceFailed =
            !commitReceipt(context) {
                putBoolean("running", false)
                putString("messageKey", context.resources.getResourceEntryName(message))
                putBoolean("failed", failure != null)
                putString("details", failure?.message.orEmpty())
            }
        active = false
        changes.value++
    }

    @Synchronized
    fun receipt(context: Context): Receipt {
        val stored = store(context)
        val interrupted = stored.getBoolean("running", false) && !active
        val key = stored.getString("messageKey", null)
        val label =
            when {
                persistenceFailed -> {
                    R.string.proot_maintenance_unsaved
                }

                interrupted -> {
                    R.string.proot_maintenance_interrupted
                }

                else -> {
                    messages.firstOrNull { context.resources.getResourceEntryName(it) == key }
                }
            }
        return Receipt(
            label?.let { context.getString(it) }.orEmpty(),
            stored.getString("details", "").orEmpty(),
            persistenceFailed || interrupted || stored.getBoolean("failed", false),
            active,
        )
    }

    private val messages =
        RepairAction.entries.flatMap { listOf(it.progress, it.success) }.toSet() +
            setOf(R.string.proot_environment_in_use, R.string.proot_environment_action_failed)

    // KTX edit(commit = true) returns Unit; a failed receipt must not be reported as durable.
    @SuppressLint("UseKtx")
    private fun commitReceipt(
        context: Context,
        update: SharedPreferences.Editor.() -> Unit,
    ): Boolean = store(context).edit().apply(update).commit()

    private fun store(context: Context) = context.getSharedPreferences("proot-maintenance-ui", Context.MODE_PRIVATE)
}
