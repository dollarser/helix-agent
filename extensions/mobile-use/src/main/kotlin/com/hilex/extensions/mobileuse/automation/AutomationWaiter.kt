package com.hilex.extensions.mobileuse.automation

import com.hilex.core.model.Clock
import com.hilex.core.model.SystemClock
import java.time.Duration

/** One bounded observation primitive; all orchestration and reactions stay with the model. */
class AutomationWaiter private constructor(
    private val clock: Clock,
    private val sleeper: (Duration) -> Unit,
    private val selector: ((AutomationSnapshot) -> List<AutomationSnapshotNode>)?,
) {
    constructor(
        clock: Clock = SystemClock(),
        sleeper: (Duration) -> Unit = { Thread.sleep(it.toMillis()) },
    ) : this(clock, sleeper, null)

    internal constructor(selector: ((AutomationSnapshot) -> List<AutomationSnapshotNode>)?) : this(SystemClock(), {
        Thread.sleep(it.toMillis())
    }, selector)

    @Suppress("ReturnCount", "LongMethod", "CyclomaticComplexMethod")
    fun waitFor(
        query: AutomationFindQuery,
        timeout: Duration,
        pollInterval: Duration = Duration.ofMillis(200),
        condition: AutomationWaitCondition = AutomationWaitCondition.PRESENT,
        stableFor: Duration = Duration.ofMillis(500),
        cancellationSource: () -> WaitCancelSource? = { null },
        snapshotProvider: () -> AutomationSnapshotResult,
    ): AutomationWaitResult {
        val validTimeout = !timeout.isNegative && !timeout.isZero && timeout <= MAX_TIMEOUT
        val validPoll = pollInterval in MIN_POLL..MAX_POLL
        val validStability = stableFor in MIN_POLL..MAX_TIMEOUT
        if (!validTimeout || !validPoll || !validStability) {
            return AutomationWaitResult(AutomationWaitStatus.INVALID_ARGUMENT)
        }
        val deadline = clock.now().plus(timeout)
        if (query.maxResults !in 1..50) return AutomationWaitResult(AutomationWaitStatus.INVALID_ARGUMENT)
        val emptyQuery =
            selector == null &&
                listOf(query.text, query.contentDescription, query.viewId, query.className).all { it == null } &&
                query.clickable == null &&
                query.checkable == null &&
                query.checked == null && query.scrollable == null && query.editable == null
        val packagePresence = emptyQuery && query.packageName != null && condition == AutomationWaitCondition.PRESENT
        val needsQuery = condition == AutomationWaitCondition.PRESENT || condition == AutomationWaitCondition.ABSENT
        if (needsQuery && emptyQuery &&
            !packagePresence
        ) {
            return AutomationWaitResult(AutomationWaitStatus.INVALID_ARGUMENT)
        }
        var baseline: String? = null
        var previous: String? = null
        var stableSince = clock.now()
        var latest: AutomationSnapshotResult? = null
        var polls = 0

        fun cancelledResult(source: WaitCancelSource) =
            AutomationWaitResult(
                AutomationWaitStatus.CANCELLED,
                observation = latest,
                pollCount = polls,
                cancellation = WaitCancellation(source, clock.now()),
            )
        while (clock.now().isBefore(deadline)) {
            cancellationSource()?.let { return cancelledResult(it) }
            latest = snapshotProvider().takeUnless { packagePresence && it.isPendingPackage(query.packageName) }
            polls++
            cancellationSource()?.let { return cancelledResult(it) }
            val snapshot = latest?.snapshot
            if (query.packageName != null && snapshot != null && snapshot.packageName != query.packageName) {
                return AutomationWaitResult(AutomationWaitStatus.PACKAGE_MISMATCH, pollCount = polls)
            }
            if (!clock.now().isBefore(deadline)) {
                return AutomationWaitResult(AutomationWaitStatus.TIMED_OUT, observation = latest, pollCount = polls)
            }
            if (latest == null ||
                (latest.status == AutomationSnapshotStatus.UNSUPPORTED_UI && latest.pauseReason == null)
            ) {
                previous = null
                stableSince = clock.now()
            } else if (latest.status != AutomationSnapshotStatus.SUCCESS || snapshot == null ||
                latest.pauseReason != null
            ) {
                return AutomationWaitResult(
                    AutomationWaitStatus.SNAPSHOT_REFUSED,
                    observation = latest,
                    pollCount = polls,
                )
            } else {
                if (packagePresence) {
                    return AutomationWaitResult(AutomationWaitStatus.FOUND, observation = latest, pollCount = polls)
                }
                val found = selector?.invoke(snapshot) ?: AutomationFinder.findAll(snapshot, query)
                if (found == null && (needsQuery || !emptyQuery)) {
                    return AutomationWaitResult(
                        AutomationWaitStatus.INVALID_ARGUMENT,
                        observation = latest,
                        pollCount = polls,
                    )
                }
                val nodes = found ?: snapshot.nodes
                val fingerprint =
                    nodeFingerprint(
                        listOf(snapshot.packageName, snapshot.windowId.toString()) +
                            nodes.map {
                                it.copy(token = "", parentToken = null).toString()
                            },
                    )
                if (baseline == null) baseline = fingerprint
                if (previous != fingerprint) stableSince = clock.now()
                previous = fingerprint
                val terminal =
                    conditionResult(
                        condition,
                        nodes.isNotEmpty(),
                        snapshot.truncated,
                        fingerprint != baseline,
                        Duration.between(stableSince, clock.now()) >= stableFor,
                    )
                if (terminal != null) {
                    return AutomationWaitResult(terminal, nodes.take(query.maxResults), latest, nodes.size, polls)
                }
            }
            val remaining = Duration.between(clock.now(), deadline)
            if (remaining.isNegative || remaining.isZero) break
            try {
                sleeper(minOf(pollInterval, remaining))
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return cancelledResult(WaitCancelSource.THREAD_INTERRUPTED)
            }
        }
        return AutomationWaitResult(AutomationWaitStatus.TIMED_OUT, observation = latest, pollCount = polls)
    }

    // Discard transitional reads entirely: timeout and cancellation must not publish another app's content.
    private fun AutomationSnapshotResult.isPendingPackage(expected: String?): Boolean =
        pauseReason == null &&
            when (status) {
                AutomationSnapshotStatus.TARGET_CHANGED,
                AutomationSnapshotStatus.TARGET_UNAVAILABLE,
                AutomationSnapshotStatus.UNSUPPORTED_UI,
                -> true

                AutomationSnapshotStatus.SUCCESS -> snapshot != null && snapshot.packageName != expected

                else -> false
            }

    private fun conditionResult(
        condition: AutomationWaitCondition,
        hasMatch: Boolean,
        truncated: Boolean,
        changed: Boolean,
        stable: Boolean,
    ): AutomationWaitStatus? =
        when (condition) {
            AutomationWaitCondition.PRESENT -> {
                AutomationWaitStatus.FOUND.takeIf { hasMatch }
            }

            AutomationWaitCondition.ABSENT -> {
                when {
                    hasMatch -> null
                    truncated -> AutomationWaitStatus.INCOMPLETE_SNAPSHOT
                    else -> AutomationWaitStatus.ABSENT
                }
            }

            AutomationWaitCondition.CHANGED -> {
                when {
                    truncated -> AutomationWaitStatus.INCOMPLETE_SNAPSHOT
                    changed -> AutomationWaitStatus.CHANGED
                    else -> null
                }
            }

            AutomationWaitCondition.STABLE -> {
                when {
                    truncated -> AutomationWaitStatus.INCOMPLETE_SNAPSHOT
                    stable -> AutomationWaitStatus.STABLE
                    else -> null
                }
            }
        }

    companion object {
        val MAX_TIMEOUT: Duration = Duration.ofSeconds(60)
        val MIN_POLL: Duration = Duration.ofMillis(50)
        val MAX_POLL: Duration = Duration.ofSeconds(1)
    }
}
