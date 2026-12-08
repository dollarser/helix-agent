package com.hilex.app.scheduled

import com.hilex.core.storage.scheduled.ScheduledAgentRule
import com.hilex.core.storage.scheduled.ScheduledAttempt
import com.hilex.core.storage.scheduled.ScheduledOccurrence
import com.hilex.core.storage.scheduled.ScheduledRuleSnapshot
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScheduledAgentLifecycleDeviceTest {
    @Test fun manualRunsAtTheCalendarInstantLeaveTheWakeAndClockIdentityIntact() =
        runBlocking {
            ScheduledFixture().use { f ->
                val rule = f.save(f.draft(repeat = "DAILY"))
                f.now.set(requireNotNull(rule.nextAt))
                repeat(2) { f.service.runNow(rule.id, rule.revision).join() }
                assertFalse(f.service.failure.value)
                assertEquals(rule, f.store.dao.rule(rule.id))
                assertEquals(1, f.wake.scheduled.size)
                f.fire(rule)
                f.fire(rule)
                val attempts = f.execution.submitted.map { it.second }
                assertEquals(3, attempts.map { it.dueAt }.distinct().size)
                assertEquals(3, attempts.map { it.id }.distinct().size)
                assertEquals(rule.nextAt, attempts.last().dueAt)
            }
        }

    @Test fun clockDuringManualRunRecordsOnlyItsOwnBusySlotWithoutReplayingEither(): Unit =
        runBlocking {
            ScheduledFixture().use { f ->
                val rule = f.save(f.draft(repeat = "DAILY"))
                val due = requireNotNull(rule.nextAt)
                f.now.set(due)
                val release = CompletableDeferred<Unit>()
                f.execution.hold = release
                val manual = f.service.runNow(rule.id, rule.revision)
                try {
                    withTimeout(5_000) { f.execution.started.await() }
                    val attempt =
                        f.execution.submitted
                            .single()
                            .second
                    assertTrue(attempt.dueAt != due)
                    f.fire(rule)
                    f.fire(rule)
                    val rows =
                        f.service
                            .occurrencesForRule(rule.id)
                            .first()
                            .map { it.occurrence }
                    assertEquals(2, rows.size)
                    assertEquals("BUSY", rows.single { it.dueAt == due }.outcome)
                    assertEquals(attempt.id, rows.single { it.dueAt != due }.lastAttemptId)
                } finally {
                    release.complete(Unit)
                    manual.join()
                }
                assertEquals(1, f.execution.submitted.size)
                assertEquals(
                    "COMPLETED",
                    f.store.dao
                        .observeAttempts()
                        .first()
                        .single()
                        .state,
                )
            }
        }

    @Test fun manualRunOfPausedRuleRejectsStaleRevisionDriftAndBusyWithoutRescheduling() =
        runBlocking {
            ScheduledFixture().use { f ->
                val enabled = f.save()
                f.service.pause(enabled.id, enabled.revision)
                val paused = requireNotNull(f.store.dao.rule(enabled.id))
                f.service.runNow(enabled.id, enabled.revision).join()
                assertTrue(f.service.failure.value)
                f.execution.hash = "changed"
                f.service.runNow(paused.id, paused.revision).join()
                assertTrue(f.service.failure.value)
                f.execution.hash = "scope-a"
                f.execution.externalBusy = true
                f.service.runNow(paused.id, paused.revision).join()
                assertTrue(f.service.failure.value)
                assertTrue(f.execution.submitted.isEmpty())
                f.execution.externalBusy = false
                f.service.runNow(paused.id, paused.revision).join()
                assertFalse(f.service.failure.value)
                assertEquals(
                    paused,
                    f.execution.submitted
                        .single()
                        .first,
                )
                assertEquals(paused, f.store.dao.rule(paused.id))
                assertEquals(1, f.wake.scheduled.size)
            }
        }

    @Test fun recoveryObservesApprovalAndReleaseWithoutNewSubmissionOrIdleRuntimeSubscription(): Unit =
        runBlocking {
            ScheduledFixture().use { f ->
                val rule = f.save()
                f.execution.facts["parked"] = ScheduledTurnFact("old-turn", "WAITING_TOOL", waitingApproval = true)
                val attempt = seed(f, rule, "parked")
                val observer = launch { f.service.observeRecovery() }
                try {
                    withTimeout(5_000) {
                        f.service.occurrencesForRule(rule.id).first { it.single().lastAttemptState == "WAITING" }
                        val record = requireNotNull(f.service.resultRecord(rule.id, attempt.id))
                        assertEquals("old-turn", record.location?.turnId)
                        assertEquals("WAITING", record.state)
                        assertTrue(f.execution.submitted.isEmpty())
                        f.execution.facts[attempt.id] = ScheduledTurnFact("old-turn", "COMPLETED")
                        f.execution.changes.value++
                        f.service.occurrencesForRule(rule.id).first { it.single().lastAttemptState == "COMPLETED" }
                        f.execution.changes.subscriptionCount
                            .first { it == 0 }
                    }
                    assertTrue(f.execution.submitted.isEmpty())
                } finally {
                    observer.cancelAndJoin()
                }
            }
        }

    @Test fun tiedHistoryWindowsPreserveOwnedAttemptOutsideRecentAttempts() =
        runBlocking {
            ScheduledFixture().use { f ->
                val rule = f.save()
                val dao = f.store.dao
                val snapshot = ScheduledRuleSnapshot.encode(rule)

                fun attemptId(n: Int) = n.toString().padStart(3, '0')
                f.store.transaction {
                    for (due in 101L downTo 1L) {
                        dao.save(ScheduledOccurrence(rule.id, rule.revision, due, snapshot, "UNKNOWN", 1, "000"))
                    }
                    for (n in 200 downTo 0) {
                        val due = if (n == 0) 101L else 1L
                        dao.save(
                            ScheduledAttempt(attemptId(n), rule.id, rule.revision, due, rule.sessionId, "UNKNOWN", 1),
                        )
                    }
                }
                val other = f.save()
                val old =
                    ScheduledOccurrence(other.id, other.revision, 0, ScheduledRuleSnapshot.encode(other), "BUSY", 0)
                dao.save(old)
                assertEquals(
                    listOf(old),
                    f.service
                        .occurrencesForRule(other.id)
                        .first()
                        .map { it.occurrence },
                )
                val rows = f.service.occurrences.first()
                assertEquals((101L downTo 2L).toList(), rows.map { it.occurrence.dueAt })
                assertEquals("UNKNOWN", rows.first().lastAttemptState)
                assertTrue(rows.drop(1).all { it.lastAttemptState == null })
                assertEquals((200 downTo 1).map(::attemptId), dao.observeAttempts().first().map { it.id })
                assertEquals(200, dao.attemptsAt(rule.id, rule.revision, 1))
            }
        }

    @Test fun previewAndDisabledSaveCannotExecute() =
        runBlocking {
            ScheduledFixture().use { f ->
                val preview = f.service.prepare(f.draft(enabled = false))
                assertTrue(
                    f.store.dao
                        .rules()
                        .isEmpty(),
                )
                assertTrue(f.wake.scheduled.isEmpty())
                f.service.save(preview)
                val rule =
                    f.store.dao
                        .rules()
                        .single()
                assertFalse(rule.enabled)
                f.service.fire(rule.id, rule.revision, f.now.get())
                assertTrue(f.execution.submitted.isEmpty())
            }
        }

    @Test fun duplicateConcurrentAndStaleClocksAdmitOnce() =
        runBlocking {
            ScheduledFixture().use { f ->
                val rule = f.save()
                f.now.set(requireNotNull(rule.nextAt))
                coroutineScope {
                    (1..5)
                        .map {
                            async {
                                f.service.fire(
                                    rule.id,
                                    rule.revision,
                                    requireNotNull(rule.nextAt),
                                )
                            }
                        }.awaitAll()
                }
                f.service.fire(rule.id, rule.revision - 1, requireNotNull(rule.nextAt))
                assertEquals(1, f.execution.submitted.size)
                assertEquals(
                    1,
                    f.store.dao
                        .observeOccurrences()
                        .first()
                        .size,
                )
                assertEquals(
                    "COMPLETED",
                    f.store.dao
                        .observeAttempts()
                        .first()
                        .single()
                        .state,
                )
            }
        }

    @Test fun earlyWakeOnlyProjectsAfterCurrentWorker() =
        runBlocking {
            ScheduledFixture().use { f ->
                val rule = f.save()
                f.service.fire(rule.id, rule.revision, requireNotNull(rule.nextAt))
                assertTrue(
                    f.wake.scheduled
                        .last()
                        .second,
                )
                assertTrue(f.execution.submitted.isEmpty())
                assertTrue(
                    f.store.dao
                        .observeOccurrences()
                        .first()
                        .isEmpty(),
                )
            }
        }

    @Test fun missedRecurrenceSkipsMergedIntervalsWithoutCatchup() =
        runBlocking {
            ScheduledFixture().use { f ->
                val rule = f.save(f.draft(repeat = "DAILY"))
                f.now.set(requireNotNull(rule.nextAt) + 10 * 24 * 60 * 60 * 1000L)
                f.service.fire(rule.id, rule.revision, requireNotNull(rule.nextAt))
                f.service.reconcile()
                assertTrue(f.execution.submitted.isEmpty())
                assertEquals(
                    "MISSED",
                    f.store.dao
                        .observeOccurrences()
                        .first()
                        .single()
                        .occurrence
                        .outcome,
                )
                assertTrue(
                    requireNotNull(
                        f.store.dao
                            .rule(rule.id)
                            ?.nextAt,
                    ) > f.now.get(),
                )
            }
        }

    @Test fun busyBoundSessionSkipsSecondRule() =
        runBlocking {
            ScheduledFixture().use { f ->
                f.execution.hold = CompletableDeferred()
                val first = f.save()
                val second = f.save()
                val producer = async { f.fire(first) }
                f.execution.started.await()
                f.service.fire(second.id, second.revision, requireNotNull(second.nextAt))
                assertEquals(
                    "BUSY",
                    f.service.occurrenceOutcome(second.id, second.revision, requireNotNull(second.nextAt)),
                )
                f.execution.hold?.complete(Unit)
                producer.await()
                assertEquals(1, f.execution.submitted.size)
                f.execution.externalBusy = true
                val normalBusy = f.save()
                f.fire(normalBusy)
                assertEquals(
                    "BUSY",
                    f.service.occurrenceOutcome(
                        normalBusy.id,
                        normalBusy.revision,
                        requireNotNull(normalBusy.nextAt),
                    ),
                )
                assertEquals(1, f.execution.submitted.size)
            }
        }

    @Test fun pauseAndEditDoNotStopOrRetargetOriginalAttempt() =
        runBlocking {
            ScheduledFixture().use { f ->
                f.execution.hold = CompletableDeferred()
                val rule = f.save(f.draft(repeat = "DAILY"))
                val producer = async { f.fire(rule) }
                f.execution.started.await()
                f.service.pause(rule.id, rule.revision)
                val paused = requireNotNull(f.store.dao.rule(rule.id))
                f.service.save(
                    f.service.prepare(paused.copy(prompt = "New future prompt", sessionId = "other", enabled = false)),
                )
                assertFalse(f.execution.stopRequested.isCompleted)
                val (snapshot, attempt) = f.execution.submitted.single()
                assertEquals("bound", attempt.sessionId)
                assertEquals(rule.prompt, snapshot.prompt)
                f.execution.hold?.complete(Unit)
                producer.await()
                assertEquals(
                    "COMPLETED",
                    f.store.dao
                        .observeAttempts()
                        .first()
                        .single()
                        .state,
                )
                assertEquals(
                    "bound",
                    ScheduledRuleSnapshot
                        .decode(
                            f.store.dao
                                .observeOccurrences()
                                .first()
                                .single()
                                .occurrence
                                .ruleJson,
                        ).sessionId,
                )
            }
        }

    @Test fun changedScopeRequiresReconfirmationAndPausesFuture() =
        runBlocking {
            ScheduledFixture().use { f ->
                val preview = f.service.prepare(f.draft())
                f.execution.hash = "scope-b"
                rejects<IllegalStateException>("Scheduled scope changed") { f.service.save(preview) }
                assertTrue(
                    f.store.dao
                        .rules()
                        .isEmpty(),
                )
                f.execution.hash = "scope-a"
                val rule = f.save(f.draft(repeat = "DAILY"))
                f.execution.hash = "scope-b"
                f.fire(rule)
                assertEquals(
                    "FAILED",
                    f.store.dao
                        .observeAttempts()
                        .first()
                        .single()
                        .state,
                )
                assertEquals(
                    "SCOPE_CHANGED",
                    f.store.dao
                        .rule(rule.id)
                        ?.status,
                )
                assertFalse(requireNotNull(f.store.dao.rule(rule.id)).enabled)
                assertTrue(f.execution.submitted.isEmpty())
                f.execution.hash = "scope-a"
                val paused = requireNotNull(f.store.dao.rule(rule.id))
                val reenabled = f.save(paused.copy(enabled = true))
                f.execution.invalidScope = true
                f.fire(reenabled)
                assertEquals(
                    "SCOPE_CHANGED",
                    f.store.dao
                        .rule(rule.id)
                        ?.status,
                )
                assertTrue(f.execution.submitted.isEmpty())
            }
        }

    @Test fun stoppingWaitsForPhysicalExitAndKeepsOriginalIdentity(): Unit =
        runBlocking {
            ScheduledFixture().use { f ->
                f.execution.hold = CompletableDeferred()
                f.execution.physicalExit = CompletableDeferred()
                val rule = f.save()
                val producer = async { f.fire(rule) }
                f.execution.started.await()
                val attempt =
                    f.store.dao
                        .observeAttempts()
                        .first { it.isNotEmpty() }
                        .single()
                val stopping = async { f.service.stop(attempt.id) }
                f.execution.stopRequested.await()
                // A cancelled producer still owns cleanup until its actual executor exits.
                f.service.refreshAttempts()
                delay(40)
                assertFalse(stopping.isCompleted)
                assertEquals(
                    "STOP_REQUESTED",
                    f.store.dao
                        .attempt(attempt.id)
                        ?.state,
                )
                rejects<IllegalStateException> { f.service.retry(rule.id, rule.revision, attempt.dueAt, attempt.id) }
                f.execution.physicalExit?.complete(Unit)
                stopping.await()
                producer.join()
                assertEquals(
                    "CANCELLED",
                    f.store.dao
                        .attempt(attempt.id)
                        ?.state,
                )
                assertEquals(
                    "bound",
                    f.execution.submitted
                        .single()
                        .second.sessionId,
                )
                f.execution.hold = null
                f.service.retry(rule.id, rule.revision, attempt.dueAt, attempt.id)
                assertEquals(2, f.execution.submitted.size)
                assertEquals(
                    "CANCELLED",
                    f.store.dao
                        .attempt(attempt.id)
                        ?.state,
                )
            }
        }

    @Test fun timeoutStopsOriginalTurnAndRecordsInterrupted(): Unit =
        runBlocking {
            ScheduledFixture(limit = 100).use { f ->
                f.execution.hold = CompletableDeferred()
                f.fire(f.save())
                assertTrue(f.execution.stopRequested.isCompleted)
                assertEquals(
                    "INTERRUPTED",
                    f.store.dao
                        .observeAttempts()
                        .first()
                        .single()
                        .state,
                )
                assertEquals(1, f.execution.submitted.size)
            }
        }

    @Test fun lostAckAdoptsExistingCompletedTurnWithoutResubmit() =
        runBlocking {
            ScheduledFixture().use { f ->
                f.execution.missingAck = true
                val rule = f.save()
                f.fire(rule)
                f.service.reconcile()
                f.service.fire(rule.id, rule.revision, requireNotNull(rule.nextAt))
                val attempt =
                    f.store.dao
                        .observeAttempts()
                        .first()
                        .single()
                assertEquals("COMPLETED", attempt.state)
                assertEquals("turn-${attempt.id}", attempt.turnId)
                assertEquals(1, f.execution.submitted.size)
            }
        }

    @Test fun recoveryObservesExistingFactsWithoutRestartingAttempts() =
        runBlocking {
            ScheduledFixture().use { f ->
                val a = seed(f, f.save(), "lost")
                val b = seed(f, f.save(f.draft().copy(sessionId = "other")), "known")
                f.execution.facts[b.id] = ScheduledTurnFact("old-turn", "COMPLETED")
                f.service.reconcile()
                assertEquals(
                    "INTERRUPTED",
                    f.store.dao
                        .attempt(a.id)
                        ?.state,
                )
                assertEquals(
                    "COMPLETED",
                    f.store.dao
                        .attempt(b.id)
                        ?.state,
                )
                assertTrue(f.execution.submitted.isEmpty())
            }
        }

    @Test fun explicitRetryPreservesUnknownOutcomeAndNeverReplaysOnRecovery() =
        runBlocking {
            ScheduledFixture().use { f ->
                f.execution.completion = "NEEDS_REVIEW"
                f.execution.unresolved = true
                val rule = f.save()
                f.fire(rule)
                val old =
                    f.store.dao
                        .observeAttempts()
                        .first()
                        .single()
                assertEquals("UNKNOWN", old.state)
                f.service.reconcile()
                assertEquals(1, f.execution.submitted.size)
                f.execution.completion = "COMPLETED"
                f.execution.unresolved = false
                f.service.retry(rule.id, rule.revision, old.dueAt, old.id)
                val attempts =
                    f.store.dao
                        .observeAttempts()
                        .first()
                assertEquals(2, attempts.size)
                assertEquals("UNKNOWN", attempts.single { it.id == old.id }.state)
                val second = attempts.single { it.id != old.id }
                assertEquals("COMPLETED", second.state)
                assertTrue(attempts.all { it.dueAt == old.dueAt && it.sessionId == old.sessionId })
                rejects<IllegalStateException> { f.service.retry(rule.id, rule.revision, old.dueAt, old.id) }
                f.execution.facts.remove(old.id)
                f.service.retry(rule.id, rule.revision, old.dueAt, second.id)
                f.fire(rule)
                f.service.reconcile()
                val retained = requireNotNull(f.store.dao.attempt(old.id))
                assertEquals("UNKNOWN", retained.state)
                assertEquals(old.turnId, retained.turnId)
                assertEquals(3, f.execution.submitted.size)
            }
        }

    @Test fun projectionFailureKeepsDurableRuleForRecovery() =
        runBlocking {
            ScheduledFixture().use { f ->
                f.wake.fail = true
                rejects<IllegalStateException>("Synthetic projection failure") { f.save() }
                assertEquals(
                    "PENDING",
                    f.store.dao
                        .rules()
                        .single()
                        .status,
                )
                assertTrue(f.execution.submitted.isEmpty())
                f.wake.fail = false
                f.service.reconcile()
                assertEquals(
                    "ENQUEUED",
                    f.store.dao
                        .rules()
                        .single()
                        .status,
                )
                assertEquals(1, f.wake.scheduled.size)
            }
        }

    @Test fun finishedOnceFreesEnabledCapacityButFutureRulesRemainBounded() =
        runBlocking {
            ScheduledFixture().use { f ->
                val completed = f.save()
                f.fire(completed)
                assertFalse(requireNotNull(f.store.dao.rule(completed.id)).enabled)
                repeat(ScheduledAgentService.MAX_RULES) { f.save() }
                rejects<IllegalArgumentException> { f.save() }
                assertEquals(
                    ScheduledAgentService.MAX_RULES,
                    f.store.dao
                        .rules()
                        .count { it.enabled },
                )
            }
        }

    @Test fun runtimeBudgetIsPersistedAndBoundWithoutAProductWideCeiling(): Unit =
        runBlocking {
            ScheduledFixture().use { fixture ->
                val draft = fixture.draft()
                val prepared = fixture.service.prepare(draft, 300_000)
                assertEquals(300_000L, prepared.scope.maxRuntimeMillis)
                assertTrue(
                    fixture.store.dao
                        .rules()
                        .isEmpty(),
                )
                val tamperedScope = prepared.scope.copy(maxRuntimeMillis = 900_000)
                rejects<IllegalStateException>("Scheduled scope changed") {
                    fixture.service.save(
                        PreparedScheduledRule(prepared.rule.copy(scopeJson = tamperedScope.encode()), tamperedScope),
                    )
                }
                rejects<IllegalArgumentException> { fixture.service.prepare(draft, 0) }
                rejects<IllegalArgumentException> { fixture.service.prepare(draft, -1) }
                fixture.service.save(prepared)
                val saved = requireNotNull(fixture.store.dao.rule(draft.id))
                assertEquals(300_000L, saved.runtimeBudgetMillis)
                fixture.fire(saved)
                val occurrence =
                    fixture.store.dao
                        .observeOccurrences()
                        .first()
                        .single()
                        .occurrence
                assertEquals(300_000L, ScheduledRuleSnapshot.decode(occurrence.ruleJson).runtimeBudgetMillis)
                // Existing fixed-default confirmations retain that exact budget without deleting their data.
                val originalDefault = fixture.service.prepare(fixture.draft(), 120_000)
                val existing = org.json.JSONObject(originalDefault.scope.encode()).apply { remove("maxRuntimeMillis") }
                val existingRule = originalDefault.rule.copy(scopeJson = existing.toString())
                assertEquals(120_000L, existingRule.runtimeBudgetMillis)
                fixture.service.save(
                    PreparedScheduledRule(existingRule, ScheduledAgentScope.decode(existing.toString())),
                )
                fixture.fire(requireNotNull(fixture.store.dao.rule(existingRule.id)))
                assertEquals(
                    2,
                    fixture.store.dao
                        .observeAttempts()
                        .first()
                        .size,
                )
                val invalid = org.json.JSONObject(prepared.scope.encode()).put("maxRuntimeMillis", "300000")
                rejects<IllegalArgumentException> { ScheduledAgentScope.decode(invalid.toString()) }
            }
        }

    @Test fun advancingOccurrenceRequiresFreshScheduleReview(): Unit =
        runBlocking {
            ScheduledFixture().use { fixture ->
                val rule = fixture.save(fixture.draft(repeat = "DAILY"))
                val reviewed = fixture.service.prepare(rule.copy(title = "Edited title"))
                fixture.fire(rule)
                val advanced = requireNotNull(fixture.store.dao.rule(rule.id))
                assertTrue(requireNotNull(advanced.nextAt) > requireNotNull(reviewed.rule.nextAt))
                rejects<IllegalStateException> { fixture.service.save(reviewed) }
                assertEquals(advanced, fixture.store.dao.rule(rule.id))
                assertEquals(1, fixture.execution.submitted.size)
            }
        }

    @Test fun editingRuleBudgetAffectsOnlyFutureOccurrences(): Unit =
        runBlocking {
            ScheduledFixture().use { fixture ->
                fixture.execution.hold = CompletableDeferred()
                val draft = fixture.draft(repeat = "DAILY")
                fixture.service.save(fixture.service.prepare(draft, 300_000))
                val original = requireNotNull(fixture.store.dao.rule(draft.id))
                val producer = async { fixture.fire(original) }
                fixture.execution.started.await()
                val advanced = requireNotNull(fixture.store.dao.rule(draft.id))
                fixture.service.save(fixture.service.prepare(advanced, 900_000))
                val edited = requireNotNull(fixture.store.dao.rule(draft.id))
                assertEquals(900_000L, edited.runtimeBudgetMillis)
                assertTrue(edited.scopeHash != original.scopeHash)
                assertEquals(original.revision + 1, edited.revision)
                assertEquals(
                    300_000L,
                    fixture.execution.submitted
                        .single()
                        .first.runtimeBudgetMillis,
                )
                val occurrence =
                    fixture.store.dao
                        .observeOccurrences()
                        .first()
                        .single()
                        .occurrence
                assertEquals(300_000L, ScheduledRuleSnapshot.decode(occurrence.ruleJson).runtimeBudgetMillis)
                fixture.execution.hold?.complete(Unit)
                producer.await()
                assertEquals(
                    "COMPLETED",
                    fixture.store.dao
                        .observeAttempts()
                        .first()
                        .single()
                        .state,
                )
            }
        }

    private suspend fun seed(
        f: ScheduledFixture,
        rule: ScheduledAgentRule,
        id: String,
    ): ScheduledAttempt {
        val due = requireNotNull(rule.nextAt)
        val attempt = ScheduledAttempt(id, rule.id, rule.revision, due, rule.sessionId, "ADMITTING", f.now.get())
        f.store.transaction {
            f.store.dao.save(
                ScheduledOccurrence(
                    rule.id,
                    rule.revision,
                    due,
                    ScheduledRuleSnapshot.encode(rule),
                    "ADMITTING",
                    f.now.get(),
                    id,
                ),
            )
            f.store.dao.save(attempt)
            f.store.dao.save(rule.copy(nextAt = null))
        }
        return attempt
    }

    @Test fun rejectionCheckPropagatesTimeoutCancellationAndUnexpectedFailure() {
        org.junit.Assert.assertThrows(kotlinx.coroutines.TimeoutCancellationException::class.java) {
            runBlocking { rejects<IllegalStateException> { withTimeout(1) { delay(60_000) } } }
        }
        val cancelled = java.util.concurrent.CancellationException("cancelled by caller")
        val unexpected = IllegalArgumentException("unexpected argument")
        for (failure in listOf(cancelled, unexpected)) {
            val propagated =
                org.junit.Assert.assertThrows(RuntimeException::class.java) {
                    runBlocking { rejects<IllegalStateException> { throw failure } }
                }
            org.junit.Assert.assertSame(failure, propagated)
        }
    }

    private suspend inline fun <reified E : RuntimeException> rejects(
        reason: String? = null,
        crossinline block: suspend () -> Unit,
    ) {
        withTimeout(5_000) {
            try {
                block()
            } catch (failure: RuntimeException) {
                if (failure.javaClass != E::class.java) throw failure
                if (reason != null) assertEquals(reason, failure.message)
                return@withTimeout
            }
            throw AssertionError("Expected ${E::class.java.simpleName}")
        }
    }
}
