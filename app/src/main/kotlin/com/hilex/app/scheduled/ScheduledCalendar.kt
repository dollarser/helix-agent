package com.hilex.app.scheduled

import com.hilex.core.model.ReminderRepeat
import com.hilex.core.model.ReminderTime
import com.hilex.core.storage.scheduled.ScheduledAgentRule
import com.hilex.core.storage.scheduled.ScheduledAgentStore
import com.hilex.core.storage.scheduled.ScheduledOccurrence
import com.hilex.core.storage.scheduled.ScheduledRuleSnapshot
import java.time.LocalDateTime

/** Owns calendar slots and wake projection; it cannot submit or replay an attempt. */
internal class ScheduledCalendar(
    private val store: ScheduledAgentStore,
    private val wake: ScheduledAgentWake,
    private val clock: () -> Long,
) {
    suspend fun reconcile() {
        for (rule in store.dao.rules()) {
            val due = rule.nextAt?.takeIf { rule.enabled } ?: continue
            if (clock() - due <= ScheduledAgentService.MISSED_GRACE) {
                project(rule)
            } else {
                skipMissed(rule, due)
                store.dao.rule(rule.id)?.let { project(it) }
            }
        }
    }

    private suspend fun skipMissed(
        rule: ScheduledAgentRule,
        due: Long,
    ) {
        // Recovery is not a fresh clock execution authorization; never catch up.
        store.transaction {
            val current = store.dao.rule(rule.id)
            if (current?.revision != rule.revision || current.nextAt != due) return@transaction
            if (store.dao.occurrence(rule.id, rule.revision, due) == null) {
                store.dao.save(
                    ScheduledOccurrence(
                        rule.id,
                        rule.revision,
                        due,
                        ScheduledRuleSnapshot.encode(rule),
                        "MISSED",
                        clock(),
                        skippedThrough = clock(),
                    ),
                )
            }
            advance(rule, due)
        }
    }

    suspend fun canCancelFuture(rule: ScheduledAgentRule): Boolean =
        rule.nextAt?.let { store.dao.attemptsAt(rule.id, rule.revision, it) == 0 } == true

    fun nextFor(
        draft: ScheduledAgentRule,
        previous: ScheduledAgentRule?,
    ): Long? {
        val unchanged = previous?.enabled == true && draft.enabled && sameCalendar(previous, draft)
        val next =
            when {
                !draft.enabled -> null
                unchanged -> previous.nextAt
                else -> time(draft).next(clock())
            }
        require(!draft.enabled || unchanged || next != null)
        require(next == null || unchanged || next > clock())
        return next
    }

    private fun sameCalendar(
        left: ScheduledAgentRule,
        right: ScheduledAgentRule,
    ): Boolean = left.localTime == right.localTime && left.zone == right.zone && left.repeat == right.repeat

    suspend fun advance(
        rule: ScheduledAgentRule,
        due: Long,
    ) {
        val next = time(rule).next(maxOf(clock(), due))
        store.dao.save(
            rule.copy(
                enabled = next != null,
                nextAt = next,
                status =
                    if (next ==
                        null
                    ) {
                        "FINISHED"
                    } else {
                        "PENDING"
                    },
                updatedAt = clock(),
            ),
        )
    }

    suspend fun project(rule: ScheduledAgentRule) {
        if (rule.enabled && rule.nextAt != null) {
            wake.schedule(rule)
            store.transaction {
                val current = store.dao.rule(rule.id)
                if (current?.revision == rule.revision &&
                    current.nextAt == rule.nextAt
                ) {
                    store.dao.save(current.copy(status = "ENQUEUED"))
                }
            }
        }
    }

    private fun time(rule: ScheduledAgentRule) =
        ReminderTime(LocalDateTime.parse(rule.localTime), rule.zone, ReminderRepeat.valueOf(rule.repeat))

    fun validate(rule: ScheduledAgentRule) {
        require(rule.id.isNotBlank() && rule.id.length <= 200 && rule.sessionId.isNotBlank())
        require(
            rule.title.isNotBlank() && rule.title.length <= 160 && rule.prompt.isNotBlank() &&
                rule.prompt.length <= 6000,
        )
        time(rule).first()
    }

    /** Called inside the admission transaction. Calendar slots always belong to clock deliveries. */
    suspend fun immediateSlot(rule: ScheduledAgentRule): Long {
        val calendar = time(rule)
        var due = clock()
        while (calendar.next(due - 1) == due || store.dao.occurrence(rule.id, rule.revision, due) != null) due++
        return due
    }
}
