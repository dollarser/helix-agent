package com.hilex.app.ui

import com.hilex.app.approval.AuditLogFilter
import com.hilex.app.diagnostics.DiagnosticFilter
import java.time.DateTimeException
import java.time.LocalDate
import java.time.ZoneId

private val displayOwner = Regex("display-[a-zA-Z0-9_-]+-[0-9]+")

/** Exact owner drill-down uses producer order; a partial owner remains a searchable keyword. */
internal fun browserFilter(
    operation: AuditLogFilter?,
    text: String,
    sources: Map<String, String>,
    events: Map<String, String>,
    zone: ZoneId = ZoneId.systemDefault(),
): DiagnosticFilter? {
    val dates = operation.dateBounds(zone) ?: return null
    val owner = text.takeIf { operation == null && displayOwner.matches(it) }
    val aliases =
        if (text.isBlank() || owner != null) {
            emptySet()
        } else {
            buildSet {
                sources.filterValues { it.contains(text, ignoreCase = true) }.keys.forEach(::add)
                events.filterValues { it.contains(text, ignoreCase = true) }.keys.forEach(::add)
            }
        }
    return DiagnosticFilter(
        source = operation?.let { "tool" },
        sessionId = operation?.sessionId,
        toolName = operation?.toolName,
        operationClass = operation?.operationClass?.name,
        from = dates.first,
        through = dates.last,
        owner = owner,
        keyword = if (owner == null) text else "",
        keywordAliases = aliases,
    )
}

private fun AuditLogFilter?.dateBounds(zone: ZoneId): LongRange? =
    try {
        val from =
            this?.fromDay?.let {
                LocalDate
                    .parse(it)
                    .atStartOfDay(zone)
                    .toInstant()
                    .toEpochMilli()
            } ?: 0L
        val through =
            this?.toDay?.let {
                LocalDate
                    .parse(it)
                    .plusDays(1)
                    .atStartOfDay(zone)
                    .toInstant()
                    .toEpochMilli() - 1
            } ?: Long.MAX_VALUE
        (from.coerceAtLeast(0)..through).takeUnless { it.isEmpty() }
    } catch (_: DateTimeException) {
        null
    } catch (_: ArithmeticException) {
        null
    }
