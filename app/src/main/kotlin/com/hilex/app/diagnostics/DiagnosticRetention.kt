package com.hilex.app.diagnostics

internal const val DIAGNOSTIC_MIB = 1024L * 1024
internal const val DIAGNOSTIC_DAY = 86_400_000L

data class DiagnosticRetention(
    val normalDays: Int = 14,
    val failureDays: Int = 90,
    val budgetMiB: Int = 256,
) {
    init {
        require(normalDays in 1..365 && failureDays in normalDays..365)
        require(budgetMiB in 64..2048)
    }

    val budgetBytes: Long get() = budgetMiB * DIAGNOSTIC_MIB

    fun ttl(kind: DiagnosticKind): Long =
        when (kind) {
            DiagnosticKind.NORMAL, DiagnosticKind.LOG -> normalDays.toLong()
            DiagnosticKind.FAILURE -> failureDays.toLong()
            DiagnosticKind.ATTACHMENT -> 7L
            DiagnosticKind.FAILURE_ATTACHMENT -> 30L
            DiagnosticKind.TEMPORARY -> 1L
        } * DIAGNOSTIC_DAY
}

enum class DiagnosticKind {
    NORMAL,
    FAILURE,
    LOG,
    ATTACHMENT,
    FAILURE_ATTACHMENT,
    TEMPORARY,
}

internal data class DiagnosticRecord(
    val processInstance: String,
    val processSequence: Long,
    val owner: String?,
    val kind: DiagnosticKind,
    val event: String,
    val createdAt: Long,
    val body: String,
    val sequence: Long?,
    val context: DiagnosticContext,
) {
    init {
        require(processSequence > 0 && createdAt >= 0 && (sequence == null || sequence > 0))
        require(owner == null || DiagnosticContext.ID.matches(owner))
        require(EVENT.matches(event))
    }

    companion object {
        private val EVENT = Regex("[A-Za-z0-9_.-]{1,80}")
    }

    val id get() = "$processInstance-$processSequence"
    val source get() = event.substringBefore('.')
    val level get() = if (kind == DiagnosticKind.FAILURE) "error" else "info"
    val protectionKey get() = context.turnId ?: owner ?: id
}

internal data class DiagnosticContext(
    val sessionId: String? = null,
    val turnId: String? = null,
    val modelCallId: String? = null,
    val toolCallId: String? = null,
    val attempt: Int? = null,
    val toolName: String? = null,
    val operationClass: String? = null,
) {
    init {
        require(listOfNotNull(sessionId, turnId, modelCallId, toolCallId).all { ID.matches(it) })
        require(listOfNotNull(toolName, operationClass).all { it.matches(Regex("[A-Za-z0-9_.:-]{1,128}")) })
        require(attempt == null || attempt >= 0)
    }

    companion object {
        internal val ID = Regex("[A-Za-z0-9_-]{1,128}")
    }
}

internal data class DiagnosticFilter(
    val source: String? = null,
    val event: String? = null,
    val level: String? = null,
    val from: Long = 0,
    val through: Long = Long.MAX_VALUE,
    val sessionId: String? = null,
    val turnId: String? = null,
    val modelCallId: String? = null,
    val toolCallId: String? = null,
    val owner: String? = null,
    val keyword: String = "",
    val toolName: String? = null,
    val operationClass: String? = null,
    val keywordAliases: Set<String> = emptySet(),
) {
    init {
        require(from in 0..through)
    }

    fun matches(r: DiagnosticRecord) =
        r.createdAt in from..through &&
            source.accepts(r.source) && event.accepts(r.event) && level.accepts(r.level) && owner.accepts(r.owner) &&
            matchesContext(r.context) && matchesKeyword(r)

    private fun String?.accepts(value: String?) = this == null || this == value

    private fun matchesContext(context: DiagnosticContext) =
        sessionId.accepts(context.sessionId) && turnId.accepts(context.turnId) &&
            modelCallId.accepts(context.modelCallId) && toolCallId.accepts(context.toolCallId) &&
            toolName.accepts(context.toolName) && operationClass.accepts(context.operationClass)

    private fun matchesKeyword(r: DiagnosticRecord) =
        keyword.isEmpty() || r.source in keywordAliases || r.event in keywordAliases ||
            listOfNotNull(
                r.id,
                r.event,
                r.source,
                r.level,
                r.owner,
                r.context.turnId,
                r.context.sessionId,
                r.context.toolCallId,
                r.context.modelCallId,
                r.context.toolName,
                r.context.operationClass,
            ).any { it.contains(keyword, ignoreCase = true) }
}

internal data class DiagnosticCursor(
    val observedAt: Long,
    val id: String,
    val sequence: Long? = null,
)

internal enum class DiagnosticGapReason { UNRECOGNIZED_FILE, UNREADABLE_SEGMENT, INVALID_RECORD }

internal data class DiagnosticGap(
    val segment: String,
    val start: Long,
    val endExclusive: Long,
    val reason: DiagnosticGapReason,
)

internal data class DiagnosticPage(
    val entries: List<DiagnosticLogEntry>,
    val next: DiagnosticCursor?,
    val gaps: List<DiagnosticGap>,
)

internal data class DiagnosticArchiveConfig(
    val formatVersion: Int = 1,
    val policy: DiagnosticRetention = DiagnosticRetention(),
    val pinned: Set<String> = emptySet(),
    val lastSweep: Long = 0,
    val dropped: Long = 0,
) {
    init {
        require(formatVersion == 1 && pinned.size <= 10_000 && lastSweep >= 0 && dropped >= 0)
        require(pinned.all { it.matches(Regex("[A-Za-z0-9_-]{1,128}")) })
    }
}

data class DiagnosticArchiveRow(
    val id: String,
    val owner: String?,
    val kind: DiagnosticKind,
    val event: String,
    val createdAt: Long,
    val bytes: Long,
    val pinned: Boolean,
    val cleared: Boolean,
)

data class DiagnosticArchiveStatus(
    val policy: DiagnosticRetention,
    val bytes: Long,
    val byKind: Map<DiagnosticKind, Long>,
    val protectedBytes: Long,
    val dropped: Long,
    val unreadableFiles: Int,
    val rows: List<DiagnosticArchiveRow>,
)

internal data class DiagnosticLogEntry(
    val id: String,
    val source: String,
    val event: String,
    val owner: String?,
    val observedAt: Long,
    val sequence: Long?,
    val cleared: Boolean,
    val processInstance: String? = null,
    val processSequence: Long? = null,
    val level: String? = null,
    val context: DiagnosticContext = DiagnosticContext(),
    val measuredMs: Long? = null,
)
