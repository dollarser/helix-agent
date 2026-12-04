package com.hilex.app

import android.content.Context
import android.util.Log
import com.hilex.core.storage.AuxiliaryPreviewDatabase
import com.hilex.core.storage.PreviewDatabaseResetRequired
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Inspected before consumers start, but optional data never gates ordinary chat. */
internal class AuxiliaryPreviewMaintenance(
    private val context: Context,
) {
    class Issue(
        val request: PreviewDatabaseResetRequired?,
        val resetFailed: Boolean = false,
    )

    private val current = MutableStateFlow<Map<AuxiliaryPreviewDatabase, Issue>>(emptyMap())
    val issues = current.asStateFlow()

    @Synchronized
    fun inspectAll() {
        AuxiliaryPreviewDatabase.entries.forEach { refresh(it) }
    }

    @Synchronized
    @Suppress("TooGenericExceptionCaught") // Keep failed/partial actions visible and require fresh consent.
    fun confirm(
        database: AuxiliaryPreviewDatabase,
        issue: Issue,
    ) {
        if (current.value[database] !== issue || issue.request == null) return
        try {
            issue.request.confirm()
        } catch (failure: Exception) {
            Log.w("HelixStartup", "Auxiliary preview reset failed: $database", failure)
            refresh(database, resetFailed = true)
            return
        }
        refresh(database)
    }

    @Synchronized
    @Suppress("TooGenericExceptionCaught") // Read failures disable only this feature and never authorize reset.
    fun refresh(
        database: AuxiliaryPreviewDatabase,
        resetFailed: Boolean = false,
    ) {
        val issue =
            try {
                database.inspect(context)
                null
            } catch (required: PreviewDatabaseResetRequired) {
                Issue(required, resetFailed)
            } catch (failure: Exception) {
                Log.w("HelixStartup", "Auxiliary preview inspection failed: $database", failure)
                Issue(null, resetFailed)
            }
        current.value = if (issue == null) current.value - database else current.value + (database to issue)
    }
}
