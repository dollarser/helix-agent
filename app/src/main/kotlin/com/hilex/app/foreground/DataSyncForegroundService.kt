package com.hilex.app.foreground

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import com.hilex.app.MainActivity
import com.hilex.app.R
import com.hilex.core.agent.turn.TurnStopSource

/**
 * The `dataSync` foreground service for user-initiated Provider/MCP transport or local file
 * processing (roadmap HXA-066, architecture doc 5.1). It is brought up by
 * [DataSyncForegroundController] only while a turn is actively moving data and torn down
 * shortly after transport becomes idle, coalescing brief transport gaps without background work.
 * Android 15 (API 35)
 * bounds a `dataSync` foreground service to 6 h and then invokes [onTimeout] (which stops it);
 * the notification also carries an explicit stop action.
 *
 * This service holds no socket and does no model/tool work — the transport itself lives in the
 * provider / `http_fetch` ports; here it only keeps that user-initiated work visible and
 * stoppable while the system is allowed to let it run.
 */
class DataSyncForegroundService : Service() {
    private var latestStartId = 0
    private var stoppingNormally = false
    private var foregroundStarted = false
    private val lifecycleHandler = Handler(Looper.getMainLooper())
    private val idleStop =
        Runnable {
            if (!transportRequested.get() && runningInstance.get() === this && latestStartId > 0) {
                stopLatestStart()
            }
        }

    override fun onCreate() {
        super.onCreate()
        ensureDataSyncChannel(this)
        // A short turn can stop the service before onStartCommand is dispatched.
        // Satisfy startForegroundService immediately, including that cold-start race.
        if (!startAsForeground()) return
        runningInstance.set(this)
    }

    override fun onDestroy() {
        lifecycleHandler.removeCallbacks(idleStop)
        if (runningInstance.compareAndSet(this, null) && transportRequested.getAndSet(false)) {
            if (stoppingNormally) {
                // A new turn can request transport after stopSelfResult accepted an older stop.
                // Restart its notification instead of cancelling unrelated newly admitted work.
                tryForegroundStart({
                    AndroidForegroundServiceLauncher(applicationContext).start()
                }, {
                    transportRequested.set(false)
                    stopTasks("FGS_START_REJECTED")
                })
            } else {
                stopTasks("FGS_SERVICE_LOST")
            }
        }
        super.onDestroy()
    }

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        stoppingNormally = false
        latestStartId = startId
        if (!startAsForeground()) return START_NOT_STICKY
        if (intent?.action == ACTION_STOP) {
            transportRequested.set(false)
            stopTasks(source = TurnStopSource.NOTIFICATION_STOP)
            stopDataSync()
        } else if (!transportRequested.get()) {
            requestTransportStop()
        }
        return START_NOT_STICKY
    }

    /**
     * Android 15 (API 35) `dataSync` time-limit reached: the system invokes [onTimeout] (instead
     * of crashing us) with a few seconds to stop the dataSync foreground service. We tear it down.
     * This is an API 35 override — on API < 35 the framework never calls it, so the method simply
     * exists and is dead. [startId] / [fgsType] name the timed-out start and foreground-service
     * type (dataSync here); we stop unconditionally since this service is only ever dataSync.
     */
    @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    override fun onTimeout(
        startId: Int,
        fgsType: Int,
    ) {
        if (runningInstance.get() !== this) return
        stopTasks("FGS_TIMEOUT")
        stopDataSync()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun stopTasks(
        systemReason: String? = null,
        source: TurnStopSource = TurnStopSource.RUNTIME_COMMAND,
    ) {
        val app = application as com.hilex.app.HelixApplication
        val container = app.readyAppContainerOrNull() ?: return
        val chat = container.chatService
        chat.stopContinuousGoals(systemReason, source)
        if (systemReason != null) {
            container.taskDashboard.stopOrdinaryDataSyncTurns { chat.stopTask(it, systemReason = systemReason) }
        } else {
            container.taskDashboard.tasks.value.filter { it.running && it.goalId == null }.forEach {
                chat.stopTask(it.id, source = source)
            }
        }
    }

    private fun startAsForeground(): Boolean {
        if (foregroundStarted) return true
        return tryForegroundStart({
            startForeground(
                NOTIFICATION_ID,
                buildDataSyncNotification(this),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
            foregroundStarted = true
        }, {
            transportRequested.set(false)
            stopTasks("FGS_START_REJECTED")
            stopSelf()
        })
    }

    internal fun requestTransportStop() {
        // Model/tool transport can toggle several times within a frame. Reusing its notification
        // avoids Android's enqueue rate limit; this delay never starts or retains task execution.
        lifecycleHandler.removeCallbacks(idleStop)
        lifecycleHandler.postDelayed(idleStop, 250)
    }

    private fun stopLatestStart() {
        // Never cancel a newer start still waiting for onStartCommand / foreground promotion.
        if (stopSelfResult(latestStartId)) {
            stoppingNormally = true
            stopForeground(STOP_FOREGROUND_REMOVE)
            foregroundStarted = false
        }
    }

    private fun stopDataSync() {
        stoppingNormally = true
        lifecycleHandler.removeCallbacks(idleStop)
        transportRequested.set(false)
        stopForeground(STOP_FOREGROUND_REMOVE)
        foregroundStarted = false
        stopSelf()
    }

    companion object {
        internal val transportRequested =
            java.util.concurrent.atomic
                .AtomicBoolean(false)

        const val CHANNEL_ID = "data_sync"
        const val NOTIFICATION_ID = 4865
        const val ACTION_STOP = "com.hilex.app.foreground.DATA_SYNC_STOP"

        /**
         * Device-test evidence slot (same pattern as [com.hilex.app.goal.GoalReminderWorker]): the
         * instance that is currently bound, so an instrumented test can invoke [onTimeout] on the
         * live service. Set in [onCreate], cleared in [onDestroy] — lifecycle-bounded, no leak.
         */
        val runningInstance =
            java.util.concurrent.atomic
                .AtomicReference<DataSyncForegroundService?>(null)

        fun intent(context: Context): Intent = Intent(context, DataSyncForegroundService::class.java)
    }
}

/** The production launcher: real foreground start, then startId-aware stop after promotion. */
class AndroidForegroundServiceLauncher(
    private val context: Context,
) : ForegroundServiceLauncher {
    override fun start() {
        DataSyncForegroundService.transportRequested.set(true)
        context.startForegroundService(DataSyncForegroundService.intent(context))
    }

    override fun stop() {
        DataSyncForegroundService.transportRequested.set(false)
        // A cold start has an outstanding Android promotion obligation. Let onStartCommand
        // acknowledge it before stopping; stopService here can cancel that callback and crash.
        DataSyncForegroundService.runningInstance.get()?.requestTransportStop()
    }
}

/** Creates the dataSync channel once (minSdk 29 always has notification channels). */
internal fun ensureDataSyncChannel(context: Context) {
    val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    if (manager.getNotificationChannel(DataSyncForegroundService.CHANNEL_ID) == null) {
        val channel =
            NotificationChannel(
                DataSyncForegroundService.CHANNEL_ID,
                context.getString(R.string.data_sync_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            )
        channel.description = context.getString(R.string.data_sync_channel_description)
        manager.createNotificationChannel(channel)
    }
}

/** The ongoing dataSync notification (explicit stop action + reopen intent); pure context build. */
private fun buildDataSyncNotification(context: Context): Notification {
    val stopIntent =
        Intent(context, DataSyncForegroundService::class.java)
            .setAction(DataSyncForegroundService.ACTION_STOP)
    val stopAction =
        NotificationCompat.Action
            .Builder(
                0,
                context.getString(R.string.data_sync_action_stop),
                PendingIntent.getService(
                    context,
                    1,
                    stopIntent,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                ),
            ).build()
    val contentIntent =
        PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    return NotificationCompat
        .Builder(context, DataSyncForegroundService.CHANNEL_ID)
        .setSmallIcon(android.R.drawable.ic_lock_lock)
        .setContentTitle(context.getString(R.string.data_sync_notification_title))
        .setContentText(context.getString(R.string.data_sync_notification_text))
        .setOngoing(true)
        .setContentIntent(contentIntent)
        .addAction(stopAction)
        .setCategory(NotificationCompat.CATEGORY_SERVICE)
        .build()
}
