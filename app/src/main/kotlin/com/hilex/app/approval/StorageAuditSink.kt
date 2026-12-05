package com.hilex.app.approval

import com.hilex.core.model.DispatchOutcomeCode
import com.hilex.core.model.ToolOperationClass
import com.hilex.core.storage.HelixStorage
import com.hilex.tools.framework.AuditSink
import com.hilex.tools.framework.DecisionSource
import com.hilex.tools.framework.DispatchAuditEvent

/** Commits the dispatcher facts needed for recovery and result handling. Storage failures propagate. */
class StorageAuditSink(
    private val storage: HelixStorage,
) : AuditSink {
    override fun record(event: DispatchAuditEvent) {
        storage.withTransaction {
            storage.toolCalls.recordDispatch(
                event.sessionId,
                event.turnId,
                event.correlationId,
                event.toolName,
                event.toolVersion,
                event.executionStartedAt != null,
                jobObservation(event),
                correctableRejection(event.code, event.decisionSource, event.executionStartedAt),
            )
        }
    }

    companion object {
        internal fun jobObservation(event: DispatchAuditEvent): String? =
            event.executionDetail
                ?.takeIf { event.jobObservation && event.code == DispatchOutcomeCode.SUCCESS }
                ?.toString()

        internal fun correctableRejection(
            code: DispatchOutcomeCode,
            source: DecisionSource,
            startedAt: Long?,
        ): Boolean =
            code == DispatchOutcomeCode.INVALID_ARGUMENTS && source == DecisionSource.FRAMEWORK && startedAt == null
    }
}

/** The audit page filter (roadmap HXA-036: 会话、工具、风险和日期). */
data class AuditLogFilter(
    val sessionId: String? = null,
    val toolName: String? = null,
    val operationClass: ToolOperationClass? = null,
    /** Inclusive start day, ISO `yyyy-MM-dd` (system zone). */
    val fromDay: String? = null,
    /** Inclusive end day, ISO `yyyy-MM-dd` (system zone). */
    val toDay: String? = null,
    val keyword: String = "",
) {
    init {
        require(keyword.length <= 256)
    }

    val isEmpty: Boolean
        get() =
            sessionId == null &&
                toolName == null &&
                operationClass == null &&
                fromDay == null &&
                toDay == null && keyword.isBlank()

    companion object {
        /** Builds a filter from the audit page's raw UI state (blank date inputs mean "no bound"). */
        fun fromUi(
            sessionId: String?,
            toolName: String?,
            operationClass: ToolOperationClass?,
            fromDayRaw: String,
            toDayRaw: String,
            keyword: String = "",
        ) = AuditLogFilter(
            sessionId = sessionId,
            toolName = toolName,
            operationClass = operationClass,
            fromDay = fromDayRaw.takeIf { it.isNotBlank() },
            toDay = toDayRaw.takeIf { it.isNotBlank() },
            keyword = keyword.trim(),
        )
    }
}
