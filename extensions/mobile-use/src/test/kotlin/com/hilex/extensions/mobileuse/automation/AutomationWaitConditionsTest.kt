package com.hilex.extensions.mobileuse.automation

import com.hilex.core.model.Clock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.Instant

class AutomationWaitConditionsTest {
    private var now = Instant.EPOCH
    private val waiter =
        AutomationWaiter(
            object : Clock {
                override fun now() = now
            },
        ) { now = now.plus(it) }

    @Test fun absenceRequiresACompleteSuccessfulObservation() {
        val query = AutomationFindQuery(text = "Loading")
        assertEquals(
            AutomationWaitStatus.ABSENT,
            waiter
                .waitFor(
                    query,
                    Duration.ofSeconds(1),
                    condition = AutomationWaitCondition.ABSENT,
                ) { snapshot("Ready") }
                .status,
        )
        assertEquals(
            AutomationWaitStatus.INCOMPLETE_SNAPSHOT,
            waiter
                .waitFor(
                    query,
                    Duration.ofSeconds(1),
                    condition = AutomationWaitCondition.ABSENT,
                ) { snapshot("Ready", truncated = true) }
                .status,
        )
        assertEquals(
            AutomationWaitStatus.SNAPSHOT_REFUSED,
            waiter
                .waitFor(
                    query,
                    Duration.ofSeconds(1),
                    condition = AutomationWaitCondition.ABSENT,
                ) {
                    AutomationSnapshotResult(AutomationSnapshotStatus.TARGET_NOT_ALLOWLISTED)
                }.status,
        )
    }

    @Test fun scopedWaitRejectsAnotherPackageOnAnyPoll() {
        for (condition in AutomationWaitCondition.entries) {
            var reads = 0
            val result =
                waiter.waitFor(
                    AutomationFindQuery(text = "Ready", packageName = "com.example.app"),
                    Duration.ofSeconds(1),
                    condition = condition,
                ) {
                    reads++
                    val label = if (condition == AutomationWaitCondition.ABSENT) "Ready" else "Loading"
                    if (reads == 1) snapshot(label) else snapshot("Ready", packageName = "com.other.app")
                }
            assertEquals(2, reads)
            assertEquals(AutomationWaitStatus.PACKAGE_MISMATCH, result.status)
            assertTrue(result.matches.isEmpty())
            assertEquals(null, result.observation)
        }
    }

    @Test fun packagePresenceWaitsThroughMissingWindowAndAuthorizedPreviousApp() {
        val reads =
            listOf(
                AutomationSnapshotResult(AutomationSnapshotStatus.TARGET_UNAVAILABLE),
                AutomationSnapshotResult(AutomationSnapshotStatus.TARGET_CHANGED),
                snapshot("Previous", packageName = "com.other.app"),
                snapshot("Ready"),
            ).iterator()
        val result =
            waiter.waitFor(AutomationFindQuery(packageName = "com.example.app"), Duration.ofSeconds(1)) {
                reads.next()
            }
        assertEquals(AutomationWaitStatus.FOUND, result.status)
        assertEquals(4, result.pollCount)
        assertEquals("com.example.app", result.observation?.snapshot?.packageName)
        assertTrue(result.matches.isEmpty())
        assertEquals(null, result.matchCount)
    }

    @Test fun packagePresenceDoesNotExposeOtherAppsOrPollAfterRefusal() {
        val query = AutomationFindQuery(packageName = "com.example.app")
        val expired = waiter.waitFor(query, Duration.ofSeconds(1)) { snapshot("Other", packageName = "other.app") }
        assertEquals(AutomationWaitStatus.TIMED_OUT, expired.status)
        assertEquals(null, expired.observation)
        val cancelled =
            waiter.waitFor(query, Duration.ofSeconds(1), cancellationSource = {
                WaitCancelSource.CANCEL_SIGNAL.takeIf { now.isAfter(Instant.EPOCH.plusSeconds(1)) }
            }) { snapshot("Other", packageName = "other.app") }
        assertEquals(AutomationWaitStatus.CANCELLED, cancelled.status)
        assertEquals(null, cancelled.observation)
        for (refusal in listOf(
            AutomationSnapshotResult(AutomationSnapshotStatus.TARGET_NOT_ALLOWLISTED),
            AutomationSnapshotResult(AutomationSnapshotStatus.SENSITIVE_UI),
            AutomationSnapshotResult(
                AutomationSnapshotStatus.TARGET_UNAVAILABLE,
                pauseReason = AutomationPauseReason.TARGET_CHANGED,
            ),
        )) {
            val refused = waiter.waitFor(query, Duration.ofSeconds(1)) { refusal }
            assertEquals(AutomationWaitStatus.SNAPSHOT_REFUSED, refused.status)
            assertEquals(1, refused.pollCount)
        }
    }

    @Test fun changingContentDoesNotDependOnRegeneratedNodeTokens() {
        var count = 0
        val result =
            waiter.waitFor(AutomationFindQuery(), Duration.ofSeconds(1), condition = AutomationWaitCondition.CHANGED) {
                count++
                snapshot(if (count < 3) "Loading" else "Ready", token = "token-$count")
            }
        assertEquals(AutomationWaitStatus.CHANGED, result.status)
        assertEquals(3, count)
        assertEquals("Ready", result.matches.single().text)
    }

    @Test fun stableContentIgnoresTokenChurnButNotWindowIdentity() {
        var count = 0
        val result =
            waiter.waitFor(AutomationFindQuery(), Duration.ofSeconds(2), condition = AutomationWaitCondition.STABLE) {
                count++
                snapshot("Ready", token = "token-$count", window = if (count < 3) 1 else 2)
            }
        assertEquals(AutomationWaitStatus.STABLE, result.status)
        assertTrue(count >= 6)
    }

    @Test fun semanticVoidTimesOutInsteadOfProvingAnElementAbsent() {
        val result =
            waiter.waitFor(
                AutomationFindQuery(text = "Loading"),
                Duration.ofMillis(250),
                condition = AutomationWaitCondition.ABSENT,
            ) { AutomationSnapshotResult(AutomationSnapshotStatus.UNSUPPORTED_UI) }
        assertEquals(AutomationWaitStatus.TIMED_OUT, result.status)
    }

    @Test fun cancellationDoesNotPerformFurtherSnapshots() {
        var count = 0
        val result =
            waiter.waitFor(
                AutomationFindQuery(text = "Other"),
                Duration.ofSeconds(2),
                cancellationSource = { WaitCancelSource.CANCEL_SIGNAL.takeIf { count == 2 } },
            ) {
                count++
                snapshot("Ready")
            }
        assertEquals(AutomationWaitStatus.CANCELLED, result.status)
        assertEquals(2, count)
    }

    @Test fun resultLimitDoesNotHideAChangingMatchedNode() {
        var calls = 0
        val result =
            waiter.waitFor(
                AutomationFindQuery(className = "View", maxResults = 1),
                Duration.ofSeconds(1),
                condition = AutomationWaitCondition.CHANGED,
            ) {
                calls++
                val first = requireNotNull(snapshot("unchanged").snapshot)
                val second = first.nodes.single().copy(text = if (calls < 3) "before" else "after")
                AutomationSnapshotResult(AutomationSnapshotStatus.SUCCESS, first.copy(nodes = first.nodes + second))
            }
        assertEquals(AutomationWaitStatus.CHANGED, result.status)
        assertEquals(3, calls)
        assertEquals(1, result.matches.size)
        assertEquals(2, result.matchCount)
    }

    @Test fun stabilityObservesChangesBeyondReturnedNodes() {
        for (limit in listOf(1, 20)) {
            var calls = 0
            val result =
                waiter.waitFor(
                    AutomationFindQuery(maxResults = limit),
                    Duration.ofSeconds(1),
                    condition = AutomationWaitCondition.STABLE,
                ) {
                    calls++
                    val tree = requireNotNull(snapshot("unchanged").snapshot)
                    val nodes =
                        (0..limit).map {
                            tree.nodes.single().copy(
                                token = "node-$it",
                                text = if (it == limit) "change-$calls" else "same",
                            )
                        }
                    AutomationSnapshotResult(AutomationSnapshotStatus.SUCCESS, tree.copy(nodes = nodes))
                }
            assertEquals(AutomationWaitStatus.TIMED_OUT, result.status)
            assertTrue(calls > 1)
        }
    }

    @Test fun captureTruncationStillPreventsChangedAndStableProof() {
        for (condition in listOf(AutomationWaitCondition.CHANGED, AutomationWaitCondition.STABLE)) {
            val result =
                waiter.waitFor(
                    AutomationFindQuery(maxResults = 1),
                    Duration.ofSeconds(1),
                    condition = condition,
                ) { snapshot("Ready", truncated = true) }
            assertEquals(AutomationWaitStatus.INCOMPLETE_SNAPSHOT, result.status)
            assertEquals(1, result.matchCount)
        }
    }

    @Test fun aLateSnapshotCannotTurnTimeoutIntoSuccess() {
        val result =
            waiter.waitFor(AutomationFindQuery(text = "Ready"), Duration.ofSeconds(1)) {
                now = now.plusSeconds(2)
                snapshot("Ready")
            }
        assertEquals(AutomationWaitStatus.TIMED_OUT, result.status)
    }

    private fun snapshot(
        text: String,
        token: String = "token",
        truncated: Boolean = false,
        window: Int = 1,
        packageName: String = "com.example.app",
    ) = AutomationSnapshotResult(
        AutomationSnapshotStatus.SUCCESS,
        AutomationSnapshot(
            packageName,
            window,
            1,
            now,
            listOf(
                AutomationSnapshotNode(
                    token,
                    null,
                    0,
                    "View",
                    text,
                    null,
                    null,
                    AutomationNodeBounds(0, 0, 100, 100),
                    false,
                    false,
                    false,
                    false,
                    true,
                ),
            ),
            truncated,
        ),
    )
}
