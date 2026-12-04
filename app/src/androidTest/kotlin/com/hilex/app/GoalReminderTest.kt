package com.hilex.app

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.hilex.app.goal.GoalReminderPayload
import com.hilex.app.goal.GoalReminderScheduler
import com.hilex.app.goal.GoalReminderWorker
import com.hilex.app.test.ForegroundDeviceTestHost
import com.hilex.core.agent.Checkpoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Device acceptance for the deferrable Goal checkpoint reminder (verification matrix HXA-013,
 * "提醒/恢复"): the WorkManager path must post the reminder notification, must never touch
 * model or tool code, and reschedules must replace (not stack) the pending reminder.
 *
 * Process-death recovery of a RUNNING goal (RUNNING -> PAUSED park, checkpoint reminder
 * survives as a wake source) is asserted at reducer level in `:core:agent:test`; the full
 * process-recovery instrumentation fixture belongs to HXA-015.
 */
@RunWith(AndroidJUnit4::class)
class GoalReminderTest : ForegroundDeviceTestHost() {
    @Test
    fun collidingGoalHashesKeepSeparateNotificationsAndPendingIntents() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        grantNotificationPermission(context)
        val scheduler = GoalReminderScheduler.create(context)
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val first = "goal-hash-Aa"
        val second = "goal-hash-BB"
        assertEquals(GoalReminderWorker.notificationIdFor(first), GoalReminderWorker.notificationIdFor(second))
        try {
            listOf(first, second).forEach { id ->
                val now = System.currentTimeMillis()
                scheduler.scheduleReminder(id, id, Checkpoint(now), now)
                waitUntilWorkerProcessed(id)
                awaitNotification(manager, id, true)
            }
            val notifications = manager.activeNotifications.associateBy { it.tag }
            assertNotEquals(
                notifications.getValue(first).notification.contentIntent,
                notifications.getValue(second).notification.contentIntent,
            )
            val sharedId = GoalReminderWorker.notificationIdFor(first)
            manager.notify(sharedId, notifications.getValue(first).notification)
            scheduler.cancelReminder(first)
            awaitNotification(manager, first, false)
            assertTrue(manager.activeNotifications.any { it.tag == second })
            assertTrue(manager.activeNotifications.any { it.tag == null && it.id == sharedId })
        } finally {
            manager.cancel(GoalReminderWorker.notificationIdFor(first))
            scheduler.cancelReminder(first)
            scheduler.cancelReminder(second)
        }
    }

    private fun awaitNotification(
        manager: NotificationManager,
        tag: String,
        expected: Boolean,
    ) {
        val deadline = android.os.SystemClock.elapsedRealtime() + 15_000
        while (manager.activeNotifications.any { it.tag == tag } != expected) {
            assertTrue("notification state did not settle", android.os.SystemClock.elapsedRealtime() < deadline)
            Thread.sleep(100)
        }
    }

    @Test
    fun deferrableReminderPostsNotificationWithoutModelOrToolWork() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        grantNotificationPermission(context)
        val scheduler = GoalReminderScheduler.create(context)
        val now = System.currentTimeMillis()
        // WorkManager rounds small initial delays up (to ~10s), so allow a generous window.
        val objective = "Verify the reminder path"
        scheduler.scheduleReminder("goal-reminder-test", objective, Checkpoint(now + 5_000L), now)
        waitUntilWorkerProcessed(objective)
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val expectedId = GoalReminderWorker.notificationIdFor("goal-reminder-test")
        // The worker's evidence slot is set BEFORE it posts the notification (channel
        // ensure + `notify` are NotificationManager service calls), so "processed" does
        // not imply "posted yet": poll (bounded) instead of asserting immediately — under
        // dual-simulator concurrent full-suite load the post landed late once and a plain
        // assert caught exactly this window.
        val postedDeadline = System.currentTimeMillis() + 15_000L
        while (
            !manager.activeNotifications.any { it.id == expectedId } &&
            System.currentTimeMillis() < postedDeadline
        ) {
            Thread.sleep(100)
        }
        assertTrue(
            "reminder notification expected after the worker ran",
            manager.activeNotifications.any { it.id == expectedId },
        )
        // Distinct goals must own distinct notification slots (shared IDs overwrite each other).
        assertNotEquals(
            "two goals must not share a notification ID",
            expectedId,
            GoalReminderWorker.notificationIdFor("goal-reminder-other"),
        )
        assertEquals(
            "worker must never invoke a model or tool (architecture doc 5.1)",
            0,
            GoalReminderWorker.modelOrToolInvocations.get(),
        )
        scheduler.cancelReminder("goal-reminder-test")
    }

    @Test
    fun rescheduleReplacesPreviousWork() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        grantNotificationPermission(context)
        val scheduler = GoalReminderScheduler.create(context)
        val now = System.currentTimeMillis()
        scheduler.scheduleReminder("goal-replace-test", "First objective", Checkpoint(now + 3_600_000L), now)
        val secondObjective = "Second objective"
        scheduler.scheduleReminder("goal-replace-test", secondObjective, Checkpoint(now + 5_000L), now)
        val workName = GoalReminderPayload.uniqueWorkName("goal-replace-test")
        val infos = WorkManager.getInstance(context).getWorkInfosForUniqueWork(workName).get()
        assertEquals("reschedule must replace, not stack, the reminder", 1, infos.size)
        // The short-delay (replaced-in) work is the one that executes, proving the first
        // (1-hour) work no longer exists.
        waitUntilWorkerProcessed(secondObjective)
        scheduler.cancelReminder("goal-replace-test")
        // WorkInfo records persist for terminal work; the guarantee is that nothing pending
        // (ENQUEUED/RUNNING) remains for this goal.
        val afterCancel = WorkManager.getInstance(context).getWorkInfosForUniqueWork(workName).get()
        assertTrue(
            "cancelling must leave no pending reminder",
            afterCancel.all {
                it.state in
                    setOf(WorkInfo.State.SUCCEEDED, WorkInfo.State.CANCELLED, WorkInfo.State.FAILED)
            },
        )
    }

    /**
     * Polls the worker evidence slot until it reports [expectedObjective]. The bound is 300s
     * (was 120s): the worker runs INSIDE the app process, which is heavily loaded during the
     * concurrent full device suite, and WorkManager startup was observed to exceed 120s once
     * under dual-simulator full-load (one-off flake, green in isolated re-runs).
     */
    private fun waitUntilWorkerProcessed(expectedObjective: String) {
        val deadline = System.currentTimeMillis() + 300_000L
        while (GoalReminderWorker.lastProcessedObjective.get() != expectedObjective) {
            assertTrue(
                "reminder worker did not process '$expectedObjective' within 300s",
                System.currentTimeMillis() < deadline,
            )
            Thread.sleep(1_000L)
        }
    }

    /** Grants POST_NOTIFICATIONS (API 33+) for the app under test via the test's UiAutomation. */
    private fun grantNotificationPermission(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            // Pre-API 33 notifications never require the runtime prompt, so there is nothing
            // to grant; the grant call (and its checkSelfPermission assert) would throw
            // "Unknown permission" on the minSdk (29) device.
            return
        }
        if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            InstrumentationRegistry
                .getInstrumentation()
                .uiAutomation
                .grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        assertTrue(
            "POST_NOTIFICATIONS not granted for tests",
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }
}
