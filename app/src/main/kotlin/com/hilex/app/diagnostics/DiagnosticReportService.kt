package com.hilex.app.diagnostics

import android.app.Application
import com.hilex.core.policy.DiagnosticRedaction
import com.hilex.core.storage.SearchText
import com.hilex.core.storage.dao.LogSessionRow
import com.hilex.core.storage.dao.LogTurnRow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** User-triggered local diagnostics; process snapshots and per-turn traces are separate reads. */
@Suppress("TooManyFunctions") // UI facade for the distinct user-triggered diagnostic operations.
class DiagnosticReportService(
    application: Application,
    private val storage: com.hilex.core.storage.HelixStorage,
    private val pluginPerformance: () -> kotlinx.serialization.json.JsonObject = { buildJsonObject {} },
) {
    suspend fun logSessions(
        query: String,
        limit: Int = 100,
    ): List<LogSession> =
        withContext(Dispatchers.IO) {
            require(limit >= 0)
            val text = query.trim()
            val rows =
                if (text.isEmpty()) {
                    storage.turnTraces.recentLogSessions(limit)
                } else {
                    storage.turnTraces.findLogSessions(text, SearchText.fold(text), limit)
                }
            rows.map(LogSessionRow::toLogSession)
        }

    suspend fun sessionLog(sessionId: String): SessionLog? =
        withContext(Dispatchers.IO) {
            storage.turnTraces.sessionLog(sessionId)?.let {
                SessionLog(it.session.toLogSession(), it.turns.map(LogTurnRow::toLogTurn))
            }
        }

    suspend fun logTurnContext(turnId: String): LogTurnContext? =
        withContext(Dispatchers.IO) {
            storage.turnTraces.logTurnContext(turnId)?.let {
                LogTurnContext(LogSession(it.sessionId, it.sessionTitle), it.number, it.turn.toLogTurn())
            }
        }

    suspend fun hasTurn(turnId: String): Boolean =
        turnId.isNotBlank() &&
            withContext(Dispatchers.IO) {
                storage.turnTraces.hasTurn(turnId) ||
                    queryEvents(DiagnosticFilter(turnId = turnId), limit = 1).entries.isNotEmpty()
            }

    suspend fun turnTrace(turnId: String): TurnTrace? =
        withContext(Dispatchers.IO) {
            storage.turnTraces.snapshot(turnId)?.projectTurnTrace { message ->
                storage.messages.readContentBounded(message, MAX_RESULT_ENVELOPE_BYTES)
            }
        }

    internal fun appLogs() = AppLogReader.follow()

    suspend fun retentionStatus(): DiagnosticArchiveStatus = withContext(Dispatchers.IO) { DiagnosticArchives.status() }

    suspend fun setRetention(policy: DiagnosticRetention) =
        withContext(Dispatchers.IO) {
            DiagnosticArchives.configure(policy)
        }

    suspend fun pinDiagnostic(
        id: String,
        pinned: Boolean,
    ) = withContext(Dispatchers.IO) {
        DiagnosticArchives.pin(id, pinned)
    }

    suspend fun diagnosticDetail(id: String): String? = withContext(Dispatchers.IO) { DiagnosticArchives.detail(id) }

    /** Query retained observations directly, including identities whose conversation was deleted. */
    internal suspend fun queryEvents(
        filter: DiagnosticFilter = DiagnosticFilter(),
        cursor: DiagnosticCursor? = null,
        limit: Int = 100,
    ): DiagnosticPage =
        withContext(Dispatchers.IO) { DiagnosticArchives.query(filter, cursor, limit) { ensureActive() } }

    internal suspend fun clearEvents(filter: DiagnosticFilter): Int =
        withContext(Dispatchers.IO) { DiagnosticArchives.clear(filter) }

    suspend fun cleanDiagnostics() = withContext(Dispatchers.IO) { DiagnosticArchives.clean() }

    fun diagnosticStorageFailure(): Boolean = DiagnosticArchives.failure != null

    private val store = ProcessEvidenceStore(application)
    private val version = application.packageManager.getPackageInfo(application.packageName, 0).versionName ?: "unknown"
    private val applicationId = application.packageName

    suspend fun preview(): String =
        withContext(Dispatchers.IO) {
            buildJsonObject {
                put("format", "helix.process-diagnostics")
                put("appVersion", version)
                put("applicationId", applicationId)
                put("evidence", Json.parseToJsonElement(DiagnosticBundlePreview.collect(store).encode()))
                put("pluginPerformance", pluginPerformance())
            }.toString().also {
                check(it.toByteArray(Charsets.UTF_8).size <= DiagnosticBundlePreview.MAX_ENCODED_BYTES + 12 * 1024)
                DiagnosticArchives.record(DiagnosticKind.NORMAL, "diagnostic.preview", it)
            }
        }
}

data class LogSession(
    val id: String,
    val title: String,
)

data class SessionLog(
    val session: LogSession,
    val turns: List<LogTurn>,
)

data class LogTurn(
    val id: String,
    val startedAt: Long,
    val summary: String?,
)

data class LogTurnContext(
    val session: LogSession,
    val number: Int,
    val turn: LogTurn,
)

private fun LogSessionRow.toLogSession() = LogSession(id, title)

private val summaryWhitespace = Regex("[\\p{Z}\\s\\p{Cc}]+")

internal fun LogTurnRow.toLogTurn(): LogTurn {
    val text = summary?.let { DiagnosticRedaction.redact(it) }?.replace(summaryWhitespace, " ")?.trim()
    return LogTurn(id, startedAt, text?.ifEmpty { null })
}
