package com.hilex.app.scheduled

import com.hilex.core.storage.scheduled.ScheduledAgentRule
import com.hilex.core.storage.scheduled.ScheduledAgentStore
import com.hilex.core.storage.scheduled.ScheduledAttempt
import com.hilex.core.storage.scheduled.ScheduledOccurrence
import com.hilex.core.storage.scheduled.ScheduledRuleSnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Room owns admission/occurrences. Jobs and wake projections cannot authorize or replay a task. */
@Suppress("TooManyFunctions") // One durable rule/attempt lifecycle, with explicit UI and clock entry points.
class ScheduledAgentService(
    private val store: ScheduledAgentStore,
    private val execution: ScheduledAgentExecution,
    private val wake: ScheduledAgentWake,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val calendar = ScheduledCalendar(store, wake, clock)
    private val producers = ConcurrentHashMap<String, Job>()
    private val producerExits = MutableStateFlow(0L)
    private val userActions = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    internal val openRequest = kotlinx.coroutines.flow.MutableStateFlow<ScheduledOpenRequest?>(null)
    val rules = store.dao.observeRules()
    val occurrences = store.dao.observeOccurrences()
    val failure = kotlinx.coroutines.flow.MutableStateFlow(false)

    fun occurrencesForRule(ruleId: String) = store.dao.occurrencesForRule(ruleId)

    suspend fun sessions() = withContext(Dispatchers.IO) { execution.sessions() }

    fun close() = userActions.cancel()

    // Failed UI actions remain visible; no execution success receipt is returned.
    fun retryAsync(
        id: String,
        revision: Long,
        due: Long,
        expectedAttempt: String,
    ): Job = userAction { retry(id, revision, due, expectedAttempt) }

    fun runNow(
        ruleId: String,
        revision: Long,
    ): Job = userAction { runConfirmedNow(ruleId, revision) }

    @Suppress("TooGenericExceptionCaught")
    private fun userAction(action: suspend () -> Unit): Job =
        userActions.launch {
            try {
                failure.value = false
                action()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                failure.value = true
            }
        }

    suspend fun prepare(
        draft: ScheduledAgentRule,
        maxRuntimeMillis: Long = draft.runtimeBudgetMillis,
    ): PreparedScheduledRule =
        withContext(Dispatchers.IO) {
            calendar.validate(draft)
            require(maxRuntimeMillis > 0)
            val scope = execution.scope(draft.sessionId, maxRuntimeMillis)
            PreparedScheduledRule(
                draft.copy(
                    scopeJson = scope.encode(),
                    scopeHash = scope.hash,
                    creator = "LOCAL_USER",
                    nextAt = calendar.nextFor(draft, store.dao.rule(draft.id)),
                ),
                scope,
            )
        }

    suspend fun save(prepared: PreparedScheduledRule) =
        withContext(Dispatchers.IO) {
            val draft = prepared.rule
            calendar.validate(draft)
            check(
                execution.scope(draft.sessionId, draft.runtimeBudgetMillis).hash == draft.scopeHash,
            ) { "Scheduled scope changed" }
            var cancel: ScheduledAgentRule? = null
            val saved =
                store.transaction {
                    val previous = store.dao.rule(draft.id)
                    check(previous == null || previous.revision == draft.revision)
                    require(store.dao.rules().count { it.enabled && it.id != draft.id } < MAX_RULES || !draft.enabled)
                    val next = calendar.nextFor(draft, previous)
                    check(next == draft.nextAt) { "Scheduled time changed since review" }
                    if (previous != null && calendar.canCancelFuture(previous)) cancel = previous
                    val rule =
                        draft.copy(
                            revision = (previous?.revision ?: 0) + 1,
                            nextAt = next,
                            status =
                                if (!draft.enabled) {
                                    "PAUSED"
                                } else if (next ==
                                    null
                                ) {
                                    "FINISHED"
                                } else {
                                    "PENDING"
                                },
                            updatedAt = clock(),
                        )
                    store.dao.save(rule)
                    rule
                }
            cancel?.let { wake.cancelFuture(it) }
            calendar.project(saved)
        }

    suspend fun pause(
        id: String,
        expectedRevision: Long,
    ) = withContext(Dispatchers.IO) {
        var cancel: ScheduledAgentRule? = null
        store.transaction {
            val rule = requireNotNull(store.dao.rule(id))
            check(rule.revision == expectedRevision)
            if (calendar.canCancelFuture(rule)) cancel = rule
            store.dao.save(
                rule.copy(
                    enabled = false,
                    nextAt = null,
                    revision = rule.revision + 1,
                    status = "PAUSED",
                    updatedAt = clock(),
                ),
            )
        }
        cancel?.let { wake.cancelFuture(it) }
    }

    /** The only automatic entry. Duplicate/stale/early/missed clocks never grant a second attempt. */
    suspend fun fire(
        id: String,
        revision: Long,
        due: Long,
    ): String? =
        withContext(Dispatchers.IO) {
            val producer = requireNotNull(currentCoroutineContext()[Job])
            val existing =
                store.dao
                    .occurrence(id, revision, due)
                    ?.takeIf { it.outcome in ACTIVE }
                    ?.lastAttemptId
            refreshAttempts()
            val current = store.dao.rule(id) ?: return@withContext existing
            if (!current.enabled || current.revision != revision || current.nextAt != due) return@withContext existing
            if (due > clock()) {
                wake.schedule(current, afterCurrent = true)
                return@withContext existing
            }
            val attempt = store.transaction { admit(current, revision, due, producer) }
            try {
                if (attempt != null) execute(current, attempt)
            } finally {
                withContext(NonCancellable) { store.dao.rule(id)?.let { calendar.project(it) } }
            }
            attempt?.id ?: existing
        }

    /** A new user action, not a clock delivery or replay. Never project or advance the calendar. */
    private suspend fun runConfirmedNow(
        ruleId: String,
        revision: Long,
    ) {
        val producer = requireNotNull(currentCoroutineContext()[Job])
        refreshAttempts()
        val rule = requireNotNull(store.dao.rule(ruleId))
        check(rule.revision == revision && rule.creator == "LOCAL_USER" && rule.scopeHash.isNotBlank())
        check(rule.status != "SCOPE_CHANGED" && scopeMatches(rule)) { "Scheduled scope changed" }
        val attempt =
            store.transaction {
                val current = requireNotNull(store.dao.rule(ruleId))
                check(current.revision == revision && current.scopeHash == rule.scopeHash)
                check(current.status != "SCOPE_CHANGED")
                check(store.dao.activeForSession(rule.sessionId, includeUnknown = false) == 0)
                check(!execution.isBusy(rule.sessionId))
                val due = calendar.immediateSlot(current)
                val admitted = newAttempt(current, due, producer)
                store.dao.save(
                    ScheduledOccurrence(
                        ruleId,
                        revision,
                        due,
                        ScheduledRuleSnapshot.encode(current),
                        "ADMITTING",
                        clock(),
                        admitted.id,
                    ),
                )
                store.dao.save(admitted)
                admitted
            }
        execute(rule, attempt)
    }

    /** Explicit replay, still bound to the original occurrence, scope and destination. */
    suspend fun retry(
        id: String,
        revision: Long,
        due: Long,
        expectedAttempt: String,
    ) = withContext(Dispatchers.IO) {
        val producer = requireNotNull(currentCoroutineContext()[Job])
        refreshAttempts()
        val occurrence = requireNotNull(store.dao.occurrence(id, revision, due))
        val rule = ScheduledRuleSnapshot.decode(occurrence.ruleJson)
        check(rule.scopeHash.isNotBlank()) { "RESTORE_RECONFIRM_REQUIRED" }
        check(execution.scope(rule.sessionId, rule.runtimeBudgetMillis).hash == rule.scopeHash)
        if (occurrence.lastAttemptId.isNotEmpty()) {
            val previous = requireNotNull(store.dao.attempt(occurrence.lastAttemptId))
            val fact = execution.lookup(previous)
            check(fact == null || (!fact.live && fact.state in TERMINAL))
        }
        val attempt =
            store.transaction {
                val latest = requireNotNull(store.dao.occurrence(id, revision, due))
                check(latest.lastAttemptId == expectedAttempt)
                check(latest.outcome in REPLAYABLE)
                check(store.dao.activeForSession(rule.sessionId, includeUnknown = false) == 0)
                check(!execution.isBusy(rule.sessionId))
                val attempt = newAttempt(rule, due, producer)
                store.dao.save(attempt)
                store.dao.save(latest.copy(outcome = "ADMITTING", lastAttemptId = attempt.id, recordedAt = clock()))
                attempt
            }
        execute(rule, attempt)
    }

    suspend fun stop(id: String) =
        withContext(Dispatchers.IO) {
            val attempt =
                store.transaction {
                    val current = requireNotNull(store.dao.attempt(id))
                    check(current.state in ACTIVE || current.state == "UNKNOWN")
                    current.copy(state = "STOP_REQUESTED").also { store.dao.save(it) }
                }
            val producer = producers[id]
            if (producer != null) producer.cancelAndJoin()
            val current = requireNotNull(store.dao.attempt(id))
            if (current.state in ACTIVE || current.state == "UNKNOWN") {
                val fact = execution.stopAndAwait(current, "SCHEDULED_USER_STOP")
                finish(current, stoppedOutcome(fact, true), fact?.turnId.orEmpty())
            }
        }

    /** Recovery observes existing Turn facts; it never calls submit/retry. Missed calendars skip. */
    suspend fun reconcile() =
        withContext(Dispatchers.IO) {
            refreshAttempts()
            calendar.reconcile()
        }

    /** Idle screens observe only Room. A detached physically-live Turn is the sole timed recheck. */
    suspend fun observeRecovery() {
        store.dao.observeUnfinishedIds().distinctUntilChanged().collectLatest { ids ->
            if (ids.isNotEmpty()) {
                combine(execution.recoveryChanges, producerExits) { _, _ -> Unit }.collect {
                    while (refreshAttempts()) delay(1000)
                }
            }
        }
    }

    suspend fun refreshAttempts(): Boolean =
        withContext(Dispatchers.IO) {
            var detachedLive = false
            store.dao.unfinished().forEach { attempt ->
                if (producers[attempt.id]?.isCompleted == false) return@forEach
                val fact = execution.lookup(attempt)
                if (fact == null && attempt.state == "UNKNOWN") return@forEach
                val state =
                    when {
                        fact == null -> "INTERRUPTED"
                        fact.waitingApproval -> "WAITING"
                        fact.live -> "RUNNING"
                        else -> outcome(fact)
                    }
                if (fact?.live == true) detachedLive = true
                if (state != attempt.state || (fact != null && fact.turnId != attempt.turnId)) {
                    finish(attempt, state, fact?.turnId.orEmpty(), expected = attempt)
                }
            }
            detachedLive
        }

    @Suppress("TooGenericExceptionCaught") // Persist failure/unknown; never turn an exception into success.
    private suspend fun execute(rule: ScheduledAgentRule, initial: ScheduledAttempt) {
        var attempt = initial
        try {
            val admitted = requireNotNull(store.dao.attempt(attempt.id))
            if (!validateAdmitted(rule, admitted)) return
            withTimeout(rule.runtimeBudgetMillis) {
                val turn = execution.submit(rule, attempt)
                attempt = attempt.copy(turnId = turn, state = "RUNNING")
                store.transaction {
                    val current = requireNotNull(store.dao.attempt(attempt.id))
                    store.dao.save(
                        current.copy(
                            turnId = turn,
                            state =
                                if (current.state ==
                                    "STOP_REQUESTED"
                                ) {
                                    current.state
                                } else {
                                    "RUNNING"
                                },
                        ),
                    )
                }
                observeAttempt(attempt, turn)
            }
        } catch (_: TimeoutCancellationException) {
            withContext(NonCancellable) {
                val fact = execution.stopAndAwait(attempt, "SCHEDULED_TIMEOUT")
                finish(attempt, stoppedOutcome(fact, false), fact?.turnId.orEmpty())
            }
        } catch (cancel: CancellationException) {
            withContext(NonCancellable) {
                val userStop = store.dao.attempt(attempt.id)?.state == "STOP_REQUESTED"
                val fact =
                    execution.stopAndAwait(
                        attempt,
                        if (userStop) "SCHEDULED_USER_STOP" else "SCHEDULED_INTERRUPTED",
                    )
                finish(attempt, stoppedOutcome(fact, userStop), fact?.turnId.orEmpty())
            }
            throw cancel
        } catch (_: Exception) {
            val observed = execution.lookup(attempt)
            val fact =
                if (observed?.live ==
                    true
                ) {
                    execution.stopAndAwait(attempt, "SCHEDULED_INTERRUPTED")
                } else {
                    observed
                }
            finish(attempt, if (fact == null) "FAILED" else outcome(fact), fact?.turnId.orEmpty())
        }
    }

    private suspend fun observeAttempt(
        attempt: ScheduledAttempt,
        turn: String,
    ) {
        var last: ScheduledTurnFact? = null
        execution.observe(turn).collect { fact ->
            last = fact
            store.transaction {
                val current = requireNotNull(store.dao.attempt(attempt.id))
                val state = if (fact.waitingApproval) "WAITING" else "RUNNING"
                if (current.state in setOf("RUNNING", "WAITING") && current.state != state) {
                    store.dao.save(current.copy(state = state))
                }
            }
        }
        finish(attempt, last?.let(::outcome) ?: "UNKNOWN", turn)
    }

    // A missing/deleted configuration fails closed and pauses future execution, never a success fallback.
    @Suppress("TooGenericExceptionCaught")
    private suspend fun scopeMatches(rule: ScheduledAgentRule): Boolean =
        try {
            execution.scope(rule.sessionId, rule.runtimeBudgetMillis).hash == rule.scopeHash
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            false
        }

    private suspend fun validateAdmitted(
        rule: ScheduledAgentRule,
        attempt: ScheduledAttempt,
    ): Boolean {
        if (attempt.state == "STOP_REQUESTED") finish(attempt, "CANCELLED", "")
        if (attempt.state != "ADMITTING") return false
        val valid = scopeMatches(rule)
        if (!valid) {
            store.transaction {
                val current = store.dao.rule(rule.id)
                if (current?.revision == rule.revision) {
                    store.dao.save(current.copy(enabled = false, nextAt = null, status = "SCOPE_CHANGED"))
                }
                val latest = requireNotNull(store.dao.attempt(attempt.id))
                store.dao.save(latest.copy(detail = "SCOPE_CHANGED"))
            }
            finish(attempt, "FAILED", "")
        }
        return valid
    }

    private suspend fun admit(
        expected: ScheduledAgentRule,
        revision: Long,
        due: Long,
        producer: Job,
    ): ScheduledAttempt? {
        val rule = store.dao.rule(expected.id)
        if (rule == null || !matches(rule, revision, due) ||
            store.dao.occurrence(rule.id, revision, due) != null
        ) {
            return null
        }
        val outcome =
            when {
                clock() - due > MISSED_GRACE -> "MISSED"
                store.dao.activeForSession(rule.sessionId) > 0 || execution.isBusy(rule.sessionId) -> "BUSY"
                else -> "ADMITTING"
            }
        val attempt = if (outcome == "ADMITTING") newAttempt(rule, due, producer) else null
        store.dao.save(
            ScheduledOccurrence(
                rule.id,
                revision,
                due,
                ScheduledRuleSnapshot.encode(rule),
                outcome,
                clock(),
                attempt?.id.orEmpty(),
                if (outcome == "MISSED") clock() else null,
            ),
        )
        attempt?.let { store.dao.save(it) }
        calendar.advance(rule, due)
        return attempt
    }

    private suspend fun finish(
        attempt: ScheduledAttempt,
        state: String,
        turn: String,
        expected: ScheduledAttempt? = null,
    ) = store.transaction {
        val current = requireNotNull(store.dao.attempt(attempt.id))
        if (expected != null && current != expected) return@transaction
        if (current.state !in ACTIVE && current.state != "UNKNOWN") return@transaction
        store.dao.save(
            current.copy(
                state = state,
                turnId = turn.ifEmpty { current.turnId },
                completedAt = if (state in ACTIVE) null else clock(),
            ),
        )
        val occurrence = requireNotNull(store.dao.occurrence(attempt.ruleId, attempt.revision, attempt.dueAt))
        if (occurrence.lastAttemptId ==
            attempt.id
        ) {
            store.dao.save(occurrence.copy(outcome = state, recordedAt = clock()))
        }
    }

    suspend fun occurrenceOutcome(
        id: String,
        revision: Long,
        due: Long,
    ): String? = withContext(Dispatchers.IO) { store.dao.occurrence(id, revision, due)?.outcome }

    internal suspend fun historyRecord(occurrence: ScheduledOccurrence): ScheduledRunRecord {
        val record = resultRecord(occurrence.ruleId, occurrence.lastAttemptId)
        return record?.takeIf {
            it.occurrence.revision == occurrence.revision && it.occurrence.dueAt == occurrence.dueAt
        }
            ?: ScheduledRunRecord(occurrence, occurrence.outcome, null)
    }

    internal suspend fun resultRecord(
        ruleId: String,
        attemptId: String,
    ): ScheduledRunRecord? =
        withContext(Dispatchers.IO) {
            val attempt = store.dao.attempt(attemptId)?.takeIf { it.ruleId == ruleId } ?: return@withContext null
            val occurrence = store.dao.occurrence(ruleId, attempt.revision, attempt.dueAt) ?: return@withContext null
            val original = ScheduledRuleSnapshot.decode(occurrence.ruleJson)
            if (original.sessionId != attempt.sessionId || original.id != ruleId ||
                original.revision != attempt.revision
            ) {
                return@withContext null
            }
            ScheduledRunRecord(
                occurrence,
                attempt.state,
                if (attempt.turnId.isBlank()) null else execution.resultLocation(attempt),
            )
        }

    internal suspend fun notificationFact(
        id: String,
        revision: Long,
        due: Long,
        attemptId: String,
    ): ScheduledResultFact? =
        withContext(Dispatchers.IO) {
            val attempt = store.dao.attempt(attemptId) ?: return@withContext null
            val sameOccurrence = attempt.ruleId == id && attempt.revision == revision && attempt.dueAt == due
            val settled = (attempt.state in TERMINAL || attempt.state == "UNKNOWN") && attempt.completedAt != null
            if (!sameOccurrence || !settled) {
                return@withContext null
            }
            ScheduledResultFact(id, attempt.id, attempt.state)
        }

    private fun newAttempt(
        rule: ScheduledAgentRule,
        due: Long,
        job: Job,
    ): ScheduledAttempt {
        val attempt =
            ScheduledAttempt(
                UUID.randomUUID().toString(),
                rule.id,
                rule.revision,
                due,
                rule.sessionId,
                "ADMITTING",
                clock(),
            )
        producers[attempt.id] = job
        job.invokeOnCompletion {
            producers.remove(attempt.id, job)
            producerExits.update { it + 1 }
        }
        return attempt
    }

    private fun matches(
        rule: ScheduledAgentRule,
        revision: Long,
        due: Long,
    ): Boolean = rule.enabled && rule.revision == revision && rule.nextAt == due

    private fun outcome(fact: ScheduledTurnFact): String =
        when {
            fact.unresolvedEffects -> {
                "UNKNOWN"
            }

            fact.waitingApproval -> {
                "WAITING"
            }

            else -> {
                when (fact.state) {
                    "COMPLETED" -> "COMPLETED"
                    "CANCELLED" -> "CANCELLED"
                    "FAILED" -> "FAILED"
                    "INTERRUPTED" -> "INTERRUPTED"
                    else -> "UNKNOWN"
                }
            }
        }

    private fun stoppedOutcome(
        fact: ScheduledTurnFact?,
        user: Boolean,
    ): String =
        when {
            fact == null -> if (user) "CANCELLED" else "INTERRUPTED"
            fact.live || fact.unresolvedEffects || fact.state == "NEEDS_REVIEW" -> "UNKNOWN"
            fact.state == "CANCELLED" -> if (user) "CANCELLED" else "INTERRUPTED"
            else -> outcome(fact)
        }

    companion object {
        const val MISSED_GRACE = 15 * 60 * 1000L
        const val MAX_RULES = 32
        internal val ACTIVE = setOf("ADMITTING", "RUNNING", "STOP_REQUESTED", "WAITING")
        internal val TERMINAL = setOf("COMPLETED", "CANCELLED", "FAILED", "INTERRUPTED", "NEEDS_REVIEW")
        internal val REPLAYABLE = setOf("COMPLETED", "CANCELLED", "FAILED", "INTERRUPTED", "UNKNOWN", "MISSED", "BUSY")
    }
}

internal data class ScheduledRunRecord(
    val occurrence: ScheduledOccurrence,
    val state: String,
    val location: com.hilex.feature.conversation.application.ConversationTurnLocation?,
)
